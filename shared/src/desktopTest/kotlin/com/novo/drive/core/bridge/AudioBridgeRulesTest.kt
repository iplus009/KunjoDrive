package com.novo.drive.core.bridge

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AudioBridgeRulesTest {

    private val tracks = listOf(
        AudioTrackItem("id_1", "One", "Artist 1", sizeBytes = 1024L, streamUri = "file:///one.mp3"),
        AudioTrackItem("id_2", "Two", "Artist 2", sizeBytes = 2048L, streamUri = "file:///two.mp3"),
        AudioTrackItem("id_3", "Three", "Artist 3", sizeBytes = 3072L, streamUri = "file:///three.mp3")
    )

    @Test
    fun `KunjoBridgeImpl playQueue preserves streamUri and sizeBytes across navigation`() {
        val bridge = KunjoBridgeImpl()
        bridge.media.playQueue(tracks, 1)

        val first = bridge.media.currentAudio.value!!
        assertEquals("id_2", first.fileId)
        assertEquals("file:///two.mp3", first.streamUri)
        assertEquals(2048L, first.sizeBytes)

        bridge.media.skipNext()
        val second = bridge.media.currentAudio.value!!
        assertEquals("id_3", second.fileId)
        assertEquals("file:///three.mp3", second.streamUri)
        assertEquals(3072L, second.sizeBytes)

        bridge.media.skipPrevious()
        val back = bridge.media.currentAudio.value!!
        assertEquals("id_2", back.fileId)
        assertEquals("file:///two.mp3", back.streamUri)
        assertEquals(2048L, back.sizeBytes)
    }

    @Test
    fun `AudioQueueCursor shuffle with repeat off visits each track once and terminates`() {
        val cursor = AudioQueueCursor(random = Random(42), wrapManualSkip = false)
        cursor.setQueue(tracks, startIndex = 0)
        cursor.setShuffle(enabled = true, currentFileId = "id_1")
        cursor.setRepeatMode(0)

        val visited = mutableListOf("id_1")
        var current = "id_1"
        repeat(2) {
            val outcome = cursor.next(current, fromTrackEnd = true)
            assertTrue(outcome is AudioQueueCursor.NextOutcome.PlayTrack)
            val idx = (outcome as AudioQueueCursor.NextOutcome.PlayTrack).index
            current = tracks[idx].fileId
            visited += current
        }

        assertEquals(setOf("id_1", "id_2", "id_3"), visited.toSet())
        assertEquals(AudioQueueCursor.NextOutcome.StopAtEnd, cursor.next(current, fromTrackEnd = true))
    }

    @Test
    fun `AudioQueueCursor shuffle with repeat all reshuffles without immediate repeat`() {
        val cursor = AudioQueueCursor(random = Random(7), wrapManualSkip = false)
        cursor.setQueue(tracks, startIndex = 0)
        cursor.setShuffle(enabled = true, currentFileId = "id_1")
        cursor.setRepeatMode(1)

        var current = "id_1"
        repeat(2) {
            val idx = (cursor.next(current, fromTrackEnd = true) as AudioQueueCursor.NextOutcome.PlayTrack).index
            current = tracks[idx].fileId
        }
        val lastOfFirstPass = current
        val wrapped = cursor.next(current, fromTrackEnd = true) as AudioQueueCursor.NextOutcome.PlayTrack
        assertNotEquals(lastOfFirstPass, tracks[wrapped.index].fileId)
    }

    @Test
    fun `AudioQueueCursor repeat one replays current on track end`() {
        val cursor = AudioQueueCursor(wrapManualSkip = false)
        cursor.setQueue(tracks, startIndex = 0)
        cursor.setRepeatMode(2)

        assertEquals(
            AudioQueueCursor.NextOutcome.ReplayCurrent,
            cursor.next("id_1", fromTrackEnd = true)
        )
    }

    @Test
    fun `SleepTimerController fades volume down and completes with volume restored`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val controller = SleepTimerController(fadeDurationMs = 60L, tickIntervalMs = 15L)
            val volumes = mutableListOf<Float>()
            var completed = false

            controller.start(
                minutes = 1,
                scope = scope,
                totalOverrideMs = 90L,
                onSetVolume = { synchronized(volumes) { volumes += it } },
                onComplete = { completed = true }
            )

            assertTrue(controller.remainingMs.value > 0L)
            val deadline = System.currentTimeMillis() + 2_000L
            while (!completed && System.currentTimeMillis() < deadline) {
                delay(10L)
            }

            assertTrue(completed)
            assertEquals(0L, controller.remainingMs.value)
            val snapshot = synchronized(volumes) { volumes.toList() }
            assertTrue("Expected volume fade steps below 1.0f, got $snapshot", snapshot.any { it < 1.0f })
            assertEquals(1.0f, snapshot.last(), 0.001f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `SleepTimerController cancel resets remaining time and restores volume`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val controller = SleepTimerController(fadeDurationMs = 500L, tickIntervalMs = 50L)
            var lastVol = 0.5f
            controller.start(
                minutes = 15,
                scope = scope,
                onSetVolume = { lastVol = it },
                onComplete = {}
            )
            assertTrue(controller.remainingMs.value > 0L)

            controller.cancel { lastVol = it }
            assertEquals(0L, controller.remainingMs.value)
            assertEquals(1.0f, lastVol, 0.001f)
            assertFalse(controller.remainingMs.value > 0L)
        } finally {
            scope.cancel()
        }
    }
}
