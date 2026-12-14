package com.novo.drive.presentation.navigation

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.jetbrains.compose.resources.stringResource
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.novo.drive.core.telegram.TelegramAuthState
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.domain.repository.FileRepository
import com.novo.drive.domain.repository.SettingsRepository
import com.novo.drive.domain.repository.TelegramAuthRepository
import com.novo.drive.presentation.admin.KunjoAdminDashboardScreen
import com.novo.drive.presentation.channels.ChannelsScreen
import com.novo.drive.presentation.cleaner.StorageCleanerScreen
import com.novo.drive.presentation.collection.CollectionScreen
import com.novo.drive.presentation.family.FamilyDashboardScreen
import com.novo.drive.presentation.files.IplusFilesScreen
import com.novo.drive.presentation.files.IplusLocalFileManagerScreen
import com.novo.drive.presentation.gallery.GalleryScreen
import com.novo.drive.presentation.home.HomeScreen
import com.novo.drive.presentation.music.IplusMusicPlayerScreen
import com.novo.drive.presentation.navigation.NavigationTransitions.isPeerSwitch
import com.novo.drive.presentation.navigation.NavigationTransitions.movesForward
import com.novo.drive.presentation.note.NoteEditorScreen
import com.novo.drive.presentation.onboarding.OnboardingScreen
import com.novo.drive.presentation.platform.LocalPlatformScreens
import com.novo.drive.presentation.preview.PreviewSequence
import com.novo.drive.presentation.proxy.ProxyScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.novo.drive.presentation.search.SearchScreen
import com.novo.drive.presentation.settings.ExclusionsScreen
import com.novo.drive.presentation.settings.SettingsScreen
import com.novo.drive.presentation.settings.SettingsSectionScreen
import com.novo.drive.presentation.settings.SettingsSectionType
import com.novo.drive.presentation.stream.StreamBridgeScreen
import com.novo.drive.presentation.transfers.TransfersScreen
import com.novo.drive.presentation.trash.TrashScreen
import com.novo.drive.presentation.vault.DecoyVaultScreen
import com.novo.drive.presentation.video.IplusVideoPlayerScreen
import com.novo.drive.resources.Res
import com.novo.drive.resources.album_not_in_folder
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel

@Composable
fun AppNavHost(
    navController: NavHostController,
    startDestination: Route,
    modifier: Modifier = Modifier,
    verticalTabMotion: Boolean = false
) {
    val fileRepository = koinInject<FileRepository>()
    val navScope = rememberCoroutineScope()
    val openDriveFile: (String, PreviewSequence) -> Unit = { id, sequence ->
        if (sequence.categories == listOf(FileCategory.AUDIO)) {
            navController.navigateOnce(Route.MusicPlayer(initialFileId = id))
        } else {
            navScope.launch {
                val file = withContext(Dispatchers.IO) { fileRepository.getFile(id) }
                if (file?.category == FileCategory.AUDIO) {
                    navController.navigateOnce(Route.MusicPlayer(initialFileId = id))
                } else {
                    navController.navigateOnce(sequence.routeFor(id))
                }
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier.fillMaxSize(),
        enterTransition = {
            if (isPeerSwitch()) tabEnterFor(verticalTabMotion, movesForward())
            else NavigationTransitions.sharedAxisEnter(forward = true)
        },
        exitTransition = {
            if (isPeerSwitch()) tabExitFor(verticalTabMotion, movesForward())
            else NavigationTransitions.sharedAxisExit(forward = true)
        },
        popEnterTransition = {
            if (isPeerSwitch()) tabEnterFor(verticalTabMotion, movesForward())
            else NavigationTransitions.sharedAxisEnter(forward = false)
        },
        popExitTransition = {
            if (isPeerSwitch()) tabExitFor(verticalTabMotion, movesForward())
            else NavigationTransitions.sharedAxisExit(forward = false)
        }
    ) {
        composable<Route.Onboarding> {
            OnboardingScreen(
                onOpenProxy = { navController.navigateOnce(Route.Proxy) },
                onFinished = {
                    navController.navigateOnce(Route.Home) {
                        popUpTo(Route.Onboarding) { inclusive = true }
                    }
                }
            )
        }
        composable<Route.Home> {
            UnderBottomBar {
                HomeScreen(
                    onOpenFile = openDriveFile,
                    onOpenFolder = { navController.navigateOnce(Route.Files(it)) },
                    onOpenRootFiles = { navController.navigateOnce(Route.Files()) },
                    onOpenCategory = { category ->
                        navController.navigateOnce(Route.Search(category = category.name))
                    },
                    onOpenTransfers = { navController.navigateOnce(Route.Transfers) },
                    onOpenTrash = { navController.navigateOnce(Route.Trash) },
                    onOpenChannels = { navController.navigateOnce(Route.Channels) },
                    onOpenCollection = { navController.navigateOnce(Route.Collection(it.name)) },
                    onOpenBackupSettings = {
                        navController.navigateOnce(
                            Route.SettingsSection(SettingsSectionType.BACKUP.name)
                        )
                    },
                    onOpenFamilyDashboard = { navController.navigateOnce(Route.FamilyDashboard) },
                    onOpenStorageCleaner = { navController.navigateOnce(Route.StorageCleaner) },
                    onOpenMusicPlayer = { navController.navigateOnce(Route.MusicPlayer()) },
                    onOpenStreamBridge = { navController.navigateOnce(Route.StreamBridge) },
                    onOpenDecoyVault = { navController.navigateOnce(Route.DecoyVault) },
                    onOpenLocalFileManager = { navController.navigateOnce(Route.LocalFileManager) },
                    onOpenCinema = { navController.navigateOnce(Route.Cinema) }
                )
            }
        }
        composable<Route.Files> { entry ->
            UnderBottomBar {
                val filesRoute = entry.toRoute<Route.Files>()
                val isRoot = filesRoute.folderId == null
                IplusFilesScreen(
                    focusFileId = filesRoute.focusFileId,
                    onOpenFolder = { navController.navigateOnce(Route.Files(it, secondVault = filesRoute.secondVault)) },
                    onOpenCrumb = { folderId ->
                        val route = Route.Files(folderId, secondVault = filesRoute.secondVault)
                        if (!navController.popBackStack(route, inclusive = false)) {
                            navController.navigateOnce(route)
                        }
                    },
                    onOpenFile = openDriveFile,
                    onOpenSearch = { navController.navigateOnce(Route.Search()) },
                    onNewNote = { folderId ->
                        navController.navigateOnce(Route.NoteEditor(folderId = folderId))
                    },
                    onEditNote = { fileId, title ->
                        navController.navigateOnce(
                            Route.NoteEditor(fileId = fileId, title = title)
                        )
                    },
                    onBack = if (isRoot) null else ({ navController.popBackStackOnce() })
                )
            }
        }
        composable<Route.Gallery> {
            UnderBottomBar {
                val unfiledAlbumName = stringResource(Res.string.album_not_in_folder)
                GalleryScreen(
                    onOpenFile = openDriveFile,
                    onOpenAlbum = { album ->
                        navController.navigateOnce(
                            Route.GalleryAlbum(album.folderId, album.name ?: unfiledAlbumName)
                        )
                    }
                )
            }
        }
        composable<Route.GalleryAlbum> {
            GalleryScreen(
                onOpenFile = openDriveFile,
                onBack = { navController.popBackStackOnce() }
            )
        }
        composable<Route.Preview>(
            enterTransition = { NavigationTransitions.previewEnter() },
            exitTransition = { NavigationTransitions.fadeThroughExit() },
            popEnterTransition = { NavigationTransitions.fadeThroughEnter() },
            popExitTransition = { NavigationTransitions.previewExit() }
        ) {
            LocalPlatformScreens.current.Preview(
                onBack = { navController.popBackStackOnce() },
                onEditNote = { fileId, title ->
                    navController.navigateOnce(
                        Route.NoteEditor(fileId = fileId, title = title)
                    )
                }
            )
        }
        composable<Route.Transfers> {
            TransfersScreen(onBack = { navController.popBackStackOnce() })
        }
        composable<Route.Search> { entry ->
            val searchRoute = entry.toRoute<Route.Search>()
            SearchScreen(
                initialCategory = searchRoute.category?.let { runCatching { FileCategory.valueOf(it) }.getOrNull() },
                onBack = { navController.popBackStackOnce() },
                onOpenFile = openDriveFile,
                onOpenFolder = { folderId, fileId ->
                    navController.navigateOnce(Route.Files(folderId, fileId))
                }
            )
        }
        composable<Route.Collection> {
            CollectionScreen(
                onBack = { navController.popBackStackOnce() },
                onOpenFile = openDriveFile,
                onOpenFolder = { navController.navigateOnce(Route.Files(it)) }
            )
        }
        composable<Route.NoteEditor> {
            NoteEditorScreen(onBack = { navController.popBackStackOnce() })
        }
        composable<Route.Channels> {
            ChannelsScreen(onBack = { navController.popBackStackOnce() })
        }
        composable<Route.Trash> {
            TrashScreen(onBack = { navController.popBackStackOnce() })
        }
        composable<Route.Settings> {
            UnderBottomBar {
                SettingsScreen(
                    onBack = null,
                    onOpenSection = { section ->
                        navController.navigateOnce(Route.SettingsSection(section.name))
                    },
                    onOpenFamilyDashboard = {
                        navController.navigateOnce(Route.FamilyDashboard)
                    },
                    onOpenAdminDashboard = {
                        navController.navigateOnce(Route.AdminDashboard)
                    }
                )
            }
        }
        composable<Route.FamilyDashboard> {
            FamilyDashboardScreen(onBack = { navController.popBackStackOnce() })
        }
        composable<Route.StorageCleaner> {
            StorageCleanerScreen(
                onBack = { navController.popBackStackOnce() },
                onOpenFile = openDriveFile
            )
        }
        composable<Route.MusicPlayer> { entry ->
            val route = entry.toRoute<Route.MusicPlayer>()
            IplusMusicPlayerScreen(
                initialFileId = route.initialFileId,
                onBack = { navController.popBackStackOnce() }
            )
        }
        composable<Route.StreamBridge> {
            StreamBridgeScreen(onBack = { navController.popBackStackOnce() })
        }
        composable<Route.DecoyVault> {
            DecoyVaultScreen(
                onBack = { navController.popBackStackOnce() },
                onOpenFile = openDriveFile,
                onOpenFolder = { folderId ->
                    navController.navigateOnce(Route.Files(folderId = folderId, secondVault = true))
                }
            )
        }
        composable<Route.LocalFileManager> {
            IplusLocalFileManagerScreen(
                onBack = { navController.popBackStackOnce() },
                onOpenMusicPlayer = { navController.navigateOnce(Route.MusicPlayer()) }
            )
        }
        composable<Route.Cinema> {
            IplusVideoPlayerScreen(
                onBack = { navController.popBackStackOnce() },
                onOpenFile = openDriveFile
            )
        }
        composable<Route.SettingsSection> { entry ->
            val route = entry.toRoute<Route.SettingsSection>()
            val section = SettingsSectionType.entries
                .firstOrNull { it.name == route.section }
                ?: SettingsSectionType.ACCOUNT
            SettingsSectionScreen(
                section = section,
                onOpenChannels = { navController.navigateOnce(Route.Channels) },
                onBack = { navController.popBackStackOnce() },
                onOpenExclusions = { navController.navigateOnce(Route.Exclusions) },
                onOpenProxy = { navController.navigateOnce(Route.Proxy) },
                onLoggedOut = {
                    navController.navigateOnce(Route.Onboarding) {
                        popUpTo(0) { inclusive = true }
                    }
                }
            )
        }
        composable<Route.Exclusions> {
            ExclusionsScreen(onBack = { navController.popBackStackOnce() })
        }
        composable<Route.Proxy> {
            ProxyScreen(onBack = { navController.popBackStackOnce() })
        }
        composable<Route.AdminDashboard> {
            KunjoAdminDashboardScreen(
                onBack = { navController.popBackStackOnce() }
            )
        }
    }
}

private fun tabEnterFor(vertical: Boolean, forward: Boolean) =
    if (vertical) NavigationTransitions.tabEnterVertical(forward)
    else NavigationTransitions.tabEnter(forward)

private fun tabExitFor(vertical: Boolean, forward: Boolean) =
    if (vertical) NavigationTransitions.tabExitVertical(forward)
    else NavigationTransitions.tabExit(forward)

/** Read per screen, so an outgoing screen's padding stays steady while it animates away. */
@Composable
private fun UnderBottomBar(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalBottomBarInset provides LocalBottomBarHeight.current,
        content = content
    )
}
