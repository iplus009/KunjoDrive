package com.novo.drive.presentation.components

import android.graphics.BitmapFactory

private const val MAX_QR_DECODE_DIM = 1024

actual fun decodeQrPixels(path: String): Triple<Int, Int, IntArray>? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

    var sampleSize = 1
    while (bounds.outWidth / sampleSize > MAX_QR_DECODE_DIM ||
        bounds.outHeight / sampleSize > MAX_QR_DECODE_DIM
    ) {
        sampleSize *= 2
    }

    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    val bmp = BitmapFactory.decodeFile(path, decodeOpts) ?: return@runCatching null
    try {
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        Triple(w, h, pixels)
    } finally {
        bmp.recycle()
    }
}.getOrNull()

