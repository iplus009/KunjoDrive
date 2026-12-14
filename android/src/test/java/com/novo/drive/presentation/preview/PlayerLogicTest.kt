package com.novo.drive.presentation.preview

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerLogicTest {

    @Test
    fun `computeSeekForwardTarget ignores C_TIME_UNSET and non-positive durations instead of seeking to zero`() {
        assertEquals(22_000L, computeSeekForwardTarget(12_000L, C.TIME_UNSET))
        assertEquals(15_000L, computeSeekForwardTarget(5_000L, 0L))
        assertEquals(18_000L, computeSeekForwardTarget(12_000L, 18_000L))
    }

    @Test
    fun `RapidTapSeekAccumulator accumulates consecutive taps within window and resets on direction change`() {
        val acc = RapidTapSeekAccumulator(windowMs = 900L, stepMs = 10_000L)

        val tap1 = acc.step(currentPositionMs = 10_000L, durationMs = 120_000L, isForward = true, nowMs = 1_000L)
        assertEquals(20_000L, tap1.targetMs)
        assertEquals(10, tap1.cumulativeSeconds)

        // ExoPlayer still reports 10_000L because seek hasn't settled; accumulator advances from 20_000L
        val tap2 = acc.step(currentPositionMs = 10_000L, durationMs = 120_000L, isForward = true, nowMs = 1_300L)
        assertEquals(30_000L, tap2.targetMs)
        assertEquals(20, tap2.cumulativeSeconds)

        // Reverse tap within window steps back from pending 30_000L and resets cumulative counter
        val tap3 = acc.step(currentPositionMs = 10_000L, durationMs = 120_000L, isForward = false, nowMs = 1_600L)
        assertEquals(20_000L, tap3.targetMs)
        assertEquals(10, tap3.cumulativeSeconds)

        // After window expires, uses fresh player position
        val late = acc.step(currentPositionMs = 50_000L, durationMs = 120_000L, isForward = true, nowMs = 3_000L)
        assertEquals(60_000L, late.targetMs)
        assertEquals(10, late.cumulativeSeconds)
    }

    @Test
    fun `normalizeSystemBrightness scales OEM ranges above 255 accurately`() {
        assertEquals(0.5f, normalizeSystemBrightness(512, maxBrightness = 1024), 0.01f)
        assertEquals(600f / 1023f, normalizeSystemBrightness(600), 0.001f)
        assertEquals(1500f / 2047f, normalizeSystemBrightness(1500), 0.001f)
        assertEquals(2048f / 4095f, normalizeSystemBrightness(2048), 0.001f)
        assertEquals(128f / 255f, normalizeSystemBrightness(128), 0.001f)
        assertEquals(0.01f, normalizeSystemBrightness(0), 0.0001f)
    }

    @Test
    fun `bufferedProgressFraction handles unset duration and clamps to unit range`() {
        assertEquals(0f, bufferedProgressFraction(5_000L, C.TIME_UNSET), 0.0001f)
        assertEquals(0f, bufferedProgressFraction(5_000L, 0L), 0.0001f)
        assertEquals(0.5f, bufferedProgressFraction(30_000L, 60_000L), 0.0001f)
        assertEquals(1f, bufferedProgressFraction(90_000L, 60_000L), 0.0001f)
    }
}
