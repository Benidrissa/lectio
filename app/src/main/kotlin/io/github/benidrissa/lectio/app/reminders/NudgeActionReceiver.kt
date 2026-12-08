package io.github.benidrissa.lectio.app.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import io.github.benidrissa.lectio.app.LectioApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The two actions of a reminder, « Pas ce soir » and « Plus de rappels ». Not exported, addressed by class, started with immutable
 * pending intents. The work is done with `goAsync` and always finished.
 */
class NudgeActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending: PendingResult? = goAsync()
        scope.launch {
            try {
                // The reader sees the notification go at once, whatever else happens.
                remove(app, intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1))
                val started = SystemClock.elapsedRealtime()
                // Building the engine can fail, or be slow (the graph and Flux are built here, in a process the broadcast just
                // started): it is waited for a bounded time, and the notification is removed all the same.
                val engine = CompletableDeferred<NudgePlanning?>()
                scope.launch { engine.complete(try { (app as? LectioApplication)?.nudges } catch (_: Exception) { null }) }
                val planning = withTimeoutOrNull(WAIT_MS) { engine.await() }
                val left = (WAIT_MS - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(MIN_LEFT_MS)
                handle(app, intent, planning, left)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Nothing may escape into a scope that has no handler.
            } finally {
                pending?.finish()
            }
        }
    }

    internal companion object {
        const val ACTION_TONIGHT = "io.github.benidrissa.lectio.app.NUDGE_TONIGHT"
        const val ACTION_STOP = "io.github.benidrissa.lectio.app.NUDGE_STOP"
        const val EXTRA_NOTIFICATION_ID = "io.github.benidrissa.lectio.app.NUDGE_NOTIFICATION_ID"

        /** The day of the reminder (as the planner counts days), carried by the action. */
        const val EXTRA_DAY = "io.github.benidrissa.lectio.app.NUDGE_DAY"

        /** What the receiver waits for in all: `goAsync` gives about ten seconds, and it is always finished before. */
        const val WAIT_MS: Long = 8_000L
        private const val MIN_LEFT_MS: Long = 500L

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /**
         * Removes the notification first (the reader sees it go), then does what the action says for at most [timeoutMs] (a lock
         * held by a reminder that is being fired is not waited for: the mark of "Plus de rappels" is written first and holds), then
         * removes it again in case a reminder that was being shown meanwhile took its place. An unknown or missing action does
         * nothing. Never throws.
         */
        internal suspend fun handle(context: Context, intent: Intent, planning: NudgePlanning?, timeoutMs: Long = WAIT_MS) {
            val action = intent.action
            if (action != ACTION_TONIGHT && action != ACTION_STOP) return
            val id = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
            remove(context, id)
            try {
                withTimeoutOrNull(timeoutMs) {
                    when (action) {
                        ACTION_TONIGHT -> planning?.skipTonight(intent.getLongExtra(EXTRA_DAY, NO_DAY).takeIf { it != NO_DAY })
                        ACTION_STOP -> planning?.stopReminders()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The notification is going; the next planning will tell the rest.
            } finally {
                remove(context, id)
            }
        }

        private const val NO_DAY = Long.MIN_VALUE

        private fun remove(context: Context, id: Int) {
            if (id < 0) return
            try { NotificationManagerCompat.from(context).cancel(id) } catch (_: Exception) { }
        }
    }
}
