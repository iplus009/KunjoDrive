package com.novo.drive.data.repository

import com.novo.drive.core.common.SafeLog
import com.novo.drive.core.crypto.CryptoKeys
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.core.telegram.RemoteDocument
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramDownloadEvent
import com.novo.drive.core.telegram.TelegramException
import com.novo.drive.core.telegram.TelegramUploadEvent
import com.novo.drive.data.local.dao.FolderDao
import com.novo.drive.data.local.dao.FolderTombstoneDao
import com.novo.drive.data.local.entity.FolderEntity
import com.novo.drive.data.local.entity.FolderTombstoneEntity
import com.novo.drive.data.remote.telegram.ExtraFields
import com.novo.drive.data.remote.telegram.FolderStateCodec
import com.novo.drive.data.remote.telegram.RemoteFolderEntry
import com.novo.drive.data.remote.telegram.RemoteFolderState
import com.novo.drive.data.remote.telegram.RemoteFolderTombstone
import com.novo.drive.domain.repository.SettingsRepository
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * File captions only carry a folder path, so this document keeps empty folders, ids and flags
 * across a wipe.
 */
class FolderStateSynchronizer(
    private val storagePaths: AppStoragePaths,
    private val telegramClient: TelegramClient,
    private val folderDao: FolderDao,
    private val tombstoneDao: FolderTombstoneDao,
    private val settingsRepository: SettingsRepository,
    private val streamCrypto: StreamCrypto,
    private val wrappedKeyRepository: WrappedKeyRepository,
    private val folderMerger: FolderMerger
) {

    private val mutex = Mutex()
    private val indexMessageIds = ConcurrentHashMap<Long, Long>()

    @Volatile
    var indexMessageId: Long? = null
        private set

    fun indexMessageIdFor(chatId: Long): Long? = indexMessageIds[chatId]

    /**
     * A document unreadable without the content key is replaced, since waiting for that key would
     * block every folder change.
     */
    suspend fun push(): Long = mutex.withLock { publish(pointIndexAt = null) }

    suspend fun pointIndexAt(messageId: Long): Long = mutex.withLock { publish(pointIndexAt = messageId) }

    /**
     * Reads remote folder states from [sourceChatId] and [targetChatId], merges them via
     * [FolderStateMerge] and [FolderMerger] semantics, and publishes the combined state to
     * [targetChatId] (guarded by [TelegramUploadEvent.Completed]).
     */
    suspend fun mergeRemoteStates(sourceChatId: Long, targetChatId: Long): Int = mutex.withLock {
        if (sourceChatId == targetChatId) return@withLock 0
        val sourceDocs = findStateDocuments(sourceChatId)
        val sourceRemote = readCombinedState(sourceDocs, label = "Source")
        if (sourceRemote == null || (sourceRemote.folders.isEmpty() && sourceRemote.deleted.isEmpty())) {
            return@withLock 0
        }

        val targetDocs = findStateDocuments(targetChatId)
        val targetRemote = readCombinedState(targetDocs, label = "Target")

        val cutoff = deletionCutoff()
        val remoteMerged = FolderStateMerge.merge(
            local = sourceRemote.folders,
            localDeleted = sourceRemote.deleted,
            remote = targetRemote,
            keepDeletionsSince = cutoff
        )
        val withLocalTarget = FolderStateMerge.merge(
            local = folderDao.allFolders(targetChatId).map { it.toEntry() },
            localDeleted = tombstoneDao.inChat(targetChatId).map {
                RemoteFolderTombstone(it.id, it.deletedAt)
            },
            remote = remoteMerged,
            keepDeletionsSince = cutoff
        )
        val deduplicated = deduplicateRemoteFolders(withLocalTarget, System.currentTimeMillis())
            .copy(
                indexMessageId = targetRemote?.indexMessageId,
                extra = sourceRemote.extra + targetRemote?.extra.orEmpty()
            )

        val prefs = settingsRepository.preferences.first()
        if (prefs.storageChatId == targetChatId || folderDao.allFolders(targetChatId).isNotEmpty()) {
            applyLocally(targetChatId, deduplicated)
        }

        uploadState(targetChatId, deduplicated, targetDocs)
        tombstoneDao.deleteOlderThan(cutoff)
        recordIndexMessageId(targetChatId, deduplicated.indexMessageId)
        deduplicated.folders.size
    }

    private suspend fun readCombinedState(
        documents: List<RemoteDocument>,
        label: String
    ): RemoteFolderState? {
        var remote: RemoteFolderState? = null
        for (document in documents) {
            when (val read = read(document)) {
                is RemoteFolderRead.Ok -> remote = combined(remote, read.state)
                RemoteFolderRead.Unreadable -> SafeLog.w(TAG, "$label folder state unreadable, replacing it")
                RemoteFolderRead.Unavailable -> throw TelegramException(500, "$label folder state download failed")
            }
        }
        return remote
    }

    private fun deduplicateRemoteFolders(
        state: RemoteFolderState,
        now: Long
    ): RemoteFolderState {
        var folders = state.folders.toMutableList()
        val deletions = state.deleted.associateBy { it.id }.toMutableMap()
        repeat(MAX_DEPTH) {
            val duplicateGroups = folders
                .filter { it.trashedAt == null }
                .groupBy { it.parentId to it.name.lowercase() }
                .values
                .filter { it.size > 1 }
            if (duplicateGroups.isEmpty()) {
                return state.copy(
                    folders = folders,
                    deleted = deletions.values.toList()
                )
            }
            val loserToSurvivor = mutableMapOf<String, String>()
            for (group in duplicateGroups) {
                val ordered = group.sortedWith(compareBy<RemoteFolderEntry>({ it.createdAt }, { it.id }))
                val survivor = ordered.first()
                ordered.drop(1).forEach { loser ->
                    loserToSurvivor[loser.id] = survivor.id
                    deletions[loser.id] = RemoteFolderTombstone(loser.id, now)
                }
            }
            folders = folders
                .filter { it.id !in loserToSurvivor }
                .map { entry ->
                    val newParent = entry.parentId?.let { loserToSurvivor[it] ?: it }
                    val newPreTrash = entry.preTrashParentId?.let { loserToSurvivor[it] ?: it }
                    if (newParent != entry.parentId || newPreTrash != entry.preTrashParentId) {
                        entry.copy(
                            parentId = newParent,
                            preTrashParentId = newPreTrash,
                            changedAt = maxOf(entry.clock, now)
                        )
                    } else {
                        entry
                    }
                }
                .toMutableList()
        }
        return state.copy(folders = folders, deleted = deletions.values.toList())
    }

    private suspend fun publish(pointIndexAt: Long?): Long {
        val chatId = storageChatId()
        val existing = findStateDocuments(chatId)
        val remote = readCombinedState(existing, label = "Folder")
        val state = merged(chatId, remote).copy(
            indexMessageId = pointIndexAt ?: remote?.indexMessageId,
            extra = remote?.extra.orEmpty()
        )
        applyLocally(chatId, state)
        uploadState(chatId, state, existing)
        tombstoneDao.deleteOlderThan(deletionCutoff())
        recordIndexMessageId(chatId, state.indexMessageId)
        return chatId
    }

    private suspend fun uploadState(
        chatId: Long,
        state: RemoteFolderState,
        existing: List<RemoteDocument>
    ) {
        storagePaths.cacheDir.mkdirs()
        val staging = File(storagePaths.cacheDir, RemoteFolderState.FILE_NAME)
        val payload = FolderStateCodec.encode(state).toByteArray(Charsets.UTF_8)
        val prefs = settingsRepository.preferences.first()
        staging.writeBytes(
            if (prefs.encryptFiles && prefs.keyBackupCreated) seal(payload) else payload
        )
        try {
            var completed = false
            telegramClient.uploadDocument(
                chatId = chatId,
                localPath = staging.absolutePath,
                fileName = RemoteFolderState.FILE_NAME,
                mimeType = "application/json",
                caption = RemoteFolderState.MARKER
            ).collect { event ->
                if (event is TelegramUploadEvent.Completed) completed = true
            }
            if (!completed) {
                throw TelegramException(500, "Folder state upload ended without completion")
            }
            if (existing.isNotEmpty()) {
                telegramClient.deleteMessages(chatId, existing.map { it.messageId })
            }
        } finally {
            staging.delete()
        }
    }

    private fun recordIndexMessageId(chatId: Long, messageId: Long?) {
        if (messageId != null) {
            indexMessageIds[chatId] = messageId
        } else {
            indexMessageIds.remove(chatId)
        }
        indexMessageId = messageId
    }

    /**
     * Sealed with the content key when encryption is on; older plaintext documents stay readable by
     * the magic header.
     */
    private fun seal(payload: ByteArray): ByteArray {
        val key = wrappedKeyRepository.get(CryptoKeys.CONTENT) ?: return payload
        return MAGIC + streamCrypto.encryptBytes(key, payload)
    }

    private fun unseal(blob: ByteArray): String? {
        if (!blob.copyOfRange(0, minOf(MAGIC.size, blob.size)).contentEquals(MAGIC)) {
            return String(blob, Charsets.UTF_8)
        }
        val key = wrappedKeyRepository.get(CryptoKeys.CONTENT) ?: return null
        return runCatching {
            String(
                streamCrypto.decryptBytes(key, blob.copyOfRange(MAGIC.size, blob.size)),
                Charsets.UTF_8
            )
        }.getOrNull()
    }

    /** Never publishes, so applying other devices' changes cannot echo back. */
    suspend fun pull(): Int = mutex.withLock {
        val chatId = storageChatId()
        if (folderDao.pendingPublishCount(chatId) > 0) return@withLock 0
        var remote: RemoteFolderState? = null
        for (document in findStateDocuments(chatId)) {
            val read = read(document) as? RemoteFolderRead.Ok ?: continue
            remote = combined(remote, read.state)
        }
        val found = remote ?: return@withLock 0
        recordIndexMessageId(chatId, found.indexMessageId)
        applyLocally(chatId, merged(chatId, found))
    }

    private suspend fun read(document: RemoteDocument): RemoteFolderRead {
        var localPath: String? = null
        telegramClient.downloadDocument(document.remoteFileId).collect { event ->
            if (event is TelegramDownloadEvent.Completed) localPath = event.localPath
        }
        val blob = localPath?.let(::File)?.takeIf { it.exists() }?.readBytes()
            ?: return RemoteFolderRead.Unavailable
        val payload = unseal(blob) ?: return RemoteFolderRead.Unreadable
        return runCatching { FolderStateCodec.decode(payload) }
            .fold({ RemoteFolderRead.Ok(it) }, { RemoteFolderRead.Unreadable })
    }

    private fun combined(first: RemoteFolderState?, next: RemoteFolderState): RemoteFolderState =
        if (first == null) {
            next
        } else {
            FolderStateMerge.merge(
                local = first.folders,
                localDeleted = first.deleted,
                remote = next,
                keepDeletionsSince = deletionCutoff()
            ).copy(
                indexMessageId = listOfNotNull(first.indexMessageId, next.indexMessageId).maxOrNull(),
                extra = next.extra + first.extra
            )
        }

    private suspend fun merged(chatId: Long, remote: RemoteFolderState?): RemoteFolderState =
        FolderStateMerge.merge(
            local = folderDao.allFolders(chatId).map { it.toEntry() },
            localDeleted = tombstoneDao.inChat(chatId).map {
                RemoteFolderTombstone(it.id, it.deletedAt)
            },
            remote = remote,
            keepDeletionsSince = deletionCutoff()
        )

    /**
     * Updates instead of REPLACE: REPLACE deletes the row first, and the foreign keys would take
     * its subfolders with it.
     */
    private suspend fun applyLocally(chatId: Long, state: RemoteFolderState): Int {
        var changed = 0
        for (entry in state.folders.sortedBy { depthOf(it, state.folders) }) {
            val existing = folderDao.byId(entry.id)
            if (existing?.chatId != null && existing.chatId != chatId) continue
            if (existing != null && existing.changedAt >= entry.clock &&
                existing.parentId == entry.parentId
            ) continue
            if (existing != null && existing.changedAt >= entry.clock) {
                folderDao.update(existing.copy(parentId = entry.parentId))
                changed++
                continue
            }
            val row = FolderEntity(
                id = entry.id,
                chatId = chatId,
                parentId = entry.parentId,
                name = entry.name,
                isHidden = entry.hidden,
                isArchived = entry.archived,
                isFavorite = entry.favorite,
                isAvailableOffline = existing?.isAvailableOffline == true,
                trashedAt = entry.trashedAt,
                preTrashParentId = entry.preTrashParentId,
                pendingPublish = existing?.pendingPublish == true,
                createdAt = entry.createdAt,
                modifiedAt = entry.modifiedAt,
                changedAt = entry.clock,
                extra = ExtraFields.toText(entry.extra)
            )
            if (existing == null) {
                folderDao.upsert(row)
                SafeLog.d(TAG, "Folder state added folder ${entry.id}")
            } else {
                folderDao.update(row)
            }
            changed++
        }

        val keepIds = state.deleted.map { it.id }.toSet()
        tombstoneDao.inChat(chatId)
            .map { it.id }
            .filterNot { it in keepIds }
            .chunked(SQL_BATCH)
            .forEach { tombstoneDao.deleteByIds(it) }
        tombstoneDao.upsert(
            state.deleted.map { FolderTombstoneEntity(it.id, chatId, it.deletedAt) }
        )
        changed += folderMerger.mergeDuplicates(chatId)
        val all = folderDao.allFolders(chatId)
        for (deletion in state.deleted) {
            val folder = all.firstOrNull { it.id == deletion.id } ?: continue
            if (folder.changedAt > deletion.deletedAt ||
                hasNewerDescendant(folder.id, deletion.deletedAt, all)
            ) {
                SafeLog.d(TAG, "Kept deleted folder ${folder.id}: it changed after the deletion")
                continue
            }
            folderDao.delete(folder.id)
            changed++
        }
        return changed
    }

    private fun hasNewerDescendant(
        folderId: String,
        deletedAt: Long,
        all: List<FolderEntity>
    ): Boolean {
        var frontier = listOf(folderId)
        var guard = 0
        while (frontier.isNotEmpty() && guard++ < MAX_DEPTH) {
            val children = all.filter { it.parentId in frontier || it.preTrashParentId in frontier }
            if (children.any { it.changedAt > deletedAt }) return true
            frontier = children.map { it.id }
        }
        return false
    }

    private fun deletionCutoff(): Long = System.currentTimeMillis() - DELETION_RETENTION_MS

    private fun FolderEntity.toEntry() = RemoteFolderEntry(
        id = id,
        parentId = parentId,
        name = name,
        hidden = isHidden,
        archived = isArchived,
        favorite = isFavorite,
        trashedAt = trashedAt,
        preTrashParentId = preTrashParentId,
        createdAt = createdAt,
        modifiedAt = modifiedAt,
        changedAt = changedAt,
        extra = ExtraFields.fromText(extra)
    )

    private fun depthOf(
        entry: RemoteFolderEntry,
        all: List<RemoteFolderEntry>
    ): Int {
        var depth = 0
        var parentId = entry.parentId
        var guard = 0
        while (parentId != null && guard++ < MAX_DEPTH) {
            depth++
            parentId = all.firstOrNull { it.id == parentId }?.parentId
        }
        return depth
    }

    private suspend fun findStateDocuments(chatId: Long): List<RemoteDocument> {
        val found = mutableListOf<RemoteDocument>()
        var fromMessageId = 0L
        var pages = 0
        var pagesAfterFirst = 0
        while (pages++ < MAX_PAGES) {
            val page = telegramClient.fetchDocuments(chatId, fromMessageId, PAGE_SIZE)
            found += page.documents.filter {
                it.fileName == RemoteFolderState.FILE_NAME ||
                        it.caption.startsWith(RemoteFolderState.MARKER)
            }
            if (found.isNotEmpty() && pagesAfterFirst++ >= EXTRA_PAGES) break
            if (page.nextFromMessageId == 0L || page.nextFromMessageId == fromMessageId) break
            fromMessageId = page.nextFromMessageId
        }
        val newest = found.maxByOrNull { it.messageId } ?: return emptyList()
        return found
            .filter { newest.dateSeconds - it.dateSeconds <= SAME_BURST_SECONDS }
            .sortedByDescending { it.messageId }
    }

    private suspend fun storageChatId(): Long {
        val prefs = settingsRepository.preferences.first()
        val chatId = telegramClient.ensureStorageChat(prefs.storageChatId)
        if (chatId != prefs.storageChatId) {
            settingsRepository.update { it.copy(storageChatId = chatId) }
        }
        return chatId
    }

    companion object {
        private const val TAG = "FolderStateSync"
        private val MAGIC = byteArrayOf(0x54, 0x44, 0x46, 0x53) // "TDFS"
        private const val PAGE_SIZE = 100
        private const val MAX_PAGES = 200
        private const val MAX_DEPTH = 64
        private const val EXTRA_PAGES = 1
        private const val SAME_BURST_SECONDS = 600
        private const val SQL_BATCH = 500
        private const val DELETION_RETENTION_MS = 180L * 24 * 60 * 60 * 1000
    }
}
