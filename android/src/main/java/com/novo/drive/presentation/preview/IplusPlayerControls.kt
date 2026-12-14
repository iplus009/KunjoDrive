package com.novo.drive.presentation.preview

import android.content.pm.ActivityInfo
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.SubtitlesOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import com.novo.drive.presentation.common.Formatters
import com.novo.drive.presentation.components.craft.CraftShapes
import com.novo.drive.presentation.components.craft.CraftSizes
import com.novo.drive.presentation.theme.IplusTheme
import com.novo.drive.resources.Res
import com.novo.drive.resources.player_audio_track
import com.novo.drive.resources.player_capture_screenshot
import com.novo.drive.resources.player_hide_subtitles
import com.novo.drive.resources.player_lock_controls
import com.novo.drive.resources.player_more
import com.novo.drive.resources.player_mute
import com.novo.drive.resources.player_pause
import com.novo.drive.resources.player_picture_in_picture
import com.novo.drive.resources.player_play
import com.novo.drive.resources.player_repeat_off
import com.novo.drive.resources.player_repeat_one
import com.novo.drive.resources.player_replay
import com.novo.drive.resources.player_rotation_auto
import com.novo.drive.resources.player_rotation_landscape
import com.novo.drive.resources.player_rotation_portrait
import com.novo.drive.resources.player_scaling_fill
import com.novo.drive.resources.player_scaling_fit
import com.novo.drive.resources.player_scaling_zoom
import com.novo.drive.resources.player_show_subtitles
import com.novo.drive.resources.player_speed
import com.novo.drive.resources.player_subtitles
import com.novo.drive.resources.player_subtitles_off
import com.novo.drive.resources.player_track
import com.novo.drive.resources.player_unmute
import com.novo.drive.resources.preview_back_10_seconds
import com.novo.drive.resources.preview_forward_10_seconds
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

/**
 * Custom Cinema HUD controls that respect window insets, pause auto-hide while sheets/menus are
 * open, guard `C.TIME_UNSET` on forward seeks, and share rapid-tap seek accumulation with gestures.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IplusPlayerControls(
    player: Player,
    visible: Boolean,
    audioOnly: Boolean,
    resizeMode: IplusPlayerResizeMode,
    onCycleResizeMode: () -> Unit,
    onInteraction: () -> Unit,
    isActivePage: Boolean = true,
    onSheetOpenChange: (Boolean) -> Unit = {},
    seekAccumulator: RapidTapSeekAccumulator = remember(player) { RapidTapSeekAccumulator() },
    onLock: () -> Unit = {},
    onEnterPip: (() -> Unit)? = null,
    onScreenshot: (() -> Unit)? = null,
    onPreferredAudioLanguage: (String) -> Unit = {},
    onPreferredSubtitleLanguage: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var playing by remember(player) { mutableStateOf(player.isPlaying) }
    var ended by remember(player) { mutableStateOf(player.playbackState == Player.STATE_ENDED) }
    var playbackState by remember(player) { mutableIntStateOf(player.playbackState) }
    var playWhenReady by remember(player) { mutableStateOf(player.playWhenReady) }
    var duration by remember(player) { mutableLongStateOf(player.duration.coerceAtLeast(0)) }
    var position by remember(player) { mutableLongStateOf(player.currentPosition.coerceAtLeast(0)) }
    var bufferedPosition by remember(player) {
        mutableLongStateOf(player.bufferedPosition.coerceAtLeast(0))
    }
    var scrubTarget by remember(player) { mutableStateOf<Float?>(null) }
    var pendingSeek by remember(player) { mutableStateOf<Long?>(null) }
    var speed by remember(player) { mutableFloatStateOf(player.playbackParameters.speed) }
    var muted by remember(player) { mutableStateOf(player.volume == 0f) }
    var repeatOne by remember(player) {
        mutableStateOf(player.repeatMode == Player.REPEAT_MODE_ONE)
    }
    var tracks by remember(player) { mutableStateOf(player.currentTracks) }
    var subtitlesOn by remember(player) { mutableStateOf(false) }
    var rotation by remember { mutableStateOf(IplusPlayerRotation.AUTO) }
    var showOverflow by remember { mutableStateOf(false) }
    var showSpeeds by remember { mutableStateOf(false) }
    var speedChipTick by remember { mutableIntStateOf(0) }
    var showAudioTracks by remember { mutableStateOf(false) }
    var showTextTracks by remember { mutableStateOf(false) }

    val activity = LocalActivity.current

    val waitingForData = playbackState == Player.STATE_BUFFERING ||
        (playWhenReady && !playing && !ended && playbackState != Player.STATE_IDLE)

    val trackWord = stringResource(Res.string.player_track)
    val textTracks: List<IplusPlayerTrack> = tracks.playerTracks(C.TRACK_TYPE_TEXT, trackWord)
    val audioTracks: List<IplusPlayerTrack> = tracks.playerTracks(C.TRACK_TYPE_AUDIO, trackWord)

    val anyOverlayOpen = showAudioTracks || showTextTracks || showOverflow || showSpeeds
    LaunchedEffect(anyOverlayOpen) {
        onSheetOpenChange(anyOverlayOpen)
    }

    LaunchedEffect(showSpeeds, speedChipTick) {
        if (!showSpeeds) return@LaunchedEffect
        delay(SPEED_CHIPS_TIMEOUT_MS.milliseconds)
        showSpeeds = false
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlaybackStateChanged(state: Int) {
                playbackState = state
                ended = state == Player.STATE_ENDED
                duration = player.duration.coerceAtLeast(0)
            }

            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                speed = playbackParameters.speed
            }

            override fun onVolumeChanged(volume: Float) {
                muted = volume == 0f
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    position = newPosition.positionMs.coerceAtLeast(0)
                    pendingSeek = null
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReadyNow: Boolean, reason: Int) {
                playWhenReady = playWhenReadyNow
            }

            override fun onTracksChanged(current: Tracks) {
                tracks = current
                subtitlesOn = current.groups.any { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    LaunchedEffect(activity, isActivePage) {
        if (!isActivePage && rotation != IplusPlayerRotation.AUTO) {
            rotation = IplusPlayerRotation.AUTO
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    DisposableEffect(activity) {
        onDispose {
            if (rotation != IplusPlayerRotation.AUTO) {
                activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    LaunchedEffect(player, visible, playing) {
        while (visible) {
            val current = player.currentPosition.coerceAtLeast(0)
            val target = pendingSeek
            if (target == null || abs(current - target) <= SEEK_TOLERANCE_MS) {
                pendingSeek = null
                position = current
            }
            duration = player.duration.coerceAtLeast(0)
            bufferedPosition = player.bufferedPosition.coerceAtLeast(0)
            delay(PROGRESS_INTERVAL_MS.milliseconds)
        }
    }

    LaunchedEffect(visible) {
        if (!visible) {
            showOverflow = false
            showSpeeds = false
        }
    }

    val rotationLabel = when (rotation) {
        IplusPlayerRotation.AUTO -> stringResource(Res.string.player_rotation_auto)
        IplusPlayerRotation.LANDSCAPE -> stringResource(Res.string.player_rotation_landscape)
        IplusPlayerRotation.PORTRAIT -> stringResource(Res.string.player_rotation_portrait)
    }
    val scalingLabel = when (resizeMode) {
        IplusPlayerResizeMode.FIT -> stringResource(Res.string.player_scaling_fit)
        IplusPlayerResizeMode.ZOOM -> stringResource(Res.string.player_scaling_zoom)
        IplusPlayerResizeMode.FILL -> stringResource(Res.string.player_scaling_fill)
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier.fillMaxSize()
    ) {
        CompositionLocalProvider(LocalOverVideo provides !audioOnly) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.72f),
                                Color.Transparent,
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.85f)
                            )
                        )
                    )
            ) {
                // Decluttered Top Bar (Lock, PiP, Mute, Overflow)
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(top = TOP_BAR_HEIGHT + 4.dp, end = 12.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .border(
                            width = CraftSizes.Hairline,
                            color = Color.White.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(16.dp)
                        )
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!audioOnly) {
                        ControlButton(
                            icon = Icons.Filled.Lock,
                            description = stringResource(Res.string.player_lock_controls),
                            onClick = {
                                onInteraction()
                                onLock()
                            }
                        )
                    }
                    if (onEnterPip != null && !audioOnly) {
                        ControlButton(
                            icon = Icons.Filled.PictureInPictureAlt,
                            description = stringResource(Res.string.player_picture_in_picture),
                            onClick = {
                                onInteraction()
                                onEnterPip()
                            }
                        )
                    }
                    ControlButton(
                        icon = if (muted) {
                            Icons.AutoMirrored.Filled.VolumeOff
                        } else {
                            Icons.AutoMirrored.Filled.VolumeUp
                        },
                        description = if (muted) {
                            stringResource(Res.string.player_unmute)
                        } else {
                            stringResource(Res.string.player_mute)
                        },
                        active = muted,
                        onClick = {
                            onInteraction()
                            muted = !muted
                            player.volume = if (muted) 0f else 1f
                        }
                    )
                    Box {
                        ControlButton(
                            icon = Icons.Filled.MoreVert,
                            description = stringResource(Res.string.player_more),
                            active = showOverflow,
                            onClick = {
                                onInteraction()
                                showOverflow = true
                            }
                        )
                        DropdownMenu(
                            expanded = showOverflow,
                            onDismissRequest = { showOverflow = false }
                        ) {
                            if (!audioOnly) {
                                DropdownMenuItem(
                                    text = { Text(rotationLabel) },
                                    leadingIcon = { Icon(rotation.icon, contentDescription = null) },
                                    onClick = {
                                        showOverflow = false
                                        onInteraction()
                                        rotation = rotation.next()
                                        activity?.requestedOrientation = rotation.orientation
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(scalingLabel) },
                                    leadingIcon = { Icon(resizeMode.icon, contentDescription = null) },
                                    onClick = {
                                        showOverflow = false
                                        onInteraction()
                                        onCycleResizeMode()
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            if (repeatOne) Res.string.player_repeat_one
                                            else Res.string.player_repeat_off
                                        )
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        if (repeatOne) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                                        contentDescription = null
                                    )
                                },
                                onClick = {
                                    showOverflow = false
                                    onInteraction()
                                    repeatOne = !repeatOne
                                    player.repeatMode = if (repeatOne) {
                                        Player.REPEAT_MODE_ONE
                                    } else {
                                        Player.REPEAT_MODE_OFF
                                    }
                                }
                            )
                            if (onScreenshot != null && !audioOnly) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(Res.string.player_capture_screenshot)) },
                                    leadingIcon = {
                                        Icon(Icons.Filled.PhotoCamera, contentDescription = null)
                                    },
                                    onClick = {
                                        showOverflow = false
                                        onInteraction()
                                        onScreenshot()
                                    }
                                )
                            }
                            if (!audioOnly && textTracks.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                if (subtitlesOn) Res.string.player_hide_subtitles
                                                else Res.string.player_show_subtitles
                                            )
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            if (subtitlesOn) Icons.Filled.Subtitles
                                            else Icons.Filled.SubtitlesOff,
                                            contentDescription = null
                                        )
                                    },
                                    onClick = {
                                        showOverflow = false
                                        onInteraction()
                                        showTextTracks = true
                                    }
                                )
                            }
                            if (audioTracks.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(Res.string.player_audio_track)) },
                                    leadingIcon = {
                                        Icon(Icons.Filled.Audiotrack, contentDescription = null)
                                    },
                                    onClick = {
                                        showOverflow = false
                                        onInteraction()
                                        showAudioTracks = true
                                    }
                                )
                            }
                        }
                    }
                }

                if (!audioOnly) {
                    TransportRow(
                        player = player,
                        playing = playing,
                        ended = ended,
                        waiting = waitingForData,
                        seekAccumulator = seekAccumulator,
                        onSeekScheduled = { target ->
                            position = target
                            pendingSeek = target
                        },
                        onInteraction = onInteraction,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }

                // Bottom Cinema HUD
                val accent = IplusTheme.palette.accentPrimary
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Compact auto-dismissing horizontal Speed chips
                    AnimatedVisibility(
                        visible = showSpeeds,
                        enter = fadeIn(),
                        exit = fadeOut()
                    ) {
                        Row(
                            modifier = Modifier
                                .padding(bottom = 8.dp)
                                .clip(CraftShapes.Pill)
                                .background(Color.Black.copy(alpha = 0.85f))
                                .border(
                                    CraftSizes.Hairline,
                                    Color.White.copy(alpha = 0.16f),
                                    CraftShapes.Pill
                                )
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SPEEDS.forEach { option ->
                                val selected = speed == option
                                Box(
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .clip(CraftShapes.Pill)
                                        .background(
                                            if (selected) accent.copy(alpha = 0.22f)
                                            else Color.Transparent
                                        )
                                        .clickable {
                                            speed = option
                                            player.setPlaybackSpeed(option)
                                            speedChipTick++
                                            onInteraction()
                                        }
                                        .padding(horizontal = 12.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = speedLabel(option),
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) accent else Color.White,
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                            }
                        }
                    }

                    // Floating scrub timestamp pill
                    AnimatedVisibility(
                        visible = scrubTarget != null,
                        enter = fadeIn(),
                        exit = fadeOut()
                    ) {
                        val previewMs = scrubTarget?.toLong() ?: position
                        Box(
                            modifier = Modifier
                                .padding(bottom = 8.dp)
                                .clip(CraftShapes.Pill)
                                .background(Color.Black.copy(alpha = 0.88f))
                                .border(
                                    CraftSizes.Hairline,
                                    accent.copy(alpha = 0.45f),
                                    CraftShapes.Pill
                                )
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = "${Formatters.duration(previewMs)} / ${Formatters.duration(duration)}",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }

                    // Bottom Control Bar
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color.Black.copy(alpha = 0.72f))
                            .border(
                                width = CraftSizes.Hairline,
                                color = Color.White.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(20.dp)
                            )
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        if (audioOnly) {
                            TransportRow(
                                player = player,
                                playing = playing,
                                ended = ended,
                                waiting = waitingForData,
                                seekAccumulator = seekAccumulator,
                                onSeekScheduled = { target ->
                                    position = target
                                    pendingSeek = target
                                },
                                onInteraction = onInteraction,
                                modifier = Modifier
                                    .align(Alignment.CenterHorizontally)
                                    .padding(bottom = 8.dp)
                            )
                        }

                        val activeFraction = if (duration > 0L) {
                            ((scrubTarget?.toLong() ?: position).toFloat() / duration.toFloat())
                                .coerceIn(0f, 1f)
                        } else 0f
                        val bufferedFraction = bufferedProgressFraction(bufferedPosition, duration)

                        Slider(
                            value = scrubTarget ?: position.toFloat(),
                            onValueChange = { value ->
                                onInteraction()
                                scrubTarget = value
                            },
                            onValueChangeFinished = {
                                scrubTarget?.let { target ->
                                    val millis = target.toLong()
                                    position = millis
                                    pendingSeek = millis
                                    seekAccumulator.reset()
                                    player.seekTo(millis)
                                }
                                scrubTarget = null
                            },
                            valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
                            colors = SliderDefaults.colors(
                                thumbColor = Color.White,
                                activeTrackColor = Color.Transparent,
                                inactiveTrackColor = Color.Transparent
                            ),
                            track = {
                                Canvas(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                ) {
                                    val radius = CornerRadius(size.height / 2f, size.height / 2f)
                                    drawRoundRect(
                                        color = Color.White.copy(alpha = 0.20f),
                                        size = size,
                                        cornerRadius = radius
                                    )
                                    if (bufferedFraction > 0f) {
                                        drawRoundRect(
                                            color = Color.White.copy(alpha = 0.42f),
                                            size = Size(size.width * bufferedFraction, size.height),
                                            cornerRadius = radius
                                        )
                                    }
                                    if (activeFraction > 0f) {
                                        drawRoundRect(
                                            color = accent,
                                            topLeft = Offset.Zero,
                                            size = Size(size.width * activeFraction, size.height),
                                            cornerRadius = radius
                                        )
                                    }
                                }
                            },
                            thumb = {
                                Box(
                                    modifier = Modifier
                                        .size(if (scrubTarget != null) 18.dp else 14.dp)
                                        .clip(CircleShape)
                                        .background(Color.White)
                                        .border(2.dp, accent, CircleShape)
                                )
                            },
                            modifier = Modifier.fillMaxWidth()
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val curPos = scrubTarget?.toLong() ?: position
                            Text(
                                text = Formatters.duration(curPos),
                                style = MaterialTheme.typography.labelLarge,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.weight(1f))

                            // Speed Pill (>= 48dp touch height)
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        onInteraction()
                                        showSpeeds = !showSpeeds
                                        speedChipTick++
                                    }
                                    .padding(horizontal = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (showSpeeds || speed != 1f) accent.copy(alpha = 0.18f)
                                            else Color.White.copy(alpha = 0.10f)
                                        )
                                        .border(
                                            CraftSizes.Hairline,
                                            if (showSpeeds || speed != 1f) accent.copy(alpha = 0.65f)
                                            else Color.White.copy(alpha = 0.18f),
                                            RoundedCornerShape(10.dp)
                                        )
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = if (speed == 1f) {
                                            stringResource(Res.string.player_speed) + " · 1x"
                                        } else {
                                            speedLabel(speed)
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        color = if (speed != 1f || showSpeeds) accent else Color.White
                                    )
                                }
                            }

                            if (textTracks.isNotEmpty()) {
                                Spacer(modifier = Modifier.width(4.dp))
                                Box(
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            onInteraction()
                                            showTextTracks = true
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(
                                                if (subtitlesOn) accent.copy(alpha = 0.20f)
                                                else Color.White.copy(alpha = 0.10f)
                                            )
                                            .border(
                                                CraftSizes.Hairline,
                                                if (subtitlesOn) accent else Color.White.copy(alpha = 0.18f),
                                                RoundedCornerShape(10.dp)
                                            )
                                            .padding(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (subtitlesOn) {
                                                Icons.Filled.Subtitles
                                            } else {
                                                Icons.Filled.SubtitlesOff
                                            },
                                            contentDescription = stringResource(Res.string.player_subtitles),
                                            tint = if (subtitlesOn) accent else Color.White.copy(alpha = 0.75f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }

                            if (audioTracks.size > 1) {
                                Spacer(modifier = Modifier.width(4.dp))
                                Box(
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            onInteraction()
                                            showAudioTracks = true
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(Color.White.copy(alpha = 0.10f))
                                            .border(
                                                CraftSizes.Hairline,
                                                Color.White.copy(alpha = 0.18f),
                                                RoundedCornerShape(10.dp)
                                            )
                                            .padding(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Audiotrack,
                                            contentDescription = stringResource(Res.string.player_audio_track),
                                            tint = Color.White.copy(alpha = 0.85f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.weight(1f))
                            val rem = (duration - curPos).coerceAtLeast(0L)
                            Text(
                                text = "-${Formatters.duration(rem)}",
                                style = MaterialTheme.typography.labelLarge,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                color = Color.White.copy(alpha = 0.72f)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAudioTracks) {
        IplusTrackPickerSheet(
            title = stringResource(Res.string.player_audio_track),
            tracks = audioTracks,
            offLabel = null,
            offSelected = false,
            onSelectOff = {},
            onSelect = { track ->
                onInteraction()
                showAudioTracks = false
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                    .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                    .setOverrideForType(
                        TrackSelectionOverride(track.group.mediaTrackGroup, track.index)
                    )
                    .setPreferredAudioLanguage(track.language.ifEmpty { null })
                    .build()
                onPreferredAudioLanguage(track.language)
            },
            onDismiss = { showAudioTracks = false }
        )
    }

    if (showTextTracks) {
        IplusTrackPickerSheet(
            title = stringResource(Res.string.player_subtitles),
            tracks = textTracks,
            offLabel = stringResource(Res.string.player_subtitles_off),
            offSelected = !subtitlesOn,
            onSelectOff = {
                onInteraction()
                showTextTracks = false
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .setPreferredTextLanguage(null)
                    .build()
                subtitlesOn = false
                onPreferredSubtitleLanguage("")
            },
            onSelect = { track ->
                onInteraction()
                showTextTracks = false
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setOverrideForType(
                        TrackSelectionOverride(track.group.mediaTrackGroup, track.index)
                    )
                    .setPreferredTextLanguage(track.language.ifEmpty { null })
                    .build()
                subtitlesOn = true
                onPreferredSubtitleLanguage(track.language)
            },
            onDismiss = { showTextTracks = false }
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TransportRow(
    player: Player,
    playing: Boolean,
    ended: Boolean,
    waiting: Boolean,
    seekAccumulator: RapidTapSeekAccumulator,
    onSeekScheduled: (Long) -> Unit,
    onInteraction: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.55f))
                .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                .clickable {
                    onInteraction()
                    val decision = seekAccumulator.step(
                        currentPositionMs = player.currentPosition,
                        durationMs = player.duration,
                        isForward = false,
                        nowMs = System.currentTimeMillis()
                    )
                    onSeekScheduled(decision.targetMs)
                    player.seekTo(decision.targetMs)
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.Replay10,
                contentDescription = stringResource(Res.string.preview_back_10_seconds),
                tint = Color.White,
                modifier = Modifier.size(26.dp)
            )
        }

        val palette = IplusTheme.palette
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(palette.accentPrimary)
                .border(
                    width = 2.dp,
                    color = Color.White.copy(alpha = 0.90f),
                    shape = CircleShape
                )
                .clickable {
                    onInteraction()
                    seekAccumulator.reset()
                    when {
                        ended -> {
                            player.seekTo(0)
                            player.play()
                        }
                        player.isPlaying -> player.pause()
                        else -> player.play()
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            if (waiting) {
                LoadingIndicator(
                    color = Color.Black,
                    modifier = Modifier.size(28.dp)
                )
            } else {
                Icon(
                    imageVector = when {
                        ended -> Icons.Filled.Replay
                        playing -> Icons.Filled.Pause
                        else -> Icons.Filled.PlayArrow
                    },
                    contentDescription = when {
                        ended -> stringResource(Res.string.player_replay)
                        playing -> stringResource(Res.string.player_pause)
                        else -> stringResource(Res.string.player_play)
                    },
                    tint = Color.Black,
                    modifier = Modifier.size(36.dp)
                )
            }
        }

        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.55f))
                .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                .clickable {
                    onInteraction()
                    val decision = seekAccumulator.step(
                        currentPositionMs = player.currentPosition,
                        durationMs = player.duration,
                        isForward = true,
                        nowMs = System.currentTimeMillis()
                    )
                    onSeekScheduled(decision.targetMs)
                    player.seekTo(decision.targetMs)
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.Forward10,
                contentDescription = stringResource(Res.string.preview_forward_10_seconds),
                tint = Color.White,
                modifier = Modifier.size(26.dp)
            )
        }
    }
}

@Composable
private fun ControlButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    active: Boolean = false,
    enabled: Boolean = true
) {
    val buttonShape = RoundedCornerShape(12.dp)
    val activeColor = IplusTheme.palette.accentPrimary

    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(buttonShape)
            .background(if (active) activeColor.copy(alpha = 0.22f) else Color.Transparent)
            .clickable(
                enabled = enabled,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = if (active) activeColor else Color.White,
            modifier = Modifier.size(20.dp)
        )
    }
}

internal fun computeSeekForwardTarget(
    currentPositionMs: Long,
    durationMs: Long,
    deltaMs: Long = SEEK_STEP_MS
): Long {
    val raw = (currentPositionMs + deltaMs).coerceAtLeast(0L)
    return if (durationMs > 0L) raw.coerceAtMost(durationMs) else raw
}

internal fun computeSeekBackwardTarget(
    currentPositionMs: Long,
    deltaMs: Long = SEEK_STEP_MS
): Long = (currentPositionMs - deltaMs).coerceAtLeast(0L)

internal fun bufferedProgressFraction(bufferedPositionMs: Long, durationMs: Long): Float {
    if (durationMs <= 0L || bufferedPositionMs <= 0L) return 0f
    return (bufferedPositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
}

class RapidTapSeekAccumulator(
    private val windowMs: Long = 900L,
    private val stepMs: Long = SEEK_STEP_MS
) {
    private var lastTargetMs: Long? = null
    private var lastTapAtMs: Long = 0L
    private var lastForward: Boolean? = null
    private var cumulativeSeconds: Int = 0

    data class SeekDecision(val targetMs: Long, val cumulativeSeconds: Int)

    fun step(
        currentPositionMs: Long,
        durationMs: Long,
        isForward: Boolean,
        nowMs: Long
    ): SeekDecision {
        val withinWindow = (nowMs - lastTapAtMs) < windowMs && lastTargetMs != null
        val base = if (withinWindow) lastTargetMs!! else currentPositionMs.coerceAtLeast(0L)
        val target = if (isForward) {
            computeSeekForwardTarget(base, durationMs, stepMs)
        } else {
            computeSeekBackwardTarget(base, stepMs)
        }
        cumulativeSeconds = if (withinWindow && lastForward == isForward) {
            cumulativeSeconds + (stepMs / 1000L).toInt()
        } else {
            (stepMs / 1000L).toInt()
        }
        lastTargetMs = target
        lastTapAtMs = nowMs
        lastForward = isForward
        return SeekDecision(targetMs = target, cumulativeSeconds = cumulativeSeconds)
    }

    fun reset() {
        lastTargetMs = null
        lastTapAtMs = 0L
        lastForward = null
        cumulativeSeconds = 0
    }
}

private val LocalOverVideo = compositionLocalOf { true }

private fun speedLabel(speed: Float): String =
    if (speed % 1f == 0f) "${speed.toInt()}x" else "${speed}x"

private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)
private const val SEEK_STEP_MS = 10_000L
private const val PROGRESS_INTERVAL_MS = 250L
private const val SEEK_TOLERANCE_MS = 500L
private const val SPEED_CHIPS_TIMEOUT_MS = 3_500L
private val TOP_BAR_HEIGHT = 64.dp
