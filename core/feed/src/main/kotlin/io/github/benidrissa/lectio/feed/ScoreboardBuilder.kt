package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.DayStat
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FactLevel
import io.github.benidrissa.lectio.model.FactState
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Scoreboard
import io.github.benidrissa.lectio.model.WeeklyGoal
import java.time.ZoneId

/** The board, replayed from the log: nothing here is stored, so a reset or a changed rule shows at once. */
object ScoreboardBuilder {
    /**
     * The board at [now]. Events at or before the reset, and events dated more than [Thresholds.FUTURE_DAYS_TOLERATED] day after
     * today, count for nothing. [supply] is the number of items there was to retrieve on each day, as recorded at first opening.
     * A pause marks the days it covers as paused, whatever their points: they freeze the run (a valid day in a pause still counts).
     * It runs from the day of prefs.pausedFrom to the day of prefs.pausedUntil, never more than [Thresholds.PAUSE_MAX_DAYS] days
     * before the last; without a recorded start (0) it is the [Thresholds.PAUSE_MAX_DAYS] days before the end. A pause forgives
     * nothing before it was set. Today is "goal reached" by the same rule as the run: enough points and enough different facts.
     */
    fun build(events: List<FeedEvent>, states: List<FactState>, supply: Map<Long, Int>, prefs: EngagementPrefs, now: Long, zone: ZoneId): Scoreboard {
        val today = DayClock.dayOf(now, zone)
        val counted = FeedHistory.counted(events, prefs, today)
        val todays = counted.filter { it.day == today }
        val todayPoints = todays.sumOf { it.points }
        val validToday = todays.count { FeedHistory.isValidAttempt(it) }
        val totalPoints = counted.sumOf { it.points.toLong() }
        val anchorPoints = counted.sumOf { it.anchorPoints }
        val level = LevelCalc.level(anchorPoints)

        val firstUseDay = if (prefs.firstUseDay > 0) prefs.firstUseDay else counted.minOfOrNull { it.day } ?: today
        val welcomeUntilDay = firstUseDay + Thresholds.WELCOME_DAYS - 1

        val pausedLast = if (prefs.pausedUntil > 0) DayClock.dayOf(prefs.pausedUntil, zone) else null
        val pausedFirst =
            pausedLast?.let { last ->
                val earliest = last - Thresholds.PAUSE_MAX_DAYS
                if (prefs.pausedFrom > 0) maxOf(DayClock.dayOf(prefs.pausedFrom, zone), earliest) else earliest
            }
        val pausedDays = HashSet<Long>()
        if (pausedLast != null && pausedFirst != null) {
            for (d in pausedFirst..minOf(pausedLast, today)) pausedDays.add(d)
        }
        if (prefs.pausedFrom == 0L && now < prefs.pausedUntil) pausedDays.add(today)

        val byDay = counted.groupBy { it.day }
        val allDays = HashSet<Long>()
        allDays.addAll(byDay.keys)
        allDays.addAll(supply.keys)
        allDays.addAll(pausedDays)
        val stats =
            allDays.sorted().map { day ->
                val dayEvents = byDay[day].orEmpty()
                val points = dayEvents.sumOf { it.points }
                // A day counts by the facts worked on: an empty-handed wrong answer is an attempt, not work on a fact.
                val facts = dayEvents.filter { FeedHistory.countsForTheDay(it) }.map { it.factId }.toSet().size
                DayStat(day, points, facts, supply[day] ?: 0, paused = day in pausedDays)
            }
        val todayStat = stats.firstOrNull { it.day == today } ?: DayStat(today, 0, 0, supply[today] ?: 0, paused = today in pausedDays)

        val goalPoints = StreakCalculator.effectiveGoal(prefs.goal.points, today, welcomeUntilDay, supply[today] ?: 0)
        val streak = StreakCalculator.compute(stats, prefs.goal.points, today, welcomeUntilDay)

        return Scoreboard(
            todayPoints = todayPoints, goalPoints = goalPoints, goalReached = StreakCalculator.isValidDay(todayStat, prefs.goal.points, today, welcomeUntilDay),
            streakDays = streak.streak, bestStreak = streak.best, rests = streak.rests, streakAtRisk = streak.atRisk,
            totalPoints = totalPoints, anchorPoints = anchorPoints, level = level, levelName = LevelCalc.name(level),
            toNextLevel = LevelCalc.toNext(anchorPoints),
            ideasRetained7 = states.count { it.level >= FactLevel.RETAINED_7 },
            ideasAnchored30 = states.count { it.level >= FactLevel.ANCHORED_30 },
            dueCount = states.count { val due = it.dueAt; due != null && due <= now },
            welcomeDays = today <= welcomeUntilDay, validAttemptsToday = validToday,
            doubleDay = DayClock.isDoubleDay(today), weeklyGoal = weeklyGoal(states, now),
        )
    }

    /**
     * Ideas retrieved one to six days ago that are still below RETAINED_7 are the ones that can reach it this week (eligible);
     * those at RETAINED_7 or above retrieved in the last seven days are done. Null when there is nothing to aim at.
     */
    private fun weeklyGoal(states: List<FactState>, now: Long): WeeklyGoal? {
        val from = now - Thresholds.WEEKLY_ELIGIBLE_FROM_DAYS * Thresholds.DAY_MILLIS
        val to = now - Thresholds.WEEKLY_ELIGIBLE_TO_DAYS * Thresholds.DAY_MILLIS
        val weekStart = now - Thresholds.WEEK_DAYS * Thresholds.DAY_MILLIS
        val eligible =
            states.count {
                val at = it.lastRetrievalAt
                (it.level == FactLevel.TRIED || it.level == FactLevel.RECALLED) && at != null && at <= from && at >= to
            }
        val done =
            states.count {
                val at = it.lastRetrievalAt
                it.level >= FactLevel.RETAINED_7 && at != null && at > weekStart
            }
        return if (eligible + done == 0) null else WeeklyGoal(eligible + done, done)
    }
}
