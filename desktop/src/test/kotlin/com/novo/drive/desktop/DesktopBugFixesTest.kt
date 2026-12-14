package com.novo.drive.desktop

import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.core.media.MediaByteSource
import com.novo.drive.core.telegram.TelegramCredentials
import com.novo.drive.desktop.crypto.LocalKeyCredentialCipher
import com.novo.drive.desktop.files.DesktopDownloadWriter
import com.novo.drive.desktop.media.MediaStreamServer
import com.novo.drive.domain.model.UserPreferences
import com.novo.drive.domain.repository.SettingsRepository
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DesktopBugFixesTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("kunjodrive-desktop-fixes").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun localKeyCipher_regeneratesMasterKeyAfterMidProcessWipe() {
        val paths = testStoragePaths(tempDir)
        val cipher = LocalKeyCredentialCipher(paths)
        val secret1 = "first-session-secret".toByteArray()
        val encrypted1 = cipher.encrypt(secret1)
        assertArrayEquals(secret1, cipher.decrypt(encrypted1))

        val keyFile = File(File(paths.filesDir, "keys"), "master.key")
        assertTrue(keyFile.exists())
        assertEquals(32, keyFile.length())

        // Simulate wipe deleting keys/ mid-process
        File(paths.filesDir, "keys").deleteRecursively()
        assertFalse(keyFile.exists())

        // Encrypting in the same process must recreate master.key on disk
        val secret2 = "second-session-secret".toByteArray()
        val encrypted2 = cipher.encrypt(secret2)
        assertTrue(keyFile.exists())
        assertEquals(32, keyFile.length())

        // A brand-new instance (simulating app restart) must decrypt secret2 cleanly
        val afterRestart = LocalKeyCredentialCipher(paths)
        assertArrayEquals(secret2, afterRestart.decrypt(encrypted2))
    }

    @Test
    fun localKeyCipher_recoversFromTruncatedMasterKeyFile() {
        val paths = testStoragePaths(tempDir)
        val keyFile = File(File(paths.filesDir, "keys"), "master.key")
        keyFile.parentFile.mkdirs()
        keyFile.writeBytes(ByteArray(0))

        val cipher = LocalKeyCredentialCipher(paths)
        val payload = "hello".toByteArray()
        val encrypted = cipher.encrypt(payload)
        assertArrayEquals(payload, cipher.decrypt(encrypted))
        assertEquals(32, keyFile.length())
    }

    @Test
    fun mediaStreamServer_parseRangeRejectsZeroAndNegativeSuffixes() {
        val server = MediaStreamServer()
        assertNull(server.parseRange("bytes=-0", 100L))
        assertNull(server.parseRange("bytes=--5", 100L))
        assertNull(server.parseRange("bytes=0-abc", 100L))
        assertNull(server.parseRange("bytes=100-", 100L))
        assertNull(server.parseRange("bytes=50-10", 100L))
        assertEquals(90L to 99L, server.parseRange("bytes=-10", 100L))
        assertEquals(0L to 99L, server.parseRange("bytes=-500", 100L))
        assertEquals(10L to 19L, server.parseRange("bytes=10-19", 100L))
        assertEquals(10L to 99L, server.parseRange("bytes=10-", 100L))
    }

    @Test
    fun mediaStreamServer_releasePreviousUrlDoesNotStopNewerStream() {
        val server = MediaStreamServer()
        try {
            val urlA = server.serve("a.mp4", "video/mp4") { inMemorySource("stream-A".toByteArray()) }
            val urlB = server.serve("b.mp4", "video/mp4") { inMemorySource("stream-B".toByteArray()) }

            // Disposing pane A after pane B already started must not stop stream B
            server.release(urlA)

            val conn = (URI(urlB).toURL().openConnection() as HttpURLConnection).apply {
                connectTimeout = 2_000
                readTimeout = 2_000
            }
            assertEquals(200, conn.responseCode)
            val body = conn.inputStream.use { it.readBytes() }
            assertArrayEquals("stream-B".toByteArray(), body)
            conn.disconnect()

            // Releasing the active urlB stops the server cleanly
            server.release(urlB)
        } finally {
            server.stop()
        }
    }

    @Test
    fun desktopDownloadWriter_blocksTraversalAndDeletesPartialFileOnFailure() {
        val downloadRoot = File(tempDir, "downloads").apply { mkdirs() }
        val writer = DesktopDownloadWriter(fakeSettingsRepository(downloadRoot.absolutePath))

        val writtenPath = writer.write(
            fileName = "..",
            mimeType = "text/plain",
            folderPath = "../../outside/sub"
        ) { out ->
            out.write("safe-data".toByteArray())
        }
        assertNotNull(writtenPath)
        val writtenFile = File(writtenPath!!)
        val expectedRoot = File(downloadRoot, "KunjoDrive").canonicalFile.toPath()
        assertTrue(writtenFile.canonicalFile.toPath().startsWith(expectedRoot))
        assertEquals("safe-data", writtenFile.readText())

        // On write failure, partial destination file must be deleted
        val failedPath = writer.write(
            fileName = "broken.bin",
            mimeType = "application/octet-stream",
            folderPath = "sub"
        ) { out ->
            out.write("partial".toByteArray())
            throw IOException("Simulated decryption error")
        }
        assertNull(failedPath)
        assertFalse(File(File(File(downloadRoot, "KunjoDrive"), "sub"), "broken.bin").exists())
    }

    private fun testStoragePaths(root: File) = object : AppStoragePaths {
        override val filesDir: File = File(root, "files").apply { mkdirs() }
        override val cacheDir: File = File(root, "cache").apply { mkdirs() }
        override val externalCacheDir: File? = null
        override val externalStorageRoot: File? = null
    }

    private fun inMemorySource(bytes: ByteArray) = object : MediaByteSource {
        override suspend fun size(): Long = bytes.size.toLong()
        override suspend fun read(position: Long, count: Int): ByteArray {
            val start = position.toInt().coerceAtLeast(0)
            if (start >= bytes.size) return ByteArray(0)
            val end = (start + count).coerceAtMost(bytes.size)
            return bytes.copyOfRange(start, end)
        }
        override fun close() = Unit
    }

    private fun fakeSettingsRepository(downloadDir: String): SettingsRepository {
        val state = MutableStateFlow(UserPreferences(downloadDirectory = downloadDir))
        return object : SettingsRepository {
            override val preferences: Flow<UserPreferences> = state
            override suspend fun update(transform: (UserPreferences) -> UserPreferences) {
                state.value = transform(state.value)
            }
            override suspend fun getTelegramCredentials(): TelegramCredentials? = null
            override suspend fun setTelegramCredentials(credentials: TelegramCredentials) = Unit
            override suspend fun hasStoredTelegramCredentials(): Boolean = false
            override suspend fun clearTelegramCredentials() = Unit
        }
    }
}
