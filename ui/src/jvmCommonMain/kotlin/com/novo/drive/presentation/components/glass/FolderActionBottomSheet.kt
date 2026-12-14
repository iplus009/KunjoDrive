package com.novo.drive.presentation.components.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.novo.drive.presentation.components.craft.CraftCard
import com.novo.drive.presentation.components.craft.CraftShapes
import com.novo.drive.presentation.components.craft.CraftSizes
import com.novo.drive.presentation.components.craft.CraftSpacing
import com.novo.drive.presentation.theme.KunjoTheme

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderActionBottomSheet(
    title: String,
    subtitle: String,
    isArchived: Boolean = false,
    onDismiss: () -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit,
    onDuplicate: () -> Unit,
    onArchive: () -> Unit,
    onShare: () -> Unit,
    onCopyLink: () -> Unit,
    onDetail: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color.Transparent,
        dragHandle = null,
        modifier = modifier
    ) {
        CraftCard(
            shape = CraftShapes.Sheet,
            containerColor = KunjoTheme.palette.surfaceColor,
            borderColor = KunjoTheme.palette.surfaceBorder,
            contentPadding = PaddingValues(CraftSpacing.Xl)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(CraftSpacing.ItemGap)
            ) {
                // Drag handle pill
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(44.dp)
                        .height(CraftSpacing.Xxs)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )

                Spacer(Modifier.height(CraftSpacing.Xxs))

                // Header Info: Folder Icon + Title + Metadata Subtitle (Photo 3)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(CraftSpacing.ItemGap)
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CraftShapes.Card)
                            .background(KunjoTheme.palette.accentPrimary.copy(alpha = 0.14f))
                            .border(CraftSizes.Hairline, KunjoTheme.palette.accentPrimary.copy(alpha = 0.35f), CraftShapes.Card),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Folder,
                            contentDescription = null,
                            tint = KunjoTheme.palette.accentPrimary,
                            modifier = Modifier.size(CraftSizes.IconLg)
                        )
                    }

                    Column {
                        Text(
                            text = title,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(CraftSpacing.Xxs))
                        Text(
                            text = subtitle,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                    thickness = CraftSizes.Hairline,
                    modifier = Modifier.padding(vertical = CraftSpacing.Xxs)
                )

                // Actions List
                val isBn = com.novo.drive.presentation.common.isBengaliUi()
                ActionItem(icon = Icons.Filled.Edit, label = if (isBn) "Rename (নাম পরিবর্তন)" else "Rename", onClick = { onDismiss(); onRename() })
                ActionItem(icon = Icons.Filled.DriveFileMove, label = if (isBn) "Move (স্থানান্তর)" else "Move", onClick = { onDismiss(); onMove() })
                ActionItem(icon = Icons.Filled.ContentCopy, label = if (isBn) "Duplicate (কপি তৈরি)" else "Duplicate", onClick = { onDismiss(); onDuplicate() })
                ActionItem(
                    icon = if (isArchived) Icons.Filled.Unarchive else Icons.Filled.Archive,
                    label = if (isBn) {
                        if (isArchived) "Unarchive (আর্কাইভ থেকে ফেরান)" else "Archive (আর্কাইভ সংরক্ষণ)"
                    } else {
                        if (isArchived) "Unarchive" else "Archive"
                    },
                    onClick = { onDismiss(); onArchive() }
                )
                ActionItem(icon = Icons.Filled.FolderZip, label = if (isBn) "Protected .ZIP Share (পাসওয়ার্ড জিপ শেয়ার)" else "Protected .ZIP Share", onClick = { onDismiss(); onShare() })
                ActionItem(icon = Icons.Filled.Link, label = if (isBn) "Copy Cloud Path (কুঞ্জ ক্লাউড পাথ কপি)" else "Copy Cloud Path", onClick = { onDismiss(); onCopyLink() })
                ActionItem(icon = Icons.Filled.Info, label = if (isBn) "Detail & Activity (বিস্তারিত তথ্য)" else "Detail & Activity", onClick = { onDismiss(); onDetail() })
                ActionItem(
                    icon = Icons.Filled.Delete,
                    label = if (isBn) "Delete (মুছে ফেলুন)" else "Delete",
                    isDestructive = true,
                    onClick = { onDismiss(); onDelete() }
                )
            }
        }
    }
}

@Composable
private fun ActionItem(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    isDestructive: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = CraftSizes.MinTouchTarget)
            .clip(CraftShapes.CardCompact)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = CraftSpacing.Xs, vertical = CraftSpacing.ItemGap),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CraftSpacing.ItemGap)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (isDestructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(CraftSizes.IconMd)
        )
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = if (isDestructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
        )
    }
}

