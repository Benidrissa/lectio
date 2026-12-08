package io.github.benidrissa.lectio.app

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.app.reminders.NudgeActionReceiver
import io.github.benidrissa.lectio.app.reminders.NudgeFireOutcome
import io.github.benidrissa.lectio.app.reminders.ReplanningFeedService
import io.github.benidrissa.lectio.feed.NudgeKind
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.NudgeMode
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.IOException

/** « Plus de rappels » holds even when the preference cannot be written, and whatever is happening at that moment. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NudgeStopTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /** A service that cannot write while [writable] is false; [writes] counts the attempts. */
    private class Unwritable(val inner: FeedService, var writable: Boolean = false) : FeedService by inner {
        var writes = 0

        override suspend fun updatePrefs(transform: (EngagementPrefs) -> EngagementPrefs) {
            writes++
            if (!writable) throw IOException("cannot write")
            inner.updatePrefs(transform)
        }
    }

    private fun stop() = Intent(context, NudgeActionReceiver::class.java).setAction(NudgeActionReceiver.ACTION_STOP)
        .putExtra(NudgeActionReceiver.EXTRA_NOTIFICATION_ID, 2101)

    @Test
    fun `the stop is marked first, and while it is only a mark nothing is planned`() = runTest {
        val rig = NudgeRig()
        val service = Unwritable(rig.service!!)
        rig.planning = rig.build(service)
        rig.planning.plan()
        assertTrue(rig.jobs.current.isNotEmpty())
        rig.planning.stopReminders()
        assertTrue(rig.memory.stopRequested)
        assertEquals(NudgeMode.DAILY_AND_STREAK, rig.service.preferences.nudges)
        assertTrue(rig.jobs.current.isEmpty())
        // Planned again from anywhere (the opening, the daily job, the settings): still nothing, and the write is tried again.
        val before = service.writes
        rig.planning.plan()
        assertTrue(rig.jobs.current.isEmpty())
        assertTrue(service.writes > before)
    }

    @Test
    fun `a reminder planned before the stop stays silent while the mark holds`() = runTest {
        val rig = NudgeRig()
        val service = Unwritable(rig.service!!)
        rig.planning = rig.build(service)
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        rig.planning.stopReminders()
        rig.now = planned.at
        assertEquals(NudgeFireOutcome.SILENT, rig.planning.fire(planned))
        assertTrue(rig.poster.posted.isEmpty())
    }

    @Test
    fun `a stop that lands while a reminder is being fired is seen just before it is posted`() = runTest {
        val rig = NudgeRig()
        val poster = LifePoster()
        rig.planning = planningOf(rig, poster)
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        rig.now = planned.at
        // The reminder has read everything and agrees; "Plus de rappels" is tapped at that very moment.
        poster.onCanPost = { rig.memory.stopRequested = true }
        assertEquals(NudgeFireOutcome.SILENT, rig.planning.fire(planned))
        assertTrue(poster.posted.isEmpty())
    }

    @Test
    fun `the mark goes once the stored mode reads none, and the write is made again when the service recovers`() = runTest {
        val rig = NudgeRig()
        val service = Unwritable(rig.service!!)
        rig.planning = rig.build(service)
        rig.planning.stopReminders()
        assertTrue(rig.memory.stopRequested)
        service.writable = true
        rig.planning.plan()
        assertEquals(NudgeMode.NONE, rig.service.preferences.nudges)
        assertEquals(NudgeMode.NONE, rig.service.prefs().nudges)
        rig.planning.plan()
        assertFalse(rig.memory.stopRequested)
        // A mode chosen afterwards is not overwritten.
        rig.service.preferences = rig.service.preferences.copy(nudges = NudgeMode.DAILY)
        rig.planning.plan()
        assertEquals(NudgeMode.DAILY, rig.service.preferences.nudges)
        assertTrue(rig.jobs.current.isNotEmpty())
    }

    @Test
    fun `a stop that could be written leaves no mark`() = runTest {
        val rig = NudgeRig()
        rig.planning.stopReminders()
        assertFalse(rig.memory.stopRequested)
        assertEquals(NudgeMode.NONE, rig.service!!.preferences.nudges)
    }

    @Test
    fun `a mode chosen in the settings after a stop that was never written is not overwritten`() = runTest {
        val rig = NudgeRig()
        val service = Unwritable(rig.service!!)
        rig.planning = rig.build(service)
        rig.planning.stopReminders()
        assertTrue(rig.memory.stopRequested)
        service.writable = true
        // The settings page writes through the replanning service, which clears the mark before planning again.
        val replans = mutableListOf<Unit>()
        val settingsView = ReplanningFeedService(service, written = { rig.planning.preferencesChosen() }) { replans += Unit }
        settingsView.updatePrefs { it.copy(nudges = NudgeMode.DAILY) }
        assertFalse(rig.memory.stopRequested)
        rig.planning.plan()
        assertEquals(NudgeMode.DAILY, rig.service.preferences.nudges)
        assertEquals(1, replans.size)
    }

    @Test
    fun `a change of the settings that could not be written does not lift the stop`() = runTest {
        val rig = NudgeRig()
        val service = Unwritable(rig.service!!)
        rig.planning = rig.build(service)
        rig.planning.stopReminders()
        val settingsView = ReplanningFeedService(service, written = { rig.planning.preferencesChosen() }) { }
        assertTrue(runCatching { settingsView.updatePrefs { it.copy(quietEndHour = 9) } }.isFailure)
        assertTrue(rig.memory.stopRequested)
    }

    @Test
    fun `a change of the quiet hours that is written does not lift a stop that was never written`() = runTest {
        val rig = NudgeRig()
        val service = Unwritable(rig.service!!)
        rig.planning = rig.build(service)
        rig.planning.stopReminders()
        assertTrue(rig.memory.stopRequested)
        service.writable = true
        val settingsView = ReplanningFeedService(service, written = { rig.planning.preferencesChosen() }) { }
        settingsView.updatePrefs { it.copy(quietEndHour = 9) }
        assertTrue(rig.memory.stopRequested)
        rig.planning.plan()
        assertEquals(NudgeMode.NONE, rig.service.preferences.nudges)
    }

    @Test
    fun `the receiver gives up waiting after its bound, with the notification gone and the mark set`() = runTest {
        val rig = NudgeRig()
        val inner = rig.service!!
        // The write never comes back: whatever lock or I/O holds it, the receiver must finish.
        val hanging = object : FeedService by inner {
            override suspend fun updatePrefs(transform: (EngagementPrefs) -> EngagementPrefs) = awaitCancellation()
        }
        rig.planning = rig.build(hanging)
        NudgeActionReceiver.handle(context, stop(), rig.planning, timeoutMs = 200)
        assertTrue(rig.memory.stopRequested)
    }

    @Test
    fun `the receiver gives up waiting for a planning that holds the queue`() = runTest {
        val rig = NudgeRig()
        val inner = rig.service!!
        var hold = true
        val slow = object : FeedService by inner {
            override suspend fun prefs(): EngagementPrefs = if (hold) awaitCancellation() else inner.prefs()
        }
        rig.planning = rig.build(slow)
        val running = launch(start = CoroutineStart.UNDISPATCHED) { rig.planning.plan() }
        NudgeActionReceiver.handle(context, stop(), rig.planning, timeoutMs = 200)
        // The mode is written (outside the queue); the waiting jobs are not cancelled in time, but any that fires reads none.
        assertEquals(NudgeMode.NONE, rig.service.preferences.nudges)
        assertEquals(0, rig.jobs.cancelled)
        hold = false
        running.cancel()
    }

    @Test
    fun `the shade is emptied at once, before any wait`() = runTest {
        val rig = NudgeRig()
        val poster = LifePoster()
        val inner = rig.service!!
        val hanging = object : FeedService by inner {
            override suspend fun updatePrefs(transform: (EngagementPrefs) -> EngagementPrefs) = awaitCancellation()
        }
        rig.planning = planningOf(rig, poster, service = hanging)
        NudgeActionReceiver.handle(context, stop(), rig.planning, timeoutMs = 200)
        assertTrue(poster.withdrawn >= 1)
    }

    @Test
    fun `a mode chosen by the reader closes the question about fewer reminders`() = runTest {
        val rig = NudgeRig()
        rig.memory.fewerPending = true
        rig.planning.preferencesChosen()
        assertFalse(rig.memory.fewerPending)
    }

    @Test
    fun `the gate tells when the permission was answered, whatever asked for it`() {
        val gate = io.github.benidrissa.lectio.app.notifications.NotificationGate(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        var told = 0
        gate.onAnswered = { told++ }
        gate.answered()
        assertEquals(1, told)
    }
}
