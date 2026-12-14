package com.novo.drive.presentation.transfers

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import com.novo.drive.core.files.MimeTypes
import com.novo.drive.core.media.ThumbnailBucket
import com.novo.drive.core.media.ThumbnailModel
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.domain.model.TransferTask
import com.novo.drive.presentation.components.ShimmerBox
import com.novo.drive.presentation.components.iconFor

/** The category comes from the file name because a transfer can outlive its file record. */
@Composable
fun TransferThumbnail(
    transfer: TransferTask,
    modifier: Modifier = Modifier
) {
    val category = remember(transfer.displayName) {
        FileCategory.fromMimeType(MimeTypes.fromFileName(transfer.displayName))
    }
    val canHaveThumbnail = transfer.fileId != null &&
            (category == FileCategory.IMAGE || category == FileCategory.VIDEO || MimeTypes.isApk(MimeTypes.fromFileName(transfer.displayName), transfer.displayName))
    var imageState by remember(transfer.fileId, transfer.state) {
        mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty)
    }

    Box(
        modifier = modifier
            .size(44.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center
    ) {
        val fileId = transfer.fileId
        if (canHaveThumbnail && fileId != null && imageState !is AsyncImagePainter.State.Error) {
            if (imageState is AsyncImagePainter.State.Empty ||
                imageState is AsyncImagePainter.State.Loading
            ) {
                ShimmerBox(modifier = Modifier.fillMaxSize())
            }
            AsyncImage(
                model = ThumbnailModel(fileId, ThumbnailBucket.LIST),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.Medium,
                onState = { imageState = it }
            )
        } else {
            Icon(
                imageVector = iconFor(category),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
