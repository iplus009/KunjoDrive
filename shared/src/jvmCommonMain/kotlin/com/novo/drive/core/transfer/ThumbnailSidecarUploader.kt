package com.novo.drive.core.transfer

import com.novo.drive.core.crypto.CryptoKeys
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.core.files.MimeTypes
import com.novo.drive.core.media.ThumbnailStore
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramUploadEvent
import com.novo.drive.data.local.entity.FileEntity
import com.novo.drive.domain.model.FileCategory
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Uploads a `#novodrive-icon` sidecar thumbnail message for APKs and encrypted images/videos so
 * remote galleries stay crisp without leaking unencrypted previews.
 */
class ThumbnailSidecarUploader(
    private val telegramClient: TelegramClient,
    private val wrappedKeyRepository: WrappedKeyRepository,
    private val streamCrypto: StreamCrypto,
    private val thumbnailStore: ThumbnailStore,
    private val storagePaths: AppStoragePaths,
    private val uploadTimeoutMs: Long = SIDECAR_UPLOAD_TIMEOUT_MS
) {
    private fun stagingDir(): File = storagePaths.cacheDir.resolve("staging").apply { mkdirs() }

    suspend fun uploadSidecarIfNeeded(
        entity: FileEntity,
        chatId: Long,
        encrypt: Boolean,
        precomputedIconPath: String? = null
    ): String? {
        val isApk = MimeTypes.isApk(entity.mimeType, entity.name)
        val isEncryptedMedia = encrypt && (
            MimeTypes.isImage(entity.mimeType) ||
                MimeTypes.isVideo(entity.mimeType) ||
                entity.category == FileCategory.IMAGE ||
                entity.category == FileCategory.VIDEO
            )
        if (!isApk && !isEncryptedMedia) return null

        val rawIconPath = precomputedIconPath
            ?: thumbnailStore.uploadThumbnailFile(entity.id)?.absolutePath
            ?: return null

        val iconUploadPath: String
        val iconFileName: String
        val iconMimeType: String
        var stagingIconFile: File? = null

        if (encrypt) {
            val key = runCatching { wrappedKeyRepository.getOrCreate(CryptoKeys.CONTENT) }.getOrNull()
                ?: return null
            val rawIconBytes = runCatching { File(rawIconPath).readBytes() }.getOrNull()
                ?: return null

            val encryptedBytes = streamCrypto.encryptBytes(key, rawIconBytes)
            val randomName = "${UUID.randomUUID()}.tde"
            val staging = File(stagingDir(), randomName)
            staging.writeBytes(encryptedBytes)
            stagingIconFile = staging
            iconUploadPath = staging.absolutePath
            iconFileName = randomName
            iconMimeType = "application/octet-stream"
        } else {
            iconUploadPath = rawIconPath
            iconFileName = "${UUID.randomUUID()}.jpg"
            iconMimeType = "image/jpeg"
        }

        var resultId: String? = null
        try {
            val completed = try {
                withTimeoutOrNull(uploadTimeoutMs) {
                    telegramClient.uploadDocument(
                        chatId = chatId,
                        localPath = iconUploadPath,
                        fileName = iconFileName,
                        mimeType = iconMimeType,
                        caption = ICON_CAPTION,
                        thumbnailPath = null
                    ).first { it is TelegramUploadEvent.Completed } as? TelegramUploadEvent.Completed
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            completed?.let {
                val doc = it.document
                resultId = "${doc.remoteFileId}:${doc.messageId}"
            }
        } finally {
            stagingIconFile?.delete()
        }

        return resultId
    }

    suspend fun uploadIconIfApk(
        entity: FileEntity,
        chatId: Long,
        encrypt: Boolean
    ): String? = uploadSidecarIfNeeded(entity, chatId, encrypt)

    companion object {
        const val ICON_CAPTION = "#novodrive-icon"
        private const val SIDECAR_UPLOAD_TIMEOUT_MS = 60_000L
    }
}
