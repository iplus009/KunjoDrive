package com.novo.drive.presentation.channels

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMerge
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novo.drive.domain.model.ChannelMergePhase
import com.novo.drive.domain.model.ChannelMergeProgress
import com.novo.drive.domain.model.DriveChannel
import com.novo.drive.domain.model.PendingChannelMerge
import com.novo.drive.presentation.common.resolve
import com.novo.drive.presentation.common.toUiText
import com.novo.drive.resources.Res
import com.novo.drive.resources.channels_merge_checkpoint_hint
import com.novo.drive.resources.channels_merge_completed_title
import com.novo.drive.resources.channels_merge_completed_with_errors_title
import com.novo.drive.resources.channels_merge_delete_source
import com.novo.drive.resources.channels_merge_delete_source_hint
import com.novo.drive.resources.channels_merge_description
import com.novo.drive.resources.channels_merge_failed_title
import com.novo.drive.resources.channels_merge_pause_save
import com.novo.drive.resources.channels_merge_phase_copying
import com.novo.drive.resources.channels_merge_phase_deleting_source
import com.novo.drive.resources.channels_merge_phase_folders
import com.novo.drive.resources.channels_merge_phase_scanning
import com.novo.drive.resources.channels_merge_progress_title
import com.novo.drive.resources.channels_merge_rate_limit_wait
import com.novo.drive.resources.channels_merge_resume
import com.novo.drive.resources.channels_merge_resume_banner_body
import com.novo.drive.resources.channels_merge_resume_banner_title
import com.novo.drive.resources.channels_merge_retry_failed
import com.novo.drive.resources.channels_merge_source_deleted_note
import com.novo.drive.resources.channels_merge_source_label
import com.novo.drive.resources.channels_merge_start
import com.novo.drive.resources.channels_merge_stats
import com.novo.drive.resources.channels_merge_target_label
import com.novo.drive.resources.channels_merge_title
import com.novo.drive.resources.common_cancel
import com.novo.drive.resources.common_close
import com.novo.drive.resources.common_done
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun PendingMergeBanner(
    pending: PendingChannelMerge,
    channels: List<DriveChannel>,
    onResume: () -> Unit,
    modifier: Modifier = Modifier
) {
    val srcName = channels.firstOrNull { it.chatId == pending.sourceChatId }?.displayName
        ?: "#${pending.sourceChatId}"
    val dstName = channels.firstOrNull { it.chatId == pending.targetChatId }?.displayName
        ?: "#${pending.targetChatId}"
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.CallMerge,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${stringResource(Res.string.channels_merge_resume_banner_title)}: $srcName → $dstName",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(
                        Res.string.channels_merge_resume_banner_body,
                        pending.processedFiles,
                        pending.totalFiles,
                        pending.copiedFiles
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                )
            }
            FilledTonalButton(
                onClick = onResume,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(Res.string.channels_merge_resume))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MergeChannelDialog(
    channels: List<DriveChannel>,
    initialSourceChatId: Long?,
    initialTargetChatId: Long?,
    pendingMerges: List<PendingChannelMerge>,
    allowSourceSelection: Boolean = true,
    onConfirm: (sourceChatId: Long, targetChatId: Long, deleteSourceAfterMerge: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var sourceChatId by remember(initialSourceChatId, channels) {
        mutableStateOf(
            initialSourceChatId
                ?: channels.firstOrNull { it.chatId != initialTargetChatId }?.chatId
                ?: channels.firstOrNull()?.chatId
        )
    }
    val candidateTargets = remember(channels, sourceChatId) {
        channels.filter { it.chatId != sourceChatId }
    }
    var targetChatId by remember(initialTargetChatId, candidateTargets) {
        mutableStateOf(
            candidateTargets.firstOrNull { it.chatId == initialTargetChatId }?.chatId
                ?: candidateTargets.firstOrNull()?.chatId
        )
    }
    var deleteSource by remember { mutableStateOf(false) }

    val matchingPending = remember(pendingMerges, sourceChatId, targetChatId) {
        pendingMerges.firstOrNull {
            it.sourceChatId == sourceChatId && it.targetChatId == targetChatId
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.channels_merge_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(Res.string.channels_merge_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (allowSourceSelection && channels.size > 2) {
                    Text(
                        text = stringResource(Res.string.channels_merge_source_label),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    channels.forEach { channel ->
                        val selected = channel.chatId == sourceChatId
                        MergeDriveOptionRow(
                            channel = channel,
                            selected = selected,
                            onClick = {
                                sourceChatId = channel.chatId
                                if (targetChatId == channel.chatId) {
                                    targetChatId = channels.firstOrNull { it.chatId != channel.chatId }?.chatId
                                }
                            }
                        )
                    }
                } else {
                    val src = channels.firstOrNull { it.chatId == sourceChatId }
                    if (src != null) {
                        Text(
                            text = "${stringResource(Res.string.channels_merge_source_label)}: ${src.displayName}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                Text(
                    text = stringResource(Res.string.channels_merge_target_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                candidateTargets.forEach { channel ->
                    MergeDriveOptionRow(
                        channel = channel,
                        selected = channel.chatId == targetChatId,
                        onClick = { targetChatId = channel.chatId }
                    )
                }

                if (matchingPending != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(
                                Res.string.channels_merge_checkpoint_hint,
                                matchingPending.processedFiles,
                                matchingPending.totalFiles
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                if (channels.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { deleteSource = !deleteSource }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = deleteSource,
                            onCheckedChange = { deleteSource = it }
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(Res.string.channels_merge_delete_source),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(Res.string.channels_merge_delete_source_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            val src = sourceChatId
            val dst = targetChatId
            Button(
                onClick = { if (src != null && dst != null) onConfirm(src, dst, deleteSource) },
                shapes = ButtonDefaults.shapes(),
                enabled = src != null && dst != null && src != dst
            ) {
                Text(
                    stringResource(
                        if (matchingPending != null) Res.string.channels_merge_resume
                        else Res.string.channels_merge_start
                    )
                )
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDismiss,
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(Res.string.common_cancel))
            }
        }
    )
}

@Composable
private fun MergeDriveOptionRow(
    channel: DriveChannel,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.secondaryContainer
                else MaterialTheme.colorScheme.surfaceContainerLow
            )
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = channel.displayName,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val count = if (channel.isIndexed) channel.fileCount else channel.remoteFileCount
            Text(
                text = if (count == 1) "1 file" else "$count files",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MergeProgressDialog(
    progress: ChannelMergeProgress,
    onCancel: () -> Unit,
    onRetry: (sourceChatId: Long, targetChatId: Long) -> Unit,
    onDismiss: () -> Unit
) {
    val title = when (progress.phase) {
        ChannelMergePhase.COMPLETED ->
            if (progress.failedFiles > 0) stringResource(Res.string.channels_merge_completed_with_errors_title)
            else stringResource(Res.string.channels_merge_completed_title)

        ChannelMergePhase.FAILED -> stringResource(Res.string.channels_merge_failed_title)
        else -> stringResource(Res.string.channels_merge_progress_title)
    }

    AlertDialog(
        onDismissRequest = { if (progress.isTerminal) onDismiss() },
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (progress.phase) {
                    ChannelMergePhase.SCANNING ->
                        Text(stringResource(Res.string.channels_merge_phase_scanning))

                    ChannelMergePhase.MERGING_FOLDERS ->
                        Text(stringResource(Res.string.channels_merge_phase_folders))

                    ChannelMergePhase.COPYING_FILES ->
                        Text(
                            stringResource(
                                Res.string.channels_merge_phase_copying,
                                progress.processedFiles,
                                progress.totalFiles
                            )
                        )

                    ChannelMergePhase.DELETING_SOURCE ->
                        Text(stringResource(Res.string.channels_merge_phase_deleting_source))

                    ChannelMergePhase.COMPLETED,
                    ChannelMergePhase.FAILED -> Unit
                }

                if (!progress.isTerminal) {
                    if (progress.phase == ChannelMergePhase.COPYING_FILES && progress.totalFiles > 0) {
                        val fraction = (progress.processedFiles.toFloat() / progress.totalFiles)
                            .coerceIn(0f, 1f)
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }

                progress.currentFileName?.let { fileName ->
                    Text(
                        text = fileName,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                progress.rateLimitWaitSeconds?.let { wait ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(Res.string.channels_merge_rate_limit_wait, wait),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }

                Text(
                    text = stringResource(
                        Res.string.channels_merge_stats,
                        progress.copiedFiles,
                        progress.skippedDuplicates,
                        progress.failedFiles
                    ),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface
                )

                if (progress.sourceDeleted) {
                    Text(
                        text = stringResource(Res.string.channels_merge_source_deleted_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                progress.error?.let { err ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = err.toUiText().resolve(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            when {
                !progress.isTerminal -> OutlinedButton(
                    onClick = onCancel,
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(Res.string.channels_merge_pause_save))
                }

                progress.phase == ChannelMergePhase.FAILED || progress.failedFiles > 0 -> Button(
                    onClick = { onRetry(progress.sourceChatId, progress.targetChatId) },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(Res.string.channels_merge_retry_failed))
                }

                else -> Button(
                    onClick = onDismiss,
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(Res.string.common_done))
                }
            }
        },
        dismissButton = {
            if (progress.isTerminal && (progress.phase == ChannelMergePhase.FAILED || progress.failedFiles > 0)) {
                OutlinedButton(
                    onClick = onDismiss,
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(Res.string.common_close))
                }
            }
        }
    )
}
