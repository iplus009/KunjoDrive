package com.novo.drive.desktop.media.player

import androidx.compose.ui.input.key.Key
import com.novo.drive.desktop.ui.DesktopKeyAction
import com.novo.drive.desktop.ui.resolveDesktopPreviewKeyAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopPlayerStateTest {

    @Test
    fun `computeDesktopForwardTarget guards non-positive duration and clamps valid duration`() {
        assertEquals(15_000L, computeDesktopForwardTarget(5_000L, 0L))
        assertEquals(25_000L, computeDesktopForwardTarget(15_000L, -1L))
        assertEquals(20_000L, computeDesktopForwardTarget(15_000L, 20_000L))
    }

    @Test
    fun `computeDesktopHoverTimeMs clamps fraction and returns 0 when duration unknown`() {
        assertEquals(0L, computeDesktopHoverTimeMs(0.5f, 0L))
        assertEquals(30_000L, computeDesktopHoverTimeMs(0.5f, 60_000L))
        assertEquals(60_000L, computeDesktopHoverTimeMs(1.4f, 60_000L))
        assertEquals(0L, computeDesktopHoverTimeMs(-0.2f, 60_000L))
    }

    @Test
    fun `computeDesktopReplayAction distinguishes error retry from finished replay`() {
        assertFalse(computeDesktopReplayAction(finished = true, errorOccurred = false))
        assertTrue(computeDesktopReplayAction(finished = false, errorOccurred = true))
    }

    @Test
    fun `keyboard shortcuts drive media playback and yield Left Right on non-media pages`() {
        assertEquals(
            DesktopKeyAction.PLAYER_PLAY_PAUSE,
            resolveDesktopPreviewKeyAction(Key.Spacebar, isMediaPage = true, isFullscreen = false, hasOpenDialog = false)
        )
        assertEquals(
            DesktopKeyAction.PLAYER_PLAY_PAUSE,
            resolveDesktopPreviewKeyAction(Key.K, isMediaPage = true, isFullscreen = false, hasOpenDialog = false)
        )
        assertEquals(
            DesktopKeyAction.PLAYER_SEEK_BACK,
            resolveDesktopPreviewKeyAction(Key.DirectionLeft, isMediaPage = true, isFullscreen = false, hasOpenDialog = false)
        )
        assertEquals(
            DesktopKeyAction.PLAYER_SEEK_FORWARD,
            resolveDesktopPreviewKeyAction(Key.DirectionRight, isMediaPage = true, isFullscreen = false, hasOpenDialog = false)
        )
        assertEquals(
            DesktopKeyAction.TOGGLE_FULLSCREEN,
            resolveDesktopPreviewKeyAction(Key.F, isMediaPage = true, isFullscreen = false, hasOpenDialog = false)
        )
        assertEquals(
            DesktopKeyAction.PLAYER_TOGGLE_MUTE,
            resolveDesktopPreviewKeyAction(Key.M, isMediaPage = true, isFullscreen = false, hasOpenDialog = false)
        )

        // Yield Left/Right to pager on non-media pages and ignore Space/K/M
        assertEquals(
            DesktopKeyAction.PAGER_PREVIOUS,
            resolveDesktopPreviewKeyAction(Key.DirectionLeft, isMediaPage = false, isFullscreen = false, hasOpenDialog = false)
        )
        assertEquals(
            DesktopKeyAction.PAGER_NEXT,
            resolveDesktopPreviewKeyAction(Key.DirectionRight, isMediaPage = false, isFullscreen = false, hasOpenDialog = false)
        )
        assertEquals(
            DesktopKeyAction.NONE,
            resolveDesktopPreviewKeyAction(Key.Spacebar, isMediaPage = false, isFullscreen = false, hasOpenDialog = false)
        )

        // Escape exits fullscreen first, otherwise navigates back; dialogs block shortcuts
        assertEquals(
            DesktopKeyAction.EXIT_FULLSCREEN,
            resolveDesktopPreviewKeyAction(Key.Escape, isMediaPage = true, isFullscreen = true, hasOpenDialog = false)
        )
        assertEquals(
            DesktopKeyAction.NAVIGATE_BACK,
            resolveDesktopPreviewKeyAction(Key.Escape, isMediaPage = true, isFullscreen = false, hasOpenDialog = false)
        )
        assertEquals(
            DesktopKeyAction.NONE,
            resolveDesktopPreviewKeyAction(Key.Spacebar, isMediaPage = true, isFullscreen = false, hasOpenDialog = true)
        )
    }
}
