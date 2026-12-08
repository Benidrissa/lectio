package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FactLevel
import io.github.benidrissa.lectio.model.FactState
import io.github.benidrissa.lectio.model.NudgeMode
import io.github.benidrissa.lectio.model.ReviewScheduler
import io.github.benidrissa.lectio.model.Scoreboard
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs

/** The five kinds of reminder (the sixth, after "J'ai terminé", comes later). */
enum class NudgeKind { APPOINTMENT, STREAK_IN_DANGER, FADING, ALMOST_THERE, RETURN }

/** The Android channel a reminder belongs to: two, so that the system settings can switch each off. */
enum class NudgeChannel(val id: String, val label: String) {
    APPOINTMENT("lectio_rendezvous", "Rendez-vous"),
    STREAK("lectio_serie", "Série en danger"),
}

/**
 * One reminder: when it is due, what it says (true at the moment [at], computed from the reader's data), what the lock screen
 * says instead, and where it goes. [urgent] reminders are dropped, never moved, when they would fall in quiet hours.
 */
data class Nudge(
    val kind: NudgeKind,
    val at: Long,
    val text: String,
    val lockScreenText: String,
    val channel: NudgeChannel,
    val urgent: Boolean,
)

/** A reminder that was shown, at the moment it was shown. The Android side keeps these (a month is more than enough). */
data class NudgeRecord(val kind: NudgeKind, val shownAt: Long)

/**
 * What the app remembers about reminders and about the reader's comings and goings.
 * [skippedDay]: the day (as [DayClock] counts it) on which "Pas ce soir" was tapped, or null.
 * [lastOpenAt]: the last moment the reader had the app open (leaving it counts), or null when unknown: then nothing is said
 * about an absence.
 */
data class NudgeHistory(
    val shown: List<NudgeRecord> = emptyList(),
    val lastOpenAt: Long? = null,
    val skippedDay: Long? = null,
)

/**
 * Everything the planner reads. [remindersEnabled] and [reminderHour] are the app's existing settings, read and never overridden:
 * false means no reminder at all, the hour (0 to 23) is that of the appointment. [board] and [facts] are as of the moment given to
 * the planner.
 *
 * [facts] must be the ideas the feed can ask, and no other: not those the reader marked as useless, not those of a document that
 * is gone, not those no form can ask. The planner counts what it is given: an idea in this list that the feed does not show
 * makes "6 idées à raviver" untrue, or a reminder for nothing. [restingToday] are those of [facts] that the feed leaves out until
 * the day of the planning ends (skipped twice that day): they count for nothing today and count again tomorrow.
 *
 * [anchorIfRight] is what the feed service says a right answer would really pay, in anchor points, for each idea due at the moment
 * of the planning (the form the feed would choose, the judge that would grade it); an idea that is absent has nothing to gain.
 * Null when nobody can say: then only the step that every form and every judge allows is promised.
 *
 * [paidLeftToday] is how many more answers are paid on the day of the planning, as the feed service counts them; at 0 nothing
 * more is said that day, there is nothing left to gain.
 */
data class NudgeInput(
    val prefs: EngagementPrefs,
    val remindersEnabled: Boolean,
    val reminderHour: Int,
    val board: Scoreboard,
    val facts: List<FactState>,
    val history: NudgeHistory,
    val zone: ZoneId,
    val restingToday: Set<FactId> = emptySet(),
    val anchorIfRight: Map<FactId, Int>? = null,
    val paidLeftToday: Int = Int.MAX_VALUE,
)

/**
 * The quiet hours: nothing is shown from [startHour] included to [endHour] excluded, past midnight if need be. Built by [clamped],
 * which never lets the window be narrower than 22:00 to 08:00 (it only widens it).
 */
class QuietHours private constructor(private val startMs: Long, private val lengthMs: Long) {
    /** The hour (0 to 23) at which the quiet starts. */
    val startHour: Int get() = (startMs / HOUR).toInt()

    /** The hour (0 to 23) at which the quiet ends. */
    val endHour: Int get() = (((startMs + lengthMs) / HOUR) % 24).toInt()

    /** True when the whole day is quiet (the reader widened it to 24 hours or more): then nothing is ever shown. */
    val allDay: Boolean get() = lengthMs >= DAY

    fun isQuiet(at: Long, zone: ZoneId): Boolean = allDay || Math.floorMod(timeOfDayMs(at, zone) - startMs, DAY) < lengthMs

    /** [at] itself when it is not quiet, else the first moment after the quiet, null if the whole day is quiet. */
    fun endFrom(at: Long, zone: ZoneId): Long? {
        if (!isQuiet(at, zone)) return at
        if (allDay) return null
        val remaining = lengthMs - Math.floorMod(timeOfDayMs(at, zone) - startMs, DAY)
        // Wall-clock arithmetic: the end is the local 08:00 (or the chosen hour) even on a night of 23 or 25 hours.
        val local = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDateTime().plus(Duration.ofMillis(remaining))
        return maxOf(ZonedDateTime.ofLocal(local, zone, null).toInstant().toEpochMilli(), at + 1)
    }

    companion object {
        private const val HOUR: Long = 60L * 60 * 1000
        private const val DAY: Long = 24 * HOUR

        private fun timeOfDayMs(at: Long, zone: ZoneId): Long =
            java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalTime().toNanoOfDay() / 1_000_000

        /**
         * The window the reader chose, never narrower than the default. A start later than the default, or more than
         * [NudgeThresholds.QUIET_MAX_EXTENSION_HOURS] hours before it, and an end earlier than the default, or more than that
         * many hours after it, are read as the default: an hour that would narrow the night never does. Hours outside 0 to 23
         * are brought back into it.
         */
        fun clamped(startHour: Int, endHour: Int): QuietHours {
            val s = startHour.coerceIn(0, 23)
            val e = endHour.coerceIn(0, 23)
            val before = Math.floorMod(NudgeThresholds.DEFAULT_QUIET_START_HOUR - s, 24)
            val after = Math.floorMod(e - NudgeThresholds.DEFAULT_QUIET_END_HOUR, 24)
            val extendBefore = if (before <= NudgeThresholds.QUIET_MAX_EXTENSION_HOURS) before else 0
            val extendAfter = if (after <= NudgeThresholds.QUIET_MAX_EXTENSION_HOURS) after else 0
            val defaultLength = Math.floorMod(NudgeThresholds.DEFAULT_QUIET_END_HOUR - NudgeThresholds.DEFAULT_QUIET_START_HOUR, 24)
            val start = (NudgeThresholds.DEFAULT_QUIET_START_HOUR - extendBefore) * HOUR
            val length = minOf(DAY, (defaultLength + extendBefore + extendAfter) * HOUR)
            return QuietHours(start, length)
        }
    }
}

/**
 * The reminders of the app, decided in one place and in pure code: no clock, no storage, no Android.
 *
 * A reminder exists to give a true reason to come back, so every text is computed from the reader's own data at the moment it is
 * meant to be shown, and when in doubt nothing is sent. The same rules are used twice: [next] plans the reminders from [now] and
 * [recheck] asks, when one is about to be shown, whether it is still true (it returns it again with a text computed from the data
 * of that moment). The Android side re-implements no rule.
 */
object NudgePlanner {
    /** What every notification shows on the lock screen: no count, no title. */
    const val LOCK_SCREEN_TEXT: String = "Des idées à raviver"

    private const val MINUTE: Long = 60_000L
    private val urgentKinds = setOf(NudgeKind.STREAK_IN_DANGER)

    /** The kinds that the slot of the reader's hour can say; see [slotAt] for which one it says. */
    private val slotKinds = setOf(NudgeKind.RETURN, NudgeKind.ALMOST_THERE, NudgeKind.FADING, NudgeKind.APPOINTMENT)

    // ---- the two entry points ----

    /**
     * The reminders to schedule from [now]: today and the next day, sorted by time, each already true as of its own moment. Empty
     * when nothing is to be said. Call it again whenever the app is opened or left, a setting changes, a reminder is shown or
     * skipped, and at least once a day; schedule the result and cancel what it replaces.
     *
     * A day holds at most two reminders, of two different sorts. The reminder of the day is at the reader's hour, and says the most
     * telling of what is true then (see [slotAt]). The other is the run of days at risk, in the evening and only in the mode that
     * allows it: it never takes the place of the reader's hour, it comes two hours after it or not at all.
     */
    fun next(now: Long, input: NudgeInput): List<Nudge> {
        if (!switchedOn(input)) return emptyList()
        val zone = input.zone
        val today = DayClock.dayOf(now, zone)
        val gap = NudgeThresholds.MIN_GAP_MINUTES * MINUTE

        // The day before is looked at too: an hour inside the quiet hours is moved to the next morning, which may be this one.
        val daily = java.util.TreeMap<Long, Nudge>()
        for (offset in -1..NudgeThresholds.HORIZON_DAYS) {
            val slot = slotOf(LocalDate.ofEpochDay(today + offset), now, input) ?: continue
            daily.putIfAbsent(DayClock.dayOf(slot.at, zone), slot)
        }

        val planned = ArrayList<Nudge>()
        var lastDay = lastNudgeDay(input)
        for (day in java.util.TreeSet(daily.keys).apply { add(today) }) {
            val room = room(day, input, lastDay)
            if (room <= 0) continue
            val shownAt = shownOn(day, input).map { it.shownAt }
            val ofDay = daily[day]?.takeIf { nudge -> shownAt.none { abs(it - nudge.at) < gap } }
            val streak = if (day == today) streakOf(now, input, shownAt + listOfNotNull(ofDay?.at)) else null
            // When only one fits, it is the reminder of the reader's own hour.
            val taken = listOfNotNull(ofDay, streak).take(room)
            if (taken.isNotEmpty()) lastDay = day
            planned += taken
        }
        return planned.sortedBy { it.at }
    }

    /**
     * Whether [planned] may still be shown at [now]: the reminder with the text of this very moment, or null (show nothing).
     * Null when it is late by more than [NudgeThresholds.LATE_TOLERANCE_MINUTES] or early by more than
     * [NudgeThresholds.EARLY_TOLERANCE_MINUTES], when the reader paused, switched reminders off, reached the goal, opened the app
     * in the meantime, is inside quiet hours (the time zone may have changed) or has had enough reminders today, and when what the
     * text said is no longer true. The slot of the reader's hour says what is true now, whatever it was planned to say: a
     * reminder planned as "almost there" whose level is no longer one idea away comes back as the appointment, not as silence.
     */
    fun recheck(planned: Nudge, now: Long, input: NudgeInput): Nudge? {
        if (planned.at - now > NudgeThresholds.EARLY_TOLERANCE_MINUTES * MINUTE) return null
        if (now - planned.at > NudgeThresholds.LATE_TOLERANCE_MINUTES * MINUTE) return null
        val fresh = (if (planned.kind in slotKinds) slotAt(now, now, input) else evaluate(planned.kind, now, now, input)) ?: return null
        val day = DayClock.dayOf(now, input.zone)
        if (room(day, input, lastNudgeDay(input)) <= 0) return null
        if (shownOn(day, input).any { abs(it.shownAt - now) < NudgeThresholds.MIN_GAP_MINUTES * MINUTE }) return null
        return fresh
    }

    /**
     * What the count of ignored reminders becomes once the fate of one reminder is known: 0 as soon as the app was opened after it
     * (within 24 hours), the previous count plus one when 24 hours went by without any opening, and null while it cannot be said
     * yet. Call it once per reminder shown, when it is not null, and store the result in `EngagementPrefs.ignoredNudges`.
     */
    fun ignoredAfter(ignoredBefore: Int, shownAt: Long, opens: List<Long>, now: Long): Int? {
        val window = NudgeThresholds.IGNORED_WINDOW_HOURS * Thresholds.HOUR_MILLIS
        if (opens.any { it > shownAt && it - shownAt <= window }) return 0
        return if (now - shownAt < window) null else ignoredBefore + 1
    }

    // ---- candidates: where and when each kind would be shown ----

    /** The reminder of the reader's hour on [date], or null when that hour has nothing true to say. */
    private fun slotOf(date: LocalDate, now: Long, input: NudgeInput): Nudge? {
        val desired = appointmentMoment(date, now, input) ?: return null
        val at = fixed(desired, now, input) ?: return null
        return slotAt(at, now, input)
    }

    /**
     * What the slot of the reader's hour says at [at], the most telling of what is true: the return after an absence, else
     * "almost there", else the appointment. When the appointment has only its plain count to say, or nothing, and an idea is
     * fading, the fading idea is said instead: the sentences of a double day and of a run of days keep their turn.
     */
    private fun slotAt(at: Long, now: Long, input: NudgeInput): Nudge? {
        evaluate(NudgeKind.RETURN, at, now, input)?.let { return it }
        evaluate(NudgeKind.ALMOST_THERE, at, now, input)?.let { return it }
        val appointment = evaluate(NudgeKind.APPOINTMENT, at, now, input)
        val zone = input.zone
        val plain = appointment == null || appointmentVariant(at, DayClock.dayOf(at, zone), DayClock.dayOf(now, zone), input) == Variant.PLAIN
        if (plain) evaluate(NudgeKind.FADING, at, now, input)?.let { return it }
        return appointment
    }

    /**
     * The reminder of a run of days at risk, today only: at the first moment of its window that is not in the past, not within an
     * hour of the reader leaving the app, and at least [NudgeThresholds.MIN_GAP_MINUTES] after every other reminder of the day
     * ([others]: the moments of those shown and of the one planned). A reminder that comes later must be as far. When the window
     * leaves no such moment, or when it falls in quiet hours, there is no streak reminder that day: it is dropped, never moved
     * out of its window, and it never takes the place of the reminder of the reader's hour.
     */
    private fun streakOf(now: Long, input: NudgeInput, others: List<Long>): Nudge? {
        val zone = input.zone
        val gap = NudgeThresholds.MIN_GAP_MINUTES * MINUTE
        val date = LocalDate.ofEpochDay(DayClock.dayOf(now, zone))
        val afterOpen = input.history.lastOpenAt?.let { it + NudgeThresholds.AFTER_OPEN_MINUTES * MINUTE } ?: Long.MIN_VALUE
        var at = maxOf(zoned(date, NudgeThresholds.STREAK_WINDOW_START_MINUTE, zone), now, afterOpen)
        for (other in others.sorted()) if (other - at < gap) at = maxOf(at, other + gap)
        return evaluate(NudgeKind.STREAK_IN_DANGER, at, now, input)
    }

    /** The moment of the daily slot on [date]: the appointment the reader chose, if there is one, else the reader's hour. */
    private fun appointmentMoment(date: LocalDate, now: Long, input: NudgeInput): Long? {
        val chosen = input.prefs.appointmentAt
        if (chosen > now - NudgeThresholds.LATE_TOLERANCE_MINUTES * MINUTE) {
            // The reader asked for that moment: no other appointment before it, and it stays the appointment while it is late
            // (a plan made again before a delayed reminder has shown must not send it to the usual hour). The days after it
            // have their usual hour: the plan made when the chosen reminder is shown already holds the next day.
            val chosenDate = java.time.Instant.ofEpochMilli(chosen).atZone(input.zone).toLocalDate()
            if (chosenDate == date) return chosen
            if (date < chosenDate) return null
        }
        return zoned(date, input.reminderHour.coerceIn(0, 23) * 60, input.zone)
    }

    /**
     * A reminder tied to its moment. A moment in quiet hours is first moved to the end of the quiet: that end is the moment,
     * whatever the data said when it was planned. Late by less than the tolerance it is shown now (never inside quiet hours),
     * later than that it is skipped.
     */
    private fun fixed(desired: Long, now: Long, input: NudgeInput): Long? {
        val moment = outOfQuiet(desired, input) ?: return null
        return when {
            moment >= now -> moment
            now - moment > NudgeThresholds.LATE_TOLERANCE_MINUTES * MINUTE -> null
            quiet(input).isQuiet(now, input.zone) -> null
            else -> now
        }
    }

    private fun outOfQuiet(at: Long, input: NudgeInput): Long? =
        quiet(input).endFrom(at, input.zone)

    private fun zoned(date: LocalDate, minuteOfDay: Int, zone: ZoneId): Long =
        ZonedDateTime.of(date, LocalTime.of(minuteOfDay / 60, minuteOfDay % 60), zone).toInstant().toEpochMilli()

    // ---- the rules, for one kind at one moment ----

    private fun switchedOn(input: NudgeInput): Boolean =
        input.prefs.enabled && input.remindersEnabled && input.prefs.nudges != NudgeMode.NONE

    private fun quiet(input: NudgeInput): QuietHours = QuietHours.clamped(input.prefs.quietStartHour, input.prefs.quietEndHour)

    /**
     * The reminder of [kind] as it would be shown at [at], planned from [now] (for [recheck], both are the same moment), or null.
     * Every rule that does not depend on the other reminders is here; the number a day is in [room].
     */
    private fun evaluate(kind: NudgeKind, at: Long, now: Long, input: NudgeInput): Nudge? {
        if (!switchedOn(input)) return null
        if (kind == NudgeKind.STREAK_IN_DANGER && input.prefs.nudges != NudgeMode.DAILY_AND_STREAK) return null
        // The sober mode hides the game (points, run of days, level) on the screen: no reminder names it either.
        if (input.prefs.sober && (kind == NudgeKind.STREAK_IN_DANGER || kind == NudgeKind.ALMOST_THERE)) return null
        val zone = input.zone
        val day = DayClock.dayOf(at, zone)
        val today = DayClock.dayOf(now, zone)
        if (day < today || isPaused(day, input)) return null
        if (input.history.skippedDay == day) return null
        if (quiet(input).isQuiet(at, zone)) return null
        val board = input.board
        val nothingMorePaid = board.validAttemptsToday >= Thresholds.DAILY_REDUCED_UP_TO || input.paidLeftToday <= 0
        if (day == today && (board.goalReached || nothingMorePaid)) return null
        val lastOpen = input.history.lastOpenAt
        if (lastOpen != null && at >= lastOpen && at - lastOpen < NudgeThresholds.AFTER_OPEN_MINUTES * MINUTE) return null
        val away = lastOpen?.let { maxOf(0L, day - DayClock.dayOf(it, zone)).toInt() }
        if (kind != NudgeKind.RETURN && away != null && away >= NudgeThresholds.RETURN_AFTER_DAYS) return null
        if (shownOn(day, input).any { group(it.kind) == group(kind) }) return null
        val due = dueAt(at, today, input).size

        val text: String =
            when (kind) {
                NudgeKind.APPOINTMENT -> if (due >= 1) appointmentText(due, at, day, today, input) else null
                NudgeKind.ALMOST_THERE -> almostThereText(at, today, input)
                NudgeKind.FADING -> fading(now, at, input).let { if (it >= 1) NudgeTexts.fading(it) else null }
                NudgeKind.STREAK_IN_DANGER -> if (due >= 1) streakText(at, day, today, input) else null
                NudgeKind.RETURN -> if (due >= 1) returnText(away, input) else null
            } ?: return null
        return Nudge(
            kind = kind, at = at, text = text, lockScreenText = LOCK_SCREEN_TEXT,
            channel = if (kind == NudgeKind.STREAK_IN_DANGER) NudgeChannel.STREAK else NudgeChannel.APPOINTMENT,
            urgent = kind in urgentKinds,
        )
    }

    private enum class Variant { DOUBLE_DAY, WITH_STREAK, PLAIN }

    /**
     * The ideas due at [at] that the feed would ask then: those of [NudgeInput.facts] whose date has come, less the ones resting
     * until [today] ends when [at] is in that day ([today] is the day of the planning, as [DayClock] counts days).
     */
    private fun dueAt(at: Long, today: Long, input: NudgeInput): List<FactState> {
        val resting = restingAt(at, today, input)
        return input.facts.filter { val d = it.dueAt; d != null && d <= at && it.factId !in resting }
    }

    private fun restingAt(at: Long, today: Long, input: NudgeInput): Set<FactId> =
        if (DayClock.dayOf(at, input.zone) == today) input.restingToday else emptySet()

    private fun appointmentText(due: Int, at: Long, day: Long, today: Long, input: NudgeInput): String =
        when (appointmentVariant(at, day, today, input)) {
            Variant.DOUBLE_DAY -> NudgeTexts.doubleDay()
            Variant.WITH_STREAK -> NudgeTexts.dueWithStreak(due, input.board.streakDays)
            Variant.PLAIN -> NudgeTexts.due(due)
        }

    /** Which sentence the appointment says at [at]; each is true, and they take turns. */
    private fun appointmentVariant(at: Long, day: Long, today: Long, input: NudgeInput): Variant {
        // In the sober mode the appointment says its count and nothing of the game.
        if (input.prefs.sober) return Variant.PLAIN
        val board = input.board
        // The sentence of a double day is said only when an idea due has waited long enough to be paid more that day.
        val longGap = Thresholds.DOUBLE_DAY_MIN_GAP_DAYS * Thresholds.DAY_MILLIS
        val paidMore = dueAt(at, today, input).any { at - lastExposure(it, it.dueAt ?: at) >= longGap }
        if (DayClock.isDoubleDay(day) && paidMore) return Variant.DOUBLE_DAY
        // On a later day the run of days is true only if today's goal is already behind: otherwise it may be lost by then.
        val streakHolds = board.streakDays >= 1 && (day == today || !board.streakAtRisk)
        // One day in two, so that the sentence changes; and every time the appointment falls in the evening window of a run at
        // risk: no streak reminder can follow it there, so it is the one that names the run.
        val aloneTonight = day == today && board.streakAtRisk && inStreakWindow(at, input.zone)
        return if (streakHolds && (Math.floorMod(day, 2L) == 1L || aloneTonight)) Variant.WITH_STREAK else Variant.PLAIN
    }

    /** Where the schedule of an idea started: its due date less the interval of its step, or its last retrieval when that is later. */
    private fun lastExposure(state: FactState, dueAt: Long): Long =
        maxOf(dueAt - ReviewScheduler.intervalDays(state.step) * Thresholds.DAY_MILLIS, state.lastRetrievalAt ?: Long.MIN_VALUE)

    /**
     * "One more idea" is said only when a right answer on an idea due would really bring the next level.
     *
     * When the feed service has said what a right answer would pay ([NudgeInput.anchorIfRight]), that is the measure: it knows the
     * form it would choose and who would grade. When nobody can say, only the step up to RECALLED is promised, the one that
     * every form of question and every judge allows: the levels above need a real gap, a form that does not give the answer away
     * and a judge other than the person (an answer the person grades, in the self-graded mode or because it is too long to be
     * compared, and a sentence with a blank both stop at RECALLED). The points of that step are counted as a level regained
     * (halved), which is never more than the truth.
     */
    private fun almostThereText(at: Long, today: Long, input: NudgeInput): String? {
        val board = input.board
        if (board.toNextLevel <= 0) return null
        val due = dueAt(at, today, input)
        val known = input.anchorIfRight
        val enough =
            if (known != null) {
                due.any { (known[it.factId] ?: 0) >= board.toNextLevel }
            } else {
                due.any { it.level < FactLevel.RECALLED && FactLevels.anchorPoints(it.level, FactLevel.RECALLED, regained = true) >= board.toNextLevel }
            }
        return if (enough) NudgeTexts.almostThere(board.level + 1) else null
    }

    private fun streakText(at: Long, day: Long, today: Long, input: NudgeInput): String? {
        val board = input.board
        if (day != today || board.streakDays < NudgeThresholds.STREAK_MIN_DAYS || !board.streakAtRisk || board.goalReached) return null
        if (!inStreakWindow(at, input.zone)) return null
        val missing = board.goalPoints - board.todayPoints
        // The points are there and the day is still not valid: a valid day also takes a few different ideas, and one or two of
        // them are missing. No figure is given, the board does not carry that count.
        if (missing <= 0) return NudgeTexts.streakIdeas(board.streakDays, keeps = board.rests == 0)
        return NudgeTexts.streak(board.streakDays, missing, keeps = board.rests == 0)
    }

    /** Whether [at] is in the evening window of the streak reminder, both ends included, read on the reader's wall clock. */
    private fun inStreakWindow(at: Long, zone: ZoneId): Boolean {
        val minute = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalTime().toNanoOfDay() / 60_000_000_000.0
        return minute >= NudgeThresholds.STREAK_WINDOW_START_MINUTE && minute <= NudgeThresholds.STREAK_WINDOW_END_MINUTE
    }

    private fun returnText(away: Int?, input: NudgeInput): String? {
        val lastOpen = input.history.lastOpenAt ?: return null
        val sinceOpen = input.history.shown.count { it.kind == NudgeKind.RETURN && it.shownAt > lastOpen }
        return when {
            away == null -> null
            away in NudgeThresholds.RETURN_AFTER_DAYS until NudgeThresholds.RETURN_SILENT_FROM_DAYS && sinceOpen == 0 -> NudgeTexts.comeBack()
            away == NudgeThresholds.RETURN_LAST_DAY && sinceOpen < 2 -> NudgeTexts.lastComeBack()
            else -> null
        }
    }

    /** How many ideas are above [NudgeThresholds.FADING_BELOW] at [at] and under it [NudgeThresholds.FADING_LOOKAHEAD_HOURS] later. */
    private fun fading(now: Long, at: Long, input: NudgeInput): Int {
        val later = at + NudgeThresholds.FADING_LOOKAHEAD_HOURS * Thresholds.HOUR_MILLIS
        val resting = restingAt(at, DayClock.dayOf(now, input.zone), input)
        return input.facts.count {
            // An idea never retrieved has nothing yet to lose; the model only knows where a retrieved one stands.
            it.factId !in resting && it.lastRetrievalAt != null && retrievabilityAt(it, now, at) >= NudgeThresholds.FADING_BELOW &&
                retrievabilityAt(it, now, later) < NudgeThresholds.FADING_BELOW
        }
    }

    /** The retrievability the state carries as of [now], carried forward to [at] with the same curve (0.9 per interval of its step). */
    private fun retrievabilityAt(state: FactState, now: Long, at: Long): Float {
        if (at <= now) return state.retrievability
        val interval = ReviewScheduler.intervalDays(state.step) * Thresholds.DAY_MILLIS
        val elapsed = (at - now).toDouble() / interval
        return (state.retrievability * Math.pow(Thresholds.RETRIEVABILITY_AT_INTERVAL.toDouble(), elapsed)).toFloat()
    }

    private fun isPaused(day: Long, input: NudgeInput): Boolean {
        val until = input.prefs.pausedUntil
        if (until <= 0 || day > DayClock.dayOf(until, input.zone)) return false
        val from = input.prefs.pausedFrom
        return from <= 0 || day >= DayClock.dayOf(from, input.zone)
    }

    // ---- how many, and which wins ----

    /** Two sorts of reminder, one of each a day at most: the run of days at risk (1), and the reminder of the reader's hour (0). */
    private fun group(kind: NudgeKind): Int = if (kind == NudgeKind.STREAK_IN_DANGER) 1 else 0

    private fun shownOn(day: Long, input: NudgeInput): List<NudgeRecord> =
        input.history.shown.filter { DayClock.dayOf(it.shownAt, input.zone) == day }

    private fun lastNudgeDay(input: NudgeInput): Long =
        maxOf(input.prefs.lastNudgeDay, input.history.shown.maxOfOrNull { DayClock.dayOf(it.shownAt, input.zone) } ?: Long.MIN_VALUE)

    /** How many more reminders [day] can take: the cap of the mode and of the back-off, less those shown, and 0 on a skipped day or too soon after the last. */
    private fun room(day: Long, input: NudgeInput, lastDay: Long): Int {
        if (input.history.skippedDay == day) return 0
        val backedOff = input.prefs.ignoredNudges >= NudgeThresholds.IGNORED_BACK_OFF
        var cap = if (input.prefs.nudges == NudgeMode.DAILY) NudgeThresholds.MAX_PER_DAY_DAILY_MODE else NudgeThresholds.MAX_PER_DAY
        if (backedOff) cap = minOf(cap, NudgeThresholds.MAX_PER_DAY_WHEN_IGNORED)
        // The counter of the preferences says a reminder was shown that day even when the list of records does not hold it.
        val shown = maxOf(shownOn(day, input).size, if (input.prefs.lastNudgeDay == day) 1 else 0)
        if (backedOff && shown == 0 && day - lastDay < NudgeThresholds.DAYS_BETWEEN_WHEN_IGNORED) return 0
        return cap - shown
    }
}

/** The French of every reminder. Sober, « vous », no exclamation mark; a no-break space before : ? and between a number and its unit. */
internal object NudgeTexts {
    private const val NBSP = '\u00A0'

    /** The feed looks at [Thresholds.FACTS_MAX] ideas at most: beyond that the exact count is not what the reader would find. */
    private fun ideas(n: Int): String =
        when {
            n == 1 -> "Une idée"
            n > Thresholds.FACTS_MAX -> "Plus de ${Thresholds.FACTS_MAX}${NBSP}idées"
            else -> "$n${NBSP}idées"
        }
    private fun days(n: Int): String = "$n${NBSP}jour" + if (n > 1) "s" else ""
    private fun points(n: Int): String = "$n${NBSP}point" + if (n > 1) "s" else ""

    fun due(n: Int): String = "${ideas(n)} à raviver, quand vous voulez."

    fun dueWithStreak(n: Int, streak: Int): String = "${ideas(n)} à raviver. Série$NBSP: ${days(streak)}."

    /** The real multiplier and gap of the double day, read from the rules of the game. */
    fun doubleDay(): String {
        val factor = Thresholds.DOUBLE_DAY.toString().replace('.', ',')
        return "Aujourd'hui, les rappels à ${days(Thresholds.DOUBLE_DAY_MIN_GAP_DAYS)} et plus comptent x$factor."
    }

    fun almostThere(level: Int): String = "Une idée de plus pour passer au niveau$NBSP$level."

    fun streak(streak: Int, missing: Int, keeps: Boolean): String =
        "Série de ${days(streak)}$NBSP: encore ${points(missing)} pour la ${if (keeps) "garder" else "prolonger"} ce soir."

    fun streakIdeas(streak: Int, keeps: Boolean): String =
        "Série de ${days(streak)}$NBSP: encore une idée ou deux pour la ${if (keeps) "garder" else "prolonger"} ce soir."

    fun fading(n: Int): String =
        if (n == 1) "Une idée de votre lecture risque de s'effacer. Un rappel aide à la garder."
        else "$n${NBSP}idées de votre lecture risquent de s'effacer. Un rappel aide à les garder."

    fun comeBack(): String = "Vos idées vous attendent. Un court passage, quand vous voulez$NBSP?"

    fun lastComeBack(): String = "Vos idées sont toujours là. Ce sera le dernier rappel."
}
