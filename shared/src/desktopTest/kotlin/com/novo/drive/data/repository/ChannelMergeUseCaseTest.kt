package com.novo.drive.data.repository

import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.dispatchers.DispatcherProvider
import com.novo.drive.core.telegram.RemoteDocument
import com.novo.drive.core.telegram.RemoteDocumentPage
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramDownloadEvent
import com.novo.drive.core.telegram.TelegramException
import com.novo.drive.core.telegram.TelegramUploadEvent
import com.novo.drive.data.local.entity.StorageChannelEntity
import com.novo.drive.data.remote.telegram.FolderStateCodec
import com.novo.drive.data.remote.telegram.RemoteFileManifest
import com.novo.drive.data.remote.telegram.RemoteFolderEntry
import com.novo.drive.data.remote.telegram.RemoteFolderState
import com.novo.drive.domain.model.ChannelMergePhase
import com.novo.drive.domain.model.ChannelMergeProgress
import com.novo.drive.testing.unused
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelMergeUseCaseTest {

    private val harness = SyncHarness()
    private val database = harness.database
    private val channelDao = database.storageChannelDao()
    private val checkpointStore = ChannelMergeCheckpointStore(harness.storagePaths)

    private val dispatchers = object : DispatcherProvider {
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
    }

    @After
    fun tearDown() = harness.close()

    @Test
    fun `FLOOD_WAIT retries after retryAfterSeconds + 1 and applies 350ms pacing`() = runBlocking {
        val src = -10010L
        val dst = -10020L
        val telegram = MergeFakeTelegram()
        telegram.addDocument(src, singleDoc(src, 1L, "doc-1", "u-1", "alpha.txt", fileId = "f-1"))

        var copyAttempts = 0
        telegram.onCopy = { _, _, _ ->
            copyAttempts++
            if (copyAttempts == 1) {
                throw TelegramException(429, "FLOOD_WAIT_7", retryAfterSeconds = 7)
            }
        }

        val delays = mutableListOf<Long>()
        val useCase = newUseCase(telegram).apply {
            delayMs = { ms -> delays += ms }
        }

        val events = useCase.execute(src, dst).toList()
        val done = events.last()

        assertEquals(ChannelMergePhase.COMPLETED, done.phase)
        assertEquals(1, done.copiedFiles)
        assertEquals(0, done.failedFiles)
        assertEquals(2, copyAttempts)
        assertTrue("Expected FLOOD_WAIT delay of 8000ms, got $delays", 8_000L in delays)
        assertTrue("Expected 350ms pacing delay, got $delays", 350L in delays)
        assertTrue(events.any { it.rateLimitWaitSeconds == 8 })
    }

    @Test
    fun `partial multi-part copy failure rolls back copied parts and keeps checkpoint without deleting source`() =
        runBlocking {
            val src = -10011L
            val dst = -10021L
            seedChannels(src, dst)

            val telegram = MergeFakeTelegram()
            telegram.addDocument(src, partDoc(src, 10L, "p0", "up0", "movie.mkv.001", "movie-id", partIndex = 0, partCount = 3))
            telegram.addDocument(src, partDoc(src, 11L, "p1", "up1", "movie.mkv.002", "movie-id", partIndex = 1, partCount = 3))
            telegram.addDocument(src, partDoc(src, 12L, "p2", "up2", "movie.mkv.003", "movie-id", partIndex = 2, partCount = 3))

            telegram.onCopy = { _, remoteFileId, _ ->
                if (remoteFileId == "p2") {
                    throw TelegramException(500, "part copy exploded")
                }
            }

            val useCase = newUseCase(telegram).apply {
                paceDelayMs = 0L
                delayMs = {}
            }

            val done = useCase.execute(src, dst, deleteSourceAfterMerge = true).toList().last()

            assertEquals(ChannelMergePhase.COMPLETED, done.phase)
            assertEquals(0, done.copiedFiles)
            assertEquals(1, done.failedFiles)
            assertFalse(done.sourceDeleted)
            assertTrue("Source must never be deleted when failedFiles > 0", telegram.deletedChannels.isEmpty())
            assertEquals(2, telegram.deletedTargetMessages.size)
            assertTrue("Target channel should have zero remaining copied parts after rollback", telegram.docsIn(dst).isEmpty())
            assertNotNull("Checkpoint must remain on disk for retry", checkpointStore.load(src, dst))
        }

    @Test
    fun `resume from JSON checkpoint skips completed files without duplicates and deletes checkpoint on completion`() =
        runBlocking {
            val src = -10012L
            val dst = -10022L
            seedChannels(src, dst)

            val telegram = MergeFakeTelegram()
            telegram.addDocument(src, singleDoc(src, 1L, "r1", "u1", "one.txt", fileId = "f-1", hash = "h-1"))
            telegram.addDocument(src, singleDoc(src, 2L, "r2", "u2", "two.txt", fileId = "f-2", hash = "h-2"))
            telegram.addDocument(src, singleDoc(src, 3L, "r3", "u3", "three.txt", fileId = "f-3", hash = "h-3"))

            var failSecond = true
            telegram.onCopy = { _, remoteFileId, _ ->
                if (failSecond && remoteFileId == "r2") {
                    throw TelegramException(500, "transient failure")
                }
            }

            val useCase = newUseCase(telegram).apply {
                paceDelayMs = 0L
                delayMs = {}
            }

            // Pass 1: f-1 succeeds, f-2 fails, f-3 succeeds -> 2 copied, 1 failed
            val pass1 = useCase.execute(src, dst, deleteSourceAfterMerge = true).toList().last()
            assertEquals(2, pass1.copiedFiles)
            assertEquals(1, pass1.failedFiles)
            assertFalse(pass1.sourceDeleted)
            val saved = checkpointStore.load(src, dst)
            assertNotNull(saved)
            assertEquals(setOf("file:f-1", "file:f-3"), saved!!.completedUnitKeys)
            assertEquals(1, checkpointStore.observePending().first().size)

            // Pass 2 (resume): clear failure, track copied remoteFileIds
            failSecond = false
            telegram.copiedRemoteIds.clear()
            val pass2 = useCase.execute(src, dst, deleteSourceAfterMerge = false).toList().last()

            assertTrue(pass2.resumedFromCheckpoint)
            assertEquals(3, pass2.copiedFiles)
            assertEquals(0, pass2.failedFiles)
            assertEquals(listOf("r2"), telegram.copiedRemoteIds)
            assertNull("Checkpoint should be deleted once all files succeed", checkpointStore.load(src, dst))
            assertTrue(checkpointStore.observePending().first().isEmpty())
        }

    @Test
    fun `deduplicates by fileId, contentHash, and uniqueFileId`() = runBlocking {
        val src = -10013L
        val dst = -10023L
        val telegram = MergeFakeTelegram()

        // Existing target files
        telegram.addDocument(dst, singleDoc(dst, 100L, "tr1", "tu-1", "existing1.txt", fileId = "same-file-id", hash = "ha"))
        telegram.addDocument(dst, singleDoc(dst, 101L, "tr2", "tu-2", "existing2.txt", fileId = "other-id", hash = "same-hash"))
        telegram.addDocument(dst, singleDoc(dst, 102L, "tr3", "same-unique-id", "existing3.txt", fileId = "other-id-2", hash = "hc"))

        // Source files: 3 duplicates + 1 fresh file
        telegram.addDocument(src, singleDoc(src, 1L, "sr1", "su-1", "dup-by-fileid.txt", fileId = "same-file-id", hash = "hx"))
        telegram.addDocument(src, singleDoc(src, 2L, "sr2", "su-2", "dup-by-hash.txt", fileId = "new-fid-2", hash = "same-hash"))
        telegram.addDocument(src, singleDoc(src, 3L, "sr3", "same-unique-id", "dup-by-unique.txt", fileId = "new-fid-3", hash = "hy"))
        telegram.addDocument(src, singleDoc(src, 4L, "sr4", "su-4", "fresh.txt", fileId = "fresh-fid", hash = "fresh-hash"))

        val useCase = newUseCase(telegram).apply {
            paceDelayMs = 0L
            delayMs = {}
        }

        val done = useCase.execute(src, dst).toList().last()
        assertEquals(4, done.totalFiles)
        assertEquals(1, done.copiedFiles)
        assertEquals(3, done.skippedDuplicates)
        assertEquals(0, done.failedFiles)
        assertEquals(listOf("sr4"), telegram.copiedRemoteIds)
    }

    @Test
    fun `deleteSourceAfterMerge deletes source only when failedFiles is 0 and channels size is greater than 1`() =
        runBlocking {
            val src = -10014L
            val dst = -10024L
            val telegram = MergeFakeTelegram()
            telegram.addDocument(src, singleDoc(src, 1L, "r1", "u1", "a.txt", fileId = "f-1"))

            // Only 1 channel in DAO -> must NOT delete source
            channelDao.upsert(StorageChannelEntity(chatId = src, title = "Only Drive", addedAt = 1L, lastOpenedAt = 0L))
            val useCase = newUseCase(telegram).apply {
                paceDelayMs = 0L
                delayMs = {}
            }
            val singleChannelDone = useCase.execute(src, dst, deleteSourceAfterMerge = true).toList().last()
            assertFalse(singleChannelDone.sourceDeleted)
            assertTrue(telegram.deletedChannels.isEmpty())

            // Now add second channel -> 2 channels + 0 failures + deleteSourceAfterMerge = true -> deletes source
            channelDao.upsert(StorageChannelEntity(chatId = dst, title = "Target Drive", addedAt = 2L, lastOpenedAt = 0L))
            val twoChannelDone = useCase.execute(src, dst, deleteSourceAfterMerge = true).toList().last()
            assertTrue(twoChannelDone.sourceDeleted)
            assertEquals(listOf(src), telegram.deletedChannels)
        }

    @Test
    fun `FolderStateSynchronizer mergeRemoteStates merges source and target folders and guards upload completion`() =
        runBlocking {
            val src = -10015L
            val dst = -10025L
            val telegram = MergeFakeTelegram()
            telegram.addFolderState(
                src,
                messageId = 900L,
                state = RemoteFolderState(
                    folders = listOf(
                        RemoteFolderEntry(id = "src-photos", name = "Photos", createdAt = 10L, modifiedAt = 10L, changedAt = 10L),
                        RemoteFolderEntry(id = "src-docs", name = "Docs", createdAt = 20L, modifiedAt = 20L, changedAt = 20L)
                    )
                )
            )
            telegram.addFolderState(
                dst,
                messageId = 950L,
                state = RemoteFolderState(
                    folders = listOf(
                        RemoteFolderEntry(id = "dst-photos", name = "Photos", createdAt = 5L, modifiedAt = 5L, changedAt = 5L)
                    )
                )
            )

            val synchronizer = FolderStateSynchronizer(
                storagePaths = harness.storagePaths,
                telegramClient = telegram,
                folderDao = database.folderDao(),
                tombstoneDao = database.folderTombstoneDao(),
                settingsRepository = harness.settings,
                streamCrypto = StreamCrypto(),
                wrappedKeyRepository = unused<WrappedKeyRepository>(),
                folderMerger = harness.folderMerger
            )

            val count = synchronizer.mergeRemoteStates(src, dst)
            assertEquals(2, count)
            assertEquals(listOf(950L), telegram.deletedTargetMessages)

            val uploaded = telegram.uploadedStates.last()
            assertEquals(setOf("Photos", "Docs"), uploaded.folders.map { it.name }.toSet())
            assertEquals(1, uploaded.folders.count { it.name == "Photos" })

            // Verify upload without Completed throws and does not delete existing state docs
            telegram.deletedTargetMessages.clear()
            telegram.omitUploadCompleted = true
            val failure = runCatching { synchronizer.mergeRemoteStates(src, dst) }
            assertTrue(failure.isFailure)
            assertTrue(telegram.deletedTargetMessages.isEmpty())
        }

    private suspend fun seedChannels(src: Long, dst: Long) {
        channelDao.upsert(StorageChannelEntity(chatId = src, title = "Source", addedAt = 1L, lastOpenedAt = 0L))
        channelDao.upsert(StorageChannelEntity(chatId = dst, title = "Target", addedAt = 2L, lastOpenedAt = 0L))
    }

    private fun newUseCase(telegram: MergeFakeTelegram): ChannelMergeUseCase {
        val synchronizer = FolderStateSynchronizer(
            storagePaths = harness.storagePaths,
            telegramClient = telegram,
            folderDao = database.folderDao(),
            tombstoneDao = database.folderTombstoneDao(),
            settingsRepository = harness.settings,
            streamCrypto = StreamCrypto(),
            wrappedKeyRepository = unused<WrappedKeyRepository>(),
            folderMerger = harness.folderMerger
        )
        return ChannelMergeUseCase(
            telegramClient = telegram,
            manifestCodec = harness.codec,
            folderStateSynchronizer = synchronizer,
            checkpointStore = checkpointStore,
            channelDao = channelDao,
            pendingDeleteDao = database.pendingDeleteDao(),
            dispatchers = dispatchers
        )
    }

    private fun singleDoc(
        chatId: Long,
        messageId: Long,
        remoteFileId: String,
        uniqueFileId: String,
        name: String,
        fileId: String,
        hash: String? = null
    ): RemoteDocument {
        val manifest = RemoteFileManifest(
            fileId = fileId,
            name = name,
            folderPath = "",
            mimeType = "text/plain",
            sizeBytes = 128L,
            contentHash = hash,
            createdAt = 1_000L,
            modifiedAt = 1_000L
        )
        return RemoteDocument(
            chatId = chatId,
            messageId = messageId,
            remoteFileId = remoteFileId,
            uniqueFileId = uniqueFileId,
            fileName = name,
            mimeType = "text/plain",
            sizeBytes = 128L,
            caption = harness.caption(manifest),
            dateSeconds = 100
        )
    }

    private fun partDoc(
        chatId: Long,
        messageId: Long,
        remoteFileId: String,
        uniqueFileId: String,
        name: String,
        fileId: String,
        partIndex: Int,
        partCount: Int
    ): RemoteDocument {
        val manifest = RemoteFileManifest(
            version = RemoteFileManifest.PART_VERSION,
            fileId = fileId,
            name = name.substringBeforeLast('.'),
            folderPath = "",
            mimeType = "video/x-matroska",
            sizeBytes = 100_000L,
            createdAt = 1_000L,
            modifiedAt = 1_000L,
            partCount = partCount,
            partIndex = partIndex,
            partOffset = partIndex * 32_000L,
            partSize = 32_000L
        )
        return RemoteDocument(
            chatId = chatId,
            messageId = messageId,
            remoteFileId = remoteFileId,
            uniqueFileId = uniqueFileId,
            fileName = name,
            mimeType = "video/x-matroska",
            sizeBytes = 32_000L,
            caption = harness.caption(manifest),
            dateSeconds = 100
        )
    }

    private inner class MergeFakeTelegram : TelegramClient by unused() {
        private val byChat = mutableMapOf<Long, MutableList<RemoteDocument>>()
        private val storedFiles = mutableMapOf<String, File>()
        private var nextMessageId = 5_000L

        var onCopy: suspend (chatId: Long, remoteFileId: String, caption: String) -> Unit = { _, _, _ -> }
        val copiedRemoteIds = mutableListOf<String>()
        val deletedTargetMessages = mutableListOf<Long>()
        val deletedChannels = mutableListOf<Long>()
        val uploadedStates = mutableListOf<RemoteFolderState>()
        var omitUploadCompleted = false

        fun addDocument(chatId: Long, doc: RemoteDocument) {
            byChat.getOrPut(chatId) { mutableListOf() } += doc
        }

        fun docsIn(chatId: Long): List<RemoteDocument> = byChat[chatId].orEmpty()

        fun addFolderState(chatId: Long, messageId: Long, state: RemoteFolderState) {
            val file = File(harness.storagePaths.cacheDir, "state-$chatId-$messageId.json").apply {
                writeText(FolderStateCodec.encode(state))
            }
            val remoteFileId = "state-rf-$chatId-$messageId"
            storedFiles[remoteFileId] = file
            addDocument(
                chatId,
                RemoteDocument(
                    chatId = chatId,
                    messageId = messageId,
                    remoteFileId = remoteFileId,
                    uniqueFileId = "state-u-$chatId-$messageId",
                    fileName = RemoteFolderState.FILE_NAME,
                    mimeType = "application/json",
                    sizeBytes = file.length(),
                    caption = RemoteFolderState.MARKER,
                    dateSeconds = 100
                )
            )
        }

        override suspend fun fetchDocuments(
            chatId: Long,
            fromMessageId: Long,
            limit: Int
        ): RemoteDocumentPage {
            val docs = byChat[chatId].orEmpty()
                .sortedByDescending { it.messageId }
                .filter { fromMessageId == 0L || it.messageId < fromMessageId }
                .take(limit)
            return RemoteDocumentPage(
                documents = docs,
                nextFromMessageId = docs.lastOrNull()?.messageId ?: 0L
            )
        }

        override suspend fun copyDocument(
            chatId: Long,
            remoteFileId: String,
            fileName: String,
            mimeType: String,
            caption: String
        ): RemoteDocument {
            onCopy(chatId, remoteFileId, caption)
            copiedRemoteIds += remoteFileId
            val msgId = nextMessageId++
            val copied = RemoteDocument(
                chatId = chatId,
                messageId = msgId,
                remoteFileId = "copied-$remoteFileId-$msgId",
                uniqueFileId = "copied-unique-$remoteFileId-$msgId",
                fileName = fileName,
                mimeType = mimeType,
                sizeBytes = 128L,
                caption = caption,
                dateSeconds = 200
            )
            addDocument(chatId, copied)
            return copied
        }

        override fun downloadDocument(remoteFileId: String): Flow<TelegramDownloadEvent> {
            val file = storedFiles[remoteFileId] ?: return flowOf()
            return flowOf(TelegramDownloadEvent.Completed(file.absolutePath, file.length()))
        }

        override fun uploadDocument(
            chatId: Long,
            localPath: String,
            fileName: String,
            mimeType: String,
            caption: String,
            thumbnailPath: String?
        ): Flow<TelegramUploadEvent> {
            val content = File(localPath).readText()
            if (fileName == RemoteFolderState.FILE_NAME) {
                uploadedStates += FolderStateCodec.decode(content)
            }
            if (omitUploadCompleted) {
                return flowOf(TelegramUploadEvent.Progress(0L, content.length.toLong()))
            }
            val msgId = nextMessageId++
            val doc = RemoteDocument(
                chatId = chatId,
                messageId = msgId,
                remoteFileId = "uploaded-$msgId",
                uniqueFileId = "uploaded-u-$msgId",
                fileName = fileName,
                mimeType = mimeType,
                sizeBytes = content.length.toLong(),
                caption = caption,
                dateSeconds = 200
            )
            addDocument(chatId, doc)
            return flowOf(TelegramUploadEvent.Completed(doc))
        }

        override suspend fun deleteMessages(chatId: Long, messageIds: List<Long>) {
            deletedTargetMessages += messageIds
            byChat[chatId]?.removeAll { it.messageId in messageIds }
        }

        override suspend fun deleteStorageChannel(chatId: Long) {
            deletedChannels += chatId
        }
    }
}
