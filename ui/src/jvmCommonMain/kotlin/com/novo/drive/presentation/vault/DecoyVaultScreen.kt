package com.novo.drive.presentation.vault

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.domain.model.DriveFolder
import com.novo.drive.domain.model.FileSortField
import com.novo.drive.domain.model.SortDirection
import com.novo.drive.domain.repository.FileRepository
import com.novo.drive.domain.repository.SettingsRepository
import com.novo.drive.domain.repository.TrashRepository
import com.novo.drive.presentation.common.AppBackHandler
import com.novo.drive.presentation.common.Formatters
import com.novo.drive.presentation.common.isBengaliUi
import com.novo.drive.presentation.components.ConfirmDialog
import com.novo.drive.presentation.components.FileThumbnail
import com.novo.drive.presentation.components.craft.CraftBadge
import com.novo.drive.presentation.components.craft.CraftCard
import com.novo.drive.presentation.components.craft.CraftEmptyState
import com.novo.drive.presentation.components.craft.CraftRadius
import com.novo.drive.presentation.components.craft.CraftShapes
import com.novo.drive.presentation.components.craft.CraftSpacing
import com.novo.drive.presentation.preview.PreviewSequence
import com.novo.drive.presentation.theme.KunjoTheme
import com.novo.drive.resources.Res
import com.novo.drive.resources.common_back
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/** Vault 2 screen displaying second-tier vault folders and files in calm Craft cards. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DecoyVaultScreen(
    onBack: () -> Unit,
    onOpenFile: (String, PreviewSequence) -> Unit = { _, _ -> },
    onOpenFolder: (String) -> Unit = {},
    settingsRepository: SettingsRepository = koinInject(),
    fileRepository: FileRepository = koinInject(),
    trashRepository: TrashRepository = koinInject()
) {
    val palette = KunjoTheme.palette
    val coroutineScope = rememberCoroutineScope()
    val isBn = isBengaliUi()

    val prefs by settingsRepository.preferences.collectAsState(initial = null)
    val secondVaultFileIds = prefs?.secondVaultFileIds ?: emptySet()
    val secondVaultFolderIds = prefs?.secondVaultFolderIds ?: emptySet()

    val files by remember(secondVaultFileIds) {
        if (secondVaultFileIds.isEmpty()) {
            flowOf(emptyList())
        } else {
            fileRepository.observeFilesByIds(secondVaultFileIds.toList())
        }
    }.collectAsState(initial = emptyList())

    val folders by remember(secondVaultFolderIds) {
        fileRepository.observeHiddenFolders().map { all ->
            all.filter { it.id in secondVaultFolderIds }
        }
    }.collectAsState(initial = emptyList())

    var selectedFileIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedFolderIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val selectionMode = selectedFileIds.isNotEmpty() || selectedFolderIds.isNotEmpty()
    val totalSelected = selectedFileIds.size + selectedFolderIds.size
    var confirmTrashDialog by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    AppBackHandler(enabled = selectionMode) {
        selectedFileIds = emptySet()
        selectedFolderIds = emptySet()
    }

    if (confirmTrashDialog) {
        ConfirmDialog(
            title = if (isBn) "ট্র্যাশে স্থানান্তর করবেন?" else "Move to trash?",
            message = if (isBn) {
                "নির্বাচিত $totalSelected টি আইটেম ট্র্যাশে পাঠানো হবে।"
            } else {
                "$totalSelected selected item(s) will be moved to trash."
            },
            confirmLabel = if (isBn) "ট্র্যাশে পাঠান" else "Move to Trash",
            destructive = true,
            onConfirm = {
                confirmTrashDialog = false
                val fIds = selectedFileIds.toList()
                val dIds = selectedFolderIds.toList()
                selectedFileIds = emptySet()
                selectedFolderIds = emptySet()
                coroutineScope.launch {
                    val currentPrefs = settingsRepository.preferences.first()
                    if (currentPrefs.kunjoAccountType == "SUB") {
                        snackbarHostState.showSnackbar(
                            if (isBn) "সাব-অ্যাকাউন্টে ফাইল ডিলিট বা ট্র্যাশে পাঠানোর অনুমতি নেই"
                            else "Deleting files or moving to trash is not permitted on a sub-account."
                        )
                        return@launch
                    }
                    if (fIds.isNotEmpty()) trashRepository.moveFilesToTrash(fIds)
                    dIds.forEach { trashRepository.moveFolderToTrash(it) }
                    settingsRepository.update { current ->
                        current.copy(
                            secondVaultFileIds = current.secondVaultFileIds - fIds.toSet(),
                            secondVaultFolderIds = current.secondVaultFolderIds - dIds.toSet()
                        )
                    }
                }
            },
            onDismiss = { confirmTrashDialog = false }
        )
    }

    val previewSeq = remember {
        PreviewSequence(
            hiddenOnly = true,
            secondVaultOnly = true,
            sortField = FileSortField.DATE_ADDED,
            sortDirection = SortDirection.DESCENDING
        )
    }

    Scaffold(
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (selectionMode) {
                            if (isBn) "$totalSelected টি নির্বাচিত" else "$totalSelected selected"
                        } else {
                            if (isBn) "সিকিউর ভল্ট" else "Secure Vault"
                        },
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onBackground
                    )
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (selectionMode) {
                            selectedFileIds = emptySet()
                            selectedFolderIds = emptySet()
                        } else {
                            onBack()
                        }
                    }) {
                        Icon(
                            imageVector = if (selectionMode) Icons.Filled.Close else Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(Res.string.common_back),
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                },
                actions = {
                    if (selectionMode) {
                        IconButton(onClick = {
                            if (totalSelected == files.size + folders.size) {
                                selectedFileIds = emptySet()
                                selectedFolderIds = emptySet()
                            } else {
                                selectedFileIds = files.map { it.id }.toSet()
                                selectedFolderIds = folders.map { it.id }.toSet()
                            }
                        }) {
                            Icon(
                                imageVector = Icons.Filled.SelectAll,
                                contentDescription = "Select All",
                                tint = MaterialTheme.colorScheme.onBackground
                            )
                        }

                        IconButton(onClick = {
                            val fIds = selectedFileIds
                            val dIds = selectedFolderIds
                            selectedFileIds = emptySet()
                            selectedFolderIds = emptySet()
                            coroutineScope.launch {
                                settingsRepository.update { current ->
                                    current.copy(
                                        secondVaultFileIds = current.secondVaultFileIds - fIds,
                                        secondVaultFolderIds = current.secondVaultFolderIds - dIds
                                    )
                                }
                            }
                        }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Undo,
                                contentDescription = if (isBn) "১ম ভল্টে ফেরত পাঠান" else "Move back to Primary Vault",
                                tint = palette.accentSecondary
                            )
                        }

                        IconButton(onClick = {
                            val fIds = selectedFileIds.toList()
                            val dIds = selectedFolderIds.toList()
                            selectedFileIds = emptySet()
                            selectedFolderIds = emptySet()
                            coroutineScope.launch {
                                if (fIds.isNotEmpty()) fileRepository.setFilesHidden(fIds, false)
                                dIds.forEach { fileRepository.setFolderTreeHidden(it, false) }
                                settingsRepository.update { current ->
                                    current.copy(
                                        secondVaultFileIds = current.secondVaultFileIds - fIds.toSet(),
                                        secondVaultFolderIds = current.secondVaultFolderIds - dIds.toSet()
                                    )
                                }
                            }
                        }) {
                            Icon(
                                imageVector = Icons.Filled.Visibility,
                                contentDescription = if (isBn) "আনহাইড করুন" else "Unhide",
                                tint = palette.accentPrimary
                            )
                        }

                        IconButton(onClick = { confirmTrashDialog = true }) {
                            Icon(
                                imageVector = Icons.Filled.Delete,
                                contentDescription = if (isBn) "মুছে ফেলুন" else "Delete",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        }
    ) { padding ->
        if (files.isEmpty() && folders.isEmpty()) {
            CraftEmptyState(
                icon = Icons.Filled.Lock,
                title = if (isBn) "কোনো গোপন ফাইল নেই" else "No hidden files",
                subtitle = if (isBn) {
                    "১ম ভল্ট থেকে ফাইল সিলেক্ট করে ২য় ভল্টে স্থানান্তর করলে তা এখানে সুরক্ষিত থাকবে।"
                } else {
                    "Select files in your primary vault and move them to the 2nd vault to keep them here."
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(CraftSpacing.Md),
                verticalArrangement = Arrangement.spacedBy(CraftSpacing.Sm)
            ) {
                items(folders, key = { "folder-${it.id}" }) { folder ->
                    val isSelected = folder.id in selectedFolderIds
                    VaultFolderRow(
                        folder = folder,
                        isSelected = isSelected,
                        onClick = {
                            if (selectionMode) {
                                selectedFolderIds = if (isSelected) {
                                    selectedFolderIds - folder.id
                                } else {
                                    selectedFolderIds + folder.id
                                }
                            } else {
                                onOpenFolder(folder.id)
                            }
                        },
                        onLongClick = { selectedFolderIds = selectedFolderIds + folder.id }
                    )
                }

                items(files, key = { "file-${it.id}" }) { file ->
                    val isSelected = file.id in selectedFileIds
                    VaultFileRow(
                        file = file,
                        isSelected = isSelected,
                        onClick = {
                            if (selectionMode) {
                                selectedFileIds = if (isSelected) {
                                    selectedFileIds - file.id
                                } else {
                                    selectedFileIds + file.id
                                }
                            } else {
                                onOpenFile(file.id, previewSeq)
                            }
                        },
                        onLongClick = { selectedFileIds = selectedFileIds + file.id }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultFolderRow(
    folder: DriveFolder,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val palette = KunjoTheme.palette
    CraftCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CraftShapes.Card)
            .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick),
        containerColor = if (isSelected) {
            palette.accentPrimary.copy(alpha = 0.10f)
        } else {
            palette.cardBackground
        },
        borderColor = if (isSelected) palette.accentPrimary else palette.cardBorder,
        contentPadding = PaddingValues(CraftSpacing.Md)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(CraftRadius.Md))
                    .background(palette.accentPrimary.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Folder,
                    contentDescription = null,
                    tint = palette.accentPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(Modifier.width(CraftSpacing.Sm))
            Column(Modifier.weight(1f)) {
                Text(
                    text = folder.name,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (isBengaliUi()) {
                        "${folder.fileCount} টি ফাইল · ${Formatters.bytes(folder.totalBytes)}"
                    } else {
                        "${folder.fileCount} file(s) · ${Formatters.bytes(folder.totalBytes)}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultFileRow(
    file: DriveFile,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val palette = KunjoTheme.palette
    CraftCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CraftShapes.Card)
            .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick),
        containerColor = if (isSelected) {
            palette.accentPrimary.copy(alpha = 0.10f)
        } else {
            palette.cardBackground
        },
        borderColor = if (isSelected) palette.accentPrimary else palette.cardBorder,
        contentPadding = PaddingValues(CraftSpacing.Md)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FileThumbnail(
                file = file,
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(CraftRadius.Sm))
            )
            Spacer(Modifier.width(CraftSpacing.Sm))
            Column(Modifier.weight(1f)) {
                Text(
                    text = file.name,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = file.extension.uppercase().ifBlank { "FILE" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
            Spacer(Modifier.width(CraftSpacing.Xs))
            CraftBadge(
                text = Formatters.bytes(file.sizeBytes),
                accent = palette.accentPrimary
            )
        }
    }
}
