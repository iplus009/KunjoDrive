package com.novo.drive.desktop.media

import com.novo.drive.core.ocr.OcrExtractor
import java.io.File
import java.nio.charset.StandardCharsets

class DesktopOcrExtractor : OcrExtractor {
    override val supportsImages: Boolean = false

    override suspend fun extractText(localPath: String): String? {
        val file = File(localPath)
        if (!file.exists() || !file.isFile) return null
        val ext = file.extension.lowercase()
        if (ext !in TEXT_EXTENSIONS) return null
        return runCatching {
            val maxRead = minOf(file.length(), MAX_READ_BYTES).toInt()
            if (maxRead <= 0) return@runCatching null
            val bytes = ByteArray(maxRead)
            val actualRead = file.inputStream().use { input ->
                var offset = 0
                while (offset < maxRead) {
                    val read = input.read(bytes, offset, maxRead - offset)
                    if (read <= 0) break
                    offset += read
                }
                offset
            }
            if (actualRead <= 0) return@runCatching null
            String(bytes, 0, actualRead, StandardCharsets.UTF_8)
                .replace('\u0000', ' ')
                .take(MAX_TEXT_CHARS)
                .trim()
                .ifBlank { null }
        }.getOrNull()
    }

    private companion object {
        const val MAX_READ_BYTES = 64L * 1024L
        const val MAX_TEXT_CHARS = 2048
        val TEXT_EXTENSIONS = setOf(
            "txt", "md", "csv", "json", "xml", "log", "yml", "yaml",
            "ini", "conf", "properties", "kt", "java", "py", "js",
            "ts", "html", "css", "sql"
        )
    }
}
