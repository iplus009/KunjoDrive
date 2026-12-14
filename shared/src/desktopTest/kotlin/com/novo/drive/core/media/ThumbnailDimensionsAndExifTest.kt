package com.novo.drive.core.media

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbnailDimensionsAndExifTest {

    @Test
    fun `standard 4_3 photo scales long edge to 1024`() {
        assertEquals(1024 to 768, ThumbnailDimensions.computeTargetSize(4000, 3000))
        assertEquals(768 to 1024, ThumbnailDimensions.computeTargetSize(3000, 4000))
    }

    @Test
    fun `tall screenshot preserves 512 short side up to 1536 long cap`() {
        // 1080x2400 -> short side 512 -> 512x1138
        val (w1, h1) = ThumbnailDimensions.computeTargetSize(1080, 2400)
        assertEquals(512, w1)
        assertTrue(h1 in 1137..1139)

        // Ultra-tall 1080x6000 -> capped at 1536 long edge
        val (w2, h2) = ThumbnailDimensions.computeTargetSize(1080, 6000)
        assertEquals(1536, h2)
        assertTrue(w2 in 275..277)
    }

    @Test
    fun `small source images are never upscaled`() {
        assertEquals(800 to 600, ThumbnailDimensions.computeTargetSize(800, 600))
        assertEquals(300 to 200, ThumbnailDimensions.computeTargetSize(300, 200))
        assertEquals(300 to 1200, ThumbnailDimensions.computeTargetSize(300, 1200))
    }

    @Test
    fun `inSampleSize preserves target resolution before final scale`() {
        assertEquals(2, ThumbnailDimensions.computeInSampleSize(4000, 3000, 1024, 768))
        // 540x1200 (half-size) still covers the 512x1138 target, so a 2x sample is safe.
        assertEquals(2, ThumbnailDimensions.computeInSampleSize(1080, 2400, 512, 1138))
        // 1080x2400 cannot be halved for a 1024-wide target.
        assertEquals(1, ThumbnailDimensions.computeInSampleSize(1080, 2400, 1024, 1138))
    }

    @Test
    fun `readImageSize detects PNG and JPEG dimensions and minithumbnail threshold`() {
        val tinyJpeg = encodeJpeg(40, 30)
        assertEquals(40 to 30, ThumbnailDimensions.readImageSize(tinyJpeg))
        assertTrue(ThumbnailDimensions.isMinithumbnail(tinyJpeg))

        val crispJpeg = encodeJpeg(640, 480)
        assertEquals(640 to 480, ThumbnailDimensions.readImageSize(crispJpeg))
        assertFalse(ThumbnailDimensions.isMinithumbnail(crispJpeg))

        val pngBytes = ByteArrayOutputStream().apply {
            ImageIO.write(BufferedImage(256, 192, BufferedImage.TYPE_INT_ARGB), "png", this)
        }.toByteArray()
        assertEquals(256 to 192, ThumbnailDimensions.readImageSize(pngBytes))
        assertFalse(ThumbnailDimensions.isMinithumbnail(pngBytes))
    }

    @Test
    fun `ExifOrientationReader parses big and little endian orientation tags`() {
        for (orientation in ExifOrientation.entries) {
            val leJpeg = buildJpegWithExifOrientation(orientation.tag, littleEndian = true)
            assertEquals(orientation, ExifOrientationReader.readOrientation(leJpeg))

            val beJpeg = buildJpegWithExifOrientation(orientation.tag, littleEndian = false)
            assertEquals(orientation, ExifOrientationReader.readOrientation(beJpeg))
        }
        assertEquals(ExifOrientation.NORMAL, ExifOrientationReader.readOrientation(encodeJpeg(100, 100)))
    }

    private fun encodeJpeg(width: Int, height: Int): ByteArray {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = Color.BLUE
        g.fillRect(0, 0, width, height)
        g.dispose()
        return ByteArrayOutputStream().apply {
            ImageIO.write(img, "jpg", this)
        }.toByteArray()
    }

    private fun buildJpegWithExifOrientation(tagValue: Int, littleEndian: Boolean): ByteArray {
        val order = if (littleEndian) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        // TIFF header (8) + IFD entry count (2) + 1 entry (12) + next IFD (4) = 26 bytes
        val tiff = ByteBuffer.allocate(26).order(order).apply {
            if (littleEndian) {
                put('I'.code.toByte()); put('I'.code.toByte())
            } else {
                put('M'.code.toByte()); put('M'.code.toByte())
            }
            putShort(42)
            putInt(8) // IFD0 offset
            putShort(1) // 1 entry
            putShort(0x0112.toShort()) // Orientation tag
            putShort(3) // SHORT
            putInt(1) // count
            putShort(tagValue.toShort())
            putShort(0) // padding
            putInt(0) // next IFD
        }.array()

        val app1Payload = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII) + tiff
        val segLen = app1Payload.size + 2
        val out = ByteArrayOutputStream()
        out.write(0xFF); out.write(0xD8) // SOI
        out.write(0xFF); out.write(0xE1) // APP1
        out.write((segLen ushr 8) and 0xFF); out.write(segLen and 0xFF)
        out.write(app1Payload)
        out.write(0xFF); out.write(0xD9) // EOI
        return out.toByteArray()
    }
}
