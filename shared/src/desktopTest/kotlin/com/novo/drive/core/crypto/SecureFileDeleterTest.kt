package com.novo.drive.core.crypto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SecureFileDeleterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `deletes non-empty file and handles missing or empty files cleanly`() {
        val deleter = SecureFileDeleter()
        val nonEmpty = tempFolder.newFile("secret.bin").apply {
            writeBytes(ByteArray(4096) { 0x5A })
        }
        val empty = tempFolder.newFile("empty.bin")
        val missing = tempFolder.root.resolve("does-not-exist.bin")

        assertTrue(deleter.delete(nonEmpty))
        assertFalse(nonEmpty.exists())

        assertTrue(deleter.delete(empty))
        assertFalse(empty.exists())

        assertTrue(deleter.delete(missing))
    }
}
