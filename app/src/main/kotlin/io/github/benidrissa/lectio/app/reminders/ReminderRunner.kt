package io.github.benidrissa.lectio.app.reminders

import io.github.benidrissa.lectio.model.ReviewRepository
import io.github.benidrissa.lectio.model.SettingsRepository
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** Where the notification goes. The real one is [AndroidReminderNotifier]; tests bring their own. */
internal interface ReminderNotifier {
    /** True when a notification would show: the permission is granted and the channel is not switched off. */
    fun canPost(): Boolean

    fun post(dueCount: Int)
}

/** What the reminder remembers between two runs: the day of the last notification, as days since 1970-01-01 in the phone's zone. */
internal interface ReminderMemory {
    var lastNotifiedDay: Long
}

enum class ReminderOutcome { POSTED, REMINDERS_OFF, NOT_ALLOWED, NOTHING_DUE, ALREADY_TODAY, REPLACED_BY_FLUX }

/**
 * What the daily job does when it wakes up: one discreet notification if reminders are on, notifications are allowed and cards are
 * due. Never more than one a day, and nothing at all when nothing is due.
 */
internal class ReminderRunner(
    private val settings: SettingsRepository,
    private val reviews: ReviewRepository,
    private val notifier: ReminderNotifier,
    private val memory: ReminderMemory,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    /** True when Flux is on and its own reminders replace this one, whatever the reminder mode. False when unknown. */
    private val fluxReplaces: suspend () -> Boolean = { false },
) {
    suspend fun run(): ReminderOutcome {
        if (fluxReplaces()) return ReminderOutcome.REPLACED_BY_FLUX
        if (!settings.current().remindersEnabled) return ReminderOutcome.REMINDERS_OFF
        val now = clock()
        val today = Instant.ofEpochMilli(now).atZone(zone()).toLocalDate().toEpochDay()
        if (memory.lastNotifiedDay == today) return ReminderOutcome.ALREADY_TODAY
        if (!notifier.canPost()) return ReminderOutcome.NOT_ALLOWED
        val due = reviews.dueCount(now)
        if (due <= 0) return ReminderOutcome.NOTHING_DUE
        notifier.post(due)
        memory.lastNotifiedDay = today
        return ReminderOutcome.POSTED
    }
}

internal object ReminderTiming {
    /** Milliseconds from [now] to the next time the clock shows [hour] o'clock (tomorrow's when it is that hour already). */
    fun delayUntilHour(now: ZonedDateTime, hour: Int): Long {
        var next = now.withHour(hour.coerceIn(0, 23)).withMinute(0).withSecond(0).withNano(0)
        if (!next.isAfter(now)) next = next.plusDays(1)
        return Duration.between(now, next).toMillis()
    }
}
