package com.novo.drive.desktop.media

import com.novo.drive.core.crypto.CredentialCipher
import com.novo.drive.core.crypto.FileWrappedKeyRepository
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.core.media.ExifOrientation
import com.novo.drive.core.media.ThumbnailDimensions
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.data.local.dao.FileDao
import com.novo.drive.data.local.dao.ThumbnailDao
import com.novo.drive.data.local.entity.FileEntity
import com.novo.drive.data.local.entity.ThumbnailEntity
import com.novo.drive.domain.model.BackupState
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.domain.model.UserPreferences
import com.novo.drive.domain.repository.SettingsRepository
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DesktopThumbnailStoreTest {

    private lateinit var rootDir: File
    private lateinit var cacheDir: File
    private lateinit var filesDir: File

    @Before
    fun setUp() {
        rootDir = Files.createTempDirectory("desktop-thumb-test").toFile()
        cacheDir = File(rootDir, "cache").apply { mkdirs() }
        filesDir = File(rootDir, "files").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        rootDir.deleteRecursively()
    }

    @Test
    fun `local image applies EXIF orientation and scales to 1024px high quality`() = runBlocking {
        // Create 1600x800 landscape image with EXIF ROTATE_90 -> oriented result must be 512x1024 portrait
        val sourceImg = BufferedImage(1600, 800, BufferedImage.TYPE_INT_RGB).apply {
            val g = createGraphics()
            g.color = Color.RED
            g.fillRect(0, 0, 800, 800) // left half red
            g.color = Color.BLUE
            g.fillRect(800, 0, 800, 800) // right half blue
            g.dispose()
        }
        val rawJpg = ByteArrayOutputStream().apply {
            ImageIO.write(sourceImg, "jpg", this)
        }.toByteArray()
        val orientedJpgFile = File(rootDir, "rotated.jpg").apply {
            writeBytes(injectExifOrientation(rawJpg, ExifOrientation.ROTATE_90.tag))
        }

        val fileDao = FakeFileDao()
        val thumbDao = FakeThumbnailDao()
        fileDao.files["img-rot"] = FileEntity(
            id = "img-rot",
            folderId = null,
            name = "rotated.jpg",
            sizeBytes = orientedJpgFile.length(),
            mimeType = "image/jpeg",
            category = FileCategory.IMAGE,
            localPath = orientedJpgFile.absolutePath,
            contentHash = null,
            chatId = null,
            messageId = null,
            remoteFileId = null,
            remoteUniqueId = null,
            backupState = BackupState.NONE,
            createdAt = 1L,
            modifiedAt = 1L,
            addedAt = 1L
        )

        val store = createStore(fileDao, thumbDao, fetchResult = null)
        val bytes = store.thumbnailBytes("img-rot")
        assertNotNull(bytes)

        val decoded = ImageIO.read(ByteArrayInputStream(bytes!!))
        assertEquals(512, decoded.width)
        assertEquals(1024, decoded.height)
        // After 90° CW rotation, original left (red) is now top half, original right (blue) is bottom half
        val topPixel = Color(decoded.getRGB(256, 128))
        val bottomPixel = Color(decoded.getRGB(256, 896))
        assertTrue("Expected red top pixel, got $topPixel", topPixel.red > 180 && topPixel.blue < 80)
        assertTrue("Expected blue bottom pixel, got $bottomPixel", bottomPixel.blue > 180 && bottomPixel.red < 80)
    }

    @Test
    fun `remote minithumbnail under 128px is never persisted`() = runBlocking {
        val tinyImg = BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB)
        val tinyBytes = ByteArrayOutputStream().apply {
            ImageIO.write(tinyImg, "jpg", this)
        }.toByteArray()

        val fileDao = FakeFileDao()
        val thumbDao = FakeThumbnailDao()
        fileDao.files["mini-1"] = FileEntity(
            id = "mini-1",
            folderId = null,
            name = "photo.jpg",
            sizeBytes = 1000L,
            mimeType = "image/jpeg",
            category = FileCategory.IMAGE,
            localPath = null,
            contentHash = null,
            chatId = -100L,
            messageId = 10L,
            remoteFileId = "rf",
            remoteUniqueId = "ru",
            backupState = BackupState.BACKED_UP,
            createdAt = 1L,
            modifiedAt = 1L,
            addedAt = 1L
        )

        val store = createStore(fileDao, thumbDao, fetchResult = tinyBytes)
        assertNull(store.thumbnailBytes("mini-1"))
        assertFalse(File(File(cacheDir, "thumbnails"), "mini-1.thumb").exists())
        assertNull(thumbDao.rows["mini-1"])
    }

    @Test
    fun `legacy 512px row is evicted without re-looping small sources`() = runBlocking {
        val smallImg = ByteArrayOutputStream().apply {
            ImageIO.write(BufferedImage(240, 180, BufferedImage.TYPE_INT_RGB), "png", this)
        }.toByteArray()

        var fetchCount = 0
        val fileDao = FakeFileDao()
        val thumbDao = FakeThumbnailDao()
        fileDao.files["small-1"] = FileEntity(
            id = "small-1",
            folderId = null,
            name = "small.png",
            sizeBytes = smallImg.size.toLong(),
            mimeType = "image/png",
            category = FileCategory.IMAGE,
            localPath = null,
            contentHash = null,
            chatId = -100L,
            messageId = 11L,
            remoteFileId = "rf2",
            remoteUniqueId = "ru2",
            backupState = BackupState.BACKED_UP,
            createdAt = 1L,
            modifiedAt = 1L,
            addedAt = 1L
        )

        val legacyFile = File(File(cacheDir, "thumbnails").apply { mkdirs() }, "small-1.thumb")
        legacyFile.writeBytes(byteArrayOf(1, 2, 3))
        thumbDao.rows["small-1"] = ThumbnailEntity(
            fileId = "small-1",
            path = legacyFile.absolutePath,
            encrypted = false,
            width = 512,
            height = 512,
            sizeBytes = 3L,
            generatedAt = 1L,
            lastAccessAt = 1L
        )

        val store = createStore(fileDao, thumbDao) {
            fetchCount++
            smallImg
        }

        val first = store.thumbnailBytes("small-1")
        assertNotNull(first)
        assertEquals(1, fetchCount)
        assertEquals(ThumbnailDimensions.MAX_DIMENSION, thumbDao.rows["small-1"]?.width)

        val second = store.thumbnailBytes("small-1")
        assertNotNull(second)
        assertEquals(1, fetchCount)
    }

    private fun createStore(
        fileDao: FakeFileDao,
        thumbDao: FakeThumbnailDao,
        fetchResult: ByteArray?
    ) = createStore(fileDao, thumbDao) { fetchResult }

    private fun createStore(
        fileDao: FakeFileDao,
        thumbDao: FakeThumbnailDao,
        onFetch: () -> ByteArray?
    ): DesktopThumbnailStore {
        val paths = object : AppStoragePaths {
            override val filesDir: File = this@DesktopThumbnailStoreTest.filesDir
            override val cacheDir: File = this@DesktopThumbnailStoreTest.cacheDir
            override val externalCacheDir: File? = null
            override val externalStorageRoot: File? = null
        }
        val cipher = object : CredentialCipher {
            override fun encrypt(plaintext: ByteArray): ByteArray = plaintext.copyOf()
            override fun decrypt(ciphertext: ByteArray): ByteArray = ciphertext.copyOf()
        }
        val telegram = Proxy.newProxyInstance(
            TelegramClient::class.java.classLoader,
            arrayOf(TelegramClient::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "fetchThumbnail" -> onFetch()
                else -> error("Unexpected call: ${method.name}")
            }
        } as TelegramClient

        val settings = object : SettingsRepository {
            private val state = MutableStateFlow(UserPreferences(encryptThumbnails = false))
            override val preferences: Flow<UserPreferences> = state
            override suspend fun update(transform: (UserPreferences) -> UserPreferences) {
                state.value = transform(state.value)
            }
            override suspend fun getTelegramCredentials() = null
            override suspend fun setTelegramCredentials(credentials: com.novo.drive.core.telegram.TelegramCredentials) = Unit
            override suspend fun hasStoredTelegramCredentials() = false
            override suspend fun clearTelegramCredentials() = Unit
        }

        return DesktopThumbnailStore(
            storagePaths = paths,
            fileDao = fileDao.asProxy(),
            thumbnailDao = thumbDao,
            telegramClient = telegram,
            streamCrypto = StreamCrypto(),
            wrappedKeyRepository = FileWrappedKeyRepository(paths, cipher),
            settingsRepository = settings
        )
    }

    private fun injectExifOrientation(jpeg: ByteArray, orientation: Int): ByteArray {
        val tiff = ByteBuffer.allocate(26).order(ByteOrder.LITTLE_ENDIAN).apply {
            put('I'.code.toByte()); put('I'.code.toByte())
            putShort(42)
            putInt(8)
            putShort(1)
            putShort(0x0112.toShort())
            putShort(3)
            putInt(1)
            putShort(orientation.toShort())
            putShort(0)
            putInt(0)
        }.array()
        val payload = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII) + tiff
        val segLen = payload.size + 2
        val out = ByteArrayOutputStream()
        out.write(0xFF); out.write(0xD8)
        out.write(0xFF); out.write(0xE1)
        out.write((segLen ushr 8) and 0xFF); out.write(segLen and 0xFF)
        out.write(payload)
        out.write(jpeg, 2, jpeg.size - 2)
        return out.toByteArray()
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
        override suspend fun upsert(thumbnail: ThumbnailEntity) { rows[thumbnail.fileId] = thumbnail }
        override suspend fun byFileId(fileId: String): ThumbnailEntity? = rows[fileId]
        override suspend fun touch(fileId: String, accessedAt: Long) {
            rows[fileId]?.let { rows[fileId] = it.copy(lastAccessAt = accessedAt) }
        }
        override suspend fun leastRecentlyUsed(limit: Int) = rows.values.sortedBy { it.lastAccessAt }.take(limit)
        override suspend fun totalSizeBytes(): Long = rows.values.sumOf { it.sizeBytes }
        override suspend fun textFileThumbnails() = emptyList<ThumbnailEntity>()
        override suspend fun delete(fileId: String) { rows.remove(fileId) }
        override suspend fun deleteAll() { rows.clear() }
    }
}
