package io.github.benidrissa.lectio.feature.feed

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import io.github.benidrissa.lectio.feed.Thresholds
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FactLevel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The four answers to « Quand voulez-vous revoir ? ». */
internal enum class AppointmentChoice { TONIGHT, TOMORROW_MORNING, TOMORROW_EVENING, IN_THREE_DAYS }

/** How far away an appointment is, in the words the sentence uses. */
internal enum class AppointmentDay { TODAY, TONIGHT, TOMORROW, IN_DAYS }

/**
 * An appointment cut into the parts of its sentence: « ce soir », « demain » or « dans 3 jours », then [hour] and [minute] (see
 * [FluxFormat.hourLabel]). [days] is only meaningful for [AppointmentDay.IN_DAYS].
 */
internal data class AppointmentParts(val day: AppointmentDay, val days: Int, val hour: Int, val minute: Int) {
    /** The word for today, tonight and tomorrow; null for [AppointmentDay.IN_DAYS], which is the plural [IN_DAYS_PLURAL]. */
    @get:StringRes
    val dayRes: Int?
        get() =
            when (day) {
                AppointmentDay.TODAY -> R.string.flux_when_today
                AppointmentDay.TONIGHT -> R.string.flux_when_tonight
                AppointmentDay.TOMORROW -> R.string.flux_when_tomorrow
                AppointmentDay.IN_DAYS -> null
            }

    companion object {
        /** « dans %d jours »: the quantity is [days]. */
        @get:PluralsRes
        val IN_DAYS_PLURAL: Int get() = R.plurals.flux_when_in_days
    }
}

/** The help of an expected answer: its first letter and how many letters it has. Shown as « P… (26 lettres) ». */
internal data class FluxHint(val firstLetter: String, val letters: Int) {
    /** [lettersLabel] is the already formatted count, « 26 lettres ». */
    fun text(lettersLabel: String): String = "$firstLetter… ($lettersLabel)"
}

/** The labels of Flux that are logic and not layout. Pure Kotlin: every shown word is a resource id or a number. */
internal object FluxFormat {
    const val EVENING_HOUR: Int = 19
    const val MORNING_HOUR: Int = 8

    @StringRes
    fun levelName(level: FactLevel): Int =
        when (level) {
            FactLevel.NEW -> R.string.flux_level_new
            FactLevel.TRIED -> R.string.flux_level_tried
            FactLevel.RECALLED -> R.string.flux_level_recalled
            FactLevel.RETAINED_7 -> R.string.flux_level_retained_7
            FactLevel.ANCHORED_30 -> R.string.flux_level_anchored_30
            FactLevel.DURABLE_90 -> R.string.flux_level_durable_90
        }

    /** The words that count for « Sûr » and « Pas sûr »: pieces of text with at least one letter or digit. */
    fun wordCount(text: String): Int = text.split(Regex("\\s+")).count { word -> word.any { it.isLetterOrDigit() } }

    /** First letter (or digit) and number of letters or digits of [expected]; null when it has none, or only one or two. */
    fun hint(expected: String): FluxHint? {
        val first = expected.firstOrNull { it.isLetterOrDigit() } ?: return null
        val letters = expected.count { it.isLetterOrDigit() }
        // The first letter of an answer of one or two characters is the answer, or half of it: no hint then.
        if (letters <= 2) return null
        return FluxHint(firstLetter = first.toString(), letters = letters)
    }

    /** A delay multiplier as the French write it: « 2,5 », « 4 ». */
    fun factorLabel(factor: Float): String {
        val rounded = Math.round(factor * 100) / 100.0
        val whole = rounded == Math.floor(rounded)
        return if (whole) rounded.toLong().toString() else rounded.toString().trimEnd('0').replace('.', ',')
    }

    /** « 8 h », « 19 h 30 », « 8 h 05 », with non-breaking spaces. */
    fun hourLabel(hour: Int, minute: Int): String =
        if (minute == 0) "$hour h" else "$hour h ${minute.toString().padStart(2, '0')}"

    /** The local day as the game counts it: it rolls over at [Thresholds.DAY_ROLLOVER_HOUR], not at midnight. */
    fun appDay(now: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(now).atZone(zone).minusHours(Thresholds.DAY_ROLLOVER_HOUR.toLong()).toLocalDate().toEpochDay()

    /**
     * The moment of an appointment, in the local zone: evening 19:00, morning 08:00. Tomorrow and the days after count from the
     * game's day, so « demain matin » at 02:00 is this morning at 08:00. « Ce soir » is never in the past: after 19:00 it
     * becomes tomorrow's 19:00 (the screen does not offer it then, see [choices]).
     */
    fun appointmentAt(choice: AppointmentChoice, now: Long, zone: ZoneId): Long {
        val gameDay = LocalDate.ofEpochDay(appDay(now, zone))
        val moment =
            when (choice) {
                AppointmentChoice.TONIGHT -> {
                    val tonight = tonightAt(now, zone)
                    if (tonight.toInstant().toEpochMilli() > now) tonight else tonight.plusDays(1)
                }
                AppointmentChoice.TOMORROW_MORNING -> gameDay.plusDays(1).atTime(MORNING_HOUR, 0).atZone(zone)
                AppointmentChoice.TOMORROW_EVENING -> gameDay.plusDays(1).atTime(EVENING_HOUR, 0).atZone(zone)
                AppointmentChoice.IN_THREE_DAYS -> gameDay.plusDays(3).atTime(MORNING_HOUR, 0).atZone(zone)
            }
        return moment.toInstant().toEpochMilli()
    }

    /**
     * The choices worth offering now: « ce soir » only while 19:00 is still ahead, and not between midnight and the roll-over
     * hour, when the game's day is still the one before and « demain soir » is that same 19:00.
     */
    fun choices(now: Long, zone: ZoneId): List<AppointmentChoice> {
        val afterMidnight = Instant.ofEpochMilli(now).atZone(zone).hour < Thresholds.DAY_ROLLOVER_HOUR
        return AppointmentChoice.entries.filter {
            it != AppointmentChoice.TONIGHT || (!afterMidnight && tonightAt(now, zone).toInstant().toEpochMilli() > now)
        }
    }

    /** The sentence parts of an appointment at [at], seen from [now]. Days count in game days, like [appointmentAt]. */
    fun appointmentParts(at: Long, now: Long, zone: ZoneId): AppointmentParts {
        val target = Instant.ofEpochMilli(at).atZone(zone)
        val days = (appDay(at, zone) - appDay(now, zone)).toInt()
        val day =
            when {
                days <= 0 -> if (target.hour >= EVENING_FROM_HOUR) AppointmentDay.TONIGHT else AppointmentDay.TODAY
                days == 1 -> AppointmentDay.TOMORROW
                else -> AppointmentDay.IN_DAYS
            }
        return AppointmentParts(day = day, days = days.coerceAtLeast(0), hour = target.hour, minute = target.minute)
    }

    /** True when [hour] is in the quiet hours that start at [start] and end at [end] (a night such as 22 to 8 crosses midnight). */
    fun isQuietHour(hour: Int, start: Int, end: Int): Boolean =
        when {
            start == end -> false
            start > end -> hour >= start || hour < end
            else -> hour in start until end
        }

    /**
     * True when it is late by the reader's own clock: the recap then offers « Terminer » first. It is late from the start of the
     * quiet hours until the day's roll-over of the engine; from then on it is morning, whatever the end of the quiet hours says
     * (the notifications may stay quiet until 8, but someone up at 7 is not told to go to bed).
     */
    fun isLate(now: Long, zone: ZoneId, prefs: EngagementPrefs): Boolean =
        isQuietHour(Instant.ofEpochMilli(now).atZone(zone).hour, prefs.quietStartHour, Thresholds.DAY_ROLLOVER_HOUR)

    /** How many more valid answers of the day are paid in full: « il en reste 16 avant que les points baissent ». */
    fun answersLeftAtFullPay(validAttemptsToday: Int): Int = (Thresholds.DAILY_FULL_UP_TO - validAttemptsToday).coerceAtLeast(0)

    private fun tonightAt(now: Long, zone: ZoneId) =
        Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atTime(EVENING_HOUR, 0).atZone(zone)

    private const val EVENING_FROM_HOUR = 17
}
