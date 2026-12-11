package io.github.benidrissa.lectio.app.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import io.github.benidrissa.lectio.app.MainActivity
import io.github.benidrissa.lectio.app.R
import io.github.benidrissa.lectio.model.SyncState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Keeps the app awake while the person is on Google's page, in the phone's browser, linking their account.
 *
 * Google's page ends by sending the browser back to an address on this phone, where the app listens. A phone is free to put to
 * sleep an app that has left the screen, and typing a password can take longer than the phone waits: asleep, the app would not
 * hear the browser come back. A service the person can see (a notification, for as long as the linking waits) is what Android
 * asks of an app that must stay awake. It does nothing else, and ends with the linking.
 */
class SyncLinkingService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (_: RuntimeException) {
            // Android refuses when the app has already left the screen. The linking goes on without the service: it then holds
            // for as long as the phone leaves the app alone, which is long enough for whoever answers within a minute or so.
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Android's own limit for a service of this kind, hours away from the ten minutes a linking waits: asked to stop, it stops. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    private fun notification(): Notification {
        ensureChannel()
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val tap = PendingIntent.getActivity(this, NOTIFICATION_ID, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.app_ic_notification)
            .setColor(COLOR)
            .setContentTitle(getString(R.string.app_sync_linking_title))
            .setContentText(getString(R.string.app_sync_linking_text))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(tap)
            .build()
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        // Low: it says what the app is doing, it asks for no attention.
        val channel = NotificationChannel(CHANNEL_ID, getString(R.string.app_sync_channel_name), NotificationManager.IMPORTANCE_LOW)
        channel.description = getString(R.string.app_sync_channel_description)
        channel.setShowBadge(false)
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "sync"
        const val NOTIFICATION_ID = 2201
        private const val COLOR = 0xFF1F5E7A.toInt()

        /**
         * The address the browser is sent to once the person has answered on Google's page: one that only this app opens (see
         * the manifest), so that it comes back to the front by itself. It carries nothing, and opening it does nothing else.
         */
        fun returnUrl(applicationId: String): String = "$applicationId:/connexion"

        /**
         * Follows [state] for as long as it is collected: the service starts when a linking begins to wait for the person's
         * answer, and stops when the linking is over, however it ended.
         */
        suspend fun follow(context: Context, state: Flow<SyncState>) {
            val app = context.applicationContext
            state.map { it.linking != null }.distinctUntilChanged().collect { waiting ->
                val service = Intent(app, SyncLinkingService::class.java)
                try {
                    if (waiting) app.startService(service) else app.stopService(service)
                } catch (_: RuntimeException) {
                    // The app is no longer in front and may not start a service: see onStartCommand.
                }
            }
        }
    }
}
