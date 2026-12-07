package io.github.benidrissa.lectio.feature.reviews

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

class DueLabelsTest {
    private fun at(zone: ZoneId, year: Int, month: Int, day: Int, hour: Int, minute: Int = 0): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun `the ladder of the scheduler is said in days, months and years`() {
        assertEquals(WhenLabel(WhenKind.TOMORROW), whenLabelForInterval(1))
        assertEquals(WhenLabel(WhenKind.DAYS, 7), whenLabelForInterval(7))
        assertEquals(WhenLabel(WhenKind.DAYS, 30), whenLabelForInterval(30))
        assertEquals(WhenLabel(WhenKind.DAYS, 75), whenLabelForInterval(75))
        assertEquals(WhenLabel(WhenKind.MONTHS, 6), whenLabelForInterval(180))
        assertEquals(WhenLabel(WhenKind.YEARS, 1), whenLabelForInterval(365))
        assertEquals(WhenLabel(WhenKind.TODAY), whenLabelForInterval(0))
    }

    @Test
    fun `days are counted on the calendar of the phone, not in blocks of 24 hours`() {
        val zone = ZoneId.of("Europe/Paris")
        val now = at(zone, 2026, 3, 10, 23, 30)
        assertEquals(WhenLabel(WhenKind.TOMORROW), whenLabelForInstant(at(zone, 2026, 3, 11, 7), now, zone))
        assertEquals(WhenLabel(WhenKind.DAYS, 2), whenLabelForInstant(at(zone, 2026, 3, 12, 0, 5), now, zone))
    }

    @Test
    fun `a card due later today says at what time`() {
        val now = at(ZoneOffset.UTC, 2026, 3, 10, 9)
        assertEquals(WhenLabel(WhenKind.TODAY, timeOfDay = "18 h"), whenLabelForInstant(at(ZoneOffset.UTC, 2026, 3, 10, 18), now, ZoneOffset.UTC))
        assertEquals(
            WhenLabel(WhenKind.TODAY, timeOfDay = "18 h 05"),
            whenLabelForInstant(at(ZoneOffset.UTC, 2026, 3, 10, 18, 5), now, ZoneOffset.UTC),
        )
    }

    @Test
    fun `a card already due is today without a time`() {
        val now = at(ZoneOffset.UTC, 2026, 3, 10, 9)
        val label = whenLabelForInstant(now - 3_600_000, now, ZoneOffset.UTC)
        assertEquals(WhenKind.TODAY, label.kind)
        assertNull(label.timeOfDay)
    }

    @Test
    fun `the estimated duration is about half a minute a card, rounded up`() {
        assertEquals(0, estimatedMinutes(0))
        assertEquals(1, estimatedMinutes(1))
        assertEquals(1, estimatedMinutes(2))
        assertEquals(2, estimatedMinutes(3))
        assertEquals(5, estimatedMinutes(9))
        assertEquals(30, estimatedMinutes(60))
    }
}
