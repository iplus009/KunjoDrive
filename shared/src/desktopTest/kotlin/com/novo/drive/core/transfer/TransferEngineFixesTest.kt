package com.novo.drive.core.transfer

import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.dispatchers.DispatcherProvider
import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.core.files.DownloadWriter
import com.novo.drive.core.files.FileImporter
import com.novo.drive.core.files.LocalCleanup
import com.novo.drive.core.files.LocalCopyDeleter
import com.novo.drive.core.files.StorageInspector
import com.novo.drive.core.media.ThumbnailMemoryCache
import com.novo.drive.core.media.ThumbnailStore
import com.novo.drive.core.network.NetworkStatus
import com.novo.drive.core.telegram.RemoteDocument
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramDownloadEvent
import com.novo.drive.core.telegram.TelegramException
import com.novo.drive.core.telegram.TelegramLimits
import com.novo.drive.core.telegram.TelegramUploadEvent
import com.novo.drive.data.local.entity.FileEntity
import com.novo.drive.data.local.entity.FilePartEntity
import com.novo.drive.data.local.entity.TransferEntity
import com.novo.drive.data.remote.telegram.ManifestCodec
import com.novo.drive.data.remote.telegram.RemoteFileManifest
import com.novo.drive.data.repository.ActiveChannel
import com.novo.drive.data.repository.FakeSettings
import com.novo.drive.data.repository.FolderPathResolver
import com.novo.drive.data.repository.SyncHarness
import com.novo.drive.data.repository.TEST_CHAT
import com.novo.drive.data.repository.TransferRepositoryImpl
import com.novo.drive.domain.model.BackupState
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.domain.model.TransferStage
import com.novo.drive.domain.model.TransferState
import com.novo.drive.domain.model.TransferType
import com.novo.drive.domain.model.UserPreferences
import com.novo.drive.domain.usecase.ValidateUploadUseCase
import com.novo.drive.testing.unused
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferEngineFixesTest {

    private val harness = SyncHarness()
    private val tempDir = Files.createTempDirectory("transfer-fixes-test").toFile()
    private val database = harness.database
    private val fileDao = database.fileDao()
    private val transferDao = database.transferDao()
    private val filePartDao = database.filePartDao()

    @After
    fun tearDown() {
        harness.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun `stalled upload aborts promptly when transfer is paused in DAO`() = runBlocking {
        val localFile = File(tempDir, "stall-pause.bin").apply { writeBytes(ByteArray(1024)) }
        val file = localFileEntity("f-pause", localFile)
        fileDao.upsert(file)
        val transfer = transferEntity("t-pause", file.id, TransferType.UPLOAD, TransferState.RUNNING, sizeBytes = 1024L)
        transferDao.upsert(transfer)

        val stalledTelegram = object : TelegramClient by unused() {
            override suspend fun getLimits(): TelegramLimits = TelegramLimits.REGULAR
            override fun uploadDocument(
                chatId: Long,
                localPath: String,
                fileName: String,
                mimeType: String,
                caption: String,
                thumbnailPath: String?
            ): Flow<TelegramUploadEvent> = flow {
                awaitCancellation()
            }
        }

        val executor = newExecutor(telegramClient = stalledTelegram)
        val pauser = launch {
            delay(25L)
            transferDao.setState(transfer.id, TransferState.PAUSED, System.currentTimeMillis())
        }

        val start = System.currentTimeMillis()
        val outcome = executor.execute(transfer)
        val elapsedMs = System.currentTimeMillis() - start
        pauser.join()

        assertEquals(TransferOutcome.Paused, outcome)
        assertTrue("Expected stalled pause abort <1000ms, took ${elapsedMs}ms", elapsedMs < 1_000L)
    }

    @Test
    fun `stalled download aborts promptly when transfer is cancelled in DAO`() = runBlocking {
        val file = remoteFileEntity("f-cancel", sizeBytes = 1024L)
        fileDao.upsert(file)
        val transfer = transferEntity("t-cancel", file.id, TransferType.DOWNLOAD, TransferState.RUNNING, sizeBytes = 1024L)
        transferDao.upsert(transfer)

        val stalledTelegram = object : TelegramClient by unused() {
            override fun downloadDocument(remoteFileId: String): Flow<TelegramDownloadEvent> = flow {
                awaitCancellation()
            }
        }

        val executor = newExecutor(telegramClient = stalledTelegram)
        val canceller = launch {
            delay(25L)
            transferDao.setState(transfer.id, TransferState.CANCELLED, System.currentTimeMillis())
        }

        val start = System.currentTimeMillis()
        val outcome = executor.execute(transfer)
        val elapsedMs = System.currentTimeMillis() - start
        canceller.join()

        assertEquals(TransferOutcome.Canceled, outcome)
        assertTrue("Expected stalled cancel abort <1000ms, took ${elapsedMs}ms", elapsedMs < 1_000L)
    }

    @Test
    fun `stalled flow fails with timeout when neither paused nor cancelled`() = runBlocking {
        val localFile = File(tempDir, "stall-timeout.bin").apply { writeBytes(ByteArray(512)) }
        val file = localFileEntity("f-stall", localFile)
        fileDao.upsert(file)
        val transfer = transferEntity("t-stall", file.id, TransferType.UPLOAD, TransferState.RUNNING, sizeBytes = 512L)
        transferDao.upsert(transfer)

        val stalledTelegram = object : TelegramClient by unused() {
            override suspend fun getLimits(): TelegramLimits = TelegramLimits.REGULAR
            override fun uploadDocument(
                chatId: Long,
                localPath: String,
                fileName: String,
                mimeType: String,
                caption: String,
                thumbnailPath: String?
            ): Flow<TelegramUploadEvent> = flow {
                awaitCancellation()
            }
        }

        val executor = newExecutor(
            telegramClient = stalledTelegram,
            stallTimeoutMs = 120L,
            controlPollMs = 30L
        )
        val outcome = executor.execute(transfer)
        assertTrue(outcome is TransferOutcome.Failed)
    }

    @Test
    fun `upload completes without paceUploadSpeed sleep and invalidates stale thumbnails`() = runBlocking {
        val payload = ByteArray(256 * 1024) { 7 }
        val localFile = File(tempDir, "fast-upload.jpg").apply { writeBytes(payload) }
        val file = localFileEntity("f-fast", localFile, mimeType = "image/jpeg", category = FileCategory.IMAGE)
        fileDao.upsert(file)
        val transfer = transferEntity("t-fast", file.id, TransferType.UPLOAD, TransferState.RUNNING, sizeBytes = payload.size.toLong())
        transferDao.upsert(transfer)

        val settings = FakeSettings(
            UserPreferences(
                storageChatId = TEST_CHAT,
                safeUploadSpeedKbps = 1024 // previously triggered fake delay(1500ms)
            )
        )
        val invalidatedDisk = mutableListOf<String>()
        val invalidatedMemory = mutableListOf<String>()
        val store = object : ThumbnailStore {
            override suspend fun thumbnailBytes(fileId: String): ByteArray? = null
            override suspend fun uploadThumbnailFile(fileId: String): File? = null
            override suspend fun invalidate(fileId: String) {
                invalidatedDisk += fileId
            }
        }
        val memoryCache = object : ThumbnailMemoryCache {
            override fun remove(fileId: String) {
                invalidatedMemory += fileId
            }
            override fun clear() = Unit
        }
        val telegram = object : TelegramClient by unused() {
            override suspend fun getLimits(): TelegramLimits = TelegramLimits.REGULAR
            override fun uploadDocument(
                chatId: Long,
                localPath: String,
                fileName: String,
                mimeType: String,
                caption: String,
                thumbnailPath: String?
            ): Flow<TelegramUploadEvent> = flow {
                emit(TelegramUploadEvent.Progress(payload.size.toLong(), payload.size.toLong()))
                emit(
                    TelegramUploadEvent.Completed(
                        RemoteDocument(
                            chatId = chatId,
                            messageId = 9001L,
                            remoteFileId = "rf-9001",
                            uniqueFileId = "ru-9001",
                            fileName = fileName,
                            mimeType = mimeType,
                            sizeBytes = payload.size.toLong(),
                            caption = caption,
                            dateSeconds = 123
                        )
                    )
                )
            }
        }

        val executor = newExecutor(
            telegramClient = telegram,
            settings = settings,
            thumbnailStore = store,
            thumbnailMemoryCache = memoryCache
        )

        val start = System.currentTimeMillis()
        val outcome = executor.execute(transfer)
        val elapsedMs = System.currentTimeMillis() - start

        assertEquals(TransferOutcome.Completed, outcome)
        assertTrue("Fake paceUploadSpeed delay must be gone; took ${elapsedMs}ms", elapsedMs < 1_000L)
        assertEquals(listOf(file.id), invalidatedDisk)
        assertEquals(listOf(file.id), invalidatedMemory)
        val updatedTransfer = transferDao.byId(transfer.id)!!
        assertEquals(TransferState.COMPLETED, updatedTransfer.state)
        assertNull(updatedTransfer.stage)
        assertEquals(0L, updatedTransfer.speedBytesPerSecond)
    }

    @Test
    fun `finalizeDownload emits SAVING stage, uses moveFrom for alreadyPlain assembly, and invalidates thumbnails`() = runBlocking {
        val file = remoteFileEntity("f-multipart-dl", sizeBytes = 2048L)
        fileDao.upsert(file)
        filePartDao.upsert(
            FilePartEntity(file.id, 0, TEST_CHAT, 101L, "rf-p0", "ru-p0", 0L, 1024L, 1024L, 1L)
        )
        filePartDao.upsert(
            FilePartEntity(file.id, 1, TEST_CHAT, 102L, "rf-p1", "ru-p1", 1024L, 1024L, 1024L, 1L)
        )
        val transfer = transferEntity("t-multipart-dl", file.id, TransferType.DOWNLOAD, TransferState.RUNNING, sizeBytes = 2048L)
        transferDao.upsert(transfer)

        val part0File = File(tempDir, "part0.bin").apply { writeBytes(ByteArray(1024) { 1 }) }
        val part1File = File(tempDir, "part1.bin").apply { writeBytes(ByteArray(1024) { 2 }) }
        val telegram = object : TelegramClient by unused() {
            override fun downloadDocument(remoteFileId: String): Flow<TelegramDownloadEvent> = flow {
                val path = if (remoteFileId == "rf-p0") part0File.absolutePath else part1File.absolutePath
                emit(TelegramDownloadEvent.Completed(path, 1024L))
            }
        }

        val stagesSeenDuringMove = mutableListOf<TransferStage?>()
        var moveFromCalls = 0
        var writeCalls = 0
        val destFile = File(tempDir, "saved-output.bin")
        val spyWriter = object : DownloadWriter {
            override fun write(
                fileName: String,
                mimeType: String,
                folderPath: String?,
                body: (OutputStream) -> Unit
            ): String? {
                writeCalls++
                return null
            }

            override fun moveFrom(
                source: File,
                fileName: String,
                mimeType: String,
                folderPath: String?
            ): String? {
                moveFromCalls++
                stagesSeenDuringMove += runBlocking { transferDao.byId(transfer.id)?.stage }
                source.copyTo(destFile, overwrite = true)
                source.delete()
                return destFile.absolutePath
            }
        }

        val invalidatedDisk = mutableListOf<String>()
        val invalidatedMemory = mutableListOf<String>()
        val store = object : ThumbnailStore {
            override suspend fun thumbnailBytes(fileId: String): ByteArray? = null
            override suspend fun uploadThumbnailFile(fileId: String): File? = null
            override suspend fun invalidate(fileId: String) {
                invalidatedDisk += fileId
            }
        }
        val memoryCache = object : ThumbnailMemoryCache {
            override fun remove(fileId: String) {
                invalidatedMemory += fileId
            }
            override fun clear() = Unit
        }

        val executor = newExecutor(
            telegramClient = telegram,
            downloadWriter = spyWriter,
            thumbnailStore = store,
            thumbnailMemoryCache = memoryCache
        )

        val outcome = executor.execute(transfer)

        assertEquals(TransferOutcome.Completed, outcome)
        assertEquals(1, moveFromCalls)
        assertEquals(0, writeCalls)
        assertEquals(listOf(TransferStage.SAVING), stagesSeenDuringMove)
        assertEquals(listOf(file.id), invalidatedDisk)
        assertEquals(listOf(file.id), invalidatedMemory)
        assertEquals(destFile.absolutePath, fileDao.byId(file.id)!!.localPath)
        val done = transferDao.byId(transfer.id)!!
        assertEquals(TransferState.COMPLETED, done.state)
        assertNull(done.stage)
        assertEquals(0L, done.speedBytesPerSecond)
    }

    @Test
    fun `TransferQueueDrainer maps safeUploadSpeedKbps to stream concurrency limit`() {
        val drainer = newDrainer(FakeSettings(UserPreferences()))

        assertEquals(6, drainer.concurrencyOf(UserPreferences(transferConcurrency = 6, safeUploadSpeedKbps = 0)))
        assertEquals(1, drainer.concurrencyOf(UserPreferences(transferConcurrency = 6, safeUploadSpeedKbps = 1024)))
        assertEquals(2, drainer.concurrencyOf(UserPreferences(transferConcurrency = 6, safeUploadSpeedKbps = 2048)))
        assertEquals(3, drainer.concurrencyOf(UserPreferences(transferConcurrency = 6, safeUploadSpeedKbps = 4096)))
        assertEquals(1, drainer.concurrencyOf(UserPreferences(transferConcurrency = 1, safeUploadSpeedKbps = 4096)))
    }

    @Test
    fun `TransferQueueDrainer clamps backoff shift and aborts backoff on stop or pause`() = runBlocking {
        val drainer = newDrainer(FakeSettings(UserPreferences()))

        // Attempt 33 previously wrapped `2 shl 32` back to 2 seconds; clamped must stay at MAX_BACKOFF_SECONDS (300)
        assertEquals(2, drainer.backoffSeconds(attempt = 1, retryAfterSeconds = null))
        assertEquals(4, drainer.backoffSeconds(attempt = 2, retryAfterSeconds = null))
        assertEquals(300, drainer.backoffSeconds(attempt = 10, retryAfterSeconds = null))
        assertEquals(300, drainer.backoffSeconds(attempt = 33, retryAfterSeconds = null))
        assertEquals(300, drainer.backoffSeconds(attempt = 100, retryAfterSeconds = null))
        assertEquals(42, drainer.backoffSeconds(attempt = 5, retryAfterSeconds = 42))

        // Verify isStopped() aborts a 60s FLOOD_WAIT backoff promptly
        val file1 = localFileEntity("f-backoff-stop", File(tempDir, "missing1.bin"))
        fileDao.upsert(file1)
        val t1 = transferEntity("t-backoff-stop", file1.id, TransferType.UPLOAD, TransferState.QUEUED, sizeBytes = 100L)
        transferDao.upsert(t1)

        val stopped = AtomicBoolean(false)
        val telegramRateLimit = object : TelegramClient by unused() {
            override suspend fun getLimits(): TelegramLimits = TelegramLimits.REGULAR
            override fun uploadDocument(
                chatId: Long,
                localPath: String,
                fileName: String,
                mimeType: String,
                caption: String,
                thumbnailPath: String?
            ): Flow<TelegramUploadEvent> = flow {
                throw TelegramException(429, "Flood wait", retryAfterSeconds = 60)
            }
        }
        // Make source file exist so executor invokes telegramClient.uploadDocument
        File(file1.localPath!!).writeBytes(ByteArray(100))

        val rateLimitDrainer = newDrainer(
            FakeSettings(UserPreferences(storageChatId = TEST_CHAT, transferRetryCount = 3)),
            telegramClient = telegramRateLimit
        )
        val stopper = launch {
            delay(40L)
            stopped.set(true)
        }
        val tStart = System.currentTimeMillis()
        val drainResult = rateLimitDrainer.drain(isStopped = { stopped.get() }, onTerminalFailure = {})
        val stopElapsed = System.currentTimeMillis() - tStart
        stopper.join()

        assertEquals(TransferDrainResult.INTERRUPTED, drainResult)
        assertTrue("Backoff stop took too long: ${stopElapsed}ms", stopElapsed < 1_000L)

        // Verify PAUSED state in TransferDao aborts a 60s backoff promptly
        transferDao.deleteByIds(listOf(t1.id))
        val t2 = transferEntity("t-backoff-pause", file1.id, TransferType.UPLOAD, TransferState.QUEUED, sizeBytes = 100L)
        transferDao.upsert(t2)
        val pauser = launch {
            delay(40L)
            transferDao.setState(t2.id, TransferState.PAUSED, System.currentTimeMillis())
        }
        val pStart = System.currentTimeMillis()
        val pauseDrainResult = rateLimitDrainer.drain(isStopped = { false }, onTerminalFailure = {})
        val pauseElapsed = System.currentTimeMillis() - pStart
        pauser.join()

        assertEquals(TransferDrainResult.COMPLETED, pauseDrainResult)
        assertEquals(TransferState.PAUSED, transferDao.byId(t2.id)!!.state)
        assertTrue("Backoff pause took too long: ${pauseElapsed}ms", pauseElapsed < 1_000L)
    }

    @Test
    fun `PartUploader enforces global semaphore cap of 4 across concurrent multi-part uploads`() = runBlocking {
        val size = 3L * FileParts.PART_SIZE + 1024L // 4 parts per file
        val f1 = File(tempDir, "multi1.bin").also { RandomAccessFile(it, "rw").use { raf -> raf.setLength(size) } }
        val f2 = File(tempDir, "multi2.bin").also { RandomAccessFile(it, "rw").use { raf -> raf.setLength(size) } }
        val e1 = localFileEntity("f-multi-1", f1).copy(sizeBytes = size)
        val e2 = localFileEntity("f-multi-2", f2).copy(sizeBytes = size)
        fileDao.upsert(e1)
        fileDao.upsert(e2)

        val activeUploads = AtomicInteger(0)
        val peakConcurrent = AtomicInteger(0)
        val seq = AtomicInteger(0)

        val countingTelegram = object : TelegramClient by unused() {
            override fun uploadDocument(
                chatId: Long,
                localPath: String,
                fileName: String,
                mimeType: String,
                caption: String,
                thumbnailPath: String?
            ): Flow<TelegramUploadEvent> = flow {
                val nowActive = activeUploads.incrementAndGet()
                peakConcurrent.updateAndGet { prev -> maxOf(prev, nowActive) }
                try {
                    delay(40L)
                    val id = seq.incrementAndGet()
                    emit(
                        TelegramUploadEvent.Completed(
                            RemoteDocument(
                                chatId = chatId,
                                messageId = 5000L + id,
                                remoteFileId = "rf-$id",
                                uniqueFileId = "ru-$id",
                                fileName = fileName,
                                mimeType = mimeType,
                                sizeBytes = File(localPath).length(),
                                caption = caption,
                                dateSeconds = 100
                            )
                        )
                    )
                } finally {
                    activeUploads.decrementAndGet()
                }
            }
        }

        val uploader = newPartUploader(countingTelegram)
        val m1 = RemoteFileManifest(
            fileId = e1.id,
            name = e1.name,
            folderPath = "",
            mimeType = e1.mimeType,
            sizeBytes = size,
            contentHash = "h1",
            createdAt = 1L,
            modifiedAt = 1L
        )
        val m2 = RemoteFileManifest(
            fileId = e2.id,
            name = e2.name,
            folderPath = "",
            mimeType = e2.mimeType,
            sizeBytes = size,
            contentHash = "h2",
            createdAt = 1L,
            modifiedAt = 1L
        )

        val results = listOf(
            async { uploader.upload(e1, f1, TEST_CHAT, m1, encrypt = false).toList() },
            async { uploader.upload(e2, f2, TEST_CHAT, m2, encrypt = false).toList() }
        ).awaitAll()

        assertTrue(results[0].last() is PartUploadEvent.Completed)
        assertTrue(results[1].last() is PartUploadEvent.Completed)
        assertTrue(
            "Peak concurrent part uploads (${peakConcurrent.get()}) exceeded global limit ${PartUploader.MAX_GLOBAL_PART_UPLOADS}",
            peakConcurrent.get() <= PartUploader.MAX_GLOBAL_PART_UPLOADS
        )
        assertEquals(4, filePartDao.partsOf(e1.id).size)
        assertEquals(4, filePartDao.partsOf(e2.id).size)
    }

    @Test
    fun `TransferRepositoryImpl retry clears stage, speedBytesPerSecond, telegramFileId, and completedAt`() = runBlocking {
        val file = remoteFileEntity("f-retry", sizeBytes = 100L)
        fileDao.upsert(file)
        transferDao.upsert(
            TransferEntity(
                id = "t-retry",
                type = TransferType.DOWNLOAD,
                fileId = file.id,
                displayName = file.name,
                localPath = null,
                chatId = TEST_CHAT,
                messageId = null,
                remoteFileId = file.remoteFileId,
                telegramFileId = 777,
                sizeBytes = 100L,
                transferredBytes = 80L,
                state = TransferState.FAILED,
                priority = 0,
                errorMessage = "Timed out",
                backupSessionId = null,
                speedBytesPerSecond = 12345L,
                stage = TransferStage.JOINING,
                createdAt = 1L,
                updatedAt = 2L,
                completedAt = 99L
            )
        )

        val repo = TransferRepositoryImpl(
            transferDao = transferDao,
            fileDao = fileDao,
            telegramClient = unused(),
            transferScheduler = object : TransferScheduler {
                override fun kick(allowMetered: Boolean) = Unit
                override fun rekick(allowMetered: Boolean) = Unit
            },
            settingsRepository = FakeSettings(UserPreferences(storageChatId = TEST_CHAT)),
            validateUpload = ValidateUploadUseCase(),
            storageInspector = StorageInspector(storagePaths()),
            backupSessionTracker = NoOpBackupSessionTracker()
        )

        repo.retry("t-retry")

        val retried = transferDao.byId("t-retry")!!
        assertEquals(TransferState.QUEUED, retried.state)
        assertEquals(0L, retried.transferredBytes)
        assertEquals(0L, retried.speedBytesPerSecond)
        assertNull(retried.stage)
        assertNull(retried.telegramFileId)
        assertNull(retried.completedAt)
        assertNull(retried.errorMessage)
    }

    private fun storagePaths() = object : AppStoragePaths {
        override val filesDir: File = File(tempDir, "files").apply { mkdirs() }
        override val cacheDir: File = File(tempDir, "cache").apply { mkdirs() }
        override val externalCacheDir: File? = null
        override val externalStorageRoot: File? = null
    }

    private fun testDispatchers() = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.Default
    }

    private fun newPartUploader(telegramClient: TelegramClient): PartUploader {
        val paths = storagePaths()
        val codec = ManifestCodec(StreamCrypto(), unused<WrappedKeyRepository>())
        val thumbStore = object : ThumbnailStore {
            override suspend fun thumbnailBytes(fileId: String): ByteArray? = null
            override suspend fun uploadThumbnailFile(fileId: String): File? = null
        }
        return PartUploader(
            storagePaths = paths,
            telegramClient = telegramClient,
            filePartDao = filePartDao,
            manifestCodec = codec,
            streamCrypto = StreamCrypto(),
            wrappedKeyRepository = unused(),
            thumbnailStore = thumbStore,
            dispatchers = testDispatchers(),
            apkIconUploader = ThumbnailSidecarUploader(
                telegramClient,
                unused(),
                StreamCrypto(),
                thumbStore,
                paths
            )
        )
    }

    private fun newExecutor(
        telegramClient: TelegramClient,
        settings: FakeSettings = FakeSettings(UserPreferences(storageChatId = TEST_CHAT)),
        downloadWriter: DownloadWriter = unused(),
        thumbnailStore: ThumbnailStore = object : ThumbnailStore {
            override suspend fun thumbnailBytes(fileId: String): ByteArray? = null
            override suspend fun uploadThumbnailFile(fileId: String): File? = null
        },
        thumbnailMemoryCache: ThumbnailMemoryCache = object : ThumbnailMemoryCache {
            override fun remove(fileId: String) = Unit
            override fun clear() = Unit
        },
        stallTimeoutMs: Long = 180_000L,
        controlPollMs: Long = 50L
    ): TransferExecutor {
        val paths = storagePaths()
        val codec = ManifestCodec(StreamCrypto(), unused<WrappedKeyRepository>())
        val importer = object : FileImporter by unused() {
            override fun isStaged(path: String): Boolean = false
        }
        val deleter = object : LocalCopyDeleter {
            override fun delete(paths: List<String>): LocalCleanup = LocalCleanup(deletedCount = 0)
            override fun isGone(path: String): Boolean = false
        }
        return TransferExecutor(
            messages = namedErrorMessages(),
            storagePaths = paths,
            telegramClient = telegramClient,
            transferDao = transferDao,
            fileDao = fileDao,
            backupDao = database.backupDao(),
            manifestCodec = codec,
            folderPathResolver = FolderPathResolver(
                database.folderDao(),
                ActiveChannel(settings),
                database.folderTombstoneDao()
            ),
            thumbnailStore = thumbnailStore,
            streamCrypto = StreamCrypto(),
            wrappedKeyRepository = unused(),
            downloadWriter = downloadWriter,
            fileImporter = importer,
            settingsRepository = settings,
            filePartDao = filePartDao,
            partUploader = newPartUploader(telegramClient),
            partDownloader = PartDownloader(
                paths,
                telegramClient,
                filePartDao,
                StreamCrypto(),
                unused(),
                testDispatchers()
            ),
            apkIconUploader = ThumbnailSidecarUploader(
                telegramClient,
                unused(),
                StreamCrypto(),
                thumbnailStore,
                paths
            ),
            localCopyDeleter = deleter,
            thumbnailMemoryCache = thumbnailMemoryCache,
            stallTimeoutMs = stallTimeoutMs,
            controlPollMs = controlPollMs
        )
    }

    private fun newDrainer(
        settings: FakeSettings,
        telegramClient: TelegramClient = unused()
    ): TransferQueueDrainer = TransferQueueDrainer(
        transferDao = transferDao,
        fileDao = fileDao,
        transferExecutor = newExecutor(telegramClient, settings = settings),
        backupSessionTracker = NoOpBackupSessionTracker(),
        settingsRepository = settings,
        networkMonitor = FakeNetworkMonitor(NetworkStatus.UNMETERED),
        powerMonitor = FakePowerMonitor(true),
        backupResumeScheduler = RecordingBackupResumeScheduler()
    )

    private fun localFileEntity(
        id: String,
        file: File,
        mimeType: String = "application/octet-stream",
        category: FileCategory = FileCategory.OTHER
    ) = FileEntity(
        id = id,
        folderId = null,
        name = file.name,
        sizeBytes = file.length(),
        mimeType = mimeType,
        category = category,
        localPath = file.absolutePath,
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

    private fun remoteFileEntity(id: String, sizeBytes: Long) = FileEntity(
        id = id,
        folderId = null,
        name = "$id.bin",
        sizeBytes = sizeBytes,
        mimeType = "application/octet-stream",
        category = FileCategory.OTHER,
        localPath = null,
        contentHash = null,
        chatId = TEST_CHAT,
        messageId = 42L,
        remoteFileId = "rf-$id",
        remoteUniqueId = "ru-$id",
        backupState = BackupState.BACKED_UP,
        createdAt = 1L,
        modifiedAt = 1L,
        addedAt = 1L
    )

    private fun transferEntity(
        id: String,
        fileId: String,
        type: TransferType,
        state: TransferState,
        sizeBytes: Long
    ) = TransferEntity(
        id = id,
        type = type,
        fileId = fileId,
        displayName = fileId,
        localPath = null,
        chatId = TEST_CHAT,
        messageId = null,
        remoteFileId = null,
        sizeBytes = sizeBytes,
        state = state,
        createdAt = 1L,
        updatedAt = 1L
    )
}
