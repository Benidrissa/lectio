package io.github.benidrissa.lectio.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.feed.DayClock
import io.github.benidrissa.lectio.feed.NudgeKind
import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FactLevel
import io.github.benidrissa.lectio.model.FactState
import io.github.benidrissa.lectio.model.FeedOffer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** What the reminders count is what the feed would really ask (`FeedService.offer`), not every idea the library holds. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NudgeFeedOfferTest {
    private fun idea(id: String) = FactState(FactId(id), FactLevel.TRIED, 1, null, DAY0, 1f, false)

    /** The text shown at 18:00 by a rig whose library holds [ideas] and whose feed answers [offered]. */
    private suspend fun shownText(ideas: List<FactState>, offered: FeedOffer?): String {
        val rig = NudgeRig()
        rig.service!!.states = ideas
        rig.service.offered = offered
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        rig.now = planned.at
        rig.planning.fire(planned)
        return rig.poster.posted.single().text
    }

    @Test
    fun `with Flux switched off the feed is not asked, and nothing is planned or shown`() = runTest {
        val rig = NudgeRig()
        val inner = rig.service!!
        var asked = 0
        rig.planning =
            rig.build(
                object : io.github.benidrissa.lectio.model.FeedService by inner {
                    override suspend fun offer(now: Long): FeedOffer {
                        asked++
                        return inner.offer(now)
                    }
                },
            )
        rig.planning.plan()
        assertEquals(1, asked)
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        // Flux is switched off (from its menu, or in the settings): the feed does not look at that switch itself.
        inner.preferences = inner.preferences.copy(enabled = false)
        rig.planning.plan()
        assertEquals(1, asked)
        assertTrue(rig.jobs.current.isEmpty())
        rig.now = planned.at
        rig.planning.fire(planned)
        assertEquals(1, asked)
        assertTrue(rig.poster.posted.isEmpty())
    }

    @Test
    fun `an idea the offer leaves out is not counted in the text shown`() = runTest {
        val a = idea("a")
        val b = idea("b")
        val one = shownText(listOf(a), null)
        val two = shownText(listOf(a, b), null)
        assertNotEquals(one, two)
        // The library holds two ideas, the feed would ask one: the text says one.
        assertEquals(one, shownText(listOf(a, b), FeedOffer(listOf(a))))
    }

    @Test
    fun `ideas resting today do not count today, and nothing is said when all of them rest`() = runTest {
        val a = idea("a")
        val b = idea("b")
        val one = shownText(listOf(a), null)
        assertEquals(one, shownText(listOf(a, b), FeedOffer(listOf(a, b), restingToday = setOf(b.factId))))

        val rig = NudgeRig()
        rig.service!!.states = listOf(a, b)
        rig.service.offered = FeedOffer(listOf(a, b), restingToday = setOf(a.factId, b.factId))
        rig.planning.plan()
        // Today has nothing due, as far as the feed goes; tomorrow they count again.
        assertTrue(rig.jobs.current.none { DayClock.dayOf(it.at, rig.zone) == rig.today() && it.kind == NudgeKind.APPOINTMENT })
        assertNotNull(rig.jobs.current.firstOrNull { it.kind == NudgeKind.APPOINTMENT && DayClock.dayOf(it.at, rig.zone) == rig.today() + 1 })
    }

    @Test
    fun `with nothing more paid today nothing is shown today, even for a reminder planned before`() = runTest {
        val rig = NudgeRig()
        rig.planning.plan()
        val planned = rig.planned(NudgeKind.APPOINTMENT)!!
        rig.service!!.offered = FeedOffer(rig.service.states, paidLeft = 0)
        rig.planning.plan()
        assertTrue(rig.jobs.current.none { DayClock.dayOf(it.at, rig.zone) == rig.today() })
        rig.now = planned.at
        assertEquals(io.github.benidrissa.lectio.app.reminders.NudgeFireOutcome.SILENT, rig.planning.fire(planned))
        assertTrue(rig.poster.posted.isEmpty())
    }

    @Test
    fun `almost there follows what a right answer would pay`() = runTest {
        val a = idea("a")
        fun rig(anchor: Map<FactId, Int>): NudgeRig {
            val rig = NudgeRig()
            rig.service!!.states = listOf(a)
            rig.service.boardState.value = rig.service.boardState.value.copy(toNextLevel = 3)
            rig.service.offered = FeedOffer(listOf(a), anchorIfRight = anchor)
            return rig
        }
        val enough = rig(mapOf(a.factId to 3))
        enough.planning.plan()
        assertNotNull(enough.planned(NudgeKind.ALMOST_THERE))

        val short = rig(mapOf(a.factId to 2))
        short.planning.plan()
        assertNull(short.planned(NudgeKind.ALMOST_THERE))
        assertNotNull(short.planned(NudgeKind.APPOINTMENT))

        val unknown = rig(emptyMap())
        unknown.planning.plan()
        assertNull(unknown.planned(NudgeKind.ALMOST_THERE))
    }
}
