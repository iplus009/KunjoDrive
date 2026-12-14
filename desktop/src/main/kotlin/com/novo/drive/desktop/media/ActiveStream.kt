package com.novo.drive.desktop.media

import com.novo.drive.core.media.MediaByteSource
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal class ActiveStream(
    val source: MediaByteSource,
    val mimeType: String,
    val token: String,
    val url: String
) {
    val readLock = Mutex()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sourceClosed = AtomicBoolean(false)

    @Volatile
    var closed = false

    fun shutdown() {
        closed = true
        scope.cancel()
        runBlocking {
            val acquired = withTimeoutOrNull(SHUTDOWN_LOCK_TIMEOUT_MS) {
                readLock.withLock { closeSourceOnce() }
                true
            }
            if (acquired == null) {
                closeSourceOnce()
            }
        }
    }

    private fun closeSourceOnce() {
        if (sourceClosed.compareAndSet(false, true)) {
            runCatching { source.close() }
        }
    }

    private companion object {
        const val SHUTDOWN_LOCK_TIMEOUT_MS = 2_000L
    }
}
