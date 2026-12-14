package com.novo.drive.core.security

import com.novo.drive.core.crypto.PassphraseKdf
import com.novo.drive.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Base64
import kotlin.math.max

sealed interface PinVerificationResult {
    data object Success : PinVerificationResult
    data object DecoySuccess : PinVerificationResult
    data class Incorrect(val remainingAttempts: Int) : PinVerificationResult
    data class LockedOut(val remainingSeconds: Int) : PinVerificationResult
}

class VaultSecurityManager(
    private val settingsRepository: SettingsRepository,
    private val passphraseKdf: PassphraseKdf = PassphraseKdf()
) {
    internal var monoTimeMs: () -> Long = { System.nanoTime() / 1_000_000L }
    internal var wallTimeMs: () -> Long = { System.currentTimeMillis() }

    @Volatile
    private var lockoutUntilMonoMs: Long? = null
    private val pinMutex = Mutex()

    private fun remainingLockoutMs(vaultLockoutUntilMs: Long): Long {
        val monoRemaining = lockoutUntilMonoMs?.let { (it - monoTimeMs()).coerceAtLeast(0L) } ?: 0L
        val wallRemaining = if (vaultLockoutUntilMs > 0L) {
            (vaultLockoutUntilMs - wallTimeMs()).coerceAtLeast(0L)
        } else {
            0L
        }
        return maxOf(monoRemaining, wallRemaining)
    }

    suspend fun isPinConfigured(): Boolean {
        val prefs = settingsRepository.preferences.first()
        return prefs.vaultPinHash.isNotBlank() && prefs.vaultPinSalt.isNotBlank()
    }

    suspend fun isDecoyPinConfigured(): Boolean {
        val prefs = settingsRepository.preferences.first()
        return prefs.decoyVaultPinHash.isNotBlank() &&
            (prefs.decoyVaultPinSalt.isNotBlank() || prefs.vaultPinSalt.isNotBlank())
    }

    suspend fun isLockedOut(): Boolean {
        val prefs = settingsRepository.preferences.first()
        return remainingLockoutMs(prefs.vaultLockoutUntilMs) > 0L
    }

    suspend fun remainingLockoutSeconds(): Int {
        val prefs = settingsRepository.preferences.first()
        val diff = remainingLockoutMs(prefs.vaultLockoutUntilMs)
        return if (diff > 0L) (diff / 1000L).toInt() + 1 else 0
    }

    suspend fun setupPin(pin: String): Boolean = pinMutex.withLock {
        if (pin.length != 4 || !pin.all { it.isDigit() }) return@withLock false
        val prefs = settingsRepository.preferences.first()
        if (prefs.decoyVaultPinHash.isNotBlank() && prefs.decoyVaultPinSalt.isNotBlank()) {
            val decoySalt = runCatching { Base64.getDecoder().decode(prefs.decoyVaultPinSalt) }.getOrNull()
            val decoyExpected = runCatching { Base64.getDecoder().decode(prefs.decoyVaultPinHash) }.getOrNull()
            if (decoySalt != null && decoyExpected != null) {
                val candidate = passphraseKdf.deriveKey(pin.toCharArray(), decoySalt)
                val collides = try {
                    NativeSecurityBridge.constantTimeEquals(candidate, decoyExpected)
                } finally {
                    NativeSecurityBridge.wipeByteArray(candidate)
                }
                if (collides) return@withLock false
            }
        }
        val salt = passphraseKdf.newSalt()
        val hash = passphraseKdf.deriveKey(pin.toCharArray(), salt)
        val saltBase64 = Base64.getEncoder().encodeToString(salt)
        val hashBase64 = try {
            Base64.getEncoder().encodeToString(hash)
        } finally {
            NativeSecurityBridge.wipeByteArray(hash)
        }

        lockoutUntilMonoMs = null
        settingsRepository.update {
            it.copy(
                vaultPinSalt = saltBase64,
                vaultPinHash = hashBase64,
                // A decoy PIN with its own salt survives a master-PIN change; a legacy decoy
                // (no dedicated salt) was derived from the old vault salt and is dropped.
                decoyVaultPinHash = if (it.decoyVaultPinSalt.isBlank()) "" else it.decoyVaultPinHash,
                decoyVaultPinSalt = if (it.decoyVaultPinSalt.isBlank()) "" else it.decoyVaultPinSalt,
                vaultFailedAttempts = 0,
                vaultLockoutUntilMs = 0L
            )
        }
        true
    }

    suspend fun setupDecoyPin(decoyPin: String): Boolean = pinMutex.withLock {
        if (decoyPin.length != 4 || !decoyPin.all { it.isDigit() }) return@withLock false
        val prefs = settingsRepository.preferences.first()
        if (prefs.vaultPinSalt.isBlank() || prefs.vaultPinHash.isBlank()) return@withLock false
        val salt = runCatching { Base64.getDecoder().decode(prefs.vaultPinSalt) }.getOrNull()
            ?: return@withLock false
        val masterHash = runCatching { Base64.getDecoder().decode(prefs.vaultPinHash) }.getOrNull()
            ?: return@withLock false
        val decoyHash = passphraseKdf.deriveKey(decoyPin.toCharArray(), salt)
        // Decoy PIN must never collide with Master PIN
        val collides = try {
            NativeSecurityBridge.constantTimeEquals(decoyHash, masterHash)
        } finally {
            NativeSecurityBridge.wipeByteArray(decoyHash)
        }
        if (collides) return@withLock false
        // A dedicated salt lets the decoy PIN survive master-PIN changes instead of dying with
        // the vault salt it used to share.
        val decoySalt = passphraseKdf.newSalt()
        val decoyHashWithOwnSalt = passphraseKdf.deriveKey(decoyPin.toCharArray(), decoySalt)
        val decoyBase64 = try {
            Base64.getEncoder().encodeToString(decoyHashWithOwnSalt)
        } finally {
            NativeSecurityBridge.wipeByteArray(decoyHashWithOwnSalt)
        }
        val decoySaltBase64 = Base64.getEncoder().encodeToString(decoySalt)
        settingsRepository.update {
            it.copy(
                decoyVaultPinHash = decoyBase64,
                decoyVaultPinSalt = decoySaltBase64
            )
        }
        true
    }

    suspend fun clearDecoyPin() = pinMutex.withLock {
        settingsRepository.update { it.copy(decoyVaultPinHash = "", decoyVaultPinSalt = "") }
    }

    suspend fun verifyPin(pin: String): PinVerificationResult = pinMutex.withLock {
        if (pin.length != 4) return@withLock PinVerificationResult.Incorrect(0)
        val prefs = settingsRepository.preferences.first()
        val now = wallTimeMs()
        val remainingLockout = remainingLockoutMs(prefs.vaultLockoutUntilMs)
        if (remainingLockout > 0L) {
            val remainingSec = (remainingLockout / 1000L).toInt() + 1
            return@withLock PinVerificationResult.LockedOut(remainingSec)
        }

        if (prefs.vaultPinSalt.isBlank() || prefs.vaultPinHash.isBlank()) {
            return@withLock PinVerificationResult.Incorrect(0)
        }

        val salt = runCatching { Base64.getDecoder().decode(prefs.vaultPinSalt) }.getOrNull()
            ?: return@withLock PinVerificationResult.Incorrect(0)
        val expectedHash = runCatching { Base64.getDecoder().decode(prefs.vaultPinHash) }.getOrNull()
            ?: return@withLock PinVerificationResult.Incorrect(0)

        val computedHash = passphraseKdf.deriveKey(pin.toCharArray(), salt)
        val matchesMaster = try {
            NativeSecurityBridge.constantTimeEquals(computedHash, expectedHash)
        } finally {
            NativeSecurityBridge.wipeByteArray(computedHash)
        }

        if (matchesMaster) {
            lockoutUntilMonoMs = null
            settingsRepository.update {
                it.copy(vaultFailedAttempts = 0, vaultLockoutUntilMs = 0L)
            }
            return@withLock PinVerificationResult.Success
        }

        if (prefs.decoyVaultPinHash.isNotBlank()) {
            val decoySalt = if (prefs.decoyVaultPinSalt.isNotBlank()) {
                runCatching { Base64.getDecoder().decode(prefs.decoyVaultPinSalt) }.getOrNull()
            } else {
                salt // legacy installs derived the decoy hash with the vault salt
            }
            val decoyHash = runCatching { Base64.getDecoder().decode(prefs.decoyVaultPinHash) }.getOrNull()
            val decoyComputed = decoySalt?.let { passphraseKdf.deriveKey(pin.toCharArray(), it) }
            val matchesDecoy = try {
                decoyHash != null && decoyComputed != null &&
                    NativeSecurityBridge.constantTimeEquals(decoyComputed, decoyHash)
            } finally {
                if (decoyComputed != null) NativeSecurityBridge.wipeByteArray(decoyComputed)
            }
            if (matchesDecoy) {
                lockoutUntilMonoMs = null
                settingsRepository.update {
                    it.copy(vaultFailedAttempts = 0, vaultLockoutUntilMs = 0L)
                }
                return@withLock PinVerificationResult.DecoySuccess
            }
        }

        val newFailed = prefs.vaultFailedAttempts + 1
        val lockout = if (newFailed >= MAX_ATTEMPTS) now + LOCKOUT_DURATION_MS else 0L
        if (lockout > 0L) {
            lockoutUntilMonoMs = monoTimeMs() + LOCKOUT_DURATION_MS
        }
        settingsRepository.update {
            it.copy(
                vaultFailedAttempts = newFailed,
                vaultLockoutUntilMs = lockout
            )
        }
        if (lockout > 0L) {
            PinVerificationResult.LockedOut((LOCKOUT_DURATION_MS / 1000).toInt())
        } else {
            PinVerificationResult.Incorrect(max(0, MAX_ATTEMPTS - newFailed))
        }
    }

    suspend fun changePin(currentPin: String, newPin: String): Boolean {
        if (verifyPin(currentPin) !is PinVerificationResult.Success) return false
        return setupPin(newPin)
    }

    suspend fun resetLockout() = pinMutex.withLock {
        lockoutUntilMonoMs = null
        settingsRepository.update {
            it.copy(vaultFailedAttempts = 0, vaultLockoutUntilMs = 0L)
        }
    }

    companion object {
        const val MAX_ATTEMPTS = 5
        const val LOCKOUT_DURATION_MS = 30_000L
    }
}
