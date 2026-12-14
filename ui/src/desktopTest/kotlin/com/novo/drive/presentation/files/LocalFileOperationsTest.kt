package com.novo.drive.presentation.files

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalFileOperationsTest {

    private fun tempDir(prefix: String): File =
        File.createTempFile(prefix, "").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }

    @Test
    fun `copyFileZeroCopy refuses same-path self-copy without truncating source`() = runBlocking {
        val dir = tempDir("local-ops-self")
        val file = File(dir, "sample.txt").apply { writeText("important-data") }

        val copied = IplusLocalFileOperations.copyFileZeroCopy(file, file)

        assertFalse("Self-copy must be rejected", copied)
        assertEquals("important-data", file.readText())
    }

    @Test
    fun `copyFileZeroCopy rejects copying directory into its own descendant`() = runBlocking {
        val dir = tempDir("local-ops-cycle")
        val parent = File(dir, "parent").apply { mkdirs() }
        val child = File(parent, "child").apply { mkdirs() }
        File(parent, "a.txt").writeText("hello")

        val copied = IplusLocalFileOperations.copyFileZeroCopy(parent, File(child, "parent"))

        assertFalse("Copying a directory into its own descendant must be rejected", copied)
        assertEquals("hello", File(parent, "a.txt").readText())
    }

    @Test
    fun `resolveUniqueCopyDestination produces non-colliding sibling name`() = runBlocking {
        val dir = tempDir("local-ops-unique")
        val file = File(dir, "report.pdf").apply { writeText("pdf-bytes") }

        val dest = IplusLocalFileOperations.resolveUniqueCopyDestination(dir, file)
        val copied = IplusLocalFileOperations.copyFileZeroCopy(file, dest)

        assertTrue(copied)
        assertEquals("report (1).pdf", dest.name)
        assertEquals("pdf-bytes", file.readText())
        assertEquals("pdf-bytes", dest.readText())
    }

    @Test
    fun `moveFile to same path is a safe no-op that preserves content`() = runBlocking {
        val dir = tempDir("local-ops-move")
        val file = File(dir, "keep.txt").apply { writeText("keep-me") }

        val moved = IplusLocalFileOperations.moveFile(file, file)

        assertTrue(moved)
        assertTrue(file.exists())
        assertEquals("keep-me", file.readText())
    }
}
