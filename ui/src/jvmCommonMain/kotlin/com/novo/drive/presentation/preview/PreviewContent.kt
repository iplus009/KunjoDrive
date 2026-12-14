package com.novo.drive.presentation.preview

import com.novo.drive.core.media.MediaPart
import com.novo.drive.core.media.ThumbnailModel
import org.jetbrains.compose.resources.StringResource

sealed interface PreviewContent {

    data object Loading : PreviewContent

    data class DownloadProgress(
        val transferred: Long,
        val total: Long,
        val thumbnailModel: ThumbnailModel? = null
    ) : PreviewContent

    /** [model] is a file path or a ByteArray, both renderable by Coil. */
    data class Image(
        val model: Any,
        val thumbnailModel: ThumbnailModel? = null
    ) : PreviewContent

    data class LocalMedia(val path: String, val isAudio: Boolean) : PreviewContent

    data class StreamedMedia(
        val remoteFileId: String,
        val isAudio: Boolean,
        val parts: List<MediaPart> = emptyList(),
        val encrypted: Boolean = false
    ) : PreviewContent

    data class Pdf(val path: String) : PreviewContent

    data class PlainText(val text: String, val truncated: Boolean) : PreviewContent

    data class Archive(val entries: List<ArchiveEntry>, val format: String) : PreviewContent

    data class RequiresDownload(val sizeBytes: Long) : PreviewContent

    data class Unsupported(val reasonRes: StringResource) : PreviewContent

    data class PolicyBlocked(val message: String) : PreviewContent

    data class Failed(val messageRes: StringResource) : PreviewContent
}
