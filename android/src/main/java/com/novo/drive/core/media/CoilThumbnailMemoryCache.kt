package com.novo.drive.core.media

import coil3.ImageLoader
import coil3.memory.MemoryCache

class CoilThumbnailMemoryCache(
    private val imageLoader: ImageLoader
) : ThumbnailMemoryCache {

    override fun remove(fileId: String) {
        val cache = imageLoader.memoryCache ?: return
        for (bucket in ThumbnailBucket.entries) {
            cache.remove(MemoryCache.Key(thumbnailCacheKey(fileId, bucket)))
        }
    }

    override fun clear() {
        imageLoader.memoryCache?.clear()
    }
}
