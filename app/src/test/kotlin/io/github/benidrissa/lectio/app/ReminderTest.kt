package io.github.benidrissa.lectio.app

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.benidrissa.lectio.app.reminders.AndroidReminderNotifier
import io.github.benidrissa.lectio.app.reminders.ReminderMemory
import io.github.benidrissa.lectio.app.reminders.ReminderNotifier
import io.github.benidrissa.lectio.app.reminders.ReminderOutcome
import io.github.benidrissa.lectio.app.reminders.ReminderRunner
import io.github.benidrissa.lectio.app.reminders.ReminderTiming
import io.github.benidrissa.lectio.app.reminders.ReviewReminders
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.testing.FakeReviews
import io.github.benidrissa.lectio.testing.FakeSettings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReminderTest {
    private class FakeNotifier(var allowed: Boolean = true) : ReminderNotifier {
        val posted = mutableListOf<Int>()

        override fun canPost() = allowed

        override fun post(dueCount: Int) {
            posted += dueCount
        }
    }

    private class FakeMemory : ReminderMemory {
        override var lastNotifiedDay: Long = Long.MIN_VALUE
    }

    private val utc = ZoneId.of("UTC")
    private val noon = 1_800_000_000_000L / 86_400_000L * 86_400_000L + 12 * 3_600_000L
    private val notifier = FakeNotifier()
    private val memory = FakeMemory()
    private val reviews = FakeReviews()
    private var now = noon

    private fun runner(settings: AppSettings = AppSettings()) =
        ReminderRunner(FakeSettings(settings), reviews, notifier, memory, clock = { now }, zone = { utc })

    // ---- when the job posts ---------------------------------------------------------------------------------------------------

    @Test
    fun `it posts one notification with the number of cards when cards are due`() = runTest {
        reviews.seed(dueAt = 0)
        assertEquals(ReminderOutcome.POSTED, runner().run())
        assertEquals(listOf(reviews.all.value.size), notifier.posted)
    }

    @Test
    fun `it posts nothing when nothing is due`() = runTest {
        reviews.seed(dueAt = Long.MAX_VALUE)
        assertEquals(ReminderOutcome.NOTHING_DUE, runner().run())
        assertTrue(notifier.posted.isEmpty())
        assertEquals(Long.MIN_VALUE, memory.lastNotifiedDay)
    }

    @Test
    fun `it posts nothing when there are no cards at all`() = runTest {
        assertEquals(ReminderOutcome.NOTHING_DUE, runner().run())
        assertTrue(notifier.posted.isEmpty())
    }

    @Test
    fun `it posts nothing when the reminders are switched off`() = runTest {
        reviews.seed(dueAt = 0)
        assertEquals(ReminderOutcome.REMINDERS_OFF, runner(AppSettings(remindersEnabled = false)).run())
        assertTrue(notifier.posted.isEmpty())
    }

    @Test
    fun `it posts nothing when notifications are not allowed`() = runTest {
        reviews.seed(dueAt = 0)
        notifier.allowed = false
        assertEquals(ReminderOutcome.NOT_ALLOWED, runner().run())
        assertTrue(notifier.posted.isEmpty())
    }

    @Test
    fun `it never posts twice in a day, and posts again the next day`() = runTest {
        reviews.seed(dueAt = 0)
        assertEquals(ReminderOutcome.POSTED, runner().run())
        now += 3_600_000L
        assertEquals(ReminderOutcome.ALREADY_TODAY, runner().run())
        now += 86_400_000L
        assertEquals(ReminderOutcome.POSTED, runner().run())
        assertEquals(2, notifier.posted.size)
    }

    // ---- when the job runs ----------------------------------------------------------------------------------------------------

    @Test
    fun `the job is planned for the next time the clock shows the chosen hour`() {
        val paris = ZoneId.of("Europe/Paris")
        val morning = ZonedDateTime.of(2026, 12, 7, 10, 30, 0, 0, paris)
        assertEquals(7 * 3_600_000L + 30 * 60_000L, ReminderTiming.delayUntilHour(morning, 18))
        val evening = ZonedDateTime.of(2026, 12, 7, 19, 0, 0, 0, paris)
        assertEquals(23 * 3_600_000L, ReminderTiming.delayUntilHour(evening, 18))
        val exactly = ZonedDateTime.of(2026, 12, 7, 18, 0, 0, 0, paris)
        assertEquals(24 * 3_600_000L, ReminderTiming.delayUntilHour(exactly, 18))
    }

    @Test
    fun `planning enqueues one daily job and switching off cancels it`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val manager = WorkManager.getInstance(context)

        ReviewReminders.plan(context, enabled = true, hour = 18)
        ReviewReminders.plan(context, enabled = true, hour = 20)
        val planned = manager.getWorkInfosForUniqueWork(ReviewReminders.WORK_NAME).get()
        assertEquals(listOf(WorkInfo.State.ENQUEUED), planned.filter { it.state == WorkInfo.State.ENQUEUED }.map { it.state })

        ReviewReminders.plan(context, enabled = false, hour = 20)
        val after = manager.getWorkInfosForUniqueWork(ReviewReminders.WORK_NAME).get()
        assertTrue(after.none { it.state == WorkInfo.State.ENQUEUED })
    }

    // ---- the notification itself ----------------------------------------------------------------------------------------------

    @Test
    fun `the notification is discreet, says how many cards, and opens the app`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(NotificationManager::class.java)
        AndroidReminderNotifier(context).post(3)

        val posted = shadowOf(manager).allNotifications
        assertEquals(1, posted.size)
        val notification = posted.single()
        assertEquals("Révisions du jour", notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals("3 fiches à revoir", notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        assertNotNull(notification.contentIntent)
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(AndroidReminderNotifier.CHANNEL_ID)?.importance)

        AndroidReminderNotifier(context).post(1)
        assertEquals("1 fiche à revoir", shadowOf(manager).allNotifications.last().extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        // The same notification is replaced: one a day at most, never a pile.
        assertEquals(1, shadowOf(manager).allNotifications.size)
    }
}
