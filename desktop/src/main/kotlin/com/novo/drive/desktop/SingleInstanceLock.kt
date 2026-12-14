package com.novo.drive.desktop

import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.StandardOpenOption

/**
 * Two instances sharing the database and TDLib session deadlock; the lock releases with the
 * process, even after a crash.
 */
class SingleInstanceLock(private val directory: File) {

    private var channel: FileChannel? = null
    private var fileLock: FileLock? = null

    fun acquire(): Boolean = runCatching {
        directory.mkdirs()
        val opened = FileChannel.open(
            File(directory, LOCK_FILE).toPath(),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE
        )
        val lock = opened.tryLock()
        if (lock == null) {
            opened.close()
            false
        } else {
            fileLock = lock
            channel = opened
            true
        }
    }.getOrDefault(false)

    fun release() {
        runCatching { fileLock?.release() }
        runCatching { channel?.close() }
        fileLock = null
        channel = null
    }

    private companion object {
        const val LOCK_FILE = "app.lock"
    }
}
