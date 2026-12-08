package io.github.benidrissa.lectio.feed

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DayClockTest {
    private val paris = ZoneId.of("Europe/Paris")
    private val toronto = ZoneId.of("America/Toronto")

    private fun millis(zone: ZoneId, year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun checkRollover(zone: ZoneId) {
        val date = LocalDate.of(2026, 2, 10).toEpochDay()
        assertEquals(date - 1, DayClock.dayOf(millis(zone, 2026, 2, 10, 3, 59), zone))
        assertEquals(date, DayClock.dayOf(millis(zone, 2026, 2, 10, 4, 0), zone))
        assertEquals(date, DayClock.dayOf(millis(zone, 2026, 2, 10, 23, 59), zone))
        assertEquals(date, DayClock.dayOf(millis(zone, 2026, 2, 11, 3, 59), zone))
    }

    @Test
    fun threeFiftyNineBelongsToTheDayBeforeAndFourToTheDayInUtc() = checkRollover(Fx.UTC)

    @Test
    fun threeFiftyNineBelongsToTheDayBeforeAndFourToTheDayInParis() = checkRollover(paris)

    @Test
    fun threeFiftyNineBelongsToTheDayBeforeAndFourToTheDayInToronto() = checkRollover(toronto)

    @Test
    fun theSameMomentCanBeTwoDifferentDaysInTwoZones() {
        val at = millis(Fx.UTC, 2026, 2, 10, 5, 0)
        assertEquals(LocalDate.of(2026, 2, 10).toEpochDay(), DayClock.dayOf(at, Fx.UTC))
        assertEquals(LocalDate.of(2026, 2, 9).toEpochDay(), DayClock.dayOf(at, toronto))
    }

    @Test
    fun theDayOfChangeToSummerTimeInParisGivesConsecutiveDayNumbers() {
        val before = DayClock.dayOf(millis(paris, 2026, 3, 28, 12, 0), paris)
        val change = DayClock.dayOf(millis(paris, 2026, 3, 29, 12, 0), paris)
        val after = DayClock.dayOf(millis(paris, 2026, 3, 30, 12, 0), paris)
        assertEquals(LocalDate.of(2026, 3, 29).toEpochDay(), change)
        assertEquals(before + 1, change)
        assertEquals(change + 1, after)
        assertEquals(change - 1, DayClock.dayOf(millis(paris, 2026, 3, 29, 3, 30), paris))
        assertEquals(change, DayClock.dayOf(millis(paris, 2026, 3, 29, 4, 0), paris))
    }

    @Test
    fun theDayOfTheFixtureStartIsDayZeroOfTheFixtures() {
        assertEquals(Fx.DAY0, DayClock.dayOf(Fx.T0, Fx.UTC))
        assertEquals(Fx.DAY0, Fx.dayOf(Fx.T0))
    }

    @Test
    fun hourOfIsTheLocalHour() {
        assertEquals(12, DayClock.hourOf(Fx.T0, Fx.UTC))
        assertEquals(13, DayClock.hourOf(Fx.T0, paris))
        assertEquals(7, DayClock.hourOf(Fx.T0, toronto))
        assertEquals(0, DayClock.hourOf(millis(paris, 2026, 2, 10, 0, 0), paris))
        assertEquals(23, DayClock.hourOf(millis(paris, 2026, 2, 10, 23, 59), paris))
    }

    @Test
    fun isDoubleDayIsTheSameForTheSameDay() {
        val first = (Fx.DAY0 until Fx.DAY0 + 500).map { DayClock.isDoubleDay(it) }
        val second = (Fx.DAY0 until Fx.DAY0 + 500).map { DayClock.isDoubleDay(it) }
        assertEquals(first, second)
    }

    @Test
    fun isDoubleDayIsTrueForRoughlyOneDayInSevenOverSevenThousandDays() {
        val count = (Fx.DAY0 until Fx.DAY0 + 7_000).count { DayClock.isDoubleDay(it) }
        assertTrue("count = $count", count in 850..1_150)
    }

    @Test
    fun theDoubleDaysFallOnAtLeastFourDifferentWeekdays() {
        // A linear mix would always pick the same weekday; the weekday of a day number is floorMod(day, 7).
        val weekdays = (Fx.DAY0 until Fx.DAY0 + 7_000).filter { DayClock.isDoubleDay(it) }.map { Math.floorMod(it, 7L) }.toSet()
        assertTrue("weekdays = $weekdays", weekdays.size >= 4)
    }

    @Test
    fun isDoubleDayIsNotTrueOnTwoNeighbouringDaysAndKnowsItsFirstDays() {
        assertTrue(DayClock.isDoubleDay(20_463L))
        assertTrue(!DayClock.isDoubleDay(20_464L))
        assertTrue(!DayClock.isDoubleDay(Fx.DAY0))
    }
}
