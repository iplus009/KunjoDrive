package com.novo.drive.core.media

import com.novo.drive.domain.model.UserPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ThumbnailModelTest {

    @Test
    fun `default bucket is GRID and keys are distinct per bucket`() {
        val defaultModel = ThumbnailModel("file-1")
        assertEquals(ThumbnailBucket.GRID, defaultModel.bucket)

        val listKey = thumbnailCacheKey("file-1", ThumbnailBucket.LIST)
        val gridKey = thumbnailCacheKey("file-1", ThumbnailBucket.GRID)
        val previewKey = thumbnailCacheKey("file-1", ThumbnailBucket.PREVIEW)

        assertEquals("thumb:file-1:LIST", listKey)
        assertEquals("thumb:file-1:GRID", gridKey)
        assertEquals("thumb:file-1:PREVIEW", previewKey)
        assertNotEquals(listKey, gridKey)
        assertNotEquals(gridKey, previewKey)
        assertNotEquals(listKey, previewKey)
    }

    @Test
    fun `UserPreferences exposes thumbnail cache version and auto preview limit defaults`() {
        val prefs = UserPreferences()
        assertEquals(1, prefs.thumbnailCacheVersion)
        assertEquals(2, UserPreferences.CURRENT_THUMBNAIL_CACHE_VERSION)
        assertEquals(25, prefs.autoPreviewLimitMb)
    }
}
