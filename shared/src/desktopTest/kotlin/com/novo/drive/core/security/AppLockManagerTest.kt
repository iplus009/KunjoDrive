package com.novo.drive.core.security

import com.novo.drive.domain.model.UserPreferences
import com.novo.drive.domain.repository.SettingsRepository
import com.novo.drive.testing.unused
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockManagerTest {

    private fun fakeSettings(
        appLockEnabled: Boolean = true,
        timeoutMinutes: Int = 5
    ): SettingsRepository {
        val state = MutableStateFlow(
            UserPreferences(
                appLockEnabled = appLockEnabled,
                autoLockTimeoutMinutes = timeoutMinutes
            )
        )
        return object : SettingsRepository by unused() {
            override val preferences: Flow<UserPreferences> = state
            override suspend fun update(transform: (UserPreferences) -> UserPreferences) {
                state.value = transform(state.value)
            }
        }
    }

    @Test
    fun `locks after deep sleep via wall clock even when monotonic clock is frozen`() = runBlocking {
        var mono = 1_000_000L
        var wall = 1_700_000_000_000L
        val manager = AppLockManager(fakeSettings(timeoutMinutes = 5)).apply {
            monoTimeMs = { mono }
            wallTimeMs = { wall }
        }

        manager.onAppStarted()
        assertTrue(manager.locked.value)
        manager.unlock()
        assertFalse(manager.locked.value)

        manager.onAppStopped()
        // Simulate CPU deep sleep: mono freezes, wall clock advances by 6 minutes.
        wall += 6 * 60_000L
        manager.onAppStarted()

        assertTrue(manager.locked.value)
    }

    @Test
    fun `locks via monotonic clock even if wall clock moves backward`() = runBlocking {
        var mono = 1_000_000L
        var wall = 1_700_000_000_000L
        val manager = AppLockManager(fakeSettings(timeoutMinutes = 5)).apply {
            monoTimeMs = { mono }
            wallTimeMs = { wall }
        }

        manager.onAppStarted()
        manager.unlock()
        manager.onAppStopped()

        mono += 6 * 60_000L
        wall -= 10 * 60_000L
        manager.onAppStarted()

        assertTrue(manager.locked.value)
    }

    @Test
    fun `starts fail-closed and respects timeout when app lock enabled mid-session`() = runBlocking {
        val state = MutableStateFlow(UserPreferences(appLockEnabled = false, autoLockTimeoutMinutes = 5))
        val repo = object : SettingsRepository by unused() {
            override val preferences: Flow<UserPreferences> = state
            override suspend fun update(transform: (UserPreferences) -> UserPreferences) {
                state.value = transform(state.value)
            }
        }
        var mono = 1_000_000L
        var wall = 1_700_000_000_000L
        val manager = AppLockManager(repo).apply {
            monoTimeMs = { mono }
            wallTimeMs = { wall }
        }

        // Fail-closed before initial preferences check
        assertTrue(manager.locked.value)
        manager.onAppStarted()
        assertFalse(manager.locked.value)

        // User enables App Lock mid-session and briefly backgrounds for 10 seconds (< 5 min)
        state.value = state.value.copy(appLockEnabled = true)
        manager.onAppStopped()
        mono += 10_000L
        wall += 10_000L
        manager.onAppStarted()
        assertFalse(manager.locked.value)

        // After 6 minutes (>= 5 min), it locks
        manager.onAppStopped()
        mono += 6 * 60_000L
        wall += 6 * 60_000L
        manager.onAppStarted()
        assertTrue(manager.locked.value)
    }
}
