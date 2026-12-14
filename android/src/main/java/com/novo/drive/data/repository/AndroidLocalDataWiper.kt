package com.novo.drive.data.repository

import android.content.Context
import com.novo.drive.core.common.SafeLog
import com.novo.drive.data.local.database.IplusDriveDatabase
import com.novo.drive.domain.repository.CacheRepository
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Rows point at messages in a channel the next account cannot read, so logging out leaves no index;
 * Telegram files stay untouched.
 */
class AndroidLocalDataWiper(
    private val context: Context,
    private val database: IplusDriveDatabase,
    private val cacheRepository: CacheRepository
) : LocalDataWiper {

    override suspend fun wipe() {
        runCatching { cacheRepository.clearAll() }
            .onFailure { SafeLog.w(TAG, "Cache clear failed during wipe", it) }

        withContext(Dispatchers.IO) {
            runCatching { database.clearAllTables() }
                .onFailure { SafeLog.w(TAG, "Database clear failed during wipe", it) }

            for (name in APP_DIRECTORIES) {
                runCatching { File(context.filesDir, name).deleteRecursively() }
            }
        }
        SafeLog.d(TAG, "Local drive data cleared")
    }

    private companion object {
        const val TAG = "LocalDataWiper"

        /** Import staging, generated previews, and local wrapped keys. */
        val APP_DIRECTORIES = listOf("imports", "previews", "keys")
    }
}
