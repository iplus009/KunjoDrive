package com.novo.drive.core.media

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.novo.drive.core.common.SafeLog
import com.novo.drive.presentation.MainActivity
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Media3 MediaSessionService backing Kunjo Drive's Audio Studio.
 * Exposes system media notification, lock-screen controls, and Bluetooth AVRCP transport actions
 * backed by the shared [AndroidIplusAudioPlayer] singleton.
 */
@UnstableApi
class KunjoAudioSessionService : MediaSessionService(), KoinComponent {

    private val audioPlayer: AndroidIplusAudioPlayer by inject()
    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = audioPlayer.ensurePlayer()
        val activityIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            activityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivity)
            .build()
        audioPlayer.registerSessionCallbacks {
            releaseSessionAndStop()
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        } else if (!audioPlayer.backgroundPlaybackEnabled) {
            audioPlayer.stopAudio()
            stopSelf()
        }
    }

    private fun releaseSessionAndStop() {
        mediaSession?.run {
            release()
            mediaSession = null
        }
        stopSelf()
    }

    override fun onDestroy() {
        audioPlayer.clearSessionCallbacks()
        mediaSession?.run {
            release()
            mediaSession = null
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "KunjoAudioSessionService"

        fun start(context: Context) {
            val intent = Intent(context, KunjoAudioSessionService::class.java)
            runCatching {
                context.startService(intent)
            }.onFailure {
                runCatching {
                    ContextCompat.startForegroundService(context, intent)
                }.onFailure { inner ->
                    SafeLog.w(TAG, "Failed to start audio session service: ${inner.message}")
                }
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, KunjoAudioSessionService::class.java))
            }
        }
    }
}
