package com.novo.drive.core.media

import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramFileInfo
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A seek fetches only the part holding the position, and the next part starts buffering before the
 * current one ends.
 */
class PartedMediaByteSource(
    private val telegramClient: TelegramClient,
    private val streamCrypto: StreamCrypto,
    private val parts: List<MediaPart>,
    private val encrypted: Boolean,
    private val contentKey: ByteArray?
) : MediaByteSource {

    private var open: OpenPart? = null
    private var preloaded: Int = -1
    private var preloadedFileId: Int = 0
    private var frameIndex: Int = -1
    private var frame: ByteArray? = null

    private val totalSize: Long = parts.sumOf { it.plainSize }

    override suspend fun size(): Long = totalSize

    override suspend fun read(position: Long, count: Int): ByteArray {
        val part = parts.firstOrNull {
            position < it.plainOffset + it.plainSize && position >= it.plainOffset
        } ?: return ByteArray(0)
        val within = position - part.plainOffset
        val available = part.plainSize - within
        val toRead = minOf(count.toLong(), available).toInt()
        if (toRead <= 0) return ByteArray(0)

        val active = openPart(part)
        preloadNext(part, within)
        return if (encrypted) {
            readEncrypted(active, within, toRead)
        } else {
            readPlain(active, within, toRead)
        }
    }

    private suspend fun readPlain(active: OpenPart, within: Long, count: Int): ByteArray {
        readDownloaded(active.fileId, within, count.toLong())?.let { return it }
        awaitAvailable(active.fileId, within, count.toLong())
        return telegramClient.readFilePart(active.fileId, within, count.toLong())
    }

    private suspend fun readDownloaded(
        fileId: Int,
        position: Long,
        count: Long
    ): ByteArray? = runCatching {
        telegramClient.readFilePart(fileId, position, count).takeIf { it.isNotEmpty() }
    }.getOrNull()

    private suspend fun readDownloadedExact(
        fileId: Int,
        position: Long,
        count: Long
    ): ByteArray? = runCatching {
        telegramClient.readFilePart(fileId, position, count).takeIf { it.size.toLong() == count }
    }.getOrNull()

    private suspend fun readExact(
        fileId: Int,
        position: Long,
        count: Long
    ): ByteArray {
        readDownloadedExact(fileId, position, count)?.let { return it }
        awaitAvailable(fileId, position, count)
        val first = telegramClient.readFilePart(fileId, position, count)
        if (first.size.toLong() == count) return first
        val out = java.io.ByteArrayOutputStream(count.toInt())
        out.write(first)
        var cursor = position + first.size
        var remaining = count - first.size
        while (remaining > 0L) {
            awaitAvailable(fileId, cursor, remaining)
            val chunk = telegramClient.readFilePart(fileId, cursor, remaining)
            if (chunk.isEmpty()) break
            out.write(chunk)
            cursor += chunk.size
            remaining -= chunk.size
        }
        return out.toByteArray()
    }

    private suspend fun readEncrypted(active: OpenPart, within: Long, count: Int): ByteArray {
        val key = contentKey ?: throw IOException("Encryption key missing")
        val salt = active.salt ?: throw IOException("Encrypted part has no header")
        val wanted = streamCrypto.frameIndexOf(within)

        if (wanted != frameIndex) {
            val start = streamCrypto.frameStart(wanted)
            if (start >= active.storedSize) return ByteArray(0)
            val span = minOf(
                streamCrypto.frameStoredSize(StreamCrypto.CHUNK_SIZE).toLong(),
                active.storedSize - start
            )
            val sealed = readExact(active.fileId, start, span)
            frame = streamCrypto.decryptFrame(key, salt, wanted, sealed)
            frameIndex = wanted
        }

        val plain = frame ?: return ByteArray(0)
        val insideFrame = (within % StreamCrypto.CHUNK_SIZE).toInt()
        if (insideFrame >= plain.size) return ByteArray(0)
        val take = minOf(count, plain.size - insideFrame)
        return plain.copyOfRange(insideFrame, insideFrame + take)
    }

    private suspend fun openPart(part: MediaPart): OpenPart {
        val index = parts.indexOf(part)
        open?.takeIf { it.index == index }?.let { return it }

        val remoteFileId = part.remoteFileId
        val info = telegramClient.resolveFile(remoteFileId)
        if (preloadedFileId == info.fileId) {
            preloadedFileId = 0
        }
        val salt = if (encrypted) {
            if (!info.isDownloadingCompleted) {
                telegramClient.requestFileRange(info.fileId, 0, 0)
            }
            val headerSize = streamCrypto.headerSize().toLong()
            streamCrypto.saltOf(readExact(info.fileId, 0, headerSize))
        } else {
            null
        }

        open?.let { previous ->
            runCatching { telegramClient.cancelFileDownload(previous.fileId) }
        }
        frameIndex = -1
        frame = null
        return OpenPart(part, index, info.fileId, info.sizeBytes, salt).also { open = it }
    }

    private suspend fun preloadNext(part: MediaPart, within: Long) {
        val nextIndex = parts.indexOf(part) + 1
        val next = parts.getOrNull(nextIndex) ?: return
        if (preloaded == nextIndex) return
        if (part.plainSize - within > PRELOAD_MARGIN) return

        val remoteFileId = next.remoteFileId
        runCatching {
            val info = telegramClient.resolveFile(remoteFileId)
            val oldPreloaded = preloadedFileId
            if (oldPreloaded != 0 && oldPreloaded != info.fileId && oldPreloaded != open?.fileId) {
                runCatching { telegramClient.cancelFileDownload(oldPreloaded) }
            }
            if (!info.isDownloadingCompleted) {
                telegramClient.requestFileRange(info.fileId, 0, 0)
            }
            preloadedFileId = info.fileId
            preloaded = nextIndex
        }
    }

    private suspend fun awaitAvailable(fileId: Int, readPosition: Long, count: Long) {
        val info = telegramClient.getFileInfo(fileId)
        if (covers(info, readPosition, count)) return

        val downloading = info.isDownloadingCompleted || info.isDownloadingActive
        if (!downloading ||
            readPosition < info.downloadOffset ||
            readPosition > info.downloadOffset + info.downloadedPrefixSize
        ) {
            telegramClient.requestFileRange(fileId, readPosition, 0)
        }
        withTimeout(BUFFER_TIMEOUT_MS.milliseconds) {
            while (!covers(telegramClient.getFileInfo(fileId), readPosition, count)) {
                withTimeoutOrNull(RECHECK_INTERVAL_MS.milliseconds) {
                    telegramClient.fileUpdates(fileId).first { covers(it, readPosition, count) }
                }
            }
        }
    }

    private fun covers(info: TelegramFileInfo, readPosition: Long, count: Long): Boolean {
        if (info.isDownloadingCompleted) return true
        val start = info.downloadOffset
        val end = start + info.downloadedPrefixSize
        return readPosition >= start && readPosition + count <= end
    }

    override fun close() {
        val openFileId = open?.fileId ?: 0
        open?.let { active ->
            runCatching { runBlocking { telegramClient.cancelFileDownload(active.fileId) } }
        }
        val extraPreloaded = preloadedFileId
        if (extraPreloaded != 0 && extraPreloaded != openFileId) {
            runCatching { runBlocking { telegramClient.cancelFileDownload(extraPreloaded) } }
        }
        open = null
        frame = null
        frameIndex = -1
        preloaded = -1
        preloadedFileId = 0
    }

    private companion object {
        const val BUFFER_TIMEOUT_MS = 30_000L
        const val RECHECK_INTERVAL_MS = 40L
        const val PRELOAD_MARGIN = 24L * 1024 * 1024
    }
}
