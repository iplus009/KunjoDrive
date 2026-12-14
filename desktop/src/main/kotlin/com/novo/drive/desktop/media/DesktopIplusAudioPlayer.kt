package com.novo.drive.desktop.media

import com.novo.drive.core.bridge.AudioPlaybackState
import com.novo.drive.core.bridge.AudioQueueCursor
import com.novo.drive.core.bridge.AudioTrackItem
import com.novo.drive.core.bridge.MediaBridge
import com.novo.drive.core.bridge.SleepTimerController
import com.novo.drive.core.common.SafeLog
import com.novo.drive.core.common.bi
import com.novo.drive.core.crypto.CryptoKeys
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.dispatchers.DispatcherProvider
import com.novo.drive.core.media.BufferedMediaByteSource
import com.novo.drive.core.media.MediaPart
import com.novo.drive.core.media.PartedMediaByteSource
import com.novo.drive.core.media.TelegramMediaByteSource
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.data.local.dao.FilePartDao
import com.novo.drive.desktop.media.player.VlcPlayback
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.domain.repository.FileRepository
import com.novo.drive.domain.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.co.caprica.vlcj.media.Meta
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import java.io.File
import java.net.URI
import kotlin.math.roundToInt

/**
 * Desktop MediaBridge powered by VLCJ and [MediaStreamServer].
 * All VLC player calls and MediaStreamServer releases run off the Compose UI thread.
 */
class DesktopIplusAudioPlayer(
    private val fileRepository: FileRepository,
    private val filePartDao: FilePartDao,
    private val telegramClient: TelegramClient,
    private val streamCrypto: StreamCrypto,
    private val wrappedKeyRepository: WrappedKeyRepository,
    private val mediaStreamServer: MediaStreamServer,
    private val settingsRepository: SettingsRepository,
    private val dispatchers: DispatcherProvider
) : MediaBridge {

    internal interface Backend {
        fun setListener(listener: Listener)
        fun play(mrl: String)
        fun pause()
        fun resume()
        fun stop()
        fun seekTo(positionMs: Long)
        fun setVolumePercent(percent: Int)
        fun setRate(rate: Float)
        fun release()

        interface Listener {
            fun onPlaying(title: String?, artist: String?, album: String?, artworkUrl: String?)
            fun onPaused()
            fun onTimeChanged(timeMs: Long)
            fun onDurationChanged(durationMs: Long)
            fun onFinished()
            fun onError()
        }
    }

    private val playerScope = CoroutineScope(SupervisorJob() + dispatchers.main)
    private val queueCursor = AudioQueueCursor(wrapManualSkip = false)
    private val sleepTimer = SleepTimerController()

    private val _currentAudio = MutableStateFlow<AudioPlaybackState?>(null)
    override val currentAudio: StateFlow<AudioPlaybackState?> = _currentAudio.asStateFlow()

    private val _isMiniPlayerVisible = MutableStateFlow(false)
    override val isMiniPlayerVisible: StateFlow<Boolean> = _isMiniPlayerVisible.asStateFlow()

    private val _audioBoostMultiplier = MutableStateFlow(1.0f)
    override val audioBoostMultiplier: StateFlow<Float> = _audioBoostMultiplier.asStateFlow()

    private val _audioSessionId = MutableStateFlow(0)
    override val audioSessionId: StateFlow<Int> = _audioSessionId.asStateFlow()

    private val _equalizerPreset = MutableStateFlow(0)
    override val equalizerPreset: StateFlow<Int> = _equalizerPreset.asStateFlow()

    private val _isShuffleEnabled = MutableStateFlow(false)
    override val isShuffleEnabled: StateFlow<Boolean> = _isShuffleEnabled.asStateFlow()

    private val _repeatMode = MutableStateFlow(0)
    override val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()

    private val _playbackSpeed = MutableStateFlow(1.0f)
    override val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()

    private val _queue = MutableStateFlow<List<AudioTrackItem>>(emptyList())
    override val queue: StateFlow<List<AudioTrackItem>> = _queue.asStateFlow()

    override val sleepTimerRemainingMs: StateFlow<Long> = sleepTimer.remainingMs

    private var backend: Backend? = null
    private var activeStreamUrl: String? = null
    private var activeMrl: String? = null
    private var playJob: Job? = null
    private var persistBoostJob: Job? = null
    private var userVolume: Float = 1.0f
    private var fadeVolumeMultiplier: Float = 1.0f
    private var trackEnded: Boolean = false

    @Volatile
    private var settingsHydrated = false

    internal var backendFactoryOverride: (() -> Backend?)? = null

    init {
        playerScope.launch(dispatchers.io) {
            runCatching {
                settingsRepository.preferences.collect { prefs ->
                    if (!settingsHydrated) {
                        settingsHydrated = true
                        withContext(dispatchers.main) {
                            _equalizerPreset.value = prefs.audioEqualizerPreset.coerceAtLeast(0)
                            _audioBoostMultiplier.value = prefs.audioBoostMultiplier.coerceIn(1.0f, 2.0f)
                            _playbackSpeed.value = prefs.audioPlaybackSpeed.coerceIn(0.25f, 3.0f)
                            backend?.let { activeBackend ->
                                val speed = _playbackSpeed.value
                                val vol = effectiveVolumePercent()
                                playerScope.launch(dispatchers.io) {
                                    runCatching {
                                        activeBackend.setRate(speed)
                                        activeBackend.setVolumePercent(vol)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun effectiveVolumePercent(): Int =
        (userVolume * fadeVolumeMultiplier * _audioBoostMultiplier.value * 100f)
            .roundToInt()
            .coerceIn(0, 200)

    private fun ensureBackend(): Backend? {
        backend?.let { return it }
        val created = backendFactoryOverride?.invoke() ?: createVlcBackend() ?: return null
        created.setListener(object : Backend.Listener {
            override fun onPlaying(title: String?, artist: String?, album: String?, artworkUrl: String?) {
                playerScope.launch(dispatchers.main) {
                    trackEnded = false
                    val current = _currentAudio.value ?: return@launch
                    val artBytes = if (current.artworkBytes == null && !artworkUrl.isNullOrBlank()) {
                        withContext(dispatchers.io) { loadLocalArtworkBytes(artworkUrl) }
                    } else {
                        null
                    }
                    _currentAudio.value = _currentAudio.value?.copy(
                        title = title?.takeIf { it.isNotBlank() } ?: current.title,
                        artist = artist?.takeIf { it.isNotBlank() } ?: current.artist,
                        album = album?.takeIf { it.isNotBlank() } ?: current.album,
                        artworkBytes = artBytes ?: current.artworkBytes,
                        isPlaying = true,
                        errorMessage = null
                    )
                }
            }

            override fun onPaused() {
                playerScope.launch(dispatchers.main) {
                    _currentAudio.value = _currentAudio.value?.copy(isPlaying = false)
                }
            }

            override fun onTimeChanged(timeMs: Long) {
                playerScope.launch(dispatchers.main) {
                    _currentAudio.value = _currentAudio.value?.copy(
                        currentPositionMs = timeMs.coerceAtLeast(0L)
                    )
                }
            }

            override fun onDurationChanged(durationMs: Long) {
                if (durationMs <= 0L) return
                playerScope.launch(dispatchers.main) {
                    _currentAudio.value = _currentAudio.value?.copy(durationMs = durationMs)
                }
            }

            override fun onFinished() {
                playerScope.launch(dispatchers.main) {
                    trackEnded = true
                    advanceQueue(fromTrackEnd = true)
                }
            }

            override fun onError() {
                playerScope.launch(dispatchers.main) {
                    trackEnded = false
                    _currentAudio.value = _currentAudio.value?.copy(
                        isPlaying = false,
                        errorMessage = bi("Unable to play audio track", "অডিও ট্র্যাকটি চালানো যায়নি")
                    )
                }
            }
        })
        backend = created
        return created
    }

    private fun createVlcBackend(): Backend? {
        val factory = VlcPlayback.factory ?: return null
        val player = runCatching { factory.mediaPlayers().newMediaPlayer() }.getOrNull() ?: return null
        return VlcAudioBackend(player)
    }

    override fun playAudio(fileId: String, title: String, artist: String?, streamUri: String?) {
        val queued = _queue.value.firstOrNull { it.fileId == fileId }
        playAudioInternal(
            fileId = fileId,
            title = title,
            artist = artist ?: queued?.artist,
            streamUri = streamUri ?: queued?.streamUri,
            fallbackSizeBytes = queued?.sizeBytes ?: 0L
        )
    }

    override fun playQueue(items: List<AudioTrackItem>, startIndex: Int) {
        _queue.value = items
        queueCursor.setQueue(items, startIndex)
        val track = items.getOrNull(startIndex) ?: return
        playAudioInternal(
            fileId = track.fileId,
            title = track.title,
            artist = track.artist,
            streamUri = track.streamUri,
            fallbackSizeBytes = track.sizeBytes
        )
    }

    private fun playAudioInternal(
        fileId: String,
        title: String,
        artist: String?,
        streamUri: String?,
        fallbackSizeBytes: Long
    ) {
        playJob?.cancel()
        playJob = playerScope.launch {
            _isMiniPlayerVisible.value = true
            trackEnded = false
            _currentAudio.value = AudioPlaybackState(
                fileId = fileId,
                title = title,
                artist = artist,
                durationMs = 0L,
                currentPositionMs = 0L,
                isPlaying = true,
                streamUri = streamUri,
                sizeBytes = fallbackSizeBytes,
                errorMessage = null
            )
            val file = withContext(dispatchers.io) {
                fileRepository.getFile(fileId)
            }
            playTrackInternal(fileId, title, artist, file, streamUri, fallbackSizeBytes)
        }
    }

    private suspend fun playTrackInternal(
        fileId: String,
        title: String,
        artist: String?,
        file: DriveFile?,
        fallbackStreamUri: String?,
        fallbackSizeBytes: Long
    ) {
        val prefs = withContext(dispatchers.io) { settingsRepository.preferences.first() }
        if (!settingsHydrated) {
            settingsHydrated = true
            _equalizerPreset.value = prefs.audioEqualizerPreset.coerceAtLeast(0)
            _audioBoostMultiplier.value = prefs.audioBoostMultiplier.coerceIn(1.0f, 2.0f)
            _playbackSpeed.value = prefs.audioPlaybackSpeed.coerceIn(0.25f, 3.0f)
        }

        val localPath = file?.localPath
        val hasLocalFile = localPath != null && File(localPath).exists()
        val sizeBytes = file?.sizeBytes?.takeIf { it > 0L }
            ?: fallbackSizeBytes.takeIf { it > 0L }
            ?: resolveUriFileSize(fallbackStreamUri)

        if (!hasLocalFile && prefs.kunjoAccountType.equals("SUB", ignoreCase = true) && prefs.kunjoMaxStreamSizeMb > 0) {
            val limitBytes = prefs.kunjoMaxStreamSizeMb.toLong() * 1024L * 1024L
            if (sizeBytes > limitBytes) {
                backend?.let { active ->
                    withContext(dispatchers.io) { runCatching { active.pause() } }
                }
                _currentAudio.value = _currentAudio.value?.copy(
                    isPlaying = false,
                    errorMessage = bi(
                        "Stream blocked by sub-account ${prefs.kunjoMaxStreamSizeMb} MB limit",
                        "সাব-অ্যাকাউন্টের ${prefs.kunjoMaxStreamSizeMb} MB সীমার কারণে স্ট্রিম বন্ধ করা হয়েছে"
                    )
                )
                return
            }
        }

        val resolved = withContext(dispatchers.io) {
            val prevUrl = activeStreamUrl
            activeStreamUrl = null
            if (prevUrl != null) {
                runCatching { mediaStreamServer.release(prevUrl) }
            }

            val remoteFileId = file?.remoteFileId
            when {
                hasLocalFile && localPath != null -> {
                    localPath to null
                }
                file?.hasRemoteCopy == true && remoteFileId != null -> {
                    val parts = filePartDao.partsOf(file.id)
                    val mediaParts = parts.mapNotNull { p ->
                        p.remoteFileId?.let { MediaPart(it, p.plainOffset, p.plainSize) }
                    }
                    val url = mediaStreamServer.serve(file.name, file.mimeType) {
                        val rawSource = when {
                            mediaParts.isNotEmpty() && mediaParts.size == parts.size -> {
                                PartedMediaByteSource(
                                    telegramClient = telegramClient,
                                    streamCrypto = streamCrypto,
                                    parts = mediaParts,
                                    encrypted = file.isEncrypted,
                                    contentKey = if (file.isEncrypted) wrappedKeyRepository.get(CryptoKeys.CONTENT) else null
                                )
                            }
                            file.isEncrypted -> {
                                PartedMediaByteSource(
                                    telegramClient = telegramClient,
                                    streamCrypto = streamCrypto,
                                    parts = listOf(MediaPart(remoteFileId, 0L, file.sizeBytes)),
                                    encrypted = true,
                                    contentKey = wrappedKeyRepository.get(CryptoKeys.CONTENT)
                                )
                            }
                            else -> TelegramMediaByteSource(telegramClient, remoteFileId)
                        }
                        BufferedMediaByteSource(rawSource)
                    }
                    url to url
                }
                fallbackStreamUri != null -> {
                    val mrl = if (fallbackStreamUri.startsWith("file:")) {
                        runCatching { File(URI(fallbackStreamUri)).absolutePath }.getOrDefault(fallbackStreamUri)
                    } else {
                        fallbackStreamUri
                    }
                    mrl to null
                }
                else -> null
            }
        }

        if (!currentCoroutineContext().isActive) return

        if (resolved == null) {
            _currentAudio.value = _currentAudio.value?.copy(
                isPlaying = false,
                errorMessage = bi("No playable audio source found", "কোনো প্লেযোগ্য অডিও পাওয়া যায়নি")
            )
            return
        }

        val (mrl, servedUrl) = resolved
        activeStreamUrl = servedUrl
        activeMrl = mrl

        val activeBackend = withContext(dispatchers.io) { ensureBackend() }
        if (activeBackend == null) {
            servedUrl?.let { url ->
                withContext(dispatchers.io) { runCatching { mediaStreamServer.release(url) } }
                activeStreamUrl = null
            }
            _currentAudio.value = _currentAudio.value?.copy(
                isPlaying = false,
                errorMessage = bi("Desktop audio engine (libVLC) is unavailable", "ডেস্কটপ অডিও ইঞ্জিন (libVLC) পাওয়া যায়নি")
            )
            return
        }

        _currentAudio.value = AudioPlaybackState(
            fileId = fileId,
            title = title,
            artist = artist,
            durationMs = file?.durationMs?.takeIf { it > 0L } ?: 0L,
            currentPositionMs = 0L,
            isPlaying = true,
            streamUri = fallbackStreamUri,
            sizeBytes = sizeBytes,
            errorMessage = null
        )

        val volPercent = effectiveVolumePercent()
        val rate = _playbackSpeed.value
        try {
            withContext(dispatchers.io) {
                activeBackend.play(mrl)
                activeBackend.setVolumePercent(volPercent)
                activeBackend.setRate(rate)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            SafeLog.e(TAG, "Desktop audio playback error: ${e.message}", e)
            _currentAudio.value = _currentAudio.value?.copy(
                isPlaying = false,
                errorMessage = e.localizedMessage ?: e.message
                    ?: bi("Unable to play audio track", "অডিও ট্র্যাকটি চালানো যায়নি")
            )
        }
    }

    override fun pauseAudio() {
        playJob?.cancel()
        playJob = null
        _currentAudio.value = _currentAudio.value?.copy(isPlaying = false)
        val activeBackend = backend ?: return
        playerScope.launch(dispatchers.io) {
            runCatching { activeBackend.pause() }
        }
    }

    override fun resumeAudio() {
        val activeBackend = backend ?: return
        val wasEnded = trackEnded
        trackEnded = false
        val mrl = activeMrl
        val vol = effectiveVolumePercent()
        val rate = _playbackSpeed.value
        _currentAudio.value = _currentAudio.value?.copy(
            isPlaying = true,
            currentPositionMs = if (wasEnded) 0L else (_currentAudio.value?.currentPositionMs ?: 0L),
            errorMessage = null
        )
        playerScope.launch(dispatchers.io) {
            runCatching {
                if (wasEnded) {
                    if (mrl != null) {
                        activeBackend.play(mrl)
                    } else {
                        activeBackend.seekTo(0L)
                        activeBackend.resume()
                    }
                } else {
                    activeBackend.resume()
                }
                activeBackend.setVolumePercent(vol)
                activeBackend.setRate(rate)
            }
        }
    }

    override fun seekAudio(positionMs: Long) {
        val validPos = positionMs.coerceAtLeast(0L)
        trackEnded = false
        _currentAudio.value = _currentAudio.value?.copy(currentPositionMs = validPos)
        val activeBackend = backend ?: return
        playerScope.launch(dispatchers.io) {
            runCatching { activeBackend.seekTo(validPos) }
        }
    }

    override fun stopAudio() {
        playJob?.cancel()
        playJob = null
        sleepTimer.cancel { fadeVolumeMultiplier = it }
        val activeBackend = backend
        val streamUrl = activeStreamUrl
        backend = null
        activeStreamUrl = null
        activeMrl = null
        trackEnded = false
        _currentAudio.value = null
        _isMiniPlayerVisible.value = false
        playerScope.launch(dispatchers.io) {
            runCatching { activeBackend?.stop() }
            runCatching { activeBackend?.release() }
            if (streamUrl != null) {
                runCatching { mediaStreamServer.release(streamUrl) }
            }
        }
    }

    override fun skipNext() {
        advanceQueue(fromTrackEnd = false)
    }

    private fun advanceQueue(fromTrackEnd: Boolean) {
        val q = _queue.value
        val current = _currentAudio.value
        when (val outcome = queueCursor.next(current?.fileId, fromTrackEnd = fromTrackEnd)) {
            is AudioQueueCursor.NextOutcome.PlayTrack -> {
                val nextTrack = q.getOrNull(outcome.index) ?: return
                playAudioInternal(
                    fileId = nextTrack.fileId,
                    title = nextTrack.title,
                    artist = nextTrack.artist,
                    streamUri = nextTrack.streamUri,
                    fallbackSizeBytes = nextTrack.sizeBytes
                )
            }
            AudioQueueCursor.NextOutcome.ReplayCurrent -> {
                trackEnded = false
                val activeBackend = backend
                val mrl = activeMrl
                val vol = effectiveVolumePercent()
                val rate = _playbackSpeed.value
                _currentAudio.value = current?.copy(currentPositionMs = 0L, isPlaying = true)
                if (activeBackend != null) {
                    playerScope.launch(dispatchers.io) {
                        runCatching {
                            if (mrl != null) activeBackend.play(mrl)
                            else {
                                activeBackend.seekTo(0L)
                                activeBackend.resume()
                            }
                            activeBackend.setVolumePercent(vol)
                            activeBackend.setRate(rate)
                        }
                    }
                }
            }
            AudioQueueCursor.NextOutcome.StopAtEnd -> {
                pauseAtQueueEnd()
            }
            null -> {
                if (fromTrackEnd) pauseAtQueueEnd()
            }
        }
    }

    private fun pauseAtQueueEnd() {
        playJob?.cancel()
        playJob = null
        trackEnded = true
        _currentAudio.value = _currentAudio.value?.copy(isPlaying = false, currentPositionMs = 0L)
        val activeBackend = backend ?: return
        playerScope.launch(dispatchers.io) {
            runCatching {
                activeBackend.pause()
                activeBackend.seekTo(0L)
            }
        }
    }

    override fun skipPrevious() {
        val q = _queue.value
        val current = _currentAudio.value

        if ((current?.currentPositionMs ?: 0L) > 3000L) {
            seekAudio(0L)
            return
        }

        val prevIndex = queueCursor.previousIndex(current?.fileId) ?: return
        val prevTrack = q.getOrNull(prevIndex) ?: return
        playAudioInternal(
            fileId = prevTrack.fileId,
            title = prevTrack.title,
            artist = prevTrack.artist,
            streamUri = prevTrack.streamUri,
            fallbackSizeBytes = prevTrack.sizeBytes
        )
    }

    override fun toggleShuffle() {
        val next = !_isShuffleEnabled.value
        _isShuffleEnabled.value = next
        queueCursor.setShuffle(next, _currentAudio.value?.fileId)
    }

    override fun cycleRepeatMode() {
        val next = (_repeatMode.value + 1) % 3
        _repeatMode.value = next
        queueCursor.setRepeatMode(next)
    }

    override fun setAudioBoost(multiplier: Float) {
        val clamped = multiplier.coerceIn(1.0f, 2.0f)
        _audioBoostMultiplier.value = clamped
        val vol = effectiveVolumePercent()
        backend?.let { activeBackend ->
            playerScope.launch(dispatchers.io) {
                runCatching { activeBackend.setVolumePercent(vol) }
            }
        }
        persistBoostJob?.cancel()
        persistBoostJob = playerScope.launch(dispatchers.io) {
            delay(250L)
            runCatching { settingsRepository.update { it.copy(audioBoostMultiplier = clamped) } }
        }
    }

    override fun setPlaybackVolume(volume: Float) {
        userVolume = volume.coerceIn(0f, 1f)
        val vol = effectiveVolumePercent()
        backend?.let { activeBackend ->
            playerScope.launch(dispatchers.io) {
                runCatching { activeBackend.setVolumePercent(vol) }
            }
        }
    }

    override fun applyEqualizerPreset(presetIndex: Int) {
        val clamped = presetIndex.coerceAtLeast(0)
        _equalizerPreset.value = clamped
        playerScope.launch(dispatchers.io) {
            runCatching { settingsRepository.update { it.copy(audioEqualizerPreset = clamped) } }
        }
    }

    override fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.25f, 3.0f)
        _playbackSpeed.value = clamped
        backend?.let { activeBackend ->
            playerScope.launch(dispatchers.io) {
                runCatching { activeBackend.setRate(clamped) }
            }
        }
        playerScope.launch(dispatchers.io) {
            runCatching { settingsRepository.update { it.copy(audioPlaybackSpeed = clamped) } }
        }
    }

    override fun setSleepTimer(minutes: Int) {
        sleepTimer.start(
            minutes = minutes,
            scope = playerScope,
            onSetVolume = { factor ->
                fadeVolumeMultiplier = factor.coerceIn(0f, 1f)
                val vol = effectiveVolumePercent()
                backend?.let { activeBackend ->
                    playerScope.launch(dispatchers.io) {
                        runCatching { activeBackend.setVolumePercent(vol) }
                    }
                }
            },
            onComplete = { pauseAudio() }
        )
    }

    override fun hideMiniPlayer() {
        _isMiniPlayerVisible.value = false
    }

    private fun resolveUriFileSize(streamUri: String?): Long {
        if (streamUri.isNullOrBlank() || !streamUri.startsWith("file:")) return 0L
        return runCatching { File(URI(streamUri)).length() }.getOrDefault(0L)
    }

    private fun loadLocalArtworkBytes(artworkUrl: String): ByteArray? = runCatching {
        if (!artworkUrl.startsWith("file:")) return@runCatching null
        val file = File(URI(artworkUrl))
        if (!file.isFile || file.length() > MAX_ARTWORK_BYTES) return@runCatching null
        file.readBytes().takeIf { it.isNotEmpty() }
    }.getOrNull()

    private class VlcAudioBackend(
        private val mediaPlayer: MediaPlayer
    ) : Backend {
        private var listener: Backend.Listener? = null

        init {
            mediaPlayer.events().addMediaPlayerEventListener(object : MediaPlayerEventAdapter() {
                override fun playing(mp: MediaPlayer) {
                    val meta = runCatching { mp.media().meta().asMetaData() }.getOrNull()
                    listener?.onPlaying(
                        title = meta?.get(Meta.TITLE),
                        artist = meta?.get(Meta.ARTIST),
                        album = meta?.get(Meta.ALBUM),
                        artworkUrl = meta?.get(Meta.ARTWORK_URL)
                    )
                }

                override fun paused(mp: MediaPlayer) {
                    listener?.onPaused()
                }

                override fun timeChanged(mp: MediaPlayer, newTime: Long) {
                    listener?.onTimeChanged(newTime)
                }

                override fun lengthChanged(mp: MediaPlayer, newLength: Long) {
                    listener?.onDurationChanged(newLength)
                }

                override fun finished(mp: MediaPlayer) {
                    listener?.onFinished()
                }

                override fun error(mp: MediaPlayer) {
                    listener?.onError()
                }
            })
        }

        override fun setListener(listener: Backend.Listener) {
            this.listener = listener
        }

        override fun play(mrl: String) {
            mediaPlayer.media().play(mrl)
        }

        override fun pause() {
            mediaPlayer.controls().setPause(true)
        }

        override fun resume() {
            mediaPlayer.controls().play()
        }

        override fun stop() {
            mediaPlayer.controls().stop()
        }

        override fun seekTo(positionMs: Long) {
            mediaPlayer.controls().setTime(positionMs)
        }

        override fun setVolumePercent(percent: Int) {
            mediaPlayer.audio().setVolume(percent)
        }

        override fun setRate(rate: Float) {
            mediaPlayer.controls().setRate(rate)
        }

        override fun release() {
            mediaPlayer.release()
        }
    }

    private companion object {
        const val TAG = "DesktopIplusAudioPlayer"
        const val MAX_ARTWORK_BYTES = 4 * 1024 * 1024L
    }
}
