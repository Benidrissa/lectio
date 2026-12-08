package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.DayStat

data class StreakResult(val streak: Int, val best: Int, val rests: Int, val atRisk: Boolean, val restUsedOn: List<Long>, val rescued: Boolean)

/** The run of days, replayed from the days: never stored. Body: work package 1. */
object StreakCalculator {
    @Suppress("UNUSED_PARAMETER")
    fun compute(days: List<DayStat>, goal: Int, today: Long, welcomeUntilDay: Long = 0): StreakResult = TODO("WP1")
}
