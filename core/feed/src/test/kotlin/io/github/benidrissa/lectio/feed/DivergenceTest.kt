package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.Verdict
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DivergenceTest {
    private val now = Fx.at(14)

    /** Probes of one week starting [startDay] days after T0: [right] right then [wrong] wrong, gap 8 days; the first carries [points]. */
    private fun week(startDay: Int, right: Int, wrong: Int, points: Int): List<FeedEvent> =
        (0 until right + wrong).map { i ->
            Fx.event(
                i, Fx.at(startDay + i % 7, 0, i),
                verdict = if (i < right) Verdict.RIGHT else Verdict.WRONG,
                gapDays = 8f, points = if (i == 0) points else 0,
            )
        }

    private fun check(events: List<FeedEvent>): Boolean = Divergence.check(events, now, Fx.UTC)

    // Last 7 days are days 8..14 after T0 (today = 14), the earlier 7 days are 1..7.
    private fun earlier(right: Int, wrong: Int, points: Int) = week(1, right, wrong, points)

    private fun last(right: Int, wrong: Int, points: Int) = week(8, right, wrong, points)

    @Test
    fun trueWhenPointsRiseByTwentyPercentAndTheShareOfWeekOldSuccessesFallsByTenPoints() {
        assertTrue(check(earlier(10, 0, 20) + last(9, 1, 24)))
    }

    @Test
    fun falseWhenPointsRiseByLessThanTwentyPercent() {
        assertFalse(check(earlier(10, 0, 20) + last(9, 1, 23)))
    }

    @Test
    fun falseWhenTheShareFallsByLessThanTenPoints() {
        assertFalse(check(earlier(20, 0, 20) + last(19, 1, 40)))
    }

    @Test
    fun falseWhenRetentionRisesOrHolds() {
        assertFalse(check(earlier(9, 1, 20) + last(10, 0, 40)))
        assertFalse(check(earlier(9, 1, 20) + last(9, 1, 40)))
    }

    @Test
    fun falseWhenPointsFall() {
        assertFalse(check(earlier(10, 0, 40) + last(5, 5, 20)))
    }

    @Test
    fun falseWhenAWeekHasFewerThanEightSuchProbes() {
        assertFalse(check(earlier(10, 0, 20) + last(3, 4, 40)))
        assertFalse(check(earlier(4, 3, 20) + last(1, 9, 40)))
    }

    @Test
    fun falseWhenTheEarlierWeekHasNoPoints() {
        assertFalse(check(earlier(10, 0, 0) + last(5, 5, 40)))
    }

    @Test
    fun probesAtAShortGapOrSelfGradedDoNotFillAWeek() {
        val short = (0 until 20).map { Fx.event(it, Fx.at(9, 0, it), gapDays = 2f, points = 5) }
        assertFalse(check(earlier(10, 0, 20) + short))
    }

    @Test
    fun eventsOlderThanTwoWeeksAreIgnored() {
        val old = week(-10, 10, 0, 500)
        assertTrue(check(old + earlier(10, 0, 20) + last(5, 5, 40)))
    }

    @Test
    fun declinedAndContestedAnswersAtAGapAreFailedProbesThatLowerTheShare() {
        // Earlier week: 10 right of 10 (share 100). Last week: 9 right plus one declined (90) is a ten point fall.
        val declined = Fx.event(20, Fx.at(8, 0, 30), verdict = Verdict.DECLINED, gapDays = 8f)
        assertTrue(check(earlier(10, 0, 20) + last(9, 0, 24) + declined))
        // The same fall made of one contested wrong answer.
        val contested = Fx.event(21, Fx.at(8, 0, 31), verdict = Verdict.WRONG, contested = true, gapDays = 8f)
        assertTrue(check(earlier(10, 0, 20) + last(9, 0, 24) + contested))
    }

    @Test
    fun relearnAnswersAtAGapAreNoProbesAndFillNoWeek() {
        val relearn = (0 until 20).map { Fx.event(it, Fx.at(9, 0, it), freshness = Freshness.RELEARN, verdict = Verdict.WRONG, gapDays = 8f, points = 5) }
        assertFalse(check(earlier(10, 0, 20) + relearn))
    }
}
