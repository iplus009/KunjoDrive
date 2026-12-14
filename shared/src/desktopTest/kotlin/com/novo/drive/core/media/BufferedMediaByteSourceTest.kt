package com.novo.drive.core.media

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class BufferedMediaByteSourceTest {

    private val bytes = ByteArray(10_000) { (it % 251).toByte() }

    private class CountingSource(private val bytes: ByteArray) : MediaByteSource {
        var reads = 0
        override suspend fun size(): Long = bytes.size.toLong()
        override suspend fun read(position: Long, count: Int): ByteArray {
            reads++
            if (position >= bytes.size) return ByteArray(0)
            val end = minOf(position + count, bytes.size.toLong()).toInt()
            return bytes.copyOfRange(position.toInt(), end)
        }
        override fun close() = Unit
    }

    @Test
    fun `tiny sequential reads reach the source once per chunk`() = runBlocking {
        val inner = CountingSource(bytes)
        val buffered = BufferedMediaByteSource(inner, chunkSize = 1_000)

        val out = ByteArray(bytes.size)
        var position = 0
        while (position < bytes.size) {
            val piece = buffered.read(position.toLong(), 3)
            piece.copyInto(out, position)
            position += piece.size
        }

        assertArrayEquals(bytes, out)
        assertEquals(10, inner.reads)
    }

    @Test
    fun `a read larger than the chunk is served whole`() = runBlocking {
        val buffered = BufferedMediaByteSource(CountingSource(bytes), chunkSize = 100)

        assertArrayEquals(bytes.copyOfRange(50, 550), buffered.read(50, 500))
    }

    @Test
    fun `reading past the end returns nothing`() = runBlocking {
        val buffered = BufferedMediaByteSource(CountingSource(bytes), chunkSize = 1_000)

        assertEquals(0, buffered.read(10_000, 10).size)
    }

    @Test
    fun `negative position or non-positive count returns empty array`() = runBlocking {
        val buffered = BufferedMediaByteSource(CountingSource(bytes), chunkSize = 1_000)

        assertEquals(0, buffered.read(-1, 10).size)
        assertEquals(0, buffered.read(0, 0).size)
    }

    @Test
    fun `read spanning buffered chunk tail fulfills full requested count`() = runBlocking {
        val inner = CountingSource(bytes)
        val buffered = BufferedMediaByteSource(inner, chunkSize = 1_000)
        buffered.read(0, 10)

        val spanning = buffered.read(990, 25)
        assertArrayEquals(bytes.copyOfRange(990, 1015), spanning)
        assertEquals(2, inner.reads)
    }

    @Test
    fun `a jump outside the buffer fetches from the new position`() = runBlocking {
        val inner = CountingSource(bytes)
        val buffered = BufferedMediaByteSource(inner, chunkSize = 1_000)
        buffered.read(0, 4)

        assertArrayEquals(bytes.copyOfRange(9_000, 9_004), buffered.read(9_000, 4))
        assertArrayEquals(bytes.copyOfRange(2, 6), buffered.read(2, 4))
        assertEquals(3, inner.reads)
    }

    @Test
    fun `default chunking starts at 256 KB, scales up to 4 MB sequentially, and resets on seek`() = runBlocking {
        val totalSize = 10 * 1024 * 1024
        val requestedCounts = mutableListOf<Pair<Long, Int>>()
        val inner = object : MediaByteSource {
            override suspend fun size(): Long = totalSize.toLong()
            override suspend fun read(position: Long, count: Int): ByteArray {
                requestedCounts += position to count
                if (position >= totalSize) return ByteArray(0)
                val take = minOf(count.toLong(), totalSize - position).toInt()
                return ByteArray(take) { ((position + it) % 251).toByte() }
            }
            override fun close() = Unit
        }
        val buffered = BufferedMediaByteSource(inner)

        // Initial probe is 256 KB
        buffered.read(0L, 64)
        // Sequential continuations scale: 512 KB -> 1 MB -> 2 MB -> 4 MB -> capped at 4 MB
        var offset = 256L * 1024L
        buffered.read(offset, 64) // triggers 512 KB
        offset += 512L * 1024L
        buffered.read(offset, 64) // triggers 1 MB
        offset += 1024L * 1024L
        buffered.read(offset, 64) // triggers 2 MB
        offset += 2048L * 1024L
        buffered.read(offset, 64) // triggers 4 MB
        offset += 4096L * 1024L
        buffered.read(offset, 64) // capped at 4 MB

        // Random jump resets probe back to 256 KB
        buffered.read(1_000L, 64)

        assertEquals(
            listOf(
                0L to 256 * 1024,
                256L * 1024L to 512 * 1024,
                768L * 1024L to 1024 * 1024,
                1792L * 1024L to 2048 * 1024,
                3840L * 1024L to 4096 * 1024,
                7936L * 1024L to 4096 * 1024,
                1_000L to 256 * 1024
            ),
            requestedCounts
        )
    }
}
