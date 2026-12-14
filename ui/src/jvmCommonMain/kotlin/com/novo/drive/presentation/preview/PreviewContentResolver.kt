package com.novo.drive.presentation.preview

import com.novo.drive.resources.Res
import com.novo.drive.resources.preview_archive_failed
import com.novo.drive.resources.preview_fetch_failed
import com.novo.drive.resources.preview_no_copy_available
import com.novo.drive.resources.preview_no_preview_for_type
import com.novo.drive.resources.preview_only_zip
import com.novo.drive.resources.preview_read_failed
import com.novo.drive.core.common.SafeLog
import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.core.crypto.CryptoKeys
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.dispatchers.DispatcherProvider
import com.novo.drive.core.files.MimeTypes
import com.novo.drive.core.media.ApkIconExtractor
import com.novo.drive.core.media.MediaPart
import com.novo.drive.core.media.ThumbnailBucket
import com.novo.drive.core.media.ThumbnailModel
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramDownloadEvent
import com.novo.drive.data.local.dao.CacheDao
import com.novo.drive.data.local.dao.FilePartDao
import com.novo.drive.data.local.entity.CacheEntryEntity
import com.novo.drive.data.local.entity.CacheEntryType
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import net.lingala.zip4j.ZipFile
import java.io.File

/** Original local files are always plaintext; only remote copies and caches are ever encrypted. */
class PreviewContentResolver(
    private val storagePaths: AppStoragePaths,
    private val telegramClient: TelegramClient,
    private val streamCrypto: StreamCrypto,
    private val wrappedKeyRepository: WrappedKeyRepository,
    private val cacheDao: CacheDao,
    private val filePartDao: FilePartDao,
    private val settingsRepository: SettingsRepository,
    private val dispatchers: DispatcherProvider
) {

    fun resolve(file: DriveFile): Flow<PreviewContent> = flow {
        emit(PreviewContent.Loading)
        val localPath = file.localPath?.takeIf { File(it).exists() }
        if (localPath != null) {
            emit(fromLocal(file, localPath))
            return@flow
        }

        val remoteFileId = file.remoteFileId
        if (!file.hasRemoteCopy || remoteFileId == null) {
            emit(PreviewContent.Failed(Res.string.preview_no_copy_available))
            return@flow
        }

        val prefs = settingsRepository.preferences.first()
        val isMedia = file.category == FileCategory.VIDEO || file.category == FileCategory.AUDIO
        if (prefs.streamBeforeDownload && isMedia &&
            prefs.kunjoAccountType == "SUB" &&
            prefs.kunjoMaxStreamSizeMb > 0 &&
            file.sizeBytes > prefs.kunjoMaxStreamSizeMb.toLong() * 1024L * 1024L
        ) {
            emit(
                PreviewContent.PolicyBlocked(
                    com.novo.drive.core.common.bi(
                        "Sub-accounts can stream up to ${prefs.kunjoMaxStreamSizeMb} MB. Download the file to view it.",
                        "সাব-অ্যাকাউন্টে সর্বোচ্চ ${prefs.kunjoMaxStreamSizeMb} MB পর্যন্ত স্ট্রিমিং অনুমোদিত। ফাইলটি ডাউনলোড করে দেখুন।",
                        prefs.language
                    )
                )
            )
            return@flow
        }
        val parts = if (isMedia) filePartDao.partsOf(file.id) else emptyList()

        if (prefs.streamBeforeDownload && isMedia && parts.isNotEmpty()) {
            val mediaParts = parts.mapNotNull { part ->
                part.remoteFileId?.let { MediaPart(it, part.plainOffset, part.plainSize) }
            }
            if (mediaParts.size == parts.size &&
                (!file.isEncrypted || wrappedKeyRepository.exists(CryptoKeys.CONTENT))
            ) {
                emit(
                    PreviewContent.StreamedMedia(
                        remoteFileId = remoteFileId,
                        isAudio = file.category == FileCategory.AUDIO,
                        parts = mediaParts,
                        encrypted = file.isEncrypted
                    )
                )
                return@flow
            }
        }

        if (prefs.streamBeforeDownload && isMedia && parts.isEmpty()) {
            if (!file.isEncrypted) {
                emit(
                    PreviewContent.StreamedMedia(
                        remoteFileId = remoteFileId,
                        isAudio = file.category == FileCategory.AUDIO
                    )
                )
                return@flow
            }

            if (wrappedKeyRepository.exists(CryptoKeys.CONTENT)) {
                emit(
                    PreviewContent.StreamedMedia(
                        remoteFileId = remoteFileId,
                        isAudio = file.category == FileCategory.AUDIO,
                        parts = listOf(MediaPart(remoteFileId, 0, file.sizeBytes)),
                        encrypted = true
                    )
                )
                return@flow
            }
        }

        // Only files within the configured auto-preview size limit (0 = unlimited) are fetched
        // automatically on open, so browsing stays instant and a huge transfer never starts unasked.
        val autoFetchable = isWithinAutoPreviewLimit(file.sizeBytes, prefs.autoPreviewLimitMb) &&
                (MimeTypes.isImage(file.mimeType) ||
                        MimeTypes.isText(file.mimeType) ||
                        MimeTypes.isApk(file.mimeType, file.name))
        if (!autoFetchable) {
            emit(PreviewContent.RequiresDownload(file.sizeBytes))
            return@flow
        }

        val progressiveThumb = if (MimeTypes.isImage(file.mimeType)) {
            ThumbnailModel(file.id, ThumbnailBucket.PREVIEW)
        } else {
            null
        }
        val cached = fetchToCache(file) { transferred, total ->
            emit(PreviewContent.DownloadProgress(transferred, total, progressiveThumb))
        }
        if (cached == null) {
            emit(PreviewContent.Failed(Res.string.preview_fetch_failed))
        } else {
            emit(fromLocal(file, cached.absolutePath))
        }
    }
        .catch { failure ->
            SafeLog.w(TAG, "Preview failed", failure)
            emit(PreviewContent.Failed(Res.string.preview_fetch_failed))
        }
        .flowOn(dispatchers.io)

    private fun fromLocal(file: DriveFile, path: String): PreviewContent = when {
        MimeTypes.isImage(file.mimeType) -> PreviewContent.Image(
            model = File(path),
            thumbnailModel = ThumbnailModel(file.id, ThumbnailBucket.PREVIEW)
        )
        MimeTypes.isVideo(file.mimeType) -> PreviewContent.LocalMedia(path, isAudio = false)
        MimeTypes.isAudio(file.mimeType) -> PreviewContent.LocalMedia(path, isAudio = true)
        MimeTypes.isPdf(file.mimeType) -> PreviewContent.Pdf(path)
        MimeTypes.isText(file.mimeType) -> readText(path)
        MimeTypes.isArchive(file.mimeType) -> readArchive(file, path)
        MimeTypes.isApk(file.mimeType, file.name) -> readApk(path)
        else -> PreviewContent.Unsupported(Res.string.preview_no_preview_for_type)
    }

    private fun readApk(path: String): PreviewContent = runCatching {
        val file = File(path)
        val iconBytes = ApkIconExtractor.extractIconBytes(file)
        if (iconBytes != null) {
            PreviewContent.Image(iconBytes)
        } else {
            PreviewContent.Unsupported(Res.string.preview_no_preview_for_type)
        }
    }.getOrElse { PreviewContent.Unsupported(Res.string.preview_no_preview_for_type) }

    private fun readText(path: String): PreviewContent = runCatching {
        val target = File(path)
        val truncated = target.length() > TEXT_LIMIT
        val bytes = target.inputStream().use { stream ->
            val buffer = ByteArray(TEXT_LIMIT)
            var read = 0
            while (read < TEXT_LIMIT) {
                val count = stream.read(buffer, read, TEXT_LIMIT - read)
                if (count <= 0) break
                read += count
            }
            buffer.copyOf(read)
        }
        PreviewContent.PlainText(String(bytes, Charsets.UTF_8), truncated)
    }.getOrElse { PreviewContent.Failed(Res.string.preview_read_failed) }

    private fun readArchive(file: DriveFile, path: String): PreviewContent {
        if (file.mimeType != "application/zip") {
            return PreviewContent.Unsupported(Res.string.preview_only_zip)
        }
        return runCatching {
            val entries = ZipFile(path).fileHeaders.map { header ->
                ArchiveEntry(
                    name = header.fileName,
                    sizeBytes = header.uncompressedSize,
                    compressedBytes = header.compressedSize,
                    isDirectory = header.isDirectory
                )
            }
            PreviewContent.Archive(entries, "ZIP")
        }.getOrElse { PreviewContent.Failed(Res.string.preview_archive_failed) }
    }

    private suspend fun fetchToCache(
        file: DriveFile,
        onProgress: suspend (Long, Long) -> Unit
    ): File? {
        val previewDir = File(storagePaths.cacheDir, "previews").apply { mkdirs() }
        val safeId = file.id.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "id" }
        val safeName = file.name
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .replace("..", "_")
            .trim()
            .ifBlank { "file" }
        val target = File(previewDir, "$safeId-$safeName")
        val previewDirCanon = runCatching { previewDir.canonicalFile.toPath().normalize() }.getOrNull()
        val targetCanon = runCatching { target.canonicalFile.toPath().normalize() }.getOrNull()
        if (previewDirCanon != null && targetCanon != null && !targetCanon.startsWith(previewDirCanon)) {
            return null
        }
        if (target.exists() && target.length() > 0) {
            cacheDao.touch(target.absolutePath, System.currentTimeMillis())
            return target
        }

        if (MimeTypes.isImage(file.mimeType)) {
            onProgress(0L, file.sizeBytes.coerceAtLeast(0L))
        }

        var tdlibPath: String? = null
        telegramClient.downloadDocument(file.remoteFileId ?: return null)
            .collect { event ->
                when (event) {
                    is TelegramDownloadEvent.Progress ->
                        onProgress(event.transferredBytes, event.totalBytes)

                    is TelegramDownloadEvent.Completed -> tdlibPath = event.localPath
                }
            }
        val source = tdlibPath?.let(::File)?.takeIf { it.exists() } ?: return null

        val success = runCatching {
            if (file.isEncrypted) {
                val key = wrappedKeyRepository.get(CryptoKeys.CONTENT)
                    ?: error("Encryption key missing")
                source.inputStream().buffered().use { input ->
                    target.outputStream().buffered().use { output ->
                        streamCrypto.decryptStream(key, input, output)
                    }
                }
            } else {
                source.copyTo(target, overwrite = true)
            }
        }.isSuccess

        if (!success) {
            target.delete()
            return null
        }
        val now = System.currentTimeMillis()
        cacheDao.upsert(
            CacheEntryEntity(
                path = target.absolutePath,
                fileId = file.id,
                type = CacheEntryType.PREVIEW,
                sizeBytes = target.length(),
                encrypted = false,
                createdAt = now,
                lastAccessAt = now
            )
        )
        return target
    }

    companion object {
        private const val TAG = "PreviewContent"
        private const val BYTES_PER_MB = 1024L * 1024L
        private const val TEXT_LIMIT = 256 * 1024

        internal fun isWithinAutoPreviewLimit(sizeBytes: Long, limitMb: Int): Boolean {
            if (limitMb <= 0) return true
            val limitBytes = limitMb.toLong() * BYTES_PER_MB
            return sizeBytes <= limitBytes
        }
    }
}
