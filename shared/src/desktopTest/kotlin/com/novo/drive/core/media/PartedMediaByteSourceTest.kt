package com.novo.drive.core.media

import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.core.telegram.TelegramFileInfo
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartedMediaByteSourceTest {

    @Suppress("UNCHECKED_CAST")
    private fun unusedClient(): TelegramClient = Proxy.newProxyInstance(
        TelegramClient::class.java.classLoader,
        arrayOf(TelegramClient::class.java)
    ) { _, method, _ ->
        throw UnsupportedOperationException("Unexpected call: ${method.name}")
    } as TelegramClient

    @Test
    fun `unencrypted mid-file seek does not fetch byte 0 range`() = runBlocking {
        val partSize = 1_000_000L
        val seekOffset = 500_000L
        val payload = ByteArray(partSize.toInt()) { (it % 251).toByte() }
        val rangeRequests = mutableListOf<Triple<Int, Long, Long>>()
        val updates = MutableStateFlow(
            TelegramFileInfo(
                fileId = 42,
                sizeBytes = partSize,
                localPath = null,
                isDownloadingCompleted = false,
                isDownloadingActive = false,
                downloadOffset = 0L,
                downloadedPrefixSize = 0L
            )
        )

        val fakeClient = object : TelegramClient by unusedClient() {
            override suspend fun resolveFile(remoteFileId: String): TelegramFileInfo = updates.value

            override suspend fun getFileInfo(fileId: Int): TelegramFileInfo = updates.value

            override suspend fun requestFileRange(fileId: Int, offset: Long, limit: Long) {
                rangeRequests += Triple(fileId, offset, limit)
                updates.value = updates.value.copy(
                    isDownloadingActive = true,
                    downloadOffset = offset,
                    downloadedPrefixSize = 4096L
                )
            }

            override suspend fun readFilePart(fileId: Int, offset: Long, count: Long): ByteArray {
                val info = updates.value
                val start = info.downloadOffset
                val end = start + info.downloadedPrefixSize
                if (offset < start || offset + count > end) return ByteArray(0)
                return payload.copyOfRange(offset.toInt(), (offset + count).toInt())
            }

            override suspend fun cancelFileDownload(fileId: Int) = Unit

            override fun fileUpdates(fileId: Int): Flow<TelegramFileInfo> = updates
        }

        val source = PartedMediaByteSource(
            telegramClient = fakeClient,
            streamCrypto = StreamCrypto(),
            parts = listOf(MediaPart(remoteFileId = "part-0", plainOffset = 0L, plainSize = partSize)),
            encrypted = false,
            contentKey = null
        )

        val chunk = source.read(seekOffset, 128)
        assertArrayEquals(payload.copyOfRange(seekOffset.toInt(), seekOffset.toInt() + 128), chunk)
        assertFalse("Should not request byte 0 on unencrypted seek", rangeRequests.any { it.second == 0L })
        assertEquals(listOf(Triple(42, seekOffset, 0L)), rangeRequests)
        source.close()
    }

    @Test
    fun `encrypted mid-file seek still requests byte 0 header before frame`() = runBlocking {
        val crypto = StreamCrypto()
        val key = ByteArray(32) { (it + 1).toByte() }
        val plain = ByteArray(2048) { (it % 199).toByte() }
        val sealedOut = ByteArrayOutputStream()
        crypto.encryptStream(key, ByteArrayInputStream(plain), sealedOut)
        val sealedBytes = sealedOut.toByteArray()

        val rangeRequests = mutableListOf<Triple<Int, Long, Long>>()
        val fakeClient = object : TelegramClient by unusedClient() {
            override suspend fun resolveFile(remoteFileId: String): TelegramFileInfo = TelegramFileInfo(
                fileId = 77,
                sizeBytes = sealedBytes.size.toLong(),
                localPath = null,
                isDownloadingCompleted = false,
                isDownloadingActive = false,
                downloadOffset = 0L,
                downloadedPrefixSize = 0L
            )

            override suspend fun getFileInfo(fileId: Int): TelegramFileInfo = TelegramFileInfo(
                fileId = fileId,
                sizeBytes = sealedBytes.size.toLong(),
                localPath = null,
                isDownloadingCompleted = true,
                isDownloadingActive = false,
                downloadOffset = 0L,
                downloadedPrefixSize = sealedBytes.size.toLong()
            )

            override suspend fun requestFileRange(fileId: Int, offset: Long, limit: Long) {
                rangeRequests += Triple(fileId, offset, limit)
            }

            override suspend fun readFilePart(fileId: Int, offset: Long, count: Long): ByteArray {
                val start = offset.toInt()
                val end = minOf(sealedBytes.size, start + count.toInt())
                return sealedBytes.copyOfRange(start, end)
            }

            override suspend fun cancelFileDownload(fileId: Int) = Unit

            override fun fileUpdates(fileId: Int): Flow<TelegramFileInfo> = MutableStateFlow(
                TelegramFileInfo(
                    fileId = fileId,
                    sizeBytes = sealedBytes.size.toLong(),
                    localPath = null,
                    isDownloadingCompleted = true,
                    isDownloadingActive = false,
                    downloadOffset = 0L,
                    downloadedPrefixSize = sealedBytes.size.toLong()
                )
            )
        }

        val source = PartedMediaByteSource(
            telegramClient = fakeClient,
            streamCrypto = crypto,
            parts = listOf(MediaPart(remoteFileId = "enc-0", plainOffset = 0L, plainSize = plain.size.toLong())),
            encrypted = true,
            contentKey = key
        )

        val read = source.read(512L, 256)
        assertArrayEquals(plain.copyOfRange(512, 768), read)
        assertTrue("Expected byte 0 range fetch for encrypted salt header", rangeRequests.any { it.second == 0L })
        source.close()
    }
}
