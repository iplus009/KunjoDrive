package com.novo.drive.desktop.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class DesktopZoomableImageTest {

    @Test
    fun `clampZoomScale keeps scale within 1f to 6f`() {
        assertEquals(1f, clampZoomScale(0.25f), 0.0001f)
        assertEquals(1f, clampZoomScale(1f), 0.0001f)
        assertEquals(3.2f, clampZoomScale(3.2f), 0.0001f)
        assertEquals(6f, clampZoomScale(6f), 0.0001f)
        assertEquals(6f, clampZoomScale(12f), 0.0001f)
    }

    @Test
    fun `clampPanOffset resets at 1x and bounds pan to scaled viewport`() {
        val viewport = IntSize(width = 800, height = 600)
        assertEquals(Offset.Zero, clampPanOffset(Offset(100f, -50f), scale = 1f, viewportSize = viewport))

        // At 2x zoom, maxX = 800 * (2 - 1) / 2 = 400, maxY = 600 * (2 - 1) / 2 = 300
        val clamped = clampPanOffset(Offset(999f, -999f), scale = 2f, viewportSize = viewport)
        assertEquals(400f, clamped.x, 0.001f)
        assertEquals(-300f, clamped.y, 0.001f)

        val inside = clampPanOffset(Offset(120f, -80f), scale = 2f, viewportSize = viewport)
        assertEquals(120f, inside.x, 0.001f)
        assertEquals(-80f, inside.y, 0.001f)
    }
}
