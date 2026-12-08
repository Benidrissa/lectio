package io.github.benidrissa.lectio.app.reminders

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import io.github.benidrissa.lectio.feed.Nudge
import io.github.benidrissa.lectio.feed.NudgeChannel
import io.github.benidrissa.lectio.feed.NudgeKind
import java.util.concurrent.TimeUnit

/**
 * The reminders as WorkManager jobs: one one-time job per reminder, delayed to its moment (no exact alarm, no extra permission; a
 * Samsung phone may be late, and the job re-checks with the planner when it wakes). A job is named after the kind and the moment, so
 * planning the same reminder twice keeps the job already waiting. Only jobs that are waiting are ever cancelled: the job that is
 * running (and that may be the one planning) is left alone.
 */
internal class WorkNudgeJobs(context: Context) : NudgeJobs {
    private val app = context.applicationContext

    private fun manager(): WorkManager? =
        try {
            WorkManager.getInstance(app)
        } catch (_: IllegalStateException) {
            null
        }

    override fun replace(nudges: List<Nudge>, now: Long) {
        val manager = manager() ?: return
        val wanted = nudges.associateBy { nameOf(it) }
        val waiting = waiting(manager)
        for ((id, name) in waiting) if (name !in wanted) manager.cancelWorkById(id)
        val kept = waiting.filter { it.second in wanted }.map { it.second }.toSet()
        for ((name, nudge) in wanted) {
            if (name in kept) continue
            manager.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request(nudge, name, now))
        }
    }

    override fun cancelAll() {
        val manager = manager() ?: return
        for ((id, _) in waiting(manager)) manager.cancelWorkById(id)
    }

    override fun ensureDailyPlan() = Companion.ensureDailyPlan(app)

    override fun cancelDailyPlan() {
        manager()?.cancelUniqueWork(DAILY_PLAN)
    }

    /** The jobs waiting to fire: their id and their name. */
    private fun waiting(manager: WorkManager) =
        manager.getWorkInfosByTag(TAG).get()
            .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
            .mapNotNull { info -> info.tags.firstOrNull { it.startsWith(NAME_PREFIX) }?.let { info.id to it } }

    companion object {
        const val TAG = "lectio-nudge"
        const val DAILY_PLAN = "nudge-daily-plan"
        private const val NAME_PREFIX = "nudge-"
        private const val KIND = "kind"
        private const val AT = "at"
        private const val TEXT = "text"
        private const val LOCK = "lock"
        private const val CHANNEL = "channel"
        private const val URGENT = "urgent"
        private const val RETRY_BACKOFF_MINUTES = 1L

        fun nameOf(nudge: Nudge): String = "$NAME_PREFIX${nudge.kind.name}-${nudge.at}"

        fun request(nudge: Nudge, name: String, now: Long): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<NudgeWorker>()
                .setInitialDelay(maxOf(0L, nudge.at - now), TimeUnit.MILLISECONDS)
                // A job that could not read Flux comes back (twice at most, see NudgeWorker); the planner's own tolerance bounds how late.
                .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_BACKOFF_MINUTES, TimeUnit.MINUTES)
                .setInputData(
                    Data.Builder()
                        .putString(KIND, nudge.kind.name)
                        .putLong(AT, nudge.at)
                        .putString(TEXT, nudge.text)
                        .putString(LOCK, nudge.lockScreenText)
                        .putString(CHANNEL, nudge.channel.name)
                        .putBoolean(URGENT, nudge.urgent)
                        .build(),
                )
                .addTag(TAG)
                .addTag(name)
                .build()

        /** The reminder a job carries, or null when the data is not what [request] wrote. */
        fun nudgeOf(data: Data): Nudge? {
            val kind = NudgeKind.values().firstOrNull { it.name == data.getString(KIND) } ?: return null
            val channel = NudgeChannel.values().firstOrNull { it.name == data.getString(CHANNEL) } ?: return null
            val at = data.getLong(AT, -1L).takeIf { it >= 0 } ?: return null
            return Nudge(kind, at, data.getString(TEXT).orEmpty(), data.getString(LOCK).orEmpty(), channel, data.getBoolean(URGENT, false))
        }

        /**
         * Makes sure the planning job exists: once a day it plans the days to come, so that a phone left alone keeps its reminders. It
         * is not tagged [TAG], so cancelling the reminders never cancels it; the planning cancels it itself (and makes it again) as
         * reminders cannot, or can, be sent.
         */
        fun ensureDailyPlan(context: Context) {
            val manager =
                try {
                    WorkManager.getInstance(context.applicationContext)
                } catch (_: IllegalStateException) {
                    return
                }
            val request = PeriodicWorkRequestBuilder<NudgePlanWorker>(24, TimeUnit.HOURS).build()
            manager.enqueueUniquePeriodicWork(DAILY_PLAN, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
