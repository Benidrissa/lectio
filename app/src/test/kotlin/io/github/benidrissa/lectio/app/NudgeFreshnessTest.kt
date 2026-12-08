package io.github.benidrissa.lectio.app

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.app.reminders.AndroidNudgePoster
import io.github.benidrissa.lectio.app.reminders.NudgeActionReceiver
import io.github.benidrissa.lectio.app.reminders.NudgeFireOutcome
import io.github.benidrissa.lectio.app.reminders.NudgeLife
import io.github.benidrissa.lectio.feed.DayClock
import io.github.benidrissa.lectio.feed.Nudge
import io.github.benidrissa.lectio.feed.NudgeChannel
import io.github.benidrissa.lectio.feed.NudgeKind
import io.github.benidrissa.lectio.model.NudgeMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime

/** A reminder does not outlive its truth, and none is shown while the reader is in the app. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NudgeFreshnessTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val real = AndroidNudgePoster(context)

    private fun nudge(channel: NudgeChannel) =
        Nudge(if (channel == NudgeChannel.STREAK) NudgeKind.STREAK_IN_DANGER else NudgeKind.APPOINTMENT, 0, "2 idées à raviver.", "Des idées à raviver", channel, false)

    private fun action(name: String, channel: NudgeChannel = NudgeChannel.APPOINTMENT, day: Long? = null) =
        Intent(context, NudgeActionReceiver::class.java).setAction(name)
            .putExtra(NudgeActionReceiver.EXTRA_NOTIFICATION_ID, AndroidNudgePoster.notificationId(channel))
            .also { if (day != null) it.putExtra(NudgeActionReceiver.EXTRA_DAY, day) }

    private fun ms(zone: String, y: Int, mo: Int, d: Int, h: Int, mi: Int = 0) = ZonedDateTime.of(y, mo, d, h, mi, 0, 0, ZoneId.of(zone)).toInstant().toEpochMilli()

    // ---- the notification lives until the day of the game ends ----

    @Test
    fun `a reminder lives until the next 04 00 of the zone, evening or small hours`() {
        val utc = ZoneId.of("UTC")
        assertEquals(7 * HOUR_MS, NudgeLife.at(DAY0 + 21 * HOUR_MS, utc).timeoutMs)
        // After midnight the day of the game is still the evening's.
        assertEquals(2 * HOUR_MS, NudgeLife.at(DAY0 + 2 * HOUR_MS, utc).timeoutMs)
        assertEquals(DayClock.dayOf(DAY0 + 2 * HOUR_MS, utc), NudgeLife.at(DAY0 + 2 * HOUR_MS, utc).day)
        // At 04:00 exactly a new day begins: a whole day.
        assertEquals(24 * HOUR_MS, NudgeLife.at(DAY0 + 4 * HOUR_MS, utc).timeoutMs)
        // The zone of the phone: 21:00 in Paris on the night the clocks go back is 7 hours before 04:00 plus the extra hour.
        val paris = "Europe/Paris"
        assertEquals(8 * HOUR_MS, NudgeLife.at(ms(paris, 2026, 10, 24, 21), ZoneId.of(paris)).timeoutMs)
        assertEquals(6 * HOUR_MS, NudgeLife.at(ms(paris, 2026, 3, 28, 21), ZoneId.of(paris)).timeoutMs)
    }

    @Test
    fun `both notifications take their timeout and the day of the reminder`() {
        val life = NudgeLife(7 * HOUR_MS, 12345L)
        real.post(nudge(NudgeChannel.APPOINTMENT), life)
        real.post(nudge(NudgeChannel.STREAK), life)
        val all = shadowOf(manager).allNotifications
        assertEquals(2, all.size)
        for (n in all) {
            assertEquals(7 * HOUR_MS, n.timeoutAfter)
            for (a in n.actions) assertEquals(12345L, shadowOf(a.actionIntent).savedIntent.getLongExtra(NudgeActionReceiver.EXTRA_DAY, -1))
        }
    }

    @Test
    fun `a reminder shown by the planning carries the life of its moment in the zone of the phone`() = runTest {
        val rig = NudgeRig()
        val poster = LifePoster()
        rig.planning = planningOf(rig, poster)
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        rig.now = planned.at
        assertEquals(NudgeFireOutcome.SHOWN, rig.planning.fire(planned))
        val (_, life) = poster.posted.single()
        assertEquals(NudgeLife.at(rig.now, rig.zone), life)
        assertEquals(10 * HOUR_MS, life!!.timeoutMs)
        assertEquals(rig.today(), life.day)
    }

    // ---- the shade is emptied ----

    @Test
    fun `coming to the app removes both notifications`() = runTest {
        val rig = NudgeRig()
        rig.planning = planningOf(rig, real)
        real.post(nudge(NudgeChannel.APPOINTMENT))
        real.post(nudge(NudgeChannel.STREAK))
        assertEquals(2, shadowOf(manager).allNotifications.size)
        rig.planning.appSeen()
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test
    fun `Plus de rappels removes both channels, not only the one that was tapped`() = runTest {
        val rig = NudgeRig()
        rig.planning = planningOf(rig, real)
        rig.planning.plan()
        real.post(nudge(NudgeChannel.APPOINTMENT))
        real.post(nudge(NudgeChannel.STREAK))
        NudgeActionReceiver.handle(context, action(NudgeActionReceiver.ACTION_STOP, NudgeChannel.STREAK), rig.planning)
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
        assertEquals(NudgeMode.NONE, rig.service!!.preferences.nudges)
    }

    @Test
    fun `a planning that finds the reminders off removes what is in the shade`() = runTest {
        val cases: List<(NudgeRig) -> Unit> =
            listOf(
                { it.settings.state.value = it.settings.state.value.copy(remindersEnabled = false) },
                { it.service!!.preferences = it.service.preferences.copy(enabled = false) },
                { it.service!!.preferences = it.service.preferences.copy(nudges = NudgeMode.NONE) },
            )
        for (case in cases) {
            val rig = NudgeRig()
            rig.planning = planningOf(rig, real)
            real.post(nudge(NudgeChannel.APPOINTMENT))
            real.post(nudge(NudgeChannel.STREAK))
            rig.planning.plan()
            assertEquals("reminders on: the shade is left alone", 2, shadowOf(manager).allNotifications.size)
            case(rig)
            rig.planning.plan()
            assertTrue(shadowOf(manager).allNotifications.isEmpty())
        }
    }

    // ---- "Pas ce soir" skips the day of the reminder ----

    @Test
    fun `Pas ce soir on a notification left from yesterday does not silence today`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        val yesterday = rig.today() - 1
        real.post(nudge(NudgeChannel.APPOINTMENT))
        NudgeActionReceiver.handle(context, action(NudgeActionReceiver.ACTION_TONIGHT, day = yesterday), rig.planning)
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
        assertEquals(yesterday, rig.memory.skippedDay)
        assertTrue(rig.jobs.current.any { DayClock.dayOf(it.at, rig.zone) == rig.today() })
    }

    @Test
    fun `Pas ce soir on the notification of today skips today, and an older day never takes its place`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        NudgeActionReceiver.handle(context, action(NudgeActionReceiver.ACTION_TONIGHT, day = rig.today()), rig.planning)
        assertEquals(rig.today(), rig.memory.skippedDay)
        assertTrue(rig.jobs.current.none { DayClock.dayOf(it.at, rig.zone) == rig.today() })
        NudgeActionReceiver.handle(context, action(NudgeActionReceiver.ACTION_TONIGHT, day = rig.today() - 1), rig.planning)
        assertEquals(rig.today(), rig.memory.skippedDay)
    }

    @Test
    fun `Pas ce soir carries the day of the reminder in its intent`() {
        real.post(nudge(NudgeChannel.APPOINTMENT), NudgeLife(HOUR_MS, 777L))
        val tonight = shadowOf(manager).allNotifications.single().actions.first()
        assertEquals(777L, shadowOf(tonight.actionIntent).savedIntent.getLongExtra(NudgeActionReceiver.EXTRA_DAY, -1))
    }

    // ---- nothing while the reader is in the app ----

    @Test
    fun `a job that fires while the app is in front shows nothing, records an opening and keeps its attempt`() = runTest {
        val rig = NudgeRig()
        val poster = LifePoster()
        var inFront = false
        rig.planning = planningOf(rig, poster, foreground = { inFront })
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        rig.now = planned.at
        inFront = true
        assertEquals(NudgeFireOutcome.APP_OPEN, rig.planning.fire(planned))
        assertTrue(poster.posted.isEmpty())
        assertEquals(rig.now, rig.memory.history(rig.now).lastOpenAt)
        assertTrue((NudgeKind.APPOINTMENT to rig.today()) in rig.memory.attempted(rig.now))
        // The attempt holds: the same job does not get a second go once the reader leaves.
        inFront = false
        assertEquals(NudgeFireOutcome.ALREADY_TRIED, rig.planning.fire(planned))
        assertTrue(poster.posted.isEmpty())
    }

    @Test
    fun `the reader arriving while the data is read still stops the reminder`() = runTest {
        val rig = NudgeRig()
        val poster = LifePoster()
        var inFront = false
        rig.planning = planningOf(rig, poster, foreground = { inFront })
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        rig.now = planned.at
        // The last look before showing asks the poster whether it can post: the reader comes in at that moment.
        poster.onCanPost = { inFront = true }
        assertEquals(NudgeFireOutcome.APP_OPEN, rig.planning.fire(planned))
        assertTrue(poster.posted.isEmpty())
        assertNull(rig.memory.shown(rig.now).firstOrNull())
    }
}
