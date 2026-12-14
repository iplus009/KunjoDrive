package com.novo.drive.domain.model

import com.novo.drive.core.common.AppError
import kotlinx.serialization.Serializable

enum class ChannelMergePhase {
    SCANNING,
    MERGING_FOLDERS,
    COPYING_FILES,
    DELETING_SOURCE,
    COMPLETED,
    FAILED
}

@Serializable
data class PendingChannelMerge(
    val sourceChatId: Long,
    val targetChatId: Long,
    val processedFiles: Int,
    val totalFiles: Int,
    val copiedFiles: Int,
    val skippedDuplicates: Int,
    val failedFiles: Int,
    val updatedAt: Long
)

data class ChannelMergeProgress(
    val sourceChatId: Long,
    val targetChatId: Long,
    val phase: ChannelMergePhase,
    val processedFiles: Int = 0,
    val totalFiles: Int = 0,
    val copiedFiles: Int = 0,
    val skippedDuplicates: Int = 0,
    val failedFiles: Int = 0,
    val foldersMerged: Int = 0,
    val currentFileName: String? = null,
    val rateLimitWaitSeconds: Int? = null,
    val sourceDeleted: Boolean = false,
    val resumedFromCheckpoint: Boolean = false,
    val error: AppError? = null
) {
    val isTerminal: Boolean
        get() = phase == ChannelMergePhase.COMPLETED || phase == ChannelMergePhase.FAILED
}

data class ChannelMergeResult(
    val sourceChatId: Long,
    val targetChatId: Long,
    val totalFiles: Int,
    val copiedFiles: Int,
    val skippedDuplicates: Int,
    val failedFiles: Int,
    val foldersMerged: Int,
    val sourceDeleted: Boolean,
    val resumedFromCheckpoint: Boolean
)

@Serializable
data class ChannelMergeCheckpoint(
    val version: Int = VERSION,
    val sourceChatId: Long,
    val targetChatId: Long,
    val startedAt: Long,
    val updatedAt: Long,
    val foldersMerged: Boolean = false,
    val mergedFolderCount: Int = 0,
    val totalUnits: Int = 0,
    val completedUnitKeys: Set<String> = emptySet(),
    val failedUnitKeys: Set<String> = emptySet(),
    val copiedTargetFileIds: Set<String> = emptySet(),
    val copiedTargetUniqueIds: Set<String> = emptySet(),
    val copiedTargetContentHashes: Set<String> = emptySet(),
    val copiedCount: Int = 0,
    val skippedCount: Int = 0,
    val failedCount: Int = 0
) {
    fun toPending(): PendingChannelMerge = PendingChannelMerge(
        sourceChatId = sourceChatId,
        targetChatId = targetChatId,
        processedFiles = completedUnitKeys.size,
        totalFiles = totalUnits,
        copiedFiles = copiedCount,
        skippedDuplicates = skippedCount,
        failedFiles = failedCount,
        updatedAt = updatedAt
    )

    companion object {
        const val VERSION = 1
    }
}
