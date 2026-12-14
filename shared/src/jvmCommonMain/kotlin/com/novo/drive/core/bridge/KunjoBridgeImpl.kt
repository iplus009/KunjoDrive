package com.novo.drive.core.bridge

import com.novo.drive.core.security.NativeSecurityBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class KunjoBridgeImpl(
    customMediaBridge: MediaBridge? = null,
    customSecurityBridge: SecurityBridge? = null,
    customTransferBridge: TransferBridge? = null,
    customStorageBridge: StorageBridge? = null
) : KunjoBridge {

    override val transfer: TransferBridge = customTransferBridge ?: DefaultTransferBridge()
    override val media: MediaBridge = customMediaBridge ?: DefaultMediaBridge()
    override val security: SecurityBridge = customSecurityBridge ?: DefaultSecurityBridge()
    override val storage: StorageBridge = customStorageBridge ?: DefaultStorageBridge()

    private class DefaultTransferBridge : TransferBridge {
        private val _uploads = MutableStateFlow(0)
        override val activeUploadCount: StateFlow<Int> = _uploads.asStateFlow()

        private val _downloads = MutableStateFlow(0)
        override val activeDownloadCount: StateFlow<Int> = _downloads.asStateFlow()

        override val isNetworkAvailable: Boolean = true
        override fun retryFailedTransfers() = Unit
        override fun pauseAll() = Unit
        override fun resumeAll() = Unit
    }

    private class DefaultMediaBridge : MediaBridge {
        private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val queueCursor = AudioQueueCursor(wrapManualSkip = true)
        private val sleepTimer = SleepTimerController()

        private val _current = MutableStateFlow<AudioPlaybackState?>(null)
        override val currentAudio: StateFlow<AudioPlaybackState?> = _current.asStateFlow()

        private val _miniVisible = MutableStateFlow(false)
        override val isMiniPlayerVisible: StateFlow<Boolean> = _miniVisible.asStateFlow()

        private val _boost = MutableStateFlow(1.0f)
        override val audioBoostMultiplier: StateFlow<Float> = _boost.asStateFlow()

        private val _audioSessionId = MutableStateFlow(0)
        override val audioSessionId: StateFlow<Int> = _audioSessionId.asStateFlow()

        private val _equalizerPreset = MutableStateFlow(0)
        override val equalizerPreset: StateFlow<Int> = _equalizerPreset.asStateFlow()

        private val _shuffle = MutableStateFlow(false)
        override val isShuffleEnabled: StateFlow<Boolean> = _shuffle.asStateFlow()

        private val _repeat = MutableStateFlow(0)
        override val repeatMode: StateFlow<Int> = _repeat.asStateFlow()

        private val _speed = MutableStateFlow(1.0f)
        override val playbackSpeed: StateFlow<Float> = _speed.asStateFlow()

        private val _queue = MutableStateFlow<List<AudioTrackItem>>(emptyList())
        override val queue: StateFlow<List<AudioTrackItem>> = _queue.asStateFlow()

        override val sleepTimerRemainingMs: StateFlow<Long> = sleepTimer.remainingMs

        private var playbackVolume: Float = 1.0f

        override fun playAudio(fileId: String, title: String, artist: String?, streamUri: String?) {
            val queued = _queue.value.firstOrNull { it.fileId == fileId }
            _current.value = AudioPlaybackState(
                fileId = fileId,
                title = title,
                artist = artist ?: queued?.artist,
                durationMs = 0L,
                currentPositionMs = 0L,
                isPlaying = true,
                streamUri = streamUri ?: queued?.streamUri,
                sizeBytes = queued?.sizeBytes ?: 0L
            )
            _miniVisible.value = true
        }

        override fun playQueue(items: List<AudioTrackItem>, startIndex: Int) {
            _queue.value = items
            queueCursor.setQueue(items, startIndex)
            val track = items.getOrNull(startIndex) ?: return
            playTrack(track)
        }

        private fun playTrack(track: AudioTrackItem) {
            _current.value = AudioPlaybackState(
                fileId = track.fileId,
                title = track.title,
                artist = track.artist,
                durationMs = 0L,
                currentPositionMs = 0L,
                isPlaying = true,
                streamUri = track.streamUri,
                sizeBytes = track.sizeBytes
            )
            _miniVisible.value = true
        }

        override fun pauseAudio() {
            _current.value = _current.value?.copy(isPlaying = false)
        }

        override fun resumeAudio() {
            _current.value = _current.value?.copy(isPlaying = true)
        }

        override fun seekAudio(positionMs: Long) {
            _current.value = _current.value?.copy(currentPositionMs = positionMs.coerceAtLeast(0L))
        }

        override fun stopAudio() {
            sleepTimer.cancel { playbackVolume = it }
            _current.value = null
            _miniVisible.value = false
        }

        override fun skipNext() {
            val q = _queue.value
            val cur = _current.value ?: return
            when (val outcome = queueCursor.next(cur.fileId, fromTrackEnd = false)) {
                is AudioQueueCursor.NextOutcome.PlayTrack -> {
                    q.getOrNull(outcome.index)?.let { playTrack(it) }
                }
                AudioQueueCursor.NextOutcome.ReplayCurrent -> seekAudio(0L)
                AudioQueueCursor.NextOutcome.StopAtEnd -> {
                    _current.value = cur.copy(isPlaying = false, currentPositionMs = 0L)
                }
                null -> Unit
            }
        }

        override fun skipPrevious() {
            val q = _queue.value
            val cur = _current.value ?: return
            val prevIdx = queueCursor.previousIndex(cur.fileId) ?: return
            q.getOrNull(prevIdx)?.let { playTrack(it) }
        }

        override fun toggleShuffle() {
            val next = !_shuffle.value
            _shuffle.value = next
            queueCursor.setShuffle(next, _current.value?.fileId)
        }

        override fun cycleRepeatMode() {
            val next = (_repeat.value + 1) % 3
            _repeat.value = next
            queueCursor.setRepeatMode(next)
        }

        override fun setAudioBoost(multiplier: Float) {
            _boost.value = multiplier.coerceIn(1.0f, 2.0f)
        }

        override fun setPlaybackVolume(volume: Float) {
            playbackVolume = volume.coerceIn(0f, 1f)
        }

        override fun applyEqualizerPreset(presetIndex: Int) {
            _equalizerPreset.value = presetIndex.coerceAtLeast(0)
        }

        override fun setPlaybackSpeed(speed: Float) {
            _speed.value = speed.coerceIn(0.25f, 3.0f)
        }

        override fun setSleepTimer(minutes: Int) {
            sleepTimer.start(
                minutes = minutes,
                scope = engineScope,
                onSetVolume = { setPlaybackVolume(it) },
                onComplete = { pauseAudio() }
            )
        }

        override fun hideMiniPlayer() {
            _miniVisible.value = false
        }
    }

    private class DefaultSecurityBridge : SecurityBridge {
        private val _locked = MutableStateFlow(true)
        override val isVaultLocked: StateFlow<Boolean> = _locked.asStateFlow()

        private val _ghostActive = MutableStateFlow(false)
        override val isGhostVaultActive: StateFlow<Boolean> = _ghostActive.asStateFlow()

        // Fail closed when no real SecurityBridge delegate is bound
        override fun verifyVaultKey(key: String): Boolean = false
        override fun isAppTampered(): Boolean = !NativeSecurityBridge.isRuntimeIntegrityValid()
    }

    private class DefaultStorageBridge : StorageBridge {
        private val _used = MutableStateFlow(0L)
        override val usedBytes: StateFlow<Long> = _used.asStateFlow()

        private val _quota = MutableStateFlow(0L)
        override val totalQuotaBytes: StateFlow<Long> = _quota.asStateFlow()

        override fun refreshStorageUsage() = Unit
    }
}

