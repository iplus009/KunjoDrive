package com.novo.drive.data.repository

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import com.novo.drive.core.common.AppError
import com.novo.drive.core.common.AppResult
import com.novo.drive.core.crypto.CryptoKeys
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.files.FileImporter
import com.novo.drive.core.files.FileNameUtils
import com.novo.drive.core.files.Hashing
import com.novo.drive.core.files.LocalCleanup
import com.novo.drive.core.files.LocalCopyDeleter
import com.novo.drive.core.files.Markdown
import com.novo.drive.core.files.MimeTypes
import com.novo.drive.core.files.NoteStore
import com.novo.drive.core.publish.PublishScheduler
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramDownloadEvent
import com.novo.drive.core.telegram.TelegramException
import com.novo.drive.core.transfer.FileParts
import com.novo.drive.data.local.FileQueryBuilder
import com.novo.drive.data.local.dao.FileDao
import com.novo.drive.data.local.dao.FilePartDao
import com.novo.drive.data.local.dao.FolderDao
import com.novo.drive.data.local.dao.PendingDeleteDao
import com.novo.drive.data.local.entity.FileEntity
import com.novo.drive.data.local.entity.FilePartEntity
import com.novo.drive.data.local.entity.FolderEntity
import com.novo.drive.data.local.entity.PendingDeleteEntity
import com.novo.drive.data.mapper.toDomain
import com.novo.drive.data.remote.telegram.ManifestCodec
import com.novo.drive.data.remote.telegram.RemoteFileManifest
import com.novo.drive.domain.model.BackupState
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.domain.model.DriveFolder
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.domain.model.FileQuerySpec
import com.novo.drive.domain.model.FileSortField
import com.novo.drive.domain.model.LinkMetadata
import com.novo.drive.domain.model.MediaAlbum
import com.novo.drive.domain.model.SortDirection
import com.novo.drive.domain.model.StorageSlice
import com.novo.drive.domain.repository.FileRepository
import com.novo.drive.domain.repository.SettingsRepository
import com.novo.drive.domain.usecase.FolderCycleCheck
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import java.io.File
import java.net.URI
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class FileRepositoryImpl(
    private val fileDao: FileDao,
    private val folderDao: FolderDao,
    private val filePartDao: FilePartDao,
    private val publishScheduler: PublishScheduler,
    private val localCopyDeleter: LocalCopyDeleter,
    private val telegramClient: TelegramClient,
    private val manifestCodec: ManifestCodec,
    private val folderPathResolver: FolderPathResolver,
    private val activeChannel: ActiveChannel,
    private val noteStore: NoteStore,
    private val streamCrypto: StreamCrypto,
    private val wrappedKeyRepository: WrappedKeyRepository,
    private val settingsRepository: SettingsRepository,
    private val fileImporter: FileImporter,
    private val pendingDeleteDao: PendingDeleteDao
) : FileRepository {

    override suspend fun resolveImportFolder(relativePath: String, parentId: String?): String? =
        if (relativePath.isBlank()) {
            parentId
        } else {
            folderPathResolver.resolveOrCreate(relativePath, startParentId = parentId)
        }

    override suspend fun sweepImportOrphans() {
        fileDao.reclaimableLocalCopies()
            .filter { fileImporter.isStaged(it.localPath) }
            .forEach { ref ->
                File(ref.localPath).delete()
                fileDao.setLocalPath(ref.id, null)
            }
        fileImporter.sweepOrphans(fileDao.allLocalPaths().toSet())
    }

    override fun pagedFiles(spec: FileQuerySpec): Flow<PagingData<DriveFile>> =
        activeChannel.observe().flatMapLatest { chatId ->
            Pager(
                config = PagingConfig(
                    pageSize = 60,
                    prefetchDistance = 120,
                    enablePlaceholders = false
                ),
                pagingSourceFactory = {
                    fileDao.pagingSource(FileQueryBuilder.build(spec.copy(chatId = chatId)))
                }
            ).flow.map { paging -> paging.map { it.toDomain() } }
        }

    override fun observeFiles(spec: FileQuerySpec): Flow<List<DriveFile>> =
        activeChannel.observe().flatMapLatest { chatId ->
            fileDao.observeList(FileQueryBuilder.build(spec.copy(chatId = chatId)))
                .map { list -> list.map { it.toDomain() } }
        }

    override suspend fun fileIdsInTree(folderId: String): List<String> {
        val ids = mutableListOf<String>()
        var frontier = listOf(folderId)
        var guard = 0
        val chatId = activeChannel.id()
        while (frontier.isNotEmpty() && guard++ < MAX_FOLDER_DEPTH) {
            for (id in frontier) {
                ids += fileDao.filesInFolder(id, chatId).map { it.id }
            }
            frontier = frontier.flatMap { parent ->
                folderDao.childrenOf(parent, chatId).map { it.id }
            }
        }
        return ids
    }

    override suspend fun fileIds(spec: FileQuerySpec): List<String> =
        fileDao.idList(FileQueryBuilder.buildIds(spec.copy(chatId = activeChannel.id())))

    override fun observeFile(id: String): Flow<DriveFile?> =
        fileDao.observeById(id).map { it?.toDomain() }

    override suspend fun getFile(id: String): DriveFile? = fileDao.byId(id)?.toDomain()

    override suspend fun getFiles(ids: List<String>): List<DriveFile> =
        ids.chunked(SQL_BATCH).flatMap { fileDao.byIds(it) }.map { it.toDomain() }

    override fun observeRecent(limit: Int): Flow<List<DriveFile>> =
        activeChannel.observe().flatMapLatest { chatId ->
            fileDao.observeRecent(limit, chatId).map { list -> list.map { it.toDomain() } }
        }

    override fun observeAlbums(
        showHidden: Boolean,
        showArchived: Boolean
    ): Flow<List<MediaAlbum>> =
        activeChannel.observe().flatMapLatest { chatId ->
            fileDao.observeAlbumsScoped(showHidden, showArchived, chatId).map { list ->
                list.map { it.toDomain() }
            }
        }

    override fun observeFolders(
        parentId: String?,
        showHidden: Boolean,
        showArchived: Boolean,
        sortField: FileSortField,
        sortDirection: SortDirection
    ): Flow<List<DriveFolder>> =
        activeChannel.observe().flatMapLatest { chatId ->
            folderDao.observeChildrenWithCountsScoped(parentId, chatId, showHidden, showArchived)
                .map { list -> list.map { it.toDomain() }.sortedBy(sortField, sortDirection) }
        }

    /**
     * Folders carry no size, type or backup state, so those fields fall back to
     * the name while still honouring the chosen direction.
     */
    private fun List<DriveFolder>.sortedBy(
        field: FileSortField,
        direction: SortDirection
    ): List<DriveFolder> {
        val ordered = when (field) {
            FileSortField.DATE_MODIFIED -> sortedBy { it.modifiedAt }
            FileSortField.DATE_ADDED -> sortedBy { it.createdAt }
            FileSortField.SIZE -> sortedBy { it.fileCount + it.folderCount }
            else -> sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        }
        return if (direction == SortDirection.ASCENDING) ordered else ordered.reversed()
    }

    override fun searchFolders(
        nameQuery: String,
        showHidden: Boolean,
        showArchived: Boolean
    ): Flow<List<DriveFolder>> =
        activeChannel.observe().flatMapLatest { chatId ->
            folderDao.observeMatchingWithCountsScoped(
                pattern = "%${escapeLike(nameQuery)}%",
                chatId = chatId,
                showHidden = showHidden,
                showArchived = showArchived,
                limit = FOLDER_SEARCH_LIMIT
            ).map { list -> list.map { it.toDomain() } }
        }

    override fun observeStorageByCategory(): Flow<List<StorageSlice>> =
        activeChannel.observe().flatMapLatest { chatId ->
            fileDao.observeUsageByCategory(chatId).map { rows ->
                rows.map { StorageSlice(it.category, it.fileCount, it.totalBytes) }
            }
        }

    override fun observeFolder(id: String): Flow<DriveFolder?> =
        folderDao.observeById(id).map { it?.toDomain() }

    override suspend fun getFolder(id: String): DriveFolder? = folderDao.byId(id)?.toDomain()

    override fun observeFavoriteFolders(): Flow<List<DriveFolder>> =
        activeChannel.observe().flatMapLatest { chatId ->
            folderDao.observeFavorites(chatId).map { list -> list.map { it.toDomain() } }
        }

    override fun observeAvailableOfflineFolders(): Flow<List<DriveFolder>> =
        activeChannel.observe().flatMapLatest { chatId ->
            folderDao.observeAvailableOffline(chatId).map { list -> list.map { it.toDomain() } }
        }

    override fun observeAvailableOfflineMissingIds(): Flow<List<String>> =
        activeChannel.observe().flatMapLatest { chatId ->
            fileDao.observeAvailableOfflineMissingIds(chatId)
        }

    override fun observeArchivedFolders(): Flow<List<DriveFolder>> =
        activeChannel.observe().flatMapLatest { chatId ->
            folderDao.observeArchived(chatId).map { list -> list.map { it.toDomain() } }
        }

    override fun observeHiddenFolders(): Flow<List<DriveFolder>> =
        activeChannel.observe().flatMapLatest { chatId ->
            folderDao.observeHidden(chatId).map { list -> list.map { it.toDomain() } }
        }

    override suspend fun folderNamesIn(parentId: String?): List<String> =
        folderDao.namesIn(parentId, activeChannel.id())

    override suspend fun createFolder(parentId: String?, name: String): AppResult<DriveFolder> {
        val sanitized = FileNameUtils.sanitize(name)
        val siblings = folderDao.namesIn(parentId, activeChannel.id())
        if (siblings.any { it.equals(sanitized, ignoreCase = true) }) {
            return AppResult.Failure(AppError.FolderNameTaken)
        }
        val now = System.currentTimeMillis()
        val folder = FolderEntity(
            id = UUID.randomUUID().toString(),
            chatId = activeChannel.id(),
            parentId = parentId,
            name = sanitized,
            createdAt = now,
            modifiedAt = now,
            changedAt = now
        )
        folderDao.upsert(folder)
        markFolderStateDirty()
        return AppResult.Success(folder.toDomain())
    }

    override suspend fun renameFile(id: String, newName: String): AppResult<Unit> {
        val file = fileDao.byId(id) ?: return AppResult.Failure(AppError.NotFound)
        val sanitized = FileNameUtils.sanitize(newName)
        val chatId = file.chatId ?: activeChannel.id()
        val siblingNames = fileDao.namesInFolderExcluding(file.folderId, chatId, id)
        val unique = FileNameUtils.uniqueName(sanitized) { candidate ->
            siblingNames.any { it.equals(candidate, ignoreCase = true) }
        }
        if (unique == file.name) return AppResult.Success(Unit)
        val now = System.currentTimeMillis()
        fileDao.rename(id, unique, now)

        file.localPath?.let { path ->
            val localFile = File(path)
            if (localFile.exists()) {
                val renamed = File(localFile.parentFile, unique)
                val sameFile = runCatching { localFile.canonicalFile == renamed.canonicalFile }
                    .getOrDefault(false)
                if ((sameFile || !renamed.exists()) && localFile.renameTo(renamed)) {
                    fileDao.setLocalPath(id, renamed.absolutePath)
                }
            }
        }
        markFilesDirty(listOf(id))
        return AppResult.Success(Unit)
    }

    override suspend fun renameFolder(id: String, newName: String): AppResult<Unit> {
        val folder = folderDao.byId(id) ?: return AppResult.Failure(AppError.NotFound)
        val sanitized = FileNameUtils.sanitize(newName)
        if (sanitized == folder.name) return AppResult.Success(Unit)
        val siblings = folderDao.namesInExcluding(
            folder.parentId,
            activeChannel.id(),
            id
        )
        if (siblings.any { it.equals(sanitized, ignoreCase = true) }) {
            return AppResult.Failure(AppError.FolderNameTaken)
        }
        folderDao.rename(id, sanitized, System.currentTimeMillis())
        markFolderStateDirty()
        markFolderContentsDirty(id)
        return AppResult.Success(Unit)
    }

    override suspend fun moveFiles(ids: List<String>, targetFolderId: String?): AppResult<Unit> {
        if (targetFolderId != null && folderDao.byId(targetFolderId) == null) {
            return AppResult.Failure(AppError.NotFound)
        }
        val now = System.currentTimeMillis()
        ids.chunked(SQL_BATCH).forEach { fileDao.move(it, targetFolderId, now) }
        markFilesDirty(ids)
        return AppResult.Success(Unit)
    }

    override suspend fun copyFiles(
        ids: List<String>,
        targetFolderId: String?
    ): AppResult<Int> {
        if (targetFolderId != null && folderDao.byId(targetFolderId) == null) {
            return AppResult.Failure(AppError.NotFound)
        }
        val activeChatId = activeChannel.id()
        val existingNames = fileDao.namesInFolder(targetFolderId, activeChatId).toMutableList()
        var copied = 0
        var lastError: AppError? = null

        val sources = ids.chunked(SQL_BATCH).flatMap { fileDao.byIds(it) }
        for (source in sources) {
            val name = FileNameUtils.uniqueName(source.name) { candidate ->
                existingNames.any { it.equals(candidate, ignoreCase = true) }
            }
            val now = System.currentTimeMillis()
            val copy = source.copy(
                id = UUID.randomUUID().toString(),
                folderId = targetFolderId,
                name = name,
                chatId = source.chatId ?: activeChatId,
                messageId = null,
                remoteFileId = null,
                remoteUniqueId = null,
                backupState = BackupState.NONE,
                localPath = null,
                trashedAt = null,
                preTrashFolderId = null,
                pendingPublish = false,
                partCount = 0,
                iconFileId = null,
                remoteBase = null,
                versionGroupId = null,
                versionNumber = 1,
                addedAt = now,
                modifiedAt = now
            )

            val remoteFileId = source.remoteFileId
            val sourceChatId = source.chatId
            if (remoteFileId != null && sourceChatId != null) {
                when (val result = copyRemote(source, copy, remoteFileId, sourceChatId)) {
                    is AppResult.Success -> {
                        val (copiedEntity, copiedParts) = result.value
                        val localCopy = duplicateLocalCopy(source.localPath, name)
                        fileDao.upsert(copiedEntity.copy(localPath = localCopy))
                        copiedParts.forEach { filePartDao.upsert(it) }
                        existingNames.add(name)
                        copied++
                    }

                    is AppResult.Failure -> lastError = result.error
                }
            } else {
                val localCopy = duplicateLocalCopy(source.localPath, name)
                fileDao.upsert(copy.copy(localPath = localCopy))
                existingNames.add(name)
                copied++
            }
        }
        return if (copied == 0 && lastError != null) {
            AppResult.Failure(lastError)
        } else {
            AppResult.Success(copied)
        }
    }

    private suspend fun copyRemote(
        source: FileEntity,
        copy: FileEntity,
        remoteFileId: String,
        chatId: Long
    ): AppResult<Pair<FileEntity, List<FilePartEntity>>> {
        val clonedParts = mutableListOf<FilePartEntity>()
        return try {
            val baseManifest = RemoteFileManifest(
                fileId = copy.id,
                name = copy.name,
                folderPath = folderPathResolver.pathOf(copy.folderId),
                folderId = copy.folderId,
                mimeType = copy.mimeType,
                sizeBytes = copy.sizeBytes,
                contentHash = copy.contentHash,
                hidden = copy.isHidden,
                archived = copy.isArchived,
                favorite = copy.isFavorite,
                encrypted = copy.isEncrypted,
                createdAt = copy.createdAt,
                modifiedAt = copy.modifiedAt,
                width = copy.width,
                height = copy.height,
                durationMs = copy.durationMs
            )
            val sourceParts = if (source.partCount > 1) filePartDao.partsOf(source.id) else emptyList()
            if (sourceParts.size > 1) {
                val partCount = sourceParts.size
                for (part in sourceParts) {
                    val partRemoteId = part.remoteFileId
                        ?: throw TelegramException(404, "Missing remote part ${part.partIndex + 1}")
                    val partManifest = baseManifest.copy(
                        version = RemoteFileManifest.PART_VERSION,
                        partCount = partCount,
                        partIndex = part.partIndex,
                        partOffset = part.plainOffset,
                        partSize = part.plainSize
                    )
                    val partFileName = if (copy.isEncrypted) {
                        FileParts.nameFor(copy.id, part.partIndex)
                    } else {
                        FileParts.nameFor(copy.name, part.partIndex)
                    }
                    val doc = telegramClient.copyDocument(
                        chatId = chatId,
                        remoteFileId = partRemoteId,
                        fileName = partFileName,
                        mimeType = if (copy.isEncrypted) "application/octet-stream" else copy.mimeType,
                        caption = manifestCodec.encode(partManifest, copy.isEncrypted)
                    )
                    clonedParts += FilePartEntity(
                        fileId = copy.id,
                        partIndex = part.partIndex,
                        chatId = doc.chatId,
                        messageId = doc.messageId,
                        remoteFileId = doc.remoteFileId,
                        remoteUniqueId = doc.uniqueFileId,
                        plainOffset = part.plainOffset,
                        plainSize = part.plainSize,
                        storedSize = part.storedSize,
                        uploadedAt = System.currentTimeMillis()
                    )
                }
                val first = clonedParts.minBy { it.partIndex }
                AppResult.Success(
                    copy.copy(
                        chatId = first.chatId,
                        messageId = first.messageId,
                        remoteFileId = first.remoteFileId,
                        remoteUniqueId = first.remoteUniqueId,
                        partCount = clonedParts.size,
                        backupState = BackupState.BACKED_UP
                    ) to clonedParts
                )
            } else {
                val document = telegramClient.copyDocument(
                    chatId = chatId,
                    remoteFileId = remoteFileId,
                    fileName = if (copy.isEncrypted) "${copy.id}.tde" else copy.name,
                    mimeType = if (copy.isEncrypted) "application/octet-stream" else copy.mimeType,
                    caption = manifestCodec.encode(baseManifest, copy.isEncrypted)
                )
                AppResult.Success(
                    copy.copy(
                        chatId = document.chatId,
                        messageId = document.messageId,
                        remoteFileId = document.remoteFileId,
                        remoteUniqueId = document.uniqueFileId,
                        partCount = 0,
                        backupState = BackupState.BACKED_UP
                    ) to emptyList()
                )
            }
        } catch (e: TelegramException) {
            val leakedIds = clonedParts.mapNotNull { it.messageId }
            if (leakedIds.isNotEmpty()) {
                runCatching { telegramClient.deleteMessages(chatId, leakedIds) }
            }
            AppResult.Failure(
                if (e.isRateLimit) AppError.RateLimited(e.retryAfterSeconds ?: 0)
                else AppError.TelegramError(e.code, e.message)
            )
        }
    }

    private fun duplicateLocalCopy(sourcePath: String?, name: String): String? {
        val source = sourcePath?.let(::File)?.takeIf { it.exists() } ?: return null
        val target = File(source.parentFile, name)
        return runCatching { source.copyTo(target, overwrite = false).absolutePath }
            .getOrNull()
    }

    override suspend fun moveFolder(id: String, targetParentId: String?): AppResult<Unit> {
        if (FolderCycleCheck.createsCycle(id, targetParentId, ancestorsOf(targetParentId))) {
            return AppResult.Failure(
                AppError.FolderInsideItself
            )
        }
        folderDao.move(id, targetParentId, System.currentTimeMillis())
        markFolderStateDirty()
        markFolderContentsDirty(id)
        return AppResult.Success(Unit)
    }

    override fun observeReclaimableBytes(): Flow<Long> =
        activeChannel.observe().flatMapLatest { chatId ->
            fileDao.observeReclaimableBytes(chatId)
        }

    override suspend fun freeUpSpace(): AppResult<LocalCleanup> =
        deleteLocalCopy(fileDao.reclaimableFileIds(activeChannel.id()))

    private suspend fun ancestorsOf(folderId: String?): List<String> {
        val chain = mutableListOf<String>()
        var cursor = folderId
        var guard = 0
        while (cursor != null && guard++ < MAX_FOLDER_DEPTH) {
            chain += cursor
            cursor = folderDao.byId(cursor)?.parentId
        }
        return chain
    }

    /**
     * Marks rows by folder instead of walking files: a rename can cover thousands of captions
     * without blocking the caller.
     */
    private suspend fun markFolderContentsDirty(folderId: String) {
        var frontier = listOf(folderId)
        var guard = 0
        while (frontier.isNotEmpty() && guard++ < MAX_FOLDER_DEPTH) {
            frontier.chunked(SQL_BATCH).forEach { fileDao.markPendingPublishInFolders(it) }
            frontier = frontier.flatMap { parent ->
                folderDao.childrenOf(parent, activeChannel.id()).map { it.id }
            }
        }
        publishScheduler.kick()
    }

    private suspend fun markFilesDirty(ids: List<String>) {
        if (ids.isEmpty()) return
        ids.chunked(SQL_BATCH).forEach { fileDao.markPendingPublish(it) }
        publishScheduler.kick()
    }

    private suspend fun markFolderStateDirty() {
        folderDao.markPendingPublish(activeChannel.id())
        publishScheduler.kick()
    }

    override suspend fun setFilesAvailableOffline(ids: List<String>, available: Boolean) {
        ids.chunked(SQL_BATCH).forEach { fileDao.setAvailableOffline(it, available) }
    }

    override suspend fun setFolderAvailableOffline(id: String, available: Boolean) {
        folderDao.setAvailableOffline(id, available)
    }

    override suspend fun setFilesFavorite(ids: List<String>, favorite: Boolean) {
        ids.chunked(SQL_BATCH).forEach { fileDao.setFavorite(it, favorite) }
        markFilesDirty(ids)
    }

    override suspend fun setFilesHidden(ids: List<String>, hidden: Boolean) {
        ids.chunked(SQL_BATCH).forEach { fileDao.setHidden(it, hidden) }
        markFilesDirty(ids)
    }

    override suspend fun setFilesArchived(ids: List<String>, archived: Boolean) {
        ids.chunked(SQL_BATCH).forEach { fileDao.setArchived(it, archived) }
        markFilesDirty(ids)
    }

    override suspend fun setFolderFavorite(id: String, favorite: Boolean) {
        folderDao.setFavorite(id, favorite, System.currentTimeMillis())
        markFolderStateDirty()
    }

    override suspend fun setFolderHidden(id: String, hidden: Boolean) {
        folderDao.setHidden(id, hidden, System.currentTimeMillis())
        markFolderStateDirty()
    }

    override suspend fun setFolderTreeHidden(id: String, hidden: Boolean) {
        val chatId = activeChannel.id()
        val folderIds = mutableListOf(id)
        val fileIds = mutableListOf<String>()
        var frontier = listOf(id)
        var guard = 0
        while (frontier.isNotEmpty() && guard++ < MAX_FOLDER_DEPTH) {
            for (folderId in frontier) {
                fileIds += fileDao.filesInFolder(folderId, chatId).map { it.id }
            }
            frontier = frontier.flatMap { parent ->
                folderDao.childrenOf(parent, chatId).map { it.id }
            }
            folderIds += frontier
        }
        if (fileIds.isNotEmpty()) {
            fileIds.chunked(SQL_BATCH).forEach { fileDao.setHidden(it, hidden) }
            markFilesDirty(fileIds)
        }
        val now = System.currentTimeMillis()
        folderIds.forEach { folderDao.setHidden(it, hidden, now) }
        markFolderStateDirty()
    }

    override suspend fun setFolderArchived(id: String, archived: Boolean) {
        folderDao.setArchived(id, archived, System.currentTimeMillis())
        markFolderStateDirty()
    }

    override suspend fun importLocalFile(
        localPath: String,
        folderId: String?,
        displayName: String?
    ): AppResult<DriveFile> {
        val source = File(localPath)
        if (!source.exists() || !source.isFile) return AppResult.Failure(AppError.NotFound)
        val chatId = activeChannel.id()
        val canonicalPath = source.absolutePath
        val existing = (fileDao.byLocalPath(localPath, chatId)
            ?: fileDao.byLocalPath(canonicalPath, chatId).takeIf { canonicalPath != localPath })
            ?.takeIf { it.trashedAt == null }
        if (existing != null) {
            val diskSize = source.length()
            val diskModifiedAt = source.lastModified().takeIf { it > 0 }
            val changed = existing.sizeBytes != diskSize ||
                (diskModifiedAt != null && existing.modifiedAt != diskModifiedAt)
            if (!changed) return AppResult.Success(existing.toDomain())

            val refreshed = existing.copy(
                sizeBytes = diskSize,
                modifiedAt = diskModifiedAt ?: existing.modifiedAt,
                contentHash = if (diskSize <= 32L * 1024L * 1024L) Hashing.sha256(source) else null,
                messageId = null,
                remoteFileId = null,
                remoteUniqueId = null,
                backupState = BackupState.NONE,
                partCount = 0,
                iconFileId = null,
                isEncrypted = false,
                pendingPublish = false,
                remoteBase = null
            )
            filePartDao.deleteFor(listOf(existing.id))
            fileDao.upsert(refreshed)
            return AppResult.Success(refreshed.toDomain())
        }
        reviveTrashedCopy(localPath, folderId)?.let { return AppResult.Success(it) }

        val name = displayName ?: source.name
        val mime = MimeTypes.fromFileName(name)
        val now = System.currentTimeMillis()
        val existingByName = fileDao.latestByNameInFolder(folderId, name, chatId)
        val (resolvedVersionGroup, resolvedVersionNumber) = if (existingByName != null) {
            val groupId = existingByName.versionGroupId ?: existingByName.id
            if (existingByName.versionGroupId == null) {
                fileDao.setVersionInfo(existingByName.id, groupId, existingByName.versionNumber)
            }
            groupId to (existingByName.versionNumber + 1)
        } else {
            null to 1
        }
        val entity = FileEntity(
            id = UUID.randomUUID().toString(),
            chatId = chatId,
            folderId = folderId,
            name = name,
            sizeBytes = source.length(),
            mimeType = mime,
            category = FileCategory.fromMimeType(mime),
            localPath = source.absolutePath,
            contentHash = if (source.length() <= 32L * 1024L * 1024L) Hashing.sha256(source) else null,
            messageId = null,
            remoteFileId = null,
            remoteUniqueId = null,
            backupState = BackupState.NONE,
            createdAt = source.lastModified().takeIf { it > 0 } ?: now,
            modifiedAt = source.lastModified().takeIf { it > 0 } ?: now,
            addedAt = now,
            versionGroupId = resolvedVersionGroup,
            versionNumber = resolvedVersionNumber
        )
        fileDao.upsert(entity)
        return AppResult.Success(entity.toDomain())
    }

    override fun observeFilesByIds(ids: List<String>): Flow<List<DriveFile>> =
        fileDao.observeByIds(ids).map { rows -> rows.map { it.toDomain() } }

    override suspend fun filesByIds(ids: List<String>): List<DriveFile> =
        ids.chunked(SQL_BATCH).flatMap { fileDao.byIds(it) }.map { it.toDomain() }

    override suspend fun reconcileLocalCopies(ids: List<String>) {
        ids.chunked(SQL_BATCH).flatMap { fileDao.byIds(it) }
            .filter { entity -> entity.localPath?.let { !File(it).exists() } == true }
            .forEach { entity -> fileDao.setLocalPath(entity.id, null) }
    }

    override suspend fun saveNote(
        fileId: String?,
        folderId: String?,
        title: String,
        body: String
    ): AppResult<String> {
        val name = noteStore.fileName(title.ifBlank { fallbackTitle(body) })
        val existing = fileId?.let { fileDao.byId(it) }
        val file = noteStore.write(name, body, existing?.localPath)
        val now = System.currentTimeMillis()

        if (existing == null) {
            return when (val imported = importLocalFile(file.absolutePath, folderId, name)) {
                is AppResult.Success -> AppResult.Success(imported.value.id)
                is AppResult.Failure -> AppResult.Failure(imported.error)
            }
        }

        val chatId = existing.chatId
        val messageId = existing.messageId
        if (chatId != null && messageId != null) {
            val deletedRemotely = runCatching {
                telegramClient.deleteMessages(chatId, listOf(messageId))
            }.isSuccess
            if (!deletedRemotely) {
                pendingDeleteDao.upsertAll(
                    listOf(PendingDeleteEntity(chatId, messageId, fileId = ""))
                )
                publishScheduler.kick()
            }
        }
        fileDao.upsert(
            existing.copy(
                name = name,
                localPath = file.absolutePath,
                sizeBytes = file.length(),
                contentHash = null,
                messageId = null,
                remoteFileId = null,
                remoteUniqueId = null,
                backupState = BackupState.NONE,
                modifiedAt = now
            )
        )
        return AppResult.Success(existing.id)
    }

    override suspend fun linkPreview(url: String): LinkMetadata? {
        if (!settingsRepository.preferences.first().linkPreviews) return null
        return telegramClient.linkPreview(url, withImage = true)
    }

    override suspend fun readNote(fileId: String): AppResult<String> {
        val entity = fileDao.byId(fileId) ?: return AppResult.Failure(AppError.NotFound)
        entity.localPath?.let(noteStore::read)?.let { return AppResult.Success(it) }
        return try {
            val fetched = fetchNoteBody(entity) ?: return AppResult.Failure(AppError.NoRemoteCopy)
            AppResult.Success(fetched)
        } catch (e: TelegramException) {
            AppResult.Failure(
                if (e.isRateLimit) AppError.RateLimited(e.retryAfterSeconds ?: 0)
                else AppError.TelegramError(e.code, e.message)
            )
        }
    }

    private suspend fun fetchNoteBody(entity: FileEntity): String? {
        val remoteFileId = entity.remoteFileId ?: return null
        var downloaded: String? = null
        telegramClient.downloadDocument(remoteFileId).collect { event ->
            if (event is TelegramDownloadEvent.Completed) downloaded = event.localPath
        }
        val source = downloaded?.let(::File)?.takeIf { it.exists() } ?: return null

        val target = File(source.parentFile, "note-${entity.id}.tmp")
        val body = runCatching {
            if (entity.isEncrypted) {
                val key = wrappedKeyRepository.get(CryptoKeys.CONTENT) ?: return null
                source.inputStream().buffered().use { input ->
                    target.outputStream().buffered().use { output ->
                        streamCrypto.decryptStream(key, input, output)
                    }
                }
                target.readText()
            } else {
                source.readText()
            }
        }.getOrNull()
        target.delete()
        return body
    }

    private fun fallbackTitle(body: String): String {
        val trimmed = body.trim()
        val firstLine = trimmed.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()
        val single = trimmed.lineSequence().count { it.isNotBlank() } == 1
        if (single && firstLine.startsWith("http", ignoreCase = true)) {
            runCatching { URI(firstLine).host }.getOrNull()
                ?.removePrefix("www.")
                ?.takeIf { it.isNotEmpty() }
                ?.let { return it }
        }
        return Markdown.plain(firstLine).take(NOTE_TITLE_LIMIT)
    }

    override suspend fun findDuplicate(localPath: String): DriveFile? {
        val source = File(localPath)
        if (!source.exists() || !source.isFile) return null

        // Rows without a remote copy do not count, so an interrupted upload can be retried.
        fileDao.byLocalPath(source.absolutePath, activeChannel.id())
            ?.takeIf { it.trashedAt == null && it.messageId != null }
            ?.let { return it.toDomain() }

        val candidates = fileDao.liveMatchesBySize(source.length(), activeChannel.id())
        if (candidates.isEmpty()) return null

        val localHash = Hashing.sha256(source) ?: return null
        return candidates.firstOrNull { it.contentHash == localHash }?.toDomain()
    }

    override suspend fun reviveTrashedCopy(localPath: String, folderId: String?): DriveFile? {
        val source = File(localPath)
        if (!source.exists() || !source.isFile) return null

        val candidates = fileDao.trashedMatches(
            source.name,
            source.length(),
            activeChannel.id()
        )
        if (candidates.isEmpty()) return null

        val localHash = Hashing.sha256(source) ?: return null
        val match = candidates.firstOrNull { it.contentHash == localHash } ?: return null

        val now = System.currentTimeMillis()
        fileDao.restoreFromTrash(listOf(match.id))
        val safeFolderId = folderId?.takeIf { folderDao.byId(it) != null }
        fileDao.move(listOf(match.id), safeFolderId, now)
        fileDao.setLocalPath(match.id, source.absolutePath)
        markFilesDirty(listOf(match.id))
        return fileDao.byId(match.id)?.toDomain()
    }

    override suspend fun deleteLocalCopy(ids: List<String>): AppResult<LocalCleanup> {
        val kept = ids.chunked(SQL_BATCH).flatMap { fileDao.keptOfflineIds(it) }.toSet()
        val candidates = (ids - kept).chunked(SQL_BATCH).flatMap { fileDao.byIds(it) }.filter { entity ->
            entity.localPath != null &&
                    entity.messageId != null &&
                    entity.backupState == BackupState.BACKED_UP
        }
        if (candidates.isEmpty()) {
            return AppResult.Success(LocalCleanup(0, keptOffline = kept.size))
        }

        val cleanup = localCopyDeleter.delete(candidates.mapNotNull { it.localPath })
        if (cleanup.consentRequest != null) return AppResult.Success(cleanup)

        var cleared = 0
        for (entity in candidates) {
            val path = entity.localPath ?: continue
            if (localCopyDeleter.isGone(path)) {
                fileDao.setLocalPath(entity.id, null)
                cleared++
            }
        }
        return AppResult.Success(LocalCleanup(cleared, keptOffline = kept.size))
    }

    override fun observeRecentFolders(
        showHidden: Boolean,
        showArchived: Boolean,
        limit: Int
    ): Flow<List<DriveFolder>> =
        activeChannel.observe().flatMapLatest { chatId ->
            folderDao.observeRecentWithStatsScoped(chatId, showHidden, showArchived, limit)
                .map { list -> list.map { it.toDomain() } }
        }

    override suspend fun duplicateFolder(folderId: String): AppResult<DriveFolder> {
        val source = folderDao.byId(folderId) ?: return AppResult.Failure(AppError.NotFound)
        val chatId = source.chatId ?: activeChannel.id()
        val siblings = folderDao.namesIn(source.parentId, chatId)
        val copyName = FileNameUtils.uniqueName("${source.name} (Copy)") { candidate ->
            siblings.any { it.equals(candidate, ignoreCase = true) }
        }
        val created = when (val res = createFolder(source.parentId, copyName)) {
            is AppResult.Success -> res.value
            is AppResult.Failure -> return res
        }
        val visited = mutableSetOf<String>()
        val error = duplicateFolderContents(folderId, created.id, chatId, visited, depth = 0)
        return if (error != null) AppResult.Failure(error) else AppResult.Success(created)
    }

    private suspend fun duplicateFolderContents(
        sourceId: String,
        targetId: String,
        chatId: Long?,
        visited: MutableSet<String>,
        depth: Int
    ): AppError? {
        if (depth >= MAX_FOLDER_DEPTH || !visited.add(sourceId)) return null
        var firstError: AppError? = null
        val directFiles = fileDao.filesInFolder(sourceId, chatId).map { it.id }
        if (directFiles.isNotEmpty()) {
            val copyResult = copyFiles(directFiles, targetId)
            if (copyResult is AppResult.Failure && firstError == null) {
                firstError = copyResult.error
            }
        }
        val childFolders = folderDao.childrenOf(sourceId, chatId)
        for (child in childFolders) {
            if (child.id == targetId || child.id in visited) continue
            val createdChild = when (val res = createFolder(targetId, child.name)) {
                is AppResult.Success -> res.value
                is AppResult.Failure -> {
                    if (firstError == null) firstError = res.error
                    continue
                }
            }
            val nestedError = duplicateFolderContents(
                child.id,
                createdChild.id,
                chatId,
                visited,
                depth + 1
            )
            if (nestedError != null && firstError == null) {
                firstError = nestedError
            }
        }
        return firstError
    }

    override fun observeFileVersions(versionGroupIdOrFileId: String): Flow<List<DriveFile>> =
        activeChannel.observe().flatMapLatest { chatId ->
            fileDao.observeFileVersions(versionGroupIdOrFileId, chatId)
                .map { rows -> rows.map { it.toDomain() } }
        }

    override fun observeDuplicateGroups(): Flow<List<List<DriveFile>>> =
        activeChannel.observe().flatMapLatest { chatId ->
            fileDao.observeDuplicateCandidates(chatId).map { rows ->
                rows.map { it.toDomain() }
                    .groupBy { it.contentHash.orEmpty() }
                    .values
                    .filter { it.size > 1 }
                    .sortedByDescending { group -> group.first().sizeBytes * (group.size - 1) }
            }
        }

    override fun observeLargestFiles(limit: Int): Flow<List<DriveFile>> =
        activeChannel.observe().flatMapLatest { chatId ->
            fileDao.observeLargestFiles(chatId, limit).map { rows -> rows.map { it.toDomain() } }
        }

    override fun observeAudioFiles(): Flow<List<DriveFile>> =
        activeChannel.observe().flatMapLatest { chatId ->
            fileDao.observeAudioFiles(chatId).map { rows -> rows.map { it.toDomain() } }
        }

    override fun observeOcrMatchedFiles(
        query: String,
        showHidden: Boolean,
        showArchived: Boolean,
        limit: Int
    ): Flow<List<DriveFile>> =
        activeChannel.observe().flatMapLatest { chatId ->
            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                kotlinx.coroutines.flow.flowOf(emptyList())
            } else {
                fileDao.observeOcrMatchedFiles(
                    pattern = "%${escapeLike(trimmed)}%",
                    chatId = chatId,
                    showHidden = showHidden,
                    showArchived = showArchived,
                    limit = limit
                ).map { rows -> rows.map { it.toDomain() } }
            }
        }

    companion object {
        private const val MAX_FOLDER_DEPTH = 64
        private const val SQL_BATCH = 500
        private const val FOLDER_SEARCH_LIMIT = 200
        private const val NOTE_TITLE_LIMIT = 60
    }

    private fun escapeLike(value: String): String =
        value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
}
