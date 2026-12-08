package io.github.benidrissa.lectio.app.reminders

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.benidrissa.lectio.app.LectioApplication
import io.github.benidrissa.lectio.app.MainActivity
import io.github.benidrissa.lectio.app.R
import io.github.benidrissa.lectio.app.incoming.IncomingIntents
import io.github.benidrissa.lectio.app.navigation.Routes
import kotlinx.coroutines.CancellationException
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

internal class PreferencesReminderMemory(context: Context) : ReminderMemory {
    private val prefs = context.applicationContext.getSharedPreferences("lectio_reminders", Context.MODE_PRIVATE)

    override var lastNotifiedDay: Long
        get() = prefs.getLong(KEY_LAST_DAY, Long.MIN_VALUE)
        set(value) {
            prefs.edit().putLong(KEY_LAST_DAY, value).apply()
        }

    private companion object {
        const val KEY_LAST_DAY = "last_notified_day"
    }
}

/** The notification of the day: a low-importance channel, one line, a touch opens the Reviews tab. */
internal class AndroidReminderNotifier(context: Context) : ReminderNotifier {
    private val app = context.applicationContext

    private fun ensureChannel() {
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel =
            NotificationChannel(CHANNEL_ID, app.getString(R.string.app_reminder_channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                description = app.getString(R.string.app_reminder_channel_description)
                setShowBadge(false)
            }
        manager.createNotificationChannel(channel)
    }

    override fun canPost(): Boolean {
        if (!NotificationManagerCompat.from(app).areNotificationsEnabled()) return false
        val channel = app.getSystemService(NotificationManager::class.java)?.getNotificationChannel(CHANNEL_ID)
        return channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    @SuppressLint("MissingPermission")
    override fun post(dueCount: Int) {
        ensureChannel()
        if (!canPost()) return
        val open =
            Intent(app, MainActivity::class.java)
                .putExtra(IncomingIntents.EXTRA_TAB, Routes.REVIEWS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val tap = PendingIntent.getActivity(app, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification =
            NotificationCompat.Builder(app, CHANNEL_ID)
                .setSmallIcon(R.drawable.app_ic_notification)
                .setColor(0xFF1F5E7A.toInt())
                .setContentTitle(app.getString(R.string.app_reminder_title))
                .setContentText(app.resources.getQuantityString(R.plurals.app_reminder_text, dueCount, dueCount))
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setContentIntent(tap)
                .build()
        NotificationManagerCompat.from(app).notify(NOTIFICATION_ID, notification)
    }

    companion object {
        const val CHANNEL_ID = "reviews"
        const val NOTIFICATION_ID = 2001
    }
}

/** The daily job. It lives in the app's process, which gives it the graph (settings and cards). */
class ReviewReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? LectioApplication ?: return Result.success()
        return try {
            ReminderRunner(
                app.graph.settings,
                app.graph.reviews,
                AndroidReminderNotifier(app),
                PreferencesReminderMemory(app),
                fluxReplaces = { fluxReplacesReviewReminder(app.feed.service, known = { app.feed.startPrefs()?.enabled }) },
            ).run()
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A reminder that did not show is not worth a retry storm: tomorrow's run will do.
            Result.success()
        }
    }
}

internal object ReviewReminders {
    const val WORK_NAME = "review-reminder"

    /**
     * Plans the daily job near [hour] o'clock, or cancels it when reminders are off. Called whenever the hour or the switch changes
     * and when the app starts, so the job always lands on the next occurrence of the hour.
     */
    fun plan(context: Context, enabled: Boolean, hour: Int, now: ZonedDateTime = ZonedDateTime.now()) {
        val manager =
            try {
                WorkManager.getInstance(context.applicationContext)
            } catch (_: IllegalStateException) {
                return
            }
        if (!enabled) {
            manager.cancelUniqueWork(WORK_NAME)
            return
        }
        val request =
            PeriodicWorkRequestBuilder<ReviewReminderWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(ReminderTiming.delayUntilHour(now, hour), TimeUnit.MILLISECONDS)
                .build()
        manager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE, request)
    }
}
