package com.novo.drive.desktop.transfer

import com.novo.drive.core.common.SafeLog
import com.novo.drive.core.dispatchers.DispatcherProvider
import com.novo.drive.core.telegram.TelegramSession
import com.novo.drive.core.transfer.TransferDrainResult
import com.novo.drive.core.transfer.TransferQueueDrainer
import com.novo.drive.core.transfer.TransferScheduler
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class DesktopTransferScheduler(
    private val drainer: TransferQueueDrainer,
    private val telegramSession: TelegramSession,
    dispatchers: DispatcherProvider
) : TransferScheduler {

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val draining = AtomicBoolean(false)
    private val pendingKick = AtomicBoolean(false)

    override fun kick(allowMetered: Boolean) {
        if (!scope.isActive) return
        pendingKick.set(true)
        if (!draining.compareAndSet(false, true)) return
        scope.launch {
            try {
                while (scope.isActive && pendingKick.getAndSet(false)) {
                    while (scope.isActive && drainer.hasRunnableWork()) {
                        if (!telegramSession.ensureReady()) {
                            SafeLog.w(TAG, "Telegram session not ready; retrying drain in ${RETRY_DELAY_SECONDS}s")
                            delay(RETRY_DELAY_SECONDS.seconds)
                            continue
                        }
                        val result = drainer.drain(
                            isStopped = { !scope.isActive },
                            onTerminalFailure = { }
                        )
                        if (result != TransferDrainResult.INTERRUPTED) break
                        delay(RETRY_DELAY_SECONDS.seconds)
                    }
                }
            } finally {
                draining.set(false)
                if (scope.isActive && pendingKick.get()) {
                    kick(allowMetered)
                }
            }
        }
    }

    override fun rekick(allowMetered: Boolean) {
        kick(allowMetered)
    }

    fun shutdown() {
        scope.cancel()
    }

    private companion object {
        const val TAG = "DesktopTransferScheduler"
        const val RETRY_DELAY_SECONDS = 15
    }
}
