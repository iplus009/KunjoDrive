package com.novo.drive.core.files

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.dispatchers.DispatcherProvider
import com.novo.drive.core.telegram.MessageChange
import com.novo.drive.core.telegram.RemoteDocument
import com.novo.drive.core.telegram.RemoteDocumentPage
import com.novo.drive.core.telegram.StorageChannel
import com.novo.drive.core.telegram.TelegramAuthState
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramConnectionState
import com.novo.drive.core.telegram.TelegramCredentials
import com.novo.drive.core.telegram.TelegramDownloadEvent
import com.novo.drive.core.telegram.TelegramFileInfo
import com.novo.drive.core.telegram.TelegramLimits
import com.novo.drive.core.telegram.TelegramProxy
import com.novo.drive.core.telegram.TelegramUploadEvent
import com.novo.drive.core.telegram.TelegramUser
import com.novo.drive.core.transfer.PartDownloader
import com.novo.drive.data.local.database.IplusDriveDatabase
import com.novo.drive.domain.model.BackupState
import com.novo.drive.domain.model.Country
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.domain.model.LinkMetadata
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.OutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Base64

class ShareLinkCodecTest {

    private lateinit var rootDir: File
    private lateinit var storagePaths: AppStoragePaths
    private lateinit var database: IplusDriveDatabase
    private val streamCrypto = StreamCrypto()
    private val dispatchers = object : DispatcherProvider {
        override val io: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.Default
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
    }

    @Before
    fun setUp() {
        rootDir = Files.createTempDirectory("share-link-test").toFile()
        val files = File(rootDir, "files").apply { mkdirs() }
        val cache = File(rootDir, "cache").apply { mkdirs() }
        storagePaths = object : AppStoragePaths {
            override val filesDir: File = files
            override val cacheDir: File = cache
            override val externalCacheDir: File? = null
            override val externalStorageRoot: File? = null
        }
        database = Room.databaseBuilder<IplusDriveDatabase>(
            name = File(rootDir, "test.db").absolutePath
        )
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
    }

    @After
    fun tearDown() {
        database.close()
        rootDir.deleteRecursively()
    }

    @Test
    fun `expiry enum has expected api values and labels`() {
        assertEquals("1h", ShareLinkExpiry.ONE_HOUR.apiValue)
        assertEquals("1 hour", ShareLinkExpiry.ONE_HOUR.label)
        assertEquals("12h", ShareLinkExpiry.TWELVE_HOURS.apiValue)
        assertEquals("12 hours", ShareLinkExpiry.TWELVE_HOURS.label)
        assertEquals("24h", ShareLinkExpiry.ONE_DAY.apiValue)
        assertEquals("24 hours", ShareLinkExpiry.ONE_DAY.label)
        assertEquals("72h", ShareLinkExpiry.THREE_DAYS.apiValue)
        assertEquals("3 days", ShareLinkExpiry.THREE_DAYS.label)
    }

    @Test
    fun `isAllowedDirectUrl accepts allowlisted https urls and rejects unsafe urls`() {
        assertTrue(ShareLinkCodec.isAllowedDirectUrl("https://files.catbox.moe/abc123.jpg"))
        assertTrue(ShareLinkCodec.isAllowedDirectUrl("https://FILES.CATBOX.MOE/my..file.txt"))
        assertTrue(ShareLinkCodec.isAllowedDirectUrl("https://litter.catbox.moe/abc123.jpg"))
        assertTrue(ShareLinkCodec.isAllowedDirectUrl("https://litter.catbox.moe/nested/file_name-1.mp4"))
        assertTrue(ShareLinkCodec.isAllowedDirectUrl("https://LITTER.CATBOX.MOE/abc123.png"))

        val rejected = listOf(
            "",
            "   ",
            "http://files.catbox.moe/abc123.jpg",
            "http://litter.catbox.moe/abc123.jpg",
            "https://tmpfiles.org/dl/123456/report.pdf",
            "https://tmpfiles.org/123456/report.pdf",
            "https://files.catbox.moe",
            "https://files.catbox.moe/",
            "https://litter.catbox.moe",
            "https://litter.catbox.moe/",
            "https://litter.catbox.moe?foo=bar",
            "https://user:pass@files.catbox.moe/abc123.jpg",
            "https://user:pass@litter.catbox.moe/abc123.jpg",
            "https://litter.catbox.moe@evil.com/abc123.jpg",
            "https://files.catbox.moe:443/abc123.jpg",
            "https://litter.catbox.moe:443/abc123.jpg",
            "https://sub.files.catbox.moe/abc123.jpg",
            "https://sub.litter.catbox.moe/abc123.jpg",
            "https://files.catbox.moe.evil.com/abc123.jpg",
            "https://litter.catbox.moe.evil.com/abc123.jpg",
            "https://evil.com/files.catbox.moe/a.txt",
            "https://files.catbox.moe/abc 123.jpg",
            "https://litter.catbox.moe/abc123.jpg\n",
            "https://litter.catbox.moe/abc123.jpg\r",
            "https://litter.catbox.moe/abc\u0000.jpg",
            "https://litter.catbox.moe\\@evil.com/a.jpg",
            "https://files.catbox.moe/../secret.txt",
            "https://files.catbox.moe/%2e%2e/secret.txt",
            "https://files.catbox.moe/%2E%2E/secret.txt",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "data:text/plain;base64,SGVsbG8="
        )
        for (url in rejected) {
            assertFalse("Expected URL to be rejected: $url", ShareLinkCodec.isAllowedDirectUrl(url))
        }
    }

    @Test
    fun `buildWebLink and buildAppLink round-trip cleanly with RFC 4648 base64url`() {
        val payload = ShareLinkPayload(
            directUrl = "https://litter.catbox.moe/x9y8z7.pdf",
            fileName = "Annual Report (2026) & বাংলা নাম.pdf",
            mimeType = "application/pdf",
            sizeBytes = 4_294_967L,
            expiryLabel = "3 days"
        )

        val webLink = ShareLinkCodec.buildWebLink(payload)
        assertTrue(webLink.startsWith("${ShareLinkCodec.SHARE_BASE_URL}?u="))

        val expectedU = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(payload.directUrl.toByteArray(Charsets.UTF_8))
        val actualU = webLink.substringAfter("?u=").substringBefore("&")
        assertEquals(expectedU, actualU)
        assertFalse(actualU.contains('='))
        assertFalse(actualU.contains('+'))
        assertFalse(actualU.contains('/'))

        assertEquals(payload, ShareLinkCodec.parseLink(webLink))

        val appLink = ShareLinkCodec.buildAppLink(payload)
        assertTrue(appLink.startsWith("${ShareLinkCodec.DEEP_LINK_PREFIX}?u="))
        assertEquals(payload, ShareLinkCodec.parseLink(appLink))
    }

    @Test
    fun `buildWebLink omits expiry param when expiryLabel is null or blank`() {
        val payload = ShareLinkPayload(
            directUrl = "https://files.catbox.moe/42archive.zip",
            fileName = "archive.zip",
            mimeType = "application/zip",
            sizeBytes = 1024L,
            expiryLabel = null
        )

        val webLink = ShareLinkCodec.buildWebLink(payload)
        assertFalse(webLink.contains("&e="))

        val parsed = ShareLinkCodec.parseLink(webLink)
        assertEquals(payload, parsed)
    }

    @Test
    fun `parseLink decodes URLSearchParams plus-encoded spaces and strips fragment`() {
        val encodedUrl = ShareLinkCodec.encodeBase64Url(
            "https://litter.catbox.moe/demo.png".encodeToByteArray()
        )
        val link = "${ShareLinkCodec.DEEP_LINK_PREFIX}/?u=$encodedUrl&n=my+vacation+photo.png&m=image%2Fpng&s=5120&e=12+hours#preview"

        val parsed = ShareLinkCodec.parseLink(link)
        assertNotNull(parsed)
        assertEquals("https://litter.catbox.moe/demo.png", parsed!!.directUrl)
        assertEquals("my vacation photo.png", parsed.fileName)
        assertEquals("image/png", parsed.mimeType)
        assertEquals(5120L, parsed.sizeBytes)
        assertEquals("12 hours", parsed.expiryLabel)
    }

    @Test
    fun `parseLink sanitizes malicious file names and falls back to shared_file`() {
        val direct = "https://litter.catbox.moe/abc.txt"
        val withSeparators = ShareLinkCodec.buildWebLink(
            ShareLinkPayload(
                directUrl = direct,
                fileName = "dir/sub\\file\u0000name\r\n.txt",
                mimeType = "text/plain",
                sizeBytes = 10L
            )
        )
        val parsed1 = ShareLinkCodec.parseLink(withSeparators)
        assertNotNull(parsed1)
        assertFalse(parsed1!!.fileName.contains('/'))
        assertFalse(parsed1.fileName.contains('\\'))
        assertFalse(parsed1.fileName.contains('\u0000'))
        assertFalse(parsed1.fileName.contains('\r'))
        assertFalse(parsed1.fileName.contains('\n'))
        assertEquals("dirsubfilename.txt", parsed1.fileName)

        for (badName in listOf("", "   ", "/", "\\\\", "..", "../..", "...", "\u0000\r\n")) {
            val link = ShareLinkCodec.buildAppLink(
                ShareLinkPayload(
                    directUrl = direct,
                    fileName = badName,
                    mimeType = "text/plain",
                    sizeBytes = 10L
                )
            )
            val parsed = ShareLinkCodec.parseLink(link)
            assertNotNull("Expected link with badName='$badName' to parse with fallback", parsed)
            assertEquals("shared_file", parsed!!.fileName)
        }
    }

    @Test
    fun `parseLink rejects untrusted origins, invalid base64, and disallowed direct URLs`() {
        val validU = ShareLinkCodec.encodeBase64Url("https://files.catbox.moe/ok.jpg".encodeToByteArray())
        val evilU = ShareLinkCodec.encodeBase64Url("https://evil.example.com/payload.exe".encodeToByteArray())
        val tmpfilesU = ShareLinkCodec.encodeBase64Url("https://tmpfiles.org/dl/12345/file.txt".encodeToByteArray())

        assertNull(ShareLinkCodec.parseLink(""))
        assertNull(ShareLinkCodec.parseLink("https://evil.com/KunjoDrive/share.html?u=$validU&n=a.jpg"))
        assertNull(ShareLinkCodec.parseLink("http://iplus009.github.io/KunjoDrive/share.html?u=$validU&n=a.jpg"))
        assertNull(ShareLinkCodec.parseLink("kunjodrive://other?u=$validU&n=a.jpg"))
        assertNull(ShareLinkCodec.parseLink("${ShareLinkCodec.SHARE_BASE_URL}?n=a.jpg"))
        assertNull(ShareLinkCodec.parseLink("${ShareLinkCodec.SHARE_BASE_URL}?u=!!!invalid!!!&n=a.jpg"))
        assertNull(ShareLinkCodec.parseLink("${ShareLinkCodec.SHARE_BASE_URL}?u=$evilU&n=a.exe"))
        assertNull(ShareLinkCodec.parseLink("${ShareLinkCodec.DEEP_LINK_PREFIX}?u=$tmpfilesU&n=file.txt"))
    }

    @Test
    fun `createShareLink rejects files larger than 1 GB`() = runBlocking {
        val service = createService(
            telegramClient = noopTelegramClient(),
            downloadWriter = recordingDownloadWriter().first
        )
        val hugeFile = sampleDriveFile(
            id = "huge",
            name = "huge.mkv",
            mimeType = "video/x-matroska",
            localPath = null,
            sizeBytes = ShareLinkService.MAX_UPLOAD_BYTES + 1L
        )

        val events = service.createShareLink(hugeFile).toList()
        assertEquals(1, events.size)
        val failed = events.single() as ShareLinkUploadEvent.Failed
        assertTrue(failed.message.contains("1 GB"))
    }

    @Test
    fun `createShareLink uploads local file to litterbox and keeps original file intact`() = runBlocking {
        val payloadBytes = "Hello Kunjo Drive Share Link!".encodeToByteArray()
        val localFile = File(rootDir, "hello.jpg").apply { writeBytes(payloadBytes) }
        var receivedMultipart = ""

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/litterbox") { exchange ->
            receivedMultipart = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            val body = "https://litter.catbox.moe/abc999.jpg".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            val service = createService(
                telegramClient = noopTelegramClient(),
                downloadWriter = recordingDownloadWriter().first
            ).apply {
                litterboxEndpoint = "http://127.0.0.1:${server.address.port}/litterbox"
            }

            val events = service.createShareLink(
                file = sampleDriveFile(
                    id = "local-1",
                    name = "hello.jpg",
                    mimeType = "image/jpeg",
                    localPath = localFile.absolutePath,
                    sizeBytes = payloadBytes.size.toLong()
                ),
                expiry = ShareLinkExpiry.ONE_DAY
            ).toList()

            assertTrue(events.any { it is ShareLinkUploadEvent.Preparing })
            assertTrue(events.any { it is ShareLinkUploadEvent.Uploading })
            val completed = events.last() as ShareLinkUploadEvent.Completed
            assertEquals("https://litter.catbox.moe/abc999.jpg", completed.directUrl)
            assertEquals("24 hours", completed.expiryLabel)

            val parsed = ShareLinkCodec.parseLink(completed.webLink)
            assertNotNull(parsed)
            assertEquals("https://litter.catbox.moe/abc999.jpg", parsed!!.directUrl)
            assertEquals("hello.jpg", parsed.fileName)
            assertEquals("image/jpeg", parsed.mimeType)
            assertEquals(payloadBytes.size.toLong(), parsed.sizeBytes)
            assertEquals("24 hours", parsed.expiryLabel)

            assertTrue(receivedMultipart.contains("name=\"reqtype\""))
            assertTrue(receivedMultipart.contains("fileupload"))
            assertTrue(receivedMultipart.contains("name=\"time\""))
            assertTrue(receivedMultipart.contains("24h"))
            assertTrue(receivedMultipart.contains("name=\"fileToUpload\"; filename=\"hello.jpg\""))
            assertTrue(receivedMultipart.contains("Content-Type: image/jpeg"))
            assertTrue(receivedMultipart.contains("Hello Kunjo Drive Share Link!"))
            assertTrue("Original local file must not be deleted", localFile.exists())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `createShareLink falls back to catbox on litterbox 412 error and cleans up staged cloud cache`() = runBlocking {
        val cloudBytes = "Cloud staged content for catbox fallback".encodeToByteArray()
        val tdlibFile = File(rootDir, "tdlib_doc.bin").apply { writeBytes(cloudBytes) }
        var catboxRequest = ""

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/litterbox") { exchange ->
            exchange.requestBody.readBytes()
            val err = "No file!".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(412, err.size.toLong())
            exchange.responseBody.use { it.write(err) }
        }
        server.createContext("/catbox") { exchange ->
            catboxRequest = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            val body = "https://files.catbox.moe/k9m8p7.txt".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            val client = FakeDownloadTelegramClient {
                flow {
                    emit(TelegramDownloadEvent.Progress(cloudBytes.size.toLong(), cloudBytes.size.toLong()))
                    emit(TelegramDownloadEvent.Completed(tdlibFile.absolutePath, tdlibFile.length()))
                }
            }
            val service = createService(
                telegramClient = client,
                downloadWriter = recordingDownloadWriter().first
            ).apply {
                litterboxEndpoint = "http://127.0.0.1:${server.address.port}/litterbox"
                catboxEndpoint = "http://127.0.0.1:${server.address.port}/catbox"
            }

            val events = service.createShareLink(
                file = sampleDriveFile(
                    id = "cloud-1",
                    name = "notes.txt",
                    mimeType = "text/plain",
                    localPath = null,
                    remoteFileId = "remote-1",
                    chatId = 100L,
                    messageId = 200L,
                    sizeBytes = cloudBytes.size.toLong()
                ),
                expiry = ShareLinkExpiry.THREE_DAYS
            ).toList()

            val completed = events.last() as ShareLinkUploadEvent.Completed
            assertEquals("https://files.catbox.moe/k9m8p7.txt", completed.directUrl)
            assertEquals("No expiry", completed.expiryLabel)

            val parsed = ShareLinkCodec.parseLink(completed.webLink)
            assertNotNull(parsed)
            assertEquals("https://files.catbox.moe/k9m8p7.txt", parsed!!.directUrl)
            assertEquals("No expiry", parsed.expiryLabel)

            assertTrue(catboxRequest.contains("name=\"reqtype\""))
            assertTrue(catboxRequest.contains("fileupload"))
            assertTrue(catboxRequest.contains("name=\"fileToUpload\"; filename=\"notes.txt\""))
            assertTrue(catboxRequest.contains("Content-Type: text/plain"))
            assertTrue(catboxRequest.contains("Cloud staged content for catbox fallback"))

            val shareDir = ShareTempCleanup.shareDir(storagePaths.cacheDir)
            val remainingStaged = shareDir.walkTopDown().filter { it != shareDir }.toList()
            assertTrue("Expected staged share cache to be cleaned up, found: $remainingStaged", remainingStaged.isEmpty())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `downloadSharedFile rejects disallowed URL without network access`() = runBlocking {
        val (writer, written) = recordingDownloadWriter()
        val service = createService(noopTelegramClient(), writer)

        val events = service.downloadSharedFile(
            ShareLinkPayload(
                directUrl = "https://evil.example.com/malware.apk",
                fileName = "malware.apk",
                mimeType = "application/vnd.android.package-archive",
                sizeBytes = 100L
            )
        ).toList()

        assertEquals(1, events.size)
        assertTrue(events.single() is ShareLinkDownloadEvent.Failed)
        assertTrue(written.isEmpty())
    }

    @Test
    fun `downloadSharedFile downloads file, saves via DownloadWriter, and cleans temp cache`() = runBlocking {
        val expectedBytes = ByteArray(150_000) { (it % 251).toByte() }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/dl/file.bin") { exchange ->
            exchange.sendResponseHeaders(200, expectedBytes.size.toLong())
            exchange.responseBody.use { it.write(expectedBytes) }
        }
        server.start()

        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val (writer, written) = recordingDownloadWriter()
            val service = createService(noopTelegramClient(), writer).apply {
                urlValidator = { it.startsWith("$baseUrl/dl/") }
            }

            val events = service.downloadSharedFile(
                ShareLinkPayload(
                    directUrl = "$baseUrl/dl/file.bin",
                    fileName = "folder/sample.bin",
                    mimeType = "application/octet-stream",
                    sizeBytes = expectedBytes.size.toLong()
                )
            ).toList()

            assertTrue(events.any { it is ShareLinkDownloadEvent.Progress })
            val completed = events.last() as ShareLinkDownloadEvent.Completed
            assertEquals("foldersample.bin", completed.fileName)
            assertEquals(1, written.size)
            assertArrayEquals(expectedBytes, written.single().bytes)

            val tempDir = File(storagePaths.cacheDir, "share_downloads")
            val leftover = tempDir.listFiles()?.toList().orEmpty()
            assertTrue("Expected temp share download files to be cleaned up, found: $leftover", leftover.isEmpty())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `downloadSharedFile blocks redirect to disallowed host and follows allowlisted redirect`() = runBlocking {
        val expectedBytes = "redirected payload".encodeToByteArray()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/dl/bad-redirect") { exchange ->
            exchange.responseHeaders.add("Location", "https://evil.example.com/steal.bin")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/dl/good-redirect") { exchange ->
            exchange.responseHeaders.add("Location", "/dl/final.bin")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/dl/final.bin") { exchange ->
            exchange.sendResponseHeaders(200, expectedBytes.size.toLong())
            exchange.responseBody.use { it.write(expectedBytes) }
        }
        server.start()

        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val (writer, written) = recordingDownloadWriter()
            val service = createService(noopTelegramClient(), writer).apply {
                urlValidator = { it.startsWith("$baseUrl/dl/") }
            }

            val blockedEvents = service.downloadSharedFile(
                ShareLinkPayload(
                    directUrl = "$baseUrl/dl/bad-redirect",
                    fileName = "test.bin",
                    mimeType = "application/octet-stream",
                    sizeBytes = 10L
                )
            ).toList()
            val blocked = blockedEvents.last() as ShareLinkDownloadEvent.Failed
            assertTrue(blocked.message.contains("redirect", ignoreCase = true))
            assertTrue(written.isEmpty())

            val okEvents = service.downloadSharedFile(
                ShareLinkPayload(
                    directUrl = "$baseUrl/dl/good-redirect",
                    fileName = "final.bin",
                    mimeType = "application/octet-stream",
                    sizeBytes = expectedBytes.size.toLong()
                )
            ).toList()
            val completed = okEvents.last() as ShareLinkDownloadEvent.Completed
            assertEquals("final.bin", completed.fileName)
            assertArrayEquals(expectedBytes, written.single().bytes)
        } finally {
            server.stop(0)
        }
    }

    private fun createService(
        telegramClient: TelegramClient,
        downloadWriter: DownloadWriter
    ): ShareLinkService {
        val keyRepo = object : WrappedKeyRepository {
            override fun exists(name: String): Boolean = false
            override fun get(name: String): ByteArray? = null
            override fun getOrCreate(name: String, sizeBytes: Int): ByteArray = error("unused")
            override fun wasRecreated(name: String): Boolean = false
            override fun store(name: String, key: ByteArray) = Unit
        }
        val partDownloader = PartDownloader(
            storagePaths = storagePaths,
            telegramClient = telegramClient,
            filePartDao = database.filePartDao(),
            streamCrypto = streamCrypto,
            wrappedKeyRepository = keyRepo,
            dispatchers = dispatchers
        )
        val preparer = ShareFilePreparer(
            storagePaths = storagePaths,
            telegramClient = telegramClient,
            partDownloader = partDownloader,
            filePartDao = database.filePartDao(),
            streamCrypto = streamCrypto,
            wrappedKeyRepository = keyRepo,
            dispatchers = dispatchers
        )
        return ShareLinkService(
            shareFilePreparer = preparer,
            downloadWriter = downloadWriter,
            storagePaths = storagePaths,
            dispatchers = dispatchers
        )
    }

    private data class WrittenDownload(val fileName: String, val mimeType: String, val bytes: ByteArray)

    private fun recordingDownloadWriter(): Pair<DownloadWriter, MutableList<WrittenDownload>> {
        val written = mutableListOf<WrittenDownload>()
        val destDir = File(rootDir, "downloads").apply { mkdirs() }
        val writer = object : DownloadWriter {
            override fun write(
                fileName: String,
                mimeType: String,
                folderPath: String?,
                body: (OutputStream) -> Unit
            ): String {
                val outFile = File(destDir, fileName)
                outFile.outputStream().use(body)
                written += WrittenDownload(fileName, mimeType, outFile.readBytes())
                return outFile.absolutePath
            }
        }
        return writer to written
    }

    private fun noopTelegramClient(): TelegramClient = FakeDownloadTelegramClient { flow {} }

    private class FakeDownloadTelegramClient(
        private val onDownload: (String) -> Flow<TelegramDownloadEvent>
    ) : TelegramClient {
        override val authState: StateFlow<TelegramAuthState> = MutableStateFlow(TelegramAuthState.Ready)
        override val connectionState: StateFlow<TelegramConnectionState> = MutableStateFlow(TelegramConnectionState.READY)
        override fun downloadDocument(remoteFileId: String): Flow<TelegramDownloadEvent> = onDownload(remoteFileId)
        override suspend fun start(credentials: TelegramCredentials) = Unit
        override suspend fun listStorageChannels(knownChatIds: List<Long>): List<StorageChannel> = emptyList()
        override suspend fun createStorageChannel(label: String): StorageChannel = error("unused")
        override suspend fun editDocument(chatId: Long, messageId: Long, localPath: String, caption: String): RemoteDocument = error("unused")
        override suspend fun linkPreview(url: String, withImage: Boolean): LinkMetadata? = null
        override suspend fun renameStorageChannel(chatId: Long, label: String): String = ""
        override suspend fun deleteStorageChannel(chatId: Long) = Unit
        override suspend fun chatExists(chatId: Long): Boolean? = true
        override suspend fun fetchChannelPhoto(chatId: Long): String? = null
        override suspend fun countries(): List<Country> = emptyList()
        override suspend fun detectedCountryCode(): String? = null
        override suspend fun submitPhoneNumber(phoneNumber: String) = Unit
        override suspend fun requestQrCodeAuthentication() = Unit
        override suspend fun restartAuthentication() = Unit
        override suspend fun submitEmailAddress(email: String) = Unit
        override suspend fun submitEmailCode(code: String) = Unit
        override suspend fun submitCode(code: String) = Unit
        override suspend fun submitPassword(password: String) = Unit
        override suspend fun resendCode() = Unit
        override suspend fun logout() = Unit
        override suspend fun getCurrentUser(): TelegramUser = error("unused")
        override suspend fun getLimits(): TelegramLimits = error("unused")
        override suspend fun applyProxy(proxy: TelegramProxy?) = Unit
        override suspend fun testProxy(proxy: TelegramProxy) = Unit
        override suspend fun reconnect() = Unit
        override suspend fun ensureStorageChat(knownChatId: Long?): Long = 1L
        override fun uploadDocument(chatId: Long, localPath: String, fileName: String, mimeType: String, caption: String, thumbnailPath: String?): Flow<TelegramUploadEvent> = error("unused")
        override suspend fun copyDocument(chatId: Long, remoteFileId: String, fileName: String, mimeType: String, caption: String): RemoteDocument = error("unused")
        override suspend fun fetchThumbnail(chatId: Long, messageId: Long): ByteArray? = null
        override suspend fun resolveFile(remoteFileId: String): TelegramFileInfo = error("unused")
        override suspend fun getFileInfo(fileId: Int): TelegramFileInfo = error("unused")
        override suspend fun requestFileRange(fileId: Int, offset: Long, limit: Long) = Unit
        override suspend fun readFilePart(fileId: Int, offset: Long, count: Long): ByteArray = ByteArray(0)
        override suspend fun cancelFileDownload(fileId: Int) = Unit
        override suspend fun clearDownloadedFiles() = Unit
        override fun fileUpdates(fileId: Int): Flow<TelegramFileInfo> = error("unused")
        override suspend fun fetchDocuments(chatId: Long, fromMessageId: Long, limit: Int): RemoteDocumentPage = error("unused")
        override suspend fun getDocument(chatId: Long, messageId: Long): RemoteDocument? = null
        override suspend fun editCaption(chatId: Long, messageId: Long, caption: String) = Unit
        override suspend fun deleteMessages(chatId: Long, messageIds: List<Long>) = Unit
        override fun messageChanges(chatId: Long): Flow<MessageChange> = error("unused")
        override suspend fun openChat(chatId: Long) = Unit
        override suspend fun closeChat(chatId: Long) = Unit
    }

    private fun sampleDriveFile(
        id: String,
        name: String,
        mimeType: String,
        localPath: String?,
        remoteFileId: String? = null,
        chatId: Long? = null,
        messageId: Long? = null,
        sizeBytes: Long = 100L,
        isEncrypted: Boolean = false
    ) = DriveFile(
        id = id,
        folderId = null,
        name = name,
        sizeBytes = sizeBytes,
        mimeType = mimeType,
        category = FileCategory.DOCUMENT,
        localPath = localPath,
        contentHash = null,
        chatId = chatId,
        messageId = messageId,
        remoteFileId = remoteFileId,
        remoteUniqueId = null,
        backupState = BackupState.BACKED_UP,
        isHidden = false,
        isArchived = false,
        isFavorite = false,
        isAvailableOffline = false,
        isEncrypted = isEncrypted,
        width = null,
        height = null,
        durationMs = null,
        trashedAt = null,
        iconFileId = null,
        createdAt = 1L,
        modifiedAt = 1L,
        addedAt = 1L
    )
}
