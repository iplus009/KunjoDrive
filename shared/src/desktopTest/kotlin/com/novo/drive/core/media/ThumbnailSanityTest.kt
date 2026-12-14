package com.novo.drive.core.media

import com.novo.drive.core.crypto.CredentialCipher
import com.novo.drive.core.crypto.CryptoKeys
import com.novo.drive.core.crypto.FileWrappedKeyRepository
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.telegram.DesktopTelegramClient
import com.novo.drive.core.telegram.RemoteDocument
import com.novo.drive.core.telegram.TelegramUploadEvent
import com.novo.drive.core.transfer.ThumbnailSidecarUploader
import com.novo.drive.data.local.entity.FileEntity
import com.novo.drive.data.repository.CacheRepositoryImpl
import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.core.files.StorageInspector
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.data.repository.SyncHarness
import com.novo.drive.data.repository.TEST_CHAT
import com.novo.drive.domain.model.BackupState
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.testing.unused
import it.tdlight.jni.TdApi
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbnailSanityTest {

    private val harness = SyncHarness()
    private val rootDir = java.nio.file.Files.createTempDirectory("thumb-sanity").toFile()
    private val paths = object : AppStoragePaths {
        override val filesDir: File = File(rootDir, "files").apply { mkdirs() }
        override val cacheDir: File = File(rootDir, "cache").apply { mkdirs() }
        override val externalCacheDir: File? = null
        override val externalStorageRoot: File? = null
    }

    @After
    fun tearDown() {
        harness.close()
        rootDir.deleteRecursively()
    }

    @Test
    fun `DesktopTelegramClient selectThumbnailFile supports Document Photo Video Audio and rejects minithumbnail`() {
        val docThumb = TdApi.File().apply { id = 11 }
        val docWithThumb = TdApi.MessageDocument().apply {
            document = TdApi.Document().apply {
                thumbnail = TdApi.Thumbnail().apply { file = docThumb }
                minithumbnail = TdApi.Minithumbnail().apply { data = byteArrayOf(1, 2, 3) }
            }
        }
        assertEquals(11, DesktopTelegramClient.selectThumbnailFile(docWithThumb)?.id)

        val docOnlyMini = TdApi.MessageDocument().apply {
            document = TdApi.Document().apply {
                thumbnail = null
                minithumbnail = TdApi.Minithumbnail().apply { data = byteArrayOf(1, 2, 3) }
            }
        }
        assertNull(DesktopTelegramClient.selectThumbnailFile(docOnlyMini))

        // MessagePhoto prefers smallest >= 640px
        val photoSizes = TdApi.MessagePhoto().apply {
            photo = TdApi.Photo().apply {
                minithumbnail = TdApi.Minithumbnail().apply { data = byteArrayOf(9, 9) }
                sizes = arrayOf(
                    TdApi.PhotoSize().apply { width = 100; height = 75; photo = TdApi.File().apply { id = 1 } },
                    TdApi.PhotoSize().apply { width = 320; height = 240; photo = TdApi.File().apply { id = 2 } },
                    TdApi.PhotoSize().apply { width = 800; height = 600; photo = TdApi.File().apply { id = 3 } },
                    TdApi.PhotoSize().apply { width = 1280; height = 960; photo = TdApi.File().apply { id = 4 } }
                )
            }
        }
        assertEquals(3, DesktopTelegramClient.selectThumbnailFile(photoSizes)?.id)

        // MessagePhoto falls back to largest when all < 640px
        val smallPhoto = TdApi.MessagePhoto().apply {
            photo = TdApi.Photo().apply {
                sizes = arrayOf(
                    TdApi.PhotoSize().apply { width = 100; height = 75; photo = TdApi.File().apply { id = 1 } },
                    TdApi.PhotoSize().apply { width = 480; height = 360; photo = TdApi.File().apply { id = 2 } }
                )
            }
        }
        assertEquals(2, DesktopTelegramClient.selectThumbnailFile(smallPhoto)?.id)

        // MessagePhoto with no sizes and only minithumbnail -> null
        val miniOnlyPhoto = TdApi.MessagePhoto().apply {
            photo = TdApi.Photo().apply {
                sizes = emptyArray()
                minithumbnail = TdApi.Minithumbnail().apply { data = byteArrayOf(4, 5) }
            }
        }
        assertNull(DesktopTelegramClient.selectThumbnailFile(miniOnlyPhoto))

        // MessageVideo
        val videoWithThumb = TdApi.MessageVideo().apply {
            video = TdApi.Video().apply {
                thumbnail = TdApi.Thumbnail().apply { file = TdApi.File().apply { id = 21 } }
            }
        }
        assertEquals(21, DesktopTelegramClient.selectThumbnailFile(videoWithThumb)?.id)
        val videoMiniOnly = TdApi.MessageVideo().apply {
            video = TdApi.Video().apply {
                thumbnail = null
                minithumbnail = TdApi.Minithumbnail().apply { data = byteArrayOf(7) }
            }
        }
        assertNull(DesktopTelegramClient.selectThumbnailFile(videoMiniOnly))

        // MessageAudio
        val audioWithCover = TdApi.MessageAudio().apply {
            audio = TdApi.Audio().apply {
                albumCoverThumbnail = TdApi.Thumbnail().apply { file = TdApi.File().apply { id = 31 } }
            }
        }
        assertEquals(31, DesktopTelegramClient.selectThumbnailFile(audioWithCover)?.id)
        val audioMiniOnly = TdApi.MessageAudio().apply {
            audio = TdApi.Audio().apply {
                albumCoverThumbnail = null
                albumCoverMinithumbnail = TdApi.Minithumbnail().apply { data = byteArrayOf(8) }
            }
        }
        assertNull(DesktopTelegramClient.selectThumbnailFile(audioMiniOnly))
    }

    @Test
    fun `ThumbnailSidecarUploader uploads encrypted sidecar for IMAGE VIDEO and APK`() = runBlocking {
        val uploadDir = File(paths.cacheDir, "upload-thumbs").apply { mkdirs() }
        val thumbFile = File(uploadDir, "thumb.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val store = object : ThumbnailStore {
            override suspend fun thumbnailBytes(fileId: String): ByteArray? = thumbFile.readBytes()
            override suspend fun uploadThumbnailFile(fileId: String): File = thumbFile
        }
        val streamCrypto = StreamCrypto()
        val cipher = object : CredentialCipher {
            override fun encrypt(plaintext: ByteArray): ByteArray = plaintext.copyOf()
            override fun decrypt(ciphertext: ByteArray): ByteArray = ciphertext.copyOf()
        }
        val wrappedKeys = FileWrappedKeyRepository(paths, cipher)

        var uploadedCount = 0
        var lastCaption: String? = null
        var lastUploadedBytes: ByteArray? = null
        val telegram = object : TelegramClient by unused() {
            override fun uploadDocument(
                chatId: Long,
                localPath: String,
                fileName: String,
                mimeType: String,
                caption: String,
                thumbnailPath: String?
            ): Flow<TelegramUploadEvent> {
                uploadedCount++
                lastCaption = caption
                lastUploadedBytes = File(localPath).readBytes()
                val doc = RemoteDocument(
                    chatId = chatId,
                    messageId = 900L + uploadedCount,
                    remoteFileId = "icon-remote-$uploadedCount",
                    uniqueFileId = "icon-uniq-$uploadedCount",
                    fileName = fileName,
                    mimeType = mimeType,
                    sizeBytes = lastUploadedBytes!!.size.toLong(),
                    caption = caption,
                    dateSeconds = 100
                )
                return flowOf(TelegramUploadEvent.Completed(doc))
            }
        }

        val uploader = ThumbnailSidecarUploader(
            telegramClient = telegram,
            wrappedKeyRepository = wrappedKeys,
            streamCrypto = streamCrypto,
            thumbnailStore = store,
            storagePaths = paths
        )

        val image = entity("img-1", "photo.jpg", "image/jpeg", FileCategory.IMAGE)
        val video = entity("vid-1", "clip.mp4", "video/mp4", FileCategory.VIDEO)
        val apk = entity("apk-1", "app.apk", "application/vnd.android.package-archive", FileCategory.OTHER)
        val text = entity("txt-1", "note.txt", "text/plain", FileCategory.DOCUMENT)

        // Unencrypted IMAGE/VIDEO rely on document.thumbnail; no sidecar needed
        assertNull(uploader.uploadSidecarIfNeeded(image, TEST_CHAT, encrypt = false))
        assertNull(uploader.uploadSidecarIfNeeded(video, TEST_CHAT, encrypt = false))
        assertEquals(0, uploadedCount)

        // Encrypted IMAGE uploads encrypted #novodrive-icon sidecar
        val imageSidecar = uploader.uploadSidecarIfNeeded(image, TEST_CHAT, encrypt = true)
        assertEquals("icon-remote-1:901", imageSidecar)
        assertEquals(ThumbnailSidecarUploader.ICON_CAPTION, lastCaption)
        val contentKey = wrappedKeys.get(CryptoKeys.CONTENT)!!
        assertEquals(listOf<Byte>(1, 2, 3, 4), streamCrypto.decryptBytes(contentKey, lastUploadedBytes!!).toList())

        // Encrypted VIDEO uploads encrypted #novodrive-icon sidecar
        val videoSidecar = uploader.uploadSidecarIfNeeded(video, TEST_CHAT, encrypt = true)
        assertEquals("icon-remote-2:902", videoSidecar)

        // APK uploads sidecar both unencrypted and encrypted
        assertEquals("icon-remote-3:903", uploader.uploadSidecarIfNeeded(apk, TEST_CHAT, encrypt = false))
        assertEquals("icon-remote-4:904", uploader.uploadSidecarIfNeeded(apk, TEST_CHAT, encrypt = true))

        // Generic text note never gets a sidecar
        assertNull(uploader.uploadSidecarIfNeeded(text, TEST_CHAT, encrypt = true))

        // Staging directory has no leftover .tde files
        val stagingLeftovers = File(paths.cacheDir, "staging").listFiles().orEmpty()
        assertTrue(stagingLeftovers.isEmpty())
    }

    @Test
    fun `CacheRepositoryImpl clearThumbnails cleans upload-thumbs directory too`() = runBlocking {
        val thumbsDir = File(paths.cacheDir, "thumbnails").apply { mkdirs() }
        val uploadThumbsDir = File(paths.cacheDir, "upload-thumbs").apply { mkdirs() }
        val t1 = File(thumbsDir, "a.thumb").apply { writeBytes(byteArrayOf(1)) }
        val u1 = File(uploadThumbsDir, "a.jpg").apply { writeBytes(byteArrayOf(2)) }

        var cacheCleared = false
        val memoryCache = object : ThumbnailMemoryCache {
            override fun remove(fileId: String) = Unit
            override fun clear() { cacheCleared = true }
        }
        val repo = CacheRepositoryImpl(
            storagePaths = paths,
            telegramClient = harness.telegram,
            cacheDao = harness.database.cacheDao(),
            thumbnailDao = harness.database.thumbnailDao(),
            storageInspector = StorageInspector(paths),
            thumbnailMemoryCache = memoryCache
        )

        repo.clearThumbnails()

        assertFalse(t1.exists())
        assertFalse(u1.exists())
        assertFalse(uploadThumbsDir.exists())
        assertTrue(cacheCleared)
    }

    private fun entity(id: String, name: String, mime: String, cat: FileCategory) = FileEntity(
        id = id,
        folderId = null,
        name = name,
        sizeBytes = 1024L,
        mimeType = mime,
        category = cat,
        localPath = null,
        contentHash = null,
        chatId = TEST_CHAT,
        messageId = null,
        remoteFileId = null,
        remoteUniqueId = null,
        backupState = BackupState.NONE,
        createdAt = 1L,
        modifiedAt = 1L,
        addedAt = 1L
    )
}
