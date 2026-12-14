package com.novo.drive.data.repository

import com.novo.drive.core.common.AppError
import com.novo.drive.core.common.SafeLog
import com.novo.drive.core.crypto.KeyBackupCodec
import com.novo.drive.core.dispatchers.DispatcherProvider
import com.novo.drive.core.telegram.RemoteDocument
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramException
import com.novo.drive.data.local.dao.PendingDeleteDao
import com.novo.drive.data.local.dao.StorageChannelDao
import com.novo.drive.data.remote.telegram.IndexSnapshotFile
import com.novo.drive.data.remote.telegram.ManifestCodec
import com.novo.drive.data.remote.telegram.RemoteFileManifest
import com.novo.drive.data.remote.telegram.RemoteFolderState
import com.novo.drive.domain.model.ChannelMergeCheckpoint
import com.novo.drive.domain.model.ChannelMergePhase
import com.novo.drive.domain.model.ChannelMergeProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * Resumable, zero-bandwidth server-side channel merge using [TelegramClient.copyDocument] and
 * [FolderStateSynchronizer.mergeRemoteStates].
 */
class ChannelMergeUseCase(
    private val telegramClient: TelegramClient,
    private val manifestCodec: ManifestCodec,
    private val folderStateSynchronizer: FolderStateSynchronizer,
    private val checkpointStore: ChannelMergeCheckpointStore,
    private val channelDao: StorageChannelDao,
    private val pendingDeleteDao: PendingDeleteDao,
    private val dispatchers: DispatcherProvider
) {

    internal var paceDelayMs: Long = DEFAULT_PACE_DELAY_MS
    internal var delayMs: suspend (Long) -> Unit = { ms -> delay(ms) }
    internal var clockMs: () -> Long = { System.currentTimeMillis() }

    fun execute(
        sourceChatId: Long,
        targetChatId: Long,
        deleteSourceAfterMerge: Boolean = false
    ): Flow<ChannelMergeProgress> = flow {
        if (sourceChatId == targetChatId) {
            emit(
                ChannelMergeProgress(
                    sourceChatId = sourceChatId,
                    targetChatId = targetChatId,
                    phase = ChannelMergePhase.FAILED,
                    error = AppError.UnsupportedOperation("Cannot merge a drive into itself")
                )
            )
            return@flow
        }

        val prior = checkpointStore.load(sourceChatId, targetChatId)
        val resumed = prior != null
        val startedAt = prior?.startedAt ?: clockMs()
        var foldersMerged = prior?.foldersMerged ?: false
        var mergedFolderCount = prior?.mergedFolderCount ?: 0

        emit(
            ChannelMergeProgress(
                sourceChatId = sourceChatId,
                targetChatId = targetChatId,
                phase = ChannelMergePhase.SCANNING,
                processedFiles = prior?.completedUnitKeys?.size ?: 0,
                totalFiles = prior?.totalUnits ?: 0,
                copiedFiles = prior?.copiedCount ?: 0,
                skippedDuplicates = prior?.skippedCount ?: 0,
                resumedFromCheckpoint = resumed
            )
        )

        val pendingDeletes: Set<Long>
        val sourceDocs: List<RemoteDocument>
        val targetDocs: List<RemoteDocument>
        try {
            pendingDeletes = pendingDeleteDao.messageIdsIn(sourceChatId).toSet()
            sourceDocs = fetchAllUserDocuments(sourceChatId) { waitSec ->
                emit(
                    ChannelMergeProgress(
                        sourceChatId = sourceChatId,
                        targetChatId = targetChatId,
                        phase = ChannelMergePhase.SCANNING,
                        rateLimitWaitSeconds = waitSec,
                        resumedFromCheckpoint = resumed
                    )
                )
            }.filter { it.messageId !in pendingDeletes }
            targetDocs = fetchAllUserDocuments(targetChatId) { waitSec ->
                emit(
                    ChannelMergeProgress(
                        sourceChatId = sourceChatId,
                        targetChatId = targetChatId,
                        phase = ChannelMergePhase.SCANNING,
                        rateLimitWaitSeconds = waitSec,
                        resumedFromCheckpoint = resumed
                    )
                )
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: TelegramException) {
            emit(
                ChannelMergeProgress(
                    sourceChatId = sourceChatId,
                    targetChatId = targetChatId,
                    phase = ChannelMergePhase.FAILED,
                    resumedFromCheckpoint = resumed,
                    error = e.toAppError()
                )
            )
            return@flow
        }

        val units = groupMergeUnits(sourceDocs)
        val targetUniqueIds = targetDocs
            .mapNotNull { it.uniqueFileId.takeIf(String::isNotBlank) }
            .toMutableSet()
        val targetFileIds = mutableSetOf<String>()
        val targetContentHashes = mutableSetOf<String>()
        for (doc in targetDocs) {
            val manifest = manifestCodec.decode(doc.caption) ?: continue
            manifest.fileId.takeIf(String::isNotBlank)?.let(targetFileIds::add)
            manifest.contentHash?.takeIf(String::isNotBlank)?.let(targetContentHashes::add)
        }
        if (prior != null) {
            targetUniqueIds += prior.copiedTargetUniqueIds
            targetFileIds += prior.copiedTargetFileIds
            targetContentHashes += prior.copiedTargetContentHashes
        }

        val completedUnitKeys = prior?.completedUnitKeys?.toMutableSet() ?: mutableSetOf()
        val failedUnitKeys = prior?.failedUnitKeys?.toMutableSet() ?: mutableSetOf()
        var copiedCount = prior?.copiedCount ?: 0
        var skippedCount = prior?.skippedCount ?: 0
        var failedCount = 0

        fun buildCheckpoint(): ChannelMergeCheckpoint = ChannelMergeCheckpoint(
            sourceChatId = sourceChatId,
            targetChatId = targetChatId,
            startedAt = startedAt,
            updatedAt = clockMs(),
            foldersMerged = foldersMerged,
            mergedFolderCount = mergedFolderCount,
            totalUnits = units.size,
            completedUnitKeys = completedUnitKeys.toSet(),
            failedUnitKeys = failedUnitKeys.toSet(),
            copiedTargetFileIds = targetFileIds.toSet(),
            copiedTargetUniqueIds = targetUniqueIds.toSet(),
            copiedTargetContentHashes = targetContentHashes.toSet(),
            copiedCount = copiedCount,
            skippedCount = skippedCount,
            failedCount = failedCount
        )

        if (!foldersMerged) {
            emit(
                ChannelMergeProgress(
                    sourceChatId = sourceChatId,
                    targetChatId = targetChatId,
                    phase = ChannelMergePhase.MERGING_FOLDERS,
                    processedFiles = completedUnitKeys.size,
                    totalFiles = units.size,
                    copiedFiles = copiedCount,
                    skippedDuplicates = skippedCount,
                    resumedFromCheckpoint = resumed
                )
            )
            try {
                mergedFolderCount = runWithFloodWait(
                    onWait = { waitSec ->
                        emit(
                            ChannelMergeProgress(
                                sourceChatId = sourceChatId,
                                targetChatId = targetChatId,
                                phase = ChannelMergePhase.MERGING_FOLDERS,
                                processedFiles = completedUnitKeys.size,
                                totalFiles = units.size,
                                copiedFiles = copiedCount,
                                skippedDuplicates = skippedCount,
                                rateLimitWaitSeconds = waitSec,
                                resumedFromCheckpoint = resumed
                            )
                        )
                    }
                ) {
                    folderStateSynchronizer.mergeRemoteStates(sourceChatId, targetChatId)
                }
                foldersMerged = true
                checkpointStore.save(buildCheckpoint())
            } catch (c: CancellationException) {
                throw c
            } catch (e: TelegramException) {
                checkpointStore.save(buildCheckpoint())
                emit(
                    ChannelMergeProgress(
                        sourceChatId = sourceChatId,
                        targetChatId = targetChatId,
                        phase = ChannelMergePhase.FAILED,
                        processedFiles = completedUnitKeys.size,
                        totalFiles = units.size,
                        copiedFiles = copiedCount,
                        skippedDuplicates = skippedCount,
                        resumedFromCheckpoint = resumed,
                        error = e.toAppError()
                    )
                )
                return@flow
            }
        } else {
            checkpointStore.save(buildCheckpoint())
        }

        for (unit in units) {
            currentCoroutineContext().ensureActive()
            if (unit.unitKey in completedUnitKeys) continue

            emit(
                ChannelMergeProgress(
                    sourceChatId = sourceChatId,
                    targetChatId = targetChatId,
                    phase = ChannelMergePhase.COPYING_FILES,
                    processedFiles = completedUnitKeys.size + failedCount,
                    totalFiles = units.size,
                    copiedFiles = copiedCount,
                    skippedDuplicates = skippedCount,
                    failedFiles = failedCount,
                    foldersMerged = mergedFolderCount,
                    currentFileName = unit.displayName,
                    resumedFromCheckpoint = resumed
                )
            )

            if (isDuplicate(unit, targetFileIds, targetContentHashes, targetUniqueIds)) {
                skippedCount++
                completedUnitKeys += unit.unitKey
                failedUnitKeys -= unit.unitKey
                checkpointStore.save(buildCheckpoint())
                emit(
                    ChannelMergeProgress(
                        sourceChatId = sourceChatId,
                        targetChatId = targetChatId,
                        phase = ChannelMergePhase.COPYING_FILES,
                        processedFiles = completedUnitKeys.size + failedCount,
                        totalFiles = units.size,
                        copiedFiles = copiedCount,
                        skippedDuplicates = skippedCount,
                        failedFiles = failedCount,
                        foldersMerged = mergedFolderCount,
                        currentFileName = unit.displayName,
                        resumedFromCheckpoint = resumed
                    )
                )
                continue
            }

            if (unit.expectedPartCount > 1 && unit.documents.size < unit.expectedPartCount) {
                failedCount++
                failedUnitKeys += unit.unitKey
                checkpointStore.save(buildCheckpoint())
                continue
            }

            val copiedMessageIds = mutableListOf<Long>()
            val copiedDocs = mutableListOf<RemoteDocument>()
            try {
                for (item in unit.documents) {
                    currentCoroutineContext().ensureActive()
                    val copied = runWithFloodWait(
                        onWait = { waitSec ->
                            emit(
                                ChannelMergeProgress(
                                    sourceChatId = sourceChatId,
                                    targetChatId = targetChatId,
                                    phase = ChannelMergePhase.COPYING_FILES,
                                    processedFiles = completedUnitKeys.size + failedCount,
                                    totalFiles = units.size,
                                    copiedFiles = copiedCount,
                                    skippedDuplicates = skippedCount,
                                    failedFiles = failedCount,
                                    foldersMerged = mergedFolderCount,
                                    currentFileName = unit.displayName,
                                    rateLimitWaitSeconds = waitSec,
                                    resumedFromCheckpoint = resumed
                                )
                            )
                        }
                    ) {
                        telegramClient.copyDocument(
                            chatId = targetChatId,
                            remoteFileId = item.doc.remoteFileId,
                            fileName = item.doc.fileName,
                            mimeType = item.doc.mimeType,
                            caption = item.doc.caption
                        )
                    }
                    copiedMessageIds += copied.messageId
                    copiedDocs += copied
                    if (paceDelayMs > 0L) {
                        delayMs(paceDelayMs)
                    }
                }

                completedUnitKeys += unit.unitKey
                failedUnitKeys -= unit.unitKey
                unit.fileId?.takeIf(String::isNotBlank)?.let(targetFileIds::add)
                unit.contentHash?.takeIf(String::isNotBlank)?.let(targetContentHashes::add)
                unit.documents.forEach { item ->
                    item.doc.uniqueFileId.takeIf(String::isNotBlank)?.let(targetUniqueIds::add)
                }
                copiedDocs.forEach { copied ->
                    copied.uniqueFileId.takeIf(String::isNotBlank)?.let(targetUniqueIds::add)
                }
                copiedCount++
                checkpointStore.save(buildCheckpoint())
            } catch (c: CancellationException) {
                rollbackCopiedMessages(targetChatId, copiedMessageIds)
                checkpointStore.save(buildCheckpoint())
                throw c
            } catch (e: TelegramException) {
                SafeLog.w(TAG, "Copy failed for ${unit.displayName}: ${e.code} ${e.message}")
                rollbackCopiedMessages(targetChatId, copiedMessageIds)
                failedCount++
                failedUnitKeys += unit.unitKey
                checkpointStore.save(buildCheckpoint())
            }
        }

        var sourceDeleted = false
        if (failedCount == 0) {
            checkpointStore.delete(sourceChatId, targetChatId)
            val channelCount = channelDao.all().size
            if (deleteSourceAfterMerge && channelCount > 1) {
                emit(
                    ChannelMergeProgress(
                        sourceChatId = sourceChatId,
                        targetChatId = targetChatId,
                        phase = ChannelMergePhase.DELETING_SOURCE,
                        processedFiles = completedUnitKeys.size,
                        totalFiles = units.size,
                        copiedFiles = copiedCount,
                        skippedDuplicates = skippedCount,
                        failedFiles = 0,
                        foldersMerged = mergedFolderCount,
                        resumedFromCheckpoint = resumed
                    )
                )
                sourceDeleted = runCatching {
                    runWithFloodWait(
                        onWait = { waitSec ->
                            emit(
                                ChannelMergeProgress(
                                    sourceChatId = sourceChatId,
                                    targetChatId = targetChatId,
                                    phase = ChannelMergePhase.DELETING_SOURCE,
                                    processedFiles = completedUnitKeys.size,
                                    totalFiles = units.size,
                                    copiedFiles = copiedCount,
                                    skippedDuplicates = skippedCount,
                                    failedFiles = 0,
                                    foldersMerged = mergedFolderCount,
                                    rateLimitWaitSeconds = waitSec,
                                    resumedFromCheckpoint = resumed
                                )
                            )
                        }
                    ) {
                        telegramClient.deleteStorageChannel(sourceChatId)
                    }
                }.onFailure {
                    SafeLog.w(TAG, "Failed to delete source channel #$sourceChatId after merge", it)
                }.isSuccess
            }
        }

        emit(
            ChannelMergeProgress(
                sourceChatId = sourceChatId,
                targetChatId = targetChatId,
                phase = ChannelMergePhase.COMPLETED,
                processedFiles = completedUnitKeys.size + failedCount,
                totalFiles = units.size,
                copiedFiles = copiedCount,
                skippedDuplicates = skippedCount,
                failedFiles = failedCount,
                foldersMerged = mergedFolderCount,
                sourceDeleted = sourceDeleted,
                resumedFromCheckpoint = resumed
            )
        )
    }.flowOn(dispatchers.io)

    private suspend fun rollbackCopiedMessages(targetChatId: Long, messageIds: List<Long>) {
        if (messageIds.isEmpty()) return
        withContext(NonCancellable) {
            runCatching {
                telegramClient.deleteMessages(targetChatId, messageIds)
            }.onFailure {
                SafeLog.w(TAG, "Rollback deleteMessages failed for $messageIds", it)
            }
        }
    }

    private suspend fun fetchAllUserDocuments(
        chatId: Long,
        onWait: suspend (Int) -> Unit
    ): List<RemoteDocument> {
        val collected = mutableListOf<RemoteDocument>()
        var fromMessageId = 0L
        var pages = 0
        while (pages++ < MAX_PAGES) {
            val page = runWithFloodWait(onWait) {
                telegramClient.fetchDocuments(chatId, fromMessageId, PAGE_SIZE)
            }
            if (page.documents.isEmpty() && page.nextFromMessageId == 0L) break
            collected += page.documents.filterNot(::isInternalDocument)
            if (page.nextFromMessageId == 0L || page.nextFromMessageId == fromMessageId) break
            fromMessageId = page.nextFromMessageId
        }
        return collected
    }

    private fun groupMergeUnits(documents: List<RemoteDocument>): List<MergeUnit> {
        val withManifest = mutableMapOf<String, MutableList<MergeDocument>>()
        val withoutManifest = mutableListOf<MergeUnit>()

        for (doc in documents) {
            val manifest = manifestCodec.decode(doc.caption)
            if (manifest != null && manifest.fileId.isNotBlank()) {
                withManifest.getOrPut(manifest.fileId) { mutableListOf() } += MergeDocument(doc, manifest)
            } else {
                val key = "doc:${doc.uniqueFileId.ifBlank { doc.messageId.toString() }}"
                withoutManifest += MergeUnit(
                    unitKey = key,
                    displayName = doc.fileName.ifBlank { "file-${doc.messageId}" },
                    fileId = null,
                    contentHash = null,
                    documents = listOf(MergeDocument(doc, null)),
                    expectedPartCount = 1
                )
            }
        }

        val manifestUnits = withManifest.map { (fileId, items) ->
            val sorted = items
                .sortedWith(compareBy<MergeDocument>({ it.manifest?.partIndex ?: 0 }, { it.doc.messageId }))
                .distinctBy { it.manifest?.partIndex ?: it.doc.messageId.toInt() }
            val expectedCount = maxOf(1, sorted.maxOfOrNull { it.manifest?.partCount ?: 0 } ?: 1)
            val primaryManifest = sorted.first().manifest
            MergeUnit(
                unitKey = "file:$fileId",
                displayName = primaryManifest?.name?.ifBlank { sorted.first().doc.fileName }
                    ?: sorted.first().doc.fileName,
                fileId = fileId,
                contentHash = primaryManifest?.contentHash,
                documents = sorted,
                expectedPartCount = expectedCount
            )
        }

        return (manifestUnits + withoutManifest).sortedBy { unit ->
            unit.documents.minOf { it.doc.messageId }
        }
    }

    private fun isDuplicate(
        unit: MergeUnit,
        targetFileIds: Set<String>,
        targetContentHashes: Set<String>,
        targetUniqueIds: Set<String>
    ): Boolean {
        if (unit.fileId != null && unit.fileId in targetFileIds) return true
        if (!unit.contentHash.isNullOrBlank() && unit.contentHash in targetContentHashes) return true
        return unit.documents.isNotEmpty() &&
            unit.documents.all { it.doc.uniqueFileId.isNotBlank() && it.doc.uniqueFileId in targetUniqueIds }
    }

    private fun isInternalDocument(document: RemoteDocument): Boolean =
        document.fileName == RemoteFolderState.FILE_NAME ||
            document.fileName == KeyBackupCodec.BACKUP_FILE_NAME ||
            document.fileName == IndexSnapshotFile.FILE_NAME ||
            document.caption.startsWith(RemoteFolderState.MARKER) ||
            document.caption.startsWith(IndexSnapshotFile.MARKER) ||
            document.caption.startsWith(KEY_BACKUP_MARKER) ||
            document.caption.startsWith(ICON_MARKER)

    private suspend fun <T> runWithFloodWait(
        onWait: suspend (Int) -> Unit,
        block: suspend () -> T
    ): T {
        var attempt = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                return block()
            } catch (e: TelegramException) {
                if (!e.isRateLimit || attempt >= MAX_FLOOD_WAIT_RETRIES) throw e
                val waitSeconds = (e.retryAfterSeconds ?: DEFAULT_FLOOD_WAIT_SECONDS)
                    .coerceAtLeast(0) + 1
                attempt++
                onWait(waitSeconds)
                delayMs(waitSeconds * 1_000L)
            }
        }
    }

    private fun TelegramException.toAppError(): AppError = when {
        isRateLimit -> AppError.RateLimited(retryAfterSeconds ?: 0)
        isChannelLimit -> AppError.ChannelLimitReached
        else -> AppError.TelegramError(code, message)
    }

    private data class MergeDocument(
        val doc: RemoteDocument,
        val manifest: RemoteFileManifest?
    )

    private data class MergeUnit(
        val unitKey: String,
        val displayName: String,
        val fileId: String?,
        val contentHash: String?,
        val documents: List<MergeDocument>,
        val expectedPartCount: Int
    )

    companion object {
        private const val TAG = "ChannelMerge"
        const val DEFAULT_PACE_DELAY_MS = 350L
        private const val DEFAULT_FLOOD_WAIT_SECONDS = 5
        private const val MAX_FLOOD_WAIT_RETRIES = 8
        private const val PAGE_SIZE = 100
        private const val MAX_PAGES = 2000
        private const val KEY_BACKUP_MARKER = "#novodrive-keybackup"
        private const val ICON_MARKER = "#novodrive-icon"
    }
}
