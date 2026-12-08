package io.github.benidrissa.lectio.feature.feed

import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FactLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

class FluxFormatTest {
    private val paris = ZoneId.of("Europe/Paris")

    private fun at(zone: ZoneId, day: Int, hour: Int, minute: Int = 0): Long = ZonedDateTime.of(2026, 5, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun everyLevelHasItsOwnName() {
        val names = FactLevel.entries.map { FluxFormat.levelName(it) }
        assertEquals(FactLevel.entries.size, names.toSet().size)
    }

    @Test
    fun levelNamesAreThoseOfTheSpecification() {
        val xml = File("src/main/res/values/strings.xml").readText()
        fun text(name: String): String = Regex("<string name=\"$name\">([^<]*)</string>").find(xml)!!.groupValues[1]
        assertEquals("Nouvelle", text("flux_level_new"))
        assertEquals("Essayée", text("flux_level_tried"))
        assertEquals("Retrouvée", text("flux_level_recalled"))
        assertEquals("Retenue à 7 jours", text("flux_level_retained_7"))
        assertEquals("Ancrée à 30 jours", text("flux_level_anchored_30"))
        assertEquals("Durable à 90 jours", text("flux_level_durable_90"))
    }

    @Test
    fun noStringOfTheModuleHasAnExclamationMark() {
        val xml = File("src/main/res/values/strings.xml").readText()
        for (match in Regex("<string name=\"([^\"]*)\">([^<]*)</string>").findAll(xml)) {
            val (name, value) = match.destructured
            if (!name.startsWith("surprise_")) assertFalse("$name has an exclamation mark", value.contains('!'))
        }
    }

    @Test
    fun wordsCountLettersAndDigitsOnly() {
        assertEquals(0, FluxFormat.wordCount(""))
        assertEquals(0, FluxFormat.wordCount("  ... - "))
        assertEquals(1, FluxFormat.wordCount("Se"))
        assertEquals(3, FluxFormat.wordCount("  Se   tester\naide "))
        assertEquals(2, FluxFormat.wordCount("quatre 4"))
    }

    @Test
    fun theHintIsTheFirstLetterAndTheLength() {
        val hint = FluxFormat.hint("Pendant le sommeil profond")!!
        assertEquals("P", hint.firstLetter)
        assertEquals(23, hint.letters)
        assertEquals("P… (23 lettres)", hint.text("23 lettres"))
        assertNull(FluxFormat.hint(" ... "))
    }

    @Test
    fun hoursAreWrittenTheFrenchWay() {
        assertEquals("8 h", FluxFormat.hourLabel(8, 0))
        assertEquals("19 h 30", FluxFormat.hourLabel(19, 30))
        assertEquals("8 h 05", FluxFormat.hourLabel(8, 5))
    }

    @Test
    fun appointmentPartsNameTheDay() {
        val now = at(paris, 28, 12)
        assertEquals(AppointmentParts(AppointmentDay.TONIGHT, 0, 19, 0), FluxFormat.appointmentParts(at(paris, 28, 19), now, paris))
        assertEquals(AppointmentParts(AppointmentDay.TODAY, 0, 15, 0), FluxFormat.appointmentParts(at(paris, 28, 15), now, paris))
        assertEquals(AppointmentParts(AppointmentDay.TOMORROW, 1, 8, 0), FluxFormat.appointmentParts(at(paris, 29, 8), now, paris))
        assertEquals(AppointmentParts(AppointmentDay.IN_DAYS, 3, 19, 30), FluxFormat.appointmentParts(at(paris, 31, 19, 30), now, paris))
        assertNull(AppointmentParts(AppointmentDay.IN_DAYS, 3, 8, 0).dayRes)
    }

    @Test
    fun theFourChoicesLandOnTheirLocalHour() {
        val now = at(paris, 28, 12)
        assertEquals(at(paris, 28, 19), FluxFormat.appointmentAt(AppointmentChoice.TONIGHT, now, paris))
        assertEquals(at(paris, 29, 8), FluxFormat.appointmentAt(AppointmentChoice.TOMORROW_MORNING, now, paris))
        assertEquals(at(paris, 29, 19), FluxFormat.appointmentAt(AppointmentChoice.TOMORROW_EVENING, now, paris))
        assertEquals(at(paris, 31, 8), FluxFormat.appointmentAt(AppointmentChoice.IN_THREE_DAYS, now, paris))
        assertEquals(AppointmentChoice.entries, FluxFormat.choices(now, paris))
    }

    @Test
    fun thisEveningIsNotOfferedOnceItIsGone() {
        val now = at(paris, 28, 20)
        assertFalse(AppointmentChoice.TONIGHT in FluxFormat.choices(now, paris))
        assertEquals(at(paris, 29, 19), FluxFormat.appointmentAt(AppointmentChoice.TONIGHT, now, paris))
    }

    @Test
    fun tomorrowCountsFromTheGameDayAfterMidnight() {
        // 02:00: the day has not rolled over yet, so tomorrow morning is in six hours.
        val now = at(paris, 29, 2)
        assertEquals(at(paris, 29, 8), FluxFormat.appointmentAt(AppointmentChoice.TOMORROW_MORNING, now, paris))
    }

    @Test
    fun afterMidnightTheChoicesAreDistinctAndTheSentenceAgreesWithTheChoice() {
        // 02:00 on the 29th: the game day is still the 28th.
        val now = at(paris, 29, 2)
        val choices = FluxFormat.choices(now, paris)
        assertFalse(AppointmentChoice.TONIGHT in choices)
        assertEquals(choices.size, choices.map { FluxFormat.appointmentAt(it, now, paris) }.toSet().size)
        val morning = FluxFormat.appointmentParts(FluxFormat.appointmentAt(AppointmentChoice.TOMORROW_MORNING, now, paris), now, paris)
        assertEquals(AppointmentParts(AppointmentDay.TOMORROW, 1, 8, 0), morning)
        val inThree = FluxFormat.appointmentParts(FluxFormat.appointmentAt(AppointmentChoice.IN_THREE_DAYS, now, paris), now, paris)
        assertEquals(AppointmentParts(AppointmentDay.IN_DAYS, 3, 8, 0), inThree)
    }

    @Test
    fun aDelayMultiplierIsWrittenWithAFrenchComma() {
        assertEquals("2,5", FluxFormat.factorLabel(2.5f))
        assertEquals("1,5", FluxFormat.factorLabel(1.5f))
        assertEquals("4", FluxFormat.factorLabel(4f))
    }

    @Test
    fun quietHoursCrossMidnight() {
        assertTrue(FluxFormat.isQuietHour(22, 22, 8))
        assertTrue(FluxFormat.isQuietHour(3, 22, 8))
        assertFalse(FluxFormat.isQuietHour(8, 22, 8))
        assertFalse(FluxFormat.isQuietHour(15, 22, 8))
        assertTrue(FluxFormat.isQuietHour(2, 1, 6))
        assertFalse(FluxFormat.isQuietHour(7, 1, 6))
        assertFalse(FluxFormat.isQuietHour(3, 5, 5))
    }

    @Test
    fun lateFollowsTheReadersOwnClockAndHours() {
        val prefs = EngagementPrefs(quietStartHour = 21, quietEndHour = 9)
        assertTrue(FluxFormat.isLate(at(ZoneOffset.UTC, 28, 21, 15), ZoneOffset.UTC, prefs))
        assertFalse(FluxFormat.isLate(at(ZoneOffset.UTC, 28, 20, 59), ZoneOffset.UTC, prefs))
        // The same instant is not late in a zone where it is afternoon.
        assertFalse(FluxFormat.isLate(at(ZoneOffset.UTC, 28, 21, 15), ZoneId.of("America/New_York"), prefs))
    }

    @Test
    fun itIsLateOnlyUntilTheRollOverOfTheDayWhateverTheEndOfTheQuietHoursSays() {
        // The owner gets up at 7 and the quiet hours end at 8: 7:15 is morning.
        val prefs = EngagementPrefs(quietStartHour = 22, quietEndHour = 8)
        assertTrue(FluxFormat.isLate(at(ZoneOffset.UTC, 28, 23), ZoneOffset.UTC, prefs))
        assertTrue(FluxFormat.isLate(at(ZoneOffset.UTC, 28, 2), ZoneOffset.UTC, prefs))
        assertFalse(FluxFormat.isLate(at(ZoneOffset.UTC, 28, 5), ZoneOffset.UTC, prefs))
        assertFalse(FluxFormat.isLate(at(ZoneOffset.UTC, 28, 7, 15), ZoneOffset.UTC, prefs))
        assertFalse(FluxFormat.isLate(at(ZoneOffset.UTC, 28, 21), ZoneOffset.UTC, prefs))
    }

    @Test
    fun theDailyLineCountsWhatIsLeftAtFullPay() {
        assertEquals(16, FluxFormat.answersLeftAtFullPay(14))
        assertEquals(0, FluxFormat.answersLeftAtFullPay(30))
        assertEquals(0, FluxFormat.answersLeftAtFullPay(44))
    }
}
