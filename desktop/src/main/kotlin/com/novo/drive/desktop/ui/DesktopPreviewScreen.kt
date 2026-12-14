package com.novo.drive.desktop.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.novo.drive.core.crypto.CryptoKeys
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.files.MimeTypes
import com.novo.drive.core.media.PartedMediaByteSource
import com.novo.drive.core.media.TelegramMediaByteSource
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.desktop.media.ExternalMediaPlayer
import com.novo.drive.desktop.media.MediaStreamServer
import com.novo.drive.desktop.media.player.DesktopPlayerCommand
import com.novo.drive.desktop.media.player.IplusDesktopMediaPlayer
import com.novo.drive.desktop.media.player.VlcPlayback
import com.novo.drive.desktop.resources.preview_open_externally
import com.novo.drive.desktop.resources.preview_open_failed
import com.novo.drive.desktop.resources.preview_stream
import com.novo.drive.resources.desktop_share_revealed_copied
import com.novo.drive.resources.preview_copied_file_path
import com.novo.drive.resources.preview_copy_file_path
import com.novo.drive.resources.preview_share_chooser_title
import com.novo.drive.resources.preview_share_copy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.presentation.common.Formatters
import com.novo.drive.presentation.common.LinkedText
import com.novo.drive.presentation.common.MarkdownText
import com.novo.drive.presentation.common.load
import com.novo.drive.presentation.components.CollectShareHost
import com.novo.drive.presentation.components.ConfirmDialog
import com.novo.drive.presentation.components.EmptyState
import com.novo.drive.presentation.components.ErrorState
import com.novo.drive.presentation.components.FileInfoSheet
import com.novo.drive.presentation.components.LoadingState
import com.novo.drive.presentation.components.RenameDialog
import com.novo.drive.presentation.platform.LocalFileRevealer
import com.novo.drive.presentation.platform.LocalFileSharer
import com.novo.drive.presentation.platform.LocalUrlOpener
import com.novo.drive.presentation.preview.PreviewContent
import com.novo.drive.presentation.preview.PreviewViewModel
import com.novo.drive.resources.Res
import com.novo.drive.resources.common_actions
import com.novo.drive.resources.common_back
import com.novo.drive.resources.common_download
import com.novo.drive.resources.common_free_space
import com.novo.drive.resources.common_move_trash
import com.novo.drive.resources.common_rename
import com.novo.drive.resources.common_rename_file
import com.novo.drive.resources.common_upload
import com.novo.drive.resources.files_hide
import com.novo.drive.resources.files_show_in_file_manager
import com.novo.drive.resources.files_unhide
import com.novo.drive.resources.note_edit_action
import com.novo.drive.resources.preview_add_favorites
import com.novo.drive.resources.preview_archive
import com.novo.drive.resources.preview_confirm_trash_file_message
import com.novo.drive.resources.preview_download_view
import com.novo.drive.resources.preview_file_info
import com.novo.drive.resources.preview_move_to_trash
import com.novo.drive.resources.preview_next
import com.novo.drive.resources.preview_no_preview
import com.novo.drive.resources.preview_preparing
import com.novo.drive.resources.preview_previous
import com.novo.drive.resources.preview_progress_bytes
import com.novo.drive.resources.preview_remove_favorites
import com.novo.drive.resources.preview_requires_download
import com.novo.drive.resources.preview_truncated_download_view
import com.novo.drive.resources.preview_unarchive
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import java.awt.Desktop
import java.io.File
import com.novo.drive.desktop.resources.Res as DesktopRes

/**
 * Media never plays in the window; anything the shared resolver cannot render inline opens in the
 * system viewer.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DesktopPreviewScreen(
    onBack: () -> Unit,
    onEditNote: (String, String) -> Unit = { _, _ -> },
    viewModel: PreviewViewModel = koinViewModel()
) {
    val state by viewModel.uiState.collectAsState()
    LaunchedEffect(state.closed) { if (state.closed) onBack() }

    var index by remember(state.ready) { mutableStateOf(state.initialIndex) }
    LaunchedEffect(state.files.size) {
        if (state.files.isNotEmpty() && index > state.files.lastIndex) {
            index = state.files.lastIndex
        }
    }
    val file = state.files.getOrNull(index.coerceIn(0, (state.files.size - 1).coerceAtLeast(0)))
    val infoTarget by viewModel.infoTarget.collectAsState()
    var showOverflow by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<DriveFile?>(null) }
    var trashTarget by remember { mutableStateOf<DriveFile?>(null) }
    var playerChromeVisible by remember { mutableStateOf(true) }
    LaunchedEffect(file?.id) { playerChromeVisible = true }

    val activeContent = file?.let { current ->
        viewModel.contentFor(current).collectAsState().value
    }
    val isMediaPage = VlcPlayback.available &&
        (activeContent is PreviewContent.LocalMedia || activeContent is PreviewContent.StreamedMedia)
    val playerCommands = remember { MutableSharedFlow<DesktopPlayerCommand>(extraBufferCapacity = 8) }
    val fullscreenController = LocalFullscreenController.current

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val fileSharer = LocalFileSharer.current
    val shareChooserTitle = stringResource(Res.string.preview_share_chooser_title)
    val revealedCopiedText = stringResource(Res.string.desktop_share_revealed_copied)
    LaunchedEffect(Unit) {
        viewModel.messages.collect { snackbarHostState.showSnackbar(it.load()) }
    }
    CollectShareHost(
        session = viewModel.shareSession,
        onShared = { paths, mimeType ->
            fileSharer.share(paths, mimeType, shareChooserTitle)
            scope.launch { snackbarHostState.showSnackbar(revealedCopiedText) }
        }
    )

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        val focusRequester = remember { FocusRequester() }
        LaunchedEffect(state.ready) { if (state.ready) focusRequester.requestFocus() }
        @Composable
        fun PreviewTopBar() {
            TopAppBar(
                title = {
                    Text(
                        text = file?.name.orEmpty(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(Res.string.common_back)
                        )
                    }
                },
                actions = {
                    file?.let { currentFile ->
                        if (MimeTypes.isText(currentFile.mimeType)) {
                            IconButton(
                                onClick = {
                                    onEditNote(
                                        currentFile.id,
                                        currentFile.name.substringBeforeLast('.')
                                    )
                                }
                            ) {
                                Icon(
                                    Icons.Filled.Edit,
                                    contentDescription = stringResource(Res.string.note_edit_action)
                                )
                            }
                        }
                        IconButton(onClick = { viewModel.showInfo(currentFile) }) {
                            Icon(
                                Icons.Filled.Info,
                                contentDescription = stringResource(Res.string.preview_file_info)
                            )
                        }
                        Box {
                            IconButton(onClick = { showOverflow = true }) {
                                Icon(
                                    Icons.Filled.MoreVert,
                                    contentDescription = stringResource(Res.string.common_actions)
                                )
                            }
                            PreviewOverflowMenu(
                                expanded = showOverflow,
                                file = currentFile,
                                viewModel = viewModel,
                                onDismiss = { showOverflow = false },
                                onRename = { renameTarget = it },
                                onTrash = { trashTarget = it },
                                onMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
                )
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .focusRequester(focusRequester)
                .focusable()
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val action = resolveDesktopPreviewKeyAction(
                        key = event.key,
                        isMediaPage = isMediaPage,
                        isFullscreen = fullscreenController?.isFullscreen() == true,
                        hasOpenDialog = renameTarget != null ||
                            trashTarget != null ||
                            infoTarget != null ||
                            showOverflow
                    )
                    when (action) {
                        DesktopKeyAction.PLAYER_PLAY_PAUSE -> {
                            playerCommands.tryEmit(DesktopPlayerCommand.TOGGLE_PLAY_PAUSE)
                            true
                        }
                        DesktopKeyAction.PLAYER_SEEK_BACK -> {
                            playerCommands.tryEmit(DesktopPlayerCommand.SEEK_BACKWARD)
                            true
                        }
                        DesktopKeyAction.PLAYER_SEEK_FORWARD -> {
                            playerCommands.tryEmit(DesktopPlayerCommand.SEEK_FORWARD)
                            true
                        }
                        DesktopKeyAction.PLAYER_TOGGLE_MUTE -> {
                            playerCommands.tryEmit(DesktopPlayerCommand.TOGGLE_MUTE)
                            true
                        }
                        DesktopKeyAction.TOGGLE_FULLSCREEN -> {
                            fullscreenController?.toggle()
                            true
                        }
                        DesktopKeyAction.EXIT_FULLSCREEN -> {
                            if (fullscreenController?.isFullscreen() == true) {
                                fullscreenController.toggle()
                                true
                            } else false
                        }
                        DesktopKeyAction.NAVIGATE_BACK -> {
                            onBack()
                            true
                        }
                        DesktopKeyAction.PAGER_PREVIOUS -> {
                            if (index > 0) index--
                            true
                        }
                        DesktopKeyAction.PAGER_NEXT -> {
                            if (index < state.files.lastIndex) index++
                            true
                        }
                        DesktopKeyAction.NONE -> false
                    }
                }
        ) {
            when {
                !state.ready || file == null -> LoadingState()
                else -> AnimatedContent(
                    targetState = index to file,
                    modifier = Modifier.fillMaxSize(),
                    transitionSpec = {
                        val forward = targetState.first >= initialState.first
                        val enter = slideInHorizontally { width ->
                            if (forward) width else -width
                        } + fadeIn()
                        val exit = slideOutHorizontally { width ->
                            if (forward) -width else width
                        } + fadeOut()
                        enter togetherWith exit
                    },
                    contentKey = { it.second.id }
                ) { (_, pageFile) ->
                    PreviewPane(
                        viewModel = viewModel,
                        file = pageFile,
                        snackbarHostState = snackbarHostState,
                        chromeVisible = playerChromeVisible,
                        playerCommands = playerCommands,
                        onPlayerControlsVisibilityChange = { playerChromeVisible = it }
                    )
                }
            }
            AnimatedVisibility(
                visible = playerChromeVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                PreviewTopBar()
            }
            if (state.files.size > 1 && playerChromeVisible) {
                PreviewPagerButton(
                    icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = stringResource(Res.string.preview_previous),
                    enabled = index > 0,
                    onClick = { index-- },
                    modifier = Modifier.align(Alignment.CenterStart).padding(start = 16.dp)
                )
                PreviewPagerButton(
                    icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = stringResource(Res.string.preview_next),
                    enabled = index < state.files.lastIndex,
                    onClick = { index++ },
                    modifier = Modifier.align(Alignment.CenterEnd).padding(end = 16.dp)
                )
            }
        }
    }

    renameTarget?.let { target ->
        RenameDialog(
            title = stringResource(Res.string.common_rename_file),
            initialValue = target.name,
            confirmLabel = stringResource(Res.string.common_rename),
            onConfirm = {
                viewModel.rename(target, it)
                renameTarget = null
            },
            onDismiss = { renameTarget = null }
        )
    }
    trashTarget?.let { target ->
        ConfirmDialog(
            title = stringResource(Res.string.preview_move_to_trash),
            message = stringResource(Res.string.preview_confirm_trash_file_message, target.name),
            confirmLabel = stringResource(Res.string.common_move_trash),
            destructive = true,
            onConfirm = {
                viewModel.moveToTrash(target)
                trashTarget = null
            },
            onDismiss = { trashTarget = null }
        )
    }
    infoTarget?.let { target ->
        FileInfoSheet(file = target, onDismiss = viewModel::dismissInfo)
    }
}

@Composable
private fun PreviewOverflowMenu(
    expanded: Boolean,
    file: DriveFile,
    viewModel: PreviewViewModel,
    onDismiss: () -> Unit,
    onRename: (DriveFile) -> Unit,
    onTrash: (DriveFile) -> Unit,
    onMessage: (String) -> Unit
) {
    val fileRevealer = LocalFileRevealer.current
    val clipboard = LocalClipboardManager.current
    val copiedPathText = stringResource(Res.string.preview_copied_file_path)
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = {
                Text(
                    if (file.isFavorite) stringResource(Res.string.preview_remove_favorites)
                    else stringResource(Res.string.preview_add_favorites)
                )
            },
            onClick = {
                onDismiss()
                viewModel.setFavorite(file, !file.isFavorite)
            }
        )
        if (file.hasLocalCopy || file.hasRemoteCopy) {
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.preview_share_copy)) },
                onClick = {
                    onDismiss()
                    viewModel.share(file)
                }
            )
        }
        val localPath = file.localPath
        val localExists = remember(localPath) { localPath != null && File(localPath).exists() }
        if (localPath != null && localExists) {
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.preview_copy_file_path)) },
                onClick = {
                    onDismiss()
                    clipboard.setText(AnnotatedString(localPath))
                    onMessage(copiedPathText)
                }
            )
        }
        if (fileRevealer != null && localPath != null) {
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.files_show_in_file_manager)) },
                enabled = localExists,
                onClick = {
                    onDismiss()
                    fileRevealer.reveal(localPath)
                }
            )
        }
        if (file.hasRemoteCopy && !file.hasLocalCopy) {
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.common_download)) },
                onClick = {
                    onDismiss()
                    viewModel.download(file)
                }
            )
        }
        if (!file.hasRemoteCopy) {
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.common_upload)) },
                onClick = {
                    onDismiss()
                    viewModel.upload(file)
                }
            )
        }
        if (file.hasRemoteCopy && file.hasLocalCopy) {
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.common_free_space)) },
                onClick = {
                    onDismiss()
                    viewModel.freeUpSpace(file)
                }
            )
        }
        DropdownMenuItem(
            text = {
                Text(
                    if (file.isHidden) stringResource(Res.string.files_unhide)
                    else stringResource(Res.string.files_hide)
                )
            },
            onClick = {
                onDismiss()
                viewModel.setHidden(file, !file.isHidden)
            }
        )
        DropdownMenuItem(
            text = {
                Text(
                    if (file.isArchived) stringResource(Res.string.preview_unarchive)
                    else stringResource(Res.string.preview_archive)
                )
            },
            onClick = {
                onDismiss()
                viewModel.setArchived(file, !file.isArchived)
            }
        )
        DropdownMenuItem(
            text = { Text(stringResource(Res.string.common_rename)) },
            onClick = {
                onDismiss()
                onRename(file)
            }
        )
        DropdownMenuItem(
            text = { Text(stringResource(Res.string.common_move_trash)) },
            onClick = {
                onDismiss()
                onTrash(file)
            }
        )
    }
}

@Composable
private fun PreviewPagerButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    FilledIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(48.dp),
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.8f),
            contentColor = MaterialTheme.colorScheme.onSurface,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.3f)
        )
    ) {
        Icon(imageVector = icon, contentDescription = contentDescription)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PreviewPane(
    viewModel: PreviewViewModel,
    file: DriveFile,
    snackbarHostState: SnackbarHostState,
    chromeVisible: Boolean,
    playerCommands: Flow<DesktopPlayerCommand> = emptyFlow(),
    onPlayerControlsVisibilityChange: (Boolean) -> Unit
) {
    val content by viewModel.contentFor(file).collectAsState()
    val urlOpener = LocalUrlOpener.current
    val preferredAudioLanguage by viewModel.preferredAudioLanguage.collectAsState()
    val preferredSubtitleLanguage by viewModel.preferredSubtitleLanguage.collectAsState()

    val edgeToEdge = when (content) {
        is PreviewContent.Image,
        is PreviewContent.LocalMedia,
        is PreviewContent.StreamedMedia -> true

        else -> false
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = if (edgeToEdge) 0.dp else TOP_BAR_INSET)
    ) {
        when (val current = content) {
            is PreviewContent.Loading -> LoadingState()

            is PreviewContent.DownloadProgress -> Box(modifier = Modifier.fillMaxSize()) {
                val hasThumbnail = current.thumbnailModel != null
                if (current.thumbnailModel != null) {
                    AsyncImage(
                        model = current.thumbnailModel,
                        contentDescription = file.name,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                        filterQuality = FilterQuality.High
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (hasThumbnail) Modifier.background(Color.Black.copy(alpha = 0.45f))
                            else Modifier
                        )
                        .padding(horizontal = 48.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(Res.string.preview_preparing, file.name),
                        style = MaterialTheme.typography.titleMedium,
                        color = if (hasThumbnail) Color.White else MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = 20.dp)
                    )
                    if (current.total > 0) {
                        LinearWavyProgressIndicator(
                            progress = {
                                (current.transferred.toFloat() / current.total).coerceIn(0f, 1f)
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Text(
                        text = stringResource(
                            Res.string.preview_progress_bytes,
                            Formatters.bytes(current.transferred),
                            Formatters.bytes(current.total)
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (hasThumbnail) Color.White.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 12.dp)
                    )
                }
            }

            is PreviewContent.Image -> DesktopZoomableImage(
                model = current.model,
                thumbnailModel = current.thumbnailModel,
                contentDescription = file.name,
                onTap = { onPlayerControlsVisibilityChange(!chromeVisible) }
            )

            is PreviewContent.LocalMedia -> if (VlcPlayback.available) {
                IplusDesktopMediaPlayer(
                    mrl = current.path,
                    isAudio = current.isAudio,
                    preferredAudioLanguage = preferredAudioLanguage,
                    preferredSubtitleLanguage = preferredSubtitleLanguage,
                    onPreferredAudioLanguage = viewModel::setPreferredAudioLanguage,
                    onPreferredSubtitleLanguage = viewModel::setPreferredSubtitleLanguage,
                    onControlsVisibilityChange = onPlayerControlsVisibilityChange,
                    commands = playerCommands
                )
            } else {
                OpenExternallyState(
                    icon = if (current.isAudio) Icons.Filled.Audiotrack else Icons.Filled.Movie,
                    file = file,
                    path = current.path,
                    snackbarHostState = snackbarHostState
                )
            }

            is PreviewContent.Pdf -> OpenExternallyState(
                icon = Icons.Filled.PictureAsPdf,
                file = file,
                path = current.path,
                snackbarHostState = snackbarHostState
            )

            is PreviewContent.StreamedMedia -> if (VlcPlayback.available) {
                InlineStreamPlayer(
                    file = file,
                    content = current,
                    preferredAudioLanguage = preferredAudioLanguage,
                    preferredSubtitleLanguage = preferredSubtitleLanguage,
                    onPreferredAudioLanguage = viewModel::setPreferredAudioLanguage,
                    onPreferredSubtitleLanguage = viewModel::setPreferredSubtitleLanguage,
                    onControlsVisibilityChange = onPlayerControlsVisibilityChange,
                    playerCommands = playerCommands
                )
            } else {
                StreamState(
                    file = file,
                    content = current,
                    onDownload = { viewModel.download(file) },
                    snackbarHostState = snackbarHostState
                )
            }

            is PreviewContent.PlainText -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp)
            ) {
                if (MimeTypes.isMarkdown(file.mimeType)) {
                    MarkdownText(
                        text = current.text,
                        onOpenUrl = { url -> urlOpener.open(url) }
                    )
                } else {
                    LinkedText(
                        text = current.text,
                        style = MaterialTheme.typography.bodySmall
                            .copy(fontFamily = FontFamily.Monospace)
                            .copy(color = MaterialTheme.colorScheme.onSurface),
                        linkColor = MaterialTheme.colorScheme.primary,
                        onOpenUrl = { url -> urlOpener.open(url) }
                    )
                }
                if (current.truncated) {
                    Text(
                        text = stringResource(Res.string.preview_truncated_download_view),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            is PreviewContent.Archive -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)
            ) {
                items(current.entries) { entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (entry.isDirectory) {
                                Icons.Filled.Folder
                            } else {
                                Icons.AutoMirrored.Filled.InsertDriveFile
                            },
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = entry.name,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!entry.isDirectory) {
                            Text(
                                text = Formatters.bytes(entry.sizeBytes),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            is PreviewContent.RequiresDownload -> DownloadState(
                sizeBytes = current.sizeBytes,
                onDownload = { viewModel.download(file) }
            )

            is PreviewContent.Unsupported -> EmptyState(
                icon = Icons.Outlined.Description,
                title = stringResource(Res.string.preview_no_preview),
                description = stringResource(current.reasonRes),
                actionLabel = if (file.hasLocalCopy) null else stringResource(Res.string.common_download),
                onAction = if (file.hasLocalCopy) null else ({ viewModel.download(file) })
            )

            is PreviewContent.PolicyBlocked -> EmptyState(
                icon = Icons.Outlined.Description,
                title = if (com.novo.drive.presentation.common.isBengaliUi()) "স্ট্রিমিং সীমাবদ্ধ" else "Streaming Restricted",
                description = current.message,
                actionLabel = if (file.hasLocalCopy) null else stringResource(Res.string.common_download),
                onAction = if (file.hasLocalCopy) null else ({ viewModel.download(file) })
            )

            is PreviewContent.Failed -> ErrorState(message = stringResource(current.messageRes))
        }
    }
}

private val TOP_BAR_INSET = 72.dp

@Composable
private fun OpenExternallyState(
    icon: ImageVector,
    file: DriveFile,
    path: String,
    snackbarHostState: SnackbarHostState
) {
    var openFailed by remember(path) { mutableStateOf(false) }
    if (openFailed) {
        LaunchedEffect(path) {
            snackbarHostState.showSnackbar(getString(DesktopRes.string.preview_open_failed))
            openFailed = false
        }
    }
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = Formatters.bytes(file.sizeBytes),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Button(onClick = { if (!openExternally(path)) openFailed = true }) {
            Text(stringResource(DesktopRes.string.preview_open_externally))
        }
    }
}

@Composable
private fun InlineStreamPlayer(
    file: DriveFile,
    content: PreviewContent.StreamedMedia,
    preferredAudioLanguage: String,
    preferredSubtitleLanguage: String,
    onPreferredAudioLanguage: (String) -> Unit,
    onPreferredSubtitleLanguage: (String) -> Unit,
    onControlsVisibilityChange: (Boolean) -> Unit,
    playerCommands: Flow<DesktopPlayerCommand> = emptyFlow()
) {
    val streamServer = koinInject<MediaStreamServer>()
    val telegramClient = koinInject<TelegramClient>()
    val streamCrypto = koinInject<StreamCrypto>()
    val wrappedKeyRepository = koinInject<WrappedKeyRepository>()
    var streamUrl by remember(file.id) { mutableStateOf<String?>(null) }
    DisposableEffect(file.id) {
        val url = streamServer.serve(file.name, file.mimeType) {
            if (content.parts.isEmpty()) {
                TelegramMediaByteSource(telegramClient, content.remoteFileId)
            } else {
                PartedMediaByteSource(
                    telegramClient = telegramClient,
                    streamCrypto = streamCrypto,
                    parts = content.parts,
                    encrypted = content.encrypted,
                    contentKey = if (content.encrypted) {
                        wrappedKeyRepository.get(CryptoKeys.CONTENT)
                    } else {
                        null
                    }
                )
            }
        }
        streamUrl = url
        onDispose {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                streamServer.release(url)
            }
        }
    }
    val url = streamUrl
    if (url == null) {
        LoadingState()
    } else {
        IplusDesktopMediaPlayer(
            mrl = url,
            isAudio = content.isAudio,
            preferredAudioLanguage = preferredAudioLanguage,
            preferredSubtitleLanguage = preferredSubtitleLanguage,
            onPreferredAudioLanguage = onPreferredAudioLanguage,
            onPreferredSubtitleLanguage = onPreferredSubtitleLanguage,
            onControlsVisibilityChange = onControlsVisibilityChange,
            commands = playerCommands
        )
    }
}

@Composable
private fun StreamState(
    file: DriveFile,
    content: PreviewContent.StreamedMedia,
    onDownload: () -> Unit,
    snackbarHostState: SnackbarHostState
) {
    val streamServer = koinInject<MediaStreamServer>()
    val player = koinInject<ExternalMediaPlayer>()
    val telegramClient = koinInject<TelegramClient>()
    val streamCrypto = koinInject<StreamCrypto>()
    val wrappedKeyRepository = koinInject<WrappedKeyRepository>()

    var playFailed by remember(file.id) { mutableStateOf(false) }
    if (playFailed) {
        LaunchedEffect(file.id) {
            snackbarHostState.showSnackbar(getString(DesktopRes.string.preview_open_failed))
            playFailed = false
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = if (content.isAudio) Icons.Filled.Audiotrack else Icons.Filled.Movie,
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = Formatters.bytes(file.sizeBytes),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Button(onClick = {
            val url = streamServer.serve(file.name, file.mimeType) {
                if (content.parts.isEmpty()) {
                    TelegramMediaByteSource(telegramClient, content.remoteFileId)
                } else {
                    PartedMediaByteSource(
                        telegramClient = telegramClient,
                        streamCrypto = streamCrypto,
                        parts = content.parts,
                        encrypted = content.encrypted,
                        contentKey = if (content.encrypted) {
                            wrappedKeyRepository.get(CryptoKeys.CONTENT)
                        } else {
                            null
                        }
                    )
                }
            }
            if (!player.play(url)) playFailed = true
        }) {
            Text(stringResource(DesktopRes.string.preview_stream))
        }
        OutlinedButton(onClick = onDownload) {
            Text(stringResource(Res.string.common_download))
        }
    }
}

@Composable
private fun DownloadState(sizeBytes: Long, onDownload: () -> Unit) {
    EmptyState(
        icon = Icons.Filled.Download,
        title = stringResource(Res.string.preview_download_view),
        description = stringResource(
            Res.string.preview_requires_download,
            Formatters.bytes(sizeBytes)
        ),
        actionLabel = stringResource(Res.string.common_download),
        onAction = onDownload
    )
}

private fun openExternally(path: String): Boolean = runCatching {
    val target = File(path)
    check(target.exists())
    Desktop.getDesktop().open(target)
}.isSuccess

internal enum class DesktopKeyAction {
    PLAYER_PLAY_PAUSE,
    PLAYER_SEEK_BACK,
    PLAYER_SEEK_FORWARD,
    PLAYER_TOGGLE_MUTE,
    TOGGLE_FULLSCREEN,
    EXIT_FULLSCREEN,
    NAVIGATE_BACK,
    PAGER_PREVIOUS,
    PAGER_NEXT,
    NONE
}

internal fun resolveDesktopPreviewKeyAction(
    key: Key,
    isMediaPage: Boolean,
    isFullscreen: Boolean,
    hasOpenDialog: Boolean
): DesktopKeyAction {
    if (hasOpenDialog) return DesktopKeyAction.NONE
    return when (key) {
        Key.Escape -> if (isFullscreen) {
            DesktopKeyAction.EXIT_FULLSCREEN
        } else {
            DesktopKeyAction.NAVIGATE_BACK
        }
        Key.F -> if (isMediaPage) DesktopKeyAction.TOGGLE_FULLSCREEN else DesktopKeyAction.NONE
        Key.Spacebar, Key.K -> if (isMediaPage) {
            DesktopKeyAction.PLAYER_PLAY_PAUSE
        } else {
            DesktopKeyAction.NONE
        }
        Key.M -> if (isMediaPage) DesktopKeyAction.PLAYER_TOGGLE_MUTE else DesktopKeyAction.NONE
        Key.DirectionLeft -> if (isMediaPage) {
            DesktopKeyAction.PLAYER_SEEK_BACK
        } else {
            DesktopKeyAction.PAGER_PREVIOUS
        }
        Key.DirectionRight -> if (isMediaPage) {
            DesktopKeyAction.PLAYER_SEEK_FORWARD
        } else {
            DesktopKeyAction.PAGER_NEXT
        }
        else -> DesktopKeyAction.NONE
    }
}
