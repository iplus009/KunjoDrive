package com.novo.drive.core.bridge

import kotlinx.coroutines.flow.StateFlow

/**
 * KunjoBridge: Central fault-isolated mediator connecting all subsystems.
 * Ensures zero tight-coupling: any failure in media, files or UI never halts cloud transfers.
 */
interface KunjoBridge {
    val transfer: TransferBridge
    val media: MediaBridge
    val security: SecurityBridge
    val storage: StorageBridge
}

interface TransferBridge {
    val activeUploadCount: StateFlow<Int>
    val activeDownloadCount: StateFlow<Int>
    val isNetworkAvailable: Boolean
    fun retryFailedTransfers()
    fun pauseAll()
    fun resumeAll()
}

interface MediaBridge {
    val currentAudio: StateFlow<AudioPlaybackState?>
    val isMiniPlayerVisible: StateFlow<Boolean>
    val audioBoostMultiplier: StateFlow<Float> // Up to 2.0x (200%)
    val audioSessionId: StateFlow<Int> // Hardware audio session ID for DSP/Equalizer
    val equalizerPreset: StateFlow<Int>
    val isShuffleEnabled: StateFlow<Boolean>
    val repeatMode: StateFlow<Int> // 0: off, 1: all, 2: one
    val playbackSpeed: StateFlow<Float>
    val queue: StateFlow<List<AudioTrackItem>>
    val sleepTimerRemainingMs: StateFlow<Long>

    fun playAudio(fileId: String, title: String, artist: String? = null, streamUri: String? = null)
    fun playQueue(items: List<AudioTrackItem>, startIndex: Int = 0)
    fun pauseAudio()
    fun resumeAudio()
    fun seekAudio(positionMs: Long)
    fun stopAudio()
    fun skipNext()
    fun skipPrevious()
    fun toggleShuffle()
    fun cycleRepeatMode()
    fun setAudioBoost(multiplier: Float)
    fun setPlaybackVolume(volume: Float) {}
    fun applyEqualizerPreset(presetIndex: Int) {}
    fun setPlaybackSpeed(speed: Float) {}
    fun setSleepTimer(minutes: Int) {}
    fun hideMiniPlayer()
}

data class AudioTrackItem(
    val fileId: String,
    val title: String,
    val artist: String? = null,
    val sizeBytes: Long = 0L,
    val mimeType: String? = null,
    val streamUri: String? = null
)

data class AudioPlaybackState(
    val fileId: String,
    val title: String,
    val artist: String?,
    val durationMs: Long,
    val currentPositionMs: Long,
    val isPlaying: Boolean,
    val streamUri: String? = null,
    val sizeBytes: Long = 0L,
    val album: String? = null,
    val artworkBytes: ByteArray? = null,
    val errorMessage: String? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioPlaybackState) return false
        return fileId == other.fileId &&
            title == other.title &&
            artist == other.artist &&
            durationMs == other.durationMs &&
            currentPositionMs == other.currentPositionMs &&
            isPlaying == other.isPlaying &&
            streamUri == other.streamUri &&
            sizeBytes == other.sizeBytes &&
            album == other.album &&
            artworkBytes.contentEquals(other.artworkBytes) &&
            errorMessage == other.errorMessage
    }

    override fun hashCode(): Int {
        var result = fileId.hashCode()
        result = 31 * result + title.hashCode()
        result = 31 * result + (artist?.hashCode() ?: 0)
        result = 31 * result + durationMs.hashCode()
        result = 31 * result + currentPositionMs.hashCode()
        result = 31 * result + isPlaying.hashCode()
        result = 31 * result + (streamUri?.hashCode() ?: 0)
        result = 31 * result + sizeBytes.hashCode()
        result = 31 * result + (album?.hashCode() ?: 0)
        result = 31 * result + (artworkBytes?.contentHashCode() ?: 0)
        result = 31 * result + (errorMessage?.hashCode() ?: 0)
        return result
    }
}

interface SecurityBridge {
    val isVaultLocked: StateFlow<Boolean>
    val isGhostVaultActive: StateFlow<Boolean>
    fun verifyVaultKey(key: String): Boolean
    fun isAppTampered(): Boolean
}

interface StorageBridge {
    val usedBytes: StateFlow<Long>
    val totalQuotaBytes: StateFlow<Long>
    fun refreshStorageUsage()
}

