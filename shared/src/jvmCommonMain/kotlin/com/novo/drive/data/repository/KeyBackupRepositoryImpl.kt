package com.novo.drive.data.repository

import com.novo.drive.core.common.AppError
import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.core.common.AppResult
import com.novo.drive.core.crypto.CryptoKeys
import com.novo.drive.core.crypto.KeyBackupCodec
import com.novo.drive.core.crypto.KeyUnavailableException
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.telegram.RemoteDocument
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramDownloadEvent
import com.novo.drive.core.telegram.TelegramException
import com.novo.drive.core.telegram.TelegramUploadEvent
import com.novo.drive.domain.repository.KeyBackupRepository
import com.novo.drive.domain.repository.SettingsRepository
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import java.io.File

class KeyBackupRepositoryImpl(
    private val storagePaths: AppStoragePaths,
    private val telegramClient: TelegramClient,
    private val keyBackupCodec: KeyBackupCodec,
    private val wrappedKeyRepository: WrappedKeyRepository,
    private val settingsRepository: SettingsRepository
) : KeyBackupRepository {

    override suspend fun createBackup(
        passphrase: CharArray,
        hint: String?
    ): AppResult<Unit> = runTelegram {
        val chatId = storageChatId()
        val previous = existingBackup(chatId)
        if (previous != null && !wrappedKeyRepository.exists(CryptoKeys.CONTENT)) {
            return@runTelegram AppResult.Failure(
                AppError.UnsupportedOperation(
                    "This channel already holds a key backup, and this device has no " +
                            "key yet. Restore the existing backup with its passphrase first, " +
                            "or files encrypted with the old key can never be decrypted."
                )
            )
        }
        val contentKey = wrappedKeyRepository.getOrCreate(CryptoKeys.CONTENT)
        val blob = keyBackupCodec.encode(contentKey, passphrase, hint)

        val staging = File(storagePaths.cacheDir, KeyBackupCodec.BACKUP_FILE_NAME)
        staging.writeBytes(blob)
        var uploaded = false
        try {
            telegramClient.uploadDocument(
                chatId = chatId,
                localPath = staging.absolutePath,
                fileName = KeyBackupCodec.BACKUP_FILE_NAME,
                mimeType = "application/octet-stream",
                caption = BACKUP_MARKER
            ).collect { event ->
                if (event is TelegramUploadEvent.Completed) {
                    uploaded = true
                }
            }
        } finally {
            staging.delete()
        }
        if (!uploaded) {
            return@runTelegram AppResult.Failure(
                AppError.TelegramError(500, "Key backup upload did not complete")
            )
        }
        previous?.let { prev ->
            runCatching { telegramClient.deleteMessages(chatId, listOf(prev.messageId)) }
        }
        AppResult.Success(Unit)
    }

    override suspend fun restore(passphrase: CharArray): AppResult<Boolean> = runTelegram {
        val blob = downloadBackupBlob()
            ?: return@runTelegram AppResult.Failure(AppError.NotFound)
        val key = keyBackupCodec.decode(blob, passphrase)
            ?: return@runTelegram AppResult.Success(false)
        wrappedKeyRepository.store(CryptoKeys.CONTENT, key)
        AppResult.Success(true)
    }

    override suspend fun backupHint(): AppResult<String?> = runTelegram {
        val blob = downloadBackupBlob()
            ?: return@runTelegram AppResult.Failure(AppError.NotFound)
        AppResult.Success(keyBackupCodec.readInfo(blob)?.hint)
    }

    private suspend fun downloadBackupBlob(): ByteArray? {
        val chatId = storageChatId()
        val document = existingBackup(chatId) ?: return null
        var localPath: String? = null
        telegramClient.downloadDocument(document.remoteFileId).collect { event ->
            if (event is TelegramDownloadEvent.Completed) localPath = event.localPath
        }
        val file = localPath?.let(::File)?.takeIf { it.exists() } ?: return null
        return try {
            file.readBytes()
        } finally {
            file.delete()
        }
    }

    private suspend fun existingBackup(chatId: Long): RemoteDocument? {
        var fromMessageId = 0L
        var pages = 0
        while (pages++ < MAX_PAGES) {
            val page = try {
                telegramClient.fetchDocuments(chatId, fromMessageId, PAGE_SIZE)
            } catch (e: TelegramException) {
                if (e.isRateLimit) {
                    delay((((e.retryAfterSeconds ?: 5) + 1) * 1000L).milliseconds)
                    continue
                }
                throw e
            }
            page.documents.firstOrNull {
                it.fileName == KeyBackupCodec.BACKUP_FILE_NAME ||
                        it.caption.startsWith(BACKUP_MARKER)
            }?.let { return it }
            if (page.nextFromMessageId == 0L || page.nextFromMessageId == fromMessageId) return null
            fromMessageId = page.nextFromMessageId
        }
        return null
    }

    private suspend fun storageChatId(): Long {
        val prefs = settingsRepository.preferences.first()
        val chatId = telegramClient.ensureStorageChat(prefs.storageChatId)
        if (chatId != prefs.storageChatId) {
            settingsRepository.update { it.copy(storageChatId = chatId) }
        }
        return chatId
    }

    private suspend fun <T> runTelegram(block: suspend () -> AppResult<T>): AppResult<T> = try {
        block()
    } catch (e: TelegramException) {
        AppResult.Failure(
            if (e.isRateLimit) AppError.RateLimited(e.retryAfterSeconds ?: 0)
            else AppError.TelegramError(e.code, e.message)
        )
    } catch (_: KeyUnavailableException) {
        AppResult.Failure(AppError.KeyUnreadable)
    }

    companion object {
        private const val BACKUP_MARKER = "#novodrive-keybackup"
        private const val PAGE_SIZE = 100
        private const val MAX_PAGES = 10_000
    }
}
