package com.novo.drive.desktop.media.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.FitScreen
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.SubtitlesOff
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.novo.drive.desktop.ui.LocalFullscreenController
import com.novo.drive.presentation.common.Formatters
import com.novo.drive.presentation.components.craft.CraftShapes
import com.novo.drive.presentation.components.craft.CraftSizes
import com.novo.drive.presentation.theme.IplusTheme
import com.novo.drive.resources.Res
import com.novo.drive.resources.common_retry
import com.novo.drive.resources.player_audio_track
import com.novo.drive.resources.player_exit_full_screen
import com.novo.drive.resources.player_full_screen
import com.novo.drive.resources.player_hide_subtitles
import com.novo.drive.resources.player_mute
import com.novo.drive.resources.player_pause
import com.novo.drive.resources.player_play
import com.novo.drive.resources.player_playback_failed
import com.novo.drive.resources.player_repeat_off
import com.novo.drive.resources.player_repeat_one
import com.novo.drive.resources.player_replay
import com.novo.drive.resources.player_scaling
import com.novo.drive.resources.player_show_subtitles
import com.novo.drive.resources.player_skip_back
import com.novo.drive.resources.player_skip_forward
import com.novo.drive.resources.player_subtitles_off
import com.novo.drive.resources.player_track
import com.novo.drive.resources.player_unmute
import java.awt.Point
import java.awt.Toolkit
import java.awt.image.BufferedImage
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import uk.co.caprica.vlcj.media.TrackType
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter

enum class DesktopPlayerCommand {
    TOGGLE_PLAY_PAUSE,
    SEEK_BACKWARD,
    SEEK_FORWARD,
    TOGGLE_MUTE
}

internal fun computeDesktopReplayAction(finished: Boolean, errorOccurred: Boolean): Boolean =
    errorOccurred

internal fun computeDesktopForwardTarget(timeMs: Long, durationMs: Long, stepMs: Long = 10_000L): Long {
    val raw = (timeMs + stepMs).coerceAtLeast(0L)
    return if (durationMs > 0L) raw.coerceAtMost(durationMs) else raw
}

internal fun computeDesktopHoverTimeMs(fraction: Float, durationMs: Long): Long {
    if (durationMs <= 0L) return 0L
    return (fraction.coerceIn(0f, 1f) * durationMs).toLong()
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun IplusDesktopMediaPlayer(
    mrl: String,
    isAudio: Boolean,
    modifier: Modifier = Modifier,
    preferredAudioLanguage: String = "",
    preferredSubtitleLanguage: String = "",
    onPreferredAudioLanguage: (String) -> Unit = {},
    onPreferredSubtitleLanguage: (String) -> Unit = {},
    onControlsVisibilityChange: (Boolean) -> Unit = {},
    commands: Flow<DesktopPlayerCommand> = emptyFlow()
) {
    val factory = VlcPlayback.factory ?: return
    var frame by remember { mutableStateOf<VideoFrame?>(null) }
    val pendingFrame = remember { AtomicReference<VideoFrame?>(null) }
    val retiredFrames = remember { ArrayDeque<VideoFrame>() }
    val disposed = remember { AtomicBoolean(false) }

    // Per-MRL playback state so switching media never leaks stale progress, finished, or error flags.
    var playing by remember(mrl) { mutableStateOf(false) }
    var finished by remember(mrl) { mutableStateOf(false) }
    var errorOccurred by remember(mrl) { mutableStateOf(false) }
    var buffering by remember(mrl) { mutableStateOf(true) }
    var timeMs by remember(mrl) { mutableLongStateOf(0L) }
    var durationMs by remember(mrl) { mutableLongStateOf(0L) }
    var trackTick by remember(mrl) { mutableIntStateOf(0) }

    var muted by remember { mutableStateOf(false) }
    var volume by remember { mutableIntStateOf(100) }
    var rate by remember { mutableStateOf(1.0f) }
    var repeatOne by remember { mutableStateOf(false) }
    var scaling by remember { mutableStateOf(VideoScaling.FIT) }
    var controlsVisible by remember { mutableStateOf(true) }
    var interactionTick by remember { mutableIntStateOf(0) }

    // Single-threaded IO executor guarantees stop/play/release ordering without blocking Compose EDT.
    val vlcExecutor = remember {
        Executors.newSingleThreadExecutor { task ->
            Thread(task, "vlc-player-io").apply { isDaemon = true }
        }
    }
    val vlcScope = remember(vlcExecutor) {
        CoroutineScope(SupervisorJob() + vlcExecutor.asCoroutineDispatcher())
    }

    val player = remember {
        factory.mediaPlayers().newEmbeddedMediaPlayer().apply {
            if (!isAudio) {
                videoSurface().set(iplusComposeVideoSurface { incoming ->
                    if (disposed.get()) {
                        incoming.close()
                        return@iplusComposeVideoSurface
                    }
                    val dropped = pendingFrame.getAndSet(incoming)
                    dropped?.close()
                    if (dropped == null) {
                        SwingUtilities.invokeLater {
                            val next = pendingFrame.getAndSet(null) ?: return@invokeLater
                            if (disposed.get()) {
                                next.close()
                                return@invokeLater
                            }
                            frame?.let { previous ->
                                retiredFrames.addLast(previous)
                                while (retiredFrames.size > MAX_RETAINED_RETIRED_FRAMES) {
                                    retiredFrames.removeFirst().close()
                                }
                            }
                            frame = next
                        }
                    }
                })
            }
            events().addMediaPlayerEventListener(object : MediaPlayerEventAdapter() {
                override fun playing(mediaPlayer: MediaPlayer) {
                    SwingUtilities.invokeLater {
                        if (disposed.get()) return@invokeLater
                        playing = true
                        finished = false
                        errorOccurred = false
                        buffering = false
                        trackTick++
                    }
                }

                override fun elementaryStreamAdded(
                    mediaPlayer: MediaPlayer,
                    type: TrackType,
                    id: Int
                ) {
                    SwingUtilities.invokeLater {
                        if (disposed.get()) return@invokeLater
                        trackTick++
                    }
                }

                override fun paused(mediaPlayer: MediaPlayer) {
                    SwingUtilities.invokeLater {
                        if (disposed.get()) return@invokeLater
                        playing = false
                    }
                }

                override fun finished(mediaPlayer: MediaPlayer) {
                    SwingUtilities.invokeLater {
                        if (disposed.get()) return@invokeLater
                        playing = false
                        finished = true
                        buffering = false
                    }
                }

                override fun buffering(mediaPlayer: MediaPlayer, newCache: Float) {
                    SwingUtilities.invokeLater {
                        if (disposed.get()) return@invokeLater
                        buffering = newCache < 100f
                    }
                }

                override fun timeChanged(mediaPlayer: MediaPlayer, newTime: Long) {
                    SwingUtilities.invokeLater {
                        if (disposed.get()) return@invokeLater
                        timeMs = newTime
                    }
                }

                override fun lengthChanged(mediaPlayer: MediaPlayer, newLength: Long) {
                    SwingUtilities.invokeLater {
                        if (disposed.get()) return@invokeLater
                        durationMs = newLength
                    }
                }

                override fun error(mediaPlayer: MediaPlayer) {
                    SwingUtilities.invokeLater {
                        if (disposed.get()) return@invokeLater
                        playing = false
                        finished = false
                        buffering = false
                        errorOccurred = true
                    }
                }
            })
        }
    }

    DisposableEffect(playing, isAudio) {
        ScreenAwake.keepAwake(playing && !isAudio)
        onDispose { ScreenAwake.keepAwake(false) }
    }

    val fullscreenController = LocalFullscreenController.current
    DisposableEffect(Unit) {
        onDispose {
            disposed.set(true)
            vlcScope.launch {
                runCatching {
                    player.controls().stop()
                    player.release()
                }
                vlcScope.cancel()
                vlcExecutor.shutdown()
            }
            pendingFrame.getAndSet(null)?.close()
            frame?.close()
            frame = null
            while (retiredFrames.isNotEmpty()) {
                retiredFrames.removeFirst().close()
            }
            fullscreenController?.let { controller ->
                if (controller.isFullscreen()) controller.toggle()
            }
        }
    }

    DisposableEffect(mrl) {
        vlcScope.launch {
            if (!disposed.get()) {
                runCatching { player.media().play(mrl) }
            }
        }
        onDispose {
            vlcScope.launch {
                runCatching { player.controls().stop() }
            }
        }
    }

    val trackWord = stringResource(Res.string.player_track)
    var languagesApplied by remember(mrl) { mutableStateOf(false) }
    LaunchedEffect(mrl, trackTick, preferredAudioLanguage, preferredSubtitleLanguage) {
        if (languagesApplied || trackTick == 0) return@LaunchedEffect
        val audio = player.audioTracks(trackWord)
        val text = player.textTracks(trackWord)
        if (audio.isEmpty() && text.isEmpty()) return@LaunchedEffect
        languagesApplied = true
        if (preferredAudioLanguage.isNotEmpty()) {
            audio.firstOrNull { it.language == preferredAudioLanguage }
                ?.let { player.audio().setTrack(it.id) }
        }
        if (preferredSubtitleLanguage.isNotEmpty()) {
            text.firstOrNull { it.language == preferredSubtitleLanguage }
                ?.let { player.subpictures().setTrack(it.id) }
        }
        trackTick++
    }

    fun triggerPlayPause() {
        interactionTick++
        when {
            errorOccurred -> {
                errorOccurred = false
                finished = false
                buffering = true
                timeMs = 0L
                vlcScope.launch {
                    if (!disposed.get()) {
                        runCatching { player.media().play(mrl) }
                    }
                }
            }

            finished -> {
                finished = false
                timeMs = 0L
                vlcScope.launch {
                    if (!disposed.get()) {
                        runCatching {
                            player.controls().setTime(0L)
                            player.controls().play()
                        }
                    }
                }
            }

            playing -> player.controls().pause()
            else -> player.controls().play()
        }
    }

    fun triggerToggleMute() {
        interactionTick++
        muted = !muted
        player.audio().isMute = muted
        if (!muted && volume == 0) {
            volume = 100
            player.audio().setVolume(100)
        }
    }

    LaunchedEffect(commands, mrl) {
        commands.collect { cmd ->
            when (cmd) {
                DesktopPlayerCommand.TOGGLE_PLAY_PAUSE -> triggerPlayPause()
                DesktopPlayerCommand.SEEK_BACKWARD -> {
                    interactionTick++
                    val target = (timeMs - SKIP_MS).coerceAtLeast(0L)
                    timeMs = target
                    player.controls().setTime(target)
                }

                DesktopPlayerCommand.SEEK_FORWARD -> {
                    interactionTick++
                    val target = computeDesktopForwardTarget(timeMs, durationMs, SKIP_MS)
                    timeMs = target
                    player.controls().setTime(target)
                }

                DesktopPlayerCommand.TOGGLE_MUTE -> triggerToggleMute()
            }
        }
    }

    LaunchedEffect(playing, interactionTick) {
        if (!playing) {
            controlsVisible = true
            onControlsVisibilityChange(true)
            return@LaunchedEffect
        }
        controlsVisible = true
        onControlsVisibilityChange(true)
        delay(CONTROLS_HIDE_DELAY_MS.milliseconds)
        controlsVisible = false
        onControlsVisibilityChange(false)
    }

    val blankCursor = remember {
        PointerIcon(
            Toolkit.getDefaultToolkit().createCustomCursor(
                BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB),
                Point(0, 0),
                "blank"
            )
        )
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerHoverIcon(if (controlsVisible) PointerIcon.Default else blankCursor)
            .pointerInput(Unit) {
                var lastPosition = Offset.Unspecified
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val position = event.changes.firstOrNull()?.position ?: continue
                        when (event.type) {
                            PointerEventType.Press -> interactionTick++
                            PointerEventType.Move -> {
                                if (lastPosition != Offset.Unspecified &&
                                    (position - lastPosition).getDistance() > MOVE_THRESHOLD_PX
                                ) {
                                    interactionTick++
                                }
                                lastPosition = position
                            }

                            else -> Unit
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        if (isAudio) {
            Icon(
                imageVector = Icons.Filled.Audiotrack,
                contentDescription = null,
                modifier = Modifier.size(96.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            frame?.let { current ->
                Image(
                    bitmap = current.imageBitmap,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = scaling.contentScale
                )
            }
        }

        if (buffering && !finished && !errorOccurred) {
            CircularWavyProgressIndicator(modifier = Modifier.size(56.dp))
        }

        if (errorOccurred) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.78f))
                    .padding(horizontal = 32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp),
                    tint = MaterialTheme.colorScheme.error
                )
                Text(
                    text = stringResource(Res.string.player_playback_failed),
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 14.dp)
                )
                Button(
                    onClick = { triggerPlayPause() },
                    modifier = Modifier.padding(top = 18.dp)
                ) {
                    Text(stringResource(Res.string.common_retry))
                }
            }
        }

        AnimatedVisibility(
            visible = (controlsVisible || isAudio) && !errorOccurred,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.65f),
                                Color.Transparent,
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.85f)
                            )
                        )
                    )
            ) {
                Box(modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                    PlayerControlsBar(
                        player = player,
                        mrl = mrl,
                        isAudio = isAudio,
                        playing = playing,
                        finished = finished,
                        timeMs = timeMs,
                        durationMs = durationMs,
                        muted = muted,
                        volume = volume,
                        rate = rate,
                        repeatOne = repeatOne,
                        trackTick = trackTick,
                        scaling = scaling,
                        onSelectAudioTrack = { track ->
                            player.audio().setTrack(track.id)
                            onPreferredAudioLanguage(track.language)
                            trackTick++
                        },
                        onSelectTextTrack = { track ->
                            player.subpictures().setTrack(track?.id ?: VLC_TRACK_DISABLED)
                            onPreferredSubtitleLanguage(track?.language.orEmpty())
                            trackTick++
                        },
                        onInteraction = { interactionTick++ },
                        onPlayPause = { triggerPlayPause() },
                        onSeekTo = { millis ->
                            timeMs = millis
                            player.controls().setTime(millis)
                        },
                        onToggleMute = { triggerToggleMute() },
                        onVolumeChange = { nextVol ->
                            volume = nextVol
                            if (nextVol > 0 && muted) {
                                muted = false
                                player.audio().isMute = false
                            } else if (nextVol == 0 && !muted) {
                                muted = true
                                player.audio().isMute = true
                            }
                            player.audio().setVolume(nextVol)
                        },
                        onRate = { value ->
                            rate = value
                            player.controls().setRate(value)
                        },
                        onToggleRepeat = {
                            repeatOne = !repeatOne
                            player.controls().repeat = repeatOne
                        },
                        onScaling = { scaling = it }
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerControlsBar(
    player: MediaPlayer,
    mrl: String,
    isAudio: Boolean,
    playing: Boolean,
    finished: Boolean,
    timeMs: Long,
    durationMs: Long,
    muted: Boolean,
    volume: Int,
    rate: Float,
    repeatOne: Boolean,
    trackTick: Int,
    scaling: VideoScaling,
    onInteraction: () -> Unit,
    onPlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleMute: () -> Unit,
    onVolumeChange: (Int) -> Unit,
    onRate: (Float) -> Unit,
    onToggleRepeat: () -> Unit,
    onSelectAudioTrack: (VlcTrack) -> Unit,
    onSelectTextTrack: (VlcTrack?) -> Unit,
    onScaling: (VideoScaling) -> Unit
) {
    var showRateMenu by remember { mutableStateOf(false) }
    var showAudioMenu by remember { mutableStateOf(false) }
    var showSubtitleMenu by remember { mutableStateOf(false) }
    var scrubTarget by remember(mrl) { mutableStateOf<Float?>(null) }
    var hoverFraction by remember(mrl) { mutableStateOf<Float?>(null) }
    var sliderWidthPx by remember { mutableIntStateOf(0) }
    val fullscreen = LocalFullscreenController.current
    val trackWord = stringResource(Res.string.player_track)
    val audioTracks = remember(player, mrl, trackTick) { player.audioTracks(trackWord) }
    val textTracks = remember(player, mrl, trackTick) { player.textTracks(trackWord) }
    val subtitlesOn = textTracks.any { it.selected }
    val accent = IplusTheme.palette.accentPrimary
    val density = LocalDensity.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Color.Black.copy(alpha = 0.72f))
            .border(CraftSizes.Hairline, Color.White.copy(alpha = 0.14f), RoundedCornerShape(18.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            // Hover-scrub floating timestamp pill
            val activePreviewFraction = hoverFraction ?: scrubTarget?.let {
                if (durationMs > 0L) (it / durationMs.toFloat()).coerceIn(0f, 1f) else null
            }
            if (activePreviewFraction != null && durationMs > 0L) {
                val previewMs = computeDesktopHoverTimeMs(activePreviewFraction, durationMs)
                val pillHalfWidthPx = with(density) { 36.dp.roundToPx() }
                val xPx = ((sliderWidthPx * activePreviewFraction).roundToInt() - pillHalfWidthPx)
                    .coerceIn(0, (sliderWidthPx - pillHalfWidthPx * 2).coerceAtLeast(0))
                Box(
                    modifier = Modifier
                        .offset { IntOffset(x = xPx, y = with(density) { (-34).dp.roundToPx() }) }
                        .clip(CraftShapes.Pill)
                        .background(Color.Black.copy(alpha = 0.90f))
                        .border(CraftSizes.Hairline, accent.copy(alpha = 0.5f), CraftShapes.Pill)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = Formatters.duration(previewMs),
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White
                    )
                }
            }

            Slider(
                value = scrubTarget ?: if (durationMs > 0) timeMs.toFloat() else 0f,
                onValueChange = { value ->
                    onInteraction()
                    scrubTarget = value
                },
                onValueChangeFinished = {
                    scrubTarget?.let { target -> onSeekTo(target.toLong()) }
                    scrubTarget = null
                },
                valueRange = 0f..durationMs.coerceAtLeast(1).toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = accent,
                    inactiveTrackColor = Color.White.copy(alpha = 0.22f)
                ),
                thumb = {
                    Box(
                        modifier = Modifier
                            .size(width = THUMB_WIDTH, height = THUMB_HEIGHT)
                            .background(
                                color = accent,
                                shape = CircleShape
                            )
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .onSizeChanged { sliderWidthPx = it.width }
                    .pointerInput(durationMs) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                when (event.type) {
                                    PointerEventType.Move, PointerEventType.Enter -> {
                                        val x = event.changes.firstOrNull()?.position?.x
                                        if (x != null && size.width > 0 && durationMs > 0L) {
                                            hoverFraction = (x / size.width.toFloat()).coerceIn(0f, 1f)
                                        }
                                    }

                                    PointerEventType.Exit -> hoverFraction = null
                                    else -> Unit
                                }
                            }
                        }
                    }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = {
                    onInteraction()
                    onSeekTo((timeMs - SKIP_MS).coerceAtLeast(0))
                },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Icon(
                    Icons.Filled.Replay10,
                    contentDescription = stringResource(Res.string.player_skip_back),
                    tint = Color.White
                )
            }
            IconButton(
                onClick = {
                    onInteraction()
                    onPlayPause()
                },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Icon(
                    imageVector = when {
                        finished -> Icons.Filled.Replay
                        playing -> Icons.Filled.Pause
                        else -> Icons.Filled.PlayArrow
                    },
                    contentDescription = stringResource(
                        when {
                            finished -> Res.string.player_replay
                            playing -> Res.string.player_pause
                            else -> Res.string.player_play
                        }
                    ),
                    tint = Color.White
                )
            }
            IconButton(
                onClick = {
                    onInteraction()
                    onSeekTo(computeDesktopForwardTarget(timeMs, durationMs, SKIP_MS))
                },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Icon(
                    Icons.Filled.Forward10,
                    contentDescription = stringResource(Res.string.player_skip_forward),
                    tint = Color.White
                )
            }
            Text(
                text = Formatters.duration(scrubTarget?.toLong() ?: timeMs) +
                    " / " + Formatters.duration(durationMs),
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = Color.White
            )
            Box(modifier = Modifier.weight(1f))
            Box {
                TextButton(
                    onClick = {
                        onInteraction()
                        showRateMenu = true
                    },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Text(
                        text = "${rate}x",
                        fontFamily = FontFamily.Monospace,
                        color = if (rate != 1.0f) accent else Color.White
                    )
                }
                DropdownMenu(
                    expanded = showRateMenu,
                    onDismissRequest = { showRateMenu = false }
                ) {
                    listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { value ->
                        DropdownMenuItem(
                            text = { Text("${value}x") },
                            onClick = {
                                showRateMenu = false
                                onRate(value)
                            }
                        )
                    }
                }
            }
            IconButton(
                onClick = {
                    onInteraction()
                    onToggleRepeat()
                },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Icon(
                    imageVector = if (repeatOne) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                    contentDescription = stringResource(
                        if (repeatOne) Res.string.player_repeat_one else Res.string.player_repeat_off
                    ),
                    tint = if (repeatOne) accent else Color.White
                )
            }
            if (!isAudio) {
                Box {
                    IconButton(
                        onClick = {
                            onInteraction()
                            showSubtitleMenu = true
                        },
                        enabled = textTracks.isNotEmpty(),
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Icon(
                            imageVector = if (subtitlesOn) {
                                Icons.Filled.Subtitles
                            } else {
                                Icons.Filled.SubtitlesOff
                            },
                            contentDescription = stringResource(
                                if (subtitlesOn) {
                                    Res.string.player_hide_subtitles
                                } else {
                                    Res.string.player_show_subtitles
                                }
                            ),
                            tint = if (textTracks.isEmpty()) {
                                Color.White.copy(alpha = 0.4f)
                            } else if (subtitlesOn) {
                                accent
                            } else {
                                Color.White
                            }
                        )
                    }
                    DropdownMenu(
                        expanded = showSubtitleMenu,
                        onDismissRequest = { showSubtitleMenu = false }
                    ) {
                        TrackMenuItem(
                            label = stringResource(Res.string.player_subtitles_off),
                            selected = !subtitlesOn,
                            onClick = {
                                showSubtitleMenu = false
                                onSelectTextTrack(null)
                            }
                        )
                        textTracks.forEach { track ->
                            TrackMenuItem(
                                label = track.label,
                                selected = track.selected,
                                onClick = {
                                    showSubtitleMenu = false
                                    onSelectTextTrack(track)
                                }
                            )
                        }
                    }
                }
            }
            Box {
                IconButton(
                    onClick = {
                        onInteraction()
                        showAudioMenu = true
                    },
                    enabled = audioTracks.isNotEmpty(),
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(
                        Icons.Filled.Audiotrack,
                        contentDescription = stringResource(Res.string.player_audio_track),
                        tint = if (audioTracks.isEmpty()) {
                            Color.White.copy(alpha = 0.4f)
                        } else {
                            Color.White
                        }
                    )
                }
                DropdownMenu(
                    expanded = showAudioMenu,
                    onDismissRequest = { showAudioMenu = false }
                ) {
                    audioTracks.forEach { track ->
                        TrackMenuItem(
                            label = track.label,
                            selected = track.selected,
                            onClick = {
                                showAudioMenu = false
                                onSelectAudioTrack(track)
                            }
                        )
                    }
                }
            }
            if (!isAudio) {
                IconButton(
                    onClick = {
                        onInteraction()
                        onScaling(scaling.next())
                    },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(
                        imageVector = when (scaling) {
                            VideoScaling.FIT -> Icons.Filled.FitScreen
                            VideoScaling.ZOOM -> Icons.Filled.ZoomOutMap
                            VideoScaling.FILL -> Icons.Filled.Fullscreen
                        },
                        contentDescription = stringResource(Res.string.player_scaling),
                        tint = Color.White
                    )
                }
            }
            // Mute + compact volume slider
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = {
                        onInteraction()
                        onToggleMute()
                    },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(
                        imageVector = when {
                            muted || volume == 0 -> Icons.AutoMirrored.Filled.VolumeOff
                            volume <= 50 -> Icons.AutoMirrored.Filled.VolumeDown
                            else -> Icons.AutoMirrored.Filled.VolumeUp
                        },
                        contentDescription = stringResource(
                            if (muted) Res.string.player_unmute else Res.string.player_mute
                        ),
                        tint = if (muted) accent else Color.White
                    )
                }
                Slider(
                    value = if (muted) 0f else volume.toFloat(),
                    onValueChange = { value ->
                        onInteraction()
                        onVolumeChange(value.roundToInt().coerceIn(0, 100))
                    },
                    valueRange = 0f..100f,
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = accent,
                        inactiveTrackColor = Color.White.copy(alpha = 0.22f)
                    ),
                    modifier = Modifier.width(84.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            fullscreen?.let { controller ->
                IconButton(
                    onClick = {
                        onInteraction()
                        controller.toggle()
                    },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(
                        imageVector = if (controller.isFullscreen()) {
                            Icons.Filled.FullscreenExit
                        } else {
                            Icons.Filled.Fullscreen
                        },
                        contentDescription = stringResource(
                            if (controller.isFullscreen()) {
                                Res.string.player_exit_full_screen
                            } else {
                                Res.string.player_full_screen
                            }
                        ),
                        tint = Color.White
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackMenuItem(label: String, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = { RadioButton(selected = selected, onClick = null) },
        onClick = onClick
    )
}

private const val CONTROLS_HIDE_DELAY_MS = 3_000L
private const val MOVE_THRESHOLD_PX = 4f
private const val SKIP_MS = 10_000L
private const val MAX_RETAINED_RETIRED_FRAMES = 1
private val THUMB_WIDTH = 5.dp
private val THUMB_HEIGHT = 24.dp
