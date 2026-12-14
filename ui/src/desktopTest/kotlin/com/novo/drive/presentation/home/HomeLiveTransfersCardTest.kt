package com.novo.drive.presentation.home

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.novo.drive.domain.model.BackupSession
import com.novo.drive.domain.model.BackupSessionStatus
import com.novo.drive.domain.model.BackupTrigger
import com.novo.drive.domain.model.TransferStage
import com.novo.drive.domain.model.TransferState
import com.novo.drive.domain.model.TransferTask
import com.novo.drive.domain.model.TransferType
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class HomeLiveTransfersCardTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun `LiveActiveTransfersCard shows running filenames percent speed and opens transfers on tap`() {
        var openedTransfers = 0
        val transfers = listOf(
            sampleTransfer(
                id = "t1",
                type = TransferType.UPLOAD,
                displayName = "holiday-video.mp4",
                sizeBytes = 10_000L,
                transferredBytes = 4_500L,
                state = TransferState.RUNNING,
                speedBytesPerSecond = 2_048L
            ),
            sampleTransfer(
                id = "t2",
                type = TransferType.DOWNLOAD,
                displayName = "report.pdf",
                sizeBytes = 5_000L,
                transferredBytes = 1_000L,
                state = TransferState.RUNNING,
                speedBytesPerSecond = 1_024L,
                stage = TransferStage.JOINING
            ),
            sampleTransfer(
                id = "t3",
                type = TransferType.BACKUP,
                displayName = "IMG_001.jpg",
                sizeBytes = 2_000L,
                transferredBytes = 0L,
                state = TransferState.QUEUED,
                speedBytesPerSecond = 0L
            )
        )

        rule.mainClock.autoAdvance = false
        rule.setContent {
            MaterialTheme {
                LiveActiveTransfersCard(
                    activeTransferCount = 5,
                    transfers = transfers,
                    onClick = { openedTransfers++ }
                )
            }
        }
        rule.mainClock.advanceTimeByFrame()

        rule.onNodeWithText("5 active transfers").assertIsDisplayed()
        rule.onNodeWithText("holiday-video.mp4").assertIsDisplayed()
        rule.onNodeWithText("45%", substring = true).assertIsDisplayed()
        rule.onNodeWithText("2.0 KB/s", substring = true).assertIsDisplayed()
        rule.onNodeWithText("report.pdf").assertIsDisplayed()
        rule.onNodeWithText("IMG_001.jpg").assertIsDisplayed()
        rule.onNodeWithText("+2 more in queue").assertIsDisplayed()

        rule.onNodeWithText("holiday-video.mp4").performClick()
        rule.mainClock.advanceTimeByFrame()
        assertEquals(1, openedTransfers)
    }

    @Test
    fun `BackupCard opens transfers when tapped and keeps pause button independent`() {
        var openedTransfers = 0
        var pausedSession: String? = null
        val state = HomeUiState(
            loading = false,
            totalFiles = 10,
            backedUpCount = 4,
            activeBackup = BackupSession(
                id = "session-1",
                trigger = BackupTrigger.MANUAL,
                status = BackupSessionStatus.RUNNING,
                totalFiles = 6,
                completedFiles = 2,
                failedFiles = 0,
                skippedFiles = 0,
                totalBytes = 6000L,
                transferredBytes = 2000L,
                startedAt = 1L,
                completedAt = null
            )
        )

        rule.mainClock.autoAdvance = false
        rule.setContent {
            MaterialTheme {
                BackupCard(
                    state = state,
                    scanning = false,
                    onChooseFolders = {},
                    onScanNow = {},
                    onBackUpPending = {},
                    onPause = { pausedSession = it },
                    onResume = {},
                    onCancel = {},
                    onOpenTransfers = { openedTransfers++ }
                )
            }
        }
        rule.mainClock.advanceTimeByFrame()

        rule.onNodeWithText("Pause").performClick()
        rule.mainClock.advanceTimeByFrame()
        assertEquals("session-1", pausedSession)
        assertEquals(0, openedTransfers)

        rule.onNodeWithText("Backing up", substring = true).performClick()
        rule.mainClock.advanceTimeByFrame()
        assertEquals(1, openedTransfers)
    }

    private fun sampleTransfer(
        id: String,
        type: TransferType,
        displayName: String,
        sizeBytes: Long,
        transferredBytes: Long,
        state: TransferState,
        speedBytesPerSecond: Long,
        stage: TransferStage? = null
    ) = TransferTask(
        id = id,
        type = type,
        fileId = "file-$id",
        displayName = displayName,
        sizeBytes = sizeBytes,
        transferredBytes = transferredBytes,
        state = state,
        priority = 0,
        errorMessage = null,
        speedBytesPerSecond = speedBytesPerSecond,
        stage = stage,
        createdAt = 1L,
        updatedAt = 2L,
        completedAt = null
    )
}
