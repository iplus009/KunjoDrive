package com.novo.drive.desktop.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import com.novo.drive.core.media.ThumbnailModel
import com.novo.drive.presentation.components.EmptyState
import com.novo.drive.resources.Res
import com.novo.drive.resources.common_retry
import com.novo.drive.resources.preview_image_undecodable
import org.jetbrains.compose.resources.stringResource

/**
 * Desktop image viewer supporting progressive [ThumbnailModel] (`ThumbnailBucket.PREVIEW`) while
 * the full-resolution image decodes, `FilterQuality.High`, `1f..6f` zoom/pan, and retry on error.
 */
@Composable
fun DesktopZoomableImage(
    model: Any,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    thumbnailModel: ThumbnailModel? = null,
    onTap: () -> Unit = {},
    onRetry: (() -> Unit)? = null
) {
    var retryNonce by remember(model) { mutableIntStateOf(0) }
    var imageState by remember(model, retryNonce) {
        mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty)
    }
    var scale by remember(model) { mutableFloatStateOf(MIN_ZOOM) }
    var offset by remember(model) { mutableStateOf(Offset.Zero) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }

    if (imageState is AsyncImagePainter.State.Error) {
        EmptyState(
            icon = Icons.Filled.BrokenImage,
            title = stringResource(Res.string.preview_image_undecodable),
            actionLabel = stringResource(Res.string.common_retry),
            onAction = {
                imageState = AsyncImagePainter.State.Empty
                retryNonce++
                onRetry?.invoke()
            },
            modifier = modifier.fillMaxSize()
        )
        return
    }

    val platformContext = LocalPlatformContext.current
    val request = remember(model, retryNonce) {
        ImageRequest.Builder(platformContext)
            .data(model)
            .build()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { viewportSize = it }
            .pointerInput(model) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = {
                        if (scale > MIN_ZOOM + ZOOM_EPSILON) {
                            scale = MIN_ZOOM
                            offset = Offset.Zero
                        } else {
                            scale = DOUBLE_TAP_ZOOM
                            offset = clampPanOffset(offset, scale, viewportSize)
                        }
                    }
                )
            }
            .pointerInput(model) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = clampZoomScale(scale * zoom)
                    scale = nextScale
                    offset = if (nextScale <= MIN_ZOOM + ZOOM_EPSILON) {
                        Offset.Zero
                    } else {
                        clampPanOffset(offset + pan, nextScale, viewportSize)
                    }
                }
            }
            .pointerInput(model) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Scroll && event.keyboardModifiers.isCtrlPressed) {
                            val scrollY = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                            if (scrollY != 0f) {
                                val factor = if (scrollY < 0f) WHEEL_ZOOM_STEP else 1f / WHEEL_ZOOM_STEP
                                val nextScale = clampZoomScale(scale * factor)
                                scale = nextScale
                                offset = if (nextScale <= MIN_ZOOM + ZOOM_EPSILON) {
                                    Offset.Zero
                                } else {
                                    clampPanOffset(offset, nextScale, viewportSize)
                                }
                                event.changes.forEach { it.consume() }
                            }
                        }
                    }
                }
            }
    ) {
        val zoomGraphicsModifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            }

        if (thumbnailModel != null && imageState !is AsyncImagePainter.State.Success) {
            AsyncImage(
                model = thumbnailModel,
                contentDescription = contentDescription,
                modifier = zoomGraphicsModifier,
                contentScale = ContentScale.Fit,
                filterQuality = FilterQuality.High
            )
        }

        key(retryNonce) {
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                modifier = zoomGraphicsModifier,
                contentScale = ContentScale.Fit,
                filterQuality = FilterQuality.High,
                onState = { imageState = it }
            )
        }
    }
}

internal fun clampZoomScale(scale: Float): Float = scale.coerceIn(MIN_ZOOM, MAX_ZOOM)

internal fun clampPanOffset(offset: Offset, scale: Float, viewportSize: IntSize): Offset {
    if (scale <= MIN_ZOOM || viewportSize.width <= 0 || viewportSize.height <= 0) {
        return Offset.Zero
    }
    val maxX = ((viewportSize.width * (scale - 1f)) / 2f).coerceAtLeast(0f)
    val maxY = ((viewportSize.height * (scale - 1f)) / 2f).coerceAtLeast(0f)
    return Offset(
        x = offset.x.coerceIn(-maxX, maxX),
        y = offset.y.coerceIn(-maxY, maxY)
    )
}

internal const val MIN_ZOOM = 1f
internal const val MAX_ZOOM = 6f
private const val DOUBLE_TAP_ZOOM = 2.5f
private const val WHEEL_ZOOM_STEP = 1.15f
private const val ZOOM_EPSILON = 0.01f
