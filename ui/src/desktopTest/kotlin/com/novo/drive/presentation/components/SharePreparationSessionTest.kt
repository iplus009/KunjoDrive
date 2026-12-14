package com.novo.drive.presentation.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.dispatchers.DispatcherProvider
import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.core.files.ShareFilePreparer
import com.novo.drive.core.files.ShareTempCleanup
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
import com.novo.drive.data.local.dao.FilePartDao
import com.novo.drive.data.local.entity.FilePartEntity
import com.novo.drive.domain.model.BackupState
import com.novo.drive.domain.model.Country
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.domain.model.LinkMetadata
import com.novo.drive.presentation.common.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalTestApi::class)
class SharePreparationSessionTest {

    @get:Rule
    val rule = createComposeRule()

    private lateinit var rootDir: File
    private lateinit var storagePaths: AppStoragePaths

    @Before
    fun setUp() {
        rootDir = Files.createTempDirectory("share-session-test").toFile()
        storagePaths = object : AppStoragePaths {
            override val filesDir: File = File(rootDir, "files").apply { mkdirs() }
            override val cacheDir: File = File(rootDir, "cache").apply { mkdirs() }
            override val externalCacheDir: File? = null
            override val externalStorageRoot: File? = null
        }
    }

    @After
    fun tearDown() {
        rootDir.deleteRecursively()
    }

    @Test
    fun `local files emit share request immediately with idle state`() = runBlocking {
        withTimeout(5.seconds) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val localFile = File(rootDir, "note.txt").apply { writeText("hi") }
                val preparer = createPreparer { flow {} }
                val messages = mutableListOf<UiText>()
                val session = SharePreparationSession(preparer, scope) { messages += it }

                session.share(
                    listOf(
                        sampleFile(
                            id = "1",
                            name = "note.txt",
                            mimeType = "text/plain",
                            localPath = localFile.absolutePath
                        )
                    )
                )

                val request = session.requests.first()
                assertEquals(listOf(localFile.absolutePath), request.paths)
                assertEquals("text/plain", request.mimeType)
                assertEquals(SharePreparationState.Idle, session.state.value)
                assertTrue(messages.isEmpty())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `cloud file shows preparing state and cancel cleans temp files and resets state`() = runBlocking {
        withTimeout(5.seconds) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val started = CompletableDeferred<Unit>()
                val cancelled = CompletableDeferred<Unit>()
                val preparer = createPreparer {
                    flow {
                        emit(TelegramDownloadEvent.Progress(1024L, 4096L))
                        started.complete(Unit)
                        try {
                            awaitCancellation()
                        } finally {
                            cancelled.complete(Unit)
                        }
                    }
                }
                val session = SharePreparationSession(preparer, scope) {}

                session.share(
                    listOf(
                        sampleFile(
                            id = "2",
                            name = "cloud-photo.png",
                            mimeType = "image/png",
                            localPath = null,
                            remoteFileId = "remote-2",
                            chatId = 1L,
                            messageId = 2L,
                            sizeBytes = 4096L
                        )
                    )
                )

                started.await()
                val preparing = session.state.first { it is SharePreparationState.Preparing }
                    as SharePreparationState.Preparing
                assertEquals("cloud-photo.png", preparing.fileName)

                session.cancel()
                cancelled.await()
                assertEquals(SharePreparationState.Idle, session.state.value)
                val shareDir = ShareTempCleanup.shareDir(storagePaths.cacheDir)
                assertTrue(shareDir.walkTopDown().filter { it != shareDir }.toList().isEmpty())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `SharePreparationDialog renders file name progress and cancel button`() {
        var cancelled = 0
        rule.mainClock.autoAdvance = false
        rule.setContent {
            MaterialTheme {
                SharePreparationDialog(
                    state = SharePreparationState.Preparing(
                        fileIndex = 0,
                        totalFiles = 2,
                        fileName = "presentation.pdf",
                        bytesTransferred = 512L,
                        bytesTotal = 1024L
                    ),
                    onCancel = { cancelled++ }
                )
            }
        }
        rule.mainClock.advanceTimeByFrame()

        rule.onNodeWithText("Preparing to share").assertIsDisplayed()
        rule.onNodeWithText("presentation.pdf").assertIsDisplayed()
        rule.onNodeWithText("File 1 of 2").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        rule.mainClock.advanceTimeByFrame()
        assertEquals(1, cancelled)
    }

    private fun createPreparer(
        onDownload: (String) -> Flow<TelegramDownloadEvent>
    ): ShareFilePreparer {
        val client = FakeTelegramClient(onDownload)
        val crypto = StreamCrypto()
        val keyRepo = object : WrappedKeyRepository {
            override fun exists(name: String): Boolean = false
            override fun get(name: String): ByteArray? = null
            override fun getOrCreate(name: String, sizeBytes: Int): ByteArray = error("unused")
            override fun wasRecreated(name: String): Boolean = false
            override fun store(name: String, key: ByteArray) = Unit
        }
        val filePartDao = object : FilePartDao {
            override suspend fun upsert(part: FilePartEntity) = Unit
            override suspend fun partsOf(fileId: String): List<FilePartEntity> = emptyList()
            override suspend fun partsOfAll(fileIds: List<String>): List<FilePartEntity> = emptyList()
            override suspend fun countOf(fileId: String): Int = 0
            override suspend fun deleteFor(fileIds: List<String>) = Unit
            override suspend fun byRemoteUniqueId(uniqueId: String): FilePartEntity? = null
        }
        val dispatchers = object : DispatcherProvider {
            override val io: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.Default
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
        }
        val partDownloader = PartDownloader(
            storagePaths = storagePaths,
            telegramClient = client,
            filePartDao = filePartDao,
            streamCrypto = crypto,
            wrappedKeyRepository = keyRepo,
            dispatchers = dispatchers
        )
        return ShareFilePreparer(
            storagePaths = storagePaths,
            telegramClient = client,
            partDownloader = partDownloader,
            filePartDao = filePartDao,
            streamCrypto = crypto,
            wrappedKeyRepository = keyRepo,
            dispatchers = dispatchers
        )
    }

    private class FakeTelegramClient(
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

    private fun sampleFile(
        id: String,
        name: String,
        mimeType: String,
        localPath: String?,
        remoteFileId: String? = null,
        chatId: Long? = null,
        messageId: Long? = null,
        sizeBytes: Long = 100L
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
        isEncrypted = false,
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
