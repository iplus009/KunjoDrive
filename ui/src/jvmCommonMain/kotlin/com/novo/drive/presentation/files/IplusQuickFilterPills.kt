package com.novo.drive.presentation.files

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.novo.drive.presentation.components.craft.CraftPillButton
import com.novo.drive.presentation.components.craft.CraftSpacing

enum class IplusQuickFileFilter {
    ALL, MEDIA, DOCS, APKS, ARCHIVES
}

typealias QuickFileFilter = IplusQuickFileFilter

/**
 * iPlus Liquid Glass Quick Filter Bar.
 * Fast horizontal category filter bar for the Files screen.
 */
@Composable
fun IplusQuickFilterPills(
    selectedFilter: IplusQuickFileFilter,
    onFilterSelected: (IplusQuickFileFilter) -> Unit,
    modifier: Modifier = Modifier
) {
    val scrollState = rememberScrollState()

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(scrollState)
            .padding(horizontal = CraftSpacing.Md, vertical = CraftSpacing.Xs),
        horizontalArrangement = Arrangement.spacedBy(CraftSpacing.Xs)
    ) {
        val isBn = com.novo.drive.presentation.common.isBengaliUi()
        FilterPill(
            icon = Icons.Filled.Folder,
            label = if (isBn) "সকল ফাইল" else "All Files",
            isSelected = selectedFilter == IplusQuickFileFilter.ALL,
            onClick = { onFilterSelected(IplusQuickFileFilter.ALL) }
        )
        FilterPill(
            icon = Icons.Filled.PhotoLibrary,
            label = if (isBn) "ছবি ও ভিডিও" else "Photos & Videos",
            isSelected = selectedFilter == IplusQuickFileFilter.MEDIA,
            onClick = { onFilterSelected(IplusQuickFileFilter.MEDIA) }
        )
        FilterPill(
            icon = Icons.Filled.Description,
            label = if (isBn) "ডকুমেন্টস" else "Documents",
            isSelected = selectedFilter == IplusQuickFileFilter.DOCS,
            onClick = { onFilterSelected(IplusQuickFileFilter.DOCS) }
        )
        FilterPill(
            icon = Icons.Filled.Android,
            label = if (isBn) "অ্যাপস (APKs)" else "Apps (APKs)",
            isSelected = selectedFilter == IplusQuickFileFilter.APKS,
            onClick = { onFilterSelected(IplusQuickFileFilter.APKS) }
        )
        FilterPill(
            icon = Icons.Filled.FolderZip,
            label = if (isBn) "আর্কাইভ (ZIP)" else "Archives (ZIP)",
            isSelected = selectedFilter == IplusQuickFileFilter.ARCHIVES,
            onClick = { onFilterSelected(IplusQuickFileFilter.ARCHIVES) }
        )
    }
}

@Composable
fun QuickFilterPills(
    selectedFilter: IplusQuickFileFilter,
    onFilterSelected: (IplusQuickFileFilter) -> Unit,
    modifier: Modifier = Modifier
) = IplusQuickFilterPills(selectedFilter, onFilterSelected, modifier)

@Composable
private fun FilterPill(
    icon: ImageVector,
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    CraftPillButton(
        label = label,
        onClick = onClick,
        selected = isSelected,
        icon = icon
    )
}
