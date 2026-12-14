package com.novo.drive.core

import com.novo.drive.core.crypto.CredentialCipher
import com.novo.drive.core.crypto.CryptoKeys
import com.novo.drive.core.crypto.FileWrappedKeyRepository
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.TdlibDatabaseKeyProviderImpl
import com.novo.drive.core.files.AppStoragePaths
import com.novo.drive.core.media.MediaPart
import com.novo.drive.core.media.PartedMediaByteSource
import com.novo.drive.core.publish.PublishOutboxDrainer
import com.novo.drive.core.security.NativeSecurityBridge
import com.novo.drive.core.telegram.ProxyLink
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramFileInfo
import com.novo.drive.testing.unused
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class CoreBugFixesTest {

    private fun tempPaths(): AppStoragePaths {
        val root = Files.createTempDirectory("kunjo-core-test").toFile().apply { deleteOnExit() }
        val files = File(root, "files").apply { mkdirs() }
        val cache = File(root, "cache").apply { mkdirs() }
        return object : AppStoragePaths {
            override val filesDir: File = files
            override val cacheDir: File = cache
            override val externalCacheDir: File? = null
            override val externalStorageRoot: File? = null
        }
    }

    @Test
    fun `FileWrappedKeyRepository returns defensive copies so caller wipe does not corrupt cache`() {
        val paths = tempPaths()
        val passthrough = object : CredentialCipher {
            override fun encrypt(plaintext: ByteArray): ByteArray = plaintext.copyOf()
            override fun decrypt(ciphertext: ByteArray): ByteArray = ciphertext.copyOf()
        }
        val repo = FileWrappedKeyRepository(paths, passthrough)
        val original = ByteArray(32) { (it + 1).toByte() }
        val storedInput = original.copyOf()
        repo.store(CryptoKeys.CONTENT, storedInput)
        storedInput.fill(0)

        val fetched1 = repo.get(CryptoKeys.CONTENT)!!
        assertArrayEquals(original, fetched1)
        fetched1.fill(0)

        val fetched2 = repo.getOrCreate(CryptoKeys.CONTENT)
        assertArrayEquals(original, fetched2)
    }

    @Test
    fun `TdlibDatabaseKeyProviderImpl drops tdlib dir at most once after key recreation`() {
        val paths = tempPaths()
        var failOnce = true
        val flakyCipher = object : CredentialCipher {
            override fun encrypt(plaintext: ByteArray): ByteArray = plaintext.copyOf()
            override fun decrypt(ciphertext: ByteArray): ByteArray {
                if (failOnce) {
                    failOnce = false
                    throw IllegalStateException("Keystore key invalidated")
                }
                return ciphertext.copyOf()
            }
        }
        val keysDir = File(paths.filesDir, "keys").apply { mkdirs() }
        File(keysDir, "${CryptoKeys.TDLIB_DATABASE}.bin").writeBytes(ByteArray(32))
        val tdlibDir = File(paths.filesDir, "tdlib").apply { mkdirs() }
        val oldDb = File(tdlibDir, "old.sqlite").apply { writeText("old") }

        val repo = FileWrappedKeyRepository(paths, flakyCipher)
        val provider = TdlibDatabaseKeyProviderImpl(paths, repo)

        // First call recreates key and drops unusable old database
        provider.databaseKey()
        assertFalse(oldDb.exists())

        // Recreate a valid new database file and call databaseKey() again in same process
        tdlibDir.mkdirs()
        val freshDb = File(tdlibDir, "fresh.sqlite").apply { writeText("fresh") }
        provider.databaseKey()
        assertTrue("Second databaseKey() call must NOT delete newly created tdlib DB", freshDb.exists())
    }

    @Test
    fun `PublishOutboxDrainer excludes transient 401 408 429 from permanent codes`() {
        assertFalse(PublishOutboxDrainer.isPermanentCode(401))
        assertFalse(PublishOutboxDrainer.isPermanentCode(408))
        assertFalse(PublishOutboxDrainer.isPermanentCode(429))
        assertFalse(PublishOutboxDrainer.isPermanentCode(500))
        assertTrue(PublishOutboxDrainer.isPermanentCode(400))
        assertTrue(PublishOutboxDrainer.isPermanentCode(404))
    }

    @Test
    fun `ProxyLink decodes multi-byte UTF-8 percent-encoded SOCKS5 credentials`() {
        // "বাংলা" in UTF-8 percent-encoding
        val parsed = ProxyLink.parse("tg://socks?server=127.0.0.1&port=1080&user=%E0%A6%AC%E0%A6%BE%E0%A6%82%E0%A6%B2%E0%A6%BE&pass=p%40ss%E2%9C%93")
        assertNotNull(parsed)
        assertEquals("বাংলা", parsed!!.username)
        assertEquals("p@ss✓", parsed.password)
    }

    @Test
    fun `PartedMediaByteSource handles partial encrypted frame reads and cancels preloaded part on close`() = runBlocking {
        val crypto = StreamCrypto()
        val key = ByteArray(32) { (it * 3 + 7).toByte() }
        val plain = ByteArray(1024) { (it % 251).toByte() }
        val sealedOut = ByteArrayOutputStream()
        crypto.encryptStream(key, ByteArrayInputStream(plain), sealedOut)
        val sealedBytes = sealedOut.toByteArray()

        val cancelledIds = mutableListOf<Int>()
        var frameReadCount = 0
        val fakeClient = object : TelegramClient by unused() {
            override suspend fun resolveFile(remoteFileId: String): TelegramFileInfo {
                val id = if (remoteFileId == "p0") 10 else 20
                return TelegramFileInfo(
                    fileId = id,
                    sizeBytes = sealedBytes.size.toLong(),
                    localPath = null,
                    isDownloadingCompleted = false,
                    isDownloadingActive = true,
                    downloadOffset = 0L,
                    downloadedPrefixSize = sealedBytes.size.toLong()
                )
            }

            override suspend fun getFileInfo(fileId: Int): TelegramFileInfo = TelegramFileInfo(
                fileId = fileId,
                sizeBytes = sealedBytes.size.toLong(),
                localPath = null,
                isDownloadingCompleted = true,
                isDownloadingActive = false,
                downloadOffset = 0L,
                downloadedPrefixSize = sealedBytes.size.toLong()
            )

            override suspend fun requestFileRange(fileId: Int, offset: Long, limit: Long) = Unit

            override suspend fun readFilePart(fileId: Int, offset: Long, count: Long): ByteArray {
                val start = offset.toInt()
                val end = minOf(sealedBytes.size, start + count.toInt())
                // Simulate partial download on the first read of the encrypted frame
                if (start > 0 && frameReadCount++ == 0) {
                    return sealedBytes.copyOfRange(start, minOf(end, start + 16))
                }
                return sealedBytes.copyOfRange(start, end)
            }

            override suspend fun cancelFileDownload(fileId: Int) {
                cancelledIds += fileId
            }

            override fun fileUpdates(fileId: Int): Flow<TelegramFileInfo> = emptyFlow()
        }

        val source = PartedMediaByteSource(
            telegramClient = fakeClient,
            streamCrypto = crypto,
            parts = listOf(
                MediaPart(remoteFileId = "p0", plainOffset = 0L, plainSize = plain.size.toLong()),
                MediaPart(remoteFileId = "p1", plainOffset = plain.size.toLong(), plainSize = plain.size.toLong())
            ),
            encrypted = true,
            contentKey = key
        )

        val read = source.read(0L, plain.size)
        assertArrayEquals(plain, read)

        source.close()
        assertTrue("Expected open part 10 to be cancelled", 10 in cancelledIds)
        assertTrue("Expected preloaded part 20 to be cancelled on close()", 20 in cancelledIds)
    }

    @Test
    fun `NativeSecurityBridge reports non-native fallback honestly while passing runtime self-check`() {
        assertFalse(NativeSecurityBridge.isNativeEnforced())
        assertTrue(NativeSecurityBridge.isRuntimeIntegrityValid())
    }
}
