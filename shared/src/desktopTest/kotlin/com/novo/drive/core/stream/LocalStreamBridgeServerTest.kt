package com.novo.drive.core.stream

import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramFileInfo
import com.novo.drive.data.local.entity.FileEntity
import com.novo.drive.data.local.entity.FilePartEntity
import com.novo.drive.data.repository.FakeSettings
import com.novo.drive.data.repository.SyncHarness
import com.novo.drive.data.repository.TEST_CHAT
import com.novo.drive.domain.model.BackupState
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.domain.model.UserPreferences
import com.novo.drive.testing.unused
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * The LAN Stream Bridge is a hand-written HTTP server; TVs and VLC depend on its Range
 * responses being spec-correct, so these tests pin the wire behaviour.
 */
class LocalStreamBridgeServerTest {

    private val harness = SyncHarness()
    private val payload = ByteArray(32) { (it * 7 + 3).toByte() }
    private val localFile = File.createTempFile("novodrive-stream", ".bin").apply {
        writeBytes(payload)
        deleteOnExit()
    }
    private val settings = FakeSettings(
        UserPreferences(storageChatId = TEST_CHAT, streamBridgePin = "2468")
    )
    private val server = LocalStreamBridgeServer(
        fileDao = harness.database.fileDao(),
        filePartDao = harness.database.filePartDao(),
        activeChannel = harness.activeChannel,
        telegramClient = harness.telegram,
        settingsRepository = settings,
        wrappedKeyRepository = com.novo.drive.testing.unused()
    )

    @After
    fun tearDown() {
        server.stop()
        harness.close()
        localFile.delete()
    }

    @Test
    fun `catalog lists streamable files and requires the pin`() = runBlocking {
        seedFile("movie1")
        val status = server.start(0)
        assertTrue(status.running)

        val ok = get("/?pin=2468")
        assertEquals(200, ok.code)
        assertTrue(ok.body.contains("movie1.mkv"))

        // Wrong or missing PIN gets the login page (HTTP 200 by design for browsers; WebDAV gets 401),
        // never the file list.
        val noPin = get("/")
        assertEquals(200, noPin.code)
        assertTrue(noPin.body.contains("4-digit PIN"))
        assertTrue(!noPin.body.contains("movie1.mkv"))
        val wrongPin = get("/?pin=0000")
        assertTrue(!wrongPin.body.contains("movie1.mkv"))
    }

    @Test
    fun `range request returns exactly the requested bytes`() = runBlocking {
        seedFile("movie1")
        server.start(0)

        val res = get("/stream/movie1?pin=2468", range = "bytes=4-9")
        assertEquals(206, res.code)
        assertEquals("bytes 4-9/${payload.size}", res.header("Content-Range"))
        assertEquals("6", res.header("Content-Length"))
        assertEquals(payload.sliceArray(4..9).toList(), res.bodyBytes.toList())
    }

    @Test
    fun `suffix range returns the last N bytes`() = runBlocking {
        seedFile("movie1")
        server.start(0)

        val res = get("/stream/movie1?pin=2468", range = "bytes=-8")
        assertEquals(206, res.code)
        assertEquals("bytes 24-31/${payload.size}", res.header("Content-Range"))
        assertEquals(payload.sliceArray(24..31).toList(), res.bodyBytes.toList())
    }

    @Test
    fun `open-ended range streams the tail of the file`() = runBlocking {
        seedFile("movie1")
        server.start(0)

        val res = get("/stream/movie1?pin=2468", range = "bytes=30-")
        assertEquals(206, res.code)
        assertEquals("bytes 30-31/${payload.size}", res.header("Content-Range"))
        assertEquals(payload.sliceArray(30..31).toList(), res.bodyBytes.toList())
    }

    @Test
    fun `hidden trashed foreign and encrypted files are not served`() = runBlocking {
        seedFile("ok")
        seedFile("hiddenOne", isHidden = true)
        seedFile("gone", trashedAt = 5_000)
        seedFile("secret", isEncrypted = true)
        server.start(0)

        assertEquals(404, get("/stream/hiddenOne?pin=2468").code)
        assertEquals(404, get("/stream/gone?pin=2468").code)
        assertEquals(404, get("/stream/secret?pin=2468").code)
        val ok = get("/stream/ok?pin=2468", range = "bytes=0-3")
        assertEquals(206, ok.code)
        assertEquals(payload.sliceArray(0..3).toList(), ok.bodyBytes.toList())
    }

    @Test
    fun `out of bounds range returns 416 Range Not Satisfiable`() = runBlocking {
        seedFile("oob")
        server.start(0)

        val oob = get("/stream/oob?pin=2468", range = "bytes=999999-1000010")
        assertEquals(416, oob.code)
    }

    @Test
    fun `missing local and remote source returns 404 instead of truncated 200`() = runBlocking {
        harness.database.fileDao().upsert(
            FileEntity(
                id = "orphan",
                folderId = null,
                name = "orphan.mp4",
                sizeBytes = 1024L,
                mimeType = "video/mp4\r\nX-Injected: bad",
                category = FileCategory.VIDEO,
                localPath = null,
                contentHash = null,
                chatId = TEST_CHAT,
                messageId = 41,
                remoteFileId = null,
                remoteUniqueId = null,
                backupState = BackupState.NONE,
                isHidden = false,
                isEncrypted = false,
                trashedAt = null,
                createdAt = 1_000,
                modifiedAt = 1_000,
                addedAt = 1_000
            )
        )
        server.start(0)
        assertEquals(404, get("/stream/orphan?pin=2468").code)
    }

    @Test
    fun `mimeType CRLF characters are stripped from Content-Type header`() = runBlocking {
        harness.database.fileDao().upsert(
            FileEntity(
                id = "crlf",
                folderId = null,
                name = "crlf.mkv",
                sizeBytes = payload.size.toLong(),
                mimeType = "video/x-matroska\r\nX-Injected: evil",
                category = FileCategory.VIDEO,
                localPath = localFile.absolutePath,
                contentHash = null,
                chatId = TEST_CHAT,
                messageId = 42,
                remoteFileId = "remote-crlf",
                remoteUniqueId = "unique-crlf",
                backupState = BackupState.BACKED_UP,
                isHidden = false,
                isEncrypted = false,
                trashedAt = null,
                createdAt = 1_000,
                modifiedAt = 1_000,
                addedAt = 1_000
            )
        )
        server.start(0)
        val res = get("/stream/crlf?pin=2468", range = "bytes=0-3")
        assertEquals(206, res.code)
        assertEquals(null, res.header("X-Injected"))
    }

    @Test
    fun `T1_3 start and catalog format ASCII PINs and sizes under Arabic locale`() = runBlocking {
        val prevLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            // Store an invalid Arabic-Indic PIN in prefs; start() must replace it with ASCII digits.
            val arabicSettings = FakeSettings(
                UserPreferences(storageChatId = TEST_CHAT, streamBridgePin = "\u0661\u0662\u0663\u0664")
            )
            val localeServer = LocalStreamBridgeServer(
                fileDao = harness.database.fileDao(),
                filePartDao = harness.database.filePartDao(),
                activeChannel = harness.activeChannel,
                telegramClient = harness.telegram,
                settingsRepository = arabicSettings,
                wrappedKeyRepository = unused()
            )
            try {
                seedFile("localeMovie")
                val status = localeServer.start(0)
                assertTrue("Generated PIN must be ASCII: ${status.pin}", status.pin.all { it in '0'..'9' })
                val regen = localeServer.regeneratePin()
                assertTrue("Regenerated PIN must be ASCII: $regen", regen.all { it in '0'..'9' })

                val html = getFromPort(status.port, "/?pin=$regen").body
                assertTrue("Expected ASCII MB size in HTML catalog", html.contains("0.0 MB"))
            } finally {
                localeServer.stop()
            }
        } finally {
            Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun `T1_4 stalled multi-part remote stream throws and aborts without splicing next part`() = runBlocking {
        val part1Accessed = java.util.concurrent.atomic.AtomicBoolean(false)
        val stallingTelegram = object : TelegramClient by unused() {
            override suspend fun resolveFile(remoteFileId: String): TelegramFileInfo {
                if (remoteFileId == "part-1-remote") {
                    part1Accessed.set(true)
                }
                return TelegramFileInfo(
                    fileId = if (remoteFileId == "part-0-remote") 100 else 101,
                    sizeBytes = 16L,
                    localPath = null,
                    isDownloadingCompleted = false,
                    isDownloadingActive = false,
                    downloadOffset = 0L,
                    downloadedPrefixSize = 0L
                )
            }

            override suspend fun requestFileRange(fileId: Int, offset: Long, limit: Long) = Unit

            override suspend fun getFileInfo(fileId: Int): TelegramFileInfo = TelegramFileInfo(
                fileId = fileId,
                sizeBytes = 16L,
                localPath = null,
                isDownloadingCompleted = false,
                isDownloadingActive = false,
                downloadOffset = 0L,
                downloadedPrefixSize = 0L
            )

            override suspend fun readFilePart(fileId: Int, offset: Long, count: Long): ByteArray {
                return if (fileId == 101) "PART1_BYTES_XXXX".encodeToByteArray() else ByteArray(0)
            }

            override suspend fun cancelFileDownload(fileId: Int) = Unit
            override fun fileUpdates(fileId: Int): Flow<TelegramFileInfo> = emptyFlow()
        }

        val stallServer = LocalStreamBridgeServer(
            fileDao = harness.database.fileDao(),
            filePartDao = harness.database.filePartDao(),
            activeChannel = harness.activeChannel,
            telegramClient = stallingTelegram,
            settingsRepository = settings,
            wrappedKeyRepository = unused()
        ).apply {
            chunkMaxAttempts = 2
            chunkPollDelayMs = 5L
        }

        try {
            harness.database.fileDao().upsert(
                FileEntity(
                    id = "multipart-stall",
                    folderId = null,
                    name = "big.mkv",
                    sizeBytes = 32L,
                    mimeType = "video/x-matroska",
                    category = FileCategory.VIDEO,
                    localPath = null,
                    contentHash = null,
                    chatId = TEST_CHAT,
                    messageId = 90,
                    remoteFileId = "part-0-remote",
                    remoteUniqueId = "unique-ms",
                    partCount = 2,
                    backupState = BackupState.BACKED_UP,
                    isHidden = false,
                    isEncrypted = false,
                    trashedAt = null,
                    createdAt = 1_000,
                    modifiedAt = 1_000,
                    addedAt = 1_000
                )
            )
            harness.database.filePartDao().upsert(
                FilePartEntity("multipart-stall", 0, TEST_CHAT, 90, "part-0-remote", "u0", 0L, 16L, 16L, 1_000L)
            )
            harness.database.filePartDao().upsert(
                FilePartEntity("multipart-stall", 1, TEST_CHAT, 91, "part-1-remote", "u1", 16L, 16L, 16L, 1_000L)
            )
            val status = stallServer.start(0)
            val res = getFromPort(status.port, "/stream/multipart-stall?pin=2468", range = "bytes=0-31")
            assertEquals(206, res.code)
            assertFalse("Part 1 must NEVER be accessed/spliced after Part 0 stalls", part1Accessed.get())
            assertTrue("Stream must abort cleanly with 0 bytes instead of splicing part 1", res.rawBytes.isEmpty())
        } finally {
            stallServer.stop()
        }
    }

    private suspend fun seedFile(
        id: String,
        isHidden: Boolean = false,
        isEncrypted: Boolean = false,
        trashedAt: Long? = null
    ) {
        harness.database.fileDao().upsert(
            FileEntity(
                id = id,
                folderId = null,
                name = "$id.mkv",
                sizeBytes = payload.size.toLong(),
                mimeType = "video/x-matroska",
                category = FileCategory.VIDEO,
                localPath = localFile.absolutePath,
                contentHash = null,
                chatId = TEST_CHAT,
                messageId = 40,
                remoteFileId = "remote-$id",
                remoteUniqueId = "unique-$id",
                backupState = BackupState.BACKED_UP,
                isHidden = isHidden,
                isEncrypted = isEncrypted,
                trashedAt = trashedAt,
                createdAt = 1_000,
                modifiedAt = 1_000,
                addedAt = 1_000
            )
        )
    }

    private fun get(path: String, range: String? = null): Response =
        getFromPort(server.status.value.port, path, range)

    private fun getFromPort(port: Int, path: String, range: String? = null): Response {
        val url = URL("http://127.0.0.1:$port$path")
        val connection = url.openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.connectTimeout = 5_000
        connection.readTimeout = 10_000
        if (range != null) connection.setRequestProperty("Range", range)
        val code = connection.responseCode
        val raw = try {
            connection.inputStream.use { it.readBytes() }
        } catch (_: Throwable) {
            ByteArray(0)
        }
        val headers = connection.headerFields
        connection.disconnect()
        return Response(code, raw, headers)
    }

    private data class Response(
        val code: Int,
        val rawBytes: ByteArray,
        val headers: Map<String, List<String>>
    ) {
        val body: String get() = rawBytes.decodeToString()
        val bodyBytes: List<Byte> get() = rawBytes.toList()

        fun header(name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
    }
}
