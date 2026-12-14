package com.novo.drive.core.crypto

import java.io.File
import java.io.RandomAccessFile
import java.security.SecureRandom

/** Best effort: wear leveling on flash storage can keep the old bytes physically. */
class SecureFileDeleter {

    private val secureRandom = SecureRandom()

    fun delete(file: File): Boolean {
        if (!file.exists()) return true
        runCatching {
            if (file.isFile && file.canWrite()) {
                var remaining = file.length()
                if (remaining > 0L) {
                    val buffer = ByteArray(OVERWRITE_BUFFER)
                    RandomAccessFile(file, "rws").use { raf ->
                        raf.seek(0L)
                        while (remaining > 0L) {
                            secureRandom.nextBytes(buffer)
                            val toWrite = minOf(remaining, buffer.size.toLong()).toInt()
                            raf.write(buffer, 0, toWrite)
                            remaining -= toWrite
                        }
                        raf.fd.sync()
                    }
                }
            }
        }
        return file.delete()
    }

    companion object {
        private const val OVERWRITE_BUFFER = 64 * 1024
    }
}
