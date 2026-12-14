package com.novo.drive.core.files

import java.io.File

/**
 * Cleans up temporary files staged for OS sharing (both cloud-downloaded share files in
 * `cacheDir/share/` and removable-storage copies `share_*` in `cacheDir/previews/`).
 */
object ShareTempCleanup {

    const val SHARE_DIR = "share"
    const val PREVIEWS_DIR = "previews"
    const val SHARE_PREFIX = "share_"
    const val DEFAULT_MAX_AGE_MS = 24L * 60L * 60L * 1000L

    fun shareDir(cacheDir: File): File = File(cacheDir, SHARE_DIR)

    /**
     * Deletes staged share files/directories whose age is >= [maxAgeMs].
     * Active files younger than [maxAgeMs] (e.g. within 24 hours for FileProvider URIs) are preserved.
     * Passing `maxAgeMs <= 0L` deletes all staged share artifacts immediately.
     */
    fun cleanupStaleShareFiles(
        cacheDir: File,
        maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        var deleted = 0
        val shareRoot = shareDir(cacheDir)
        if (shareRoot.exists()) {
            shareRoot.listFiles()?.forEach { entry ->
                if (isExpired(entry, maxAgeMs, nowMs)) {
                    if (entry.deleteRecursively()) deleted++
                }
            }
        }

        val previewsRoot = File(cacheDir, PREVIEWS_DIR)
        if (previewsRoot.exists()) {
            previewsRoot.listFiles()?.forEach { entry ->
                if (entry.name.startsWith(SHARE_PREFIX) && isExpired(entry, maxAgeMs, nowMs)) {
                    if (entry.deleteRecursively()) deleted++
                }
            }
        }
        return deleted
    }

    fun clearAll(cacheDir: File): Int = cleanupStaleShareFiles(cacheDir, maxAgeMs = 0L)

    private fun isExpired(entry: File, maxAgeMs: Long, nowMs: Long): Boolean {
        if (maxAgeMs <= 0L) return true
        val newestTimestamp = newestModified(entry)
        return (nowMs - newestTimestamp) >= maxAgeMs
    }

    private fun newestModified(entry: File): Long {
        if (!entry.isDirectory) return entry.lastModified()
        var newest = entry.lastModified()
        entry.listFiles()?.forEach { child ->
            val childTime = newestModified(child)
            if (childTime > newest) newest = childTime
        }
        return newest
    }
}
