package com.novo.drive.presentation.preview

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.novo.drive.core.media.ThumbnailModel
import com.novo.drive.presentation.components.EmptyState
import com.novo.drive.resources.Res
import com.novo.drive.resources.common_retry
import com.novo.drive.resources.preview_image_undecodable
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState
import org.jetbrains.compose.resources.stringResource

/**
 * Tiles are decoded at the current zoom, so a photo stays sharp without holding the whole image in
 * memory. Displays [thumbnailModel] (`ThumbnailBucket.PREVIEW`) while the full image loads.
 */
@Composable
fun ZoomableImage(
    model: Any,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    thumbnailModel: ThumbnailModel? = null,
    onTap: () -> Unit = {},
    onRetry: (() -> Unit)? = null
) {
    var retryNonce by remember(model) { mutableIntStateOf(0) }
    var undecodable by remember(model, retryNonce) { mutableStateOf(false) }

    if (undecodable) {
        EmptyState(
            icon = Icons.Filled.BrokenImage,
            title = stringResource(Res.string.preview_image_undecodable),
            actionLabel = stringResource(Res.string.common_retry),
            onAction = {
                undecodable = false
                retryNonce++
                onRetry?.invoke()
            },
            modifier = modifier.fillMaxSize()
        )
        return
    }

    val context = LocalContext.current
    val request = remember(model, retryNonce) {
        ImageRequest.Builder(context)
            .data(model)
            .listener(onError = { _, _ -> undecodable = true })
            .build()
    }
    val zoomableState = rememberZoomableState(zoomSpec = ZoomSpec(maxZoomFactor = MAX_ZOOM))
    val imageState = rememberZoomableImageState(zoomableState)

    Box(modifier = modifier.fillMaxSize()) {
        if (thumbnailModel != null && !imageState.isImageDisplayed) {
            AsyncImage(
                model = thumbnailModel,
                contentDescription = contentDescription,
                contentScale = ContentScale.Fit,
                filterQuality = FilterQuality.High,
                modifier = Modifier.fillMaxSize()
            )
        }
        key(retryNonce) {
            ZoomableAsyncImage(
                model = request,
                contentDescription = contentDescription,
                state = imageState,
                onClick = { onTap() },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

private const val MAX_ZOOM = 6f
