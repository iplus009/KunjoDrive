package com.novo.drive.core.files

import com.novo.drive.core.common.SafeLog
import com.novo.drive.core.dispatchers.DispatcherProvider
import com.novo.drive.domain.model.DriveFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.UUID

sealed interface ShareLinkUploadEvent {
    data class Preparing(val bytesTransferred: Long, val bytesTotal: Long) : ShareLinkUploadEvent
    data class Uploading(val bytesTransferred: Long, val bytesTotal: Long) : ShareLinkUploadEvent
    data class Completed(
        val webLink: String,
        val directUrl: String,
        val expiryLabel: String
    ) : ShareLinkUploadEvent

    data class Failed(val message: String) : ShareLinkUploadEvent
}

sealed interface ShareLinkDownloadEvent {
    data class Progress(val bytesTransferred: Long, val bytesTotal: Long) : ShareLinkDownloadEvent
    data class Completed(val savedPath: String, val fileName: String) : ShareLinkDownloadEvent
    data class Failed(val message: String) : ShareLinkDownloadEvent
}

class ShareLinkService(
    private val shareFilePreparer: ShareFilePreparer,
    private val downloadWriter: DownloadWriter,
    private val storagePaths: AppStoragePaths,
    private val dispatchers: DispatcherProvider,
    private val fileImporter: FileImporter? = null
) {

    internal var litterboxEndpoint: String = LITTERBOX_ENDPOINT
    internal var catboxEndpoint: String = CATBOX_ENDPOINT
    internal var urlValidator: (String) -> Boolean = ShareLinkCodec::isAllowedDirectUrl

    fun createShareLink(
        file: DriveFile,
        expiry: ShareLinkExpiry = ShareLinkExpiry.THREE_DAYS
    ): Flow<ShareLinkUploadEvent> = flow {
        if (file.sizeBytes > MAX_UPLOAD_BYTES) {
            emit(ShareLinkUploadEvent.Failed("File exceeds the 1 GB share link limit."))
            return@flow
        }

        var stagedFileToClean: File? = null
        var importedForUpload: ImportedFile? = null

        try {
            currentCoroutineContext().ensureActive()
            emit(ShareLinkUploadEvent.Preparing(0L, file.sizeBytes.coerceAtLeast(0L)))

            val preparedResult = prepareLocalPath(file) { transferred, total ->
                emit(ShareLinkUploadEvent.Preparing(transferred, total))
            }
            val preparedPath = when (preparedResult) {
                is PrepareOutcome.Ready -> preparedResult.path
                is PrepareOutcome.Error -> {
                    emit(ShareLinkUploadEvent.Failed(preparedResult.message))
                    return@flow
                }
            }

            val uploadFile: File = if (preparedPath.startsWith("content://")) {
                val imported = fileImporter?.import(preparedPath)
                val importedFile = imported?.path?.let(::File)?.takeIf { it.isFile && it.canRead() }
                if (imported != null && importedFile != null) {
                    importedForUpload = imported
                    importedFile
                } else if (file.hasRemoteCopy) {
                    when (
                        val fallbackPrepared = prepareLocalPath(file.copy(localPath = null)) { transferred, total ->
                            emit(ShareLinkUploadEvent.Preparing(transferred, total))
                        }
                    ) {
                        is PrepareOutcome.Ready -> {
                            val f = File(fallbackPrepared.path)
                            stagedFileToClean = f
                            f
                        }
                        is PrepareOutcome.Error -> {
                            emit(ShareLinkUploadEvent.Failed(fallbackPrepared.message))
                            return@flow
                        }
                    }
                } else {
                    emit(ShareLinkUploadEvent.Failed("Unable to read selected file for upload."))
                    return@flow
                }
            } else {
                val f = File(preparedPath)
                if (preparedPath != file.localPath) {
                    stagedFileToClean = f
                }
                f
            }

            if (!uploadFile.isFile || !uploadFile.canRead()) {
                emit(ShareLinkUploadEvent.Failed("Prepared file is not readable."))
                return@flow
            }

            val actualSize = uploadFile.length()
            if (actualSize > MAX_UPLOAD_BYTES) {
                emit(ShareLinkUploadEvent.Failed("File exceeds the 1 GB share link limit."))
                return@flow
            }

            val safeDisplayName = ShareLinkCodec.sanitizeFileName(file.name)
            val effectiveMime = file.mimeType.trim().ifEmpty { DEFAULT_MIME_TYPE }

            val litterboxResult = try {
                uploadToLitterbox(
                    file = uploadFile,
                    fileName = safeDisplayName,
                    mimeType = effectiveMime,
                    expiry = expiry
                ) { transferred, total ->
                    emit(ShareLinkUploadEvent.Uploading(transferred, total))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SafeLog.w(TAG, "Litterbox upload failed", e)
                UploadAttemptResult.Failure(e.message ?: "Litterbox upload failed.")
            }

            val finalUpload = when (litterboxResult) {
                is UploadAttemptResult.Success -> litterboxResult
                is UploadAttemptResult.Failure -> {
                    if (actualSize <= CATBOX_MAX_BYTES) {
                        SafeLog.d(TAG, "Falling back to catbox.moe after Litterbox error: ${litterboxResult.message}")
                        try {
                            uploadToCatbox(
                                file = uploadFile,
                                fileName = safeDisplayName,
                                mimeType = effectiveMime
                            ) { transferred, total ->
                                emit(ShareLinkUploadEvent.Uploading(transferred, total))
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            SafeLog.w(TAG, "catbox.moe fallback upload failed", e)
                            UploadAttemptResult.Failure(e.message ?: litterboxResult.message)
                        }
                    } else {
                        litterboxResult
                    }
                }
            }

            when (finalUpload) {
                is UploadAttemptResult.Success -> {
                    val payload = ShareLinkPayload(
                        directUrl = finalUpload.directUrl,
                        fileName = safeDisplayName,
                        mimeType = effectiveMime,
                        sizeBytes = actualSize,
                        expiryLabel = finalUpload.expiryLabel
                    )
                    val webLink = ShareLinkCodec.buildWebLink(payload)
                    emit(
                        ShareLinkUploadEvent.Completed(
                            webLink = webLink,
                            directUrl = finalUpload.directUrl,
                            expiryLabel = finalUpload.expiryLabel
                        )
                    )
                }

                is UploadAttemptResult.Failure -> {
                    emit(ShareLinkUploadEvent.Failed(finalUpload.message))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SafeLog.w(TAG, "Create share link failed", e)
            emit(ShareLinkUploadEvent.Failed(e.message?.takeIf { it.isNotBlank() } ?: "Failed to create share link."))
        } finally {
            importedForUpload?.let { imported ->
                runCatching { fileImporter?.discard(imported) }
            }
            stagedFileToClean?.let { staged ->
                cleanupStagedFileIfInCache(staged)
            }
        }
    }.flowOn(dispatchers.io)

    fun downloadSharedFile(payload: ShareLinkPayload): Flow<ShareLinkDownloadEvent> = flow {
        if (!urlValidator(payload.directUrl)) {
            emit(ShareLinkDownloadEvent.Failed("Invalid or unsupported share link."))
            return@flow
        }

        val safeFileName = ShareLinkCodec.sanitizeFileName(payload.fileName)
        val effectiveMime = payload.mimeType.trim().ifEmpty { DEFAULT_MIME_TYPE }
        val downloadsDir = File(storagePaths.cacheDir, SHARE_DOWNLOADS_DIR).apply { mkdirs() }
        val tempFile = File(downloadsDir, "dl_${UUID.randomUUID()}.part")

        var connection: HttpURLConnection? = null
        try {
            currentCoroutineContext().ensureActive()

            val resolvedConnection = openAllowlistedDownloadConnection(payload.directUrl)
            when (resolvedConnection) {
                is ConnectionResult.Error -> {
                    emit(ShareLinkDownloadEvent.Failed(resolvedConnection.message))
                    return@flow
                }
                is ConnectionResult.Connected -> {
                    connection = resolvedConnection.connection
                }
            }

            val conn = connection
            val statusCode = conn.responseCode
            if (statusCode !in 200..299) {
                val msg = when (statusCode) {
                    HttpURLConnection.HTTP_NOT_FOUND, HttpURLConnection.HTTP_GONE ->
                        "This share link has expired or the file is no longer available."
                    else -> "Download failed (HTTP $statusCode)."
                }
                emit(ShareLinkDownloadEvent.Failed(msg))
                return@flow
            }

            val expectedTotal = conn.contentLengthLong.takeIf { it > 0L }
                ?: payload.sizeBytes.coerceAtLeast(0L)
            emit(ShareLinkDownloadEvent.Progress(0L, expectedTotal))

            var bytesReadTotal = 0L
            var lastEmittedBytes = 0L
            var lastEmitTimeNs = System.nanoTime()

            BufferedInputStream(conn.inputStream, STREAM_BUFFER_SIZE).use { input ->
                BufferedOutputStream(tempFile.outputStream(), STREAM_BUFFER_SIZE).use { output ->
                    val buffer = ByteArray(STREAM_BUFFER_SIZE)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        bytesReadTotal += read

                        val nowNs = System.nanoTime()
                        val shouldEmit =
                            (bytesReadTotal - lastEmittedBytes) >= PROGRESS_MIN_BYTES ||
                                (nowNs - lastEmitTimeNs) >= PROGRESS_MIN_INTERVAL_NS
                        if (shouldEmit) {
                            lastEmittedBytes = bytesReadTotal
                            lastEmitTimeNs = nowNs
                            emit(
                                ShareLinkDownloadEvent.Progress(
                                    bytesTransferred = bytesReadTotal,
                                    bytesTotal = maxOf(expectedTotal, bytesReadTotal)
                                )
                            )
                        }
                    }
                    output.flush()
                }
            }

            currentCoroutineContext().ensureActive()
            emit(
                ShareLinkDownloadEvent.Progress(
                    bytesTransferred = bytesReadTotal,
                    bytesTotal = maxOf(expectedTotal, bytesReadTotal)
                )
            )

            val savedPath = downloadWriter.moveFrom(
                source = tempFile,
                fileName = safeFileName,
                mimeType = effectiveMime,
                folderPath = null
            )
            if (savedPath == null) {
                emit(ShareLinkDownloadEvent.Failed("Could not save downloaded file to Downloads."))
            } else {
                emit(ShareLinkDownloadEvent.Completed(savedPath = savedPath, fileName = safeFileName))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SafeLog.w(TAG, "Share link download failed", e)
            emit(ShareLinkDownloadEvent.Failed(e.message?.takeIf { it.isNotBlank() } ?: "Download failed."))
        } finally {
            runCatching { connection?.disconnect() }
            runCatching {
                if (tempFile.exists()) tempFile.delete()
            }
        }
    }.flowOn(dispatchers.io)

    private suspend fun prepareLocalPath(
        file: DriveFile,
        onProgress: suspend (Long, Long) -> Unit
    ): PrepareOutcome {
        var preparedPath: String? = null
        var failureReason: ShareFailureReason? = null

        shareFilePreparer.prepare(listOf(file)).collect { event ->
            currentCoroutineContext().ensureActive()
            when (event) {
                is SharePrepareEvent.Progress -> onProgress(
                    event.fileBytesTransferred,
                    event.fileBytesTotal
                )
                is SharePrepareEvent.Completed -> preparedPath = event.paths.firstOrNull()
                is SharePrepareEvent.Failed -> failureReason = event.reason
            }
        }

        val path = preparedPath
        if (path != null) return PrepareOutcome.Ready(path)

        val message = when (failureReason) {
            ShareFailureReason.KEY_UNAVAILABLE -> "Encryption key is unavailable to decrypt this file."
            ShareFailureReason.DECRYPT_FAILED -> "Failed to decrypt this file for sharing."
            ShareFailureReason.DOWNLOAD_FAILED -> "Failed to download file from cloud storage."
            ShareFailureReason.NO_FILES_AVAILABLE, null -> "File is not available for sharing."
        }
        return PrepareOutcome.Error(message)
    }

    private suspend fun uploadToLitterbox(
        file: File,
        fileName: String,
        mimeType: String,
        expiry: ShareLinkExpiry,
        onProgress: suspend (Long, Long) -> Unit
    ): UploadAttemptResult {
        val response = postMultipartFile(
            endpointUrl = litterboxEndpoint,
            fields = linkedMapOf(
                "reqtype" to "fileupload",
                "time" to expiry.apiValue
            ),
            fileFieldName = "fileToUpload",
            file = file,
            fileName = fileName,
            mimeType = mimeType,
            onProgress = onProgress
        )

        if (response.statusCode !in 200..299) {
            return UploadAttemptResult.Failure(
                "Upload failed (HTTP ${response.statusCode})."
            )
        }

        val directUrl = response.body.trim()
        if (!urlValidator(directUrl)) {
            return UploadAttemptResult.Failure("Upload host returned an unexpected link.")
        }

        return UploadAttemptResult.Success(
            directUrl = directUrl,
            expiryLabel = expiry.label
        )
    }

    private suspend fun uploadToCatbox(
        file: File,
        fileName: String,
        mimeType: String,
        onProgress: suspend (Long, Long) -> Unit
    ): UploadAttemptResult {
        val response = postMultipartFile(
            endpointUrl = catboxEndpoint,
            fields = linkedMapOf(
                "reqtype" to "fileupload"
            ),
            fileFieldName = "fileToUpload",
            file = file,
            fileName = fileName,
            mimeType = mimeType,
            onProgress = onProgress
        )

        if (response.statusCode !in 200..299) {
            return UploadAttemptResult.Failure(
                "Fallback upload failed (HTTP ${response.statusCode})."
            )
        }

        val directUrl = response.body.trim()
        if (!urlValidator(directUrl)) {
            return UploadAttemptResult.Failure("Fallback upload host returned an unexpected link.")
        }

        return UploadAttemptResult.Success(
            directUrl = directUrl,
            expiryLabel = CATBOX_EXPIRY_LABEL
        )
    }

    private suspend fun postMultipartFile(
        endpointUrl: String,
        fields: Map<String, String>,
        fileFieldName: String,
        file: File,
        fileName: String,
        mimeType: String,
        onProgress: suspend (Long, Long) -> Unit
    ): HttpResponse {
        val boundary = "----KunjoDriveShare${UUID.randomUUID().toString().replace("-", "")}"
        val safeHeaderFileName = sanitizeHeaderFileName(fileName).ifEmpty { "shared_file" }
        val safeMime = sanitizeHeaderMimeType(mimeType).ifEmpty { DEFAULT_MIME_TYPE }

        val preamble = buildString {
            for ((key, value) in fields) {
                append("--").append(boundary).append("\r\n")
                append("Content-Disposition: form-data; name=\"").append(key).append("\"\r\n")
                append("\r\n")
                append(value).append("\r\n")
            }
            append("--").append(boundary).append("\r\n")
            append("Content-Disposition: form-data; name=\"")
                .append(fileFieldName)
                .append("\"; filename=\"")
                .append(safeHeaderFileName)
                .append("\"\r\n")
            append("Content-Type: ").append(safeMime).append("\r\n")
            append("\r\n")
        }.toByteArray(Charsets.UTF_8)

        val epilogue = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val fileLength = file.length()
        val totalContentLength = preamble.size.toLong() + fileLength + epilogue.size.toLong()

        val conn = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            doInput = true
            useCaches = false
            instanceFollowRedirects = false
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = UPLOAD_READ_TIMEOUT_MS
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            setFixedLengthStreamingMode(totalContentLength)
        }

        try {
            onProgress(0L, fileLength)

            var bytesUploaded = 0L
            var lastEmittedBytes = 0L
            var lastEmitTimeNs = System.nanoTime()

            BufferedOutputStream(conn.outputStream, STREAM_BUFFER_SIZE).use { output ->
                output.write(preamble)
                BufferedInputStream(file.inputStream(), STREAM_BUFFER_SIZE).use { input ->
                    val buffer = ByteArray(STREAM_BUFFER_SIZE)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        bytesUploaded += read

                        val nowNs = System.nanoTime()
                        val shouldEmit =
                            (bytesUploaded - lastEmittedBytes) >= PROGRESS_MIN_BYTES ||
                                (nowNs - lastEmitTimeNs) >= PROGRESS_MIN_INTERVAL_NS
                        if (shouldEmit) {
                            lastEmittedBytes = bytesUploaded
                            lastEmitTimeNs = nowNs
                            onProgress(bytesUploaded, fileLength)
                        }
                    }
                }
                output.write(epilogue)
                output.flush()
            }

            currentCoroutineContext().ensureActive()
            onProgress(fileLength, fileLength)

            val statusCode = conn.responseCode
            val stream = if (statusCode in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let { readBoundedUtf8(it, MAX_RESPONSE_BODY_BYTES) }.orEmpty()
            return HttpResponse(statusCode, body)
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private suspend fun openAllowlistedDownloadConnection(initialUrl: String): ConnectionResult {
        var currentUrl = initialUrl
        for (redirectCount in 0..MAX_REDIRECTS) {
            currentCoroutineContext().ensureActive()
            if (!urlValidator(currentUrl)) {
                return ConnectionResult.Error("Blocked unsafe redirect.")
            }

            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                doInput = true
                useCaches = false
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = DOWNLOAD_READ_TIMEOUT_MS
                setRequestProperty("User-Agent", USER_AGENT)
            }

            val status = try {
                conn.responseCode
            } catch (e: Exception) {
                runCatching { conn.disconnect() }
                throw e
            }

            if (status in REDIRECT_STATUS_CODES) {
                val location = conn.getHeaderField("Location")?.trim()
                runCatching { conn.disconnect() }
                if (location.isNullOrEmpty()) {
                    return ConnectionResult.Error("Download redirect missing target location.")
                }
                if (redirectCount == MAX_REDIRECTS) {
                    return ConnectionResult.Error("Too many redirects while downloading file.")
                }
                val resolvedNext = runCatching {
                    URI(currentUrl).resolve(location).toString()
                }.getOrNull() ?: return ConnectionResult.Error("Blocked invalid redirect target.")

                if (!urlValidator(resolvedNext)) {
                    return ConnectionResult.Error("Blocked unsafe redirect.")
                }
                currentUrl = resolvedNext
                continue
            }

            return ConnectionResult.Connected(conn)
        }
        return ConnectionResult.Error("Too many redirects while downloading file.")
    }

    private fun cleanupStagedFileIfInCache(stagedFile: File) {
        runCatching {
            val cacheCanonical = storagePaths.cacheDir.canonicalFile
            val stagedCanonical = stagedFile.canonicalFile
            if (!isStrictlyInside(stagedCanonical, cacheCanonical)) return@runCatching

            val shareRootCanonical = ShareTempCleanup.shareDir(storagePaths.cacheDir).canonicalFile
            val parentCanonical = stagedCanonical.parentFile?.canonicalFile
            if (parentCanonical != null &&
                parentCanonical.parentFile?.canonicalFile == shareRootCanonical &&
                parentCanonical.name.startsWith(ShareTempCleanup.SHARE_PREFIX)
            ) {
                parentCanonical.deleteRecursively()
            } else {
                stagedCanonical.delete()
            }
        }
    }

    private fun isStrictlyInside(target: File, root: File): Boolean {
        val targetPath = target.toPath().normalize()
        val rootPath = root.toPath().normalize()
        return targetPath != rootPath && targetPath.startsWith(rootPath)
    }

    private fun readBoundedUtf8(stream: InputStream, maxBytes: Int): String = stream.use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        var remaining = maxBytes
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (read < 0) break
            out.write(buffer, 0, read)
            remaining -= read
        }
        out.toByteArray().toString(Charsets.UTF_8)
    }

    private fun sanitizeHeaderFileName(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            if (ch == '"' || ch == '\\' || ch == '/' || ch.code < 0x20 || ch.code == 0x7F) continue
            sb.append(ch)
        }
        return sb.toString().trim()
    }

    private fun sanitizeHeaderMimeType(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            if (ch == '"' || ch == '\\' || ch.code < 0x20 || ch.code == 0x7F) continue
            sb.append(ch)
        }
        return sb.toString().trim()
    }

    private sealed interface PrepareOutcome {
        data class Ready(val path: String) : PrepareOutcome
        data class Error(val message: String) : PrepareOutcome
    }

    private sealed interface UploadAttemptResult {
        data class Success(val directUrl: String, val expiryLabel: String) : UploadAttemptResult
        data class Failure(val message: String) : UploadAttemptResult
    }

    private sealed interface ConnectionResult {
        data class Connected(val connection: HttpURLConnection) : ConnectionResult
        data class Error(val message: String) : ConnectionResult
    }

    private data class HttpResponse(val statusCode: Int, val body: String)

    companion object {
        private const val TAG = "ShareLinkService"
        const val MAX_UPLOAD_BYTES = 1024L * 1024L * 1024L
        const val CATBOX_MAX_BYTES = 200L * 1024L * 1024L

        private const val LITTERBOX_ENDPOINT = "https://litterbox.catbox.moe/resources/internals/api.php"
        private const val CATBOX_ENDPOINT = "https://catbox.moe/user/api.php"
        private const val CATBOX_EXPIRY_LABEL = "No expiry"
        private const val SHARE_DOWNLOADS_DIR = "share_downloads"
        private const val DEFAULT_MIME_TYPE = "application/octet-stream"
        private const val USER_AGENT = "KunjoDrive/2.0"

        private const val STREAM_BUFFER_SIZE = 65_536
        private const val CONNECT_TIMEOUT_MS = 30_000
        private const val UPLOAD_READ_TIMEOUT_MS = 120_000
        private const val DOWNLOAD_READ_TIMEOUT_MS = 60_000
        private const val MAX_REDIRECTS = 5
        private const val MAX_RESPONSE_BODY_BYTES = 65_536
        private const val PROGRESS_MIN_BYTES = 65_536L
        private const val PROGRESS_MIN_INTERVAL_NS = 100_000_000L

        private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)
    }
}
