package io.github.benidrissa.lectio.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.feed.DayClock
import io.github.benidrissa.lectio.feed.Nudge
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.testing.FakeFeedService
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.IOException

/** A phone that runs every job due as soon as it is planned: the sequence plan, fire, plan again must come to an end. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NudgeLoopTest {
    /** Plans, then fires what is due now, again and again; returns how many jobs ran before nothing was due. */
    private suspend fun runUntilQuiet(rig: NudgeRig, limit: Int = 40): Int {
        var fired = 0
        rig.planning.plan()
        while (fired < limit) {
            val due: Nudge = rig.jobs.current.firstOrNull { it.at <= rig.now } ?: return fired
            rig.jobs.current = rig.jobs.current - due
            rig.planning.fire(due)
            fired++
        }
        return fired
    }

    @Test
    fun `a reminder due now fires once and the chain ends`() = runTest {
        val rig = NudgeRig(startAt = DAY0 + 18 * HOUR_MS)
        val fired = runUntilQuiet(rig)
        assertEquals(1, fired)
        assertEquals(1, rig.poster.posted.size)
    }

    @Test
    fun `a reminder that stays silent is not tried again either`() = runTest {
        val rig = NudgeRig(startAt = DAY0 + 18 * HOUR_MS)
        // Allowed at planning, gone at firing: the permission is checked per call, so switch it off after the first.
        rig.planning.plan()
        val due = rig.jobs.current.first { it.at <= rig.now }
        rig.poster.allowed = false
        rig.planning.fire(due)
        rig.poster.allowed = true
        val fired = runUntilQuiet(rig)
        assertTrue("fired $fired times", fired <= 1)
        assertTrue(rig.poster.posted.size <= 1)
    }

    @Test
    fun `a service whose writes fail cannot make a reminder fire twice`() = runTest {
        val rig = NudgeRig(startAt = DAY0 + 18 * HOUR_MS)
        val inner = FakeFeedService().also { it.states = rig.service!!.states }
        rig.planning =
            rig.build(object : FeedService by inner {
                override suspend fun updatePrefs(transform: (io.github.benidrissa.lectio.model.EngagementPrefs) -> io.github.benidrissa.lectio.model.EngagementPrefs) =
                    throw IOException("cannot write")
            })
        val fired = runUntilQuiet(rig)
        assertTrue("fired $fired times", fired <= 2)
        assertTrue("posted ${rig.poster.posted.size}", rig.poster.posted.size <= 1)
        assertTrue(rig.jobs.current.none { DayClock.dayOf(it.at, rig.zone) == rig.today() && it.kind == io.github.benidrissa.lectio.feed.NudgeKind.APPOINTMENT })
    }
}
