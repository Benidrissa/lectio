package io.github.benidrissa.lectio.app.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import io.github.benidrissa.lectio.app.LectioApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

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
                // Building the engine can fail (the graph and Flux are built here, in a process the broadcast just started): the
                // notification is still removed.
                val planning = try { (app as? LectioApplication)?.nudges } catch (_: Exception) { null }
                handle(app, intent, planning)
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

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /**
         * Removes the notification first (the reader sees it go), then does what the action says, then removes it again in case a
         * reminder that was being shown meanwhile took its place. An unknown or missing action does nothing. Never throws.
         */
        internal suspend fun handle(context: Context, intent: Intent, planning: NudgePlanning?) {
            val action = intent.action
            if (action != ACTION_TONIGHT && action != ACTION_STOP) return
            val id = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
            remove(context, id)
            try {
                when (action) {
                    ACTION_TONIGHT -> planning?.skipTonight()
                    ACTION_STOP -> planning?.stopReminders()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The notification is going; the next planning will tell the rest.
            } finally {
                remove(context, id)
            }
        }

        private fun remove(context: Context, id: Int) {
            if (id < 0) return
            try { NotificationManagerCompat.from(context).cancel(id) } catch (_: Exception) { }
        }
    }
}
