package com.novo.drive.presentation.gallery

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.novo.drive.domain.model.BackupState
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.presentation.components.ErrorState
import com.novo.drive.presentation.components.FileGridItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class GalleryUiFixesTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun `resolveGalleryColumns preserves user columns on phone and adapts on wide desktop`() {
        assertEquals(3, resolveGalleryColumns(maxWidth = 360.dp, preferredColumns = 3))
        assertEquals(4, resolveGalleryColumns(maxWidth = 412.dp, preferredColumns = 4))
        assertEquals(2, resolveGalleryColumns(maxWidth = 360.dp, preferredColumns = 1))

        val desktopDefault = resolveGalleryColumns(maxWidth = 1280.dp, preferredColumns = 3)
        assertTrue("Expected > 3 columns at 1280dp, got $desktopDefault", desktopDefault > 3)

        val desktopZoomedIn = resolveGalleryColumns(maxWidth = 1280.dp, preferredColumns = 2)
        val desktopZoomedOut = resolveGalleryColumns(maxWidth = 1280.dp, preferredColumns = 5)
        assertEquals(desktopDefault - 1, desktopZoomedIn)
        assertEquals((desktopDefault + 2).coerceAtMost(10), desktopZoomedOut)
    }

    @Test
    fun `video FileGridItem positions BackupStateBadge in TopStart away from BottomEnd duration`() {
        val videoFile = DriveFile(
            id = "vid-1",
            folderId = null,
            name = "clip.mp4",
            sizeBytes = 2048L,
            mimeType = "video/mp4",
            category = FileCategory.VIDEO,
            localPath = null,
            contentHash = null,
            chatId = null,
            messageId = null,
            remoteFileId = null,
            remoteUniqueId = null,
            backupState = BackupState.QUEUED,
            isHidden = false,
            isArchived = false,
            isFavorite = false,
            isAvailableOffline = false,
            isEncrypted = false,
            width = 1280,
            height = 720,
            durationMs = 65_000L,
            trashedAt = null,
            iconFileId = null,
            createdAt = 1L,
            modifiedAt = 1L,
            addedAt = 1L
        )

        rule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(160.dp)) {
                    FileGridItem(
                        file = videoFile,
                        selected = false,
                        compact = true,
                        onClick = {},
                        onLongClick = {}
                    )
                }
            }
        }

        val badgeNode = rule.onNodeWithContentDescription("Queued", useUnmergedTree = true)
        val durationNode = rule.onNodeWithText("1:05", useUnmergedTree = true)
        badgeNode.assertIsDisplayed()
        durationNode.assertIsDisplayed()

        val badgeBounds = badgeNode.fetchSemanticsNode().boundsInRoot
        val durationBounds = durationNode.fetchSemanticsNode().boundsInRoot
        assertFalse(
            "BackupStateBadge ($badgeBounds) must not overlap video duration ($durationBounds)",
            badgeBounds.overlaps(durationBounds)
        )
        assertTrue(
            "BackupStateBadge should sit above and left of BottomEnd duration",
            badgeBounds.top < durationBounds.top && badgeBounds.left < durationBounds.left
        )
    }

    @Test
    fun `ErrorState shows message and invokes retry callback`() {
        var retried = 0
        rule.setContent {
            MaterialTheme {
                ErrorState(
                    message = "Network error",
                    onRetry = { retried++ }
                )
            }
        }

        rule.onNodeWithText("Network error").assertIsDisplayed()
        rule.onNodeWithText("Retry").performClick()
        assertEquals(1, retried)
    }
}
