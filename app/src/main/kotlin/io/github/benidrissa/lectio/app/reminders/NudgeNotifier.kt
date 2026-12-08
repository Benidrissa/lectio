package io.github.benidrissa.lectio.app.reminders

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.github.benidrissa.lectio.app.MainActivity
import io.github.benidrissa.lectio.app.R
import io.github.benidrissa.lectio.app.incoming.IncomingIntents
import io.github.benidrissa.lectio.app.navigation.Routes
import io.github.benidrissa.lectio.feed.Nudge
import io.github.benidrissa.lectio.feed.NudgeChannel

/**
 * The notification of a reminder. Two channels, created when first needed, so that Android's settings can switch each off; no badge.
 * The lock screen shows only the generic text. The notification removes itself when the day of the game ends. Two actions, each one tap, each to a receiver that is not exported and is addressed
 * by its class.
 */
internal class AndroidNudgePoster(context: Context) : NudgePoster {
    private val app = context.applicationContext

    private fun ensureChannel(channel: NudgeChannel) {
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(channel.id) != null) return
        val (name, description) =
            when (channel) {
                NudgeChannel.APPOINTMENT -> R.string.app_nudge_channel_appointment to R.string.app_nudge_channel_appointment_description
                NudgeChannel.STREAK -> R.string.app_nudge_channel_streak to R.string.app_nudge_channel_streak_description
            }
        // Default importance, not low: a reminder at an hour the reader chose is meant to be noticed. Not the badge on the icon.
        val created = NotificationChannel(channel.id, app.getString(name), NotificationManager.IMPORTANCE_DEFAULT)
        created.description = app.getString(description)
        created.setShowBadge(false)
        manager.createNotificationChannel(created)
    }

    override fun canPost(channel: NudgeChannel): Boolean {
        if (!NotificationManagerCompat.from(app).areNotificationsEnabled()) return false
        val existing = app.getSystemService(NotificationManager::class.java)?.getNotificationChannel(channel.id)
        return existing == null || existing.importance != NotificationManager.IMPORTANCE_NONE
    }

    override fun post(nudge: Nudge) = show(nudge, null)

    override fun post(nudge: Nudge, life: NudgeLife) = show(nudge, life)

    override fun withdrawAll() {
        val manager = NotificationManagerCompat.from(app)
        for (channel in NudgeChannel.values()) manager.cancel(notificationId(channel))
    }

    @SuppressLint("MissingPermission")
    private fun show(nudge: Nudge, life: NudgeLife?) {
        ensureChannel(nudge.channel)
        if (!canPost(nudge.channel)) return
        val id = notificationId(nudge.channel)
        val title = app.getString(R.string.app_nudge_title)
        val open =
            Intent(app, MainActivity::class.java)
                .putExtra(IncomingIntents.EXTRA_TAB, Routes.FEED)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val tap = PendingIntent.getActivity(app, id, open, FLAGS)
        val lockScreen =
            NotificationCompat.Builder(app, nudge.channel.id)
                .setSmallIcon(R.drawable.app_ic_notification)
                .setColor(COLOR)
                .setContentTitle(title)
                .setContentText(nudge.lockScreenText)
                .build()
        val notification =
            NotificationCompat.Builder(app, nudge.channel.id)
                .setSmallIcon(R.drawable.app_ic_notification)
                .setColor(COLOR)
                .setContentTitle(title)
                .setContentText(nudge.text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(nudge.text))
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(lockScreen)
                .setAutoCancel(true)
                .setContentIntent(tap)
                .addAction(0, app.getString(R.string.app_nudge_action_tonight), action(NudgeActionReceiver.ACTION_TONIGHT, id, life?.day))
                .addAction(0, app.getString(R.string.app_nudge_action_stop), action(NudgeActionReceiver.ACTION_STOP, id, life?.day))
                .apply { if (life != null) setTimeoutAfter(life.timeoutMs) }
                .build()
        NotificationManagerCompat.from(app).notify(id, notification)
    }

    private fun action(name: String, notificationId: Int, day: Long?): PendingIntent {
        val intent =
            Intent(app, NudgeActionReceiver::class.java)
                .setAction(name)
                .putExtra(NudgeActionReceiver.EXTRA_NOTIFICATION_ID, notificationId)
        // The day of the reminder: "Pas ce soir" tapped on a notification left in the shade skips that day, not the day of the tap.
        if (day != null) intent.putExtra(NudgeActionReceiver.EXTRA_DAY, day)
        return PendingIntent.getBroadcast(app, notificationId * 10 + if (name == NudgeActionReceiver.ACTION_STOP) 1 else 0, intent, FLAGS)
    }

    companion object {
        private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        private const val COLOR = 0xFF1F5E7A.toInt()

        /** One notification a channel: a newer reminder of the same channel replaces the older one rather than piling up. */
        fun notificationId(channel: NudgeChannel): Int = if (channel == NudgeChannel.STREAK) 2102 else 2101
    }
}
