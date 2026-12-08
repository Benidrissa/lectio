package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.DayStat

/**
 * What the run of days looks like today: [streak] valid days in a row, the [best] it ever reached, the [rests] held, whether
 * today is [atRisk], the days on which a rest was used, and whether a rescue happened today.
 */
data class StreakResult(val streak: Int, val best: Int, val rests: Int, val atRisk: Boolean, val restUsedOn: List<Long>, val rescued: Boolean)

/**
 * The run of days, replayed from the days: never stored.
 *
 * A day is read in this order: VALID (goal reached with enough different facts worked on), else PAUSED (the day is in a pause,
 * whatever its points), else NEUTRAL, else MISSED. PAUSED and NEUTRAL days are skipped, nothing changes. A missed day uses a rest
 * when one is held, otherwise the run goes back to 0 and nothing else is lost. Today is never judged missed:
 * it is still open.
 */
object StreakCalculator {
    /**
     * The goal of one [day]: [goal], halved (half up, at least 1) on a welcome day (up to [welcomeUntilDay]), then at most
     * [Thresholds.GOAL_POINTS_PER_SUPPLY_ITEM] points per item there was to retrieve ([supplyItems] 0 means not recorded: no cap).
     */
    fun effectiveGoal(goal: Int, day: Long, welcomeUntilDay: Long, supplyItems: Int): Int {
        var effective = goal
        if (day <= welcomeUntilDay) effective = maxOf(1, TextKit.roundHalfUp(goal * Thresholds.WELCOME_GOAL))
        if (supplyItems > 0) effective = minOf(effective, Thresholds.GOAL_POINTS_PER_SUPPLY_ITEM * supplyItems)
        return effective
    }

    private enum class Kind { VALID, PAUSED, NEUTRAL, MISSED }

    /**
     * Whether [stat] is a valid day: its points reach the effective goal of [day] (and are above 0), and enough different facts
     * were worked on, that is [Thresholds.STREAK_MIN_FACTS] or all the items there were when there were fewer (a supply that
     * is not recorded, 0, asks for [Thresholds.STREAK_MIN_FACTS]). The run and the board's `goalReached` both use this rule, so
     * the board never says "goal reached" for a day the run will not count.
     */
    fun isValidDay(stat: DayStat, goal: Int, day: Long, welcomeUntilDay: Long): Boolean {
        val needed = effectiveGoal(goal, day, welcomeUntilDay, stat.supplyItems)
        val minFacts = if (stat.supplyItems > 0) minOf(Thresholds.STREAK_MIN_FACTS, stat.supplyItems) else Thresholds.STREAK_MIN_FACTS
        return stat.points >= needed && stat.points > 0 && stat.distinctFacts >= minFacts
    }

    /**
     * Answering never costs more than not answering. On a day with fewer than [Thresholds.NEUTRAL_SUPPLY_UNDER] items to
     * retrieve, a day that is not valid is neutral whatever its points (answering the only card wrongly must not break a run
     * that not opening the feed would have kept). With a supply of 0 (nothing to retrieve, or not recorded) it stays neutral
     * only without points. A day absent from the list is missed.
     */
    private fun classify(stat: DayStat?, goal: Int, day: Long, welcomeUntilDay: Long): Kind =
        when {
            stat == null -> Kind.MISSED
            isValidDay(stat, goal, day, welcomeUntilDay) -> Kind.VALID
            stat.paused -> Kind.PAUSED
            stat.supplyItems < Thresholds.NEUTRAL_SUPPLY_UNDER && (stat.points == 0 || stat.supplyItems > 0) -> Kind.NEUTRAL
            else -> Kind.MISSED
        }

    /**
     * Replays [days] (at most one per day, days after [today] ignored) from the first of them up to [today]. A day missing
     * from the list is a missed day. Starts with [Thresholds.RESTS_AT_FIRST_USE] rest and a run of 0.
     */
    fun compute(days: List<DayStat>, goal: Int, today: Long, welcomeUntilDay: Long = 0): StreakResult {
        val byDay = days.filter { it.day <= today }.associateBy { it.day }
        var rests = Thresholds.RESTS_AT_FIRST_USE
        if (byDay.isEmpty()) return StreakResult(0, 0, rests, false, emptyList(), false)
        var streak = 0
        var best = 0
        val restUsedOn = ArrayList<Long>()
        var brokenDay: Long? = null
        var brokenCount = 0
        var lastRescueDay: Long? = null
        var rescued = false
        var todayKind = Kind.MISSED

        for (day in byDay.keys.minOf { it }..today) {
            val stat = byDay[day]
            val kind = classify(stat, goal, day, welcomeUntilDay)
            if (day == today) todayKind = kind
            when (kind) {
                Kind.PAUSED, Kind.NEUTRAL -> Unit
                Kind.VALID -> {
                    val points = stat!!.points
                    val needed = effectiveGoal(goal, day, welcomeUntilDay, stat.supplyItems)
                    val broke = brokenDay
                    val lastRescue = lastRescueDay
                    val canRescue = broke != null && day == broke + 1 &&
                        points >= TextKit.roundHalfUp(needed * Thresholds.RESCUE_GOAL) &&
                        (lastRescue == null || day - lastRescue >= Thresholds.RESCUE_ONCE_IN_DAYS)
                    if (canRescue) {
                        streak = brokenCount + 1
                        lastRescueDay = day
                        if (day == today) rescued = true
                    } else {
                        streak += 1
                    }
                    brokenDay = null
                    if (streak > best) best = streak
                    if (streak % Thresholds.REST_EVERY_VALID_DAYS == 0) rests = minOf(Thresholds.RESTS_MAX, rests + 1)
                }
                Kind.MISSED ->
                    // A rest protects a run: with no run to protect, a missed day costs nothing and uses nothing.
                    if (day != today && streak > 0) {
                        if (rests > 0) {
                            rests -= 1
                            restUsedOn.add(day)
                        } else {
                            brokenDay = day
                            brokenCount = streak
                            streak = 0
                        }
                    }
            }
        }
        val atRisk = todayKind == Kind.MISSED && streak > 0
        return StreakResult(streak, best, rests, atRisk, restUsedOn, rescued)
    }
}
