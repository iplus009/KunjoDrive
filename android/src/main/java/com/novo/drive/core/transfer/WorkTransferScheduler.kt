package com.novo.drive.core.transfer

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.util.UUID

class WorkTransferScheduler(
    private val context: Context
) : TransferScheduler {

    /**
     * A request keeps its constraints for life, so anything not running is replaced, or Wi-Fi only
     * work would keep waiting after mobile data is allowed. While work is running, new kicks are
     * chained with APPEND_OR_REPLACE so finishing drains do not drop newly queued items, and any
     * already-queued follow-up with outdated constraints is updated in-place.
     */
    override fun kick(allowMetered: Boolean) {
        schedule(allowMetered = allowMetered, expedited = true)
    }

    override fun rekick(allowMetered: Boolean) {
        schedule(allowMetered = allowMetered, expedited = false)
    }

    private fun schedule(allowMetered: Boolean, expedited: Boolean) {
        val workManager = WorkManager.getInstance(context)
        val pending = workManager.getWorkInfosForUniqueWork(TransferQueueWorker.UNIQUE_NAME)
        pending.addListener(
            {
                val infos = runCatching { pending.get() }.getOrNull()
                if (infos == null) {
                    enqueue(workManager, allowMetered, ExistingWorkPolicy.APPEND_OR_REPLACE, expedited)
                    return@addListener
                }
                val running = infos.any { it.state == WorkInfo.State.RUNNING }
                if (!running) {
                    enqueue(workManager, allowMetered, ExistingWorkPolicy.REPLACE, expedited)
                    return@addListener
                }
                val desiredNetworkType = networkTypeFor(allowMetered)
                val queued = infos.firstOrNull {
                    it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED
                }
                when {
                    queued == null -> {
                        enqueue(workManager, allowMetered, ExistingWorkPolicy.APPEND_OR_REPLACE, expedited)
                    }
                    queued.constraints.requiredNetworkType != desiredNetworkType -> {
                        workManager.updateWork(buildRequest(allowMetered, expedited, id = queued.id))
                    }
                }
            },
            Runnable::run
        )
    }

    private fun enqueue(
        workManager: WorkManager,
        allowMetered: Boolean,
        policy: ExistingWorkPolicy,
        expedited: Boolean
    ) {
        workManager.enqueueUniqueWork(
            TransferQueueWorker.UNIQUE_NAME,
            policy,
            buildRequest(allowMetered, expedited)
        )
    }

    private fun buildRequest(
        allowMetered: Boolean,
        expedited: Boolean,
        id: UUID? = null
    ) = OneTimeWorkRequestBuilder<TransferQueueWorker>()
        .apply { if (id != null) setId(id) }
        .setConstraints(
            Constraints.Builder()
                .setRequiredNetworkType(networkTypeFor(allowMetered))
                .build()
        )
        .apply {
            if (expedited) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        .build()

    private fun networkTypeFor(allowMetered: Boolean): NetworkType =
        if (allowMetered) NetworkType.CONNECTED else NetworkType.UNMETERED
}
