package com.novo.drive.desktop.media

import com.novo.drive.core.common.SafeLog
import com.novo.drive.core.media.MediaByteSource
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock

/**
 * Players probe with parallel connections, so one source is shared and reads serialized; separate
 * sources would fight over TDLib's single ranged download.
 */
class MediaStreamServer {

    private val secureRandom = SecureRandom()
    private var server: HttpServer? = null
    private var executor: ExecutorService? = null
    private var active: ActiveStream? = null

    fun serve(fileName: String, fileMimeType: String, factory: () -> MediaByteSource): String {
        val previous: ActiveStream?
        val url: String
        synchronized(this) {
            val running = server ?: HttpServer.create(InetSocketAddress(LOOPBACK, 0), 0).also {
                val pool = Executors.newCachedThreadPool { task ->
                    Thread(task, "media-stream").apply { isDaemon = true }
                }
                it.createContext(CONTEXT) { exchange -> handle(exchange) }
                it.executor = pool
                it.start()
                executor = pool
                server = it
            }
            previous = active
            val token = ByteArray(16).also { secureRandom.nextBytes(it) }.joinToString("") { "%02x".format(it) }
            val encodedName = URLEncoder.encode(fileName, StandardCharsets.UTF_8)
                .replace("+", "%20")
            url = "http://$LOOPBACK:${running.address.port}$CONTEXT/$token/$encodedName"
            active = ActiveStream(factory(), fileMimeType.ifBlank { FALLBACK_MIME }, token, url)
            SafeLog.d(TAG, "serving $fileName on port ${running.address.port}")
        }
        previous?.shutdown()
        return url
    }

    /**
     * Releases only if [url] is still the active stream, preventing an exiting preview pane from
     * tearing down a newly started stream during AnimatedContent transitions.
     */
    fun release(url: String) {
        val toShutdown: ActiveStream?
        synchronized(this) {
            if (active?.url != url) return
            toShutdown = active
            active = null
            stopServerLocked()
        }
        toShutdown?.shutdown()
    }

    fun stop() {
        val toShutdown: ActiveStream?
        synchronized(this) {
            toShutdown = active
            active = null
            stopServerLocked()
        }
        toShutdown?.shutdown()
    }

    private fun stopServerLocked() {
        server?.stop(0)
        server = null
        executor?.shutdownNow()
        executor = null
    }

    private fun handle(exchange: HttpExchange) {
        val stream = synchronized(this) { active }
        if (stream == null || stream.closed) {
            exchange.sendResponseHeaders(404, -1)
            exchange.close()
            return
        }
        val rawPath = exchange.requestURI?.rawPath.orEmpty()
        val afterPrefix = rawPath.removePrefix("$CONTEXT/")
        val requestToken = afterPrefix.substringBefore('/', "")
        if (rawPath == afterPrefix || requestToken.isEmpty() ||
            !MessageDigest.isEqual(
                requestToken.toByteArray(StandardCharsets.UTF_8),
                stream.token.toByteArray(StandardCharsets.UTF_8)
            )
        ) {
            exchange.sendResponseHeaders(403, -1)
            exchange.close()
            return
        }
        runCatching { respond(exchange, stream) }
            .onFailure {
                SafeLog.d(TAG, "stream connection ended: ${it::class.simpleName} ${it.message}")
            }
        exchange.close()
    }

    private fun respond(exchange: HttpExchange, stream: ActiveStream) {
        val size = lockedRead(stream) { stream.source.size() }
        val rangeHeader = exchange.requestHeaders.getFirst("Range")
        if (size <= 0L) {
            if (!rangeHeader.isNullOrBlank()) {
                exchange.responseHeaders.add("Content-Range", "bytes */0")
                exchange.sendResponseHeaders(416, -1)
                return
            }
            exchange.responseHeaders.add("Content-Type", stream.mimeType)
            exchange.responseHeaders.add("Accept-Ranges", "bytes")
            exchange.sendResponseHeaders(200, -1)
            return
        }
        val range = parseRange(rangeHeader, size)
        if (!rangeHeader.isNullOrBlank() && range == null) {
            exchange.responseHeaders.add("Content-Range", "bytes */$size")
            exchange.sendResponseHeaders(416, -1)
            return
        }
        val start = range?.first ?: 0L
        val end = range?.second ?: (size - 1)
        val length = end - start + 1

        exchange.responseHeaders.add("Content-Type", stream.mimeType)
        exchange.responseHeaders.add("Accept-Ranges", "bytes")
        if (range != null) {
            exchange.responseHeaders.add("Content-Range", "bytes $start-$end/$size")
        }
        if (exchange.requestMethod.equals("HEAD", ignoreCase = true)) {
            exchange.sendResponseHeaders(if (range != null) 206 else 200, -1)
            return
        }
        exchange.sendResponseHeaders(if (range != null) 206 else 200, length)

        exchange.responseBody.use { output ->
            var position = start
            while (position <= end && !stream.closed) {
                val toRead = minOf(CHUNK.toLong(), end - position + 1).toInt()
                val data = lockedRead(stream) { stream.source.read(position, toRead) }
                if (data.isEmpty()) break
                output.write(data)
                position += data.size
            }
            output.flush()
        }
    }

    private fun <T> lockedRead(stream: ActiveStream, block: suspend () -> T): T =
        runBlocking {
            stream.scope.async {
                stream.readLock.withLock {
                    if (stream.closed) throw CancellationException("Stream closed")
                    block()
                }
            }.await()
        }

    internal fun parseRange(header: String?, size: Long): Pair<Long, Long>? {
        if (size <= 0L) return null
        val value = header?.trim()?.takeIf { it.startsWith(PREFIX) } ?: return null
        val spec = value.removePrefix(PREFIX).split(",").first().trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startText = spec.take(dash)
        val endText = spec.substring(dash + 1)
        return when {
            startText.isEmpty() -> {
                val suffix = endText.toLongOrNull() ?: return null
                if (suffix <= 0L) return null
                (size - suffix).coerceAtLeast(0L) to (size - 1L)
            }

            else -> {
                val start = startText.toLongOrNull() ?: return null
                if (start < 0L || start >= size) return null
                val end = if (endText.isEmpty()) {
                    size - 1L
                } else {
                    val parsedEnd = endText.toLongOrNull() ?: return null
                    if (parsedEnd < start) return null
                    parsedEnd.coerceAtMost(size - 1L)
                }
                start to end
            }
        }
    }

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val CONTEXT = "/stream"
        const val PREFIX = "bytes="
        const val CHUNK = 256 * 1024
        const val FALLBACK_MIME = "application/octet-stream"
        const val TAG = "MediaStreamServer"
    }
}
