package com.novo.drive.desktop.media

import coil3.ImageLoader
import coil3.memory.MemoryCache
import com.novo.drive.core.media.ThumbnailBucket
import com.novo.drive.core.media.ThumbnailMemoryCache
import com.novo.drive.core.media.thumbnailCacheKey
import java.util.concurrent.atomic.AtomicReference

/**
 * Evicts decoded thumbnails from Coil3's singleton desktop [ImageLoader] memory cache once
 * attached from [com.novo.drive.desktop.main].
 */
class DesktopThumbnailMemoryCache : ThumbnailMemoryCache {

    private val imageLoader = AtomicReference<ImageLoader?>(null)

    fun attach(loader: ImageLoader) {
        imageLoader.set(loader)
    }

    override fun remove(fileId: String) {
        val cache = imageLoader.get()?.memoryCache ?: return
        for (bucket in ThumbnailBucket.entries) {
            cache.remove(MemoryCache.Key(thumbnailCacheKey(fileId, bucket)))
        }
    }

    override fun clear() {
        imageLoader.get()?.memoryCache?.clear()
    }
}
