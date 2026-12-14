package com.novo.drive.core.security

import com.novo.drive.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** Owns only the locked state; biometric verification happens in the UI layer. */
class AppLockManager(
    private val settingsRepository: SettingsRepository
) {
    internal var monoTimeMs: () -> Long = { System.nanoTime() / 1_000_000L }
    internal var wallTimeMs: () -> Long = { System.currentTimeMillis() }

    // Start fail-closed until onAppStarted() verifies whether app lock is disabled.
    private val _locked = MutableStateFlow(true)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    private var backgroundedAtMonoMs: Long? = null
    private var backgroundedAtWallMs: Long? = null
    private var initialized = false

    suspend fun onAppStarted() {
        val prefs = settingsRepository.preferences.first()
        if (!prefs.appLockEnabled) {
            initialized = true
            _locked.value = false
            backgroundedAtMonoMs = null
            backgroundedAtWallMs = null
            return
        }
        if (!initialized) {
            initialized = true
            _locked.value = true
            return
        }
        val monoElapsed = backgroundedAtMonoMs?.let { (monoTimeMs() - it).coerceAtLeast(0L) }
        val wallElapsed = backgroundedAtWallMs?.let { (wallTimeMs() - it).coerceAtLeast(0L) }
        val elapsedMs = when {
            monoElapsed != null && wallElapsed != null -> maxOf(monoElapsed, wallElapsed)
            monoElapsed != null -> monoElapsed
            wallElapsed != null -> wallElapsed
            else -> null
        }
        val elapsedMinutes = elapsedMs?.div(60_000L)
        if (elapsedMinutes != null && elapsedMinutes >= prefs.autoLockTimeoutMinutes) {
            _locked.value = true
        }
    }

    fun onAppStopped() {
        backgroundedAtMonoMs = monoTimeMs()
        backgroundedAtWallMs = wallTimeMs()
    }

    fun unlock() {
        _locked.value = false
        backgroundedAtMonoMs = null
        backgroundedAtWallMs = null
    }

    fun lockNow() {
        _locked.value = true
    }
}
