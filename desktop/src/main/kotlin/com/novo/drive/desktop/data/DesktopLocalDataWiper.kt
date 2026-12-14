package com.novo.drive.desktop.data

import androidx.room.execSQL
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.novo.drive.core.common.SafeLog
import com.novo.drive.core.crypto.CredentialCipher
import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.data.local.database.IplusDriveDatabase
import com.novo.drive.data.repository.LocalDataWiper
import com.novo.drive.desktop.crypto.LocalKeyCredentialCipher
import com.novo.drive.desktop.media.MediaStreamServer
import com.novo.drive.domain.repository.CacheRepository
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Clears all local drive data without closing the live singleton Room database or deleting the
 * active DataStore directory, because logout/reset continues running in the same JVM process.
 */
class DesktopLocalDataWiper(
    private val database: IplusDriveDatabase,
    private val storagePaths: AppStoragePaths,
    private val cacheRepository: CacheRepository,
    private val mediaStreamServer: MediaStreamServer,
    private val credentialCipher: CredentialCipher
) : LocalDataWiper {

    override suspend fun wipe() {
        withContext(Dispatchers.IO) {
            runCatching { mediaStreamServer.stop() }
                .onFailure { SafeLog.w(TAG, "MediaStreamServer stop failed during wipe", it) }

            runCatching { cacheRepository.clearAll() }
                .onFailure { SafeLog.w(TAG, "Cache clear failed during wipe", it) }

            runCatching {
                database.useWriterConnection { transactor ->
                    transactor.immediateTransaction {
                        val tables = usePrepared(
                            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name != 'room_master_table'"
                        ) { stmt ->
                            buildList {
                                while (stmt.step()) {
                                    add(stmt.getText(0))
                                }
                            }
                        }
                        for (table in tables) {
                            execSQL("DELETE FROM `$table`")
                        }
                    }
                }
                database.invalidationTracker.refreshAsync()
            }.onFailure { SafeLog.w(TAG, "Database clear failed during wipe", it) }

            val files = storagePaths.filesDir
            for (name in WIPED_DIRS) {
                deleteWithRetries(File(files, name))
            }
            if (credentialCipher is LocalKeyCredentialCipher) {
                credentialCipher.clearCache()
            }
            storagePaths.cacheDir.listFiles()?.forEach { child ->
                runCatching { child.deleteRecursively() }
            }
        }
    }

    private suspend fun deleteWithRetries(target: File) {
        if (!target.exists()) return
        repeat(DELETE_ATTEMPTS) { attempt ->
            val deleted = runCatching { target.deleteRecursively() }.getOrDefault(false)
            if (deleted || !target.exists()) return
            if (attempt < DELETE_ATTEMPTS - 1) {
                delay(DELETE_RETRY_DELAY_MS)
            }
        }
        if (target.exists()) {
            SafeLog.w(TAG, "Could not fully delete ${target.name} during wipe (files may still be open)")
        }
    }

    private companion object {
        const val TAG = "DesktopLocalDataWiper"
        const val DELETE_ATTEMPTS = 3
        const val DELETE_RETRY_DELAY_MS = 150L
        val WIPED_DIRS = listOf("tdlib", "keys", "notes", "imports", "import", "previews")
    }
}
