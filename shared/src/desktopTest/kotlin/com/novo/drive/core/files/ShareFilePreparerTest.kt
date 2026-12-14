package com.novo.drive.core.files

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.novo.drive.core.crypto.CryptoKeys
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.dispatchers.DispatcherProvider
import com.novo.drive.core.telegram.MessageChange
import com.novo.drive.core.telegram.RemoteDocument
import com.novo.drive.core.telegram.RemoteDocumentPage
import com.novo.drive.core.telegram.StorageChannel
import com.novo.drive.core.telegram.TelegramAuthState
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramConnectionState
import com.novo.drive.core.telegram.TelegramCredentials
import com.novo.drive.core.telegram.TelegramDownloadEvent
import com.novo.drive.core.telegram.TelegramFileInfo
import com.novo.drive.core.telegram.TelegramLimits
import com.novo.drive.core.telegram.TelegramProxy
import com.novo.drive.core.telegram.TelegramUploadEvent
import com.novo.drive.core.telegram.TelegramUser
import com.novo.drive.core.transfer.PartDownloader
import com.novo.drive.data.local.database.IplusDriveDatabase
import com.novo.drive.data.local.entity.FilePartEntity
import com.novo.drive.domain.model.BackupState
import com.novo.drive.domain.model.Country
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.domain.model.LinkMetadata
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ShareFilePreparerTest {

    private lateinit var rootDir: File
    private lateinit var dbFile: File
    private lateinit var storagePaths: AppStoragePaths
    private lateinit var database: IplusDriveDatabase
    private val streamCrypto = StreamCrypto()
    private val dispatchers = object : DispatcherProvider {
        override val io: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.Default
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
    }

    @Before
    fun setUp() {
        rootDir = Files.createTempDirectory("share-preparer-test").toFile()
        val files = File(rootDir, "files").apply { mkdirs() }
        val cache = File(rootDir, "cache").apply { mkdirs() }
        storagePaths = object : AppStoragePaths {
            override val filesDir: File = files
            override val cacheDir: File = cache
            override val externalCacheDir: File? = null
            override val externalStorageRoot: File? = null
        }
        dbFile = File(rootDir, "test.db")
        database = Room.databaseBuilder<IplusDriveDatabase>(name = dbFile.absolutePath)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
    }

    @After
    fun tearDown() {
        database.close()
        rootDir.deleteRecursively()
    }

    @Test
    fun `local files pass through without download`() = runBlocking {
        val localFile = File(rootDir, "photo.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        var downloadCalls = 0
        val client = FakeDownloadTelegramClient {
            downloadCalls++
            flow { }
        }
        val preparer = createPreparer(client = client, keyRepo = FakeKeyRepo(null))

        val events = preparer.prepare(
            listOf(
                sampleDriveFile(
                    id = "f-local",
                    name = "photo.jpg",
                    mimeType = "image/jpeg",
                    localPath = localFile.absolutePath,
                    sizeBytes = 4L
                )
            )
        ).toList()

        assertEquals(0, downloadCalls)
        assertEquals(1, events.size)
        val completed = events.single() as SharePrepareEvent.Completed
        assertEquals(listOf(localFile.absolutePath), completed.paths)
        assertEquals("image/jpeg", completed.mimeType)
    }

    @Test
    fun `cloud-only unencrypted file downloads to share cache with progress`() = runBlocking {
        val payload = "hello cloud share".encodeToByteArray()
        val tdlibSource = File(rootDir, "tdlib_doc.bin").apply { writeBytes(payload) }
        val client = FakeDownloadTelegramClient { remoteId ->
            assertEquals("remote-1", remoteId)
            flow {
                emit(TelegramDownloadEvent.Progress(5L, payload.size.toLong()))
                emit(TelegramDownloadEvent.Completed(tdlibSource.absolutePath, tdlibSource.length()))
            }
        }
        val preparer = createPreparer(client = client, keyRepo = FakeKeyRepo(null))

        val events = preparer.prepare(
            listOf(
                sampleDriveFile(
                    id = "f-cloud",
                    name = "doc.txt",
                    mimeType = "text/plain",
                    localPath = null,
                    remoteFileId = "remote-1",
                    chatId = 100L,
                    messageId = 200L,
                    sizeBytes = payload.size.toLong(),
                    isEncrypted = false
                )
            )
        ).toList()

        assertTrue(events.any { it is SharePrepareEvent.Progress })
        val completed = events.last() as SharePrepareEvent.Completed
        val staged = File(completed.paths.single())
        assertTrue(staged.exists())
        assertEquals("doc.txt", staged.name)
        assertArrayEquals(payload, staged.readBytes())
        assertEquals("text/plain", completed.mimeType)
    }

    @Test
    fun `cloud-only encrypted file decrypts into share cache and fails when key missing`() = runBlocking {
        val key = ByteArray(32) { (it + 7).toByte() }
        val plaintext = "secret encrypted payload".encodeToByteArray()
        val encryptedFile = File(rootDir, "tdlib_enc.bin")
        encryptedFile.outputStream().use { out ->
            streamCrypto.encryptStream(key, plaintext.inputStream(), out)
        }
        val client = FakeDownloadTelegramClient {
            flow {
                emit(TelegramDownloadEvent.Progress(encryptedFile.length(), encryptedFile.length()))
                emit(TelegramDownloadEvent.Completed(encryptedFile.absolutePath, encryptedFile.length()))
            }
        }

        val cloudEncrypted = sampleDriveFile(
            id = "f-enc",
            name = "secret.pdf",
            mimeType = "application/pdf",
            localPath = null,
            remoteFileId = "remote-enc",
            chatId = 100L,
            messageId = 201L,
            sizeBytes = plaintext.size.toLong(),
            isEncrypted = true
        )

        val missingKeyEvents = createPreparer(client = client, keyRepo = FakeKeyRepo(null))
            .prepare(listOf(cloudEncrypted))
            .toList()
        assertEquals(
            SharePrepareEvent.Failed(ShareFailureReason.KEY_UNAVAILABLE),
            missingKeyEvents.last()
        )

        val okEvents = createPreparer(client = client, keyRepo = FakeKeyRepo(key))
            .prepare(listOf(cloudEncrypted))
            .toList()
        val completed = okEvents.last() as SharePrepareEvent.Completed
        val staged = File(completed.paths.single())
        assertTrue(staged.exists())
        assertArrayEquals(plaintext, staged.readBytes())
    }

    @Test
    fun `cloud-only multi-part encrypted file assembles plaintext into share cache`() = runBlocking {
        val key = ByteArray(32) { (it + 11).toByte() }
        val part0Plain = "first-part-".encodeToByteArray()
        val part1Plain = "second-part".encodeToByteArray()
        val expected = part0Plain + part1Plain

        val part0Enc = File(rootDir, "part0.enc").apply {
            outputStream().use { streamCrypto.encryptStream(key, part0Plain.inputStream(), it) }
        }
        val part1Enc = File(rootDir, "part1.enc").apply {
            outputStream().use { streamCrypto.encryptStream(key, part1Plain.inputStream(), it) }
        }

        database.filePartDao().upsert(
            FilePartEntity(
                fileId = "f-multi",
                partIndex = 0,
                chatId = 100L,
                messageId = 10L,
                remoteFileId = "r-p0",
                remoteUniqueId = "u-p0",
                plainOffset = 0L,
                plainSize = part0Plain.size.toLong(),
                storedSize = part0Enc.length(),
                uploadedAt = 1L
            )
        )
        database.filePartDao().upsert(
            FilePartEntity(
                fileId = "f-multi",
                partIndex = 1,
                chatId = 100L,
                messageId = 11L,
                remoteFileId = "r-p1",
                remoteUniqueId = "u-p1",
                plainOffset = part0Plain.size.toLong(),
                plainSize = part1Plain.size.toLong(),
                storedSize = part1Enc.length(),
                uploadedAt = 2L
            )
        )

        val client = FakeDownloadTelegramClient { remoteId ->
            flow {
                val src = if (remoteId == "r-p0") part0Enc else part1Enc
                emit(TelegramDownloadEvent.Progress(src.length(), src.length()))
                emit(TelegramDownloadEvent.Completed(src.absolutePath, src.length()))
            }
        }
        val preparer = createPreparer(client = client, keyRepo = FakeKeyRepo(key))
        val events = preparer.prepare(
            listOf(
                sampleDriveFile(
                    id = "f-multi",
                    name = "archive.zip",
                    mimeType = "application/zip",
                    localPath = null,
                    remoteFileId = "r-p0",
                    chatId = 100L,
                    messageId = 10L,
                    sizeBytes = expected.size.toLong(),
                    isEncrypted = true
                )
            )
        ).toList()

        val completed = events.last() as SharePrepareEvent.Completed
        val staged = File(completed.paths.single())
        assertTrue(staged.exists())
        assertArrayEquals(expected, staged.readBytes())
        assertFalse(File(storagePaths.cacheDir, "assembly/f-multi").exists())
    }

    @Test
    fun `cancelling prepare mid-download cancels upstream collection and deletes share temp files`() = runBlocking {
        val upstreamStarted = CompletableDeferred<Unit>()
        val upstreamCancelled = CompletableDeferred<Unit>()
        val client = FakeDownloadTelegramClient {
            flow {
                emit(TelegramDownloadEvent.Progress(512L, 4096L))
                upstreamStarted.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    upstreamCancelled.complete(Unit)
                }
            }
        }
        val preparer = createPreparer(client = client, keyRepo = FakeKeyRepo(null))

        val job = launch {
            preparer.prepare(
                listOf(
                    sampleDriveFile(
                        id = "f-cancel",
                        name = "movie.mp4",
                        mimeType = "video/mp4",
                        localPath = null,
                        remoteFileId = "remote-cancel",
                        chatId = 100L,
                        messageId = 202L,
                        sizeBytes = 4096L
                    )
                )
            ).collect {}
        }

        upstreamStarted.await()
        job.cancel()
        job.join()
        upstreamCancelled.await()

        val shareDir = ShareTempCleanup.shareDir(storagePaths.cacheDir)
        val remaining = shareDir.walkTopDown().filter { it != shareDir }.toList()
        assertTrue("Expected partial share_* files to be deleted, found: $remaining", remaining.isEmpty())
    }

    @Test
    fun `cleanupStaleShareFiles removes files older than 24h and preserves active share files`() {
        val now = 1_000_000_000_000L
        val ttl = ShareTempCleanup.DEFAULT_MAX_AGE_MS

        val shareRoot = ShareTempCleanup.shareDir(storagePaths.cacheDir).apply { mkdirs() }
        val staleShareDir = File(shareRoot, "share_old").apply { mkdirs() }
        val staleShareFile = File(staleShareDir, "old.jpg").apply {
            writeText("old")
            setLastModified(now - ttl - 1_000L)
        }
        staleShareDir.setLastModified(now - ttl - 1_000L)

        val freshShareDir = File(shareRoot, "share_new").apply { mkdirs() }
        val freshShareFile = File(freshShareDir, "new.jpg").apply {
            writeText("new")
            setLastModified(now - 60_000L)
        }
        freshShareDir.setLastModified(now - 60_000L)

        val previewsDir = File(storagePaths.cacheDir, "previews").apply { mkdirs() }
        val stalePreviewShare = File(previewsDir, "share_999_doc.pdf").apply {
            writeText("old-preview-share")
            setLastModified(now - ttl - 5_000L)
        }
        val regularPreview = File(previewsDir, "id1-photo.jpg").apply {
            writeText("normal-preview")
            setLastModified(now - ttl - 5_000L)
        }

        ShareTempCleanup.cleanupStaleShareFiles(storagePaths.cacheDir, maxAgeMs = ttl, nowMs = now)

        assertFalse(staleShareFile.exists())
        assertFalse(staleShareDir.exists())
        assertFalse(stalePreviewShare.exists())
        assertTrue(freshShareFile.exists())
        assertTrue("Non-share preview cache file must not be deleted", regularPreview.exists())
    }

    private fun createPreparer(
        client: TelegramClient,
        keyRepo: WrappedKeyRepository
    ): ShareFilePreparer {
        val partDownloader = PartDownloader(
            storagePaths = storagePaths,
            telegramClient = client,
            filePartDao = database.filePartDao(),
            streamCrypto = streamCrypto,
            wrappedKeyRepository = keyRepo,
            dispatchers = dispatchers
        )
        return ShareFilePreparer(
            storagePaths = storagePaths,
            telegramClient = client,
            partDownloader = partDownloader,
            filePartDao = database.filePartDao(),
            streamCrypto = streamCrypto,
            wrappedKeyRepository = keyRepo,
            dispatchers = dispatchers
        )
    }

    private class FakeKeyRepo(private val key: ByteArray?) : WrappedKeyRepository {
        override fun exists(name: String): Boolean = key != null
        override fun get(name: String): ByteArray? = key?.copyOf()
        override fun getOrCreate(name: String, sizeBytes: Int): ByteArray = key?.copyOf() ?: error("No key")
        override fun wasRecreated(name: String): Boolean = false
        override fun store(name: String, key: ByteArray) = Unit
    }

    private class FakeDownloadTelegramClient(
        private val onDownload: (String) -> Flow<TelegramDownloadEvent>
    ) : TelegramClient {
        override val authState: StateFlow<TelegramAuthState> = MutableStateFlow(TelegramAuthState.Ready)
        override val connectionState: StateFlow<TelegramConnectionState> = MutableStateFlow(TelegramConnectionState.READY)
        override fun downloadDocument(remoteFileId: String): Flow<TelegramDownloadEvent> = onDownload(remoteFileId)
        override suspend fun start(credentials: TelegramCredentials) = Unit
        override suspend fun listStorageChannels(knownChatIds: List<Long>): List<StorageChannel> = emptyList()
        override suspend fun createStorageChannel(label: String): StorageChannel = error("unused")
        override suspend fun editDocument(chatId: Long, messageId: Long, localPath: String, caption: String): RemoteDocument = error("unused")
        override suspend fun linkPreview(url: String, withImage: Boolean): LinkMetadata? = null
        override suspend fun renameStorageChannel(chatId: Long, label: String): String = ""
        override suspend fun deleteStorageChannel(chatId: Long) = Unit
        override suspend fun chatExists(chatId: Long): Boolean? = true
        override suspend fun fetchChannelPhoto(chatId: Long): String? = null
        override suspend fun countries(): List<Country> = emptyList()
        override suspend fun detectedCountryCode(): String? = null
        override suspend fun submitPhoneNumber(phoneNumber: String) = Unit
        override suspend fun requestQrCodeAuthentication() = Unit
        override suspend fun restartAuthentication() = Unit
        override suspend fun submitEmailAddress(email: String) = Unit
        override suspend fun submitEmailCode(code: String) = Unit
        override suspend fun submitCode(code: String) = Unit
        override suspend fun submitPassword(password: String) = Unit
        override suspend fun resendCode() = Unit
        override suspend fun logout() = Unit
        override suspend fun getCurrentUser(): TelegramUser = error("unused")
        override suspend fun getLimits(): TelegramLimits = error("unused")
        override suspend fun applyProxy(proxy: TelegramProxy?) = Unit
        override suspend fun testProxy(proxy: TelegramProxy) = Unit
        override suspend fun reconnect() = Unit
        override suspend fun ensureStorageChat(knownChatId: Long?): Long = 1L
        override fun uploadDocument(chatId: Long, localPath: String, fileName: String, mimeType: String, caption: String, thumbnailPath: String?): Flow<TelegramUploadEvent> = error("unused")
        override suspend fun copyDocument(chatId: Long, remoteFileId: String, fileName: String, mimeType: String, caption: String): RemoteDocument = error("unused")
        override suspend fun fetchThumbnail(chatId: Long, messageId: Long): ByteArray? = null
        override suspend fun resolveFile(remoteFileId: String): TelegramFileInfo = error("unused")
        override suspend fun getFileInfo(fileId: Int): TelegramFileInfo = error("unused")
        override suspend fun requestFileRange(fileId: Int, offset: Long, limit: Long) = Unit
        override suspend fun readFilePart(fileId: Int, offset: Long, count: Long): ByteArray = ByteArray(0)
        override suspend fun cancelFileDownload(fileId: Int) = Unit
        override suspend fun clearDownloadedFiles() = Unit
        override fun fileUpdates(fileId: Int): Flow<TelegramFileInfo> = error("unused")
        override suspend fun fetchDocuments(chatId: Long, fromMessageId: Long, limit: Int): RemoteDocumentPage = error("unused")
        override suspend fun getDocument(chatId: Long, messageId: Long): RemoteDocument? = null
        override suspend fun editCaption(chatId: Long, messageId: Long, caption: String) = Unit
        override suspend fun deleteMessages(chatId: Long, messageIds: List<Long>) = Unit
        override fun messageChanges(chatId: Long): Flow<MessageChange> = error("unused")
        override suspend fun openChat(chatId: Long) = Unit
        override suspend fun closeChat(chatId: Long) = Unit
    }

    private fun sampleDriveFile(
        id: String,
        name: String,
        mimeType: String,
        localPath: String?,
        remoteFileId: String? = null,
        chatId: Long? = null,
        messageId: Long? = null,
        sizeBytes: Long = 100L,
        isEncrypted: Boolean = false
    ) = DriveFile(
        id = id,
        folderId = null,
        name = name,
        sizeBytes = sizeBytes,
        mimeType = mimeType,
        category = FileCategory.DOCUMENT,
        localPath = localPath,
        contentHash = null,
        chatId = chatId,
        messageId = messageId,
        remoteFileId = remoteFileId,
        remoteUniqueId = null,
        backupState = BackupState.BACKED_UP,
        isHidden = false,
        isArchived = false,
        isFavorite = false,
        isAvailableOffline = false,
        isEncrypted = isEncrypted,
        width = null,
        height = null,
        durationMs = null,
        trashedAt = null,
        iconFileId = null,
        createdAt = 1L,
        modifiedAt = 1L,
        addedAt = 1L
    )
}
