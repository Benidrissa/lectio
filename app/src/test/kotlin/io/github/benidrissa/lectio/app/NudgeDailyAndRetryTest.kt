package io.github.benidrissa.lectio.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.benidrissa.lectio.app.reminders.NudgeFireOutcome
import io.github.benidrissa.lectio.app.reminders.ReminderOutcome
import io.github.benidrissa.lectio.app.reminders.ReminderRunner
import io.github.benidrissa.lectio.app.reminders.WorkNudgeJobs
import io.github.benidrissa.lectio.app.reminders.fluxReplacesReviewReminder
import io.github.benidrissa.lectio.app.reminders.mayRetry
import io.github.benidrissa.lectio.feed.DayClock
import io.github.benidrissa.lectio.feed.NudgeKind
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FeedOffer
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.NudgeMode
import io.github.benidrissa.lectio.testing.FakeFeedService
import io.github.benidrissa.lectio.testing.FakeReviews
import io.github.benidrissa.lectio.testing.FakeSettings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.ZoneId

/** The daily planning job exists only while reminders can be sent; a reminder that could not read Flux has more tries; the old reminder. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NudgeDailyAndRetryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    // ---- the daily planning job ----

    @Test
    fun `a planning that finds reminders on makes sure the daily job exists, once however often it plans`() = runTest {
        val rig = NudgeRig()
        val jobs = DailyJobs()
        rig.planning = planningOf(rig, FakePoster(), jobs)
        rig.planning.plan()
        rig.planning.plan()
        assertTrue(jobs.dailyExists)
        assertEquals(0, jobs.dailyCancelled)
    }

    @Test
    fun `a planning that finds reminders off cancels it, whichever the switch`() = runTest {
        val cases: List<Pair<String, (NudgeRig) -> Unit>> =
            listOf(
                "master switch" to { it.settings.state.value = it.settings.state.value.copy(remindersEnabled = false) },
                "Flux off" to { it.service!!.preferences = it.service.preferences.copy(enabled = false) },
                "mode none" to { it.service!!.preferences = it.service.preferences.copy(nudges = NudgeMode.NONE) },
                "no Flux" to { it.planning = planningOf(it, FakePoster(), it.jobs as io.github.benidrissa.lectio.app.reminders.NudgeJobs, service = null) },
            )
        for ((name, case) in cases) {
            val rig = NudgeRig()
            val jobs = DailyJobs()
            rig.planning = planningOf(rig, FakePoster(), jobs)
            rig.planning.plan()
            assertTrue(name, jobs.dailyExists)
            case(rig)
            rig.planning = planningOf(rig, FakePoster(), jobs, service = if (name == "no Flux") null else rig.service)
            rig.planning.plan()
            assertFalse(name, jobs.dailyExists)
            assertTrue(name, jobs.current.isEmpty())
        }
    }

    @Test
    fun `there is no daily job for nothing while notifications cannot be posted`() = runTest {
        val rig = NudgeRig()
        val jobs = DailyJobs()
        rig.planning = planningOf(rig, FakePoster(allowed = false), jobs)
        rig.planning.plan()
        assertFalse(jobs.dailyExists)
        assertEquals(0, jobs.ensured)
    }

    @Test
    fun `a read that fails leaves the daily job as it is`() = runTest {
        val rig = NudgeRig()
        val jobs = DailyJobs()
        rig.planning = planningOf(rig, FakePoster(), jobs)
        rig.planning.plan()
        val inner = rig.service!!
        rig.planning = planningOf(rig, FakePoster(), jobs, service = object : FeedService by inner {
            override suspend fun prefs(): EngagementPrefs = throw IOException("unreadable")
        })
        val ensured = jobs.ensured
        rig.planning.plan()
        assertTrue(jobs.dailyExists)
        assertEquals(0, jobs.dailyCancelled)
        assertEquals(ensured, jobs.ensured)
    }

    @Test
    fun `the daily job of WorkManager is made once and cancelled when asked, without touching the reminders`() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val manager = WorkManager.getInstance(context)
        val jobs = WorkNudgeJobs(context)
        jobs.ensureDailyPlan()
        jobs.ensureDailyPlan()
        assertEquals(listOf(WorkInfo.State.ENQUEUED), manager.getWorkInfosForUniqueWork(WorkNudgeJobs.DAILY_PLAN).get().map { it.state })
        jobs.cancelDailyPlan()
        assertEquals(listOf(WorkInfo.State.CANCELLED), manager.getWorkInfosForUniqueWork(WorkNudgeJobs.DAILY_PLAN).get().map { it.state })
    }

    @Test
    fun `planning again and again schedules each reminder once, in WorkManager itself`() = runTest {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val manager = WorkManager.getInstance(context)
        val rig = NudgeRig()
        rig.planning = planningOf(rig, FakePoster(), WorkNudgeJobs(context))
        rig.planning.plan()
        val first = manager.getWorkInfosByTag(WorkNudgeJobs.TAG).get().filter { it.state == WorkInfo.State.ENQUEUED }.map { it.id }.toSet()
        assertTrue(first.isNotEmpty())
        rig.planning.plan()
        rig.planning.appSeen()
        rig.planning.plan()
        val after = manager.getWorkInfosByTag(WorkNudgeJobs.TAG).get().filter { it.state == WorkInfo.State.ENQUEUED }
        // appSeen records an opening, which may move a reminder; what matters is that nothing is there twice.
        assertEquals(after.size, after.map { info -> info.tags.first { it.startsWith("nudge-") && it != WorkNudgeJobs.TAG } }.toSet().size)
        assertEquals(1, manager.getWorkInfosForUniqueWork(WorkNudgeJobs.DAILY_PLAN).get().size)
    }

    // ---- a reminder that could not read Flux ----

    /** A service that cannot be read while [unreadable] is true. */
    private class Flaky(val inner: FakeFeedService, var unreadable: Boolean = false) : FeedService by inner {
        override suspend fun offer(now: Long): FeedOffer = if (unreadable) throw IOException("unreadable") else inner.offer(now)
    }

    @Test
    fun `a job that cannot read Flux has its try forgotten, and the next run shows the reminder`() = runTest {
        val rig = NudgeRig()
        val flaky = Flaky(rig.service!!)
        rig.planning = rig.build(flaky)
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        rig.now = planned.at
        flaky.unreadable = true
        assertEquals(NudgeFireOutcome.NO_DATA, rig.planning.fire(planned, mayRetry = true))
        assertTrue(rig.memory.attempted(rig.now).isEmpty())
        assertTrue(rig.poster.posted.isEmpty())
        flaky.unreadable = false
        assertEquals(NudgeFireOutcome.SHOWN, rig.planning.fire(planned, mayRetry = true))
        assertEquals(1, rig.poster.posted.size)
    }

    @Test
    fun `without a retry the attempt stays, as before, and other outcomes keep it too`() = runTest {
        val rig = NudgeRig()
        val flaky = Flaky(rig.service!!)
        rig.planning = rig.build(flaky)
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        rig.now = planned.at
        flaky.unreadable = true
        assertEquals(NudgeFireOutcome.NO_DATA, rig.planning.fire(planned))
        assertTrue((NudgeKind.APPOINTMENT to rig.today()) in rig.memory.attempted(rig.now))

        val silent = NudgeRig()
        silent.planning.plan()
        val other = silent.planned(NudgeKind.APPOINTMENT)!!
        silent.service!!.boardState.value = silent.service.boardState.value.copy(goalReached = true)
        silent.now = other.at
        assertEquals(NudgeFireOutcome.SILENT, silent.planning.fire(other, mayRetry = true))
        assertTrue((NudgeKind.APPOINTMENT to silent.today()) in silent.memory.attempted(silent.now))
    }

    @Test
    fun `the job may ask to come back twice, never a third time`() {
        assertTrue(mayRetry(0))
        assertTrue(mayRetry(1))
        assertFalse(mayRetry(2))
        assertFalse(mayRetry(7))
    }

    @Test
    fun `a Flux that stays unreadable ends after three runs, and the day is then used up`() = runTest {
        val rig = NudgeRig()
        val flaky = Flaky(rig.service!!)
        rig.planning = rig.build(flaky)
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        rig.now = planned.at
        flaky.unreadable = true
        // What WorkManager does with Result.retry(): run again, with the attempt count one higher, until the worker says success.
        var runs = 0
        var attempt = 0
        while (runs < 50) {
            runs++
            val allowed = mayRetry(attempt)
            val outcome = rig.planning.fire(planned, mayRetry = allowed)
            if (outcome == NudgeFireOutcome.NO_DATA && allowed) attempt++ else break
        }
        assertEquals(3, runs)
        assertTrue((NudgeKind.APPOINTMENT to rig.today()) in rig.memory.attempted(rig.now))
        // Flux is readable again: the day is used up, nothing is planned again for it, and nothing is shown.
        flaky.unreadable = false
        rig.planning.plan()
        assertTrue(rig.jobs.current.none { it.kind == NudgeKind.APPOINTMENT && DayClock.dayOf(it.at, rig.zone) == rig.today() })
        assertEquals(NudgeFireOutcome.ALREADY_TRIED, rig.planning.fire(planned, mayRetry = true))
        assertTrue(rig.poster.posted.isEmpty())
    }

    // ---- the older review reminder ----

    private class Notifier : io.github.benidrissa.lectio.app.reminders.ReminderNotifier {
        var posted = 0
        override fun canPost() = true
        override fun post(dueCount: Int) {
            posted++
        }
    }

    private class Memory : io.github.benidrissa.lectio.app.reminders.ReminderMemory {
        override var lastNotifiedDay: Long = Long.MIN_VALUE
    }

    private suspend fun oldReminder(replaces: suspend () -> Boolean): Pair<ReminderOutcome, Int> {
        val notifier = Notifier()
        val reviews = FakeReviews().also { it.seed(dueAt = 0) }
        val outcome =
            ReminderRunner(FakeSettings(AppSettings()), reviews, notifier, Memory(), clock = { DAY0 + 12 * HOUR_MS }, zone = { ZoneId.of("UTC") }, fluxReplaces = replaces).run()
        return outcome to notifier.posted
    }

    private val unreadable = object : FeedService by FakeFeedService() {
        override suspend fun prefs(): EngagementPrefs = throw IOException("unreadable")
    }

    @Test
    fun `when Flux cannot be read the copy of enabled kept for the start decides, so no old reminder comes after Aucun`() = runTest {
        // Flux is on as far as the start knows: its reminders replace the old one, which stays silent.
        assertTrue(fluxReplacesReviewReminder(unreadable, known = { true }))
        assertEquals(ReminderOutcome.REPLACED_BY_FLUX to 0, oldReminder { fluxReplacesReviewReminder(unreadable, known = { true }) })
        // Flux is off as far as the start knows: the old reminder behaves as before.
        assertFalse(fluxReplacesReviewReminder(unreadable, known = { false }))
        assertEquals(ReminderOutcome.POSTED to 1, oldReminder { fluxReplacesReviewReminder(unreadable, known = { false }) })
    }

    @Test
    fun `with no Flux at all the old reminder behaves as before, whatever is known`() = runTest {
        assertFalse(fluxReplacesReviewReminder(null, known = { true }))
        assertFalse(fluxReplacesReviewReminder(unreadable))
        assertEquals(ReminderOutcome.POSTED to 1, oldReminder { fluxReplacesReviewReminder(null) })
    }

    @Test
    fun `a readable Flux decides by itself, the copy is not looked at`() = runTest {
        val service = FakeFeedService()
        assertTrue(fluxReplacesReviewReminder(service, known = { false }))
        service.preferences = service.preferences.copy(enabled = false)
        assertFalse(fluxReplacesReviewReminder(service, known = { true }))
    }
}
