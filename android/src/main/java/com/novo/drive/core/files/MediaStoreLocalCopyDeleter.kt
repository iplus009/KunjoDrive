package com.novo.drive.core.files

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.novo.drive.core.common.SafeLog
import java.io.File

/**
 * Indexed media is deleted through MediaStore so the gallery entry goes too; on Android 11+ that
 * may need a confirmation, returned as an IntentSender.
 */
class MediaStoreLocalCopyDeleter(
    private val context: Context
) : LocalCopyDeleter {

    override fun delete(paths: List<String>): LocalCleanup {
        if (paths.isEmpty()) return LocalCleanup(0)

        var deleted = 0
        if (needsUserConsent()) {
            val consentUris = mutableListOf<Uri>()
            val directPaths = mutableListOf<String>()
            for (path in paths) {
                val consentUri = consentMediaUriFor(path)
                if (consentUri != null) {
                    consentUris += consentUri
                } else {
                    directPaths += path
                }
            }
            for (path in directPaths) {
                if (deleteOne(path)) deleted++
            }
            if (consentUris.isNotEmpty()) {
                val request = runCatching {
                    MediaStore.createDeleteRequest(context.contentResolver, consentUris)
                }.getOrNull()
                if (request != null) return LocalCleanup(deleted, request.intentSender)
                for (path in paths) {
                    if (path !in directPaths && deleteOne(path)) deleted++
                }
            }
            return LocalCleanup(deleted)
        }

        for (path in paths) {
            if (deleteOne(path)) deleted++
        }
        return LocalCleanup(deleted)
    }

    override fun isGone(path: String): Boolean = !File(path).exists()

    private fun deleteOne(path: String): Boolean {
        val uri = mediaUriFor(path)
        if (uri != null) {
            val removed = runCatching {
                context.contentResolver.delete(uri, null, null) > 0
            }.getOrDefault(false)
            if (removed) return true
        }
        val file = File(path)
        if (!file.exists()) return file.parentFile?.canRead() == true
        return runCatching { file.delete() }.getOrDefault(false).also { success ->
            if (!success) SafeLog.d(TAG, "Local copy could not be removed")
        }
    }

    /**
     * Only Images/Video/Audio URIs are accepted by [MediaStore.createDeleteRequest]; passing
     * non-media [MediaStore.Files] URIs throws [IllegalArgumentException] and breaks the whole batch.
     */
    private fun consentMediaUriFor(path: String): Uri? = runCatching {
        val volume = externalVolume()
        val filesCollection = MediaStore.Files.getContentUri(volume)
        context.contentResolver.query(
            filesCollection,
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE),
            "${MediaStore.MediaColumns.DATA} = ?",
            arrayOf(path),
            null
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val id = cursor.getLong(0)
            val collection = when (cursor.getInt(1)) {
                MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE ->
                    MediaStore.Images.Media.getContentUri(volume)
                MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO ->
                    MediaStore.Video.Media.getContentUri(volume)
                MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO ->
                    MediaStore.Audio.Media.getContentUri(volume)
                else -> return@use null
            }
            ContentUris.withAppendedId(collection, id)
        }
    }.getOrNull()

    private fun mediaUriFor(path: String): Uri? = runCatching {
        val collection = MediaStore.Files.getContentUri(externalVolume())
        context.contentResolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DATA} = ?",
            arrayOf(path),
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                ContentUris.withAppendedId(collection, cursor.getLong(0))
            } else {
                null
            }
        }
    }.getOrNull()

    private fun externalVolume(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.VOLUME_EXTERNAL
        } else {
            LEGACY_EXTERNAL_VOLUME
        }

    private fun needsUserConsent(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()

    private companion object {
        const val TAG = "LocalCopyDeleter"
        const val LEGACY_EXTERNAL_VOLUME = "external"
    }
}
