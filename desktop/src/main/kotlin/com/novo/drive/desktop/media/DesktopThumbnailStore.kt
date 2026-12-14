package com.novo.drive.desktop.media

import com.novo.drive.core.crypto.CryptoKeys
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.core.files.MimeTypes
import com.novo.drive.core.files.Urls
import com.novo.drive.core.media.ApkIconExtractor
import com.novo.drive.core.media.ExifOrientation
import com.novo.drive.core.media.ExifOrientationReader
import com.novo.drive.core.media.ThumbnailDimensions
import com.novo.drive.core.media.ThumbnailStore
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramDownloadEvent
import com.novo.drive.data.local.dao.FileDao
import com.novo.drive.data.local.dao.ThumbnailDao
import com.novo.drive.data.local.entity.FileEntity
import com.novo.drive.data.local.entity.ThumbnailEntity
import com.novo.drive.domain.repository.SettingsRepository
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Cache files are sealed when thumbnail encryption is on; non-images fall back to the thumbnail
 * Telegram holds.
 */
class DesktopThumbnailStore(
    private val storagePaths: AppStoragePaths,
    private val fileDao: FileDao,
    private val thumbnailDao: ThumbnailDao,
    private val telegramClient: TelegramClient,
    private val streamCrypto: StreamCrypto,
    private val wrappedKeyRepository: WrappedKeyRepository,
    private val settingsRepository: SettingsRepository
) : ThumbnailStore {

    private val generationSemaphore = Semaphore(3)

    override suspend fun thumbnailBytes(fileId: String): ByteArray? {
        if (!settingsRepository.preferences.first().linkPreviews && isNote(fileId)) {
            thumbnailDao.byFileId(fileId)?.let { cached ->
                runCatching { File(cached.path).delete() }
            }
            runCatching { File(File(storagePaths.cacheDir, "thumbnails"), "$fileId.thumb").delete() }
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
                    } else raw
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
        val dir = File(storagePaths.cacheDir, "upload-thumbs").apply { mkdirs() }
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
        runCatching { File(File(storagePaths.cacheDir, "thumbnails"), "$fileId.thumb").delete() }
        runCatching { File(File(storagePaths.cacheDir, "upload-thumbs"), "$fileId.jpg").delete() }
        thumbnailDao.delete(fileId)
    }

    private suspend fun isNote(fileId: String): Boolean =
        fileDao.byId(fileId)?.let { MimeTypes.isText(it.mimeType) } == true

    private suspend fun generate(fileId: String): ByteArray? {
        val entity = fileDao.byId(fileId) ?: return null
        val local = entity.localPath?.let { path ->
            val file = File(path)
            when {
                !file.exists() -> null
                MimeTypes.isText(entity.mimeType) -> linkThumbnail(file)
                MimeTypes.isImage(entity.mimeType) -> decodeImageThumbnail(file)
                MimeTypes.isApk(entity.mimeType, file.name) -> decodeApkIcon(file)
                else -> null
            }
        }

        val jpegBytes = if (local != null) {
            toJpeg(local)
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
        } else jpegBytes

        val dir = File(storagePaths.cacheDir, "thumbnails").apply { mkdirs() }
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

    private suspend fun linkThumbnail(file: File): BufferedImage? {
        if (file.length() > LINK_NOTE_LIMIT) return null
        if (!settingsRepository.preferences.first().linkPreviews) return null
        val url = Urls.sole(file.readText()) ?: return null
        val imagePath = telegramClient
            .linkPreview(Urls.normalize(url), withImage = true)
            ?.imagePath
            ?: return null
        return File(imagePath).takeIf { it.exists() }?.let(::decodeImageThumbnail)
    }

    private fun decodeApkIcon(file: File): BufferedImage? {
        val bytes = ApkIconExtractor.extractIconBytes(file) ?: return null
        return runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull()
    }

    private fun decodeImageThumbnail(file: File): BufferedImage? = runCatching {
        val orientation = ExifOrientationReader.readOrientation(file)
        val original = ImageIO.read(file) ?: return null
        val oriented = applyExifOrientation(original, orientation)
        val (targetW, targetH) = ThumbnailDimensions.computeTargetSize(oriented.width, oriented.height)
        if (oriented.width == targetW && oriented.height == targetH) {
            return@runCatching oriented
        }
        BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB).also { copy ->
            val graphics = copy.createGraphics()
            try {
                graphics.setRenderingHint(
                    RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BICUBIC
                )
                graphics.setRenderingHint(
                    RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_QUALITY
                )
                graphics.setRenderingHint(
                    RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON
                )
                graphics.color = Color.WHITE
                graphics.fillRect(0, 0, targetW, targetH)
                graphics.drawImage(oriented, 0, 0, targetW, targetH, null)
            } finally {
                graphics.dispose()
            }
        }
    }.getOrNull()

    private fun applyExifOrientation(
        image: BufferedImage,
        orientation: ExifOrientation
    ): BufferedImage {
        if (orientation == ExifOrientation.NORMAL) return image
        val w = image.width
        val h = image.height
        val dstW = if (orientation.swapsDimensions) h else w
        val dstH = if (orientation.swapsDimensions) w else h
        val tx = AffineTransform()
        when (orientation) {
            ExifOrientation.NORMAL -> return image
            ExifOrientation.FLIP_HORIZONTAL -> {
                tx.scale(-1.0, 1.0)
                tx.translate(-w.toDouble(), 0.0)
            }
            ExifOrientation.ROTATE_180 -> {
                tx.translate(w.toDouble(), h.toDouble())
                tx.rotate(Math.PI)
            }
            ExifOrientation.FLIP_VERTICAL -> {
                tx.scale(1.0, -1.0)
                tx.translate(0.0, -h.toDouble())
            }
            ExifOrientation.TRANSPOSE -> {
                tx.rotate(-Math.PI / 2.0)
                tx.scale(-1.0, 1.0)
            }
            ExifOrientation.ROTATE_90 -> {
                tx.translate(h.toDouble(), 0.0)
                tx.rotate(Math.PI / 2.0)
            }
            ExifOrientation.TRANSVERSE -> {
                tx.translate(h.toDouble(), w.toDouble())
                tx.rotate(Math.PI / 2.0)
                tx.scale(-1.0, 1.0)
            }
            ExifOrientation.ROTATE_270 -> {
                tx.translate(0.0, w.toDouble())
                tx.rotate(-Math.PI / 2.0)
            }
        }
        val imageType = if (image.type == BufferedImage.TYPE_INT_ARGB || image.colorModel.hasAlpha()) {
            BufferedImage.TYPE_INT_ARGB
        } else {
            BufferedImage.TYPE_INT_RGB
        }
        return BufferedImage(dstW, dstH, imageType).also { result ->
            val graphics = result.createGraphics()
            try {
                graphics.setRenderingHint(
                    RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BICUBIC
                )
                graphics.drawImage(image, tx, null)
            } finally {
                graphics.dispose()
            }
        }
    }

    private fun toJpeg(image: BufferedImage): ByteArray {
        val rgb = if (image.type == BufferedImage.TYPE_INT_RGB) {
            image
        } else {
            BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB).also { copy ->
                val graphics = copy.createGraphics()
                try {
                    graphics.color = Color.WHITE
                    graphics.fillRect(0, 0, image.width, image.height)
                    graphics.drawImage(image, 0, 0, null)
                } finally {
                    graphics.dispose()
                }
            }
        }
        return ByteArrayOutputStream().use { output ->
            val writer = ImageIO.getImageWritersByFormatName("jpg").asSequence().firstOrNull()
            if (writer != null) {
                try {
                    val param = writer.defaultWriteParam.apply {
                        compressionMode = ImageWriteParam.MODE_EXPLICIT
                        compressionQuality = JPEG_QUALITY
                    }
                    ImageIO.createImageOutputStream(output).use { ios ->
                        writer.output = ios
                        writer.write(null, IIOImage(rgb, null, null), param)
                    }
                } finally {
                    writer.dispose()
                }
            } else {
                ImageIO.write(rgb, "jpg", output)
            }
            output.toByteArray()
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

    private companion object {
        const val LINK_NOTE_LIMIT = 8L * 1024
        const val MAX_DIMENSION = ThumbnailDimensions.MAX_DIMENSION
        const val JPEG_QUALITY = ThumbnailDimensions.DESKTOP_JPEG_QUALITY
    }
}
