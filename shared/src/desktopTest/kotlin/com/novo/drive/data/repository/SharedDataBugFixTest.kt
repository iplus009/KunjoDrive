package com.novo.drive.data.repository

import com.novo.drive.core.common.AppResult
import com.novo.drive.core.crypto.KeyBackupCodec
import com.novo.drive.core.crypto.PassphraseKdf
import com.novo.drive.core.crypto.SecureFileDeleter
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.dispatchers.DispatcherProvider
import com.novo.drive.core.files.NoteStore
import com.novo.drive.core.files.StorageInspector
import com.novo.drive.core.media.MediaInfo
import com.novo.drive.core.media.MediaMetadataExtractor
import com.novo.drive.core.network.FamilyMemberPolicy
import com.novo.drive.core.network.KunjoUserDto
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramException
import com.novo.drive.core.telegram.TelegramUploadEvent
import com.novo.drive.core.telegram.TelegramUser
import com.novo.drive.core.transfer.CountingBackupSessionTracker
import com.novo.drive.core.transfer.FileParts
import com.novo.drive.core.transfer.TransferScheduler
import com.novo.drive.data.local.entity.ExclusionEntity
import com.novo.drive.data.local.entity.FileEntity
import com.novo.drive.data.local.entity.FilePartEntity
import com.novo.drive.data.local.entity.FolderEntity
import com.novo.drive.data.local.entity.FolderTombstoneEntity
import com.novo.drive.data.local.entity.OcrTextEntity
import com.novo.drive.data.local.entity.StorageChannelEntity
import com.novo.drive.data.local.entity.TransferEntity
import com.novo.drive.data.remote.telegram.RemoteFileManifest
import com.novo.drive.data.remote.telegram.RemoteFolderEntry
import com.novo.drive.data.remote.telegram.RemoteFolderState
import com.novo.drive.domain.model.BackupState
import com.novo.drive.domain.model.BackupTrigger
import com.novo.drive.domain.model.Exclusion
import com.novo.drive.domain.model.ExclusionType
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.domain.model.TransferState
import com.novo.drive.domain.model.TransferType
import com.novo.drive.domain.model.UserPreferences
import com.novo.drive.domain.repository.ChannelRepository
import com.novo.drive.domain.repository.ExclusionRepository
import com.novo.drive.domain.repository.SyncRepository
import com.novo.drive.domain.repository.SyncStats
import com.novo.drive.domain.repository.TransferRepository
import com.novo.drive.domain.usecase.DecideBackupActionUseCase
import com.novo.drive.domain.usecase.EvaluateExclusionsUseCase
import com.novo.drive.domain.usecase.ValidateUploadUseCase
import com.novo.drive.testing.unused
import java.io.File
import java.util.Base64
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedDataBugFixTest {

    private val harness = SyncHarness()
    private val database = harness.database
    private val files = database.fileDao()
    private val folders = database.folderDao()
    private val telegram = harness.telegram

    @After
    fun tearDown() = harness.close()

    @Test
    fun `BUG-07 FolderStateSynchronizer push aborts on fetchDocuments TelegramException instead of overwriting remote state`() =
        runBlocking {
            telegram.publishFolderState(
                RemoteFolderState(
                    folders = listOf(
                        RemoteFolderEntry(
                            id = "remote-only",
                            name = "RemoteOnly",
                            createdAt = 100,
                            modifiedAt = 100,
                            changedAt = 100
                        )
                    )
                )
            )
            telegram.onFetch = { throw TelegramException(500, "network down") }

            val result = runCatching { harness.folderState.push() }

            assertTrue(result.isFailure)
            assertTrue(telegram.uploads.isEmpty())
        }

    @Test
    fun `BUG-08 restoring trashed file and folder succeeds without FK crash when original parent was deleted`() =
        runBlocking {
            folders.upsert(folder("parent", null, "Parent"))
            folders.upsert(folder("child", "parent", "Child"))
            files.upsert(file("f1", "parent", "doc.txt"))

            val trash = trash()
            trash.moveFolderToTrash("parent")
            // Permanently delete the parent folder directly, leaving child & file pointing to missing preTrashParentId/preTrashFolderId
            folders.delete("parent")

            val fileRes = trash.restoreFiles(listOf("f1"))
            val folderRes = trash.restoreFolder("child")

            assertTrue(fileRes is AppResult.Success)
            assertTrue(folderRes is AppResult.Success)
            assertNull(files.byId("f1")!!.trashedAt)
            assertNull(files.byId("f1")!!.folderId)
            assertNull(folders.byId("child")!!.trashedAt)
            assertNull(folders.byId("child")!!.parentId)
        }

    @Test
    fun `BUG-09 renameFile does not overwrite unrelated existing file on disk and scopes names by chatId`() =
        runBlocking {
            val tempDir = File.createTempFile("rename-bug09", "").apply { delete(); mkdirs() }
            try {
                val aFile = File(tempDir, "a.txt").apply { writeText("content-a") }
                val bFile = File(tempDir, "b.txt").apply { writeText("precious-b") }
                files.upsert(file("f1", null, "a.txt", localPath = aFile.absolutePath, chatId = TEST_CHAT))
                // Another drive has a file named b.txt at root
                files.upsert(file("other-b", null, "b.txt", localPath = null, chatId = 999L))

                val res = fileRepository().renameFile("f1", "b.txt")

                assertTrue(res is AppResult.Success)
                // Cross-drive root name should NOT collide -> renamed cleanly to b.txt in DB
                assertEquals("b.txt", files.byId("f1")!!.name)
                // Unrelated local file b.txt on disk MUST NOT be overwritten
                assertEquals("precious-b", bFile.readText())
                assertTrue(aFile.exists())
                assertEquals(aFile.absolutePath, files.byId("f1")!!.localPath)
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `BUG-22 moveFolderToTrash marks descendant files pendingPublish`() = runBlocking {
        folders.upsert(folder("dir", null, "Docs"))
        files.upsert(file("f1", "dir", "a.pdf"))

        trash().moveFolderToTrash("dir")

        val trashed = files.byId("f1")!!
        assertNotNull(trashed.trashedAt)
        assertTrue(trashed.pendingPublish)
    }

    @Test
    fun `BUG-23 sync preserves part 0 remote mapping when part 0 precedes later part in same page`() =
        runBlocking {
            val whole = manifest("split-1", "video.mkv", FileParts.PART_SIZE * 2, "", null)
            val part0 = FileParts.asFirstPart(whole, 2)
            val part1 = whole.copy(
                version = RemoteFileManifest.PART_VERSION,
                partCount = 2,
                partIndex = 1,
                partOffset = FileParts.PART_SIZE,
                partSize = FileParts.PART_SIZE
            )
            // Higher messageId on part 0 so fetchDocuments (newest-first) yields part 0 BEFORE part 1
            telegram.documents = listOf(
                document(200, harness.caption(part0), FileParts.PART_SIZE),
                document(100, harness.caption(part1), FileParts.PART_SIZE)
            )

            harness.newSync().fullResync()

            val entity = files.byId("split-1")!!
            assertEquals(TEST_CHAT, entity.chatId)
            assertEquals(200L, entity.messageId)
            assertNotNull(entity.remoteFileId)
            assertEquals(2, database.filePartDao().partsOf("split-1").size)
        }

    @Test
    fun `BUG-24 sync reconcile preserves versionGroupId and versionNumber`() = runBlocking {
        files.upsert(
            file("v2", null, "report.pdf", messageId = 50L).copy(
                versionGroupId = "grp-1",
                versionNumber = 2
            )
        )
        telegram.documents = listOf(
            document(50L, harness.caption(manifest("v2", "report-updated.pdf")))
        )

        harness.newSync().fullResync()

        val updated = files.byId("v2")!!
        assertEquals("report-updated.pdf", updated.name)
        assertEquals("grp-1", updated.versionGroupId)
        assertEquals(2, updated.versionNumber)
    }

    @Test
    fun `BUG-26 ChannelOwnership claimUnowned handles colliding seeded exclusions without UNIQUE crash`() =
        runBlocking {
            val exclusions = database.exclusionDao()
            exclusions.upsert(ExclusionEntity("unowned-dot", null, ExclusionType.HIDDEN, ".", true, 1L))
            exclusions.upsert(ExclusionEntity("unowned-tmp", null, ExclusionType.EXTENSION, "tmp", true, 2L))
            exclusions.upsert(ExclusionEntity("owned-dot", TEST_CHAT, ExclusionType.HIDDEN, ".", true, 3L))

            ChannelOwnership(files, folders, exclusions).claimUnowned(TEST_CHAT)

            val owned = exclusions.enabled(TEST_CHAT)
            assertEquals(2, owned.size)
            assertTrue(owned.any { it.type == ExclusionType.EXTENSION && it.value == "tmp" })
            assertTrue(exclusions.enabled(null).isEmpty())
        }

    @Test
    fun `BUG-27 and BUG-28 KunjoAuthRepository passes telegramUserId on updateUsername and enforces SUB policy on resetPasswordVerified`() =
        runBlocking {
            val settings = FakeSettings(
                UserPreferences(kunjoUsername = "tg_user", kunjoAccountType = "MAIN", kunjoAuthHash = "")
            )
            val tgStub = object : TelegramClient by unused() {
                override suspend fun getCurrentUser(): TelegramUser = TelegramUser(
                    id = 424242L,
                    firstName = "Test",
                    lastName = "",
                    username = "tg",
                    phoneNumber = "",
                    isPremium = false
                )
            }
            val authRepo = KunjoAuthRepository(settings, tgStub)

            var passedAuthHash: String? = "unset"
            var passedTgId: Long? = null
            val renameResult = authRepo.updateUsernameWith(
                currentUsername = "tg_user",
                newUsername = "tg_user_new",
                fetchByUsername = { null },
                performUpdate = { _, _, authHash, tgId ->
                    passedAuthHash = authHash
                    passedTgId = tgId
                    true
                }
            )
            assertTrue(renameResult is KunjoAuthResult.Success)
            assertEquals("", passedAuthHash)
            assertEquals(424242L, passedTgId)

            val validSalt = Base64.getEncoder().encodeToString("1234567890abcdef".toByteArray())
            val subDto = KunjoUserDto(
                id = "sub-1",
                username = "sub_member",
                auth_hash = "old",
                encrypted_session_blob = "blob",
                encryption_salt = validSalt,
                iv_vector = "iv",
                primary_channel_id = -100777L,
                account_type = "SUB",
                telegram_user_id = 424242L
            )
            val resetResult = authRepo.resetPasswordVerified(
                username = "sub_member",
                newPassword = "newPassword123",
                freshSessionString = "",
                verifiedTelegramUserId = 424242L,
                fetchUser = { subDto },
                updateCredentials = { _, _, _, _, _, _ -> true },
                fetchSubPolicy = { FamilyMemberPolicy(max_stream_size_mb = 250, can_upload = false) }
            )
            assertTrue(resetResult is KunjoAuthResult.Success)
            val prefs = settings.preferences.first()
            assertEquals(false, prefs.kunjoCanUpload)
            assertEquals(250, prefs.kunjoMaxStreamSizeMb)
            assertEquals(-100777L, prefs.storageChatId)
        }

    @Test
    fun `BUG-29 KeyBackupRepositoryImpl createBackup fails when upload emits no Completed event`() =
        runBlocking {
            val incompleteTelegram = object : TelegramClient by unused() {
                override suspend fun ensureStorageChat(knownChatId: Long?): Long = TEST_CHAT
                override suspend fun fetchDocuments(
                    chatId: Long,
                    fromMessageId: Long,
                    limit: Int
                ) = telegram.fetchDocuments(chatId, fromMessageId, limit)

                override fun uploadDocument(
                    chatId: Long,
                    localPath: String,
                    fileName: String,
                    mimeType: String,
                    caption: String,
                    thumbnailPath: String?
                ): Flow<TelegramUploadEvent> = flowOf()
            }
            val keyStore = object : WrappedKeyRepository {
                private val map = mutableMapOf<String, ByteArray>()
                override fun getOrCreate(name: String, sizeBytes: Int): ByteArray =
                    map.getOrPut(name) { ByteArray(sizeBytes) { it.toByte() } }.copyOf()
                override fun get(name: String): ByteArray? = map[name]?.copyOf()
                override fun exists(name: String): Boolean = name in map
                override fun store(name: String, key: ByteArray) { map[name] = key.copyOf() }
                override fun wasRecreated(name: String): Boolean = false
            }
            val repo = KeyBackupRepositoryImpl(
                storagePaths = harness.storagePaths,
                telegramClient = incompleteTelegram,
                keyBackupCodec = KeyBackupCodec(PassphraseKdf(), StreamCrypto()),
                wrappedKeyRepository = keyStore,
                settingsRepository = harness.settings
            )

            val res = repo.createBackup("secret-pass".toCharArray(), "hint")

            assertTrue(res is AppResult.Failure)
        }

    @Test
    fun `BUG-30 copyFiles preserves chatId on local-only copy`() = runBlocking {
        files.upsert(
            file("local-1", null, "draft.txt", chatId = TEST_CHAT, messageId = null)
                .copy(remoteFileId = null, remoteUniqueId = null, backupState = BackupState.NONE)
        )

        val res = fileRepository().copyFiles(listOf("local-1"), null)

        assertEquals(AppResult.Success(1), res)
        val allNames = files.namesInFolder(null, TEST_CHAT)
        assertEquals(2, allNames.size)
    }

    @Test
    fun `BUG-31 FolderDao clearPendingPublish only clears the target drive`() = runBlocking {
        folders.upsert(folder("a1", null, "DriveA", chatId = TEST_CHAT).copy(pendingPublish = true))
        folders.upsert(folder("b1", null, "DriveB", chatId = 999L).copy(pendingPublish = true))

        folders.clearPendingPublish(TEST_CHAT)

        assertFalse(folders.byId("a1")!!.pendingPublish)
        assertTrue(folders.byId("b1")!!.pendingPublish)
        assertEquals(0, folders.pendingPublishCount(TEST_CHAT))
        assertEquals(1, folders.pendingPublishCount(999L))
    }

    @Test
    fun `BUG-33 queuedWithoutTransferFileIds ignores active transfers with null fileId`() =
        runBlocking {
            files.upsert(
                file("orphan-1", null, "pending.bin", chatId = TEST_CHAT, messageId = null)
                    .copy(remoteFileId = null, remoteUniqueId = null, backupState = BackupState.QUEUED)
            )
            database.transferDao().upsert(
                TransferEntity(
                    id = "t-null",
                    type = TransferType.UPLOAD,
                    fileId = null,
                    displayName = "internal",
                    localPath = null,
                    chatId = TEST_CHAT,
                    messageId = null,
                    remoteFileId = null,
                    sizeBytes = 10,
                    state = TransferState.RUNNING,
                    createdAt = 1L,
                    updatedAt = 1L
                )
            )

            val orphans = files.queuedWithoutTransferFileIds(TEST_CHAT)

            assertEquals(listOf("orphan-1"), orphans)
        }

    @Test
    fun `BUG-69 observeAlbumsScoped does not leak cover image from another drive`() = runBlocking {
        files.upsert(
            file("img-a", null, "a.jpg", chatId = TEST_CHAT)
                .copy(category = FileCategory.IMAGE, mimeType = "image/jpeg", modifiedAt = 1_000L)
        )
        files.upsert(
            file("img-b", null, "b.jpg", chatId = 999L)
                .copy(category = FileCategory.IMAGE, mimeType = "image/jpeg", modifiedAt = 9_000L)
        )

        val albums = files.observeAlbumsScoped(
            showHidden = false,
            showArchived = false,
            chatId = TEST_CHAT
        ).first()

        assertEquals(1, albums.size)
        assertEquals("img-a", albums.single().coverFileId)
    }

    @Test
    fun `BUG-72 deleteFilesPermanently cleans up ocr_texts rows`() = runBlocking {
        files.upsert(file("ocr-1", null, "scan.png", messageId = null).copy(remoteFileId = null))
        database.ocrTextDao().upsert(OcrTextEntity("ocr-1", "secret invoice text", 1_000L))

        val res = trash().deleteFilesPermanently(listOf("ocr-1"))

        assertTrue(res is AppResult.Success)
        assertNull(database.ocrTextDao().byFileId("ocr-1"))
    }

    @Test
    fun `T1_1 FolderStateSynchronizer publish throws and keeps remote docs and tombstones when upload emits no Completed`() =
        runBlocking {
            telegram.publishFolderState(
                RemoteFolderState(
                    folders = listOf(
                        RemoteFolderEntry(
                            id = "remote-1",
                            name = "RemoteFolder",
                            createdAt = 100L,
                            modifiedAt = 100L,
                            changedAt = 100L
                        )
                    ),
                    indexMessageId = 777L
                ),
                messageId = 900L
            )
            database.folderTombstoneDao().upsert(
                listOf(FolderTombstoneEntity(id = "other-tomb", chatId = 999L, deletedAt = 1L))
            )
            val incompleteClient = object : TelegramClient by telegram {
                override fun uploadDocument(
                    chatId: Long,
                    localPath: String,
                    fileName: String,
                    mimeType: String,
                    caption: String,
                    thumbnailPath: String?
                ): Flow<TelegramUploadEvent> = flowOf(TelegramUploadEvent.Progress(1L, 10L))
            }
            val synchronizer = FolderStateSynchronizer(
                storagePaths = harness.storagePaths,
                telegramClient = incompleteClient,
                folderDao = folders,
                tombstoneDao = database.folderTombstoneDao(),
                settingsRepository = harness.settings,
                streamCrypto = StreamCrypto(),
                wrappedKeyRepository = unused(),
                folderMerger = harness.folderMerger
            )

            val result = runCatching { synchronizer.push() }

            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is TelegramException)
            assertTrue(telegram.deletedMessages.isEmpty())
            assertEquals(1, database.folderTombstoneDao().inChat(999L).size)
            assertNull(synchronizer.indexMessageId)
        }

    @Test
    fun `T1_6 detach and forgetChat clear file_parts and reset partCount on local-retained split files`() =
        runBlocking {
            val partDao = database.filePartDao()
            files.upsert(
                file("split-local", null, "movie.mkv", localPath = "/tmp/movie.mkv", messageId = 100L)
                    .copy(partCount = 2, remoteBase = "base-1")
            )
            partDao.upsert(
                FilePartEntity("split-local", 0, TEST_CHAT, 100L, "r0", "u0", 0L, 10L, 10L, 1L)
            )
            partDao.upsert(
                FilePartEntity("split-local", 1, TEST_CHAT, 101L, "r1", "u1", 10L, 10L, 10L, 1L)
            )
            telegram.documents = emptyList()

            harness.newSync().fullResync()

            val detached = files.byId("split-local")!!
            assertNull(detached.messageId)
            assertEquals(0, detached.partCount)
            assertNull(detached.remoteBase)
            assertEquals(BackupState.NONE, detached.backupState)
            assertTrue(partDao.partsOf("split-local").isEmpty())

            // forgetChat path when storage chat changes
            files.upsert(
                file("split-remote-old", null, "cloud.mkv", localPath = null, chatId = TEST_CHAT, messageId = 200L)
                    .copy(partCount = 2)
            )
            partDao.upsert(
                FilePartEntity("split-remote-old", 0, TEST_CHAT, 200L, "rr0", "uu0", 0L, 10L, 10L, 1L)
            )
            files.upsert(
                file("split-local-old", null, "local.mkv", localPath = "/tmp/local.mkv", chatId = TEST_CHAT, messageId = 201L)
                    .copy(partCount = 2, remoteBase = "base-2")
            )
            partDao.upsert(
                FilePartEntity("split-local-old", 0, TEST_CHAT, 201L, "rl0", "ul0", 0L, 10L, 10L, 1L)
            )

            val otherChatClient = object : TelegramClient by telegram {
                override suspend fun ensureStorageChat(knownChatId: Long?): Long = 888L
            }
            val switchedSync = SyncRepositoryImpl(
                telegramClient = otherChatClient,
                fileDao = files,
                manifestCodec = harness.codec,
                pendingDeleteDao = database.pendingDeleteDao(),
                filePartDao = partDao,
                folderDao = folders,
                folderPathResolver = harness.folderPaths,
                activeChannel = harness.activeChannel,
                channelOwnership = ChannelOwnership(files, folders, database.exclusionDao()),
                folderStateSynchronizer = harness.folderState,
                folderMerger = harness.folderMerger,
                indexSnapshot = harness.indexSnapshot,
                publishScheduler = harness.scheduler,
                settingsRepository = harness.settings,
                database = database
            )
            switchedSync.fullResync()

            assertTrue(partDao.partsOf("split-remote-old").isEmpty())
            assertTrue(partDao.partsOf("split-local-old").isEmpty())
            val forgottenLocal = files.byId("split-local-old")!!
            assertNull(forgottenLocal.chatId)
            assertNull(forgottenLocal.messageId)
            assertEquals(0, forgottenLocal.partCount)
            assertNull(forgottenLocal.remoteBase)
            assertEquals(BackupState.NONE, forgottenLocal.backupState)
        }

    @Test
    fun `T1_6 sync reconcile clears preTrashFolderId on remote restore`() = runBlocking {
        folders.upsert(folder("old-dir", null, "OldDir"))
        folders.upsert(folder("new-dir", null, "NewDir"))
        files.upsert(
            file("restored-1", null, "doc.txt", messageId = 50L).copy(
                trashedAt = 1_000L,
                preTrashFolderId = "old-dir",
                remoteBase = FileBase.of(
                    manifest("restored-1", "doc.txt", modifiedAt = 1_000L).copy(trashedAt = 1_000L)
                ).toText()
            )
        )
        telegram.documents = listOf(
            document(
                50L,
                harness.caption(
                    manifest("restored-1", "doc.txt", folderPath = "NewDir", folderId = "new-dir", modifiedAt = 5_000L)
                )
            )
        )

        harness.newSync().fullResync()

        val restored = files.byId("restored-1")!!
        assertNull(restored.trashedAt)
        assertNull(restored.preTrashFolderId)
        assertEquals("new-dir", restored.folderId)
        assertEquals(0, files.countInFolder("old-dir"))
    }

    @Test
    fun `T1_7 copyFiles clears version linkage, publish flags, remoteBase, iconFileId, and partCount`() =
        runBlocking {
            files.upsert(
                file("src-1", null, "spec.pdf", chatId = TEST_CHAT, messageId = null).copy(
                    remoteFileId = null,
                    remoteUniqueId = null,
                    backupState = BackupState.NONE,
                    versionGroupId = "vg-1",
                    versionNumber = 4,
                    pendingPublish = true,
                    remoteBase = "{\"name\":\"spec.pdf\"}",
                    iconFileId = "icon-123",
                    partCount = 3
                )
            )

            val res = fileRepository().copyFiles(listOf("src-1"), null)

            assertEquals(AppResult.Success(1), res)
            val allInRoot = files.observeList(
                com.novo.drive.data.local.FileQueryBuilder.build(
                    com.novo.drive.domain.model.FileQuerySpec(chatId = TEST_CHAT)
                )
            ).first()
            val copied = allInRoot.single { it.id != "src-1" }
            assertNull(copied.versionGroupId)
            assertEquals(1, copied.versionNumber)
            assertFalse(copied.pendingPublish)
            assertNull(copied.remoteBase)
            assertNull(copied.iconFileId)
            assertEquals(0, copied.partCount)
        }

    @Test
    fun `T1_7 importLocalFile refreshes metadata and detaches stale remote mapping when disk file changes`() =
        runBlocking {
            val tempDir = File.createTempFile("import-t17", "").apply { delete(); mkdirs() }
            try {
                val diskFile = File(tempDir, "notes.txt").apply {
                    writeText("v1")
                    setLastModified(10_000L)
                }
                val repo = fileRepository()
                val first = (repo.importLocalFile(diskFile.absolutePath, null) as AppResult.Success).value
                val firstRow = files.byId(first.id)!!
                files.upsert(
                    firstRow.copy(
                        messageId = 77L,
                        remoteFileId = "remote-77",
                        remoteUniqueId = "unique-77",
                        backupState = BackupState.BACKED_UP,
                        partCount = 2,
                        iconFileId = "icon-77",
                        pendingPublish = true,
                        remoteBase = "old-base",
                        isEncrypted = true
                    )
                )
                database.filePartDao().upsert(
                    FilePartEntity(first.id, 0, TEST_CHAT, 77L, "r0", "u0", 0L, 1L, 1L, 1L)
                )

                diskFile.writeText("v2-updated-content")
                diskFile.setLastModified(20_000L)

                val second = (repo.importLocalFile(diskFile.absolutePath, null) as AppResult.Success).value
                val updated = files.byId(first.id)!!
                assertEquals(first.id, second.id)
                assertEquals(diskFile.length(), updated.sizeBytes)
                assertEquals(20_000L, updated.modifiedAt)
                assertFalse(updated.contentHash == firstRow.contentHash)
                assertNull(updated.messageId)
                assertNull(updated.remoteFileId)
                assertNull(updated.remoteUniqueId)
                assertEquals(BackupState.NONE, updated.backupState)
                assertEquals(0, updated.partCount)
                assertNull(updated.iconFileId)
                assertFalse(updated.pendingPublish)
                assertNull(updated.remoteBase)
                assertFalse(updated.isEncrypted)
                assertTrue(database.filePartDao().partsOf(first.id).isEmpty())
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `T1_8 BackupRepositoryImpl runBackup initializes new rows as NONE and resets rejected QUEUED files`() =
        runBlocking {
            val backupDir = File.createTempFile("backup-t18", "").apply { delete(); mkdirs() }
            try {
                val small = File(backupDir, "small.txt").apply { writeText("1234567890") } // 10B
                val rejected = File(backupDir, "rejected.txt").apply { writeText("x".repeat(100)) } // 100B
                val staleRejected = File(backupDir, "stale.txt").apply { writeText("y".repeat(100)) } // 100B
                files.upsert(
                    file(
                        id = "stale-queued",
                        folderId = null,
                        name = staleRejected.name,
                        localPath = staleRejected.absolutePath,
                        chatId = TEST_CHAT,
                        messageId = null
                    ).copy(
                        sizeBytes = staleRejected.length(),
                        modifiedAt = staleRejected.lastModified(),
                        backupState = BackupState.QUEUED
                    )
                )

                val settings = FakeSettings(
                    UserPreferences(storageChatId = TEST_CHAT, encryptFiles = true)
                )
                val tracker = CountingBackupSessionTracker(database.transferDao(), database.backupDao())
                val unavailableFilesDir = File(backupDir, "missing-files-dir")
                val unavailablePaths = object : com.novo.drive.core.files.AppStoragePaths by harness.storagePaths {
                    override val filesDir: File = unavailableFilesDir
                    override val externalStorageRoot: File? = null
                }
                val readyPaths = object : com.novo.drive.core.files.AppStoragePaths by harness.storagePaths {
                    override val filesDir: File = File(backupDir, "ready-files").also { it.mkdirs() }
                    override val externalStorageRoot: File? = null
                }
                val limitsClient = object : TelegramClient by telegram {
                    override suspend fun getLimits() =
                        com.novo.drive.core.telegram.TelegramLimits.REGULAR
                }
                val storageInspector = StorageInspector(unavailablePaths)
                val transferRepo = TransferRepositoryImpl(
                    transferDao = database.transferDao(),
                    fileDao = files,
                    telegramClient = limitsClient,
                    transferScheduler = object : TransferScheduler {
                        override fun kick(allowMetered: Boolean) = Unit
                        override fun rekick(allowMetered: Boolean) = Unit
                    },
                    settingsRepository = settings,
                    validateUpload = ValidateUploadUseCase(),
                    storageInspector = storageInspector,
                    backupSessionTracker = tracker
                )
                val channelRepo = object : ChannelRepository by unused() {
                    override suspend fun backupFolders(chatId: Long): Set<String> =
                        setOf(backupDir.absolutePath)
                }
                val exclusionRepo = object : ExclusionRepository by unused() {
                    override suspend fun getEnabled(): List<Exclusion> = emptyList()
                }
                val dispatchers = object : DispatcherProvider {
                    override val io: CoroutineDispatcher = Dispatchers.Unconfined
                    override val default: CoroutineDispatcher = Dispatchers.Unconfined
                    override val main: CoroutineDispatcher = Dispatchers.Unconfined
                }
                val metadataExtractor = object : MediaMetadataExtractor {
                    override fun extract(file: File, mimeType: String) = MediaInfo(null, null, null)
                }
                val backupRepo = BackupRepositoryImpl(
                    backupDao = database.backupDao(),
                    fileDao = files,
                    transferDao = database.transferDao(),
                    transferRepository = transferRepo,
                    backupSessionTracker = tracker,
                    exclusionRepository = exclusionRepo,
                    settingsRepository = settings,
                    decideBackupAction = DecideBackupActionUseCase(EvaluateExclusionsUseCase()),
                    mediaMetadataExtractor = metadataExtractor,
                    folderPathResolver = harness.folderPaths,
                    fileRepository = fileRepository(),
                    channelRepository = channelRepo,
                    storagePaths = unavailablePaths,
                    dispatchers = dispatchers
                )

                val res = backupRepo.startBackup(BackupTrigger.MANUAL)
                assertTrue(res is AppResult.Success)
                assertNull((res as AppResult.Success).value)

                val smallRow = files.byLocalPath(small.absolutePath, TEST_CHAT)!!
                val rejectedRow = files.byLocalPath(rejected.absolutePath, TEST_CHAT)!!
                val staleRow = files.byId("stale-queued")!!
                assertEquals(BackupState.NONE, smallRow.backupState)
                assertEquals(BackupState.NONE, rejectedRow.backupState)
                assertEquals(BackupState.NONE, staleRow.backupState)

                // Now with real available space, queued files transition to QUEUED
                val readyTransferRepo = TransferRepositoryImpl(
                    transferDao = database.transferDao(),
                    fileDao = files,
                    telegramClient = limitsClient,
                    transferScheduler = object : TransferScheduler {
                        override fun kick(allowMetered: Boolean) = Unit
                        override fun rekick(allowMetered: Boolean) = Unit
                    },
                    settingsRepository = settings,
                    validateUpload = ValidateUploadUseCase(),
                    storageInspector = StorageInspector(readyPaths),
                    backupSessionTracker = tracker
                )
                val readyBackupRepo = BackupRepositoryImpl(
                    backupDao = database.backupDao(),
                    fileDao = files,
                    transferDao = database.transferDao(),
                    transferRepository = readyTransferRepo,
                    backupSessionTracker = tracker,
                    exclusionRepository = exclusionRepo,
                    settingsRepository = settings,
                    decideBackupAction = DecideBackupActionUseCase(EvaluateExclusionsUseCase()),
                    mediaMetadataExtractor = metadataExtractor,
                    folderPathResolver = harness.folderPaths,
                    fileRepository = fileRepository(),
                    channelRepository = channelRepo,
                    storagePaths = readyPaths,
                    dispatchers = dispatchers
                )
                val readyRes = readyBackupRepo.startBackup(BackupTrigger.MANUAL)
                assertTrue(readyRes is AppResult.Success)
                assertNotNull((readyRes as AppResult.Success).value)
                assertEquals(BackupState.QUEUED, files.byLocalPath(small.absolutePath, TEST_CHAT)!!.backupState)
            } finally {
                backupDir.deleteRecursively()
            }
        }

    @Test
    fun `T1_10 ChannelRepositoryImpl switchTo avoids redundant incrementalSync right after fullResync`() =
        runBlocking {
            val channelDao = database.storageChannelDao()
            channelDao.upsert(
                StorageChannelEntity(
                    chatId = 555L,
                    title = "Drive 2",
                    addedAt = 1L,
                    lastOpenedAt = 0L
                )
            )
            channelDao.upsert(
                StorageChannelEntity(
                    chatId = 666L,
                    title = "Drive 3",
                    addedAt = 1L,
                    lastOpenedAt = 0L
                )
            )
            files.upsert(file("existing-in-666", null, "a.txt", chatId = 666L))

            var fullCalls = 0
            var incCalls = 0
            val syncSpy = object : SyncRepository by unused() {
                override suspend fun fullResync(): AppResult<SyncStats> {
                    fullCalls++
                    return AppResult.Success(SyncStats(0, 0, 0, 0))
                }

                override suspend fun incrementalSync(): AppResult<SyncStats> {
                    incCalls++
                    return AppResult.Success(SyncStats(0, 0, 0, 0))
                }
            }
            val exclusionRepo = object : ExclusionRepository by unused() {
                override suspend fun ensureDefaults(chatId: Long) = Unit
            }
            val repo = ChannelRepositoryImpl(
                channelDao = channelDao,
                telegramClient = telegram,
                settingsRepository = harness.settings,
                syncRepository = syncSpy,
                channelOwnership = ChannelOwnership(files, folders, database.exclusionDao()),
                exclusionRepository = exclusionRepo
            )

            // Empty channel -> fullResync only, no redundant incrementalSync
            val r1 = repo.switchTo(555L, index = true)
            assertTrue(r1 is AppResult.Success)
            assertEquals(1, fullCalls)
            assertEquals(0, incCalls)

            // Already-indexed channel with lastOpenedAt == 0L -> incrementalSync runs once
            val r2 = repo.switchTo(666L, index = true)
            assertTrue(r2 is AppResult.Success)
            assertEquals(1, fullCalls)
            assertEquals(1, incCalls)
        }

    private fun fileRepository() = FileRepositoryImpl(
        fileDao = files,
        folderDao = folders,
        filePartDao = database.filePartDao(),
        publishScheduler = harness.scheduler,
        localCopyDeleter = unused(),
        telegramClient = telegram,
        manifestCodec = harness.codec,
        folderPathResolver = harness.folderPaths,
        activeChannel = harness.activeChannel,
        noteStore = NoteStore(harness.storagePaths),
        streamCrypto = StreamCrypto(),
        wrappedKeyRepository = unused(),
        settingsRepository = harness.settings,
        fileImporter = unused(),
        pendingDeleteDao = database.pendingDeleteDao()
    )

    private fun trash() = TrashRepositoryImpl(
        storagePaths = harness.storagePaths,
        fileDao = files,
        folderDao = folders,
        backupDao = database.backupDao(),
        thumbnailDao = database.thumbnailDao(),
        telegramClient = telegram,
        secureFileDeleter = SecureFileDeleter(),
        publishScheduler = harness.scheduler,
        pendingDeleteDao = database.pendingDeleteDao(),
        filePartDao = database.filePartDao(),
        activeChannel = harness.activeChannel,
        transferRepository = object : TransferRepository by unused() {
            override suspend fun cancelForFiles(fileIds: List<String>) = Unit
        },
        tombstoneDao = database.folderTombstoneDao(),
        ocrTextDao = database.ocrTextDao(),
        cacheDao = database.cacheDao()
    )

    private fun folder(id: String, parentId: String?, name: String, chatId: Long = TEST_CHAT) =
        FolderEntity(
            id = id,
            chatId = chatId,
            parentId = parentId,
            name = name,
            createdAt = 1_000,
            modifiedAt = 1_000,
            changedAt = 1_000
        )

    private fun file(
        id: String,
        folderId: String?,
        name: String,
        localPath: String? = null,
        chatId: Long = TEST_CHAT,
        messageId: Long? = 40L
    ) = FileEntity(
        id = id,
        folderId = folderId,
        name = name,
        sizeBytes = 10,
        mimeType = "text/plain",
        category = FileCategory.DOCUMENT,
        localPath = localPath,
        contentHash = null,
        chatId = chatId,
        messageId = messageId,
        remoteFileId = if (messageId != null) "remote-$id" else null,
        remoteUniqueId = if (messageId != null) "unique-$id" else null,
        backupState = if (messageId != null) BackupState.BACKED_UP else BackupState.NONE,
        createdAt = 1_000,
        modifiedAt = 1_000,
        addedAt = 1_000
    )
}
