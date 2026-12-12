package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the log means: which events count, in which order, and which answers are attempts worth a day. */
class FeedHistoryTest {
    @Test
    fun eventsAtOrBeforeTheResetDoNotCount() {
        val before = Fx.event(0, Fx.at(0))
        val atReset = Fx.event(1, Fx.at(1))
        val after = Fx.event(2, Fx.at(1, 0, 1))
        val prefs = EngagementPrefs(resetAt = Fx.at(1))
        assertEquals(listOf(after), FeedHistory.counted(listOf(before, atReset, after), prefs, Fx.DAY0 + 1))
    }

    @Test
    fun anEventDatedMoreThanOneDayAfterTodayDoesNotCount() {
        val today = Fx.event(0, Fx.at(0))
        val tomorrow = Fx.event(1, Fx.at(1))
        val later = Fx.event(2, Fx.at(2))
        assertEquals(listOf(today, tomorrow), FeedHistory.counted(listOf(today, tomorrow, later), EngagementPrefs(), Fx.DAY0))
    }

    @Test
    fun theOrderIsThatOfTheTimesWhateverTheIds() {
        // An answer given on another device arrives later and gets a later id: it is still the earlier answer.
        val arrivedFirst = Fx.event(0, Fx.at(3), id = 1)
        val arrivedLater = Fx.event(1, Fx.at(1), id = 2)
        assertEquals(listOf(arrivedLater, arrivedFirst), FeedHistory.inOrder(listOf(arrivedFirst, arrivedLater)))
    }

    @Test
    fun atTheSameMomentTheOrderIsThatOfTheIds() {
        // A contest writes its correcting row at the moment of the answer it corrects, after it.
        val answer = Fx.event(0, Fx.at(2), id = 4)
        val correction = Fx.event(0, Fx.at(2), id = 9)
        assertEquals(listOf(answer, correction), FeedHistory.inOrder(listOf(correction, answer)))
    }

    @Test
    fun theOrderIsThatOfTheTimesWhenAnIdIsMissing() {
        val late = Fx.event(0, Fx.at(3), id = 1)
        val early = Fx.event(1, Fx.at(1))
        assertEquals(listOf(early, late), FeedHistory.inOrder(listOf(late, early)))
    }

    @Test
    fun onlyAJudgedAnswerIsAValidAttempt() {
        assertTrue(FeedHistory.isValidAttempt(Fx.event(0, Fx.at(0), verdict = Verdict.RIGHT)))
        assertTrue(FeedHistory.isValidAttempt(Fx.event(0, Fx.at(0), verdict = Verdict.PARTIAL)))
        assertTrue(FeedHistory.isValidAttempt(Fx.event(0, Fx.at(0), verdict = Verdict.WRONG)))
        assertFalse(FeedHistory.isValidAttempt(Fx.event(0, Fx.at(0), verdict = Verdict.DECLINED)))
        assertFalse(FeedHistory.isValidAttempt(Fx.event(0, Fx.at(0), verdict = Verdict.REJECTED)))
    }

    @Test
    fun everyEventButARefusedOneIsAnExposure() {
        assertTrue(FeedHistory.isExposure(Fx.event(0, Fx.at(0), verdict = Verdict.DECLINED)))
        assertTrue(FeedHistory.isExposure(Fx.event(0, Fx.at(0), verdict = Verdict.WRONG)))
        assertFalse(FeedHistory.isExposure(Fx.event(0, Fx.at(0), verdict = Verdict.REJECTED)))
    }

    @Test
    fun aWrongAnswerUnderAFifthOfWhatWasExpectedIsEmptyHanded() {
        assertTrue(FeedHistory.isEmptyHanded(Verdict.WRONG, 0f))
        assertTrue(FeedHistory.isEmptyHanded(Verdict.WRONG, 0.19f))
        assertFalse(FeedHistory.isEmptyHanded(Verdict.WRONG, 0.20f))
        assertFalse(FeedHistory.isEmptyHanded(Verdict.WRONG, 0.25f))
    }

    @Test
    fun aCoverageThatIsNotKnownIsNeverEmptyHanded() {
        assertFalse(FeedHistory.isEmptyHanded(Verdict.WRONG, null))
    }

    @Test
    fun onlyAWrongAnswerCanBeEmptyHanded() {
        assertFalse(FeedHistory.isEmptyHanded(Verdict.PARTIAL, 0f))
        assertFalse(FeedHistory.isEmptyHanded(Verdict.RIGHT, 0f))
        assertFalse(FeedHistory.isEmptyHanded(Verdict.DECLINED, 0f))
    }

    @Test
    fun aFactIsWorkedOnByARightAPartlyRightOrAWrongAnswerWithContent() {
        assertTrue(FeedHistory.countsForTheDay(Fx.event(0, Fx.at(0), verdict = Verdict.RIGHT)))
        assertTrue(FeedHistory.countsForTheDay(Fx.event(0, Fx.at(0), verdict = Verdict.PARTIAL)))
        assertTrue(FeedHistory.countsForTheDay(Fx.event(0, Fx.at(0), verdict = Verdict.WRONG, coverage = 0.25f)))
        assertFalse(FeedHistory.countsForTheDay(Fx.event(0, Fx.at(0), verdict = Verdict.WRONG, coverage = 0f)))
        assertFalse(FeedHistory.countsForTheDay(Fx.event(0, Fx.at(0), verdict = Verdict.DECLINED)))
        assertFalse(FeedHistory.countsForTheDay(Fx.event(0, Fx.at(0), verdict = Verdict.REJECTED)))
    }

    @Test
    fun theDailyRankCountsTheValidAttemptsOfTheSameDayUpToTheEvent() {
        val yesterday = Fx.event(0, Fx.at(-1), id = 1)
        val first = Fx.event(1, Fx.at(0), id = 2)
        val refused = Fx.event(2, Fx.at(0, 0, 1), verdict = Verdict.REJECTED, id = 3)
        val declined = Fx.event(3, Fx.at(0, 0, 2), verdict = Verdict.DECLINED, id = 4)
        val second = Fx.event(4, Fx.at(0, 0, 3), verdict = Verdict.WRONG, id = 5)
        val third = Fx.event(5, Fx.at(0, 0, 4), id = 6)
        val all = listOf(yesterday, first, refused, declined, second, third)
        assertEquals(1, FeedHistory.dailyIndexOf(yesterday, all))
        assertEquals(1, FeedHistory.dailyIndexOf(first, all))
        assertEquals(2, FeedHistory.dailyIndexOf(second, all))
        assertEquals(3, FeedHistory.dailyIndexOf(third, all))
    }

    @Test
    fun anEventNotYetInTheLogTakesTheNextRankOfItsDay() {
        val first = Fx.event(1, Fx.at(0), id = 2)
        val second = Fx.event(2, Fx.at(0, 0, 3), id = 5)
        val next = Fx.event(3, Fx.at(0, 0, 9), id = 9)
        assertEquals(3, FeedHistory.dailyIndexOf(next, listOf(first, second)))
        assertEquals(1, FeedHistory.dailyIndexOf(Fx.event(3, Fx.at(2), id = 10), listOf(first, second)))
    }
}
