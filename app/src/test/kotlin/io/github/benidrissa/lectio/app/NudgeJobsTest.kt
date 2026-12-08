package io.github.benidrissa.lectio.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.benidrissa.lectio.app.reminders.WorkNudgeJobs
import io.github.benidrissa.lectio.feed.Nudge
import io.github.benidrissa.lectio.feed.NudgeChannel
import io.github.benidrissa.lectio.feed.NudgeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The reminders as WorkManager jobs, with the test driver of WorkManager (nothing fires by itself). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NudgeJobsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var manager: WorkManager
    private val jobs = WorkNudgeJobs(context)
    private val now = System.currentTimeMillis()

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        manager = WorkManager.getInstance(context)
    }

    private fun nudge(kind: NudgeKind, afterHours: Int, channel: NudgeChannel = NudgeChannel.APPOINTMENT) =
        Nudge(kind, now + afterHours * HOUR_MS, "Une idée à raviver, quand vous voulez.", "Des idées à raviver", channel, kind == NudgeKind.STREAK_IN_DANGER)

    private fun waiting() =
        manager.getWorkInfosByTag(WorkNudgeJobs.TAG).get().filter { it.state == WorkInfo.State.ENQUEUED }

    @Test
    fun `a planned reminder is one job delayed to its moment`() {
        jobs.replace(listOf(nudge(NudgeKind.APPOINTMENT, 3)), now)
        val job = waiting().single()
        assertEquals(3 * HOUR_MS, job.initialDelayMillis)
    }

    @Test
    fun `a reminder already due has no delay`() {
        val due = nudge(NudgeKind.APPOINTMENT, -1)
        // The test driver runs a job without delay at once, so the request is looked at rather than a waiting job.
        assertEquals(0L, WorkNudgeJobs.request(due, WorkNudgeJobs.nameOf(due), now).workSpec.initialDelay)
    }

    @Test
    fun `planning the same reminder twice keeps one job, a changed plan replaces it`() {
        jobs.replace(listOf(nudge(NudgeKind.APPOINTMENT, 3)), now)
        val first = waiting().single().id
        jobs.replace(listOf(nudge(NudgeKind.APPOINTMENT, 3)), now)
        assertEquals(first, waiting().single().id)

        jobs.replace(listOf(nudge(NudgeKind.APPOINTMENT, 4), nudge(NudgeKind.STREAK_IN_DANGER, 6, NudgeChannel.STREAK)), now)
        assertEquals(setOf(4 * HOUR_MS, 6 * HOUR_MS), waiting().map { it.initialDelayMillis }.toSet())
        assertEquals(WorkInfo.State.CANCELLED, manager.getWorkInfoById(first).get()!!.state)
    }

    @Test
    fun `an empty plan and cancelAll leave no waiting job, but not the daily planning`() {
        WorkNudgeJobs.ensureDailyPlan(context)
        jobs.replace(listOf(nudge(NudgeKind.APPOINTMENT, 3)), now)
        jobs.replace(emptyList(), now)
        assertTrue(waiting().isEmpty())
        jobs.replace(listOf(nudge(NudgeKind.APPOINTMENT, 3)), now)
        jobs.cancelAll()
        assertTrue(waiting().isEmpty())
        val daily = manager.getWorkInfosForUniqueWork(WorkNudgeJobs.DAILY_PLAN).get()
        assertEquals(listOf(WorkInfo.State.ENQUEUED), daily.map { it.state })
    }

    @Test
    fun `the reminder travels through the job data`() {
        val original = nudge(NudgeKind.STREAK_IN_DANGER, 2, NudgeChannel.STREAK)
        val request = WorkNudgeJobs.request(original, WorkNudgeJobs.nameOf(original), now)
        assertEquals(original, WorkNudgeJobs.nudgeOf(request.workSpec.input))
        assertNotNull(request.tags.firstOrNull { it == WorkNudgeJobs.TAG })
    }
}
