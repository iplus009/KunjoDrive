package com.novo.drive.data.local

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.novo.drive.core.telegram.TelegramProxyType
import com.novo.drive.data.local.database.IplusDriveDatabase
import com.novo.drive.data.local.entity.FileEntity
import com.novo.drive.data.local.entity.FolderEntity
import com.novo.drive.data.local.entity.ProxyEntity
import com.novo.drive.domain.model.BackupState
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.domain.model.FileQuerySpec
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopDatabaseTest {

    private fun openDatabase(file: File): IplusDriveDatabase =
        Room.databaseBuilder<IplusDriveDatabase>(name = file.absolutePath)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()

    @Test
    fun `proxy row survives a round trip`() = runBlocking {
        val file = File.createTempFile("novodrive", ".db")
        val database = openDatabase(file)
        try {
            val proxy = ProxyEntity(
                id = "p1",
                label = "Test",
                type = TelegramProxyType.SOCKS5,
                host = "127.0.0.1",
                port = 1080,
                addedAt = 42L
            )
            database.proxyDao().upsert(proxy)
            assertEquals(listOf(proxy), database.proxyDao().all())
        } finally {
            database.close()
            file.delete()
        }
    }

    @Test
    fun `raw file query runs against an empty database`() = runBlocking {
        val file = File.createTempFile("novodrive", ".db")
        val database = openDatabase(file)
        try {
            val ids = database.fileDao().idList(FileQueryBuilder.buildIds(FileQuerySpec()))
            assertTrue(ids.isEmpty())
        } finally {
            database.close()
            file.delete()
        }
    }

    @Test
    fun `observeAlbumsScoped prefers local or icon or unencrypted image cover`() = runBlocking {
        val file = File.createTempFile("novodrive-albums", ".db")
        val database = openDatabase(file)
        try {
            val chatId = 100L
            database.folderDao().upsert(
                FolderEntity(
                    id = "album-unenc",
                    chatId = chatId,
                    parentId = null,
                    name = "Trips",
                    createdAt = 1L,
                    modifiedAt = 1L
                )
            )
            database.folderDao().upsert(
                FolderEntity(
                    id = "album-local-vs-remote",
                    chatId = chatId,
                    parentId = null,
                    name = "LocalWins",
                    createdAt = 1L,
                    modifiedAt = 1L
                )
            )
            database.folderDao().upsert(
                FolderEntity(
                    id = "album-icon",
                    chatId = chatId,
                    parentId = null,
                    name = "IconWins",
                    createdAt = 1L,
                    modifiedAt = 1L
                )
            )

            // Newer encrypted remote video without icon must lose to older unencrypted remote image.
            database.fileDao().upsert(
                mediaFile(
                    id = "enc-vid",
                    folderId = "album-unenc",
                    chatId = chatId,
                    category = FileCategory.VIDEO,
                    isEncrypted = true,
                    localPath = null,
                    iconFileId = null,
                    modifiedAt = 500L
                )
            )
            database.fileDao().upsert(
                mediaFile(
                    id = "plain-img",
                    folderId = "album-unenc",
                    chatId = chatId,
                    category = FileCategory.IMAGE,
                    isEncrypted = false,
                    localPath = null,
                    iconFileId = null,
                    modifiedAt = 100L
                )
            )

            // Newer local video loses to older local image; newer unencrypted remote image loses to local image.
            database.fileDao().upsert(
                mediaFile(
                    id = "local-vid",
                    folderId = "album-local-vs-remote",
                    chatId = chatId,
                    category = FileCategory.VIDEO,
                    isEncrypted = false,
                    localPath = "/local/vid.mp4",
                    iconFileId = null,
                    modifiedAt = 900L
                )
            )
            database.fileDao().upsert(
                mediaFile(
                    id = "remote-img",
                    folderId = "album-local-vs-remote",
                    chatId = chatId,
                    category = FileCategory.IMAGE,
                    isEncrypted = false,
                    localPath = null,
                    iconFileId = null,
                    modifiedAt = 800L
                )
            )
            database.fileDao().upsert(
                mediaFile(
                    id = "local-img",
                    folderId = "album-local-vs-remote",
                    chatId = chatId,
                    category = FileCategory.IMAGE,
                    isEncrypted = true,
                    localPath = "/local/img.jpg",
                    iconFileId = null,
                    modifiedAt = 200L
                )
            )

            // Encrypted remote image with sidecar iconFileId beats newer encrypted image without icon.
            database.fileDao().upsert(
                mediaFile(
                    id = "enc-no-icon",
                    folderId = "album-icon",
                    chatId = chatId,
                    category = FileCategory.IMAGE,
                    isEncrypted = true,
                    localPath = null,
                    iconFileId = null,
                    modifiedAt = 700L
                )
            )
            database.fileDao().upsert(
                mediaFile(
                    id = "enc-with-icon",
                    folderId = "album-icon",
                    chatId = chatId,
                    category = FileCategory.IMAGE,
                    isEncrypted = true,
                    localPath = null,
                    iconFileId = "sidecar-1",
                    modifiedAt = 300L
                )
            )

            val albums = database.fileDao().observeAlbumsScoped(
                showHidden = false,
                showArchived = false,
                chatId = chatId
            ).first().associateBy { it.folderId }

            assertEquals("plain-img", albums["album-unenc"]?.coverFileId)
            assertEquals("local-img", albums["album-local-vs-remote"]?.coverFileId)
            assertEquals("enc-with-icon", albums["album-icon"]?.coverFileId)
        } finally {
            database.close()
            file.delete()
        }
    }

    private fun mediaFile(
        id: String,
        folderId: String,
        chatId: Long,
        category: FileCategory,
        isEncrypted: Boolean,
        localPath: String?,
        iconFileId: String?,
        modifiedAt: Long
    ) = FileEntity(
        id = id,
        folderId = folderId,
        name = if (category == FileCategory.IMAGE) "$id.jpg" else "$id.mp4",
        sizeBytes = 1024L,
        mimeType = if (category == FileCategory.IMAGE) "image/jpeg" else "video/mp4",
        category = category,
        localPath = localPath,
        contentHash = null,
        chatId = chatId,
        messageId = 1L,
        remoteFileId = "remote-$id",
        remoteUniqueId = "uniq-$id",
        backupState = BackupState.BACKED_UP,
        isEncrypted = isEncrypted,
        iconFileId = iconFileId,
        createdAt = modifiedAt,
        modifiedAt = modifiedAt,
        addedAt = modifiedAt
    )
}
