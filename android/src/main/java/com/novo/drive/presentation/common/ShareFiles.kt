package com.novo.drive.presentation.common

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.novo.drive.core.files.FileNameUtils
import com.novo.drive.core.files.ShareTempCleanup
import java.io.File

/**
 * Files only in Telegram cannot be shared, so callers filter first and tell the user what is
 * missing.
 */
fun shareLocalFiles(
    context: Context,
    paths: List<String>,
    mimeType: String,
    chooserTitle: String
) {
    if (paths.isEmpty()) return
    runCatching { ShareTempCleanup.cleanupStaleShareFiles(context.cacheDir) }
    val authority = "${context.packageName}.fileprovider"
    val uris = ArrayList(
        paths.mapNotNull { path -> resolveShareUri(context, authority, path) }
    )
    if (uris.isEmpty()) return
    val clipData = ClipData.newUri(context.contentResolver, chooserTitle, uris.first()).apply {
        uris.drop(1).forEach { addItem(ClipData.Item(it)) }
    }
    val intent = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uris.first())
            this.clipData = clipData
        }
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = mimeType
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            this.clipData = clipData
        }
    }
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching {
        context.startActivity(
            Intent.createChooser(intent, chooserTitle)
        )
    }
}

private fun resolveShareUri(context: Context, authority: String, path: String): Uri? {
    if (path.startsWith("content://")) {
        return runCatching { path.toUri() }.getOrNull()
    }
    val source = File(path)
    if (!source.isFile) return null
    val direct = runCatching { FileProvider.getUriForFile(context, authority, source) }.getOrNull()
    if (direct != null) return direct

    // Files on removable SD cards or unmapped roots cannot be served directly by FileProvider;
    // stage a copy in cacheDir/previews (which is mapped in file_paths.xml) so sharing succeeds.
    return runCatching {
        val shareDir = File(context.cacheDir, "previews").apply { mkdirs() }
        val safeName = FileNameUtils.sanitize(source.name)
        val staged = File(shareDir, "share_${System.nanoTime()}_$safeName")
        source.inputStream().use { input ->
            staged.outputStream().buffered().use { output -> input.copyTo(output) }
        }
        FileProvider.getUriForFile(context, authority, staged)
    }.getOrNull()
}
