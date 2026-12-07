package io.github.benidrissa.lectio.feature.reviews

import java.time.Instant
import java.time.ZoneId

internal enum class WhenKind { TODAY, TOMORROW, DAYS, MONTHS, YEARS }

/**
 * When a card comes back, in the words of the screen: « demain », « dans 7 jours », « dans 6 mois ».
 * Kept free of Android so that it is tested as plain Kotlin; [text] turns it into French.
 */
internal data class WhenLabel(val kind: WhenKind, val count: Int = 0, val timeOfDay: String? = null)

private const val NO_BREAK_SPACE = " "

/** The label for a delay of [days] days, as the ladder of the scheduler gives them (1, 7, 30, 75, 180, 365). */
internal fun whenLabelForInterval(days: Int): WhenLabel =
    when {
        days <= 0 -> WhenLabel(WhenKind.TODAY)
        days == 1 -> WhenLabel(WhenKind.TOMORROW)
        days <= 90 -> WhenLabel(WhenKind.DAYS, days)
        days < 365 -> WhenLabel(WhenKind.MONTHS, (days + 15) / 30)
        else -> WhenLabel(WhenKind.YEARS, maxOf(1, days / 365))
    }

/**
 * The label for a card falling due at [dueAt], seen from [now], counted in calendar days of the phone's time zone: a card due at
 * 18 h tonight is « aujourd'hui à 18 h », one due at 7 h the next morning is « demain » even if it is only a few hours away.
 */
internal fun whenLabelForInstant(dueAt: Long, now: Long, zone: ZoneId): WhenLabel {
    val due = Instant.ofEpochMilli(dueAt).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay()
    val days = (due.toLocalDate().toEpochDay() - today).toInt()
    val label = whenLabelForInterval(days)
    if (label.kind != WhenKind.TODAY || dueAt <= now) return label
    val time = due.toLocalTime()
    val text = if (time.minute == 0) "${time.hour}${NO_BREAK_SPACE}h" else "${time.hour}${NO_BREAK_SPACE}h${NO_BREAK_SPACE}${time.minute.toString().padStart(2, '0')}"
    return label.copy(timeOfDay = text)
}
