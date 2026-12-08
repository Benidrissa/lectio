package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.DayStat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The run of days: what counts, what is forgiven, what is neutral, and nothing that can go negative. */
class StreakCalculatorTest {
    private val b = Fx.DAY0
    private val goal = 24

    private fun ok(i: Int, points: Int = 24, facts: Int = 3, supply: Int = 10) = DayStat(b + i, points, facts, supply)

    private fun compute(days: List<DayStat>, today: Int, welcomeUntil: Long = 0) = StreakCalculator.compute(days, goal, b + today, welcomeUntil)

    @Test
    fun threeValidDaysInARowGiveThree() {
        val r = compute(listOf(ok(0), ok(1), ok(2)), 2)
        assertEquals(StreakResult(3, 3, 1, false, emptyList(), false), r)
    }

    @Test
    fun aDayWithTheGoalButTwoFactsWhenThreeWereAvailableDoesNotCount() {
        val r = compute(listOf(ok(0), ok(1, points = 30, facts = 2)), 1)
        assertEquals(1, r.streak)
        assertTrue(r.atRisk)
        val later = compute(listOf(ok(0), ok(1, points = 30, facts = 2), ok(2)), 2)
        assertEquals(2, later.streak)
        assertEquals(listOf(b + 1), later.restUsedOn)
    }

    @Test
    fun withTwoItemsAvailableTwoFactsAreEnoughAndTheGoalIsAtMostSix() {
        assertEquals(1, compute(listOf(ok(0, points = 6, facts = 2, supply = 2)), 0).streak)
        assertEquals(0, compute(listOf(ok(0, points = 5, facts = 2, supply = 2)), 0).streak)
        assertEquals(0, compute(listOf(ok(0, points = 30, facts = 1, supply = 2)), 0).streak)
    }

    @Test
    fun aDayBelowTheGoalDoesNotCount() {
        val r = compute(listOf(ok(0), ok(1, points = 23), ok(2)), 2)
        assertEquals(2, r.streak)
        assertEquals(listOf(b + 1), r.restUsedOn)
    }

    @Test
    fun aDayWithZeroPointsIsNeverValid() {
        assertEquals(0, StreakCalculator.compute(listOf(DayStat(b, 0, 0, 5)), 0, b).streak)
    }

    @Test
    fun openingTheFeedWithoutAnsweringIsAMissedDayUnlessTheSupplyIsUnderThree() {
        val missed = compute(listOf(ok(0), ok(1, points = 0, facts = 0, supply = 5), ok(2)), 2)
        assertEquals(2, missed.streak)
        assertEquals(listOf(b + 1), missed.restUsedOn)
        assertEquals(0, missed.rests)
        val neutral = compute(listOf(ok(0), ok(1, points = 0, facts = 0, supply = 2), ok(2)), 2)
        assertEquals(2, neutral.streak)
        assertEquals(emptyList<Long>(), neutral.restUsedOn)
        assertEquals(1, neutral.rests)
    }

    @Test
    fun aNeutralDayDoesNotBreakTheRunEvenWithoutARest() {
        val days = listOf(ok(0), ok(1, points = 0, facts = 0, supply = 5), ok(2, points = 0, facts = 0, supply = 5), ok(3, points = 0, facts = 0, supply = 1), ok(4))
        val r = compute(days, 4)
        // Day 1 uses the rest, day 2 breaks the run, day 3 is neutral, day 4 starts again at 1.
        assertEquals(1, r.streak)
        assertEquals(1, r.best)
    }

    @Test
    fun aNeutralTodayIsNotAtRisk() {
        val r = compute(listOf(ok(0), ok(1), ok(2, points = 0, facts = 0, supply = 1)), 2)
        assertEquals(2, r.streak)
        assertFalse(r.atRisk)
    }

    @Test
    fun aDayMissingFromTheListIsAMissedDay() {
        val r = compute(listOf(ok(0), ok(2)), 2)
        assertEquals(2, r.streak)
        assertEquals(listOf(b + 1), r.restUsedOn)
    }

    @Test
    fun theFirstMissedDayUsesTheRestAndTheNextOneBreaksTheRun() {
        val days = listOf(ok(0), ok(1), ok(2), ok(4, points = 0, facts = 0))
        val afterRest = compute(days, 4)
        assertEquals(3, afterRest.streak)
        assertEquals(0, afterRest.rests)
        assertEquals(listOf(b + 3), afterRest.restUsedOn)
        assertTrue(afterRest.atRisk)
        val broken = compute(days, 5)
        assertEquals(0, broken.streak)
        assertEquals(3, broken.best)
        assertEquals(0, broken.rests)
        assertEquals(listOf(b + 3), broken.restUsedOn)
        assertFalse(broken.atRisk)
    }

    @Test
    fun aRestIsGivenAtTheSeventhValidDayAndAtTheFourteenthNeverMoreThanTwo() {
        val seven = compute((0..6).map { ok(it) }, 6)
        assertEquals(7, seven.streak)
        assertEquals(2, seven.rests)
        val six = compute((0..5).map { ok(it) }, 5)
        assertEquals(1, six.rests)
        // Seven valid days, a rest used, seven more: the 14th day gives it back.
        val days = (0..6).map { ok(it) } + (8..14).map { ok(it) }
        val usedThenGiven = compute(days, 14)
        assertEquals(14, usedThenGiven.streak)
        assertEquals(listOf(b + 7), usedThenGiven.restUsedOn)
        assertEquals(2, usedThenGiven.rests)
        assertEquals(1, compute(days, 13).rests)
        val twentyOne = compute((0..20).map { ok(it) }, 20)
        assertEquals(21, twentyOne.streak)
        assertEquals(2, twentyOne.rests)
    }

    @Test
    fun theBestRunIsKeptAfterABreak() {
        val days = listOf(ok(0), ok(1), ok(2), ok(5))
        val r = compute(days, 5)
        // Day 3 uses the rest, day 4 breaks the run; day 5 reaches only the goal, not the rescue level.
        assertEquals(1, r.streak)
        assertEquals(3, r.best)
        assertFalse(r.rescued)
    }

    @Test
    fun todayNotYetValidBreaksNothingAndIsAtRiskOnlyWhenTheRunIsAboveZero() {
        val running = compute(listOf(ok(0), ok(1), ok(2, points = 10, facts = 1)), 2)
        assertEquals(2, running.streak)
        assertTrue(running.atRisk)
        assertEquals(emptyList<Long>(), running.restUsedOn)
        assertEquals(1, running.rests)
        val nothing = compute(listOf(ok(0, points = 10, facts = 1)), 0)
        assertEquals(0, nothing.streak)
        assertFalse(nothing.atRisk)
        val absent = compute(listOf(ok(0), ok(1)), 2)
        assertEquals(2, absent.streak)
        assertTrue(absent.atRisk)
    }

    @Test
    fun aPausedTodayIsNotAtRisk() {
        val r = compute(listOf(ok(0), ok(1), DayStat(b + 2, 0, 0, 5, paused = true)), 2)
        assertEquals(2, r.streak)
        assertFalse(r.atRisk)
    }

    @Test
    fun aPausedDayIsSkipped() {
        val r = compute(listOf(ok(0), DayStat(b + 1, 0, 0, 5, paused = true), ok(2)), 2)
        assertEquals(2, r.streak)
        assertEquals(emptyList<Long>(), r.restUsedOn)
        assertEquals(1, r.rests)
    }

    @Test
    fun theDayAfterABreakWithoutRestOneAndAHalfTimesTheGoalRestoresTheOldCountPlusOne() {
        // Days 0-2 valid, day 3 uses the rest, day 4 breaks the run (count 3), day 5 reaches 36 points.
        val r = compute(listOf(ok(0), ok(1), ok(2), ok(5, points = 36)), 5)
        assertEquals(4, r.streak)
        assertEquals(4, r.best)
        assertTrue(r.rescued)
        val yesterday = compute(listOf(ok(0), ok(1), ok(2), ok(5, points = 36)), 6)
        assertEquals(4, yesterday.streak)
        assertFalse(yesterday.rescued)
        assertTrue(yesterday.atRisk)
    }

    @Test
    fun exactlyTheGoalDoesNotRescue() {
        val r = compute(listOf(ok(0), ok(1), ok(2), ok(5, points = 35)), 5)
        assertEquals(1, r.streak)
        assertFalse(r.rescued)
        assertEquals(1, compute(listOf(ok(0), ok(1), ok(2), ok(5, points = 24)), 5).streak)
    }

    @Test
    fun aSecondRescueWithinThirtyDaysIsRefused() {
        // Rescued on day 5 (run 4), broken again on day 6, day 7 reaches 36 again: refused.
        val days = listOf(ok(0), ok(1), ok(2), ok(5, points = 36), ok(7, points = 36))
        val r = compute(days, 7)
        assertEquals(1, r.streak)
        assertFalse(r.rescued)
        assertEquals(4, r.best)
    }

    @Test
    fun aRescueIsAllowedAgainThirtyDaysAfterTheLastOne() {
        // Rescued on day 5 (run 4); the run is broken again on day 6 and rebuilt on days 40 to 42; day 43 breaks it (no rest left).
        val days = listOf(ok(0), ok(1), ok(2), ok(5, points = 36), ok(40), ok(41), ok(42), ok(44, points = 36))
        val r = compute(days, 44)
        assertEquals(4, r.streak)
        assertTrue(r.rescued)
    }

    @Test
    fun welcomeDaysHalveTheGoalUpToTheWelcomeDayAndNotAfter() {
        assertEquals(12, StreakCalculator.effectiveGoal(24, b, b + 1, 0))
        val days = listOf(ok(0, points = 12), ok(1, points = 12), ok(2, points = 12), ok(3))
        val r = compute(days, 3, welcomeUntil = b + 1)
        assertEquals(3, r.streak)
        assertEquals(listOf(b + 2), r.restUsedOn)
    }

    @Test
    fun theEffectiveGoalIsHalvedAndCappedByThreePointsPerItem() {
        assertEquals(24, StreakCalculator.effectiveGoal(24, b, 0, 0))
        assertEquals(24, StreakCalculator.effectiveGoal(24, b, 0, 8))
        assertEquals(21, StreakCalculator.effectiveGoal(24, b, 0, 7))
        assertEquals(6, StreakCalculator.effectiveGoal(24, b, 0, 2))
        assertEquals(12, StreakCalculator.effectiveGoal(24, b, b, 10))
        assertEquals(9, StreakCalculator.effectiveGoal(24, b, b, 3))
        assertEquals(6, StreakCalculator.effectiveGoal(12, b, b, 0))
        assertEquals(1, StreakCalculator.effectiveGoal(1, b, b, 0))
        assertEquals(24, StreakCalculator.effectiveGoal(24, b + 1, b, 0))
    }

    @Test
    fun daysAfterTodayAreIgnored() {
        val r = compute(listOf(ok(0), ok(1), ok(5), ok(6)), 1)
        assertEquals(2, r.streak)
        assertEquals(2, r.best)
        assertFalse(r.atRisk)
    }

    @Test
    fun anEmptyListGivesAllZerosWithOneRest() {
        assertEquals(StreakResult(0, 0, 1, false, emptyList(), false), compute(emptyList(), 3))
    }

    @Test
    fun nothingGoesNegativeWhateverTheMissedDays() {
        val r = compute(listOf(ok(0)) + (1..9).map { ok(it, points = 0, facts = 0) }, 10)
        assertEquals(0, r.streak)
        assertEquals(0, r.rests)
        assertEquals(1, r.best)
        assertEquals(listOf(b + 1), r.restUsedOn)
    }

    @Test
    fun aDayIsValidWithTheGoalAboveZeroAndEnoughFactsWorkedOn() {
        assertTrue(StreakCalculator.isValidDay(DayStat(b, 24, 3, 0), goal, b, 0))
        assertFalse(StreakCalculator.isValidDay(DayStat(b, 24, 2, 0), goal, b, 0))
        assertFalse(StreakCalculator.isValidDay(DayStat(b, 23, 3, 0), goal, b, 0))
        assertFalse(StreakCalculator.isValidDay(DayStat(b, 0, 3, 0), 0, b, 0))
        // With two items to retrieve, two facts and six points are enough.
        assertTrue(StreakCalculator.isValidDay(DayStat(b, 6, 2, 2), goal, b, 0))
        // On a welcome day the goal is halved.
        assertTrue(StreakCalculator.isValidDay(DayStat(b, 12, 3, 0), goal, b, b))
    }

    @Test
    fun aValidDayInAPauseStillCounts() {
        val r = compute(listOf(ok(0), DayStat(b + 1, 24, 3, 10, paused = true), ok(2)), 2)
        assertEquals(3, r.streak)
        assertEquals(1, r.rests)
    }

    @Test
    fun aPausedDayWithAFewPointsUnderTheGoalIsFrozenNotMissed() {
        val r = compute(listOf(ok(0), DayStat(b + 1, 5, 1, 10, paused = true), ok(2)), 2)
        assertEquals(2, r.streak)
        assertEquals(emptyList<Long>(), r.restUsedOn)
        assertEquals(1, r.rests)
    }

    @Test
    fun withOneItemAndOneWrongAnswerTheDayIsNeutral() {
        val r = compute(listOf(ok(0), DayStat(b + 1, 1, 1, 1), ok(2)), 2)
        assertEquals(2, r.streak)
        assertEquals(emptyList<Long>(), r.restUsedOn)
        assertEquals(1, r.rests)
        val twoItems = compute(listOf(ok(0), DayStat(b + 1, 5, 2, 2), ok(2)), 2)
        assertEquals(emptyList<Long>(), twoItems.restUsedOn)
    }

    @Test
    fun aNeutralTodayWithPointsIsNotAtRisk() {
        val r = compute(listOf(ok(0), ok(1), DayStat(b + 2, 1, 1, 1)), 2)
        assertEquals(2, r.streak)
        assertFalse(r.atRisk)
    }

    @Test
    fun withNothingToRetrieveAndPointsUnderTheGoalTheDayIsStillMissed() {
        val r = compute(listOf(ok(0), DayStat(b + 1, 1, 1, 0), ok(2)), 2)
        assertEquals(2, r.streak)
        assertEquals(listOf(b + 1), r.restUsedOn)
        assertEquals(0, r.rests)
    }

    @Test
    fun withThreeItemsAndPointsUnderTheGoalTheDayIsMissed() {
        val r = compute(listOf(ok(0), DayStat(b + 1, 2, 1, 3), ok(2)), 2)
        assertEquals(listOf(b + 1), r.restUsedOn)
    }
}
