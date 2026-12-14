package com.novo.drive.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.key.Keyer
import coil3.request.Options
import coil3.request.crossfade
import com.novo.drive.core.common.SafeLog
import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.core.files.PendingShare
import com.novo.drive.core.media.ThumbnailFetcherFactory
import com.novo.drive.core.media.ThumbnailModel
import com.novo.drive.core.media.ThumbnailStore
import com.novo.drive.core.media.thumbnailCacheKey
import com.novo.drive.core.publish.PublishScheduler
import com.novo.drive.core.transfer.TransferScheduler
import com.novo.drive.desktop.di.desktopModule
import com.novo.drive.desktop.resources.Res
import com.novo.drive.desktop.resources.Res as DesktopRes
import com.novo.drive.desktop.resources.app_already_running
import com.novo.drive.desktop.resources.app_icon
import com.novo.drive.desktop.ui.FullscreenController
import com.novo.drive.desktop.ui.LocalFullscreenController
import com.novo.drive.desktop.ui.ProvideDesktopPlatformActions
import com.novo.drive.desktop.window.WindowsTitleBar
import com.novo.drive.domain.model.AppTheme
import com.novo.drive.domain.model.UserPreferences
import com.novo.drive.core.logging.DebugLogController
import com.novo.drive.data.local.database.IplusDriveDatabase
import com.novo.drive.data.repository.FolderOwnershipRepair
import com.novo.drive.desktop.media.DesktopThumbnailMemoryCache
import com.novo.drive.desktop.media.MediaStreamServer
import com.novo.drive.desktop.media.player.VlcPlayback
import com.novo.drive.desktop.publish.DesktopPublishScheduler
import com.novo.drive.desktop.transfer.DesktopTransferScheduler
import com.novo.drive.domain.repository.CacheRepository
import com.novo.drive.domain.repository.FileRepository
import com.novo.drive.domain.repository.SettingsRepository
import com.novo.drive.domain.repository.TransferRepository
import com.novo.drive.domain.repository.TrashRepository
import com.novo.drive.presentation.IplusDriveApp
import com.novo.drive.presentation.theme.systemDarkTheme
import com.novo.drive.resources.Res as SharedRes
import com.novo.drive.resources.app_name
import java.awt.Dimension
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JOptionPane
import kotlin.system.exitProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.core.context.startKoin
import org.koin.java.KoinJavaComponent.getKoin

private var activeInstanceLock: SingleInstanceLock? = null
private val shutdownCompleted = AtomicBoolean(false)

private fun shutdownDesktopApp(backgroundScope: CoroutineScope) {
    if (!shutdownCompleted.compareAndSet(false, true)) return
    runCatching { backgroundScope.cancel() }
    runCatching { getKoin().get<MediaStreamServer>().stop() }
    runCatching { (getKoin().getOrNull<TransferScheduler>() as? DesktopTransferScheduler)?.shutdown() }
    runCatching { (getKoin().getOrNull<PublishScheduler>() as? DesktopPublishScheduler)?.shutdown() }
    runCatching { VlcPlayback.release() }
    runCatching { getKoin().getOrNull<IplusDriveDatabase>()?.close() }
    runCatching { activeInstanceLock?.release() }
}

fun main() {
    val debugMode = System.getProperty("kunjo.debug") == "true"
    SafeLog.verbose = debugMode
    startKoin {
        modules(desktopModule)
    }
    val storagePaths = getKoin().get<AppStoragePaths>()
    val lock = SingleInstanceLock(storagePaths.filesDir)
    if (!lock.acquire()) {
        JOptionPane.showMessageDialog(
            null,
            runBlocking { getString(DesktopRes.string.app_already_running) },
            runBlocking { getString(SharedRes.string.app_name) },
            JOptionPane.INFORMATION_MESSAGE
        )
        exitProcess(0)
    }
    activeInstanceLock = lock
    val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    Runtime.getRuntime().addShutdownHook(Thread { shutdownDesktopApp(backgroundScope) })
    getKoin().get<DebugLogController>().start(backgroundScope, alwaysVerbose = debugMode)
    backgroundScope.launch {
        runCatching {
            val settingsRepository = getKoin().get<SettingsRepository>()
            val cacheRepository = getKoin().get<CacheRepository>()
            val prefs = settingsRepository.preferences.first()
            if (prefs.thumbnailCacheVersion < UserPreferences.CURRENT_THUMBNAIL_CACHE_VERSION) {
                cacheRepository.clearThumbnails()
                settingsRepository.update {
                    it.copy(thumbnailCacheVersion = UserPreferences.CURRENT_THUMBNAIL_CACHE_VERSION)
                }
            }
            if (prefs.maxCacheSizeMb > 0) {
                cacheRepository.enforceLimit(prefs.maxCacheSizeMb.toLong() * 1024L * 1024L)
            }
        }
        runCatching { getKoin().get<TransferRepository>().recoverOrphanedTransfers() }
        runCatching { getKoin().get<FileRepository>().sweepImportOrphans() }
        runCatching { getKoin().get<FolderOwnershipRepair>().refileStrayFiles() }
        getKoin().get<PublishScheduler>().kick()
        runCatching { getKoin().get<TrashRepository>().repairTrashTree() }
    }
    application {
        val windowState = rememberWindowState(width = 1200.dp, height = 800.dp)
        val fullscreenController = remember {
            FullscreenController(
                isFullscreen = { windowState.placement == WindowPlacement.Fullscreen },
                toggle = {
                    windowState.placement =
                        if (windowState.placement == WindowPlacement.Fullscreen) {
                            WindowPlacement.Floating
                        } else {
                            WindowPlacement.Fullscreen
                        }
                }
            )
        }
        Window(
            onCloseRequest = {
                shutdownDesktopApp(backgroundScope)
                exitApplication()
            },
            title = stringResource(SharedRes.string.app_name),
            icon = painterResource(Res.drawable.app_icon),
            state = windowState
        ) {
            window.minimumSize = Dimension(MIN_WINDOW_WIDTH, MIN_WINDOW_HEIGHT)
            setSingletonImageLoaderFactory { context ->
                ImageLoader.Builder(context)
                    .components {
                        add(ThumbnailFetcherFactory(getKoin().get<ThumbnailStore>()))
                        add(Keyer<ThumbnailModel> { data, _: Options ->
                            thumbnailCacheKey(data.fileId, data.bucket)
                        })
                    }
                    .crossfade(true)
                    .build()
                    .also { loader ->
                        getKoin().get<DesktopThumbnailMemoryCache>().attach(loader)
                    }
            }
            val settingsRepository = remember { getKoin().get<SettingsRepository>() }
            val theme by remember {
                settingsRepository.preferences.map { it.theme }.distinctUntilChanged()
            }.collectAsState(initial = AppTheme.SYSTEM)
            val systemDark = systemDarkTheme()
            val darkTitleBar = when (theme) {
                AppTheme.LIGHT -> false
                AppTheme.DARK,
                AppTheme.CYBER_GUARD,
                AppTheme.HUSSUU_CYBER,
                AppTheme.MINIMAL_DRIVE,
                AppTheme.DONUT_NEON -> true
                AppTheme.SYSTEM -> systemDark
            }
            LaunchedEffect(darkTitleBar) { WindowsTitleBar.setDark(window, darkTitleBar) }
            CompositionLocalProvider(LocalFullscreenController provides fullscreenController) {
                ProvideDesktopPlatformActions {
                    IplusDriveApp(
                        pendingShare = getKoin().get<PendingShare>(),
                        notificationDestination = null,
                        onDestinationHandled = {}
                    )
                }
            }
        }
    }
}

private const val MIN_WINDOW_WIDTH = 480
private const val MIN_WINDOW_HEIGHT = 600
