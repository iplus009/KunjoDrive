package com.novo.drive.data.repository

import com.novo.drive.core.common.SafeLog
import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.domain.model.ChannelMergeCheckpoint
import com.novo.drive.domain.model.PendingChannelMerge
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

/**
 * Persists resumable channel merge progress as atomic JSON checkpoints (`channel_merge_<src>_<dst>.json`)
 * in [AppStoragePaths.filesDir].
 */
class ChannelMergeCheckpointStore(
    private val storagePaths: AppStoragePaths
) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()
    private val pendingFlow by lazy { MutableStateFlow(readAllPending()) }

    fun observePending(): Flow<List<PendingChannelMerge>> {
        refreshPending()
        return pendingFlow.asStateFlow()
    }

    fun load(sourceChatId: Long, targetChatId: Long): ChannelMergeCheckpoint? = synchronized(lock) {
        val file = checkpointFile(sourceChatId, targetChatId)
        if (!file.isFile) return@synchronized null
        return@synchronized runCatching {
            json.decodeFromString(ChannelMergeCheckpoint.serializer(), file.readText())
        }.onFailure {
            SafeLog.w(TAG, "Failed to read merge checkpoint ${file.name}", it)
        }.getOrNull()
    }

    fun save(checkpoint: ChannelMergeCheckpoint) {
        synchronized(lock) {
            val dir = storagePaths.filesDir.apply { mkdirs() }
            val target = checkpointFile(checkpoint.sourceChatId, checkpoint.targetChatId)
            val tmp = File(dir, "${target.name}.tmp")
            val encoded = json.encodeToString(ChannelMergeCheckpoint.serializer(), checkpoint)
            tmp.writeText(encoded, Charsets.UTF_8)
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            pendingFlow.value = readAllPending()
        }
    }

    fun delete(sourceChatId: Long, targetChatId: Long) {
        synchronized(lock) {
            val target = checkpointFile(sourceChatId, targetChatId)
            val tmp = File(storagePaths.filesDir, "${target.name}.tmp")
            tmp.delete()
            target.delete()
            pendingFlow.value = readAllPending()
        }
    }

    fun listPending(): List<PendingChannelMerge> = synchronized(lock) {
        readAllPending().also { pendingFlow.value = it }
    }

    private fun refreshPending() {
        synchronized(lock) {
            pendingFlow.value = readAllPending()
        }
    }

    private fun readAllPending(): List<PendingChannelMerge> {
        val dir = storagePaths.filesDir
        if (!dir.isDirectory) return emptyList()
        val files = dir.listFiles { file ->
            file.isFile &&
                file.name.startsWith(FILE_PREFIX) &&
                file.name.endsWith(FILE_SUFFIX)
        } ?: return emptyList()
        return files.mapNotNull { file ->
            runCatching {
                json.decodeFromString(ChannelMergeCheckpoint.serializer(), file.readText())
                    .toPending()
            }.getOrNull()
        }.sortedByDescending { it.updatedAt }
    }

    internal fun checkpointFile(sourceChatId: Long, targetChatId: Long): File =
        File(storagePaths.filesDir, "$FILE_PREFIX${sourceChatId}_$targetChatId$FILE_SUFFIX")

    companion object {
        private const val TAG = "MergeCheckpointStore"
        private const val FILE_PREFIX = "channel_merge_"
        private const val FILE_SUFFIX = ".json"
    }
}
