package com.novo.drive.core.media

enum class ThumbnailBucket {
    LIST,
    GRID,
    PREVIEW
}

data class ThumbnailModel(
    val fileId: String,
    val bucket: ThumbnailBucket = ThumbnailBucket.GRID
)

fun thumbnailCacheKey(
    fileId: String,
    bucket: ThumbnailBucket = ThumbnailBucket.GRID
): String = "thumb:$fileId:${bucket.name}"
