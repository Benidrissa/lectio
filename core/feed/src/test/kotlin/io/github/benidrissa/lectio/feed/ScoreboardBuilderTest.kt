package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.DailyGoal
import io.github.benidrissa.lectio.model.DayStat
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FactLevel
import io.github.benidrissa.lectio.model.FactState
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Scoreboard
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.model.WeeklyGoal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The board: what a day is worth, what a reset or a clock set forward does, and agreement with the run of days. */
class ScoreboardBuilderTest {
    private val d0 = Fx.DAY0
    private val oldUse = EngagementPrefs(firstUseDay = Fx.DAY0 - 10)

    private fun board(
        events: List<FeedEvent> = emptyList(),
        states: List<FactState> = emptyList(),
        supply: Map<Long, Int> = emptyMap(),
        prefs: EngagementPrefs = oldUse,
        now: Long = Fx.at(1, 2),
    ): Scoreboard = ScoreboardBuilder.build(events, states, supply, prefs, now, Fx.UTC)

    private fun state(n: Int, level: FactLevel, dueAt: Long? = null, last: Long? = null) =
        FactState(Fx.factId(n), level, 0, last, dueAt, 1f, false)

    /** Three different facts, 8 points each: a valid day at the goal of 24. */
    private fun validDay(i: Int): List<FeedEvent> = (0..2).map { Fx.event(it, Fx.at(i, 0, it), points = 8) }

    private fun supplyDays(count: Int, items: Int = 5): Map<Long, Int> = (0 until count).associate { d0 + it to items }

    @Test
    fun todaysPointsAndValidAttemptsCountOnlyTodaysEvents() {
        val events =
            listOf(
                Fx.event(0, Fx.at(0, 15, 30), points = 7),
                Fx.event(1, Fx.at(0, 16), points = 2),
                Fx.event(1, Fx.at(1, 0), points = 5),
                Fx.event(2, Fx.at(1, 0, 5), verdict = Verdict.REJECTED),
                Fx.event(2, Fx.at(1, 0, 6), verdict = Verdict.DECLINED),
                Fx.event(2, Fx.at(1, 1), verdict = Verdict.WRONG, points = 1),
            )
        val b = board(events)
        assertEquals(8, b.todayPoints)
        assertEquals(3, b.validAttemptsToday)
        assertEquals(15L, b.totalPoints)
    }

    @Test
    fun anEventAtHalfPastThreeBelongsToTheDayBefore() {
        val b = board(listOf(Fx.event(0, Fx.at(0, 15, 30), points = 7)))
        assertEquals(0, b.todayPoints)
        assertEquals(0, b.validAttemptsToday)
        assertEquals(7L, b.totalPoints)
    }

    @Test
    fun eventsAtOrBeforeTheResetCountForNothing() {
        val events =
            listOf(
                Fx.event(0, Fx.at(0, 5), points = 9, anchorPoints = 20),
                Fx.event(1, Fx.at(1, 0), points = 5, anchorPoints = 20),
                Fx.event(2, Fx.at(1, 1), points = 3, anchorPoints = 2),
            )
        val b = board(events, prefs = oldUse.copy(resetAt = Fx.at(1, 0)))
        assertEquals(3, b.todayPoints)
        assertEquals(1, b.validAttemptsToday)
        assertEquals(3L, b.totalPoints)
        assertEquals(2, b.anchorPoints)
        assertEquals(0, b.level)
    }

    @Test
    fun anEventMoreThanOneDayAfterTodayIsIgnored() {
        val today = d0 + 1
        val events =
            listOf(
                Fx.event(0, Fx.at(1, 1), points = 9, anchorPoints = 50, day = today + 2),
                Fx.event(1, Fx.at(1, 1), points = 4, day = today + 1),
                Fx.event(2, Fx.at(1, 1), points = 6, day = today),
            )
        val b = board(events)
        assertEquals(6, b.todayPoints)
        assertEquals(10L, b.totalPoints)
        assertEquals(0, b.anchorPoints)
    }

    @Test
    fun totalPointsAndAnchorPointsAreSummedAndGiveTheLevel() {
        val events =
            listOf(
                Fx.event(0, Fx.at(0, 0), points = 30, anchorPoints = 10),
                Fx.event(1, Fx.at(0, 1), points = 20, anchorPoints = 10),
                Fx.event(2, Fx.at(1, 0), points = 3),
            )
        val b = board(events)
        assertEquals(53L, b.totalPoints)
        assertEquals(20, b.anchorPoints)
        // Level n starts at 15 x n x (n + 1) / 2: 20 is above 15 and under 45.
        assertEquals(1, b.level)
        assertEquals("Éveil", b.levelName)
        assertEquals(25, b.toNextLevel)
    }

    @Test
    fun anEmptyLogGivesLevelZero() {
        val b = board()
        assertEquals(0L, b.totalPoints)
        assertEquals(0, b.level)
        assertEquals("Départ", b.levelName)
        assertEquals(15, b.toNextLevel)
    }

    @Test
    fun theGoalIsHalvedOnWelcomeDays() {
        val b = board(prefs = EngagementPrefs(firstUseDay = d0 + 1))
        assertEquals(12, b.goalPoints)
        assertTrue(b.welcomeDays)
        assertEquals(24, board().goalPoints)
        assertEquals(48, board(prefs = oldUse.copy(goal = DailyGoal.STEADY)).goalPoints)
    }

    @Test
    fun theGoalIsCappedByThreePointsPerItemAvailableToday() {
        val today = d0 + 1
        assertEquals(6, board(supply = mapOf(today to 2)).goalPoints)
        assertEquals(24, board(supply = mapOf(today to 20)).goalPoints)
        assertEquals(24, board(supply = mapOf(today - 1 to 2)).goalPoints)
        assertEquals(9, board(supply = mapOf(today to 3), prefs = EngagementPrefs(firstUseDay = today)).goalPoints)
    }

    /** Three different facts sharing [points], the day's work: enough facts for the run. */
    private fun threeFacts(points: Int, day: Int = 1): List<FeedEvent> =
        (0..2).map { Fx.event(it, Fx.at(day, 0, it), points = points / 3) }

    @Test
    fun goalReachedNeedsTheGoalAndAGoalAboveZero() {
        assertTrue(board(threeFacts(24)).goalReached)
        assertFalse(board(threeFacts(21)).goalReached)
        assertTrue(board(threeFacts(12), prefs = EngagementPrefs(firstUseDay = d0 + 1)).goalReached)
        assertFalse(board().goalReached)
    }

    @Test
    fun goalReachedAlsoNeedsEnoughDifferentFactsWorkedOn() {
        assertFalse(board(listOf(Fx.event(0, Fx.at(1, 0), points = 24))).goalReached)
        assertFalse(board((0..1).map { Fx.event(it, Fx.at(1, 0, it), points = 12) }).goalReached)
    }

    @Test
    fun twelveEmptyHandedWrongAnswersDoNotReachTheGoalNorKeepTheRun() {
        val empty = (0..11).map { Fx.event(it, Fx.at(1, 0, it), verdict = Verdict.WRONG, points = 2) }
        val b = board(empty)
        assertEquals(24, b.todayPoints)
        assertEquals(12, b.validAttemptsToday)
        assertFalse(b.goalReached)
        assertEquals(0, b.streakDays)
        assertFalse(b.streakAtRisk)
    }

    @Test
    fun twelveWrongAnswersWithSomeContentReachTheGoalAndStartTheRun() {
        val withContent = (0..11).map { Fx.event(it, Fx.at(1, 0, it), verdict = Verdict.WRONG, points = 2, coverage = 0.25f) }
        val b = board(withContent)
        assertTrue(b.goalReached)
        assertEquals(1, b.streakDays)
    }

    @Test
    fun ideasAndDueCountComeFromTheStates() {
        val now = Fx.at(1, 2)
        val states =
            listOf(
                state(0, FactLevel.NEW, dueAt = now),
                state(1, FactLevel.TRIED, dueAt = now - 1),
                state(2, FactLevel.RECALLED, dueAt = now + 1),
                state(3, FactLevel.RETAINED_7),
                state(4, FactLevel.ANCHORED_30, dueAt = now + Thresholds.DAY_MILLIS),
                state(5, FactLevel.DURABLE_90, dueAt = now - Thresholds.DAY_MILLIS),
            )
        val b = board(states = states, now = now)
        assertEquals(3, b.ideasRetained7)
        assertEquals(2, b.ideasAnchored30)
        assertEquals(3, b.dueCount)
    }

    @Test
    fun welcomeDaysAreTrueOnTheFirstThreeDaysFromTheFirstUseDay() {
        val today = d0 + 1
        assertTrue(board(prefs = EngagementPrefs(firstUseDay = today)).welcomeDays)
        assertTrue(board(prefs = EngagementPrefs(firstUseDay = today - 2)).welcomeDays)
        assertFalse(board(prefs = EngagementPrefs(firstUseDay = today - 3)).welcomeDays)
    }

    @Test
    fun withoutAFirstUseDayTheFirstCountedEventOrTodayIsUsed() {
        val none = EngagementPrefs()
        assertTrue(board(prefs = none).welcomeDays)
        assertTrue(board(listOf(Fx.event(0, Fx.at(0, 0), points = 1)), prefs = none).welcomeDays)
        assertFalse(board(listOf(Fx.event(0, Fx.at(-2, 0), points = 1)), prefs = none).welcomeDays)
        // An event before the reset does not set the first use day.
        assertTrue(board(listOf(Fx.event(0, Fx.at(-5, 0), points = 1)), prefs = none.copy(resetAt = Fx.at(-1))).welcomeDays)
    }

    @Test
    fun theWeeklyGoalIsNullWithNothingEligible() {
        assertNull(board().weeklyGoal)
        val now = Fx.at(10, 2)
        val states = listOf(state(0, FactLevel.NEW, last = now - Thresholds.DAY_MILLIS * 2), state(1, FactLevel.TRIED, last = null))
        assertNull(board(states = states, now = now).weeklyGoal)
    }

    @Test
    fun theWeeklyGoalCountsEligibleAndDoneIdeas() {
        val now = Fx.at(10, 2)
        val day = Thresholds.DAY_MILLIS
        val states =
            listOf(
                state(0, FactLevel.TRIED, last = now - 2 * day),
                state(1, FactLevel.RECALLED, last = now - 6 * day),
                state(2, FactLevel.TRIED, last = now - day),
                state(3, FactLevel.TRIED, last = now - Thresholds.HOUR_MILLIS * 12),
                state(4, FactLevel.TRIED, last = now - 7 * day),
                state(5, FactLevel.TRIED, last = null),
                state(6, FactLevel.NEW, last = now - 2 * day),
                state(7, FactLevel.RETAINED_7, last = now - 3 * day),
                state(8, FactLevel.ANCHORED_30, last = now - Thresholds.HOUR_MILLIS),
                state(9, FactLevel.RETAINED_7, last = now - 8 * day),
            )
        assertEquals(WeeklyGoal(5, 2), board(states = states, now = now).weeklyGoal)
        assertEquals(WeeklyGoal(1, 1), board(states = listOf(states[7]), now = now).weeklyGoal)
        assertEquals(WeeklyGoal(2, 0), board(states = states.take(2), now = now).weeklyGoal)
    }

    @Test
    fun aPauseFreezesTheDaysItCovers() {
        val now = Fx.at(10, 2)
        val events = (0..4).flatMap { validDay(it) } + validDay(9)
        val supply = supplyDays(11)
        val paused = board(events, supply = supply, prefs = oldUse.copy(pausedUntil = Fx.at(8)), now = now)
        assertEquals(6, paused.streakDays)
        assertEquals(1, paused.rests)
        assertTrue(paused.streakAtRisk)
        val free = board(events, supply = supply, prefs = oldUse, now = now)
        assertEquals(1, free.streakDays)
        assertEquals(5, free.bestStreak)
    }

    @Test
    fun aPauseWithoutARecordedStartKeepsTheOldWindowOfFourteenDaysBeforeItsEnd() {
        // Same as aPauseFreezesTheDaysItCovers, said by what it forgives: days 5 to 8 are nothing, the run is kept.
        val events = (0..4).flatMap { validDay(it) } + validDay(9)
        val b = board(events, prefs = oldUse.copy(pausedUntil = Fx.at(8), pausedFrom = 0), now = Fx.at(10, 2))
        assertEquals(6, b.streakDays)
        assertEquals(1, b.rests)
    }

    @Test
    fun aPauseSetOnDay15DoesNotSaveTheRunOfDays5To14() {
        val events = (0..4).flatMap { validDay(it) }
        val prefs = oldUse.copy(pausedFrom = Fx.at(15), pausedUntil = Fx.at(16))
        val b = board(events, supply = supplyDays(17), prefs = prefs, now = Fx.at(17, 2))
        // Day 5 uses the rest, day 6 breaks the run: the pause came too late to forgive them.
        assertEquals(0, b.streakDays)
        assertEquals(5, b.bestStreak)
        assertEquals(0, b.rests)
        assertFalse(b.streakAtRisk)
    }

    @Test
    fun aPauseSetInAdvanceFreezesTheDaysItCovers() {
        val events = (0..4).flatMap { validDay(it) } + validDay(9)
        val prefs = oldUse.copy(pausedFrom = Fx.at(5), pausedUntil = Fx.at(8))
        val b = board(events, supply = supplyDays(11), prefs = prefs, now = Fx.at(10, 2))
        assertEquals(6, b.streakDays)
        assertEquals(1, b.rests)
        assertTrue(b.streakAtRisk)
    }

    @Test
    fun aPauseSetInTheFutureDoesNotPauseToday() {
        val prefs = oldUse.copy(pausedFrom = Fx.at(5), pausedUntil = Fx.at(8))
        val b = board(validDay(0) + validDay(1), supply = supplyDays(3), prefs = prefs, now = Fx.at(2, 2))
        assertEquals(2, b.streakDays)
        assertTrue(b.streakAtRisk)
    }

    @Test
    fun aValidDayInsideAPauseStillCounts() {
        val events = (0..2).flatMap { validDay(it) }
        val prefs = oldUse.copy(pausedFrom = Fx.at(1), pausedUntil = Fx.at(3))
        val b = board(events, supply = supplyDays(4), prefs = prefs, now = Fx.at(3, 2))
        assertEquals(3, b.streakDays)
        assertFalse(b.streakAtRisk)
    }

    @Test
    fun aDayInAPauseWithAFewPointsUnderTheGoalIsFrozenNotMissed() {
        val events = validDay(0) + validDay(1) + listOf(Fx.event(0, Fx.at(2, 0), points = 5)) + validDay(3)
        val prefs = oldUse.copy(pausedFrom = Fx.at(2), pausedUntil = Fx.at(2, 5))
        val b = board(events, supply = supplyDays(4), prefs = prefs, now = Fx.at(3, 2))
        assertEquals(3, b.streakDays)
        // No rest was used for day 2.
        assertEquals(1, b.rests)
    }

    @Test
    fun oneWrongAnswerOnADayWithOneItemIsANeutralDayNotABrokenRun() {
        val wrong = Fx.event(0, Fx.at(2, 0), verdict = Verdict.WRONG, points = 1)
        val events = validDay(0) + validDay(1) + wrong + validDay(3)
        val b = board(events, supply = mapOf(d0 + 2 to 1), now = Fx.at(3, 2))
        assertEquals(3, b.streakDays)
        assertEquals(1, b.rests)
    }

    @Test
    fun aWrongAnswerUnderTheGoalOnADayWithNothingToRetrieveIsStillAMissedDay() {
        val wrong = Fx.event(0, Fx.at(2, 0), verdict = Verdict.WRONG, points = 1)
        val events = validDay(0) + validDay(1) + wrong + validDay(3)
        val b = board(events, now = Fx.at(3, 2))
        assertEquals(3, b.streakDays)
        // Day 2 used the rest.
        assertEquals(0, b.rests)
    }

    @Test
    fun theCorrectingRowOfAContestAddsItsPointsAndNothingElse() {
        val original = Fx.event(0, Fx.at(1, 0), verdict = Verdict.PARTIAL, contested = true, points = 4)
        val correction =
            Fx.event(0, Fx.at(1, 0, 1), verdict = Verdict.REJECTED, contested = true, points = 2, itemKey = "contest:7")
        val without = board(listOf(original))
        val b = board(listOf(original, correction))
        assertEquals(without.todayPoints + 2, b.todayPoints)
        assertEquals(without.totalPoints + 2, b.totalPoints)
        assertEquals(without.validAttemptsToday, b.validAttemptsToday)
        assertEquals(1, b.validAttemptsToday)
        assertEquals(without.anchorPoints, b.anchorPoints)
        // Facts of the day: only the original's fact counts, so three facts of 8 points are still needed.
        val twoFactsAndACorrection =
            listOf(Fx.event(0, Fx.at(1, 0), points = 12), Fx.event(1, Fx.at(1, 0, 1), points = 6), correction.copy(points = 6))
        assertFalse(board(twoFactsAndACorrection).goalReached)
        assertEquals(24, board(twoFactsAndACorrection).todayPoints)
    }

    @Test
    fun aPauseStillRunningMakesTodayPausedAndNotAtRisk() {
        val now = Fx.at(10, 2)
        val events = (0..4).flatMap { validDay(it) } + validDay(9)
        val b = board(events, supply = supplyDays(11), prefs = oldUse.copy(pausedUntil = Fx.at(12)), now = now)
        assertEquals(6, b.streakDays)
        assertFalse(b.streakAtRisk)
    }

    @Test
    fun theStreakFieldsAgreeWithTheStreakCalculatorOnTheSameDays() {
        val now = Fx.at(10, 2)
        val events = (0..4).flatMap { validDay(it) } + validDay(9)
        val b = board(events, supply = supplyDays(11), prefs = oldUse.copy(pausedUntil = Fx.at(8)), now = now)
        val days =
            (0..4).map { DayStat(d0 + it, 24, 3, 5) } +
                (5..8).map { DayStat(d0 + it, 0, 0, 5, paused = true) } +
                DayStat(d0 + 9, 24, 3, 5) + DayStat(d0 + 10, 0, 0, 5)
        val r = StreakCalculator.compute(days, 24, d0 + 10, oldUse.firstUseDay + Thresholds.WELCOME_DAYS - 1)
        assertEquals(r.streak, b.streakDays)
        assertEquals(r.best, b.bestStreak)
        assertEquals(r.rests, b.rests)
        assertEquals(r.atRisk, b.streakAtRisk)
    }

    @Test
    fun theGoalReachedWithOneFactOnlyDoesNotCountForTheRun() {
        val today = (0..2).map { Fx.event(0, Fx.at(2, 0, it), points = 8) }
        val b = board(validDay(0) + validDay(1) + today, supply = supplyDays(3), now = Fx.at(2, 2))
        assertEquals(24, b.todayPoints)
        // The points are there, the facts are not: the day is not valid, for the board as for the run.
        assertFalse(b.goalReached)
        assertEquals(2, b.streakDays)
        assertTrue(b.streakAtRisk)
        val three = board(validDay(0) + validDay(1) + validDay(2), supply = supplyDays(3), now = Fx.at(2, 2))
        assertEquals(3, three.streakDays)
        assertFalse(three.streakAtRisk)
    }

    @Test
    fun anOpenedDayWithoutAnswersAndWithEnoughSupplyIsMissedOnTheBoard() {
        val supply = mapOf(d0 to 5, d0 + 1 to 5, d0 + 2 to 5)
        val b = board(validDay(0) + validDay(2), supply = supply, now = Fx.at(2, 2))
        assertEquals(2, b.streakDays)
        assertEquals(0, b.rests)
    }

    @Test
    fun theDoubleDayFlagFollowsDayClock() {
        for (i in 0..20) {
            assertEquals(DayClock.isDoubleDay(d0 + i), board(now = Fx.at(i, 2)).doubleDay)
        }
    }
}
