package com.novo.drive.presentation.search

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.presentation.common.AppBackHandler
import com.novo.drive.presentation.common.CollectSnackbarMessages
import com.novo.drive.presentation.common.isBengaliUi
import com.novo.drive.presentation.components.ActionMenu
import com.novo.drive.presentation.components.CollectShareHost
import com.novo.drive.presentation.components.CollectionShortcuts
import com.novo.drive.presentation.components.FileInfoSheet
import com.novo.drive.presentation.components.FileListItem
import com.novo.drive.presentation.components.FolderRow
import com.novo.drive.presentation.components.ShareLinkDialog
import com.novo.drive.presentation.components.craft.CraftEmptyState
import com.novo.drive.presentation.components.craft.CraftSearchBar
import com.novo.drive.presentation.components.craft.CraftSpacing
import com.novo.drive.presentation.components.keyboardCollection
import com.novo.drive.presentation.components.keyboardCollectionItem
import com.novo.drive.presentation.components.LoadingState
import com.novo.drive.presentation.components.MenuAction
import com.novo.drive.presentation.components.label
import com.novo.drive.presentation.components.liftedTopAppBarColors
import com.novo.drive.presentation.components.rememberKeyboardCollection
import com.novo.drive.presentation.components.rememberToolbarLift
import com.novo.drive.presentation.preview.PreviewSequence
import com.novo.drive.resources.Res
import com.novo.drive.resources.app_backed_up
import com.novo.drive.resources.app_no_results
import com.novo.drive.resources.app_not_backed_up
import com.novo.drive.resources.app_nothing_matches_search
import com.novo.drive.resources.app_search_drive
import com.novo.drive.resources.app_search_files
import com.novo.drive.resources.app_search_name_filter_type
import com.novo.drive.resources.common_actions
import com.novo.drive.resources.common_add_favorites
import com.novo.drive.resources.common_back
import com.novo.drive.resources.common_clear
import com.novo.drive.resources.common_download
import com.novo.drive.resources.common_make_available_offline
import com.novo.drive.resources.common_move_trash
import com.novo.drive.resources.common_remove_from_offline
import com.novo.drive.resources.common_select_all
import com.novo.drive.resources.common_share
import com.novo.drive.resources.search_open_folder
import com.novo.drive.resources.search_section_files
import com.novo.drive.resources.search_section_folders
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    onBack: () -> Unit,
    onOpenFile: (String, PreviewSequence) -> Unit,
    onOpenFolder: (String, String?) -> Unit,
    initialCategory: FileCategory? = null,
    viewModel: SearchViewModel = koinViewModel()
) {
    LaunchedEffect(initialCategory) {
        if (initialCategory != null) {
            viewModel.setCategory(initialCategory)
        }
    }
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    val listState = rememberLazyListState()
    val lifted by rememberToolbarLift(listState)
    var showSelectionMenu by remember { mutableStateOf(false) }
    var infoTarget by remember { mutableStateOf<DriveFile?>(null) }
    var shareLinkTarget by remember { mutableStateOf<DriveFile?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    CollectSnackbarMessages(viewModel.messages, snackbarHostState)
    CollectShareHost(session = viewModel.shareSession)

    AppBackHandler(enabled = state.selectionMode) { viewModel.clearSelection() }

    val folderStart = if (state.folders.isNotEmpty()) 1 else 0
    val fileStart = if (state.folders.isNotEmpty()) {
        folderStart + state.folders.size + if (state.results.isNotEmpty()) 1 else 0
    } else {
        0
    }
    val fileIdAt: (Int) -> String? = { index -> state.results.getOrNull(index - fileStart)?.id }
    val keyboard = rememberKeyboardCollection(listState) { index ->
        index >= fileStart || index in folderStart until folderStart + state.folders.size
    }
    val shortcuts = CollectionShortcuts(
        onToggleSelect = { index -> fileIdAt(index)?.let(viewModel::toggleSelection) },
        onSelectAll = viewModel::selectAll,
        onDelete = { index ->
            if (!state.selectionMode) fileIdAt(index)?.let(viewModel::toggleSelection)
            viewModel.trashSelected()
        },
        onBack = onBack,
        onClear = if (state.selectionMode) viewModel::clearSelection else null
    )

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (state.selectionMode) {
                SearchSelectionBar(
                    state = state,
                    lifted = lifted,
                    menuExpanded = showSelectionMenu,
                    onMenuExpandedChange = { showSelectionMenu = it },
                    viewModel = viewModel,
                    onOpenFolder = onOpenFolder,
                    onShareLink = { shareLinkTarget = it }
                )
            } else {
                TopAppBar(
                    colors = liftedTopAppBarColors(lifted),
                    title = {
                        CraftSearchBar(
                            query = state.query,
                            onQueryChange = viewModel::setQuery,
                            placeholder = stringResource(Res.string.app_search_files),
                            modifier = Modifier.fillMaxWidth(),
                            trailingIcon = {
                                if (state.query.isNotEmpty()) {
                                    IconButton(onClick = { viewModel.setQuery("") }) {
                                        Icon(
                                            Icons.Filled.Close,
                                            contentDescription = stringResource(Res.string.common_clear)
                                        )
                                    }
                                }
                            }
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(Res.string.common_back)
                            )
                        }
                    }
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding())
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = CraftSpacing.Sm, vertical = CraftSpacing.Xxs),
                horizontalArrangement = Arrangement.spacedBy(CraftSpacing.Xs)
            ) {
                FilterChip(
                    selected = state.filters.backedUpOnly,
                    onClick = { viewModel.setBackedUpOnly(!state.filters.backedUpOnly) },
                    label = { Text(stringResource(Res.string.app_backed_up)) }
                )
                FilterChip(
                    selected = state.filters.notBackedUpOnly,
                    onClick = { viewModel.setNotBackedUpOnly(!state.filters.notBackedUpOnly) },
                    label = { Text(stringResource(Res.string.app_not_backed_up)) }
                )
                FileCategory.entries.forEach { category ->
                    FilterChip(
                        selected = state.filters.category == category,
                        onClick = {
                            viewModel.setCategory(
                                if (state.filters.category == category) null else category
                            )
                        },
                        label = { Text(category.label()) }
                    )
                }
            }

            when {
                state.searching -> LoadingState()
                !state.searched -> CraftEmptyState(
                    icon = Icons.Outlined.Search,
                    title = stringResource(Res.string.app_search_drive),
                    subtitle = stringResource(Res.string.app_search_name_filter_type)
                )

                state.results.isEmpty() && state.folders.isEmpty() -> CraftEmptyState(
                    icon = Icons.Outlined.Search,
                    title = stringResource(Res.string.app_no_results),
                    subtitle = stringResource(Res.string.app_nothing_matches_search)
                )

                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .keyboardCollection(
                            keyboard,
                            state.folders.size + state.results.size,
                            shortcuts
                        ),
                    contentPadding = PaddingValues(
                        start = CraftSpacing.Sm,
                        end = CraftSpacing.Sm,
                        top = CraftSpacing.Sm,
                        bottom = CraftSpacing.Sm + padding.calculateBottomPadding()
                    )
                ) {
                    if (state.folders.isNotEmpty()) {
                        item(key = "folders_header") {
                            SearchSectionHeader(
                                title = stringResource(Res.string.search_section_folders),
                                modifier = Modifier.animateItem()
                            )
                        }
                        itemsIndexed(state.folders, key = { _, it -> "folder_${it.id}" }) { index, folder ->
                            FolderRow(
                                folder = folder,
                                onClick = { onOpenFolder(folder.id, null) },
                                modifier = Modifier
                                    .keyboardCollectionItem(keyboard, folderStart + index, index)
                                    .animateItem()
                            )
                        }
                        if (state.results.isNotEmpty()) {
                            item(key = "files_header") {
                                SearchSectionHeader(
                                    title = stringResource(Res.string.search_section_files),
                                    modifier = Modifier.animateItem()
                                )
                            }
                        }
                    }
                    itemsIndexed(state.results, key = { _, it -> it.id }) { index, file ->
                        FileListItem(
                            file = file,
                            selected = file.id in state.selection,
                            selectionMode = state.selectionMode,
                            onClick = {
                                if (state.selectionMode) {
                                    viewModel.toggleSelection(file.id)
                                } else {
                                    onOpenFile(
                                        file.id,
                                        PreviewSequence(
                                            nameQuery = state.query.takeIf { it.isNotBlank() },
                                            categories = state.filters.category
                                                ?.let { category -> listOf(category) }
                                                .orEmpty(),
                                            sortField = state.filters.sortField,
                                            sortDirection = state.filters.sortDirection
                                        )
                                    )
                                }
                            },
                            onLongClick = { viewModel.toggleSelection(file.id) },
                            onMoreClick = { infoTarget = file },
                            modifier = Modifier
                                .keyboardCollectionItem(
                                    keyboard,
                                    fileStart + index,
                                    state.folders.size + index
                                )
                                .animateItem()
                        )
                    }
                }
            }
        }
    }

    infoTarget?.let { file ->
        FileInfoSheet(
            file = file,
            onDismiss = { infoTarget = null }
        )
    }

    shareLinkTarget?.let { file ->
        ShareLinkDialog(
            file = file,
            onDismiss = { shareLinkTarget = null }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchSelectionBar(
    state: SearchUiState,
    lifted: Boolean,
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
    viewModel: SearchViewModel,
    onOpenFolder: (String, String?) -> Unit,
    onShareLink: (DriveFile) -> Unit
) {
    val isBn = isBengaliUi()
    val selectedFile = state.selectedFiles.singleOrNull()
    val folderId = selectedFile?.folderId
    val actions = buildList {
        add(
            MenuAction(
                label = stringResource(Res.string.common_share),
                icon = Icons.Filled.Share
            ) { viewModel.shareSelected() }
        )
        if (selectedFile != null) {
            add(
                MenuAction(
                    label = if (isBn) "শেয়ার লিংক" else "Share link",
                    icon = Icons.Filled.Link
                ) { onShareLink(selectedFile) }
            )
        }
        if (folderId != null && selectedFile.isArchived != true) {
            add(
                MenuAction(
                    label = stringResource(Res.string.search_open_folder),
                    icon = Icons.Filled.FolderOpen
                ) {
                    viewModel.clearSelection()
                    onOpenFolder(folderId, selectedFile.id)
                }
            )
        }
        if (state.capabilities.canDownload) {
            add(
                MenuAction(
                    label = stringResource(Res.string.common_download),
                    icon = Icons.Filled.Download
                ) { viewModel.downloadSelected() }
            )
        }
        add(
            MenuAction(
                label = stringResource(Res.string.common_add_favorites),
                icon = Icons.Filled.StarOutline
            ) { viewModel.favoriteSelected() }
        )
        add(
            MenuAction(
                label = stringResource(
                    if (state.allSelectedAvailableOffline) {
                        Res.string.common_remove_from_offline
                    } else {
                        Res.string.common_make_available_offline
                    }
                ),
                icon = Icons.Filled.OfflinePin
            ) { viewModel.setSelectedAvailableOffline(!state.allSelectedAvailableOffline) }
        )
        add(
            MenuAction(
                label = stringResource(Res.string.common_move_trash),
                icon = Icons.Filled.DeleteOutline
            ) { viewModel.trashSelected() }
        )
    }

    TopAppBar(
        colors = liftedTopAppBarColors(lifted),
        title = { Text(state.selection.size.toString()) },
        navigationIcon = {
            IconButton(onClick = viewModel::clearSelection) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = stringResource(Res.string.common_clear)
                )
            }
        },
        actions = {
            IconButton(onClick = viewModel::selectAll) {
                Icon(
                    Icons.Filled.SelectAll,
                    contentDescription = stringResource(Res.string.common_select_all)
                )
            }
            Box {
                IconButton(onClick = { onMenuExpandedChange(true) }) {
                    Icon(
                        Icons.Filled.MoreVert,
                        contentDescription = stringResource(Res.string.common_actions)
                    )
                }
                ActionMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { onMenuExpandedChange(false) },
                    actions = actions
                )
            }
        }
    )
}

@Composable
private fun SearchSectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .padding(start = CraftSpacing.Xxs, top = CraftSpacing.Xs, bottom = CraftSpacing.Xs)
            .semantics { heading() }
    )
}
