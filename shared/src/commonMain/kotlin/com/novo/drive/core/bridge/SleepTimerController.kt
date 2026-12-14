package com.novo.drive.core.bridge

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Engine-scoped sleep timer with a smooth 10-second linear volume fade-out before pausing.
 * Lives inside MediaBridge implementations so countdown survives UI screen navigation.
 */
class SleepTimerController(
    private val fadeDurationMs: Long = DEFAULT_FADE_MS,
    private val tickIntervalMs: Long = DEFAULT_TICK_MS
) {
    private val _remainingMs = MutableStateFlow(0L)
    val remainingMs: StateFlow<Long> = _remainingMs.asStateFlow()

    private var timerJob: Job? = null

    fun start(
        minutes: Int,
        scope: CoroutineScope,
        totalOverrideMs: Long? = null,
        onSetVolume: (Float) -> Unit,
        onComplete: () -> Unit
    ) {
        timerJob?.cancel()
        timerJob = null
        if (minutes <= 0 && (totalOverrideMs == null || totalOverrideMs <= 0L)) {
            _remainingMs.value = 0L
            onSetVolume(1.0f)
            return
        }
        val totalMs = totalOverrideMs ?: (minutes.toLong() * 60_000L)
        val fadeMs = fadeDurationMs.coerceIn(0L, totalMs)
        _remainingMs.value = totalMs

        timerJob = scope.launch {
            var remaining = totalMs
            try {
                while (remaining > 0L) {
                    val step = minOf(tickIntervalMs, remaining)
                    delay(step)
                    remaining = (remaining - step).coerceAtLeast(0L)
                    _remainingMs.value = remaining
                    if (fadeMs > 0L && remaining <= fadeMs) {
                        val volume = (remaining.toFloat() / fadeMs.toFloat()).coerceIn(0f, 1f)
                        onSetVolume(volume)
                    }
                }
                _remainingMs.value = 0L
                onComplete()
            } catch (e: CancellationException) {
                throw e
            } finally {
                _remainingMs.value = 0L
                onSetVolume(1.0f)
            }
        }
    }

    fun cancel(onSetVolume: (Float) -> Unit) {
        timerJob?.cancel()
        timerJob = null
        _remainingMs.value = 0L
        onSetVolume(1.0f)
    }

    private companion object {
        const val DEFAULT_FADE_MS = 10_000L
        const val DEFAULT_TICK_MS = 500L
    }
}
