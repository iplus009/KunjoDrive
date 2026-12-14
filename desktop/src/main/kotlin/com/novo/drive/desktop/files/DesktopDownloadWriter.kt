package com.novo.drive.desktop.files

import com.novo.drive.core.files.DownloadWriter
import com.novo.drive.core.files.FileNameUtils
import com.novo.drive.domain.repository.SettingsRepository
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

class DesktopDownloadWriter(
    private val settingsRepository: SettingsRepository
) : DownloadWriter {

    override fun write(
        fileName: String,
        mimeType: String,
        folderPath: String?,
        body: (OutputStream) -> Unit
    ): String? = runCatching {
        val destination = resolveDestination(fileName, folderPath)
        try {
            destination.outputStream().use(body)
        } catch (t: Throwable) {
            runCatching { destination.delete() }
            throw t
        }
        destination.absolutePath
    }.getOrNull()

    override fun moveFrom(
        source: File,
        fileName: String,
        mimeType: String,
        folderPath: String?
    ): String? = runCatching {
        if (!source.isFile) return null
        val destination = resolveDestination(fileName, folderPath)
        val moved = runCatching {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
            true
        }.getOrDefault(false)
        if (!moved) {
            try {
                source.inputStream().buffered().use { input ->
                    destination.outputStream().buffered().use { output ->
                        input.copyTo(output)
                    }
                }
                source.delete()
            } catch (t: Throwable) {
                runCatching { destination.delete() }
                throw t
            }
        }
        destination.absolutePath
    }.getOrNull()

    private fun resolveDestination(fileName: String, folderPath: String?): File {
        val configured = runBlocking { settingsRepository.preferences.first() }.downloadDirectory
        val base = configured?.takeIf { it.isNotBlank() }?.let(::File)
            ?: File(System.getProperty("user.home"), "Downloads")
        val root = File(base, ROOT_DIR)
        val rootCanonical = root.canonicalFile.toPath()
        val target = folderPath
            ?.split('/', '\\')
            ?.map { sanitizeSegment(it) }
            ?.filter { it.isNotEmpty() }
            ?.fold(root) { parent, segment -> File(parent, segment) }
            ?: root
        check(target.canonicalFile.toPath().startsWith(rootCanonical)) {
            "Resolved download directory escapes root"
        }
        target.mkdirs()
        val safeName = sanitizeSegment(fileName).ifEmpty { "unnamed" }
        val unique = FileNameUtils.uniqueName(safeName) { candidate ->
            File(target, candidate).exists()
        }
        val destination = File(target, unique)
        check(destination.canonicalFile.toPath().startsWith(rootCanonical)) {
            "Resolved download file escapes root"
        }
        return destination
    }

    private fun sanitizeSegment(raw: String): String {
        val sanitized = FileNameUtils.sanitize(raw)
        return when {
            sanitized.isBlank() || sanitized == "." || sanitized == ".." -> ""
            else -> sanitized
        }
    }

    private companion object {
        const val ROOT_DIR = "KunjoDrive"
    }
}
