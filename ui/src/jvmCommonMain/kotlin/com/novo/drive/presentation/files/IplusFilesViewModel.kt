package com.novo.drive.presentation.files

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.filter
import com.novo.drive.core.common.AppResult
import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.core.files.DeleteConsentRequest
import com.novo.drive.core.files.FileImporter
import com.novo.drive.core.files.ImportSource
import com.novo.drive.core.files.MimeTypes
import com.novo.drive.core.files.PendingShare
import com.novo.drive.core.files.ShareFilePreparer
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.domain.model.DriveFolder
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.domain.model.FileQuerySpec
import com.novo.drive.domain.model.FileSortField
import com.novo.drive.domain.model.SortDirection
import com.novo.drive.domain.model.UserPreferences
import com.novo.drive.domain.repository.FileRepository
import com.novo.drive.domain.repository.SettingsRepository
import com.novo.drive.domain.repository.SyncRepository
import com.novo.drive.domain.repository.TransferRepository
import com.novo.drive.domain.repository.TrashRepository
import com.novo.drive.domain.usecase.MakeAvailableOfflineUseCase
import com.novo.drive.presentation.common.IplusProtectedZipBundler
import com.novo.drive.presentation.common.ListPosition
import com.novo.drive.presentation.common.UiText
import com.novo.drive.presentation.common.toUiText
import com.novo.drive.presentation.components.GridZoomLevel
import com.novo.drive.presentation.components.SelectionCapabilities
import com.novo.drive.presentation.components.SharePreparationSession
import com.novo.drive.presentation.components.zoomedIn
import com.novo.drive.presentation.components.zoomedOut
import com.novo.drive.presentation.navigation.Route
import com.novo.drive.resources.Res
import com.novo.drive.resources.files_copied_all
import com.novo.drive.resources.files_copied_partial
import com.novo.drive.resources.files_cut_count
import com.novo.drive.resources.files_import_copied
import com.novo.drive.resources.files_import_duplicates
import com.novo.drive.resources.files_import_failed
import com.novo.drive.resources.files_import_preparing
import com.novo.drive.resources.files_import_restored
import com.novo.drive.resources.files_import_uploading
import com.novo.drive.resources.files_import_uploading_copied
import com.novo.drive.resources.files_import_uploading_duplicates
import com.novo.drive.resources.files_import_uploading_failed
import com.novo.drive.resources.files_import_uploading_restored
import com.novo.drive.resources.files_kept_offline_copies
import com.novo.drive.resources.files_moving_to_trash
import com.novo.drive.resources.files_queued_for_download
import com.novo.drive.resources.files_queued_for_upload
import com.novo.drive.resources.files_queued_partial
import com.novo.drive.resources.files_removed_local_copies
import com.novo.drive.resources.files_root_name
import com.novo.drive.resources.files_share_needs_local
import com.novo.drive.resources.files_sync_result
import com.novo.drive.resources.message_moved_count
import com.novo.drive.resources.message_moved_to_trash_count
import com.novo.drive.resources.message_nothing_to_download
import com.novo.drive.resources.note_not_editable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class IplusFilesViewModel(
    savedStateHandle: SavedStateHandle,
    private val fileRepository: FileRepository,
    private val trashRepository: TrashRepository,
    private val transferRepository: TransferRepository,
    private val settingsRepository: SettingsRepository,
    private val syncRepository: SyncRepository,
    private val fileImporter: FileImporter,
    private val pendingShare: PendingShare,
    private val makeAvailableOffline: MakeAvailableOfflineUseCase,
    private val clipboard: IplusFileClipboard,
    private val storagePaths: AppStoragePaths,
    shareFilePreparer: ShareFilePreparer
) : ViewModel() {

    private val route: Route.Files = savedStateHandle.toRoute<Route.Files>()
    private val folderId: String? = route.folderId
    private val secondVault: Boolean = route.secondVault

    val listPosition = ListPosition(savedStateHandle)

    private val selection = MutableStateFlow<Set<String>>(emptySet())
    private val folderSelection = MutableStateFlow<Set<String>>(emptySet())

    private val _working = MutableStateFlow<UiText?>(null)
    val working: StateFlow<UiText?> = _working.asStateFlow()

    private var rangeBase: Pair<Set<String>, Set<String>>? = null
    private val _allSelected = MutableStateFlow(false)
    val allSelected: StateFlow<Boolean> = _allSelected.asStateFlow()

    private val _messages = MutableSharedFlow<UiText>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    private val _folderInfoTarget = MutableStateFlow<DriveFolder?>(null)
    val folderInfoTarget: StateFlow<DriveFolder?> = _folderInfoTarget.asStateFlow()

    private val _editRequests = MutableSharedFlow<IplusEditNoteRequest>(extraBufferCapacity = 2)
    val editRequests = _editRequests.asSharedFlow()

    val shareSession = SharePreparationSession(
        preparer = shareFilePreparer,
        scope = viewModelScope,
        onMessage = { _messages.tryEmit(it) }
    )
    val shareRequests: Flow<IplusShareRequest> get() = shareSession.requests

    private val _infoTarget = MutableStateFlow<DriveFile?>(null)
    val infoTarget: StateFlow<DriveFile?> = _infoTarget.asStateFlow()

    private val _copying = MutableStateFlow(false)
    val copying: StateFlow<Boolean> = _copying.asStateFlow()

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    private val _selectedQuickFilter = MutableStateFlow(IplusQuickFileFilter.ALL)
    val selectedQuickFilter: StateFlow<IplusQuickFileFilter> = _selectedQuickFilter.asStateFlow()

    fun setQuickFilter(filter: IplusQuickFileFilter) {
        _selectedQuickFilter.value = filter
    }

    fun refresh() {
        if (_refreshing.value) return
        _refreshing.update { true }
        viewModelScope.launch {
            val startedAt = System.currentTimeMillis()
            when (val result = syncRepository.fullResync()) {
                is AppResult.Success -> {
                    val stats = result.value
                    if (stats.inserted > 0 || stats.updated > 0) {
                        _messages.tryEmit(
                            UiText.Resource(
                                Res.string.files_sync_result,
                                stats.inserted,
                                stats.updated
                            )
                        )
                    }
                }

                is AppResult.Failure -> _messages.tryEmit(result.error.toUiText())
            }
            val elapsed = System.currentTimeMillis() - startedAt
            if (elapsed < MIN_REFRESH_VISIBLE_MS) delay((MIN_REFRESH_VISIBLE_MS - elapsed).milliseconds)
            _refreshing.update { false }
        }
    }

    private val currentFolder: Flow<DriveFolder?> = folderFlow()

    private val querySpec: Flow<FileQuerySpec> =
        combine(
            settingsRepository.preferences,
            currentFolder,
            _selectedQuickFilter
        ) { prefs, folder, filter ->
            val (categories, extensions) = when (filter) {
                IplusQuickFileFilter.ALL -> emptyList<FileCategory>() to emptyList<String>()
                IplusQuickFileFilter.MEDIA -> listOf(FileCategory.IMAGE, FileCategory.VIDEO) to emptyList()
                IplusQuickFileFilter.DOCS -> listOf(FileCategory.DOCUMENT) to emptyList()
                IplusQuickFileFilter.APKS -> emptyList<FileCategory>() to listOf("apk", "apks", "xapk", "aab")
                IplusQuickFileFilter.ARCHIVES -> listOf(FileCategory.ARCHIVE) to emptyList()
            }
            FileQuerySpec(
                folderId = folderId,
                filterByFolder = true,
                showHidden = folder?.isHidden == true,
                showArchived = folder?.isArchived == true,
                sortField = prefs.sortField,
                sortDirection = prefs.sortDirection,
                categories = categories,
                extensions = extensions
            )
        }.distinctUntilChanged()

    val pagedFiles: Flow<PagingData<DriveFile>> = combine(
        querySpec.flatMapLatest { fileRepository.pagedFiles(it) }.cachedIn(viewModelScope),
        settingsRepository.preferences,
        currentFolder
    ) { paging, prefs, folder ->
        if (!secondVault && folder?.isHidden == true && prefs.secondVaultFileIds.isNotEmpty()) {
            paging.filter { it.id !in prefs.secondVaultFileIds }
        } else {
            paging
        }
    }.cachedIn(viewModelScope)

    /**
     * Follows the selected rows, so an action taken from the menu updates the menu that is still
     * open.
     */
    private val selectionCapabilities: Flow<Pair<Set<String>, SelectionCapabilities>> = selection
        .flatMapLatest { ids ->
            if (ids.isEmpty()) {
                flowOf(ids to SelectionCapabilities.of(emptyList()))
            } else {
                flow {
                    fileRepository.reconcileLocalCopies(ids.toList())
                    emitAll(
                        fileRepository.observeFilesByIds(ids.toList())
                            .map { files -> ids to SelectionCapabilities.of(files) }
                    )
                }
            }
        }

    val uiState: StateFlow<IplusFilesUiState> = combine(
        combine(settingsRepository.preferences, _selectedQuickFilter) { prefs, filter -> prefs to filter },
        selectionCapabilities,
        folderSelection,
        currentFolder,
        combine(settingsRepository.preferences, currentFolder) { prefs, folder ->
            prefs to folder
        }.flatMapLatest { (prefs, folder) ->
            fileRepository.observeFolders(
                parentId = folderId,
                showHidden = folder?.isHidden == true,
                showArchived = folder?.isArchived == true,
                sortField = prefs.sortField,
                sortDirection = prefs.sortDirection
            ).map { list ->
                if (!secondVault && folder?.isHidden == true && prefs.secondVaultFolderIds.isNotEmpty()) {
                    list.filter { it.id !in prefs.secondVaultFolderIds }
                } else {
                    list
                }
            }
        }
    ) { (prefs, quickFilter), selectionState, selectedFolders, folder, folders ->
        val (selected, capabilities) = selectionState
        IplusFilesUiState(
            folderId = folderId,
            folderName = folder?.name?.let { UiText.Plain(it) }
                ?: UiText.Resource(Res.string.files_root_name),
            breadcrumbs = breadcrumbsFor(folder),
            folders = folders,
            selection = selected,
            folderSelection = selectedFolders,
            viewMode = prefs.viewMode,
            gridSize = prefs.gridSize,
            sortField = prefs.sortField,
            sortDirection = prefs.sortDirection,
            showHidden = prefs.showHiddenFiles,
            loaded = true,
            capabilities = capabilities,
            selectedQuickFilter = quickFilter
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), IplusFilesUiState())

    private fun folderFlow(): Flow<DriveFolder?> =
        folderId?.let { fileRepository.observeFolder(it) }
            ?: MutableStateFlow<DriveFolder?>(null)

    private suspend fun breadcrumbsFor(folder: DriveFolder?): List<IplusFolderCrumb> {
        val trail = ArrayDeque<IplusFolderCrumb>()
        var current = folder
        var guard = 0
        while (current != null && guard++ < MAX_BREADCRUMB_DEPTH) {
            trail.addFirst(IplusFolderCrumb(current.id, UiText.Plain(current.name)))
            current = current.parentId?.let { fileRepository.getFolder(it) }
        }
        trail.addFirst(IplusFolderCrumb(null, UiText.Resource(Res.string.files_root_name)))
        return trail.toList()
    }

    fun toggleSelection(fileId: String) {
        _allSelected.update { false }
        selection.update { current ->
            if (fileId in current) current - fileId else current + fileId
        }
    }

    fun toggleFolderSelection(folderId: String) {
        _allSelected.update { false }
        folderSelection.update { current ->
            if (folderId in current) current - folderId else current + folderId
        }
    }

    fun clearSelection() {
        _allSelected.update { false }
        selection.update { emptySet() }
        folderSelection.update { emptySet() }
    }

    fun selectAll() {
        viewModelScope.launch {
            val prefs = settingsRepository.preferences.first()
            val folder = currentFolder.first()
            val ids = fileRepository.fileIds(querySpec.first()).toSet()
            val isHidden = folder?.isHidden == true
            val filteredIds = filterSecondVaultSelection(
                ids = ids,
                secondVaultIds = prefs.secondVaultFileIds,
                secondVault = secondVault,
                isHiddenFolder = isHidden
            )
            val folderIds = uiState.value.folders.map { it.id }.toSet()
            val filteredFolderIds = filterSecondVaultSelection(
                ids = folderIds,
                secondVaultIds = prefs.secondVaultFolderIds,
                secondVault = secondVault,
                isHiddenFolder = isHidden
            )
            folderSelection.update { filteredFolderIds }
            selection.update { filteredIds }
            _allSelected.update { true }
        }
    }

    fun startRangeSelection() {
        rangeBase = selection.value to folderSelection.value
    }

    fun extendRangeSelection(fileIds: List<String>, folderIds: List<String>) {
        val base = rangeBase ?: return
        _allSelected.update { false }
        selection.update { base.first + fileIds }
        folderSelection.update { base.second + folderIds }
    }

    fun endRangeSelection() {
        rangeBase = null
    }

    fun zoomIn() = applyZoom(GridZoomLevel::zoomedIn)

    fun zoomOut() = applyZoom(GridZoomLevel::zoomedOut)

    private fun applyZoom(transform: (GridZoomLevel) -> GridZoomLevel) = updatePrefs { prefs ->
        val next = transform(GridZoomLevel(prefs.viewMode, prefs.gridSize))
        prefs.copy(viewMode = next.viewMode, gridSize = next.gridSize)
    }

    fun setSort(field: FileSortField, direction: SortDirection) =
        updatePrefs { it.copy(sortField = field, sortDirection = direction) }

    suspend fun createFolderIn(parentId: String?, name: String): Boolean =
        when (val result = fileRepository.createFolder(parentId, name)) {
            is AppResult.Success -> true
            is AppResult.Failure -> {
                _messages.tryEmit(result.error.toUiText())
                false
            }
        }

    fun createFolder(name: String) {
        viewModelScope.launch {
            when (val result = fileRepository.createFolder(folderId, name)) {
                is AppResult.Success -> Unit
                is AppResult.Failure -> _messages.tryEmit(result.error.toUiText())
            }
        }
    }

    private val _renameTarget = MutableStateFlow<IplusRenameTarget?>(null)
    val renameTarget: StateFlow<IplusRenameTarget?> = _renameTarget.asStateFlow()

    fun requestRenameSelected() =
        requestRename(selection.value.singleOrNull(), folderSelection.value.singleOrNull())

    fun requestRename(fileId: String?, folderId: String?) {
        viewModelScope.launch {
            _renameTarget.value = when {
                fileId != null && folderId == null ->
                    fileRepository.getFile(fileId)?.let {
                        IplusRenameTarget(it.id, it.name, isFolder = false)
                    }

                folderId != null && fileId == null ->
                    fileRepository.getFolder(folderId)?.let {
                        IplusRenameTarget(it.id, it.name, isFolder = true)
                    }

                else -> null
            }
        }
    }

    fun dismissRename() {
        _renameTarget.value = null
    }

    fun confirmRename(newName: String) {
        val target = _renameTarget.value ?: return
        _renameTarget.value = null
        clearSelection()
        if (target.isFolder) renameFolder(target.id, newName) else renameFile(target.id, newName)
    }

    fun renameFile(fileId: String, newName: String) {
        viewModelScope.launch {
            fileRepository.renameFile(fileId, newName).let {
                if (it is AppResult.Failure) _messages.tryEmit(it.error.toUiText())
            }
        }
    }

    fun renameFolder(id: String, newName: String) {
        viewModelScope.launch {
            fileRepository.renameFolder(id, newName).let {
                if (it is AppResult.Failure) _messages.tryEmit(it.error.toUiText())
            }
        }
    }

    fun trashSelected() {
        val ids = selection.value.toList()
        val folderIds = folderSelection.value.toList()
        val total = ids.size + folderIds.size
        clearSelection()
        viewModelScope.launch {
            val prefs = settingsRepository.preferences.first()
            if (prefs.kunjoAccountType == "SUB") {
                _messages.tryEmit(
                    UiText.Plain(
                        com.novo.drive.core.common.bi(
                            "Deleting files or moving to trash is not permitted on a sub-account.",
                            "সাব-অ্যাকাউন্টে ফাইল ডিলিট বা ট্র্যাশে পাঠানোর অনুমতি নেই",
                            prefs.language,
                        )
                    )
                )
                return@launch
            }
            _working.value = UiText.Resource(Res.string.files_moving_to_trash, total)
            withContext(NonCancellable) {
                if (ids.isNotEmpty()) trashRepository.moveFilesToTrash(ids)
                folderIds.forEach { trashRepository.moveFolderToTrash(it) }
            }
            _working.value = null
            _messages.tryEmit(UiText.Resource(Res.string.message_moved_to_trash_count, total))
        }
    }

    fun uploadSelected() {
        val ids = selection.value.toList()
        clearSelection()
        viewModelScope.launch {
            val prefs = settingsRepository.preferences.first()
            if (prefs.kunjoAccountType == "SUB" && !prefs.kunjoCanUpload) {
                _messages.tryEmit(
                    UiText.Plain(
                        com.novo.drive.core.common.bi(
                            "Cloud uploads are not permitted on a sub-account.",
                            "সাব-অ্যাকাউন্টে ক্লাউড আপলোডের অনুমতি নেই",
                            prefs.language,
                        )
                    )
                )
                return@launch
            }
            var failures = 0
            ids.forEach { id ->
                if (transferRepository.enqueueUpload(id) is AppResult.Failure) failures++
            }
            _messages.tryEmit(
                if (failures == 0) {
                    UiText.Resource(Res.string.files_queued_for_upload, ids.size)
                } else {
                    UiText.Resource(Res.string.files_queued_partial, ids.size - failures, failures)
                }
            )
        }
    }

    fun downloadSelected() {
        val fileIds = selection.value.toList()
        val folderIds = folderSelection.value.toList()
        clearSelection()
        viewModelScope.launch {
            val ids = (
                    fileIds + folderIds.flatMap { fileRepository.fileIdsInTree(it) }
                    ).distinct()
            if (ids.isEmpty()) {
                _messages.tryEmit(UiText.Resource(Res.string.message_nothing_to_download))
                return@launch
            }
            var failures = 0
            ids.forEach { id ->
                if (transferRepository.enqueueDownload(id) is AppResult.Failure) failures++
            }
            _messages.tryEmit(
                if (failures == 0) {
                    UiText.Resource(Res.string.files_queued_for_download, ids.size)
                } else {
                    UiText.Resource(Res.string.files_queued_partial, ids.size - failures, failures)
                }
            )
        }
    }

    fun setSelectedAvailableOffline(available: Boolean) {
        val ids = selection.value.toList()
        val folderIds = folderSelection.value.toList()
        clearSelection()
        viewModelScope.launch {
            val queued = makeAvailableOffline(ids, folderIds, available)
            if (queued > 0) {
                _messages.tryEmit(UiText.Resource(Res.string.files_queued_for_download, queued))
            }
        }
    }

    fun favoriteSelected(favorite: Boolean) {
        val ids = selection.value.toList()
        val folderIds = folderSelection.value.toList()
        clearSelection()
        viewModelScope.launch {
            if (ids.isNotEmpty()) fileRepository.setFilesFavorite(ids, favorite)
            folderIds.forEach { fileRepository.setFolderFavorite(it, favorite) }
        }
    }

    fun hideSelected(hidden: Boolean) {
        val ids = selection.value.toList()
        val folderIds = folderSelection.value.toList()
        clearSelection()
        viewModelScope.launch {
            if (ids.isNotEmpty()) fileRepository.setFilesHidden(ids, hidden)
            folderIds.forEach { fileRepository.setFolderHidden(it, hidden) }
        }
    }

    fun archiveSelected(archived: Boolean) {
        val ids = selection.value.toList()
        val folderIds = folderSelection.value.toList()
        clearSelection()
        viewModelScope.launch {
            if (ids.isNotEmpty()) fileRepository.setFilesArchived(ids, archived)
            folderIds.forEach { fileRepository.setFolderArchived(it, archived) }
        }
    }

    fun moveSelected(targetFolderId: String?) {
        val ids = selection.value.toList()
        val folderIds = folderSelection.value.toList()
        clearSelection()
        move(ids, folderIds, targetFolderId)
    }

    fun cutSelected() {
        val items = IplusCutItems(selection.value.toList(), folderSelection.value.toList())
        val total = items.fileIds.size + items.folderIds.size
        if (total == 0) return
        clearSelection()
        clipboard.cut(items)
        _messages.tryEmit(UiText.Resource(Res.string.files_cut_count, total))
    }

    fun paste() {
        val items = clipboard.take() ?: return
        move(items.fileIds, items.folderIds, folderId)
    }

    private fun move(ids: List<String>, folderIds: List<String>, targetFolderId: String?) {
        viewModelScope.launch {
            var failures = 0
            if (ids.isNotEmpty()) {
                val result = fileRepository.moveFiles(ids, targetFolderId)
                if (result is AppResult.Failure) {
                    _messages.tryEmit(result.error.toUiText())
                    return@launch
                }
            }
            folderIds.forEach { id ->
                val result = fileRepository.moveFolder(id, targetFolderId)
                if (result is AppResult.Failure) {
                    failures++
                    _messages.tryEmit(result.error.toUiText())
                }
            }
            if (failures == 0) _messages.tryEmit(
                UiText.Resource(
                    Res.string.message_moved_count,
                    ids.size + folderIds.size
                )
            )
        }
    }

    fun copySelected(targetFolderId: String?) {
        val ids = selection.value.toList()
        clearSelection()
        _copying.update { true }
        viewModelScope.launch {
            when (val result = fileRepository.copyFiles(ids, targetFolderId)) {
                is AppResult.Success -> _messages.tryEmit(
                    if (result.value == ids.size) {
                        UiText.Resource(Res.string.files_copied_all, result.value)
                    } else {
                        UiText.Resource(Res.string.files_copied_partial, result.value, ids.size)
                    }
                )

                is AppResult.Failure -> _messages.tryEmit(result.error.toUiText())
            }
            _copying.update { false }
        }
    }

    suspend fun childFolders(parentId: String?): List<DriveFolder> =
        fileRepository.observeFolders(parentId, showHidden = true, showArchived = true).first()

    suspend fun folderName(id: String): String =
        fileRepository.getFolder(id)?.name.orEmpty()

    suspend fun parentFolderId(id: String): String? = fileRepository.getFolder(id)?.parentId

    private val _deleteConsentRequests =
        MutableSharedFlow<DeleteConsentRequest>(extraBufferCapacity = 1)
    val deleteConsentRequests = _deleteConsentRequests.asSharedFlow()
    private var pendingLocalCopyIds: List<String> = emptyList()

    fun deleteLocalCopies() {
        val ids = selection.value.toList()
        clearSelection()
        removeLocalCopies(ids)
    }

    fun retryLocalCopyRemoval() {
        removeLocalCopies(pendingLocalCopyIds)
    }

    private fun removeLocalCopies(ids: List<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            when (val result = fileRepository.deleteLocalCopy(ids)) {
                is AppResult.Success -> {
                    val consent = result.value.consentRequest
                    if (consent != null) {
                        pendingLocalCopyIds = ids
                        _deleteConsentRequests.tryEmit(consent)
                    } else {
                        pendingLocalCopyIds = emptyList()
                        val kept = result.value.keptOffline
                        _messages.tryEmit(
                            if (kept > 0 && result.value.deletedCount == 0) {
                                UiText.Resource(Res.string.files_kept_offline_copies, kept)
                            } else {
                                UiText.Resource(
                                    Res.string.files_removed_local_copies,
                                    result.value.deletedCount
                                )
                            }
                        )
                    }
                }

                is AppResult.Failure -> _messages.tryEmit(result.error.toUiText())
            }
        }
    }

    val sharedUris: StateFlow<List<String>> = pendingShare.uris

    fun acceptShare(uris: List<String>, target: String?) {
        pendingShare.clear()
        importAndUpload(uris, target)
    }

    fun dismissShare() = pendingShare.clear()

    /**
     * Imports run outside viewModelScope: preparing a large pick can take
     * minutes, and leaving this screen must not silently cancel it.
     */
    private val importScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _folderConflict = MutableStateFlow<IplusFolderConflict?>(null)
    val folderConflict: StateFlow<IplusFolderConflict?> = _folderConflict.asStateFlow()

    fun importAndUpload(uris: List<String>, target: String? = folderId) {
        if (uris.isEmpty()) return
        importScope.launch {
            val prefs = settingsRepository.preferences.first()
            if (prefs.kunjoAccountType == "SUB" && !prefs.kunjoCanUpload) {
                _messages.tryEmit(
                    UiText.Plain(
                        com.novo.drive.core.common.bi(
                            "Cloud uploads are not permitted on a sub-account.",
                            "সাব-অ্যাকাউন্টে ক্লাউড আপলোডের অনুমতি নেই",
                            prefs.language,
                        )
                    )
                )
                return@launch
            }
            val sources = uris.flatMap { uri -> fileImporter.expand(uri) }
            val existing = fileRepository.folderNamesIn(target)
            val clashes = sources
                .mapNotNull { it.relativeFolder.substringBefore('/').takeIf(String::isNotEmpty) }
                .distinct()
                .filter { name -> existing.any { it.equals(name, ignoreCase = true) } }
            if (clashes.isEmpty()) {
                runImport(sources, target)
                return@launch
            }
            val taken = existing.mapTo(mutableSetOf()) { it.lowercase() }
            val renamed = clashes.associateWith { name ->
                generateSequence(2) { it + 1 }
                    .map { "$name ($it)" }
                    .first { it.lowercase() !in taken }
                    .also { taken += it.lowercase() }
            }
            _folderConflict.value = IplusFolderConflict(clashes, renamed, sources, target)
        }
    }

    fun mergeIntoExistingFolders() {
        val conflict = _folderConflict.getAndUpdate { null } ?: return
        importScope.launch { runImport(conflict.sources, conflict.target) }
    }

    fun keepBothFolders() {
        val conflict = _folderConflict.getAndUpdate { null } ?: return
        val sources = conflict.sources.map { source ->
            val top = source.relativeFolder.substringBefore('/')
            val replacement = conflict.renamed[top] ?: return@map source
            source.copy(relativeFolder = replacement + source.relativeFolder.removePrefix(top))
        }
        importScope.launch { runImport(sources, conflict.target) }
    }

    fun cancelFolderImport() {
        _folderConflict.value = null
    }

    private suspend fun runImport(sources: List<ImportSource>, target: String?) {
        val prefs = settingsRepository.preferences.first()
        val canUpload = prefs.kunjoAccountType != "SUB" || prefs.kunjoCanUpload

        _messages.tryEmit(UiText.Resource(Res.string.files_import_preparing))
        var imported = 0
        var restored = 0
        var duplicates = 0
        var copied = 0
        var failed = 0
        for (source in sources) {
            val destination = fileRepository.resolveImportFolder(
                source.relativeFolder,
                target
            )
            val file = fileImporter.import(source.reference)
            if (file == null) {
                failed++
                continue
            }
            val existing = fileRepository.findDuplicate(file.path)
            if (existing != null) {
                if (existing.folderId == destination) {
                    duplicates++
                } else if (fileRepository.copyFiles(listOf(existing.id), destination)
                    is AppResult.Success
                ) {
                    copied++
                } else {
                    failed++
                }
                fileImporter.discard(file)
                continue
            }
            when (
                val result = fileRepository.importLocalFile(file.path, destination, file.name)
            ) {
                is AppResult.Success -> {
                    val drive = result.value
                    if (drive.hasRemoteCopy) {
                        restored++
                    } else if (canUpload) {
                        transferRepository.enqueueUpload(drive.id)
                        imported++
                    } else {
                        // Imported locally only, no upload permission
                        imported++
                    }
                }

                is AppResult.Failure -> {
                    fileImporter.discard(file)
                    failed++
                }
            }
        }
        _messages.tryEmit(importSummary(imported, restored, duplicates, copied, failed))
    }

    private fun importSummary(
        imported: Int,
        restored: Int,
        duplicates: Int,
        copied: Int,
        failed: Int
    ): UiText = when {
        imported == 0 && restored == 0 && duplicates == 0 && copied > 0 ->
            UiText.Resource(Res.string.files_import_copied, copied)

        imported > 0 && copied > 0 ->
            UiText.Resource(Res.string.files_import_uploading_copied, imported, copied)

        imported == 0 && restored == 0 && duplicates > 0 ->
            UiText.Resource(Res.string.files_import_duplicates, duplicates)

        imported > 0 && duplicates > 0 ->
            UiText.Resource(Res.string.files_import_uploading_duplicates, imported, duplicates)

        imported == 0 && restored > 0 && failed == 0 ->
            UiText.Resource(Res.string.files_import_restored, restored)

        imported == 0 && restored == 0 ->
            UiText.Resource(Res.string.files_import_failed)

        restored > 0 && failed == 0 ->
            UiText.Resource(Res.string.files_import_uploading_restored, imported, restored)

        failed == 0 -> UiText.Resource(Res.string.files_import_uploading, imported)
        else -> UiText.Resource(Res.string.files_import_uploading_failed, imported, failed)
    }

    fun editSelectedNote() {
        val fileId = selection.value.singleOrNull() ?: return
        clearSelection()
        viewModelScope.launch {
            val file = fileRepository.getFiles(listOf(fileId)).firstOrNull() ?: return@launch
            if (!MimeTypes.isText(file.mimeType)) {
                _messages.tryEmit(UiText.Resource(Res.string.note_not_editable))
                return@launch
            }
            _editRequests.tryEmit(
                IplusEditNoteRequest(fileId = file.id, title = file.name.substringBeforeLast('.'))
            )
        }
    }

    fun shareSelected() {
        val ids = selection.value.toList()
        if (ids.isEmpty()) return
        clearSelection()
        viewModelScope.launch {
            shareSession.share(fileRepository.getFiles(ids))
        }
    }

    fun createProtectedZipForSelection(
        name: String,
        password: String,
        encryptAes256: Boolean = true,
        compressionLevel: Int = 1
    ) {
        val selectedFileIds = selection.value.toList()
        val selectedFolderIds = folderSelection.value.toList()
        if (encryptAes256 && password.isBlank()) {
            _messages.tryEmit(
                UiText.Plain(
                    com.novo.drive.core.common.bi(
                        "Enter a password for the AES-256 protected ZIP",
                        "AES-256 সুরক্ষিত জিপের জন্য পাসওয়ার্ড দিন",
                    )
                )
            )
            return
        }
        clearSelection()
        viewModelScope.launch {
            val lang = settingsRepository.preferences.first().language
            _working.value = UiText.Plain(
                com.novo.drive.core.common.bi("Preparing archive...", "আর্কাইভ প্রস্তুত করা হচ্ছে...", lang)
            )
            val result = try {
                val expandedIds = buildSet {
                    addAll(selectedFileIds)
                    selectedFolderIds.forEach { addAll(fileRepository.fileIdsInTree(it)) }
                }.toList()
                val files = fileRepository.getFiles(expandedIds)
                val localPaths = files.mapNotNull { it.localPath }.filter { File(it).exists() }
                if (localPaths.isEmpty()) {
                    _messages.tryEmit(
                        UiText.Plain(
                            com.novo.drive.core.common.bi(
                                "At least one local file is required to create a locked ZIP",
                                "লক জিপ তৈরির জন্য অন্তত একটি লোকাল ফাইল থাকা প্রয়োজন",
                                lang,
                            )
                        )
                    )
                    return@launch
                }
                val outputDir = storagePaths.cacheDir
                IplusProtectedZipBundler.createZip(
                    outputDir = outputDir,
                    archiveBaseName = name.removeSuffix(".zip"),
                    localFilePaths = localPaths,
                    password = password,
                    encryptAes256 = encryptAes256,
                    compressionLevel = compressionLevel
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            } finally {
                _working.value = null
            }
            if (result != null) {
                _messages.tryEmit(
                    UiText.Plain(
                        com.novo.drive.core.common.bi(
                            "Protected ZIP created: ${result.name}",
                            "সুরক্ষিত জিপ সফলভাবে তৈরি হয়েছে: ${result.name}",
                            lang,
                        )
                    )
                )
                importAndUpload(listOf(result.absolutePath), folderId)
            } else {
                _messages.tryEmit(
                    UiText.Plain(
                        com.novo.drive.core.common.bi(
                            "Failed to create protected ZIP",
                            "সুরক্ষিত জিপ তৈরি ব্যর্থ হয়েছে",
                            lang,
                        )
                    )
                )
            }
        }
    }

    fun showInfo(file: DriveFile) = _infoTarget.update { file }

    fun showInfoForSelection() {
        val fileId = selection.value.singleOrNull()
        val folderId = folderSelection.value.singleOrNull()
        viewModelScope.launch {
            when {
                fileId != null ->
                    fileRepository.getFiles(listOf(fileId)).firstOrNull()?.let { file ->
                        _infoTarget.update { file }
                    }

                folderId != null ->
                    uiState.value.folders.firstOrNull { it.id == folderId }?.let { folder ->
                        _folderInfoTarget.update { folder }
                    }
            }
            clearSelection()
        }
    }

    fun dismissFolderInfo() = _folderInfoTarget.update { null }

    fun dismissInfo() = _infoTarget.update { null }

    private fun updatePrefs(transform: (UserPreferences) -> UserPreferences) {
        viewModelScope.launch { settingsRepository.update(transform) }
    }

    companion object {
        private const val MIN_REFRESH_VISIBLE_MS = 700L
        private const val MAX_BREADCRUMB_DEPTH = 64
    }
}

internal fun filterSecondVaultSelection(
    ids: Set<String>,
    secondVaultIds: Set<String>,
    secondVault: Boolean,
    isHiddenFolder: Boolean
): Set<String> = if (!secondVault && isHiddenFolder && secondVaultIds.isNotEmpty()) {
    ids - secondVaultIds
} else {
    ids
}

typealias FilesViewModel = IplusFilesViewModel

