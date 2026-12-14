package com.novo.drive.presentation.preview

import android.app.Activity
import android.content.res.Resources
import android.media.AudioManager
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.BrightnessLow
import androidx.compose.material.icons.filled.BrightnessMedium
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.novo.drive.presentation.components.craft.CraftShapes
import com.novo.drive.presentation.components.craft.CraftSizes
import com.novo.drive.presentation.theme.IplusTheme
import com.novo.drive.resources.Res
import com.novo.drive.resources.player_boost_percent
import com.novo.drive.resources.player_brightness
import com.novo.drive.resources.player_toggle_controls
import com.novo.drive.resources.player_volume
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

/**
 * Left half sets brightness, right half volume; the brightness override lives on the window, so it
 * reverts when the player leaves. Uses a single `awaitEachGesture` pass so 2x hold, double-tap
 * seek, single tap, and vertical drag never contend with each other.
 */
@Composable
fun IplusPlayerGestureArea(
    onTap: () -> Unit,
    onDoubleTapSeek: ((Boolean) -> Int)? = null,
    onHoldSpeed: ((Boolean) -> Unit)? = null,
    onBoostChanged: ((Int) -> Unit)? = null,
    onUnmutePlayer: (() -> Unit)? = null,
    currentBoostMb: Int = 0,
    onAdjustStart: () -> Unit,
    dragEnabled: Boolean,
    chromeVisible: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val tap by rememberUpdatedState(onTap)
    val doubleTapSeek by rememberUpdatedState(onDoubleTapSeek)
    val holdSpeed by rememberUpdatedState(onHoldSpeed)
    val boostChanged by rememberUpdatedState(onBoostChanged)
    val unmutePlayer by rememberUpdatedState(onUnmutePlayer)
    val adjustStart by rememberUpdatedState(onAdjustStart)
    val activeBoostMb by rememberUpdatedState(currentBoostMb)

    val audioManager = remember(context) { context.getSystemService(AudioManager::class.java) }
    val maxVolume = remember(audioManager) {
        (audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 1).coerceAtLeast(1)
    }

    var brightness by remember(activity) { mutableFloatStateOf(systemBrightness(activity)) }
    var volume by remember(audioManager) {
        mutableFloatStateOf(currentVolume(audioManager, maxVolume))
    }
    var adjustment by remember { mutableStateOf<AdjustmentLevel?>(null) }
    var seekNotice by remember { mutableStateOf<SeekOverlay?>(null) }

    LaunchedEffect(chromeVisible) {
        if (chromeVisible) {
            adjustment = null
            seekNotice = null
        }
    }

    LaunchedEffect(adjustment) {
        if (adjustment == null) return@LaunchedEffect
        delay(HUD_TIMEOUT_MS.milliseconds)
        adjustment = null
    }

    LaunchedEffect(seekNotice) {
        if (seekNotice == null) return@LaunchedEffect
        delay(SEEK_NOTICE_TIMEOUT_MS.milliseconds)
        seekNotice = null
    }

    val toggleControlsLabel = stringResource(Res.string.player_toggle_controls)
    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .semantics {
                    onClick(label = toggleControlsLabel) {
                        tap()
                        true
                    }
                }
                .pointerInput(dragEnabled, maxVolume) {
                    val touchSlop = viewConfiguration.touchSlop
                    val doubleTapSlop = touchSlop * 6f
                    val longPressTimeoutMs = viewConfiguration.longPressTimeoutMillis
                    val doubleTapTimeoutMs = viewConfiguration.doubleTapTimeoutMillis

                    awaitEachGesture {
                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                        val downPos = firstDown.position
                        val downTime = firstDown.uptimeMillis

                        if (!dragEnabled) {
                            // Locked or audioOnly: wait for release without delaying for double-tap.
                            var moved = false
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                val change = event.changes.firstOrNull { it.id == firstDown.id }
                                if (change == null || !change.pressed) break
                                if ((change.position - downPos).getDistance() > touchSlop) {
                                    moved = true
                                }
                            }
                            if (!moved) tap()
                            return@awaitEachGesture
                        }

                        var dragging = false
                        var holdingSpeed = false
                        var onLeftHalf = downPos.x < size.width / 2f
                        var pointerUp = false

                        try {
                            // Phase 1: wait for movement past touchSlop, release, or long-press timeout.
                            while (!pointerUp && !dragging && !holdingSpeed) {
                                val remainingMs = (downTime + longPressTimeoutMs) - System.currentTimeMillis()
                                val event = if (remainingMs > 0L) {
                                    withTimeoutOrNull(remainingMs) {
                                        awaitPointerEvent(PointerEventPass.Main)
                                    }
                                } else {
                                    null
                                }
                                if (event == null) {
                                    holdingSpeed = true
                                    holdSpeed?.invoke(true)
                                    break
                                }
                                val change = event.changes.firstOrNull { it.id == firstDown.id }
                                if (change == null || !change.pressed) {
                                    pointerUp = true
                                    break
                                }
                                val delta = change.position - downPos
                                if (abs(delta.y) > touchSlop && abs(delta.y) >= abs(delta.x)) {
                                    dragging = true
                                    onLeftHalf = downPos.x < size.width / 2f
                                    volume = if (!onLeftHalf && activeBoostMb > 0) {
                                        10.0.pow(activeBoostMb / 2000.0).toFloat().coerceIn(1f, 2f)
                                    } else {
                                        currentVolume(audioManager, maxVolume)
                                    }
                                    adjustStart()
                                    change.consume()
                                    val initialStep = (-delta.y / size.height.toFloat()) * DRAG_SENSITIVITY
                                    applyDragStep(
                                        onLeftHalf = onLeftHalf,
                                        step = initialStep,
                                        brightness = brightness,
                                        volume = volume,
                                        activity = activity,
                                        audioManager = audioManager,
                                        maxVolume = maxVolume,
                                        onBrightness = { brightness = it },
                                        onVolume = { volume = it },
                                        onBoost = { boostChanged?.invoke(it) },
                                        onUnmute = { unmutePlayer?.invoke() },
                                        onHud = { adjustment = it }
                                    )
                                } else if (delta.getDistance() > touchSlop && abs(delta.x) > abs(delta.y)) {
                                    // Horizontal swipe belongs to HorizontalPager / seekbar — abort gesture.
                                    return@awaitEachGesture
                                }
                            }

                            if (holdingSpeed) {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Main)
                                    val anyPressed = event.changes.any { it.pressed }
                                    event.changes.forEach { it.consume() }
                                    if (!anyPressed) break
                                }
                                return@awaitEachGesture
                            }

                            if (dragging) {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Main)
                                    val change = event.changes.firstOrNull { it.id == firstDown.id }
                                        ?: break
                                    if (!change.pressed) break
                                    val dy = change.positionChange().y
                                    change.consume()
                                    if (dy != 0f) {
                                        val step = (-dy / size.height.toFloat()) * DRAG_SENSITIVITY
                                        applyDragStep(
                                            onLeftHalf = onLeftHalf,
                                            step = step,
                                            brightness = brightness,
                                            volume = volume,
                                            activity = activity,
                                            audioManager = audioManager,
                                            maxVolume = maxVolume,
                                            onBrightness = { brightness = it },
                                            onVolume = { volume = it },
                                            onBoost = { boostChanged?.invoke(it) },
                                            onUnmute = { unmutePlayer?.invoke() },
                                            onHud = { adjustment = it }
                                        )
                                    }
                                }
                                return@awaitEachGesture
                            }

                            // Phase 2: first tap released quickly — check for double-tap (and chained taps).
                            if (pointerUp) {
                                val seekCb = doubleTapSeek
                                if (seekCb == null) {
                                    tap()
                                    return@awaitEachGesture
                                }
                                val secondDown = withTimeoutOrNull(doubleTapTimeoutMs) {
                                    awaitFirstDown(requireUnconsumed = false)
                                }
                                if (secondDown == null) {
                                    tap()
                                    return@awaitEachGesture
                                }
                                if ((secondDown.position - downPos).getDistance() > doubleTapSlop) {
                                    tap()
                                    return@awaitEachGesture
                                }

                                // Double-tap confirmed! Keep accepting rapid follow-up taps within window.
                                var currentTapDown: PointerInputChange = secondDown
                                while (true) {
                                    var tapMoved = false
                                    while (true) {
                                        val ev = awaitPointerEvent(PointerEventPass.Main)
                                        val ch = ev.changes.firstOrNull { it.id == currentTapDown.id }
                                        if (ch == null || !ch.pressed) break
                                        if ((ch.position - currentTapDown.position).getDistance() > touchSlop) {
                                            tapMoved = true
                                        }
                                    }
                                    if (!tapMoved) {
                                        val isForward = currentTapDown.position.x > size.width / 2f
                                        val totalSec = seekCb(isForward)
                                        seekNotice = SeekOverlay(
                                            isForward = isForward,
                                            seconds = totalSec
                                        )
                                    }
                                    val nextDown = withTimeoutOrNull(doubleTapTimeoutMs) {
                                        awaitFirstDown(requireUnconsumed = false)
                                    } ?: break
                                    if ((nextDown.position - currentTapDown.position).getDistance() > doubleTapSlop) {
                                        break
                                    }
                                    currentTapDown = nextDown
                                }
                            }
                        } finally {
                            if (holdingSpeed) {
                                holdSpeed?.invoke(false)
                            }
                        }
                    }
                }
        )

        // Side-docked Brightness HUD (CenterStart)
        AnimatedVisibility(
            visible = adjustment?.kind == Adjustment.BRIGHTNESS,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 20.dp)
        ) {
            adjustment?.takeIf { it.kind == Adjustment.BRIGHTNESS }?.let {
                SideAdjustmentHud(it)
            }
        }

        // Side-docked Volume HUD (CenterEnd, amber boost zone)
        AnimatedVisibility(
            visible = adjustment?.kind == Adjustment.VOLUME,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 20.dp)
        ) {
            adjustment?.takeIf { it.kind == Adjustment.VOLUME }?.let {
                SideAdjustmentHud(it)
            }
        }

        // Double-tap seek feedback pill
        AnimatedVisibility(
            visible = seekNotice != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(
                    if (seekNotice?.isForward == true) Alignment.CenterEnd else Alignment.CenterStart
                )
                .padding(horizontal = 28.dp)
        ) {
            seekNotice?.let { notice ->
                val accent = IplusTheme.palette.accentPrimary
                val pillShape = CraftShapes.Pill
                val label = if (notice.isForward) "+${notice.seconds}s ▶▶" else "◀◀ -${notice.seconds}s"
                Box(
                    modifier = Modifier
                        .clip(pillShape)
                        .background(Color.Black.copy(alpha = 0.85f))
                        .border(CraftSizes.Hairline, accent.copy(alpha = 0.45f), pillShape)
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = accent,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

private inline fun applyDragStep(
    onLeftHalf: Boolean,
    step: Float,
    brightness: Float,
    volume: Float,
    activity: Activity?,
    audioManager: AudioManager?,
    maxVolume: Int,
    onBrightness: (Float) -> Unit,
    onVolume: (Float) -> Unit,
    onBoost: (Int) -> Unit,
    onUnmute: () -> Unit,
    onHud: (AdjustmentLevel) -> Unit
) {
    if (onLeftHalf) {
        val next = (brightness + step).coerceIn(MIN_BRIGHTNESS, 1f)
        onBrightness(next)
        applyBrightness(activity, next)
        onHud(AdjustmentLevel(Adjustment.BRIGHTNESS, next))
    } else {
        val next = (volume + step).coerceIn(0f, 2.0f)
        onVolume(next)
        if (step > 0f) {
            onUnmute()
        }
        if (next <= 1.0f) {
            audioManager?.setStreamVolume(
                AudioManager.STREAM_MUSIC,
                (next * maxVolume).roundToInt(),
                0
            )
            onBoost(0)
        } else {
            audioManager?.setStreamVolume(
                AudioManager.STREAM_MUSIC,
                maxVolume,
                0
            )
            val boostMb = (2000.0 * kotlin.math.log10(next.toDouble())).roundToInt()
            onBoost(boostMb)
        }
        onHud(AdjustmentLevel(Adjustment.VOLUME, next))
    }
}

@Composable
private fun SideAdjustmentHud(adjustment: AdjustmentLevel) {
    val brightnessLabel = stringResource(Res.string.player_brightness)
    val volumeLabel = stringResource(Res.string.player_volume)
    val label = when (adjustment.kind) {
        Adjustment.BRIGHTNESS -> brightnessLabel
        Adjustment.VOLUME -> volumeLabel
    }
    val icon = when (adjustment.kind) {
        Adjustment.BRIGHTNESS -> when {
            adjustment.level <= MIN_BRIGHTNESS -> Icons.Filled.BrightnessLow
            adjustment.level <= HALF -> Icons.Filled.BrightnessMedium
            else -> Icons.Filled.BrightnessHigh
        }

        Adjustment.VOLUME -> when {
            adjustment.level <= 0f -> Icons.AutoMirrored.Filled.VolumeOff
            adjustment.level <= HALF -> Icons.AutoMirrored.Filled.VolumeDown
            else -> Icons.AutoMirrored.Filled.VolumeUp
        }
    }

    val isBoost = adjustment.kind == Adjustment.VOLUME && adjustment.level > 1.0f
    val hudShape = CraftShapes.Card
    val accent = IplusTheme.palette.accentPrimary
    val activeColor = if (isBoost) AMBER_BOOST else accent
    val percent = (adjustment.level * 100).roundToInt()

    Column(
        modifier = Modifier
            .clip(hudShape)
            .background(Color.Black.copy(alpha = 0.85f))
            .border(
                width = CraftSizes.Hairline,
                color = activeColor.copy(alpha = 0.45f),
                shape = hudShape
            )
            .padding(horizontal = 14.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = activeColor,
            modifier = Modifier.size(22.dp)
        )
        // Vertical gauge with amber boost segment for volume > 100%
        Box(
            modifier = Modifier
                .width(6.dp)
                .height(96.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(Color.White.copy(alpha = 0.16f)),
            contentAlignment = Alignment.BottomCenter
        ) {
            val fillFraction = if (adjustment.kind == Adjustment.VOLUME) {
                (adjustment.level / 2.0f).coerceIn(0f, 1f)
            } else {
                adjustment.level.coerceIn(0f, 1f)
            }
            Box(
                modifier = Modifier
                    .width(6.dp)
                    .height((96f * fillFraction).dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(activeColor)
            )
        }
        Text(
            text = if (isBoost) {
                stringResource(Res.string.player_boost_percent, percent)
            } else {
                "$percent%"
            },
            color = activeColor,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.labelMedium
        )
    }
}

internal fun normalizeSystemBrightness(rawValue: Int, maxBrightness: Int = 255): Float {
    if (rawValue <= 0) return MIN_BRIGHTNESS
    val scale = when {
        maxBrightness > 255 && rawValue <= maxBrightness -> maxBrightness.toFloat()
        rawValue <= 255 -> 255f
        rawValue <= 1023 -> 1023f
        rawValue <= 2047 -> 2047f
        rawValue <= 4095 -> 4095f
        else -> rawValue.toFloat()
    }
    return (rawValue / scale).coerceIn(MIN_BRIGHTNESS, 1f)
}

private fun currentVolume(audioManager: AudioManager?, maxVolume: Int): Float {
    val current = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0
    return (current.toFloat() / maxVolume).coerceIn(0f, 1f)
}

private fun systemBrightness(activity: Activity?): Float {
    val override = activity?.window?.attributes?.screenBrightness ?: -1f
    if (override >= 0f) return override.coerceIn(MIN_BRIGHTNESS, 1f)
    val resolver = activity?.contentResolver ?: return DEFAULT_BRIGHTNESS
    val value = runCatching {
        Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS)
    }.getOrNull() ?: return DEFAULT_BRIGHTNESS
    val maxSetting = runCatching {
        val res = Resources.getSystem()
        val id = res.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
        if (id != 0) res.getInteger(id) else 255
    }.getOrDefault(255)
    return normalizeSystemBrightness(value, maxSetting)
}

private fun applyBrightness(activity: Activity?, value: Float) {
    val window = activity?.window ?: return
    window.attributes = window.attributes.apply { screenBrightness = value }
}

private data class SeekOverlay(val isForward: Boolean, val seconds: Int)

private val AMBER_BOOST = Color(0xFFF59E0B)
private const val MIN_BRIGHTNESS = 0.01f
private const val DEFAULT_BRIGHTNESS = 0.5f
private const val HALF = 0.5f
private const val DRAG_SENSITIVITY = 1.2f
private const val HUD_TIMEOUT_MS = 900L
private const val SEEK_NOTICE_TIMEOUT_MS = 800L
