package com.novo.drive.core.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.novo.drive.core.bridge.AudioPlaybackState
import com.novo.drive.core.bridge.AudioQueueCursor
import com.novo.drive.core.bridge.AudioTrackItem
import com.novo.drive.core.bridge.MediaBridge
import com.novo.drive.core.bridge.SleepTimerController
import com.novo.drive.core.common.SafeLog
import com.novo.drive.core.common.bi
import com.novo.drive.core.dispatchers.DispatcherProvider
import com.novo.drive.data.local.dao.FilePartDao
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.domain.repository.FileRepository
import com.novo.drive.domain.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI

/**
 * AndroidIplusAudioPlayer: Hardware-accelerated audio engine for Kunjo Drive.
 * Connects ExoPlayer with Telegram streaming data sources, local storage, hardware Equalizer +
 * LoudnessEnhancer DSP, MediaSessionService, sleep timer fade-out, and Sub-Account stream policy checks.
 */
@UnstableApi
class AndroidIplusAudioPlayer(
    private val context: Context,
    private val fileRepository: FileRepository,
    private val filePartDao: FilePartDao,
    private val dataSourceFactory: TelegramDataSourceFactory,
    private val settingsRepository: SettingsRepository,
    private val dispatchers: DispatcherProvider
) : MediaBridge {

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

    private var exoPlayer: ExoPlayer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var equalizer: Equalizer? = null
    private var progressTickerJob: Job? = null
    private var playJob: Job? = null
    private var persistBoostJob: Job? = null
    private var userVolume: Float = 1.0f
    private var fadeVolumeMultiplier: Float = 1.0f

    @Volatile
    private var settingsHydrated = false

    @Volatile
    internal var backgroundPlaybackEnabled: Boolean = true
        private set

    @Volatile
    private var onSessionReleasing: (() -> Unit)? = null

    init {
        playerScope.launch(dispatchers.io) {
            runCatching {
                settingsRepository.preferences.collect { prefs ->
                    backgroundPlaybackEnabled = prefs.backgroundPlayback
                    if (!settingsHydrated) {
                        settingsHydrated = true
                        withContext(dispatchers.main) {
                            _equalizerPreset.value = prefs.audioEqualizerPreset.coerceAtLeast(0)
                            _audioBoostMultiplier.value = prefs.audioBoostMultiplier.coerceIn(1.0f, 2.0f)
                            _playbackSpeed.value = prefs.audioPlaybackSpeed.coerceIn(0.25f, 3.0f)
                            exoPlayer?.setPlaybackSpeed(_playbackSpeed.value)
                            equalizer?.let { eq -> applyPresetInternal(eq, _equalizerPreset.value) }
                            loudnessEnhancer?.let { le ->
                                val gainMb = ((_audioBoostMultiplier.value - 1.0f) * 1000).toInt().coerceAtLeast(0)
                                runCatching {
                                    le.setTargetGain(gainMb)
                                    le.enabled = gainMb > 0
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    internal fun registerSessionCallbacks(onReleasing: () -> Unit) {
        onSessionReleasing = onReleasing
    }

    internal fun clearSessionCallbacks() {
        onSessionReleasing = null
    }

    internal fun ensurePlayer(): ExoPlayer {
        initPlayer()
        return checkNotNull(exoPlayer)
    }

    private fun initPlayer() {
        if (exoPlayer != null) return
        val audioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()

        val player = ExoPlayer.Builder(context)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSkipSilenceEnabled(false)
            .build()
        applyEffectiveVolume(player)
        if (_playbackSpeed.value != 1.0f) {
            player.setPlaybackSpeed(_playbackSpeed.value)
        }

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _currentAudio.value = _currentAudio.value?.copy(
                    isPlaying = isPlaying,
                    errorMessage = if (isPlaying) null else _currentAudio.value?.errorMessage
                )
                if (isPlaying) {
                    startTicker()
                } else {
                    stopTicker()
                }
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (audioSessionId != 0) {
                    _audioSessionId.value = audioSessionId
                    setupLoudnessEnhancer(audioSessionId)
                    setupEqualizer(audioSessionId)
                }
            }

            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                val current = _currentAudio.value ?: return
                val metaTitle = mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() }
                val metaArtist = mediaMetadata.artist?.toString()?.takeIf { it.isNotBlank() }
                    ?: mediaMetadata.albumArtist?.toString()?.takeIf { it.isNotBlank() }
                val metaAlbum = mediaMetadata.albumTitle?.toString()?.takeIf { it.isNotBlank() }
                val metaArtwork = mediaMetadata.artworkData?.takeIf { it.isNotEmpty() }
                _currentAudio.value = current.copy(
                    title = metaTitle ?: current.title,
                    artist = metaArtist ?: current.artist,
                    album = metaAlbum ?: current.album,
                    artworkBytes = metaArtwork ?: current.artworkBytes
                )
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        val duration = exoPlayer?.duration?.coerceAtLeast(0L) ?: 0L
                        if (duration > 0L) {
                            _currentAudio.value = _currentAudio.value?.copy(
                                durationMs = duration,
                                errorMessage = null
                            )
                        }
                    }
                    Player.STATE_ENDED -> {
                        advanceQueue(fromTrackEnd = true)
                    }
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                SafeLog.e("AndroidIplusAudioPlayer", "ExoPlayer error: ${error.message}", error)
                stopTicker()
                _currentAudio.value = _currentAudio.value?.copy(
                    isPlaying = false,
                    errorMessage = error.localizedMessage ?: error.message
                        ?: bi("Unable to play audio track", "অডিও ট্র্যাকটি চালানো যায়নি")
                )
            }
        })

        exoPlayer = player
    }

    private fun applyEffectiveVolume(player: ExoPlayer? = exoPlayer) {
        player?.volume = (userVolume * fadeVolumeMultiplier).coerceIn(0f, 1f)
    }

    private fun setupLoudnessEnhancer(sessionId: Int) {
        runCatching {
            loudnessEnhancer?.release()
            loudnessEnhancer = LoudnessEnhancer(sessionId).apply {
                val boostGain = ((_audioBoostMultiplier.value - 1.0f) * 1000).toInt().coerceAtLeast(0)
                setTargetGain(boostGain)
                enabled = boostGain > 0
            }
        }
    }

    private fun setupEqualizer(sessionId: Int) {
        runCatching {
            equalizer?.release()
            equalizer = Equalizer(0, sessionId).apply {
                applyPresetInternal(this, _equalizerPreset.value)
            }
        }
    }

    private fun applyPresetInternal(eq: Equalizer, presetIndex: Int) {
        if (presetIndex <= 0) {
            eq.enabled = false
            return
        }
        eq.enabled = true
        val bands = eq.numberOfBands.toInt()
        if (bands <= 0) return
        val range = eq.bandLevelRange
        val minLvl = range[0].toInt()
        val maxLvl = range[1].toInt()
        val curve = when (presetIndex) {
            1 -> floatArrayOf(0.85f, 0.7f, 0.5f, 0.5f, 0.55f) // Bass boost
            2 -> floatArrayOf(0.42f, 0.55f, 0.78f, 0.74f, 0.52f) // Vocal
            3 -> floatArrayOf(0.76f, 0.60f, 0.45f, 0.65f, 0.80f) // Rock
            4 -> floatArrayOf(0.60f, 0.72f, 0.64f, 0.68f, 0.62f) // Pop
            else -> floatArrayOf(0.5f, 0.5f, 0.5f, 0.5f, 0.5f)
        }
        for (band in 0 until bands) {
            val weight = curve[band.coerceAtMost(curve.lastIndex)]
            val target = (minLvl + (maxLvl - minLvl) * weight).toInt().coerceIn(minLvl, maxLvl)
            eq.setBandLevel(band.toShort(), target.toShort())
        }
    }

    private fun startTicker() {
        progressTickerJob?.cancel()
        progressTickerJob = playerScope.launch {
            while (isActive) {
                val player = exoPlayer
                if (player != null && player.isPlaying) {
                    val currentPos = player.currentPosition.coerceAtLeast(0L)
                    val dur = player.duration.coerceAtLeast(0L)
                    _currentAudio.value = _currentAudio.value?.copy(
                        currentPositionMs = currentPos,
                        durationMs = if (dur > 0L) dur else (_currentAudio.value?.durationMs ?: 0L),
                        isPlaying = true
                    )
                }
                delay(250L)
            }
        }
    }

    private fun stopTicker() {
        progressTickerJob?.cancel()
        progressTickerJob = null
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
        backgroundPlaybackEnabled = prefs.backgroundPlayback
        if (!settingsHydrated) {
            settingsHydrated = true
            withContext(dispatchers.main) {
                _equalizerPreset.value = prefs.audioEqualizerPreset.coerceAtLeast(0)
                _audioBoostMultiplier.value = prefs.audioBoostMultiplier.coerceIn(1.0f, 2.0f)
                _playbackSpeed.value = prefs.audioPlaybackSpeed.coerceIn(0.25f, 3.0f)
            }
        }

        val localPath = file?.localPath
        val hasLocalFile = localPath != null && (localPath.startsWith("content://") || File(localPath).exists())
        val sizeBytes = file?.sizeBytes?.takeIf { it > 0L }
            ?: fallbackSizeBytes.takeIf { it > 0L }
            ?: resolveUriFileSize(fallbackStreamUri)

        if (!hasLocalFile && prefs.kunjoAccountType.equals("SUB", ignoreCase = true) && prefs.kunjoMaxStreamSizeMb > 0) {
            val limitBytes = prefs.kunjoMaxStreamSizeMb.toLong() * 1024L * 1024L
            if (sizeBytes > limitBytes) {
                withContext(dispatchers.main) {
                    exoPlayer?.pause()
                    _currentAudio.value = _currentAudio.value?.copy(
                        isPlaying = false,
                        errorMessage = bi(
                            "Stream blocked by sub-account ${prefs.kunjoMaxStreamSizeMb} MB limit",
                            "সাব-অ্যাকাউন্টের ${prefs.kunjoMaxStreamSizeMb} MB সীমার কারণে স্ট্রিম বন্ধ করা হয়েছে"
                        )
                    )
                    stopTicker()
                }
                SafeLog.w("AndroidIplusAudioPlayer", "Blocked SUB stream for $fileId exceeding ${prefs.kunjoMaxStreamSizeMb} MB limit")
                return
            }
        }

        val localMetadata = withContext(dispatchers.io) {
            val targetUri = when {
                hasLocalFile && localPath != null -> localPath
                fallbackStreamUri != null && (fallbackStreamUri.startsWith("file:") || fallbackStreamUri.startsWith("content://")) -> fallbackStreamUri
                else -> null
            }
            targetUri?.let { extractLocalMetadata(it) }
        }

        val resolvedTitle = localMetadata?.title ?: title
        val resolvedArtist = localMetadata?.artist ?: artist
        val resolvedAlbum = localMetadata?.album
        val resolvedArtwork = localMetadata?.artworkBytes
        val initialDuration = localMetadata?.durationMs?.takeIf { it > 0L }
            ?: file?.durationMs?.takeIf { it > 0L }
            ?: 0L

        withContext(dispatchers.main) {
            if (!isActive) return@withContext
            initPlayer()
            val player = exoPlayer ?: return@withContext
            applyEffectiveVolume(player)
            player.setPlaybackSpeed(_playbackSpeed.value)

            _currentAudio.value = AudioPlaybackState(
                fileId = fileId,
                title = resolvedTitle,
                artist = resolvedArtist,
                durationMs = initialDuration,
                currentPositionMs = 0L,
                isPlaying = true,
                streamUri = fallbackStreamUri,
                sizeBytes = sizeBytes,
                album = resolvedAlbum,
                artworkBytes = resolvedArtwork,
                errorMessage = null
            )

            val mediaMetadata = MediaMetadata.Builder()
                .setTitle(resolvedTitle)
                .apply {
                    if (!resolvedArtist.isNullOrBlank()) setArtist(resolvedArtist)
                    if (!resolvedAlbum.isNullOrBlank()) setAlbumTitle(resolvedAlbum)
                    if (resolvedArtwork != null) {
                        setArtworkData(resolvedArtwork, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                    }
                }
                .build()

            try {
                val remoteFileId = file?.remoteFileId
                when {
                    hasLocalFile && localPath != null -> {
                        val uri = if (localPath.startsWith("content://")) {
                            Uri.parse(localPath)
                        } else {
                            Uri.fromFile(File(localPath))
                        }
                        val item = MediaItem.Builder()
                            .setMediaId(fileId)
                            .setUri(uri)
                            .setMediaMetadata(mediaMetadata)
                            .build()
                        player.setMediaItem(item)
                    }
                    file?.hasRemoteCopy == true && remoteFileId != null -> {
                        val parts = withContext(dispatchers.io) {
                            filePartDao.partsOf(file.id)
                        }
                        if (!isActive || exoPlayer !== player) return@withContext
                        val mediaParts = parts.mapNotNull { p ->
                            p.remoteFileId?.let { MediaPart(it, p.plainOffset, p.plainSize) }
                        }
                        val factory = when {
                            mediaParts.isNotEmpty() && mediaParts.size == parts.size -> {
                                dataSourceFactory.createParted(
                                    parts = mediaParts,
                                    encrypted = file.isEncrypted
                                )
                            }
                            file.isEncrypted -> {
                                dataSourceFactory.createParted(
                                    parts = listOf(MediaPart(remoteFileId, 0L, file.sizeBytes)),
                                    encrypted = true
                                )
                            }
                            else -> dataSourceFactory.create(remoteFileId)
                        }
                        val item = MediaItem.Builder()
                            .setMediaId(fileId)
                            .setUri("telegram://stream/$fileId")
                            .setMediaMetadata(mediaMetadata)
                            .build()
                        val source = ProgressiveMediaSource.Factory(factory).createMediaSource(item)
                        player.setMediaSource(source)
                    }
                    fallbackStreamUri != null -> {
                        val item = MediaItem.Builder()
                            .setMediaId(fileId)
                            .setUri(Uri.parse(fallbackStreamUri))
                            .setMediaMetadata(mediaMetadata)
                            .build()
                        player.setMediaItem(item)
                    }
                    else -> {
                        SafeLog.w("AndroidIplusAudioPlayer", "No playable media found for file $fileId")
                        _currentAudio.value = _currentAudio.value?.copy(
                            isPlaying = false,
                            errorMessage = bi("No playable audio source found", "কোনো প্লেযোগ্য অডিও পাওয়া যায়নি")
                        )
                        return@withContext
                    }
                }
                if (!isActive || exoPlayer !== player) return@withContext
                if (prefs.backgroundPlayback) {
                    KunjoAudioSessionService.start(context)
                }
                player.prepare()
                player.playWhenReady = true
                startTicker()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                SafeLog.e("AndroidIplusAudioPlayer", "Error preparing playback: ${e.message}", e)
                _currentAudio.value = _currentAudio.value?.copy(
                    isPlaying = false,
                    errorMessage = e.localizedMessage ?: e.message
                        ?: bi("Failed to prepare audio", "অডিও প্রস্তুত করা যায়নি")
                )
            }
        }
    }

    private fun resolveUriFileSize(streamUri: String?): Long {
        if (streamUri.isNullOrBlank() || !streamUri.startsWith("file:")) return 0L
        return runCatching { File(URI(streamUri)).length() }.getOrDefault(0L)
    }

    private data class ExtractedAudioMeta(
        val title: String?,
        val artist: String?,
        val album: String?,
        val artworkBytes: ByteArray?,
        val durationMs: Long?
    )

    private fun extractLocalMetadata(pathOrUri: String): ExtractedAudioMeta? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            when {
                pathOrUri.startsWith("content://") -> retriever.setDataSource(context, Uri.parse(pathOrUri))
                pathOrUri.startsWith("file:") -> retriever.setDataSource(File(URI(pathOrUri)).absolutePath)
                else -> retriever.setDataSource(pathOrUri)
            }
            ExtractedAudioMeta(
                title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() },
                artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
                    ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)?.takeIf { it.isNotBlank() },
                album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.takeIf { it.isNotBlank() },
                artworkBytes = retriever.embeddedPicture?.takeIf { it.isNotEmpty() },
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            )
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrNull()

    override fun pauseAudio() {
        playJob?.cancel()
        playJob = null
        playerScope.launch(dispatchers.main) {
            exoPlayer?.pause()
            _currentAudio.value = _currentAudio.value?.copy(isPlaying = false)
            stopTicker()
        }
    }

    override fun resumeAudio() {
        playerScope.launch(dispatchers.main) {
            val player = exoPlayer ?: return@launch
            if (player.playbackState == Player.STATE_ENDED ||
                (player.duration > 0L && player.currentPosition >= player.duration - 100L)
            ) {
                player.seekTo(0L)
                _currentAudio.value = _currentAudio.value?.copy(currentPositionMs = 0L)
            }
            applyEffectiveVolume(player)
            player.play()
            _currentAudio.value = _currentAudio.value?.copy(isPlaying = true, errorMessage = null)
            startTicker()
        }
    }

    override fun seekAudio(positionMs: Long) {
        playerScope.launch(dispatchers.main) {
            val validPos = positionMs.coerceAtLeast(0L)
            exoPlayer?.seekTo(validPos)
            _currentAudio.value = _currentAudio.value?.copy(currentPositionMs = validPos)
        }
    }

    override fun stopAudio() {
        playJob?.cancel()
        playJob = null
        sleepTimer.cancel {
            fadeVolumeMultiplier = it
        }
        playerScope.launch(dispatchers.main) {
            stopTicker()
            onSessionReleasing?.invoke()
            KunjoAudioSessionService.stop(context)
            runCatching { loudnessEnhancer?.release() }
            runCatching { equalizer?.release() }
            runCatching {
                exoPlayer?.stop()
                exoPlayer?.release()
            }
            loudnessEnhancer = null
            equalizer = null
            exoPlayer = null
            _audioSessionId.value = 0
            _currentAudio.value = null
            _isMiniPlayerVisible.value = false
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
                playerScope.launch(dispatchers.main) {
                    exoPlayer?.seekTo(0L)
                    exoPlayer?.play()
                    _currentAudio.value = _currentAudio.value?.copy(currentPositionMs = 0L, isPlaying = true)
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
        playerScope.launch(dispatchers.main) {
            stopTicker()
            exoPlayer?.pause()
            exoPlayer?.seekTo(0L)
            _currentAudio.value = _currentAudio.value?.copy(isPlaying = false, currentPositionMs = 0L)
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
        val gainMb = ((clamped - 1.0f) * 1000).toInt().coerceAtLeast(0)
        playerScope.launch(dispatchers.main) {
            runCatching {
                loudnessEnhancer?.setTargetGain(gainMb)
                loudnessEnhancer?.enabled = gainMb > 0
            }
        }
        persistBoostJob?.cancel()
        persistBoostJob = playerScope.launch(dispatchers.io) {
            delay(250L)
            runCatching { settingsRepository.update { it.copy(audioBoostMultiplier = clamped) } }
        }
    }

    override fun setPlaybackVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        userVolume = clamped
        playerScope.launch(dispatchers.main) {
            applyEffectiveVolume()
        }
    }

    override fun applyEqualizerPreset(presetIndex: Int) {
        val clamped = presetIndex.coerceAtLeast(0)
        _equalizerPreset.value = clamped
        playerScope.launch(dispatchers.main) {
            val eq = equalizer ?: return@launch
            runCatching { applyPresetInternal(eq, clamped) }
        }
        playerScope.launch(dispatchers.io) {
            runCatching { settingsRepository.update { it.copy(audioEqualizerPreset = clamped) } }
        }
    }

    override fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.25f, 3.0f)
        _playbackSpeed.value = clamped
        playerScope.launch(dispatchers.main) {
            exoPlayer?.setPlaybackSpeed(clamped)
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
                applyEffectiveVolume()
            },
            onComplete = { pauseAudio() }
        )
    }

    override fun hideMiniPlayer() {
        _isMiniPlayerVisible.value = false
    }

    fun release() {
        playJob?.cancel()
        playJob = null
        persistBoostJob?.cancel()
        sleepTimer.cancel { fadeVolumeMultiplier = it }
        playerScope.launch(dispatchers.main) {
            stopTicker()
            onSessionReleasing?.invoke()
            KunjoAudioSessionService.stop(context)
            runCatching { loudnessEnhancer?.release() }
            runCatching { equalizer?.release() }
            runCatching { exoPlayer?.release() }
            loudnessEnhancer = null
            equalizer = null
            exoPlayer = null
        }
    }
}
