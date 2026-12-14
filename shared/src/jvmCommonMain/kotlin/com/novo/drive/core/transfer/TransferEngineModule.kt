package com.novo.drive.core.transfer

import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

val transferEngineModule = module {
    single {
        ThumbnailSidecarUploader(
            telegramClient = get(),
            wrappedKeyRepository = get(),
            streamCrypto = get(),
            thumbnailStore = get(),
            storagePaths = get()
        )
    }
    single {
        PartUploader(
            storagePaths = get(),
            telegramClient = get(),
            filePartDao = get(),
            manifestCodec = get(),
            streamCrypto = get(),
            wrappedKeyRepository = get(),
            thumbnailStore = get(),
            dispatchers = get(),
            apkIconUploader = get()
        )
    }
    singleOf(::PartDownloader)
    single {
        TransferExecutor(
            messages = get(),
            storagePaths = get(),
            telegramClient = get(),
            transferDao = get(),
            fileDao = get(),
            backupDao = get(),
            manifestCodec = get(),
            folderPathResolver = get(),
            thumbnailStore = get(),
            streamCrypto = get(),
            wrappedKeyRepository = get(),
            downloadWriter = get(),
            fileImporter = get(),
            settingsRepository = get(),
            filePartDao = get(),
            partUploader = get(),
            partDownloader = get(),
            apkIconUploader = get(),
            localCopyDeleter = get(),
            thumbnailMemoryCache = get()
        )
    }
    singleOf(::TransferQueueDrainer)
}
