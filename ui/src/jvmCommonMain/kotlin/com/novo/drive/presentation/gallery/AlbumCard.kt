package com.novo.drive.presentation.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import com.novo.drive.core.media.ThumbnailBucket
import com.novo.drive.core.media.ThumbnailModel
import com.novo.drive.domain.model.MediaAlbum
import com.novo.drive.presentation.components.ShimmerBox
import com.novo.drive.presentation.components.craft.CraftCard
import com.novo.drive.presentation.components.craft.CraftShapes
import com.novo.drive.presentation.components.craft.CraftSpacing
import com.novo.drive.presentation.theme.LocalIplusPalette
import com.novo.drive.resources.Res
import com.novo.drive.resources.album_not_in_folder
import com.novo.drive.resources.item_count
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun AlbumCard(
    album: MediaAlbum,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val albumName = album.name ?: stringResource(Res.string.album_not_in_folder)
    val palette = LocalIplusPalette.current
    val shape = CraftShapes.Card

    CraftCard(
        modifier = modifier,
        shape = shape,
        containerColor = palette.cardBackground,
        borderColor = palette.cardBorder,
        contentPadding = PaddingValues(CraftSpacing.Xs),
        onClick = onClick
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(MaterialTheme.shapes.medium)
                .background(palette.cardBackground),
            contentAlignment = Alignment.Center
        ) {
            val coverFileId = album.coverFileId
            var imageState by remember(coverFileId) {
                mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty)
            }
            if (coverFileId != null && imageState !is AsyncImagePainter.State.Error) {
                if (imageState is AsyncImagePainter.State.Empty ||
                    imageState is AsyncImagePainter.State.Loading
                ) {
                    ShimmerBox(modifier = Modifier.fillMaxSize())
                }
                AsyncImage(
                    model = ThumbnailModel(coverFileId, ThumbnailBucket.GRID),
                    contentDescription = albumName,
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.Medium,
                    modifier = Modifier.fillMaxSize(),
                    onState = { imageState = it }
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.PhotoLibrary,
                    contentDescription = null,
                    modifier = Modifier.size(32.dp),
                    tint = palette.folderPhotosColor
                )
            }
        }
        Column(
            modifier = Modifier.padding(
                horizontal = CraftSpacing.Xxs,
                vertical = CraftSpacing.Xs
            )
        ) {
            Text(
                text = albumName,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = pluralStringResource(Res.plurals.item_count, album.itemCount, album.itemCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
