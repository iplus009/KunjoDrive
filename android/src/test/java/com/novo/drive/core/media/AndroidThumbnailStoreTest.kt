package com.novo.drive.core.media

import com.novo.drive.core.crypto.CredentialCipher
import com.novo.drive.core.crypto.CryptoKeys
import com.novo.drive.core.crypto.FileWrappedKeyRepository
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TdLibTelegramClient
import com.novo.drive.data.local.dao.FileDao
import com.novo.drive.data.local.dao.ThumbnailDao
import com.novo.drive.data.local.entity.FileEntity
import com.novo.drive.data.local.entity.ThumbnailEntity
import com.novo.drive.domain.model.BackupState
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.domain.model.UserPreferences
import com.novo.drive.domain.repository.SettingsRepository
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.drinkless.tdlib.TdApi
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AndroidThumbnailStoreTest {

    private lateinit var cacheDir: File
    private lateinit var filesDir: File

    @Before
    fun setUp() {
        val root = Files.createTempDirectory("android-thumb-test").toFile()
        cacheDir = File(root, "cache").apply { mkdirs() }
        filesDir = File(root, "files").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        cacheDir.parentFile?.deleteRecursively()
    }

    @Test
    fun `decrypt failure deletes corrupt thumb and DAO row and regenerates`() = runBlocking {
        val fileDao = FakeFileDao()
        val thumbDao = FakeThumbnailDao()
        val freshPng = minimalPng(256, 256)
        val telegram = fakeTelegram(fetchResult = freshPng)
        val streamCrypto = StreamCrypto()
        val wrappedKeys = testWrappedKeys()
        val settings = FakeSettingsRepo(UserPreferences(encryptThumbnails = true))

        val fileId = "remote-img-1"
        fileDao.files[fileId] = remoteEntity(fileId, FileCategory.IMAGE, "image/jpeg")

        val corruptThumb = File(File(cacheDir, "thumbnails").apply { mkdirs() }, "$fileId.thumb")
        corruptThumb.writeBytes(byteArrayOf(9, 8, 7, 6, 5, 4, 3, 2))
        thumbDao.rows[fileId] = ThumbnailEntity(
            fileId = fileId,
            path = corruptThumb.absolutePath,
            encrypted = true,
            width = ThumbnailDimensions.MAX_DIMENSION,
            height = ThumbnailDimensions.MAX_DIMENSION,
            sizeBytes = corruptThumb.length(),
            generatedAt = 1L,
            lastAccessAt = 1L
        )

        val store = AndroidThumbnailStore(
            cacheDir = cacheDir,
            fileDao = fileDao.asProxy(),
            thumbnailDao = thumbDao,
            telegramClient = telegram,
            streamCrypto = streamCrypto,
            wrappedKeyRepository = wrappedKeys,
            settingsRepository = settings
        )

        val result = store.thumbnailBytes(fileId)
        assertNotNull(result)
        assertArrayEquals(freshPng, result)
        assertTrue(corruptThumb.exists())
        // Newly written file decrypts cleanly with thumbnail key
        val decrypted = streamCrypto.decryptBytes(
            wrappedKeys.getOrCreate(CryptoKeys.THUMBNAIL),
            corruptThumb.readBytes()
        )
        assertArrayEquals(freshPng, decrypted)
        assertEquals(1, thumbDao.deleteCalls)
        assertEquals(1, thumbDao.upsertCalls)
    }

    @Test
    fun `disabled linkPreviews deletes disk thumb and DAO row for note`() = runBlocking {
        val fileDao = FakeFileDao()
        val thumbDao = FakeThumbnailDao()
        val settings = FakeSettingsRepo(UserPreferences(linkPreviews = false))
        val fileId = "note-1"
        fileDao.files[fileId] = remoteEntity(fileId, FileCategory.DOCUMENT, "text/plain")

        val thumbFile = File(File(cacheDir, "thumbnails").apply { mkdirs() }, "$fileId.thumb")
        thumbFile.writeBytes(byteArrayOf(1, 2, 3))
        thumbDao.rows[fileId] = ThumbnailEntity(
            fileId = fileId,
            path = thumbFile.absolutePath,
            encrypted = false,
            width = ThumbnailDimensions.MAX_DIMENSION,
            height = ThumbnailDimensions.MAX_DIMENSION,
            sizeBytes = 3L,
            generatedAt = 1L,
            lastAccessAt = 1L
        )

        val store = AndroidThumbnailStore(
            cacheDir = cacheDir,
            fileDao = fileDao.asProxy(),
            thumbnailDao = thumbDao,
            telegramClient = fakeTelegram(null),
            streamCrypto = StreamCrypto(),
            wrappedKeyRepository = testWrappedKeys(),
            settingsRepository = settings
        )

        assertNull(store.thumbnailBytes(fileId))
        assertFalse(thumbFile.exists())
        assertNull(thumbDao.rows[fileId])
    }

    @Test
    fun `legacy 512px row is evicted and regenerated without re-looping small sources`() = runBlocking {
        val fileDao = FakeFileDao()
        val thumbDao = FakeThumbnailDao()
        val small200Png = minimalPng(200, 200)
        var fetchCalls = 0
        val telegram = fakeTelegram {
            fetchCalls++
            small200Png
        }
        val settings = FakeSettingsRepo(UserPreferences(encryptThumbnails = false))
        val fileId = "small-img"
        fileDao.files[fileId] = remoteEntity(fileId, FileCategory.IMAGE, "image/png")

        val legacyFile = File(File(cacheDir, "thumbnails").apply { mkdirs() }, "$fileId.thumb")
        legacyFile.writeBytes(byteArrayOf(0, 1, 2))
        thumbDao.rows[fileId] = ThumbnailEntity(
            fileId = fileId,
            path = legacyFile.absolutePath,
            encrypted = false,
            width = 512,
            height = 512,
            sizeBytes = 3L,
            generatedAt = 1L,
            lastAccessAt = 1L
        )

        val store = AndroidThumbnailStore(
            cacheDir = cacheDir,
            fileDao = fileDao.asProxy(),
            thumbnailDao = thumbDao,
            telegramClient = telegram,
            streamCrypto = StreamCrypto(),
            wrappedKeyRepository = testWrappedKeys(),
            settingsRepository = settings
        )

        val first = store.thumbnailBytes(fileId)
        assertArrayEquals(small200Png, first)
        assertEquals(1, fetchCalls)
        assertEquals(ThumbnailDimensions.MAX_DIMENSION, thumbDao.rows[fileId]?.width)
        assertEquals(ThumbnailDimensions.MAX_DIMENSION, thumbDao.rows[fileId]?.height)

        // Second call must hit cache and NOT re-fetch/re-loop
        val second = store.thumbnailBytes(fileId)
        assertArrayEquals(small200Png, second)
        assertEquals(1, fetchCalls)
    }

    @Test
    fun `remote minithumbnail under 128px is never persisted to disk or DAO`() = runBlocking {
        val fileDao = FakeFileDao()
        val thumbDao = FakeThumbnailDao()
        val miniPng = minimalPng(40, 30)
        val telegram = fakeTelegram(fetchResult = miniPng)
        val settings = FakeSettingsRepo(UserPreferences(encryptThumbnails = false))
        val fileId = "mini-remote"
        fileDao.files[fileId] = remoteEntity(fileId, FileCategory.IMAGE, "image/jpeg")

        val store = AndroidThumbnailStore(
            cacheDir = cacheDir,
            fileDao = fileDao.asProxy(),
            thumbnailDao = thumbDao,
            telegramClient = telegram,
            streamCrypto = StreamCrypto(),
            wrappedKeyRepository = testWrappedKeys(),
            settingsRepository = settings
        )

        assertNull(store.thumbnailBytes(fileId))
        val thumbFile = File(File(cacheDir, "thumbnails"), "$fileId.thumb")
        assertFalse(thumbFile.exists())
        assertNull(thumbDao.rows[fileId])
    }

    @Test
    fun `TdLibTelegramClient selectThumbnailFile handles Document Photo Video Audio and bans minithumbnail`() {
        val docOnlyMini = TdApi.MessageDocument().apply {
            document = TdApi.Document().apply {
                thumbnail = null
                minithumbnail = TdApi.Minithumbnail().apply { data = byteArrayOf(1, 2) }
            }
        }
        assertNull(TdLibTelegramClient.selectThumbnailFile(docOnlyMini))

        val photo = TdApi.MessagePhoto().apply {
            photo = TdApi.Photo().apply {
                sizes = arrayOf(
                    TdApi.PhotoSize().apply { width = 320; height = 240; photo = TdApi.File().apply { id = 10 } },
                    TdApi.PhotoSize().apply { width = 800; height = 600; photo = TdApi.File().apply { id = 20 } },
                    TdApi.PhotoSize().apply { width = 1280; height = 960; photo = TdApi.File().apply { id = 30 } }
                )
            }
        }
        assertEquals(20, TdLibTelegramClient.selectThumbnailFile(photo)?.id)

        val video = TdApi.MessageVideo().apply {
            video = TdApi.Video().apply {
                thumbnail = TdApi.Thumbnail().apply { file = TdApi.File().apply { id = 40 } }
            }
        }
        assertEquals(40, TdLibTelegramClient.selectThumbnailFile(video)?.id)

        val audio = TdApi.MessageAudio().apply {
            audio = TdApi.Audio().apply {
                albumCoverThumbnail = TdApi.Thumbnail().apply { file = TdApi.File().apply { id = 50 } }
            }
        }
        assertEquals(50, TdLibTelegramClient.selectThumbnailFile(audio)?.id)
    }

    private fun testWrappedKeys(): FileWrappedKeyRepository {
        val paths = object : AppStoragePaths {
            override val filesDir: File = this@AndroidThumbnailStoreTest.filesDir
            override val cacheDir: File = this@AndroidThumbnailStoreTest.cacheDir
            override val externalCacheDir: File? = null
            override val externalStorageRoot: File? = null
        }
        val passthrough = object : CredentialCipher {
            override fun encrypt(plaintext: ByteArray): ByteArray = plaintext.copyOf()
            override fun decrypt(ciphertext: ByteArray): ByteArray = ciphertext.copyOf()
        }
        return FileWrappedKeyRepository(paths, passthrough)
    }

    private fun remoteEntity(id: String, category: FileCategory, mimeType: String) = FileEntity(
        id = id,
        folderId = null,
        name = "file-$id",
        sizeBytes = 4096L,
        mimeType = mimeType,
        category = category,
        localPath = null,
        contentHash = null,
        chatId = -1001L,
        messageId = 42L,
        remoteFileId = "rf-$id",
        remoteUniqueId = "ru-$id",
        backupState = BackupState.BACKED_UP,
        createdAt = 1L,
        modifiedAt = 1L,
        addedAt = 1L
    )

    private fun fakeTelegram(fetchResult: ByteArray?): TelegramClient =
        fakeTelegram { fetchResult }

    private fun fakeTelegram(onFetch: () -> ByteArray?): TelegramClient =
        Proxy.newProxyInstance(
            TelegramClient::class.java.classLoader,
            arrayOf(TelegramClient::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "fetchThumbnail" -> onFetch()
                else -> error("Unexpected TelegramClient call: ${method.name}")
            }
        } as TelegramClient

    private class FakeSettingsRepo(initial: UserPreferences) : SettingsRepository {
        private val flow = MutableStateFlow(initial)
        override val preferences: Flow<UserPreferences> = flow
        override suspend fun update(transform: (UserPreferences) -> UserPreferences) {
            flow.value = transform(flow.value)
        }
        override suspend fun getTelegramCredentials() = null
        override suspend fun setTelegramCredentials(credentials: com.novo.drive.core.telegram.TelegramCredentials) = Unit
        override suspend fun hasStoredTelegramCredentials() = false
        override suspend fun clearTelegramCredentials() = Unit
    }

    private class FakeFileDao {
        val files = mutableMapOf<String, FileEntity>()
        fun asProxy(): FileDao = Proxy.newProxyInstance(
            FileDao::class.java.classLoader,
            arrayOf(FileDao::class.java)
        ) { _, method, args ->
            when (method.name) {
                "byId" -> files[args[0] as String]
                else -> error("Unexpected FileDao call: ${method.name}")
            }
        } as FileDao
    }

    private class FakeThumbnailDao : ThumbnailDao {
        val rows = mutableMapOf<String, ThumbnailEntity>()
        var deleteCalls = 0
        var upsertCalls = 0

        override suspend fun upsert(thumbnail: ThumbnailEntity) {
            upsertCalls++
            rows[thumbnail.fileId] = thumbnail
        }

        override suspend fun byFileId(fileId: String): ThumbnailEntity? = rows[fileId]

        override suspend fun touch(fileId: String, accessedAt: Long) {
            rows[fileId]?.let { rows[fileId] = it.copy(lastAccessAt = accessedAt) }
        }

        override suspend fun leastRecentlyUsed(limit: Int): List<ThumbnailEntity> =
            rows.values.sortedBy { it.lastAccessAt }.take(limit)

        override suspend fun totalSizeBytes(): Long = rows.values.sumOf { it.sizeBytes }

        override suspend fun textFileThumbnails(): List<ThumbnailEntity> = emptyList()

        override suspend fun delete(fileId: String) {
            deleteCalls++
            rows.remove(fileId)
        }

        override suspend fun deleteAll() {
            rows.clear()
        }
    }

    private fun minimalPng(width: Int, height: Int): ByteArray {
        fun chunk(type: String, data: ByteArray): ByteArray {
            val typeBytes = type.toByteArray(Charsets.US_ASCII)
            val crc = CRC32().apply {
                update(typeBytes)
                update(data)
            }.value.toInt()
            return ByteBuffer.allocate(4 + 4 + data.size + 4)
                .putInt(data.size)
                .put(typeBytes)
                .put(data)
                .putInt(crc)
                .array()
        }
        val ihdr = ByteBuffer.allocate(13)
            .putInt(width)
            .putInt(height)
            .put(8.toByte()) // bit depth
            .put(2.toByte()) // RGB
            .put(0.toByte())
            .put(0.toByte())
            .put(0.toByte())
            .array()
        val compressed = ByteArrayOutputStream().apply {
            val deflater = Deflater()
            val raw = ByteArray(1 + width * 3) // single filter-0 scanline
            deflater.setInput(raw)
            deflater.finish()
            val buf = ByteArray(64)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                write(buf, 0, n)
            }
            deflater.end()
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            write(chunk("IHDR", ihdr))
            write(chunk("IDAT", compressed))
            write(chunk("IEND", ByteArray(0)))
        }.toByteArray()
    }
}
