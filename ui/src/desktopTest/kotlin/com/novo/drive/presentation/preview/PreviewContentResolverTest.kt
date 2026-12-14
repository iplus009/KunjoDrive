package com.novo.drive.presentation.preview

import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.dispatchers.DispatcherProvider
import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.core.media.ThumbnailBucket
import com.novo.drive.core.media.ThumbnailModel
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramDownloadEvent
import com.novo.drive.data.local.dao.CacheDao
import com.novo.drive.data.local.dao.FilePartDao
import com.novo.drive.data.local.entity.CacheEntryEntity
import com.novo.drive.data.local.entity.FilePartEntity
import com.novo.drive.domain.model.BackupState
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.domain.model.UserPreferences
import com.novo.drive.domain.repository.SettingsRepository
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PreviewContentResolverTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("preview-resolver-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `isWithinAutoPreviewLimit treats zero as unlimited and positive values as MiB`() {
        assertTrue(PreviewContentResolver.isWithinAutoPreviewLimit(500L * 1024 * 1024, limitMb = 0))
        assertTrue(PreviewContentResolver.isWithinAutoPreviewLimit(25L * 1024 * 1024, limitMb = 25))
        assertFalse(PreviewContentResolver.isWithinAutoPreviewLimit(25L * 1024 * 1024 + 1, limitMb = 25))
        assertFalse(PreviewContentResolver.isWithinAutoPreviewLimit(15L * 1024 * 1024, limitMb = 10))
    }

    @Test
    fun `remote image within configured autoPreviewLimitMb downloads with progressive thumbnail`() = runBlocking {
        val downloaded = File(tempDir, "tdlib-img.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val resolver = createResolver(
            prefs = UserPreferences(autoPreviewLimitMb = 25),
            downloadedFile = downloaded
        )
        val file = remoteImageFile(id = "img-20mb", sizeBytes = 20L * 1024 * 1024)

        val emissions = resolver.resolve(file).toList()

        assertTrue(emissions.first() is PreviewContent.Loading)
        val progress = emissions.filterIsInstance<PreviewContent.DownloadProgress>()
        assertTrue(progress.isNotEmpty())
        assertEquals(
            ThumbnailModel("img-20mb", ThumbnailBucket.PREVIEW),
            progress.first().thumbnailModel
        )
        val image = emissions.last() as PreviewContent.Image
        assertEquals(ThumbnailModel("img-20mb", ThumbnailBucket.PREVIEW), image.thumbnailModel)
        assertTrue((image.model as File).exists())
    }

    @Test
    fun `remote image exceeding configured autoPreviewLimitMb requires download`() = runBlocking {
        val resolver = createResolver(
            prefs = UserPreferences(autoPreviewLimitMb = 25),
            downloadedFile = null
        )
        val file = remoteImageFile(id = "img-30mb", sizeBytes = 30L * 1024 * 1024)

        val emissions = resolver.resolve(file).toList()

        assertEquals(
            listOf(PreviewContent.Loading, PreviewContent.RequiresDownload(30L * 1024 * 1024)),
            emissions
        )
    }

    @Test
    fun `autoPreviewLimitMb zero allows arbitrary size auto-preview`() = runBlocking {
        val downloaded = File(tempDir, "tdlib-huge.jpg").apply { writeBytes(byteArrayOf(9, 8, 7)) }
        val resolver = createResolver(
            prefs = UserPreferences(autoPreviewLimitMb = 0),
            downloadedFile = downloaded
        )
        val file = remoteImageFile(id = "img-200mb", sizeBytes = 200L * 1024 * 1024)

        val emissions = resolver.resolve(file).toList()

        assertTrue(emissions.last() is PreviewContent.Image)
    }

    @Test
    fun `local image includes PREVIEW bucket thumbnailModel for progressive decode`() = runBlocking {
        val localFile = File(tempDir, "local.jpg").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val resolver = createResolver(
            prefs = UserPreferences(autoPreviewLimitMb = 25),
            downloadedFile = null
        )
        val file = remoteImageFile(id = "local-img", sizeBytes = 3L).copy(localPath = localFile.absolutePath)

        val emissions = resolver.resolve(file).toList()

        val image = emissions.last() as PreviewContent.Image
        assertEquals(localFile, image.model)
        assertEquals(ThumbnailModel("local-img", ThumbnailBucket.PREVIEW), image.thumbnailModel)
    }

    private fun createResolver(
        prefs: UserPreferences,
        downloadedFile: File?
    ): PreviewContentResolver {
        val cacheDir = File(tempDir, "cache").apply { mkdirs() }
        val filesDir = File(tempDir, "files").apply { mkdirs() }
        val storagePaths = object : AppStoragePaths {
            override val filesDir: File = filesDir
            override val cacheDir: File = cacheDir
            override val externalCacheDir: File? = null
            override val externalStorageRoot: File? = null
        }
        val telegramClient = Proxy.newProxyInstance(
            TelegramClient::class.java.classLoader,
            arrayOf(TelegramClient::class.java)
        ) { _, method, _ ->
            if (method.name == "downloadDocument") {
                if (downloadedFile != null) {
                    flowOf(
                        TelegramDownloadEvent.Progress(1L, downloadedFile.length()),
                        TelegramDownloadEvent.Completed(downloadedFile.absolutePath, downloadedFile.length())
                    )
                } else {
                    flowOf<TelegramDownloadEvent>()
                }
            } else {
                error("Unexpected call: ${method.name}")
            }
        } as TelegramClient

        val prefsFlow = MutableStateFlow(prefs)
        val settingsRepository = Proxy.newProxyInstance(
            SettingsRepository::class.java.classLoader,
            arrayOf(SettingsRepository::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getPreferences" -> prefsFlow
                "update", "setTelegramCredentials", "clearTelegramCredentials" -> Unit
                "getTelegramCredentials" -> null
                "hasStoredTelegramCredentials" -> false
                else -> error("Unexpected call: ${method.name}")
            }
        } as SettingsRepository
        val wrappedKeys = object : WrappedKeyRepository {
            override fun getOrCreate(name: String, sizeBytes: Int): ByteArray = ByteArray(sizeBytes)
            override fun wasRecreated(name: String): Boolean = false
            override fun get(name: String): ByteArray? = null
            override fun exists(name: String): Boolean = false
            override fun store(name: String, key: ByteArray) = Unit
        }
        val cacheDao = Proxy.newProxyInstance(
            CacheDao::class.java.classLoader,
            arrayOf(CacheDao::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "touch", "upsert", "delete", "deleteByFileIds", "deleteAll" -> Unit
                "totalSizeBytes", "sizeByType" -> 0L
                "byFileId", "leastRecentlyUsed", "byType" -> emptyList<CacheEntryEntity>()
                else -> null
            }
        } as CacheDao
        val filePartDao = Proxy.newProxyInstance(
            FilePartDao::class.java.classLoader,
            arrayOf(FilePartDao::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "partsOf", "partsOfAll" -> emptyList<FilePartEntity>()
                "countOf" -> 0
                else -> null
            }
        } as FilePartDao
        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
        }

        return PreviewContentResolver(
            storagePaths = storagePaths,
            telegramClient = telegramClient,
            streamCrypto = StreamCrypto(),
            wrappedKeyRepository = wrappedKeys,
            cacheDao = cacheDao,
            filePartDao = filePartDao,
            settingsRepository = settingsRepository,
            dispatchers = dispatchers
        )
    }

    private fun remoteImageFile(id: String, sizeBytes: Long) = DriveFile(
        id = id,
        folderId = null,
        name = "$id.jpg",
        sizeBytes = sizeBytes,
        mimeType = "image/jpeg",
        category = FileCategory.IMAGE,
        localPath = null,
        contentHash = null,
        chatId = 100L,
        messageId = 1L,
        remoteFileId = "remote-$id",
        remoteUniqueId = "uniq-$id",
        backupState = BackupState.BACKED_UP,
        isHidden = false,
        isArchived = false,
        isFavorite = false,
        isAvailableOffline = false,
        isEncrypted = false,
        width = 1920,
        height = 1080,
        durationMs = null,
        trashedAt = null,
        iconFileId = null,
        createdAt = 1L,
        modifiedAt = 1L,
        addedAt = 1L
    )
}
