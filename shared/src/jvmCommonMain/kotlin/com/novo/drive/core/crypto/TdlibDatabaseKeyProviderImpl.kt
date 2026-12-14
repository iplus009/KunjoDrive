package com.novo.drive.core.crypto

import com.novo.drive.core.common.SafeLog
import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.core.telegram.TdlibDatabaseKeyProvider
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class TdlibDatabaseKeyProviderImpl(
    private val storagePaths: AppStoragePaths,
    private val wrappedKeyRepository: WrappedKeyRepository
) : TdlibDatabaseKeyProvider {

    private val recreatedHandled = AtomicBoolean(false)

    /**
     * A restored session database cannot be opened once its key is minted again, and TDLib fails
     * instead of starting fresh. Drop the unusable database at most once per recreation so later
     * calls in the same process never delete the newly created database.
     */
    override fun databaseKey(): ByteArray {
        val key = wrappedKeyRepository.getOrCreate(CryptoKeys.TDLIB_DATABASE)
        if (wrappedKeyRepository.wasRecreated(CryptoKeys.TDLIB_DATABASE) &&
            recreatedHandled.compareAndSet(false, true)
        ) {
            val database = File(storagePaths.filesDir, TDLIB_DIR)
            if (database.exists()) {
                SafeLog.w(TAG, "Dropping a session database this device cannot open")
                database.deleteRecursively()
            }
        }
        return key
    }

    private companion object {
        const val TAG = "TdlibDatabaseKey"
        const val TDLIB_DIR = "tdlib"
    }
}
