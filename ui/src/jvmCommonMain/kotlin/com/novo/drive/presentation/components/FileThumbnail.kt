package com.novo.drive.presentation.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import com.novo.drive.core.files.MimeTypes
import com.novo.drive.core.media.ThumbnailBucket
import com.novo.drive.core.media.ThumbnailModel
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.presentation.common.Formatters
import com.novo.drive.resources.Res
import com.novo.drive.resources.common_retry
import org.jetbrains.compose.resources.stringResource

@Composable
fun FileThumbnail(
    file: DriveFile,
    modifier: Modifier = Modifier,
    bucket: ThumbnailBucket = ThumbnailBucket.GRID,
    contentScale: ContentScale = ContentScale.Crop,
    contentDescription: String? = file.name,
    retryTrigger: Int = 0
) {
    // Text can carry one too: a note holding a link previews as that link.
    val supportsThumbnail = file.category == FileCategory.IMAGE ||
            file.category == FileCategory.VIDEO ||
            MimeTypes.isText(file.mimeType) ||
            MimeTypes.isApk(file.mimeType, file.name)
    val canFetchThumbnail = supportsThumbnail && (file.hasLocalCopy || file.hasRemoteCopy)
    var retryNonce by remember(
        file.id,
        bucket,
        file.localPath,
        file.remoteFileId,
        file.iconFileId,
        file.modifiedAt,
        retryTrigger
    ) { mutableIntStateOf(0) }
    var imageState by remember(
        file.id,
        bucket,
        file.localPath,
        file.remoteFileId,
        file.iconFileId,
        file.modifiedAt,
        retryTrigger,
        retryNonce
    ) { mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty) }

    BoxWithConstraints(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center
    ) {
        val shortestSide = minOf(maxWidth, maxHeight)
        val badgeSize = (shortestSide * BADGE_RATIO).coerceIn(18.dp, 44.dp)
        val showDuration = shortestSide >= DURATION_MIN_SIDE

        if (canFetchThumbnail) {
            if (imageState is AsyncImagePainter.State.Empty ||
                imageState is AsyncImagePainter.State.Loading
            ) {
                ShimmerBox(modifier = Modifier.fillMaxSize())
            }
            if (imageState !is AsyncImagePainter.State.Error) {
                key(retryNonce) {
                    AsyncImage(
                        model = ThumbnailModel(file.id, bucket),
                        contentDescription = contentDescription,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = contentScale,
                        filterQuality = FilterQuality.Medium,
                        onState = { imageState = it }
                    )
                }
            } else {
                Icon(
                    imageVector = iconFor(file.category),
                    contentDescription = contentDescription,
                    modifier = Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (showDuration) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(4.dp)
                            .clip(CircleShape)
                            .background(SCRIM)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = stringResource(Res.string.common_retry),
                                onClick = {
                                    imageState = AsyncImagePainter.State.Empty
                                    retryNonce++
                                }
                            )
                            .padding(4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = stringResource(Res.string.common_retry),
                            modifier = Modifier.size(14.dp),
                            tint = Color.White
                        )
                    }
                }
            }
        } else {
            Icon(
                imageVector = iconFor(file.category),
                contentDescription = contentDescription,
                modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (file.category == FileCategory.VIDEO) {
            Box(
                modifier = Modifier
                    .size(badgeSize)
                    .background(color = SCRIM, shape = CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(badgeSize * 0.66f),
                    tint = Color.White
                )
            }
            file.durationMs?.takeIf { it > 0 && showDuration }?.let { duration ->
                Text(
                    text = Formatters.duration(duration),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .background(color = SCRIM, shape = RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                )
            }
        }
    }
}

private val SCRIM = Color.Black.copy(alpha = 0.45f)
private const val BADGE_RATIO = 0.34f
private val DURATION_MIN_SIDE = 72.dp
