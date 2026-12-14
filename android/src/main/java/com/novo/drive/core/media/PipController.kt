package com.novo.drive.core.media

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.PackageManager
import android.util.Rational
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A FLAG_SECURE window shows as black in picture-in-picture, so app lock and screenshot blocking
 * withdraw the feature. State is tracked per Activity host so closing a standalone player cannot
 * clobber MainActivity's PiP state, and auto-PiP is blocked when playback is paused.
 */
class PipController internal constructor(private val supported: Boolean) {

    constructor(context: Context) : this(
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    )

    private val lock = Any()
    private val states = linkedMapOf<Any, ActivityPipState>()
    private val availableFlows = mutableMapOf<Any, MutableStateFlow<Boolean>>()
    private val inPipFlows = mutableMapOf<Any, MutableStateFlow<Boolean>>()
    private var activeHost: Any = DEFAULT_HOST

    private val _inPipMode = MutableStateFlow(false)
    val inPipMode: StateFlow<Boolean> = _inPipMode.asStateFlow()

    private val _available = MutableStateFlow(false)
    val available: StateFlow<Boolean> = _available.asStateFlow()

    fun setActiveHost(host: Any) {
        synchronized(lock) {
            activeHost = host
            states.getOrPut(host) { ActivityPipState() }
            refreshLocked(host)
        }
    }

    fun unregister(host: Any) {
        synchronized(lock) {
            states.remove(host)
            availableFlows.remove(host)
            inPipFlows.remove(host)
            if (activeHost == host) {
                activeHost = states.keys.lastOrNull() ?: DEFAULT_HOST
                refreshLocked(activeHost)
            }
        }
    }

    fun availableFor(host: Any): StateFlow<Boolean> = synchronized(lock) {
        availableFlows.getOrPut(host) {
            MutableStateFlow(states[host]?.canEnter(supported) == true)
        }.asStateFlow()
    }

    fun inPipModeFor(host: Any): StateFlow<Boolean> = synchronized(lock) {
        inPipFlows.getOrPut(host) {
            MutableStateFlow(states[host]?.inPipMode == true)
        }.asStateFlow()
    }

    /** Several composed pages publish here, so only the owner of the current ratio may clear it. */
    fun offerVideo(owner: Any, ratio: Rational?) {
        offerVideo(activeHost, owner, ratio, isPlaying = ratio != null)
    }

    fun offerVideo(host: Any, owner: Any, ratio: Rational?, isPlaying: Boolean = true) {
        synchronized(lock) {
            val current = states[host] ?: ActivityPipState()
            val updated = if (ratio == null) {
                if (current.owner != owner) return
                current.copy(owner = null, aspectRatio = null, isPlaying = false)
            } else {
                current.copy(owner = owner, aspectRatio = ratio, isPlaying = isPlaying)
            }
            states[host] = updated
            refreshLocked(host)
        }
    }

    fun setPlaying(host: Any, owner: Any, isPlaying: Boolean) {
        synchronized(lock) {
            val current = states[host] ?: return
            if (current.owner != owner) return
            states[host] = current.copy(isPlaying = isPlaying)
            refreshLocked(host)
        }
    }

    fun setSecureWindow(secure: Boolean) {
        setSecureWindow(activeHost, secure)
    }

    fun setSecureWindow(host: Any, secure: Boolean) {
        synchronized(lock) {
            val current = states[host] ?: ActivityPipState()
            states[host] = current.copy(secureWindow = secure)
            refreshLocked(host)
        }
    }

    fun onModeChanged(inPip: Boolean) {
        onModeChanged(activeHost, inPip)
    }

    fun onModeChanged(host: Any, inPip: Boolean) {
        synchronized(lock) {
            val current = states[host] ?: ActivityPipState()
            states[host] = current.copy(inPipMode = inPip)
            refreshLocked(host)
        }
    }

    fun canEnter(host: Any): Boolean = synchronized(lock) {
        states[host]?.canEnter(supported) == true
    }

    fun canAutoEnter(host: Any): Boolean = synchronized(lock) {
        states[host]?.canAutoEnter(supported) == true
    }

    fun enter(activity: Activity, auto: Boolean = false): Boolean {
        val ratio = synchronized(lock) {
            val state = states[activity] ?: return false
            val allowed = if (auto) state.canAutoEnter(supported) else state.canEnter(supported)
            if (!allowed) return false
            state.aspectRatio ?: return false
        }
        return runCatching {
            activity.enterPictureInPictureMode(
                PictureInPictureParams.Builder().setAspectRatio(ratio.clampedForPip()).build()
            )
        }.getOrDefault(false)
    }

    private fun refreshLocked(host: Any) {
        val state = states[host]
        val isAvail = state?.canEnter(supported) == true
        val isInPip = state?.inPipMode == true
        availableFlows[host]?.value = isAvail
        inPipFlows[host]?.value = isInPip
        if (host == activeHost) {
            _available.value = isAvail
            _inPipMode.value = isInPip
        }
    }

    internal data class ActivityPipState(
        val owner: Any? = null,
        val aspectRatio: Rational? = null,
        val isPlaying: Boolean = false,
        val secureWindow: Boolean = false,
        val inPipMode: Boolean = false
    ) {
        fun canEnter(supported: Boolean): Boolean =
            supported && !secureWindow && aspectRatio != null

        fun canAutoEnter(supported: Boolean): Boolean =
            canEnter(supported) && isPlaying
    }

    private companion object {
        val DEFAULT_HOST = Any()
    }
}

/** The system rejects anything outside 1:2.39 to 2.39:1 with an exception. */
private fun Rational.clampedForPip(): Rational {
    val value = numerator.toFloat() / denominator
    return when {
        value < MIN_PIP_RATIO -> Rational(100, 239)
        value > MAX_PIP_RATIO -> Rational(239, 100)
        else -> this
    }
}

private const val MIN_PIP_RATIO = 1f / 2.39f
private const val MAX_PIP_RATIO = 2.39f
