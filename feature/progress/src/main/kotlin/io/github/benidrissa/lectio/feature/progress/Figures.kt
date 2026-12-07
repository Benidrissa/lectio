package io.github.benidrissa.lectio.feature.progress

import io.github.benidrissa.lectio.model.ProgressSummary
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One day of the calendar of dots. [epochDay] counts days since 1970-01-01, as [ProgressSummary.activeDays] does. */
internal data class CalendarDay(val epochDay: Long, val active: Boolean, val isToday: Boolean, val isFuture: Boolean)

/** Today as a day number, in the phone's time zone, the same unit as [ProgressSummary.activeDays]. */
internal fun epochDayOf(millis: Long, zone: ZoneId): Long = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().toEpochDay()

/**
 * The last [weeks] weeks as rows of seven days, Monday first, the last row being the current week (the days after [today] are
 * marked as future). So the grid always covers at least the last three weeks and a half, and a week never changes row.
 */
internal fun calendarWeeks(today: Long, activeDays: Collection<Long>, weeks: Int = 4): List<List<CalendarDay>> {
    val active = activeDays.toHashSet()
    val sinceMonday = LocalDate.ofEpochDay(today).dayOfWeek.value - 1
    val first = today - sinceMonday - 7L * (weeks - 1)
    return List(weeks) { week ->
        List(7) { dayOfWeek ->
            val day = first + week * 7L + dayOfWeek
            CalendarDay(day, day in active, day == today, day > today)
        }
    }
}

/** How many dots of [weeks] are filled: the active days of the window, not counting days outside it. */
internal fun activeDaysShown(weeks: List<List<CalendarDay>>): Int = weeks.sumOf { week -> week.count { it.active && !it.isFuture } }

/** Share of [part] in [total], from 0 to 1, for a proportion bar. Zero when there is nothing to measure. */
internal fun proportion(part: Int, total: Int): Float = if (total <= 0) 0f else (part.toFloat() / total).coerceIn(0f, 1f)

/** The same share as a whole percentage, rounded. */
internal fun percent(part: Int, total: Int): Int = Math.round(proportion(part, total) * 100)

/** The one discreet line the screen may show, and only when it was earned. */
internal enum class Encouragement { REVIEWS_REMEMBERED, REGULAR_WEEK }

/**
 * An encouraging line, sober, for something the person did: most of at least five reviews were remembered, or three days or more
 * of activity this week. Never a streak to protect, never a comparison. Null when nothing was earned.
 */
internal fun encouragement(summary: ProgressSummary): Encouragement? =
    when {
        summary.reviewsDone >= MIN_REVIEWS_FOR_PRAISE && summary.reviewsRemembered * 10 >= summary.reviewsDone * 7 -> Encouragement.REVIEWS_REMEMBERED
        summary.activeDaysThisWeek >= MIN_DAYS_FOR_PRAISE -> Encouragement.REGULAR_WEEK
        else -> null
    }

private const val MIN_REVIEWS_FOR_PRAISE = 5
private const val MIN_DAYS_FOR_PRAISE = 3
