package com.novo.drive.core.media

import kotlin.math.roundToInt

/**
 * Shared sizing, JPEG quality, and image-header inspection rules for crisp local and remote
 * thumbnails across Android and Desktop.
 */
object ThumbnailDimensions {

    const val MAX_DIMENSION = 1024
    const val MIN_SHORT_SIDE = 512
    const val MAX_LONG_EDGE_CAP = 1536
    const val MIN_REMOTE_THUMB_EDGE = 128
    const val ANDROID_JPEG_QUALITY = 90
    const val DESKTOP_JPEG_QUALITY = 0.90f

    fun computeTargetSize(srcWidth: Int, srcHeight: Int): Pair<Int, Int> {
        if (srcWidth <= 0 || srcHeight <= 0) return 1 to 1
        val longSide = maxOf(srcWidth, srcHeight)
        if (longSide <= MAX_DIMENSION) return srcWidth to srcHeight

        val shortSide = minOf(srcWidth, srcHeight)
        val scaleByLong = MAX_DIMENSION.toDouble() / longSide
        val scale = if (shortSide * scaleByLong >= MIN_SHORT_SIDE) {
            scaleByLong
        } else {
            val scaleByShort = MIN_SHORT_SIDE.toDouble() / shortSide
            val scaleCap = MAX_LONG_EDGE_CAP.toDouble() / longSide
            minOf(1.0, scaleByShort, scaleCap)
        }

        val targetW = (srcWidth * scale).roundToInt().coerceIn(1, srcWidth)
        val targetH = (srcHeight * scale).roundToInt().coerceIn(1, srcHeight)
        return targetW to targetH
    }

    fun computeInSampleSize(
        srcWidth: Int,
        srcHeight: Int,
        targetWidth: Int,
        targetHeight: Int
    ): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || targetWidth <= 0 || targetHeight <= 0) return 1
        var sample = 1
        val halfW = srcWidth / 2
        val halfH = srcHeight / 2
        while (halfW / sample >= targetWidth && halfH / sample >= targetHeight) {
            sample *= 2
        }
        return sample
    }

    fun isMinithumbnail(bytes: ByteArray): Boolean {
        val (w, h) = readImageSize(bytes) ?: return false
        return maxOf(w, h) < MIN_REMOTE_THUMB_EDGE
    }

    fun readImageSize(bytes: ByteArray): Pair<Int, Int>? {
        if (bytes.size < 10) return null
        // PNG
        if (bytes.size >= 24 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte()
        ) {
            val w = readInt32BE(bytes, 16)
            val h = readInt32BE(bytes, 20)
            return if (w > 0 && h > 0) w to h else null
        }
        // GIF
        if ((bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()) &&
            bytes.size >= 10
        ) {
            val w = readU16LE(bytes, 6)
            val h = readU16LE(bytes, 8)
            return if (w > 0 && h > 0) w to h else null
        }
        // WebP
        if (bytes.size >= 30 &&
            bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        ) {
            val chunk = String(bytes, 12, 4, Charsets.US_ASCII)
            return when (chunk) {
                "VP8 " -> {
                    val w = readU16LE(bytes, 26) and 0x3FFF
                    val h = readU16LE(bytes, 28) and 0x3FFF
                    if (w > 0 && h > 0) w to h else null
                }
                "VP8L" -> {
                    val bits = readInt32LE(bytes, 21)
                    val w = (bits and 0x3FFF) + 1
                    val h = ((bits ushr 14) and 0x3FFF) + 1
                    if (w > 0 && h > 0) w to h else null
                }
                "VP8X" -> {
                    val w = readU24LE(bytes, 24) + 1
                    val h = readU24LE(bytes, 27) + 1
                    if (w > 0 && h > 0) w to h else null
                }
                else -> null
            }
        }
        // JPEG
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) {
            var offset = 2
            while (offset + 1 < bytes.size) {
                while (offset < bytes.size && bytes[offset] == 0xFF.toByte()) {
                    offset++
                }
                if (offset >= bytes.size) break
                val marker = bytes[offset].toInt() and 0xFF
                offset++
                if (marker == 0xD9 || marker == 0xDA) break
                if (marker == 0x01 || marker in 0xD0..0xD8) continue
                if (offset + 2 > bytes.size) break
                val len = readU16BE(bytes, offset)
                if (len < 2 || offset + len > bytes.size) break
                val isSof = marker in 0xC0..0xCF &&
                    marker != 0xC4 && marker != 0xC8 && marker != 0xCC
                if (isSof && len >= 7) {
                    val h = readU16BE(bytes, offset + 3)
                    val w = readU16BE(bytes, offset + 5)
                    return if (w > 0 && h > 0) w to h else null
                }
                offset += len
            }
        }
        return null
    }

    private fun readU16BE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    private fun readU16LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readU24LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16)

    private fun readInt32BE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun readInt32LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
