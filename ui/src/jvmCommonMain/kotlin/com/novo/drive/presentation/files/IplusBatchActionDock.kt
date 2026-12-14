package com.novo.drive.presentation.files

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.novo.drive.presentation.components.craft.CraftRadius
import com.novo.drive.presentation.components.craft.CraftShapes
import com.novo.drive.presentation.components.craft.CraftSizes
import com.novo.drive.presentation.components.craft.CraftSpacing
import com.novo.drive.presentation.theme.LocalIplusPalette

/**
 * iPlus Floating Liquid Glass Batch Action Dock.
 * Displays when multiple files/folders are selected in Files view.
 */
@Composable
fun IplusBatchActionDock(
    selectedCount: Int,
    onDownload: () -> Unit,
    onMove: () -> Unit,
    onSecureZip: () -> Unit,
    onDelete: () -> Unit,
    onClearSelection: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalIplusPalette.current
    val isVisible = selectedCount > 0

    AnimatedVisibility(
        visible = isVisible,
        enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
        modifier = modifier
    ) {
        val dockShape = RoundedCornerShape(CraftRadius.Xxl)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .clip(dockShape)
                .background(palette.surfaceColor)
                .border(CraftSizes.Hairline, palette.surfaceBorder, dockShape)
                .padding(horizontal = CraftSpacing.Sm, vertical = CraftSpacing.Xs)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Selected Count Capsule Pill
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(CraftShapes.CardCompact)
                            .background(palette.accentPrimary.copy(alpha = 0.20f))
                            .padding(horizontal = CraftSpacing.Xs, vertical = CraftSpacing.Xxs)
                    ) {
                        Text(
                            text = if (com.novo.drive.presentation.common.isBengaliUi()) "$selectedCount টি ফাইল" else "$selectedCount selected",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.accentPrimary
                        )
                    }

                    IconButton(
                        onClick = onClearSelection,
                        modifier = Modifier.size(CraftSizes.MinTouchTarget)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Clear",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(CraftSizes.IconSm)
                        )
                    }
                }

                // Batch Action Buttons
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val isBn = com.novo.drive.presentation.common.isBengaliUi()
                    DockActionButton(
                        icon = Icons.Filled.FileDownload,
                        label = if (isBn) "ডাউনলোড" else "Download",
                        tint = palette.accentPrimary,
                        onClick = onDownload
                    )
                    DockActionButton(
                        icon = Icons.Filled.DriveFileMove,
                        label = if (isBn) "মুভ" else "Move",
                        tint = MaterialTheme.colorScheme.onSurface,
                        onClick = onMove
                    )
                    DockActionButton(
                        icon = Icons.Filled.Lock,
                        label = if (isBn) "লক জিপ" else "Lock ZIP",
                        tint = MaterialTheme.colorScheme.onSurface,
                        onClick = onSecureZip
                    )
                    DockActionButton(
                        icon = Icons.Filled.Delete,
                        label = if (isBn) "ডিলিট" else "Delete",
                        tint = MaterialTheme.colorScheme.error,
                        onClick = onDelete
                    )
                }
            }
        }
    }
}

@Composable
fun BatchActionDock(
    selectedCount: Int,
    onDownload: () -> Unit,
    onMove: () -> Unit,
    onSecureZip: () -> Unit,
    onDelete: () -> Unit,
    onClearSelection: () -> Unit,
    modifier: Modifier = Modifier
) = IplusBatchActionDock(
    selectedCount = selectedCount,
    onDownload = onDownload,
    onMove = onMove,
    onSecureZip = onSecureZip,
    onDelete = onDelete,
    onClearSelection = onClearSelection,
    modifier = modifier
)

@Composable
private fun DockActionButton(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    val palette = LocalIplusPalette.current
    val buttonShape = CraftShapes.CardCompact

    Box(
        modifier = Modifier
            .size(CraftSizes.MinTouchTarget)
            .clip(buttonShape)
            .background(palette.cardBackground)
            .border(CraftSizes.Hairline, palette.cardBorder, buttonShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(CraftSizes.IconSm)
        )
    }
}
