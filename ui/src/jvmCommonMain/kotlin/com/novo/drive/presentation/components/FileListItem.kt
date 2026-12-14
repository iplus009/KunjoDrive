package com.novo.drive.presentation.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novo.drive.core.media.ThumbnailBucket
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.presentation.common.Formatters
import com.novo.drive.presentation.components.craft.CraftShapes
import com.novo.drive.presentation.components.craft.CraftSizes
import com.novo.drive.presentation.components.craft.CraftSpacing
import com.novo.drive.presentation.theme.IplusTheme
import com.novo.drive.resources.Res
import com.novo.drive.resources.common_content_description_available_offline
import com.novo.drive.resources.common_content_description_favorite
import com.novo.drive.resources.common_content_description_selected
import com.novo.drive.resources.common_file_size_and_date
import com.novo.drive.resources.common_open
import com.novo.drive.resources.common_select
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileListItem(
    file: DriveFile,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    showFavorite: Boolean = true,
    showAvailableOffline: Boolean = true,
    status: (@Composable () -> Unit)? = null,
    onMoreClick: (() -> Unit)? = null
) {
    val compact = LocalCompactLayout.current
    val palette = IplusTheme.palette
    val rowShape = CraftShapes.Card

    val rowModifier = if (selected) {
        modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.50f))
            .border(CraftSizes.Hairline, palette.accentPrimary.copy(alpha = 0.60f), rowShape)
    } else {
        modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(palette.cardBackground)
            .border(CraftSizes.Hairline, palette.cardBorder, rowShape)
    }

    Row(
        modifier = rowModifier
            .combinedClickable(
                onClickLabel = stringResource(
                    if (selectionMode) Res.string.common_select else Res.string.common_open
                ),
                onLongClickLabel = stringResource(Res.string.common_select),
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = CraftSpacing.Md, vertical = if (compact) CraftSpacing.Xs else CraftSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box {
            FileThumbnail(
                file = file,
                bucket = ThumbnailBucket.LIST,
                contentDescription = null,
                modifier = Modifier
                    .size(if (compact) 40.dp else 48.dp)
                    .clip(CraftShapes.CardCompact)
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = stringResource(Res.string.common_content_description_selected),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(CraftSizes.IconMd),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
        Spacer(Modifier.width(if (compact) CraftSpacing.Sm else CraftSpacing.Md))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = file.name,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (file.versionNumber > 1) {
                    Spacer(Modifier.width(CraftSpacing.Xs))
                    Text(
                        text = "v${file.versionNumber}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f))
                            .padding(horizontal = CraftSpacing.Xs, vertical = CraftSpacing.Xxs)
                    )
                }
            }
            if (!compact) {
                Text(
                    text = stringResource(
                        Res.string.common_file_size_and_date,
                        Formatters.bytes(file.sizeBytes),
                        Formatters.date(file.modifiedAt)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (file.isFavorite && showFavorite) {
            Spacer(Modifier.width(CraftSpacing.Xs))
            Icon(
                imageVector = Icons.Filled.Star,
                contentDescription = stringResource(Res.string.common_content_description_favorite),
                modifier = Modifier.size(CraftSpacing.Md),
                tint = MaterialTheme.colorScheme.tertiary
            )
        }
        if (file.isAvailableOffline && showAvailableOffline) {
            Spacer(Modifier.width(CraftSpacing.Xs))
            Icon(
                imageVector = Icons.Filled.OfflinePin,
                contentDescription = stringResource(
                    Res.string.common_content_description_available_offline
                ),
                modifier = Modifier.size(CraftSpacing.Md),
                tint = MaterialTheme.colorScheme.secondary
            )
        }
        if (status != null) {
            Spacer(Modifier.width(8.dp))
            status()
        }
        Spacer(Modifier.width(8.dp))
        BackupStateBadge(file = file)
        if (onMoreClick != null && !selectionMode) {
            Spacer(Modifier.width(4.dp))
            IconButton(
                onClick = onMoreClick,
                modifier = Modifier.size(CraftSizes.MinTouchTarget)
            ) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = "Options",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(CraftSizes.IconMd)
                )
            }
        }
    }
}
