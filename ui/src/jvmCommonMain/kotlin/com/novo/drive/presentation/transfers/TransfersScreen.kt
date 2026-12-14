package com.novo.drive.presentation.transfers

import androidx.compose.foundation.focusable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novo.drive.core.common.bi
import com.novo.drive.core.permissions.AppPermission
import com.novo.drive.core.permissions.PermissionChecker
import com.novo.drive.domain.model.AppLanguage
import com.novo.drive.domain.model.TransferStage
import com.novo.drive.presentation.common.isBengaliUi
import com.novo.drive.domain.model.TransferState
import com.novo.drive.domain.model.TransferTask
import com.novo.drive.domain.model.TransferType
import com.novo.drive.presentation.common.Formatters
import com.novo.drive.presentation.components.CollectionShortcuts
import com.novo.drive.presentation.components.ConfirmDialog
import com.novo.drive.presentation.components.craft.CraftCard
import com.novo.drive.presentation.components.craft.CraftEmptyState
import com.novo.drive.presentation.components.craft.CraftShapes
import com.novo.drive.presentation.components.craft.CraftSpacing
import com.novo.drive.presentation.components.keyboardCollection
import com.novo.drive.presentation.components.keyboardCollectionItem
import com.novo.drive.presentation.components.liftedTopAppBarColors
import com.novo.drive.presentation.components.rememberKeyboardCollection
import com.novo.drive.presentation.components.rememberToolbarLift
import com.novo.drive.presentation.platform.LocalSystemScreens
import com.novo.drive.resources.Res
import com.novo.drive.resources.common_actions
import com.novo.drive.resources.common_back
import com.novo.drive.resources.common_cancel
import com.novo.drive.resources.common_clear
import com.novo.drive.resources.common_dismiss
import com.novo.drive.resources.common_pause
import com.novo.drive.resources.common_resume
import com.novo.drive.resources.common_retry
import com.novo.drive.resources.transfer_stage_joining
import com.novo.drive.resources.transfer_stage_sealing
import com.novo.drive.resources.transfer_type_backup
import com.novo.drive.resources.transfer_type_download
import com.novo.drive.resources.transfer_type_restore
import com.novo.drive.resources.transfer_type_upload
import com.novo.drive.resources.transfers
import com.novo.drive.resources.transfers_cancel
import com.novo.drive.resources.transfers_cancel_transfers
import com.novo.drive.resources.transfers_clear_finished
import com.novo.drive.resources.transfers_clear_finished_transfers
import com.novo.drive.resources.transfers_completed_canceled_entries_removed
import com.novo.drive.resources.transfers_failed
import com.novo.drive.resources.transfers_failed_downloads
import com.novo.drive.resources.transfers_failed_transfers
import com.novo.drive.resources.transfers_failed_uploads
import com.novo.drive.resources.transfers_more_queued
import com.novo.drive.resources.transfers_no_transfers
import com.novo.drive.resources.transfers_pause
import com.novo.drive.resources.transfers_queued_running_paused_failed
import com.novo.drive.resources.transfers_resume
import com.novo.drive.resources.transfers_section_active
import com.novo.drive.resources.transfers_section_finished
import com.novo.drive.resources.transfers_section_paused
import com.novo.drive.resources.transfers_uploads_downloads_appear_here
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransfersScreen(
    onBack: () -> Unit,
    viewModel: TransfersViewModel = koinViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val permissionChecker = koinInject<PermissionChecker>()
    val systemScreens = LocalSystemScreens.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var batteryUnrestricted by remember(permissionChecker) {
        mutableStateOf(permissionChecker.isGranted(AppPermission.UNRESTRICTED_BATTERY))
    }
    DisposableEffect(lifecycleOwner, permissionChecker) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                batteryUnrestricted = permissionChecker.isGranted(AppPermission.UNRESTRICTED_BATTERY)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val showBatteryBanner =
        permissionChecker.isRequestable(AppPermission.UNRESTRICTED_BATTERY) && !batteryUnrestricted

    var confirmClearFinished by remember { mutableStateOf(false) }
    var confirmCancelAll by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }

    if (confirmClearFinished) {
        ConfirmDialog(
            title = stringResource(Res.string.transfers_clear_finished_transfers),
            message = stringResource(Res.string.transfers_completed_canceled_entries_removed),
            confirmLabel = stringResource(Res.string.common_clear),
            onConfirm = {
                confirmClearFinished = false
                viewModel.clearFinished()
            },
            onDismiss = { confirmClearFinished = false }
        )
    }

    if (confirmCancelAll) {
        ConfirmDialog(
            title = stringResource(Res.string.transfers_cancel_transfers),
            message = stringResource(Res.string.transfers_queued_running_paused_failed),
            confirmLabel = stringResource(Res.string.transfers_cancel),
            destructive = true,
            onConfirm = {
                confirmCancelAll = false
                viewModel.cancelAll()
            },
            onDismiss = { confirmCancelAll = false }
        )
    }

    val listState = rememberLazyListState()
    val lifted by rememberToolbarLift(listState)

    Scaffold(
        topBar = {
            TopAppBar(
                colors = liftedTopAppBarColors(lifted),
                title = { Text(stringResource(Res.string.transfers)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(Res.string.common_back)
                        )
                    }
                },
                actions = {
                    if (state.active.isNotEmpty()) {
                        IconButton(onClick = viewModel::pauseAll) {
                            Icon(
                                Icons.Filled.Pause,
                                contentDescription = stringResource(Res.string.transfers_pause)
                            )
                        }
                    } else if (state.paused.isNotEmpty()) {
                        IconButton(onClick = viewModel::resumeAll) {
                            Icon(
                                Icons.Filled.PlayArrow,
                                contentDescription = stringResource(Res.string.transfers_resume)
                            )
                        }
                    }
                    IconButton(onClick = { showMenu = true }) {
                        Icon(
                            Icons.Filled.MoreVert,
                            contentDescription = stringResource(Res.string.common_actions)
                        )
                    }
                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(Res.string.transfers_cancel)) },
                            enabled = state.active.isNotEmpty() ||
                                    state.paused.isNotEmpty() ||
                                    state.failed.isNotEmpty(),
                            onClick = {
                                showMenu = false
                                confirmCancelAll = true
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(Res.string.transfers_clear_finished)) },
                            enabled = state.completed.isNotEmpty(),
                            onClick = {
                                showMenu = false
                                confirmClearFinished = true
                            }
                        )
                    }
                }
            )
        }
    ) { padding ->
        val layoutDirection = LocalLayoutDirection.current
        val startPad = padding.calculateStartPadding(layoutDirection)
        val endPad = padding.calculateEndPadding(layoutDirection)
        val isEmpty = state.active.isEmpty() && state.paused.isEmpty() &&
                state.failed.isEmpty() && state.completed.isEmpty()

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding())
        ) {
            if (showBatteryBanner) {
                BatteryOptimizationBanner(
                    onAllow = { systemScreens.openBatteryOptimization() },
                    modifier = Modifier.padding(
                        start = startPad + CraftSpacing.Md,
                        end = endPad + CraftSpacing.Md,
                        top = CraftSpacing.Sm,
                        bottom = CraftSpacing.Xs
                    )
                )
            }
            if (isEmpty && !state.loading) {
                CraftEmptyState(
                    icon = Icons.Outlined.SwapVert,
                    title = stringResource(Res.string.transfers_no_transfers),
                    subtitle = stringResource(Res.string.transfers_uploads_downloads_appear_here),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(
                            start = startPad,
                            end = endPad,
                            bottom = padding.calculateBottomPadding()
                        )
                )
            } else {
                val activeTitle = stringResource(Res.string.transfers_section_active)
                val pausedTitle = stringResource(Res.string.transfers_section_paused)
                val finishedTitle = stringResource(Res.string.transfers_section_finished)
                val failedTitle = failedSectionTitle(state.failed)
                val rows = buildList {
                    listOf(
                        state.active to state.activeTotal,
                        state.paused to state.pausedTotal,
                        state.failed to state.failedTotal,
                        state.completed to state.completedTotal
                    ).forEach { (transfers, total) ->
                        if (transfers.isEmpty()) return@forEach
                        add(null)
                        addAll(transfers)
                        if (total > transfers.size) add(null)
                    }
                }
                val keyboard = rememberKeyboardCollection(listState) { rows.getOrNull(it) != null }
                val shortcuts = CollectionShortcuts(
                    onDelete = { index ->
                        rows.getOrNull(index)
                            ?.takeIf { it !in state.completed }
                            ?.let { viewModel.cancel(it.id) }
                    },
                    onBack = onBack
                )
                val itemModifier: (TransferTask) -> Modifier = { transfer ->
                    Modifier.keyboardCollectionItem(keyboard, rows.indexOf(transfer))
                }
                val actionsFocusable: (TransferTask) -> Boolean = { transfer ->
                    keyboard.current == rows.indexOf(transfer)
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .keyboardCollection(keyboard, rows.count { it != null }, shortcuts),
                    contentPadding = PaddingValues(
                        start = startPad + CraftSpacing.Md,
                        end = endPad + CraftSpacing.Md,
                        top = if (showBatteryBanner) CraftSpacing.Xs else CraftSpacing.Md,
                        bottom = padding.calculateBottomPadding() + CraftSpacing.Md
                    ),
                    verticalArrangement = Arrangement.spacedBy(CraftSpacing.Sm)
                ) {
                    section("active", activeTitle, state.active, state.activeTotal) { transfer ->
                        TransferRow(
                            transfer = transfer,
                            primaryIcon = Icons.Filled.Pause,
                            primaryLabel = stringResource(Res.string.common_pause),
                            onPrimary = { viewModel.pause(transfer.id) },
                            onCancel = { viewModel.cancel(transfer.id) },
                            actionsFocusable = actionsFocusable(transfer),
                            modifier = itemModifier(transfer)
                        )
                    }
                    section("paused", pausedTitle, state.paused, state.pausedTotal) { transfer ->
                        TransferRow(
                            transfer = transfer,
                            primaryIcon = Icons.Filled.PlayArrow,
                            primaryLabel = stringResource(Res.string.common_resume),
                            onPrimary = { viewModel.resume(transfer.id) },
                            onCancel = { viewModel.cancel(transfer.id) },
                            actionsFocusable = actionsFocusable(transfer),
                            modifier = itemModifier(transfer)
                        )
                    }
                    section("failed", failedTitle, state.failed, state.failedTotal) { transfer ->
                        TransferRow(
                            transfer = transfer,
                            primaryIcon = Icons.Filled.Refresh,
                            primaryLabel = stringResource(Res.string.common_retry),
                            onPrimary = { viewModel.retry(transfer.id) },
                            onCancel = { viewModel.cancel(transfer.id) },
                            actionsFocusable = actionsFocusable(transfer),
                            modifier = itemModifier(transfer)
                        )
                    }
                    section("finished", finishedTitle, state.completed, state.completedTotal) { transfer ->
                        TransferRow(transfer = transfer, modifier = itemModifier(transfer))
                    }
                }
            }
        }
    }
}

@Composable
private fun BatteryOptimizationBanner(
    onAllow: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = CraftShapes.Card,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = CraftSpacing.Md,
                    end = CraftSpacing.Xs,
                    top = CraftSpacing.Xxs,
                    bottom = CraftSpacing.Xxs
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.WarningAmber,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(CraftSpacing.Sm))
            Text(
                text = "Background uploads may pause when screen is off",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onAllow) {
                Text("Allow")
            }
        }
    }
}

private fun LazyListScope.section(
    sectionKey: String,
    title: String,
    transfers: List<TransferTask>,
    total: Int,
    content: @Composable (TransferTask) -> Unit
) {
    if (transfers.isEmpty()) return
    item(key = "header-$sectionKey") {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier
                .padding(top = CraftSpacing.Xs, bottom = CraftSpacing.Xxs)
                .semantics { heading() }
        )
    }
    items(transfers, key = { "$sectionKey-${it.id}" }) { transfer ->
        content(transfer)
    }
    val hidden = total - transfers.size
    if (hidden > 0) {
        item(key = "more-$sectionKey") {
            Text(
                text = pluralStringResource(Res.plurals.transfers_more_queued, hidden, hidden),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = CraftSpacing.Xxs, bottom = CraftSpacing.Xxs)
            )
        }
    }
}

@Composable
private fun failedSectionTitle(failed: List<TransferTask>): String {
    val uploads = failed.count {
        it.type == TransferType.UPLOAD || it.type == TransferType.BACKUP
    }
    return when {
        failed.isEmpty() -> stringResource(Res.string.transfers_failed)
        uploads == failed.size -> stringResource(Res.string.transfers_failed_uploads)
        uploads == 0 -> stringResource(Res.string.transfers_failed_downloads)
        else -> stringResource(Res.string.transfers_failed_transfers)
    }
}

@Composable
private fun transferRate(transfer: TransferTask): String {
    val stage = transfer.stage
    if (stage != null) {
        val lang = if (isBengaliUi()) AppLanguage.BENGALI else AppLanguage.ENGLISH
        return when (stage) {
            TransferStage.SEALING -> stringResource(Res.string.transfer_stage_sealing)
            TransferStage.JOINING -> stringResource(Res.string.transfer_stage_joining)
            TransferStage.SAVING -> bi("Saving", "সংরক্ষণ হচ্ছে", lang)
        }
    }
    if (transfer.state != TransferState.RUNNING || transfer.speedBytesPerSecond <= 0) return ""
    val speed = Formatters.speed(transfer.speedBytesPerSecond)
    val eta = transfer.etaSeconds?.let { Formatters.eta(it) } ?: return speed
    return "$speed · $eta"
}

@Composable
private fun TransferRow(
    transfer: TransferTask,
    primaryIcon: ImageVector? = null,
    primaryLabel: String? = null,
    onPrimary: (() -> Unit)? = null,
    onCancel: (() -> Unit)? = null,
    actionsFocusable: Boolean = true,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val actions = Modifier.focusProperties { canFocus = actionsFocusable }
    CraftCard(
        shape = CraftShapes.Card,
        contentPadding = PaddingValues(CraftSpacing.CardPadding),
        modifier = modifier
            .semantics(mergeDescendants = true) {}
            .clip(CraftShapes.Card)
            .indication(interactionSource, ripple())
            .focusable(interactionSource = interactionSource)
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TransferThumbnail(transfer = transfer)
                Spacer(Modifier.width(CraftSpacing.Sm))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = transfer.displayName,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append(
                                when (transfer.type) {
                                    TransferType.UPLOAD -> stringResource(Res.string.transfer_type_upload)
                                    TransferType.DOWNLOAD -> stringResource(Res.string.transfer_type_download)
                                    TransferType.BACKUP -> stringResource(Res.string.transfer_type_backup)
                                    TransferType.RESTORE -> stringResource(Res.string.transfer_type_restore)
                                }
                            )
                            append(" · ")
                            append(Formatters.bytes(transfer.sizeBytes))
                            transfer.errorMessage?.let {
                                append(" · ")
                                append(it)
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (transfer.state == TransferState.FAILED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (primaryIcon != null && onPrimary != null) {
                    IconButton(onClick = onPrimary, modifier = actions) {
                        Icon(primaryIcon, contentDescription = primaryLabel)
                    }
                }
                if (onCancel != null) {
                    IconButton(onClick = onCancel, modifier = actions) {
                        Icon(
                            imageVector = Icons.Filled.Cancel,
                            contentDescription = if (transfer.state.isTerminal) {
                                stringResource(Res.string.common_dismiss)
                            } else {
                                stringResource(Res.string.common_cancel)
                            }
                        )
                    }
                }
            }
            if (transfer.state == TransferState.RUNNING ||
                transfer.state == TransferState.PAUSED
            ) {
                Spacer(Modifier.height(CraftSpacing.Sm))
                LinearWavyProgressIndicator(
                    progress = { transfer.progress },
                    amplitude = { if (transfer.state == TransferState.RUNNING) 1f else 0f },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(CraftSpacing.Xs))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = Formatters.percent(transfer.progress),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = transferRate(transfer),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
