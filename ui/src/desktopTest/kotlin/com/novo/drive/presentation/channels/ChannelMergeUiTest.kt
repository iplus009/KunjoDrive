package com.novo.drive.presentation.channels

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.novo.drive.domain.model.ChannelMergePhase
import com.novo.drive.domain.model.ChannelMergeProgress
import com.novo.drive.domain.model.DriveChannel
import com.novo.drive.domain.model.PendingChannelMerge
import com.novo.drive.presentation.onboarding.ChannelSelectStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ChannelMergeUiTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun `ChannelSelectStep shows Create new drive even when an existing drive exists`() {
        var createdLabel: String? = null
        val existing = listOf(channel(-1001L, "Novo Drive Personal", remoteCount = 12))

        rule.setContent {
            MaterialTheme {
                ChannelSelectStep(
                    channels = existing,
                    selectedChatId = -1001L,
                    justCreated = false,
                    working = false,
                    creatingDrive = false,
                    error = null,
                    pendingMerges = emptyList(),
                    mergeProgress = null,
                    onSelect = {},
                    onRetry = {},
                    onCreateNewDrive = { createdLabel = it },
                    onStartMerge = { _, _, _ -> },
                    onCancelMerge = {},
                    onDismissMergeProgress = {},
                    onContinue = {}
                )
            }
        }

        rule.onNodeWithText("Create new drive").assertIsDisplayed().performClick()
        rule.onNodeWithText("Create").assertIsDisplayed().performClick()
        assertEquals("", createdLabel)
    }

    @Test
    fun `ChannelSelectStep shows Merge existing drives and PendingMergeBanner when multiple drives exist`() {
        var startedMerge: Triple<Long, Long, Boolean>? = null
        val channels = listOf(
            channel(-1001L, "Novo Drive Main", remoteCount = 20),
            channel(-1002L, "Novo Drive Old", remoteCount = 5)
        )
        val pending = listOf(
            PendingChannelMerge(
                sourceChatId = -1002L,
                targetChatId = -1001L,
                processedFiles = 2,
                totalFiles = 5,
                copiedFiles = 2,
                skippedDuplicates = 0,
                failedFiles = 0,
                updatedAt = 100L
            )
        )

        rule.setContent {
            MaterialTheme {
                ChannelSelectStep(
                    channels = channels,
                    selectedChatId = -1001L,
                    justCreated = false,
                    working = false,
                    creatingDrive = false,
                    error = null,
                    pendingMerges = pending,
                    mergeProgress = null,
                    onSelect = {},
                    onRetry = {},
                    onCreateNewDrive = {},
                    onStartMerge = { s, t, d -> startedMerge = Triple(s, t, d) },
                    onCancelMerge = {},
                    onDismissMergeProgress = {},
                    onContinue = {}
                )
            }
        }

        rule.onNodeWithText("Merge existing drives").assertIsDisplayed()
        rule.onNodeWithText("Resume merge").assertIsDisplayed().performClick()
        assertEquals(Triple(-1002L, -1001L, false), startedMerge)
    }

    @Test
    fun `MergeProgressDialog renders rate limit wait and pause button`() {
        var cancelled = false
        val progress = ChannelMergeProgress(
            sourceChatId = -1002L,
            targetChatId = -1001L,
            phase = ChannelMergePhase.COPYING_FILES,
            processedFiles = 3,
            totalFiles = 10,
            copiedFiles = 2,
            skippedDuplicates = 1,
            failedFiles = 0,
            currentFileName = "vacation.mp4",
            rateLimitWaitSeconds = 12
        )

        rule.setContent {
            MaterialTheme {
                MergeProgressDialog(
                    progress = progress,
                    onCancel = { cancelled = true },
                    onRetry = { _, _ -> },
                    onDismiss = {}
                )
            }
        }

        rule.onNodeWithText("Copying files (3/10)…").assertIsDisplayed()
        rule.onNodeWithText("vacation.mp4").assertIsDisplayed()
        rule.onNodeWithText("Telegram rate limit — waiting 12s…").assertIsDisplayed()
        rule.onNodeWithText("Pause & save").assertIsDisplayed().performClick()
        assertTrue(cancelled)
    }

    private fun channel(chatId: Long, title: String, remoteCount: Int) = DriveChannel(
        chatId = chatId,
        title = title,
        fileCount = 0,
        remoteFileCount = remoteCount,
        storedBytes = 0L,
        backupFolders = emptySet(),
        photoPath = null,
        isActive = false,
        isIndexed = false,
        lastOpenedAt = 0L
    )
}
