package io.github.benidrissa.lectio.app.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.benidrissa.lectio.app.LectioApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * The synchronisation that follows the app leaving the screen: where the reading stopped is sent to the person's Drive, so that
 * another device finds it. It is a job and not a plain coroutine because the system may end the process as soon as the app is no
 * longer in front; the job waits for a network, and runs even then.
 *
 * The system gives such a job about ten minutes. Sending a whole library takes longer: each book sent is kept, and what is left
 * goes with the next job, or while the app is open. A book that was being sent when the job was stopped starts again from its
 * first byte.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? LectioApplication ?: return Result.success()
        try {
            val sync = app.graph.synchronisation
            // The person may have turned the automatic synchronisation off, or unlinked the account, since this was planned.
            if (sync.wantsBackgroundPass()) sync.syncOnce()
        } catch (cancelled: CancellationException) {
            // The system stopped the job: it is told so. Otherwise the person disconnected the account while the pass ran, and
            // the job has simply nothing left to do.
            currentCoroutineContext().ensureActive()
        } catch (_: Exception) {
            // The next time the app is opened or left will do: a pass that fails is not worth a retry storm.
        }
        return Result.success()
    }
}

internal object SyncJobs {
    const val WORK_NAME = "drive-sync"

    /**
     * Plans one pass for as soon as a network is there. When one is already waiting, nothing is added: it has not started, and
     * will carry what the person read in the meantime. When one is running, this one follows it, for the same reason. Days
     * without a network thus leave one pass waiting, not one for each time the app was left.
     *
     * It asks WorkManager what is planned, which reads its database: not for the main thread.
     */
    fun plan(context: Context) {
        val manager =
            try {
                WorkManager.getInstance(context.applicationContext)
            } catch (_: IllegalStateException) {
                return
            }
        val waiting =
            try {
                manager.getWorkInfosForUniqueWork(WORK_NAME).get().any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
            } catch (_: Exception) {
                false
            }
        if (waiting) return
        val request =
            OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
        manager.enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
}
