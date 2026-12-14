package com.novo.drive.desktop.media.player

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import java.nio.ByteBuffer
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.embedded.videosurface.CallbackVideoSurface
import uk.co.caprica.vlcj.player.embedded.videosurface.VideoSurfaceAdapters
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallbackAdapter
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat

internal class VideoFrame(
    val bitmap: Bitmap,
    val imageBitmap: ImageBitmap
) {
    fun close() {
        runCatching { bitmap.close() }
    }
}

/**
 * Frames arrive as BGRA, matching Skia's layout, so each frame is one buffer copy without double
 * native allocation, and callers explicitly close superseded [VideoFrame] bitmaps on the UI thread.
 */
internal fun iplusComposeVideoSurface(onFrame: (VideoFrame) -> Unit): CallbackVideoSurface {
    val frameLock = Any()
    var width = 0
    var height = 0
    var pixels = ByteArray(0)

    val bufferFormat = object : BufferFormatCallbackAdapter() {
        override fun getBufferFormat(sourceWidth: Int, sourceHeight: Int): BufferFormat {
            synchronized(frameLock) {
                width = sourceWidth.coerceAtLeast(0)
                height = sourceHeight.coerceAtLeast(0)
                val required = width.toLong() * height.toLong() * 4L
                pixels = if (required in 1L..Int.MAX_VALUE.toLong()) {
                    ByteArray(required.toInt())
                } else {
                    ByteArray(0)
                }
            }
            return RV32BufferFormat(sourceWidth, sourceHeight)
        }
    }

    val render = object : RenderCallback {
        override fun lock(mediaPlayer: MediaPlayer) = Unit

        override fun unlock(mediaPlayer: MediaPlayer) = Unit

        override fun display(
            mediaPlayer: MediaPlayer,
            nativeBuffers: Array<ByteBuffer>,
            bufferFormat: BufferFormat,
            displayWidth: Int,
            displayHeight: Int
        ) {
            val frame: VideoFrame? = synchronized(frameLock) {
                if (width <= 0 || height <= 0 || pixels.size < width * height * 4) {
                    return@synchronized null
                }
                val source = nativeBuffers.firstOrNull() ?: return@synchronized null
                source.rewind()
                val copyLength = minOf(pixels.size, source.remaining())
                if (copyLength <= 0) return@synchronized null
                source.get(pixels, 0, copyLength)
                val bitmap = Bitmap()
                val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
                if (!bitmap.installPixels(info, pixels, width * 4)) {
                    runCatching { bitmap.close() }
                    return@synchronized null
                }
                VideoFrame(bitmap = bitmap, imageBitmap = bitmap.asComposeImageBitmap())
            }
            if (frame != null) {
                onFrame(frame)
            }
        }
    }

    return CallbackVideoSurface(
        bufferFormat,
        render,
        true,
        VideoSurfaceAdapters.getVideoSurfaceAdapter()
    )
}

