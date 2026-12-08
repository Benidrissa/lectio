package io.github.benidrissa.lectio.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.app.reminders.NudgeFireOutcome
import io.github.benidrissa.lectio.app.reminders.ReplanningFeedService
import io.github.benidrissa.lectio.app.reminders.fluxReplacesReviewReminder
import io.github.benidrissa.lectio.feed.DayClock
import io.github.benidrissa.lectio.feed.NudgeInput
import io.github.benidrissa.lectio.feed.NudgeKind
import io.github.benidrissa.lectio.feed.NudgePlanner
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.NudgeMode
import io.github.benidrissa.lectio.testing.FakeFeedService
import io.github.benidrissa.lectio.testing.FeedSamples
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.ZoneId

/** What the Android side gives the planner and what it does with the answer. The rules themselves are tested with the planner. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NudgePlanningTest {
    // ---- planning ----

    @Test
    fun `the reminders the planner returns are the ones planned, each at its moment`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        val appointment = rig.planned(NudgeKind.APPOINTMENT)
        assertNotNull(appointment)
        assertEquals(rig.at(18), appointment!!.at)
        assertEquals(rig.at(20), rig.planned(NudgeKind.STREAK_IN_DANGER)?.at)
        assertEquals(rig.jobs.lastNow, rig.now)
    }

    @Test
    fun `a change of the reminder hour replaces the plan`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        rig.settings.update { it.copy(reminderHour = 16) }
        rig.planning.plan()
        assertEquals(listOf(rig.at(16)), rig.jobs.current.filter { it.kind == NudgeKind.APPOINTMENT && it.at < rig.at(24) }.map { it.at })
    }

    @Test
    fun `nothing stays planned when the master switch is off, the mode is none, Flux is off or absent`() = runTest {
        val cases: List<(NudgeRig) -> Unit> =
            listOf(
                { it.settings.state.value = it.settings.state.value.copy(remindersEnabled = false) },
                { it.service!!.preferences = it.service.preferences.copy(nudges = NudgeMode.NONE) },
                { it.service!!.preferences = it.service.preferences.copy(enabled = false) },
                { it.planning = it.build(null) },
            )
        for (case in cases) {
            val rig = NudgeRig()
            rig.planning.plan()
            assertTrue(rig.jobs.current.isNotEmpty())
            case(rig)
            rig.planning.plan()
            assertTrue(rig.jobs.current.isEmpty())
        }
    }

    @Test
    fun `nothing is planned without the board, nor when reading fails`() = runTest {
        val never = object : FeedService by FakeFeedService() {
            override val board: Flow<io.github.benidrissa.lectio.model.Scoreboard> = MutableSharedFlow()
        }
        val noBoard = NudgeRig()
        noBoard.planning = noBoard.build(never)
        noBoard.planning.plan()
        assertTrue(noBoard.jobs.current.isEmpty())

        val broken = NudgeRig()
        broken.planning = broken.build(object : FeedService by FakeFeedService() {
            override suspend fun offer(now: Long) = throw IOException("unreadable")
        })
        broken.planning.plan()
        assertTrue(broken.jobs.current.isEmpty())
    }

    @Test
    fun `what is planned stays when Flux cannot be read just now`() = runTest {
        val rig = NudgeRig()
        val inner = rig.service!!
        var unreadable = false
        rig.planning =
            rig.build(
                object : FeedService by inner {
                    override suspend fun offer(now: Long) = if (unreadable) throw IOException("unreadable") else inner.offer(now)
                },
            )
        rig.planning.plan()
        val planned = rig.jobs.current
        assertTrue(planned.isNotEmpty())
        // A slow start, a database that does not open: the plan is neither replaced nor cancelled; each reminder asks again when
        // it fires.
        unreadable = true
        rig.planning.plan()
        assertEquals(planned, rig.jobs.current)
        assertEquals(0, rig.jobs.cancelled)
    }

    @Test
    fun `nothing is planned while notifications cannot be posted`() = runTest {
        val rig = NudgeRig()
        rig.poster.allowed = false
        rig.planning.plan()
        assertTrue(rig.jobs.current.isEmpty())
    }

    // ---- firing ----

    @Test
    fun `at its moment a reminder is shown with the text of that moment and remembered`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        rig.now = planned.at
        assertEquals(NudgeFireOutcome.SHOWN, rig.planning.fire(planned))
        val shown = rig.poster.posted.single()
        assertEquals(NudgeKind.APPOINTMENT, shown.kind)
        assertEquals(planned.channel, shown.channel)
        assertEquals(NudgePlanner.LOCK_SCREEN_TEXT, shown.lockScreenText)
        assertEquals(listOf(NudgeKind.APPOINTMENT), rig.memory.shown(rig.now).map { it.kind })
        assertEquals(rig.today(), rig.service!!.preferences.lastNudgeDay)
    }

    @Test
    fun `the text is the one of the moment of firing, not of the planning`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        rig.service!!.states = rig.service.states + rig.service.states.map { it.copy(factIdOf("b")) }
        rig.now = planned.at
        rig.planning.fire(planned)
        assertTrue(rig.poster.posted.single().text.startsWith("2"))
    }

    @Test
    fun `silence when the goal was reached meanwhile`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        rig.service!!.boardState.value = FeedSamples.board().copy(goalReached = true, todayPoints = 24)
        rig.now = planned.at
        assertEquals(NudgeFireOutcome.SILENT, rig.planning.fire(planned))
        assertTrue(rig.poster.posted.isEmpty())
    }

    @Test
    fun `silence during a pause`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        rig.service!!.preferences = rig.service.preferences.copy(pausedUntil = rig.at(18) + 3 * 24 * HOUR_MS)
        rig.now = planned.at
        assertEquals(NudgeFireOutcome.SILENT, rig.planning.fire(planned))
        assertTrue(rig.poster.posted.isEmpty())
    }

    @Test
    fun `silence in quiet hours after the zone moved, and when late`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        // Planned for 18:00 in Greenwich; the phone now reads 23:00 for the same moment.
        rig.zone = ZoneId.of("Asia/Karachi")
        rig.now = planned.at
        assertEquals(NudgeFireOutcome.SILENT, rig.planning.fire(planned))
        assertTrue(rig.poster.posted.isEmpty())

        val late = NudgeRig()
        late.planning.plan()
        val other = late.planned(NudgeKind.APPOINTMENT)!!
        late.now = other.at + 5 * HOUR_MS
        assertEquals(NudgeFireOutcome.SILENT, late.planning.fire(other))
        assertTrue(late.poster.posted.isEmpty())
    }

    @Test
    fun `silence when the permission is gone, and the attempt is remembered`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        rig.poster.allowed = false
        rig.now = planned.at
        assertEquals(NudgeFireOutcome.NOT_ALLOWED, rig.planning.fire(planned))
        assertTrue(rig.poster.posted.isEmpty())
        assertTrue(rig.memory.shown(rig.now).isEmpty())
        assertTrue((NudgeKind.APPOINTMENT to rig.today()) in rig.memory.attempted(rig.now))
    }

    // ---- no loop ----

    @Test
    fun `a reminder that fired is never planned again that day, shown or not`() = runTest {
        for (allowedAtFire in listOf(true, false)) {
            val rig = NudgeRig()
            rig.planning.plan()
            val planned = rig.planned(NudgeKind.APPOINTMENT)!!
            rig.now = planned.at
            rig.poster.allowed = allowedAtFire
            rig.planning.fire(planned)
            // The permission comes back (or never left): the planner would still answer "due now".
            rig.poster.allowed = true
            rig.planning.plan()
            val again = rig.jobs.current.filter { it.kind == NudgeKind.APPOINTMENT && DayClock.dayOf(it.at, rig.zone) == rig.today() }
            assertTrue("allowedAtFire=$allowedAtFire", again.isEmpty())
        }
    }

    @Test
    fun `the planner alone would plan the same reminder again, which is what the attempts prevent`() = runTest {
        val rig = NudgeRig(startAt = DAY0 + 18 * HOUR_MS)
        rig.planning.plan()
        assertNotNull(rig.planned(NudgeKind.APPOINTMENT))
        rig.memory.recordAttempt(NudgeKind.APPOINTMENT, rig.today(), rig.now)
        rig.planning.plan()
        assertNull(rig.jobs.current.firstOrNull { it.kind == NudgeKind.APPOINTMENT && DayClock.dayOf(it.at, rig.zone) == rig.today() })
    }

    @Test
    fun `once the reminder of the hour was attempted, no other wording of it is planned that day`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        val appointment = rig.planned(NudgeKind.APPOINTMENT)!!
        // It fires and cannot be shown.
        rig.poster.allowed = false
        rig.now = appointment.at
        assertEquals(NudgeFireOutcome.NOT_ALLOWED, rig.planning.fire(appointment))
        rig.poster.allowed = true
        // The level is now one idea away: the planner would word the reminder of the hour as "almost there". It is still the
        // reminder of that hour, already attempted today.
        rig.service!!.boardState.value = rig.service.boardState.value.copy(toNextLevel = 1)
        rig.now = appointment.at + 60_000
        val input = NudgeInput(rig.service.preferences, true, 18, rig.service.boardState.value, rig.service.states, rig.memory.history(rig.now), rig.zone)
        assertEquals(NudgeKind.ALMOST_THERE, NudgePlanner.next(rig.now, input).first { it.at < rig.at(24) }.kind)
        rig.planning.plan()
        assertTrue(rig.jobs.current.none { it.at < rig.at(24) && it.kind != NudgeKind.STREAK_IN_DANGER })
    }

    @Test
    fun `the same job firing twice shows once`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        rig.now = planned.at
        assertEquals(NudgeFireOutcome.SHOWN, rig.planning.fire(planned))
        assertEquals(NudgeFireOutcome.ALREADY_TRIED, rig.planning.fire(planned))
        assertEquals(1, rig.poster.posted.size)
    }

    @Test
    fun `nothing is planned at all after a fire while notifications cannot be posted`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        rig.now = planned.at
        rig.poster.allowed = false
        rig.planning.fire(planned)
        assertTrue(rig.jobs.current.isEmpty())
    }

    // ---- the actions ----

    @Test
    fun `Pas ce soir records today and nothing more is planned for today`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        assertTrue(rig.jobs.current.any { DayClock.dayOf(it.at, rig.zone) == rig.today() })
        rig.planning.skipTonight()
        assertEquals(rig.today(), rig.memory.skippedDay)
        assertTrue(rig.jobs.current.none { DayClock.dayOf(it.at, rig.zone) == rig.today() })
    }

    @Test
    fun `Plus de rappels writes none and cancels the jobs`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        rig.planning.stopReminders()
        assertEquals(NudgeMode.NONE, rig.service!!.preferences.nudges)
        assertTrue(rig.jobs.current.isEmpty())
        assertEquals(1, rig.jobs.cancelled)
        // Planned again from anywhere, still nothing.
        rig.planning.plan()
        assertTrue(rig.jobs.current.isEmpty())
    }

    // ---- ignored reminders ----

    private suspend fun shownAtSix(rig: NudgeRig) {
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        rig.now = planned.at
        rig.planning.fire(planned)
        assertEquals(1, rig.poster.posted.size)
    }

    @Test
    fun `a reminder without an opening for 24 hours counts once as ignored`() = runTest {
        val rig = NudgeRig()
        shownAtSix(rig)
        rig.now += 23 * HOUR_MS
        rig.planning.plan()
        assertEquals(0, rig.service!!.preferences.ignoredNudges)
        rig.now += 2 * HOUR_MS
        rig.planning.plan()
        rig.planning.plan()
        assertEquals(1, rig.service.preferences.ignoredNudges)
    }

    @Test
    fun `an opening after a reminder brings the count back to zero`() = runTest {
        val rig = NudgeRig()
        rig.service!!.preferences = rig.service.preferences.copy(ignoredNudges = 2)
        shownAtSix(rig)
        rig.now += HOUR_MS
        rig.planning.appSeen()
        assertEquals(0, rig.service.preferences.ignoredNudges)
    }

    @Test
    fun `the app being seen is remembered for the planner`() = runTest {
        val rig = NudgeRig()
        rig.planning.appSeen()
        assertEquals(rig.now, rig.memory.history(rig.now).lastOpenAt)
    }

    // ---- the settings ----

    @Test
    fun `a change of the preferences made in the settings plans again at once, even when the write fails`() = runTest {
        val inner = FakeFeedService()
        var replans = 0
        val service = ReplanningFeedService(inner) { replans++ }
        service.updatePrefs { it.copy(nudges = NudgeMode.DAILY) }
        assertEquals(NudgeMode.DAILY, inner.preferences.nudges)
        assertEquals(1, replans)
        val failing = ReplanningFeedService(object : FeedService by inner {
            override suspend fun updatePrefs(transform: (io.github.benidrissa.lectio.model.EngagementPrefs) -> io.github.benidrissa.lectio.model.EngagementPrefs) =
                throw IOException("unwritable")
        }) { replans++ }
        assertTrue(runCatching { failing.updatePrefs { it } }.isFailure)
        assertEquals(2, replans)
    }

    // ---- the old reminder ----

    @Test
    fun `the review reminder is replaced when Flux is on, whatever the mode, and not otherwise`() = runTest {
        val service = FakeFeedService()
        assertTrue(fluxReplacesReviewReminder(service))
        service.preferences = service.preferences.copy(nudges = NudgeMode.NONE)
        assertTrue(fluxReplacesReviewReminder(service))
        service.preferences = service.preferences.copy(enabled = false)
        assertFalse(fluxReplacesReviewReminder(service))
        assertFalse(fluxReplacesReviewReminder(null))
        val unreadable = object : FeedService by FakeFeedService() {
            override suspend fun prefs() = throw IOException("unreadable")
        }
        assertFalse(fluxReplacesReviewReminder(unreadable))
    }

    private fun factIdOf(value: String) = io.github.benidrissa.lectio.model.FactId(value)
}
