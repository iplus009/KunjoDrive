package com.novo.drive.core.files

import com.novo.drive.core.common.SafeLog
import com.novo.drive.core.crypto.CryptoKeys
import com.novo.drive.core.crypto.KeyUnavailableException
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.dispatchers.DispatcherProvider
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramDownloadEvent
import com.novo.drive.core.transfer.PartDownloadEvent
import com.novo.drive.core.transfer.PartDownloader
import com.novo.drive.data.local.dao.FilePartDao
import com.novo.drive.domain.model.DriveFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

sealed interface SharePrepareEvent {
    data class Progress(
        val fileIndex: Int,
        val totalFiles: Int,
        val fileName: String,
        val fileBytesTransferred: Long,
        val fileBytesTotal: Long
    ) : SharePrepareEvent

    data class Completed(
        val paths: List<String>,
        val mimeType: String,
        val skippedCount: Int = 0
    ) : SharePrepareEvent

    data class Failed(
        val reason: ShareFailureReason
    ) : SharePrepareEvent
}

enum class ShareFailureReason {
    NO_FILES_AVAILABLE,
    KEY_UNAVAILABLE,
    DOWNLOAD_FAILED,
    DECRYPT_FAILED
}

/**
 * Prepares local or cloud-only [DriveFile]s for native sharing or desktop reveal.
 * Cloud-only files (single-part or multi-part, plaintext or encrypted) are downloaded and
 * decrypted into `cacheDir/share/share_<token>/<name>` with progress reporting and immediate
 * cancellation cleanup.
 */
class ShareFilePreparer(
    private val storagePaths: AppStoragePaths,
    private val telegramClient: TelegramClient,
    private val partDownloader: PartDownloader,
    private val filePartDao: FilePartDao,
    private val streamCrypto: StreamCrypto,
    private val wrappedKeyRepository: WrappedKeyRepository,
    private val dispatchers: DispatcherProvider
) {

    fun prepare(files: List<DriveFile>): Flow<SharePrepareEvent> = flow {
        if (files.isEmpty()) {
            emit(SharePrepareEvent.Failed(ShareFailureReason.NO_FILES_AVAILABLE))
            return@flow
        }

        ShareTempCleanup.cleanupStaleShareFiles(storagePaths.cacheDir)

        val resolvedPaths = mutableListOf<String>()
        val resolvedMimeTypes = mutableListOf<String>()
        val stagedDirs = mutableListOf<File>()
        var skippedCount = 0

        try {
            for ((index, file) in files.withIndex()) {
                currentCoroutineContext().ensureActive()
                val existingLocal = file.localPath?.takeIf { path ->
                    path.startsWith("content://") || File(path).isFile
                }
                if (existingLocal != null) {
                    resolvedPaths += existingLocal
                    resolvedMimeTypes += file.mimeType
                    continue
                }

                if (!file.hasRemoteCopy) {
                    skippedCount++
                    continue
                }

                when (
                    val staged = stageRemoteFile(file) { transferred, total ->
                        emit(
                            SharePrepareEvent.Progress(
                                fileIndex = index,
                                totalFiles = files.size,
                                fileName = file.name,
                                fileBytesTransferred = transferred,
                                fileBytesTotal = total
                            )
                        )
                    }
                ) {
                    is StageResult.Success -> {
                        stagedDirs += staged.itemDir
                        resolvedPaths += staged.file.absolutePath
                        resolvedMimeTypes += file.mimeType
                    }

                    is StageResult.Error -> {
                        cleanStagedDirs(stagedDirs)
                        emit(SharePrepareEvent.Failed(staged.reason))
                        return@flow
                    }
                }
            }
        } catch (e: CancellationException) {
            cleanStagedDirs(stagedDirs)
            throw e
        }

        if (resolvedPaths.isEmpty()) {
            emit(SharePrepareEvent.Failed(ShareFailureReason.NO_FILES_AVAILABLE))
        } else {
            val mimeType = resolvedMimeTypes.distinct().singleOrNull() ?: "*/*"
            emit(SharePrepareEvent.Completed(resolvedPaths, mimeType, skippedCount))
        }
    }.flowOn(dispatchers.io)

    private suspend fun stageRemoteFile(
        file: DriveFile,
        onProgress: suspend (transferred: Long, total: Long) -> Unit
    ): StageResult {
        val key = if (file.isEncrypted) {
            wrappedKeyRepository.get(CryptoKeys.CONTENT)
                ?: return StageResult.Error(ShareFailureReason.KEY_UNAVAILABLE)
        } else {
            null
        }

        val shareRoot = ShareTempCleanup.shareDir(storagePaths.cacheDir).apply { mkdirs() }
        val token = UUID.randomUUID().toString()
        val itemDir = File(shareRoot, "${ShareTempCleanup.SHARE_PREFIX}$token").apply { mkdirs() }
        val safeName = FileNameUtils.sanitize(file.name)
        val partFile = File(itemDir, "${ShareTempCleanup.SHARE_PREFIX}${token}_$safeName.part")
        val finalFile = File(itemDir, safeName)

        var usedMultiPart = false
        try {
            val partCount = filePartDao.countOf(file.id)
            onProgress(0L, file.sizeBytes.coerceAtLeast(0L))

            if (partCount > 1) {
                usedMultiPart = true
                var assembledPath: String? = null
                partDownloader.download(file.id, file.isEncrypted).collect { event ->
                    currentCoroutineContext().ensureActive()
                    when (event) {
                        is PartDownloadEvent.Progress -> onProgress(
                            event.transferredBytes,
                            file.sizeBytes.coerceAtLeast(event.transferredBytes)
                        )

                        is PartDownloadEvent.Joining -> onProgress(
                            file.sizeBytes.coerceAtLeast(0L),
                            file.sizeBytes.coerceAtLeast(0L)
                        )

                        is PartDownloadEvent.Completed -> assembledPath = event.localPath
                    }
                }
                val assembled = assembledPath?.let(::File)?.takeIf { it.isFile }
                if (assembled == null) {
                    itemDir.deleteRecursively()
                    return StageResult.Error(ShareFailureReason.DOWNLOAD_FAILED)
                }
                if (!assembled.renameTo(finalFile)) {
                    assembled.inputStream().buffered().use { input ->
                        partFile.outputStream().buffered().use { output -> input.copyTo(output) }
                    }
                    moveOrCopy(partFile, finalFile)
                }
                return StageResult.Success(itemDir, finalFile)
            }

            val remoteFileId = file.remoteFileId
            if (remoteFileId.isNullOrBlank()) {
                itemDir.deleteRecursively()
                return StageResult.Error(ShareFailureReason.DOWNLOAD_FAILED)
            }

            var tdlibPath: String? = null
            telegramClient.downloadDocument(remoteFileId).collect { event ->
                currentCoroutineContext().ensureActive()
                when (event) {
                    is TelegramDownloadEvent.Progress -> onProgress(
                        event.transferredBytes,
                        event.totalBytes.coerceAtLeast(file.sizeBytes)
                    )

                    is TelegramDownloadEvent.Completed -> tdlibPath = event.localPath
                }
            }
            val source = tdlibPath?.let(::File)?.takeIf { it.isFile }
            if (source == null) {
                itemDir.deleteRecursively()
                return StageResult.Error(ShareFailureReason.DOWNLOAD_FAILED)
            }

            val copied = runCatching {
                source.inputStream().buffered().use { input ->
                    partFile.outputStream().buffered().use { output ->
                        if (key != null) {
                            streamCrypto.decryptStream(key, input, output)
                        } else {
                            input.copyTo(output)
                        }
                    }
                }
                moveOrCopy(partFile, finalFile)
            }.onFailure { err ->
                SafeLog.w(TAG, "Failed staging share file ${file.id}", err)
            }.isSuccess

            if (!copied) {
                itemDir.deleteRecursively()
                return StageResult.Error(
                    if (key != null) ShareFailureReason.DECRYPT_FAILED else ShareFailureReason.DOWNLOAD_FAILED
                )
            }
            return StageResult.Success(itemDir, finalFile)
        } catch (e: CancellationException) {
            itemDir.deleteRecursively()
            throw e
        } catch (_: KeyUnavailableException) {
            itemDir.deleteRecursively()
            return StageResult.Error(ShareFailureReason.KEY_UNAVAILABLE)
        } catch (e: Exception) {
            SafeLog.w(TAG, "Share preparation failed for ${file.id}", e)
            itemDir.deleteRecursively()
            return StageResult.Error(ShareFailureReason.DOWNLOAD_FAILED)
        } finally {
            if (usedMultiPart) {
                withContext(NonCancellable) {
                    runCatching { partDownloader.discardAssembly(file.id) }
                }
            }
        }
    }

    private fun moveOrCopy(from: File, to: File) {
        if (from.renameTo(to)) return
        from.inputStream().buffered().use { input ->
            to.outputStream().buffered().use { output -> input.copyTo(output) }
        }
        from.delete()
    }

    private fun cleanStagedDirs(dirs: List<File>) {
        dirs.forEach { dir -> runCatching { dir.deleteRecursively() } }
    }

    private sealed interface StageResult {
        data class Success(val itemDir: File, val file: File) : StageResult
        data class Error(val reason: ShareFailureReason) : StageResult
    }

    private companion object {
        const val TAG = "ShareFilePreparer"
    }
}
