package io.github.benidrissa.lectio.app

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.app.incoming.IncomingIntents
import io.github.benidrissa.lectio.app.navigation.Routes
import io.github.benidrissa.lectio.app.reminders.AndroidNudgePoster
import io.github.benidrissa.lectio.app.reminders.NudgeActionReceiver
import io.github.benidrissa.lectio.app.reminders.ReminderOutcome
import io.github.benidrissa.lectio.app.reminders.ReminderRunner
import io.github.benidrissa.lectio.app.reminders.fluxReplacesReviewReminder
import io.github.benidrissa.lectio.feed.DayClock
import io.github.benidrissa.lectio.feed.Nudge
import io.github.benidrissa.lectio.feed.NudgeChannel
import io.github.benidrissa.lectio.feed.NudgeKind
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.NudgeMode
import io.github.benidrissa.lectio.testing.FakeReviews
import io.github.benidrissa.lectio.testing.FakeSettings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NudgeNotificationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val poster = AndroidNudgePoster(context)
    private val text = "2 idées à raviver, quand vous voulez."

    private fun nudge(kind: NudgeKind = NudgeKind.APPOINTMENT, channel: NudgeChannel = NudgeChannel.APPOINTMENT) =
        Nudge(kind, 0, text, "Des idées à raviver", channel, false)

    private fun posted(): Notification = shadowOf(manager).allNotifications.single()

    @Test
    fun `the reminder is private, says its text, and its lock screen version says only the generic one`() {
        poster.post(nudge())
        val notification = posted()
        assertEquals("Flux", notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals(text, notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        assertEquals(NudgeChannel.APPOINTMENT.id, notification.channelId)
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        val public = notification.publicVersion
        assertNotNull(public)
        assertEquals("Des idées à raviver", public.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        assertEquals("Flux", public.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
    }

    @Test
    fun `a touch opens the app on the Flux tab`() {
        poster.post(nudge())
        val intent = shadowOf(posted().contentIntent).savedIntent
        assertEquals(Routes.FEED, intent.getStringExtra(IncomingIntents.EXTRA_TAB))
        assertEquals(MainActivity::class.java.name, intent.component?.className)
    }

    @Test
    fun `two actions, each to the receiver of the app by its class, with immutable pending intents`() {
        poster.post(nudge())
        val actions = posted().actions
        assertEquals(listOf("Pas ce soir", "Plus de rappels"), actions.map { it.title.toString() })
        assertEquals(
            listOf(NudgeActionReceiver.ACTION_TONIGHT, NudgeActionReceiver.ACTION_STOP),
            actions.map { shadowOf(it.actionIntent).savedIntent.action },
        )
        for (action in actions) {
            val shadow = shadowOf(action.actionIntent)
            assertTrue(shadow.isBroadcastIntent)
            assertEquals(NudgeActionReceiver::class.java.name, shadow.savedIntent.component?.className)
            assertEquals(context.packageName, shadow.savedIntent.component?.packageName)
            assertTrue(shadow.flags and PendingIntent.FLAG_IMMUTABLE != 0)
        }
    }

    @Test
    fun `the two channels have the ids of the planner, default importance and no badge`() {
        poster.post(nudge())
        poster.post(nudge(NudgeKind.STREAK_IN_DANGER, NudgeChannel.STREAK))
        for ((channel, name) in listOf(NudgeChannel.APPOINTMENT to "Rendez-vous", NudgeChannel.STREAK to "Série en danger")) {
            val created = manager.getNotificationChannel(channel.id)
            assertEquals(name, created.name.toString())
            assertEquals(NotificationManager.IMPORTANCE_DEFAULT, created.importance)
            assertFalse(created.canShowBadge())
            assertFalse(created.description.contains("une fois par jour"))
        }
        assertEquals(2, shadowOf(manager).allNotifications.size)
    }

    @Test
    fun `nothing is posted when notifications are switched off`() {
        shadowOf(manager).setNotificationsEnabled(false)
        assertFalse(poster.canPost(NudgeChannel.APPOINTMENT))
        poster.post(nudge())
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test
    fun `a channel switched off in the settings of Android stops its reminders only`() {
        poster.post(nudge())
        poster.post(nudge(NudgeKind.STREAK_IN_DANGER, NudgeChannel.STREAK))
        manager.getNotificationChannel(NudgeChannel.STREAK.id).importance = NotificationManager.IMPORTANCE_NONE
        assertFalse(poster.canPost(NudgeChannel.STREAK))
        assertTrue(poster.canPost(NudgeChannel.APPOINTMENT))
    }

    @Test
    fun `the receiver is not exported`() {
        val info = context.packageManager.getReceiverInfo(ComponentName(context, NudgeActionReceiver::class.java), 0)
        assertFalse(info.exported)
    }

    // ---- the actions, from the receiver down ----

    private fun action(name: String) =
        Intent(context, NudgeActionReceiver::class.java).setAction(name)
            .putExtra(NudgeActionReceiver.EXTRA_NOTIFICATION_ID, AndroidNudgePoster.notificationId(NudgeChannel.APPOINTMENT))

    @Test
    fun `Pas ce soir removes the notification, records today and plans nothing more for today`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        poster.post(nudge())
        NudgeActionReceiver.handle(context, action(NudgeActionReceiver.ACTION_TONIGHT), rig.planning)
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
        assertEquals(DayClock.dayOf(rig.now, ZoneId.of("UTC")), rig.memory.skippedDay)
        assertTrue(rig.jobs.current.none { DayClock.dayOf(it.at, ZoneId.of("UTC")) == rig.today() })
    }

    @Test
    fun `Plus de rappels removes the notification, writes none, cancels the jobs and the old reminder stays silent too`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        poster.post(nudge())
        NudgeActionReceiver.handle(context, action(NudgeActionReceiver.ACTION_STOP), rig.planning)
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
        assertEquals(NudgeMode.NONE, rig.service!!.preferences.nudges)
        assertTrue(rig.jobs.current.isEmpty())

        val reviews = FakeReviews().also { it.seed(dueAt = 0) }
        val runner =
            ReminderRunner(
                FakeSettings(AppSettings()), reviews, object : io.github.benidrissa.lectio.app.reminders.ReminderNotifier {
                    override fun canPost() = true
                    override fun post(dueCount: Int) = throw AssertionError("the old reminder must stay silent")
                },
                object : io.github.benidrissa.lectio.app.reminders.ReminderMemory { override var lastNotifiedDay = Long.MIN_VALUE },
                fluxReplaces = { fluxReplacesReviewReminder(rig.service) },
            )
        assertEquals(ReminderOutcome.REPLACED_BY_FLUX, runner.run())
    }

    @Test
    fun `an action with no engine still removes the notification and does not fail`() = runTest {
        poster.post(nudge())
        NudgeActionReceiver.handle(context, action(NudgeActionReceiver.ACTION_STOP), null)
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test
    fun `an unknown or missing action does nothing, and the notification stays`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        val planned = rig.jobs.current
        poster.post(nudge())
        val id = AndroidNudgePoster.notificationId(NudgeChannel.APPOINTMENT)
        NudgeActionReceiver.handle(context, Intent(context, NudgeActionReceiver::class.java).putExtra(NudgeActionReceiver.EXTRA_NOTIFICATION_ID, id), rig.planning)
        NudgeActionReceiver.handle(context, action("something.else"), rig.planning)
        NudgeActionReceiver.handle(context, Intent(NudgeActionReceiver.ACTION_STOP), null)
        assertEquals(1, shadowOf(manager).allNotifications.size)
        assertEquals(null, rig.memory.skippedDay)
        assertEquals(NudgeMode.DAILY_AND_STREAK, rig.service!!.preferences.nudges)
        assertEquals(planned, rig.jobs.current)
    }

    @Test
    fun `Plus de rappels cancels the jobs even when the preference cannot be written`() = runTest {
        val rig = NudgeRig()
        val inner = rig.service!!
        rig.planning =
            rig.build(object : io.github.benidrissa.lectio.model.FeedService by inner {
                override suspend fun updatePrefs(transform: (io.github.benidrissa.lectio.model.EngagementPrefs) -> io.github.benidrissa.lectio.model.EngagementPrefs) =
                    throw java.io.IOException("cannot write")
            })
        rig.planning.plan()
        poster.post(nudge())
        NudgeActionReceiver.handle(context, action(NudgeActionReceiver.ACTION_STOP), rig.planning)
        assertTrue(rig.jobs.current.isEmpty())
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test
    fun `the four actions of the two channels have four different request codes, and a new reminder alerts again`() {
        poster.post(nudge())
        poster.post(nudge(NudgeKind.STREAK_IN_DANGER, NudgeChannel.STREAK))
        val all = shadowOf(manager).allNotifications
        assertEquals(2, all.size)
        val codes = all.flatMap { n -> n.actions.map { shadowOf(it.actionIntent).requestCode } } + all.map { shadowOf(it.contentIntent).requestCode }
        assertEquals(codes.size, codes.toSet().size)
        for (n in all) assertEquals(0, n.flags and Notification.FLAG_ONLY_ALERT_ONCE)
        val ids = all.flatMap { n -> n.actions.map { shadowOf(it.actionIntent).savedIntent.getIntExtra(NudgeActionReceiver.EXTRA_NOTIFICATION_ID, -1) } }
        assertEquals(setOf(AndroidNudgePoster.notificationId(NudgeChannel.APPOINTMENT), AndroidNudgePoster.notificationId(NudgeChannel.STREAK)), ids.toSet())
    }
}
