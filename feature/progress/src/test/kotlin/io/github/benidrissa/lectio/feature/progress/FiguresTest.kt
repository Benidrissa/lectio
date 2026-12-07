package io.github.benidrissa.lectio.feature.progress

import io.github.benidrissa.lectio.model.ProgressSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

class FiguresTest {
    // 2023-11-14 is a Tuesday.
    private val tuesday = LocalDate.of(2023, 11, 14).toEpochDay()

    @Test
    fun `the calendar has four weeks of seven days, Monday first, ending with the current week`() {
        val weeks = calendarWeeks(tuesday, emptyList())
        assertEquals(4, weeks.size)
        assertTrue(weeks.all { it.size == 7 })
        weeks.forEach { assertEquals(DayOfWeek.MONDAY, LocalDate.ofEpochDay(it.first().epochDay).dayOfWeek) }
        assertEquals(tuesday - 1, weeks.last().first().epochDay)
        assertEquals(tuesday - 22, weeks.first().first().epochDay)
    }

    @Test
    fun `today is marked once and the days after it are in the future`() {
        val days = calendarWeeks(tuesday, emptyList()).flatten()
        assertEquals(listOf(tuesday), days.filter { it.isToday }.map { it.epochDay })
        assertEquals(5, days.count { it.isFuture })
        assertTrue(days.filter { it.isFuture }.all { it.epochDay > tuesday })
    }

    @Test
    fun `active days are filled and others are not`() {
        val active = listOf(tuesday, tuesday - 1, tuesday - 9, tuesday - 30)
        val weeks = calendarWeeks(tuesday, active)
        val filled = weeks.flatten().filter { it.active }.map { it.epochDay }.toSet()
        // The day thirty days back is before the first row.
        assertEquals(setOf(tuesday, tuesday - 1, tuesday - 9), filled)
        assertEquals(3, activeDaysShown(weeks))
    }

    @Test
    fun `on a Monday the current week has one day so far, on a Sunday it is complete`() {
        val monday = LocalDate.of(2023, 11, 13).toEpochDay()
        val onMonday = calendarWeeks(monday, emptyList())
        assertEquals(monday, onMonday.last().first().epochDay)
        assertTrue(onMonday.last().first().isToday)
        assertEquals(6, onMonday.flatten().count { it.isFuture })

        val sunday = LocalDate.of(2023, 11, 19).toEpochDay()
        val onSunday = calendarWeeks(sunday, emptyList())
        assertEquals(sunday, onSunday.last().last().epochDay)
        assertEquals(0, onSunday.flatten().count { it.isFuture })
    }

    @Test
    fun `a day number follows the time zone of the phone`() {
        val instant = ZonedDateTime.of(2023, 11, 14, 23, 30, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(tuesday, epochDayOf(instant, ZoneOffset.UTC))
        assertEquals(tuesday + 1, epochDayOf(instant, ZoneId.of("Pacific/Auckland")))
        assertEquals(tuesday, epochDayOf(instant, ZoneId.of("America/Montreal")))
    }

    @Test
    fun `proportions stay between zero and one`() {
        assertEquals(0.75f, proportion(9, 12), 0.0001f)
        assertEquals(0f, proportion(0, 0), 0f)
        assertEquals(0f, proportion(3, 0), 0f)
        assertEquals(1f, proportion(5, 3), 0f)
        assertEquals(69, percent(11, 16))
        assertEquals(100, percent(4, 4))
        assertEquals(0, percent(0, 7))
    }

    @Test
    fun `nothing earned, nothing said`() {
        assertNull(encouragement(ProgressSummary()))
        assertNull(encouragement(ProgressSummary(reviewsDone = 4, reviewsRemembered = 4, activeDaysThisWeek = 2)))
        assertNull(encouragement(ProgressSummary(reviewsDone = 10, reviewsRemembered = 6)))
        assertNull(encouragement(ProgressSummary(activeDaysThisWeek = 2)))
    }

    @Test
    fun `most reviews remembered, or three days this week, earn one line`() {
        assertEquals(Encouragement.REVIEWS_REMEMBERED, encouragement(ProgressSummary(reviewsDone = 10, reviewsRemembered = 7)))
        assertEquals(Encouragement.REGULAR_WEEK, encouragement(ProgressSummary(activeDaysThisWeek = 3)))
        // One line only: the reviews come first.
        assertEquals(
            Encouragement.REVIEWS_REMEMBERED,
            encouragement(ProgressSummary(reviewsDone = 8, reviewsRemembered = 8, activeDaysThisWeek = 5)),
        )
    }
}
