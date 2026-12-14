package com.novo.drive.desktop.files

import com.novo.drive.core.telegram.TelegramCredentials
import com.novo.drive.domain.model.UserPreferences
import com.novo.drive.domain.repository.SettingsRepository
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DesktopDownloadWriterTest {

    private lateinit var tempDir: File
    private lateinit var downloadRoot: File
    private lateinit var writer: DesktopDownloadWriter

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("kunjodrive-dl-writer-test").toFile()
        downloadRoot = File(tempDir, "downloads").apply { mkdirs() }
        writer = DesktopDownloadWriter(fakeSettingsRepository(downloadRoot.absolutePath))
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `moveFrom moves same-filesystem file to KunjoDrive destination and cleans source`() {
        val source = File(tempDir, "assembly.bin").apply {
            writeBytes("hello-world-assembly".toByteArray())
        }

        val savedPath = writer.moveFrom(
            source = source,
            fileName = "movie.mp4",
            mimeType = "video/mp4",
            folderPath = "Movies/2026"
        )

        assertNotNull(savedPath)
        val dest = File(savedPath!!)
        assertTrue(dest.exists())
        assertEquals("hello-world-assembly", dest.readText())
        assertFalse("Source assembly file must be moved/deleted", source.exists())
        val expectedDir = File(File(File(downloadRoot, "KunjoDrive"), "Movies"), "2026")
        assertEquals(expectedDir.canonicalPath, dest.parentFile.canonicalPath)
    }

    @Test
    fun `moveFrom deduplicates colliding target filenames`() {
        val targetDir = File(File(downloadRoot, "KunjoDrive"), "Docs").apply { mkdirs() }
        File(targetDir, "report.pdf").writeText("existing")

        val source = File(tempDir, "report_new.pdf").apply {
            writeText("updated")
        }

        val savedPath = writer.moveFrom(
            source = source,
            fileName = "report.pdf",
            mimeType = "application/pdf",
            folderPath = "Docs"
        )

        assertNotNull(savedPath)
        val dest = File(savedPath!!)
        assertEquals("report (1).pdf", dest.name)
        assertEquals("updated", dest.readText())
        assertEquals("existing", File(targetDir, "report.pdf").readText())
        assertFalse(source.exists())
    }

    @Test
    fun `moveFrom blocks path traversal and returns null for missing source`() {
        val source = File(tempDir, "payload.txt").apply { writeText("safe") }

        val saved = writer.moveFrom(
            source = source,
            fileName = "..",
            mimeType = "text/plain",
            folderPath = "../../etc"
        )

        assertNotNull(saved)
        val expectedRoot = File(downloadRoot, "KunjoDrive").canonicalFile.toPath()
        assertTrue(File(saved!!).canonicalFile.toPath().startsWith(expectedRoot))

        val missing = File(tempDir, "does-not-exist.bin")
        assertNull(
            writer.moveFrom(
                source = missing,
                fileName = "missing.bin",
                mimeType = "application/octet-stream"
            )
        )
    }

    @Test
    fun `write deletes partial file on stream failure`() {
        val result = writer.write(
            fileName = "broken.bin",
            mimeType = "application/octet-stream",
            folderPath = "Temp"
        ) { out ->
            out.write("half".toByteArray())
            throw IOException("disk full")
        }

        assertNull(result)
        assertFalse(File(File(File(downloadRoot, "KunjoDrive"), "Temp"), "broken.bin").exists())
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
