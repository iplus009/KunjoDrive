package com.novo.drive.core.transfer

import com.novo.drive.core.common.SafeLog
import com.novo.drive.core.crypto.CryptoKeys
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.dispatchers.DispatcherProvider
import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.core.files.Hashing
import com.novo.drive.core.media.ThumbnailStore
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramException
import com.novo.drive.core.telegram.TelegramUploadEvent
import com.novo.drive.data.local.dao.FilePartDao
import com.novo.drive.data.local.entity.FileEntity
import com.novo.drive.data.local.entity.FilePartEntity
import com.novo.drive.data.remote.telegram.ManifestCodec
import com.novo.drive.data.remote.telegram.RemoteFileManifest
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.Channels
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * IDM/Aria2-style multi-connection concurrent part uploader.
 * Uploads parts in parallel (up to MAX_PARALLEL_UPLOADS) using direct RandomAccessFile channel
 * positioning for zero-copy DMA I/O without sequential disk read penalties.
 */
class PartUploader(
    private val storagePaths: AppStoragePaths,
    private val telegramClient: TelegramClient,
    private val filePartDao: FilePartDao,
    private val manifestCodec: ManifestCodec,
    private val streamCrypto: StreamCrypto,
    private val wrappedKeyRepository: WrappedKeyRepository,
    private val thumbnailStore: ThumbnailStore,
    private val dispatchers: DispatcherProvider,
    private val apkIconUploader: ApkIconUploader,
    private val partStallTimeoutMs: Long = PART_STALL_TIMEOUT_MS
) {

    fun upload(
        entity: FileEntity,
        source: File,
        chatId: Long,
        manifest: RemoteFileManifest,
        encrypt: Boolean,
        thumbnailPath: String? = null
    ): Flow<PartUploadEvent> = channelFlow {
        val totalSize = source.length()
        val partCount = FileParts.countFor(totalSize)
        val done = filePartDao.partsOf(entity.id)
            .filter { it.messageId != null }
            .associateBy { it.partIndex }
            .toMutableMap()

        val doneLock = Mutex()

        // Track per-part progress concurrently across parallel streams
        val progressMap = ConcurrentHashMap<Int, Long>()
        for (i in 0 until partCount) {
            if (done.containsKey(i)) {
                progressMap[i] = FileParts.sizeOf(i, totalSize)
            } else {
                progressMap[i] = 0L
            }
        }

        fun sendAggregateProgress() {
            val totalTransferred = progressMap.values.sum()
            trySend(PartUploadEvent.Progress(totalTransferred))
        }

        sendAggregateProgress()

        val remainingIndices = (0 until partCount).filter { !done.containsKey(it) }
        var resolvedHash: String? = manifest.contentHash

        if (remainingIndices.isNotEmpty() || resolvedHash == null) {
            val concurrencyLimit = if (remainingIndices.size <= 1) 1 else MAX_PARALLEL_UPLOADS
            val semaphore = Semaphore(concurrencyLimit)

            coroutineScope {
                val hashJob = if (resolvedHash == null) {
                    async(dispatchers.io) { Hashing.sha256(source) }
                } else {
                    null
                }
                val jobs = remainingIndices.mapIndexed { workerIdx, index ->
                    async(dispatchers.io) {
                        // Stagger connection startup by 250ms to prevent Telegram FLOOD_WAIT bursts
                        if (workerIdx > 0) {
                            delay((workerIdx * STAGGER_INTERVAL_MS).coerceAtMost(MAX_STAGGER_DELAY_MS))
                        }

                        semaphore.withPermit {
                            globalUploadSemaphore.withPermit {
                                val plainOffset = FileParts.offsetOf(index)
                                val plainSize = FileParts.sizeOf(index, totalSize)
                                val scratch = File(scratchDir(), "${entity.id}.${index}.part")

                                try {
                                    if (encrypt) trySend(PartUploadEvent.Sealing(index))
                                    writePart(source, plainOffset, plainSize, scratch, encrypt)
                                    if (encrypt) trySend(PartUploadEvent.PartDone(index, partCount))

                                    val partManifest = manifest.copy(
                                        version = RemoteFileManifest.PART_VERSION,
                                        partCount = partCount,
                                        partIndex = index,
                                        partOffset = plainOffset,
                                        partSize = plainSize,
                                        iconFileId = if (index == 0) manifest.iconFileId else null
                                    )
                                    val partName = if (encrypt) {
                                        FileParts.nameFor(entity.id, index)
                                    } else {
                                        FileParts.nameFor(entity.name, index)
                                    }

                                    val partCaption = manifestCodec.encode(partManifest, encrypt)
                                    var stored: FilePartEntity? = null
                                    var partAttempt = 0
                                    while (true) {
                                        try {
                                            stored = null
                                            telegramClient.uploadDocument(
                                                chatId = chatId,
                                                localPath = scratch.absolutePath,
                                                fileName = partName,
                                                mimeType = if (encrypt) OCTET_STREAM else entity.mimeType,
                                                caption = partCaption,
                                                thumbnailPath = if (index == 0) thumbnailPath else null
                                            ).collectWithIdleTimeout(
                                                idleTimeoutMs = partStallTimeoutMs,
                                                onTimeout = {
                                                    TelegramException(
                                                        STALL_CODE,
                                                        "Part ${index + 1} upload stalled"
                                                    )
                                                }
                                            ) { event ->
                                                when (event) {
                                                    is TelegramUploadEvent.Started -> Unit
                                                    is TelegramUploadEvent.Progress -> {
                                                        progressMap[index] =
                                                            event.transferredBytes.coerceAtMost(plainSize)
                                                        sendAggregateProgress()
                                                    }

                                                    is TelegramUploadEvent.Completed -> {
                                                        val document = event.document
                                                        stored = FilePartEntity(
                                                            fileId = entity.id,
                                                            partIndex = index,
                                                            chatId = document.chatId,
                                                            messageId = document.messageId,
                                                            remoteFileId = document.remoteFileId,
                                                            remoteUniqueId = document.uniqueFileId,
                                                            plainOffset = plainOffset,
                                                            plainSize = plainSize,
                                                            storedSize = scratch.length(),
                                                            uploadedAt = System.currentTimeMillis()
                                                        )
                                                    }
                                                }
                                            }
                                            break
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Throwable) {
                                            val retryDelayMs = transientRetryDelayMs(e, partAttempt)
                                            if (retryDelayMs == null || partAttempt >= MAX_PART_RETRIES) {
                                                throw e
                                            }
                                            partAttempt++
                                            SafeLog.w(
                                                TAG,
                                                "Part ${index + 1}/$partCount transient error (attempt $partAttempt/$MAX_PART_RETRIES), retrying in ${retryDelayMs}ms",
                                                e
                                            )
                                            progressMap[index] = 0L
                                            sendAggregateProgress()
                                            delay(retryDelayMs.milliseconds)
                                        }
                                    }

                                    val part = stored ?: error("Part ${index + 1} did not finish")
                                    doneLock.withLock {
                                        filePartDao.upsert(part)
                                        done[index] = part
                                    }
                                    progressMap[index] = plainSize
                                    sendAggregateProgress()
                                    trySend(PartUploadEvent.PartDone(index, partCount))
                                } finally {
                                    withContext(NonCancellable + dispatchers.io) { scratch.delete() }
                                }
                            }
                        }
                    }
                }
                jobs.awaitAll()
                if (hashJob != null) {
                    resolvedHash = hashJob.await()
                }
            }
        }

        val completedParts = done.values.sortedBy { it.partIndex }
        send(PartUploadEvent.Completed(completedParts, resolvedHash))
    }

    suspend fun discardParts(fileId: String) {
        val parts = filePartDao.partsOf(fileId)
        for ((chatId, group) in parts.groupBy { it.chatId }) {
            if (chatId == null) continue
            val messageIds = group.mapNotNull { it.messageId }
            if (messageIds.isEmpty()) continue
            runCatching { telegramClient.deleteMessages(chatId, messageIds) }
                .onFailure { SafeLog.w(TAG, "Could not drop ${messageIds.size} orphan parts", it) }
        }
        filePartDao.deleteFor(listOf(fileId))
        // Sweep any residual scratch files on cancellation
        withContext(NonCancellable + dispatchers.io) {
            scratchDir().listFiles { _, name -> name.startsWith("$fileId.") }?.forEach { it.delete() }
        }
    }

    /**
     * Uses RandomAccessFile and FileChannel direct seek for O(1) instantaneous offset seeking.
     * Replaces previous O(N) sequential skipping that caused catastrophic I/O bottlenecks.
     */
    private fun writePart(
        source: File,
        plainOffset: Long,
        plainSize: Long,
        target: File,
        encrypt: Boolean
    ) {
        target.parentFile?.mkdirs()
        RandomAccessFile(source, "r").use { raf ->
            val channel = raf.channel
            channel.position(plainOffset)
            val inStream = Channels.newInputStream(channel)
            val ranged = RangeInputStream(inStream, plainSize)
            target.outputStream().buffered().use { output ->
                if (encrypt) {
                    val key = wrappedKeyRepository.getOrCreate(CryptoKeys.CONTENT)
                    streamCrypto.encryptStream(key, ranged, output)
                } else {
                    ranged.copyTo(output)
                }
            }
        }
    }

    private fun scratchDir(): File = File(storagePaths.cacheDir, SCRATCH_DIR).apply { mkdirs() }

    private suspend fun <T> Flow<T>.collectWithIdleTimeout(
        idleTimeoutMs: Long,
        onTimeout: () -> Throwable,
        onEach: suspend (T) -> Unit
    ) = coroutineScope {
        val relay = Channel<T>(Channel.BUFFERED)
        val collectorJob = launch {
            try {
                collect { relay.send(it) }
                relay.close()
            } catch (e: Throwable) {
                relay.close(e)
            }
        }
        try {
            while (true) {
                val received = withTimeoutOrNull(idleTimeoutMs.milliseconds) {
                    relay.receiveCatching()
                } ?: throw onTimeout()
                received.exceptionOrNull()?.let { throw it }
                if (received.isClosed) break
                onEach(received.getOrThrow())
            }
        } finally {
            collectorJob.cancel()
        }
    }

    private fun transientRetryDelayMs(error: Throwable, attempt: Int): Long? = when (error) {
        is TelegramException -> when {
            error.isRateLimit -> {
                val waitSec = error.retryAfterSeconds ?: DEFAULT_RATE_LIMIT_WAIT_SECONDS
                if (waitSec > MAX_IN_PLACE_RETRY_AFTER_SECONDS) null
                else waitSec.coerceAtLeast(1) * 1_000L
            }

            error.code == STALL_CODE || error.isNetworkFailure || error.code in TRANSIENT_HTTP_CODES -> {
                (RETRY_BASE_DELAY_MS shl attempt.coerceAtMost(4)).coerceAtMost(MAX_RETRY_DELAY_MS)
            }

            else -> null
        }

        is IOException -> (RETRY_BASE_DELAY_MS shl attempt.coerceAtMost(4)).coerceAtMost(MAX_RETRY_DELAY_MS)
        else -> null
    }

    companion object {
        private const val TAG = "PartUploader"
        private const val SCRATCH_DIR = "parts"
        private const val OCTET_STREAM = "application/octet-stream"
        internal const val MAX_PARALLEL_UPLOADS = 4
        internal const val MAX_GLOBAL_PART_UPLOADS = 6
        private val globalUploadSemaphore = Semaphore(MAX_GLOBAL_PART_UPLOADS)
        private const val STAGGER_INTERVAL_MS = 120L
        private const val MAX_STAGGER_DELAY_MS = 1_000L
        private const val PART_STALL_TIMEOUT_MS = 120_000L
        private const val STALL_CODE = 408
        private const val MAX_PART_RETRIES = 3
        private const val RETRY_BASE_DELAY_MS = 2_000L
        private const val MAX_RETRY_DELAY_MS = 16_000L
        private const val DEFAULT_RATE_LIMIT_WAIT_SECONDS = 5
        private const val MAX_IN_PLACE_RETRY_AFTER_SECONDS = 30
        private val TRANSIENT_HTTP_CODES = setOf(502, 503, 504)
    }
}
