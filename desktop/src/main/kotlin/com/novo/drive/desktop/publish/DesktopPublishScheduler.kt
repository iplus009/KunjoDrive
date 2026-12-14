package com.novo.drive.desktop.publish

import com.novo.drive.core.dispatchers.DispatcherProvider
import com.novo.drive.core.publish.PublishOutboxDrainer
import com.novo.drive.core.publish.PublishScheduler
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class DesktopPublishScheduler(
    private val drainer: PublishOutboxDrainer,
    dispatchers: DispatcherProvider
) : PublishScheduler {

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val draining = AtomicBoolean(false)
    private val pendingKick = AtomicBoolean(false)

    override fun kick() {
        if (!scope.isActive) return
        pendingKick.set(true)
        if (!draining.compareAndSet(false, true)) return
        scope.launch {
            try {
                while (scope.isActive && pendingKick.getAndSet(false)) {
                    var attempts = 0
                    while (scope.isActive &&
                        !drainer.drain(isStopped = { !scope.isActive }) &&
                        attempts++ < MAX_ATTEMPTS
                    ) {
                        delay(RETRY_DELAY_SECONDS.seconds)
                    }
                }
            } finally {
                draining.set(false)
                if (scope.isActive && pendingKick.get()) {
                    kick()
                }
            }
        }
    }

    fun shutdown() {
        scope.cancel()
    }

    private companion object {
        const val RETRY_DELAY_SECONDS = 30
        const val MAX_ATTEMPTS = 10
    }
}
