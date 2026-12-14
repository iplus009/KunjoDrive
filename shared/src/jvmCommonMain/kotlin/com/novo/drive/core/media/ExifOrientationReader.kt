package com.novo.drive.core.media

import java.io.File

enum class ExifOrientation(val tag: Int, val swapsDimensions: Boolean) {
    NORMAL(1, false),
    FLIP_HORIZONTAL(2, false),
    ROTATE_180(3, false),
    FLIP_VERTICAL(4, false),
    TRANSPOSE(5, true),
    ROTATE_90(6, true),
    TRANSVERSE(7, true),
    ROTATE_270(8, true);

    companion object {
        fun fromTag(tag: Int): ExifOrientation =
            entries.firstOrNull { it.tag == tag } ?: NORMAL
    }
}

/**
 * Pure-JVM EXIF orientation reader for JPEG APP1 segments so Desktop and Android < API 29 share
 * identical orientation detection without native dependencies.
 */
object ExifOrientationReader {

    private const val TAG_ORIENTATION = 0x0112
    private const val TIFF_MAGIC = 42
    private const val MAX_HEADER_BYTES = 128 * 1024

    fun readOrientation(file: File): ExifOrientation {
        if (!file.isFile) return ExifOrientation.NORMAL
        val bytes = runCatching {
            file.inputStream().use { input ->
                val buf = ByteArray(MAX_HEADER_BYTES)
                var total = 0
                while (total < buf.size) {
                    val read = input.read(buf, total, buf.size - total)
                    if (read <= 0) break
                    total += read
                }
                buf.copyOf(total)
            }
        }.getOrNull() ?: return ExifOrientation.NORMAL
        return readOrientation(bytes)
    }

    fun readOrientation(bytes: ByteArray): ExifOrientation {
        if (bytes.size < 4) return ExifOrientation.NORMAL
        if (bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) {
            return ExifOrientation.NORMAL
        }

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
            val segmentLength = readU16BE(bytes, offset)
            if (segmentLength < 2) break
            val payloadStart = offset + 2
            val payloadEnd = offset + segmentLength
            if (payloadEnd > bytes.size) break

            if (marker == 0xE1 && hasExifHeader(bytes, payloadStart, payloadEnd)) {
                return parseTiffOrientation(bytes, payloadStart + 6, payloadEnd)
            }
            offset = payloadEnd
        }
        return ExifOrientation.NORMAL
    }

    private fun hasExifHeader(bytes: ByteArray, start: Int, end: Int): Boolean {
        if (start + 6 > end) return false
        return bytes[start] == 'E'.code.toByte() &&
            bytes[start + 1] == 'x'.code.toByte() &&
            bytes[start + 2] == 'i'.code.toByte() &&
            bytes[start + 3] == 'f'.code.toByte() &&
            bytes[start + 4] == 0.toByte() &&
            bytes[start + 5] == 0.toByte()
    }

    private fun parseTiffOrientation(bytes: ByteArray, tiffStart: Int, limit: Int): ExifOrientation {
        if (tiffStart + 8 > limit) return ExifOrientation.NORMAL
        val littleEndian = when {
            bytes[tiffStart] == 'I'.code.toByte() && bytes[tiffStart + 1] == 'I'.code.toByte() -> true
            bytes[tiffStart] == 'M'.code.toByte() && bytes[tiffStart + 1] == 'M'.code.toByte() -> false
            else -> return ExifOrientation.NORMAL
        }
        if (readU16(bytes, tiffStart + 2, littleEndian) != TIFF_MAGIC) {
            return ExifOrientation.NORMAL
        }
        val ifdOffset = readU32(bytes, tiffStart + 4, littleEndian)
        if (ifdOffset < 8) return ExifOrientation.NORMAL
        val ifdStart = tiffStart + ifdOffset
        if (ifdStart < tiffStart || ifdStart + 2 > limit) return ExifOrientation.NORMAL

        val entryCount = readU16(bytes, ifdStart, littleEndian)
        var cursor = ifdStart + 2
        for (i in 0 until entryCount) {
            if (cursor + 12 > limit) break
            val tag = readU16(bytes, cursor, littleEndian)
            if (tag == TAG_ORIENTATION) {
                val value = readU16(bytes, cursor + 8, littleEndian)
                return ExifOrientation.fromTag(value)
            }
            cursor += 12
        }
        return ExifOrientation.NORMAL
    }

    private fun readU16(bytes: ByteArray, offset: Int, littleEndian: Boolean): Int =
        if (littleEndian) {
            (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
        } else {
            readU16BE(bytes, offset)
        }

    private fun readU16BE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    private fun readU32(bytes: ByteArray, offset: Int, littleEndian: Boolean): Int {
        val b0 = bytes[offset].toInt() and 0xFF
        val b1 = bytes[offset + 1].toInt() and 0xFF
        val b2 = bytes[offset + 2].toInt() and 0xFF
        val b3 = bytes[offset + 3].toInt() and 0xFF
        return if (littleEndian) {
            b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        } else {
            (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        }
    }
}
