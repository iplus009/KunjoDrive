package com.novo.drive.domain.repository

import com.novo.drive.core.common.AppResult
import com.novo.drive.domain.model.ChannelMergeProgress
import com.novo.drive.domain.model.DriveChannel
import com.novo.drive.domain.model.PendingChannelMerge
import kotlinx.coroutines.flow.Flow

interface ChannelRepository {

    fun observeChannels(): Flow<List<DriveChannel>>

    fun observePendingMerges(): Flow<List<PendingChannelMerge>>

    fun mergeChannel(
        sourceChatId: Long,
        targetChatId: Long,
        deleteSourceAfterMerge: Boolean = false
    ): Flow<ChannelMergeProgress>

    suspend fun refresh(): AppResult<List<DriveChannel>>

    suspend fun refreshKnown(): AppResult<Unit>

    /** True only when the active drive's channel is confirmed gone. */
    suspend fun activeDriveMissing(): Boolean

    suspend fun pruneDeleted(): AppResult<Int>

    suspend fun create(label: String): AppResult<DriveChannel>

    /** [index] false lets onboarding defer indexing to the pass it runs at the end of setup. */
    suspend fun switchTo(chatId: Long, index: Boolean = true): AppResult<Unit>

    suspend fun rename(chatId: Long, label: String): AppResult<Unit>

    suspend fun deleteRemotely(chatId: Long): AppResult<Unit>

    suspend fun backupFolders(chatId: Long): Set<String>

    suspend fun setBackupFolders(chatId: Long, folders: Set<String>)
}
