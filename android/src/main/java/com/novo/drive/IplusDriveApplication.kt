package com.novo.drive

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.novo.drive.core.common.AppNotifications
import com.novo.drive.core.common.SafeLog
import com.novo.drive.core.family.SessionKeepAliveWorker
import com.novo.drive.core.logging.DebugLogController
import com.novo.drive.core.proxy.ProxyFailover
import com.novo.drive.core.publish.PublishScheduler
import com.novo.drive.core.security.AndroidNativeCoreJni
import com.novo.drive.core.transfer.MaintenanceScheduler
import com.novo.drive.core.transfer.MediaStoreWatcher
import com.novo.drive.di.appModules
import com.novo.drive.data.repository.FolderOwnershipRepair
import com.novo.drive.domain.model.UserPreferences
import com.novo.drive.domain.repository.CacheRepository
import com.novo.drive.domain.repository.FileRepository
import com.novo.drive.domain.repository.SettingsRepository
import com.novo.drive.domain.repository.TransferRepository
import com.novo.drive.domain.repository.TrashRepository
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.android.ext.koin.androidContext
import org.koin.androidx.workmanager.koin.workManagerFactory
import org.koin.core.context.startKoin

open class IplusDriveApplication : Application(), SingletonImageLoader.Factory {

    private val imageLoader: ImageLoader by inject()

    private val appNotifications: AppNotifications by inject()

    private val maintenanceScheduler: MaintenanceScheduler by inject()

    private val settingsRepository: SettingsRepository by inject()

    private val cacheRepository: CacheRepository by inject()

    private val transferRepository: TransferRepository by inject()

    private val fileRepository: FileRepository by inject()

    private val folderOwnershipRepair: FolderOwnershipRepair by inject()

    private val trashRepository: TrashRepository by inject()

    private val mediaStoreWatcher: MediaStoreWatcher by inject()

    private val publishScheduler: PublishScheduler by inject()

    private val proxyFailover: ProxyFailover by inject()

    private val debugLogController: DebugLogController by inject()

    private val applicationScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, error ->
            SafeLog.e("KunjoDriveApp", "Unhandled startup coroutine failure", error)
        }
    )

    override fun newImageLoader(context: PlatformContext): ImageLoader = imageLoader

    override fun onCreate() {
        super.onCreate()
        SafeLog.verbose = BuildConfig.DEBUG
        AndroidNativeCoreJni.install(this)
        startKoin {
            androidContext(this@IplusDriveApplication)
            workManagerFactory()
            modules(appModules)
        }
        appNotifications.createChannels()
        SessionKeepAliveWorker.schedule(this)
        mediaStoreWatcher.start()
        proxyFailover.start(applicationScope)
        debugLogController.start(applicationScope, alwaysVerbose = BuildConfig.DEBUG)
        applicationScope.launch {
            runCatching {
                val prefs = settingsRepository.preferences.first()
                if (prefs.thumbnailCacheVersion < UserPreferences.CURRENT_THUMBNAIL_CACHE_VERSION) {
                    cacheRepository.clearThumbnails()
                    settingsRepository.update {
                        it.copy(thumbnailCacheVersion = UserPreferences.CURRENT_THUMBNAIL_CACHE_VERSION)
                    }
                }
            }.onFailure { SafeLog.w("KunjoDriveApp", "thumbnailCacheVersion migration failed", it) }
            runCatching { transferRepository.recoverOrphanedTransfers() }
                .onFailure { SafeLog.w("KunjoDriveApp", "recoverOrphanedTransfers failed", it) }
            runCatching { fileRepository.sweepImportOrphans() }
                .onFailure { SafeLog.w("KunjoDriveApp", "sweepImportOrphans failed", it) }
            runCatching { folderOwnershipRepair.runOnce() }
                .onFailure { SafeLog.w("KunjoDriveApp", "folderOwnershipRepair.runOnce failed", it) }
            runCatching { folderOwnershipRepair.refileStrayFiles() }
                .onFailure { SafeLog.w("KunjoDriveApp", "folderOwnershipRepair.refileStrayFiles failed", it) }
            runCatching { publishScheduler.kick() }
                .onFailure { SafeLog.w("KunjoDriveApp", "publishScheduler.kick failed", it) }
            runCatching { trashRepository.repairTrashTree() }
                .onFailure { SafeLog.w("KunjoDriveApp", "trashRepository.repairTrashTree failed", it) }
            runCatching {
                val prefs = settingsRepository.preferences.first()
                maintenanceScheduler.scheduleAll(
                    backupEnabled = prefs.autoBackupEnabled && prefs.backupIntervalHours > 0,
                    backupIntervalHours = prefs.backupIntervalHours,
                    wifiOnly = prefs.backupWifiOnly,
                    chargingOnly = prefs.backupChargingOnly,
                    instantBackup = prefs.instantBackupEnabled,
                    updateChecks = prefs.updateCheckEnabled
                )
            }.onFailure { SafeLog.w("KunjoDriveApp", "maintenanceScheduler.scheduleAll failed", it) }
        }
    }
}

class KunjoDriveApplication : IplusDriveApplication()

