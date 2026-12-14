package com.novo.drive.presentation.home

import com.novo.drive.core.permissions.AppPermission
import com.novo.drive.core.telegram.TelegramConnectionState
import com.novo.drive.domain.model.BackupHold
import com.novo.drive.domain.model.BackupSession
import com.novo.drive.domain.model.DriveChannel
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.domain.model.DriveFolder
import com.novo.drive.domain.model.StorageSlice
import com.novo.drive.domain.model.TransferTask

data class HomeUiState(
    val loading: Boolean = true,
    val connection: TelegramConnectionState = TelegramConnectionState.CONNECTING,
    val offline: Boolean = false,
    val totalFiles: Int = 0,
    val remoteBytes: Long = 0,
    val backedUpCount: Int = 0,
    val pendingCount: Int = 0,
    val localOnlyCount: Int = 0,
    val failedCount: Int = 0,
    val recentFiles: List<DriveFile> = emptyList(),
    val recentFolders: List<DriveFolder> = emptyList(),
    val favoriteFolders: List<DriveFolder> = emptyList(),
    val activeBackup: BackupSession? = null,
    val missingPermissions: List<AppPermission> = emptyList(),
    val backupFoldersSelected: Boolean = true,
    val showArchivedSection: Boolean = false,
    val showHiddenSection: Boolean = false,
    val showRecentSection: Boolean = true,
    val rebuilding: Boolean = false,
    val appLockEnabled: Boolean = false,
    val activeTransferCount: Int = 0,
    val activeTransfers: List<TransferTask> = emptyList(),
    val offlineBytes: Long = 0,
    val backupHold: BackupHold? = null,
    val activeChannel: DriveChannel? = null,
    val storage: List<StorageSlice> = emptyList(),
    val autoBackupEnabled: Boolean = false,
    val lastBackupAt: Long? = null,
    val isFamilyMember: Boolean = false,
    val familyQuotaBytes: Long = 0L,
    val encryptFiles: Boolean = false
)
