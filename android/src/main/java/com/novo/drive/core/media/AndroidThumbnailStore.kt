package com.novo.drive.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.os.Build
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import com.novo.drive.core.crypto.CryptoKeys
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.files.MimeTypes
import com.novo.drive.core.files.Urls
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramDownloadEvent
import com.novo.drive.data.local.dao.FileDao
import com.novo.drive.data.local.dao.ThumbnailDao
import com.novo.drive.data.local.entity.FileEntity
import com.novo.drive.data.local.entity.ThumbnailEntity
import com.novo.drive.domain.repository.SettingsRepository
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Cache files are sealed when thumbnail encryption is on, so private media never sits readable in
 * the cache.
 */
class AndroidThumbnailStore private constructor(
    private val context: Context?,
    private val cacheDirOverride: File?,
    private val fileDao: FileDao,
    private val thumbnailDao: ThumbnailDao,
    private val telegramClient: TelegramClient,
    private val streamCrypto: StreamCrypto,
    private val wrappedKeyRepository: WrappedKeyRepository,
    private val settingsRepository: SettingsRepository
) : ThumbnailStore {

    constructor(
        context: Context,
        fileDao: FileDao,
        thumbnailDao: ThumbnailDao,
        telegramClient: TelegramClient,
        streamCrypto: StreamCrypto,
        wrappedKeyRepository: WrappedKeyRepository,
        settingsRepository: SettingsRepository
    ) : this(
        context = context,
        cacheDirOverride = null,
        fileDao = fileDao,
        thumbnailDao = thumbnailDao,
        telegramClient = telegramClient,
        streamCrypto = streamCrypto,
        wrappedKeyRepository = wrappedKeyRepository,
        settingsRepository = settingsRepository
    )

    internal constructor(
        cacheDir: File,
        fileDao: FileDao,
        thumbnailDao: ThumbnailDao,
        telegramClient: TelegramClient,
        streamCrypto: StreamCrypto,
        wrappedKeyRepository: WrappedKeyRepository,
        settingsRepository: SettingsRepository
    ) : this(
        context = null,
        cacheDirOverride = cacheDir,
        fileDao = fileDao,
        thumbnailDao = thumbnailDao,
        telegramClient = telegramClient,
        streamCrypto = streamCrypto,
        wrappedKeyRepository = wrappedKeyRepository,
        settingsRepository = settingsRepository
    )

    private val generationSemaphore = Semaphore(3)

    private fun cacheRoot(): File = cacheDirOverride ?: requireNotNull(context).cacheDir

    override suspend fun thumbnailBytes(fileId: String): ByteArray? {
        if (!settingsRepository.preferences.first().linkPreviews && isNote(fileId)) {
            thumbnailDao.byFileId(fileId)?.let { cached ->
                runCatching { File(cached.path).delete() }
            }
            runCatching { File(File(cacheRoot(), "thumbnails"), "$fileId.thumb").delete() }
            thumbnailDao.delete(fileId)
            return null
        }
        thumbnailDao.byFileId(fileId)?.let { cached ->
            val file = File(cached.path)
            if (file.exists() && cached.width >= MAX_DIMENSION && cached.height >= MAX_DIMENSION) {
                val raw = runCatching { file.readBytes() }.getOrNull()
                if (raw != null) {
                    val decoded = if (cached.encrypted) {
                        runCatching {
                            streamCrypto.decryptBytes(thumbnailKey(), raw)
                        }.getOrNull()
                    } else {
                        raw
                    }
                    if (decoded != null) {
                        thumbnailDao.touch(fileId, System.currentTimeMillis())
                        return decoded
                    }
                }
            }
            runCatching { file.delete() }
            thumbnailDao.delete(fileId)
        }
        return generationSemaphore.withPermit { generate(fileId) }
    }

    override suspend fun uploadThumbnailFile(fileId: String): File? {
        val bytes = thumbnailBytes(fileId) ?: return null
        val dir = File(cacheRoot(), "upload-thumbs").apply { mkdirs() }
        val target = File(dir, "$fileId.jpg")
        return runCatching {
            target.writeBytes(bytes)
            target
        }.getOrNull()
    }

    override suspend fun invalidate(fileId: String) {
        thumbnailDao.byFileId(fileId)?.let { cached ->
            runCatching { File(cached.path).delete() }
        }
        runCatching { File(File(cacheRoot(), "thumbnails"), "$fileId.thumb").delete() }
        runCatching { File(File(cacheRoot(), "upload-thumbs"), "$fileId.jpg").delete() }
        thumbnailDao.delete(fileId)
    }

    private suspend fun isNote(fileId: String): Boolean =
        fileDao.byId(fileId)?.let { MimeTypes.isText(it.mimeType) } == true

    private suspend fun generate(fileId: String): ByteArray? {
        val entity = fileDao.byId(fileId) ?: return null
        val bitmap = entity.localPath?.let { path ->
            val file = File(path)
            when {
                !file.exists() -> null
                MimeTypes.isText(entity.mimeType) -> linkThumbnail(file)
                else -> decodeThumbnail(file, entity.mimeType)
            }
        }

        val jpegBytes = if (bitmap != null) {
            ByteArrayOutputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
                bitmap.recycle()
                output.toByteArray()
            }
        } else {
            val iconFileId = entity.iconFileId
            if (iconFileId != null) {
                fetchIconBytes(entity, iconFileId) ?: fetchRemoteThumbnail(entity)
            } else {
                fetchRemoteThumbnail(entity)
            }
        } ?: return null

        val encrypt = settingsRepository.preferences.first().encryptThumbnails
        val stored = if (encrypt) {
            streamCrypto.encryptBytes(thumbnailKey(), jpegBytes)
        } else {
            jpegBytes
        }

        val dir = File(cacheRoot(), "thumbnails").apply { mkdirs() }
        val target = File(dir, "$fileId.thumb")
        runCatching { target.writeBytes(stored) }.onFailure { return jpegBytes }

        val now = System.currentTimeMillis()
        thumbnailDao.upsert(
            ThumbnailEntity(
                fileId = fileId,
                path = target.absolutePath,
                encrypted = encrypt,
                width = MAX_DIMENSION,
                height = MAX_DIMENSION,
                sizeBytes = stored.size.toLong(),
                generatedAt = now,
                lastAccessAt = now
            )
        )
        return jpegBytes
    }

    private suspend fun linkThumbnail(file: File): Bitmap? {
        if (file.length() > LINK_NOTE_LIMIT) return null
        if (!settingsRepository.preferences.first().linkPreviews) return null
        val url = Urls.sole(file.readText()) ?: return null
        val imagePath = telegramClient
            .linkPreview(Urls.normalize(url), withImage = true)
            ?.imagePath
            ?: return null
        return File(imagePath).takeIf { it.exists() }?.let(::decodeImageThumbnail)
    }

    private fun decodeThumbnail(file: File, mimeType: String): Bitmap? = runCatching {
        when {
            MimeTypes.isImage(mimeType) -> decodeImageThumbnail(file)
            MimeTypes.isVideo(mimeType) -> decodeVideoThumbnail(file)
            MimeTypes.isApk(mimeType, file.name) -> decodeApkIcon(file)
            else -> null
        }
    }.getOrNull()

    private fun decodeApkIcon(file: File): Bitmap? {
        val pm = context?.packageManager
        val bitmapFromPm = if (pm != null) {
            runCatching {
                val info = pm.getPackageArchiveInfo(file.absolutePath, 0)
                val appInfo = info?.applicationInfo
                if (appInfo != null) {
                    appInfo.sourceDir = file.absolutePath
                    appInfo.publicSourceDir = file.absolutePath
                    val drawable = appInfo.loadIcon(pm)
                    if (drawable != null) {
                        return@runCatching drawableToBitmap(drawable)
                    }
                }
                null
            }.getOrNull()
        } else {
            null
        }

        if (bitmapFromPm != null) return bitmapFromPm

        val bytes = ApkIconExtractor.extractIconBytes(file) ?: return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap {
        val rawWidth = if (drawable.intrinsicWidth > 0) drawable.intrinsicWidth else MAX_DIMENSION
        val rawHeight = if (drawable.intrinsicHeight > 0) drawable.intrinsicHeight else MAX_DIMENSION
        val scale = minOf(1f, MAX_DIMENSION.toFloat() / maxOf(rawWidth, rawHeight))
        val width = (rawWidth * scale).toInt().coerceAtLeast(1)
        val height = (rawHeight * scale).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }

    private fun decodeImageThumbnail(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ThumbnailUtils.createImageThumbnail(file, Size(MAX_DIMENSION, MAX_DIMENSION), null)
            } else {
                null
            }
        }

        val orientation = readExifOrientation(file)
        val orientedW = if (orientation.swapsDimensions) rawH else rawW
        val orientedH = if (orientation.swapsDimensions) rawW else rawH
        val (targetW, targetH) = ThumbnailDimensions.computeTargetSize(orientedW, orientedH)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return ThumbnailUtils.createImageThumbnail(file, Size(targetW, targetH), null)
        }

        val rawTargetW = if (orientation.swapsDimensions) targetH else targetW
        val rawTargetH = if (orientation.swapsDimensions) targetW else targetH
        val sample = ThumbnailDimensions.computeInSampleSize(rawW, rawH, rawTargetW, rawTargetH)
        val decoded = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return null

        val oriented = applyExifOrientation(decoded, orientation)
        if (oriented !== decoded) {
            decoded.recycle()
        }
        if (oriented.width == targetW && oriented.height == targetH) {
            return oriented
        }
        if (maxOf(oriented.width, oriented.height) <= maxOf(targetW, targetH)) {
            return oriented
        }
        val scaled = Bitmap.createScaledBitmap(oriented, targetW, targetH, true)
        if (scaled !== oriented) {
            oriented.recycle()
        }
        return scaled
    }

    private fun readExifOrientation(file: File): ExifOrientation {
        val tag = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_UNDEFINED
            )
        }.getOrNull()
        return when (tag) {
            ExifInterface.ORIENTATION_NORMAL -> ExifOrientation.NORMAL
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> ExifOrientation.FLIP_HORIZONTAL
            ExifInterface.ORIENTATION_ROTATE_180 -> ExifOrientation.ROTATE_180
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> ExifOrientation.FLIP_VERTICAL
            ExifInterface.ORIENTATION_TRANSPOSE -> ExifOrientation.TRANSPOSE
            ExifInterface.ORIENTATION_ROTATE_90 -> ExifOrientation.ROTATE_90
            ExifInterface.ORIENTATION_TRANSVERSE -> ExifOrientation.TRANSVERSE
            ExifInterface.ORIENTATION_ROTATE_270 -> ExifOrientation.ROTATE_270
            else -> ExifOrientationReader.readOrientation(file)
        }
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: ExifOrientation): Bitmap {
        if (orientation == ExifOrientation.NORMAL) return bitmap
        val matrix = Matrix().apply {
            when (orientation) {
                ExifOrientation.NORMAL -> Unit
                ExifOrientation.FLIP_HORIZONTAL -> postScale(-1f, 1f)
                ExifOrientation.ROTATE_180 -> postRotate(180f)
                ExifOrientation.FLIP_VERTICAL -> postScale(1f, -1f)
                ExifOrientation.TRANSPOSE -> {
                    postRotate(90f)
                    postScale(-1f, 1f)
                }
                ExifOrientation.ROTATE_90 -> postRotate(90f)
                ExifOrientation.TRANSVERSE -> {
                    postRotate(270f)
                    postScale(-1f, 1f)
                }
                ExifOrientation.ROTATE_270 -> postRotate(270f)
            }
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun decodeVideoThumbnail(file: File): Bitmap? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ThumbnailUtils.createVideoThumbnail(file, Size(MAX_DIMENSION, MAX_DIMENSION), null)
        } else {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                val frame = retriever.frameAtTime ?: return null
                val (targetW, targetH) = ThumbnailDimensions.computeTargetSize(frame.width, frame.height)
                if (frame.width == targetW && frame.height == targetH) {
                    frame
                } else {
                    val scaled = Bitmap.createScaledBitmap(frame, targetW, targetH, true)
                    if (scaled !== frame) frame.recycle()
                    scaled
                }
            } finally {
                retriever.release()
            }
        }

    private suspend fun fetchIconBytes(entity: FileEntity, iconFileId: String): ByteArray? {
        var readyPath: String? = null
        val rawRemoteFileId = iconFileId.substringBefore(":")
        runCatching {
            telegramClient.downloadDocument(rawRemoteFileId).collect { event ->
                if (event is TelegramDownloadEvent.Completed) {
                    readyPath = event.localPath
                }
            }
        }
        val path = readyPath ?: return null
        val rawBytes = runCatching { File(path).readBytes() }.getOrNull() ?: return null
        return if (entity.isEncrypted) {
            val key = wrappedKeyRepository.get(CryptoKeys.CONTENT) ?: return null
            runCatching { streamCrypto.decryptBytes(key, rawBytes) }.getOrNull()
        } else {
            rawBytes
        }
    }

    private suspend fun fetchRemoteThumbnail(entity: FileEntity): ByteArray? {
        val chatId = entity.chatId ?: return null
        val messageId = entity.messageId ?: return null
        if (MimeTypes.isText(entity.mimeType) &&
            !settingsRepository.preferences.first().linkPreviews
        ) return null
        val bytes = runCatching { telegramClient.fetchThumbnail(chatId, messageId) }.getOrNull()
            ?: return null
        if (ThumbnailDimensions.isMinithumbnail(bytes)) return null
        return bytes
    }

    private fun thumbnailKey(): ByteArray =
        wrappedKeyRepository.getOrCreate(CryptoKeys.THUMBNAIL)

    companion object {
        private const val LINK_NOTE_LIMIT = 8L * 1024
        private const val MAX_DIMENSION = ThumbnailDimensions.MAX_DIMENSION
        private const val JPEG_QUALITY = ThumbnailDimensions.ANDROID_JPEG_QUALITY
    }
}
