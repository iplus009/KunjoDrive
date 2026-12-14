package com.novo.drive.core.ocr

interface OcrExtractor {
    /** False when the platform implementation does not support image text extraction (e.g. Desktop). */
    val supportsImages: Boolean
        get() = true

    /** Extracts visible text from an image file completely offline on-device. */
    suspend fun extractText(localPath: String): String?
}

