package com.novo.drive.core.files

import java.io.File
import java.io.OutputStream

interface DownloadWriter {

    fun write(
        fileName: String,
        mimeType: String,
        folderPath: String? = null,
        body: (OutputStream) -> Unit
    ): String?

    fun moveFrom(
        source: File,
        fileName: String,
        mimeType: String,
        folderPath: String? = null
    ): String? {
        if (!source.isFile) return null
        return write(fileName, mimeType, folderPath) { output ->
            source.inputStream().buffered().use { input -> input.copyTo(output) }
        }?.also { source.delete() }
    }
}
