package com.novo.drive.core.transfer

import com.novo.drive.core.network.NetworkMonitor
import com.novo.drive.core.network.NetworkStatus
import com.novo.drive.core.power.PowerMonitor
import com.novo.drive.data.local.dao.FileDao
import com.novo.drive.data.local.dao.TransferDao
import com.novo.drive.data.local.entity.TransferEntity
import com.novo.drive.domain.model.BackupState
import com.novo.drive.domain.model.TransferState
import com.novo.drive.domain.model.TransferType
import com.novo.drive.domain.model.UserPreferences
import com.novo.drive.domain.repository.SettingsRepository
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Transient failures retry with exponential backoff; rate limits wait the server-given delay. */
class TransferQueueDrainer(
    private val transferDao: TransferDao,
    private val fileDao: FileDao,
    private val transferExecutor: TransferExecutor,
    private val backupSessionTracker: BackupSessionTracker,
    private val settingsRepository: SettingsRepository,
    private val networkMonitor: NetworkMonitor,
    private val powerMonitor: PowerMonitor,
    private val backupResumeScheduler: BackupResumeScheduler
) {

    private val claimLock = Mutex()
    private val executing = mutableSetOf<String>()

    suspend fun drain(
        isStopped: () -> Boolean,
        onTerminalFailure: suspend (TransferEntity) -> Unit
    ): TransferDrainResult {
        var interrupted = false
        var backupsHeld = false

        coroutineScope {
            List(MAX_CONCURRENCY) { slot ->
                launch {
                    while (true) {
                        if (isStopped()) {
                            interrupted = true
                            return@launch
                        }
                        val prefs = settingsRepository.preferences.first()
                        if (slot >= concurrencyOf(prefs)) {
                            if (!awaitSlot(slot)) return@launch
                            continue
                        }
                        val status = networkMonitor.currentStatus()
                        val blocked = status == NetworkStatus.UNAVAILABLE ||
                                (status == NetworkStatus.METERED && !prefs.allowMeteredTransfers)
                        if (blocked) {
                            interrupted = true
                            return@launch
                        }
                        val hold = currentHold(prefs)
                        val next = claimNextQueued(includeBackups = hold == null)
                        if (next == null) {
                            if (hold != null && transferDao.hasQueued(TransferType.BACKUP)) {
                                backupsHeld = true
                            }
                            return@launch
                        }
                        try {
                            runTransfer(next, prefs.transferRetryCount, isStopped, onTerminalFailure)
                        } finally {
                            withContext(NonCancellable) {
                                claimLock.withLock { executing.remove(next) }
                            }
                        }
                    }
                }
            }.joinAll()
        }
        if (backupsHeld) scheduleResume()
        if (interrupted) {
            withContext(NonCancellable) { transferDao.requeueRunning() }
            return TransferDrainResult.INTERRUPTED
        }
        return TransferDrainResult.COMPLETED
    }

    suspend fun hasRunnableWork(): Boolean {
        val prefs = settingsRepository.preferences.first()
        val hold = currentHold(prefs)
        if (nextClaimable(includeBackups = hold == null) != null) return true
        if (hold != null && transferDao.hasQueued(TransferType.BACKUP)) scheduleResume()
        return false
    }

    private fun currentHold(prefs: UserPreferences) =
        BackupGate.hold(
            prefs = prefs,
            network = networkMonitor.currentStatus(),
            charging = powerMonitor.isCharging(),
            currentHour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        )

    private suspend fun scheduleResume() {
        val prefs = settingsRepository.preferences.first()
        backupResumeScheduler.resumeWhen(prefs.backupChargingOnly, prefs.backupWifiOnly)
    }

    internal fun concurrencyOf(prefs: UserPreferences): Int {
        if (prefs.isFamilyMember) return 1
        val base = prefs.transferConcurrency.coerceIn(1, MAX_CONCURRENCY)
        val safeCap = when {
            prefs.safeUploadSpeedKbps <= 0 -> MAX_CONCURRENCY
            prefs.safeUploadSpeedKbps <= 1024 -> 1
            prefs.safeUploadSpeedKbps <= 2048 -> 2
            else -> 3
        }
        return minOf(base, safeCap)
    }

    internal fun backoffSeconds(attempt: Int, retryAfterSeconds: Int?): Int =
        retryAfterSeconds
            ?: (BASE_BACKOFF_SECONDS shl (attempt - 1).coerceIn(0, 10))
                .coerceAtMost(MAX_BACKOFF_SECONDS)

    /**
     * Raising the setting wakes a parked slot at once; returns false once the queue drains so the
     * slot can finish.
     */
    private suspend fun awaitSlot(slot: Int): Boolean {
        val widened = withTimeoutOrNull(SLOT_WAIT_MS.milliseconds) {
            settingsRepository.preferences.first { slot < concurrencyOf(it) }
        }
        if (widened != null) return true
        val hold = currentHold(settingsRepository.preferences.first())
        return nextClaimable(includeBackups = hold == null) != null
    }

    private suspend fun nextClaimable(
        includeBackups: Boolean,
        skip: Set<String> = emptySet()
    ): TransferEntity? {
        val candidates = if (includeBackups) {
            transferDao.nextQueued(skip.size + 1)
        } else {
            transferDao.nextQueuedExcept(TransferType.BACKUP, skip.size + 1)
        }
        return candidates.firstOrNull { it.id !in skip }
    }

    private suspend fun claimNextQueued(includeBackups: Boolean): String? = claimLock.withLock {
        val next = nextClaimable(includeBackups, executing) ?: return@withLock null
        transferDao.setState(next.id, TransferState.RUNNING, System.currentTimeMillis())
        executing += next.id
        next.id
    }

    private suspend fun runTransfer(
        transferId: String,
        maxRetries: Int,
        isStopped: () -> Boolean,
        onTerminalFailure: suspend (TransferEntity) -> Unit
    ) {
        var attempt = 0
        while (true) {
            if (isStopped()) return
            val current = transferDao.byId(transferId) ?: return
            if (current.state != TransferState.RUNNING) return

            val outcome = try {
                transferExecutor.execute(current)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                TransferOutcome.Failed(e.message ?: "Transfer encountered an unexpected error.")
            }

            when (outcome) {
                is TransferOutcome.Completed -> {
                    refreshSession(current.backupSessionId)
                    return
                }

                is TransferOutcome.Paused -> {
                    markState(transferId, TransferState.PAUSED)
                    return
                }

                is TransferOutcome.Canceled -> {
                    markState(transferId, TransferState.CANCELLED)
                    refreshSession(current.backupSessionId)
                    return
                }

                is TransferOutcome.Failed -> {
                    attempt++
                    if (attempt > maxRetries) {
                        withContext(NonCancellable) {
                            transferDao.setFailed(
                                transferId,
                                TransferState.FAILED,
                                outcome.message,
                                System.currentTimeMillis()
                            )
                            current.fileId?.let { fileId ->
                                fileDao.setBackupStateIfLocalOnly(fileId, BackupState.FAILED)
                            }
                            onTerminalFailure(current)
                        }
                        refreshSession(current.backupSessionId)
                        return
                    }
                    val totalWaitMs = backoffSeconds(attempt, outcome.retryAfterSeconds) * 1000L
                    var waitedMs = 0L
                    while (waitedMs < totalWaitMs) {
                        if (isStopped()) return
                        val rowState = transferDao.byId(transferId)?.state
                        if (rowState != TransferState.RUNNING) {
                            if (rowState == TransferState.CANCELLED) {
                                refreshSession(current.backupSessionId)
                            }
                            return
                        }
                        val stepMs = minOf(BACKOFF_POLL_MS, totalWaitMs - waitedMs)
                        delay(stepMs.milliseconds)
                        waitedMs += stepMs
                    }
                }
            }
        }
    }

    private suspend fun refreshSession(sessionId: String?) {
        withContext(NonCancellable) { backupSessionTracker.refresh(sessionId) }
    }

    private suspend fun markState(transferId: String, state: TransferState) {
        withContext(NonCancellable) {
            transferDao.setState(transferId, state, System.currentTimeMillis())
        }
    }

    private companion object {
        const val MAX_CONCURRENCY = 6
        const val SLOT_WAIT_MS = 5_000L
        const val BASE_BACKOFF_SECONDS = 2
        const val MAX_BACKOFF_SECONDS = 300
        const val BACKOFF_POLL_MS = 50L
    }
}
