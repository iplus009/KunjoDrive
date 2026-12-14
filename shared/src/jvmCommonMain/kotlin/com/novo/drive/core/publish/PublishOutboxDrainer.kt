package com.novo.drive.core.publish

import com.novo.drive.core.common.AppError
import com.novo.drive.core.common.AppResult
import com.novo.drive.core.common.SafeLog
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramException
import com.novo.drive.data.local.dao.FileDao
import com.novo.drive.data.local.dao.FolderDao
import com.novo.drive.data.local.dao.FolderTombstoneDao
import com.novo.drive.data.local.dao.PendingDeleteDao
import com.novo.drive.data.local.database.IplusDriveDatabase
import com.novo.drive.data.local.database.inImmediateTransaction
import com.novo.drive.data.local.entity.FileEntity
import com.novo.drive.data.repository.FileBase
import com.novo.drive.data.repository.FileManifestPublisher
import com.novo.drive.data.repository.FolderStateSynchronizer
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay

/**
 * Rows keep their flag until the caption is accepted, so a failed edit is retried rather than
 * reverted by the next sync.
 */
class PublishOutboxDrainer(
    private val fileDao: FileDao,
    private val folderDao: FolderDao,
    private val pendingDeleteDao: PendingDeleteDao,
    private val telegramClient: TelegramClient,
    private val manifestPublisher: FileManifestPublisher,
    private val folderStateSynchronizer: FolderStateSynchronizer,
    private val tombstoneDao: FolderTombstoneDao,
    private val database: IplusDriveDatabase
) {

    suspend fun drain(
        isStopped: () -> Boolean,
        onProgress: suspend (published: Int, total: Int) -> Unit = { _, _ -> },
        onWaiting: suspend (secondsLeft: Int) -> Unit = {}
    ): Boolean {
        if (!replayDeletes(isStopped)) return false

        var published = 0
        while (true) {
            if (isStopped()) return false
            val batch = fileDao.pendingPublish(BATCH_SIZE)
            if (batch.isEmpty()) break
            onProgress(published, published + fileDao.pendingPublishCount())

            var index = 0
            while (index < batch.size) {
                val entity = batch[index++]
                if (isStopped()) return false
                when (val result = manifestPublisher.publish(entity)) {
                    is AppResult.Success -> {
                        clearIfUnchanged(entity, accepted = true)
                        onProgress(++published, published + fileDao.pendingPublishCount())
                    }
                    is AppResult.Failure -> {
                        val error = result.error
                        if (error is AppError.RateLimited) {
                            if (error.retryAfterSeconds > INLINE_WAIT_LIMIT) return false
                            if (!waitOut(error.retryAfterSeconds + 1, isStopped, onWaiting)) {
                                return false
                            }
                            index--
                            continue
                        }
                        if (!isPermanent(error)) return false
                        SafeLog.w(TAG, "Dropping unpublishable manifest: $error")
                        clearIfUnchanged(entity, accepted = false)
                        onProgress(++published, published + fileDao.pendingPublishCount())
                    }
                }
            }
        }

        repeat(MAX_FOLDER_PUSHES) {
            if (folderDao.pendingPublishCount() == 0) return true
            val before = folderSnapshot()
            val pushedChatId = runCatching { folderStateSynchronizer.push() }
                .onFailure { SafeLog.w(TAG, "Folder state push failed", it) }
                .getOrNull() ?: return false
            database.inImmediateTransaction {
                if (folderSnapshot(pushedChatId) == before.forChat(pushedChatId)) {
                    folderDao.clearPendingPublish(pushedChatId)
                }
            }
            if (folderDao.pendingPublishCount(pushedChatId) == 0) return true
        }
        return folderDao.pendingPublishCount() == 0
    }

    private suspend fun waitOut(
        seconds: Int,
        isStopped: () -> Boolean,
        onWaiting: suspend (Int) -> Unit
    ): Boolean {
        var left = seconds
        while (left > 0) {
            if (isStopped()) return false
            onWaiting(left)
            val step = minOf(left, WAIT_TICK_SECONDS)
            delay((step * 1000L).milliseconds)
            left -= step
        }
        return true
    }

    private suspend fun clearIfUnchanged(published: FileEntity, accepted: Boolean) {
        database.inImmediateTransaction {
            val current = fileDao.byId(published.id) ?: return@inImmediateTransaction
            if (accepted && published.messageId != null) {
                fileDao.setRemoteBase(published.id, FileBase.of(published).toText())
            }
            val unchanged = current.copy(
                pendingPublish = published.pendingPublish,
                remoteBase = published.remoteBase
            ) == published
            if (unchanged) {
                fileDao.clearPendingPublish(published.id)
            }
        }
    }

    private data class FolderStateSnapshot(
        val folders: List<com.novo.drive.data.local.entity.FolderEntity>,
        val tombstones: List<com.novo.drive.data.local.entity.FolderTombstoneEntity>
    ) {
        fun forChat(chatId: Long): FolderStateSnapshot = FolderStateSnapshot(
            folders = folders.filter { it.chatId == chatId },
            tombstones = tombstones.filter { it.chatId == chatId }
        )
    }

    private suspend fun folderSnapshot(chatId: Long? = null): FolderStateSnapshot {
        val full = FolderStateSnapshot(
            folders = folderDao.allFoldersAnyOwner().map { it.copy(pendingPublish = false) }.sortedBy { it.id },
            tombstones = tombstoneDao.all().sortedBy { it.id }
        )
        return if (chatId == null) full else full.forChat(chatId)
    }

    /**
     * Deleting a message that is already gone is accepted, so replaying after a crash costs
     * nothing.
     */
    private suspend fun replayDeletes(isStopped: () -> Boolean): Boolean {
        while (true) {
            if (isStopped()) return false
            val batch = pendingDeleteDao.oldest(BATCH_SIZE)
            if (batch.isEmpty()) return true

            for ((chatId, pending) in batch.groupBy { it.chatId }) {
                val messageIds = pending.map { it.messageId }
                try {
                    telegramClient.deleteMessages(chatId, messageIds)
                } catch (e: TelegramException) {
                    if (!isPermanentCode(e.code)) {
                        SafeLog.w(TAG, "Replaying ${messageIds.size} deletes failed (transient code=${e.code})", e)
                        return false
                    }
                    SafeLog.w(TAG, "Dropping unrepeatable delete: ${e.message}")
                }
                val deletedIds = pending.map { it.fileId }.distinct()
                fileDao.deleteByIds(deletedIds)
                if (deletedIds.isNotEmpty()) {
                    database.backupDao().deleteRecordsForFiles(deletedIds)
                    database.filePartDao().deleteFor(deletedIds)
                    val thumbs = database.thumbnailDao()
                    deletedIds.forEach { thumbs.delete(it) }
                }
                pendingDeleteDao.clear(chatId, messageIds)
            }
        }
    }

    private fun isPermanent(error: AppError): Boolean =
        error is AppError.TelegramError && isPermanentCode(error.code)

    companion object {
        private const val TAG = "PublishOutbox"
        private const val BATCH_SIZE = 100
        private const val INLINE_WAIT_LIMIT = 900
        private const val WAIT_TICK_SECONDS = 15
        private const val MAX_FOLDER_PUSHES = 3
        private val PERMANENT_CODES = 400..499
        private val RETRYABLE_4XX_CODES = setOf(401, 408, 429)

        /** A rejected edit never succeeds on retry, unlike a rate limit (429), timeout (408), auth error (401), or outage. */
        internal fun isPermanentCode(code: Int): Boolean =
            code in PERMANENT_CODES && code !in RETRYABLE_4XX_CODES
    }
}
