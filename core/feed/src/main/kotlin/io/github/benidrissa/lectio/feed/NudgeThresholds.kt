package io.github.benidrissa.lectio.feed

/**
 * Every number of the reminder planner. Kept apart from [Thresholds] on purpose; a figure is changed here and nowhere else.
 * Hours are the hours of the reader's wall clock, not of the day counted from the 04:00 rollover.
 */
object NudgeThresholds {
    // ---- quiet hours ----

    /** The quiet window the reader may only widen: from this hour to [DEFAULT_QUIET_END_HOUR] the next morning. */
    const val DEFAULT_QUIET_START_HOUR: Int = 22
    const val DEFAULT_QUIET_END_HOUR: Int = 8

    /** How far the reader may widen the quiet window on each side; a start or an end beyond that is read as the default. */
    const val QUIET_MAX_EXTENSION_HOURS: Int = 12

    // ---- how many ----

    const val MAX_PER_DAY: Int = 2

    /** The mode "one a day" is one a day, whatever else holds. */
    const val MAX_PER_DAY_DAILY_MODE: Int = 1

    /** This many reminders in a row without the app being opened within [IGNORED_WINDOW_HOURS] makes the cadence gentler. */
    const val IGNORED_BACK_OFF: Int = 3
    const val MAX_PER_DAY_WHEN_IGNORED: Int = 1

    /** After [IGNORED_BACK_OFF] ignored reminders, a reminder is allowed only this many days after the previous one. */
    const val DAYS_BETWEEN_WHEN_IGNORED: Int = 2
    const val IGNORED_WINDOW_HOURS: Int = 24

    /** Two reminders of one day are at least this far apart: the more important one stays, the other is dropped. */
    const val MIN_GAP_MINUTES: Int = 120

    // ---- when ----

    /** How many days after today are planned (0 would be today only). */
    const val HORIZON_DAYS: Int = 1

    /** The reminder "Série en danger" lives between these two moments, inclusive, in minutes after midnight (20:00, 21:30). */
    const val STREAK_WINDOW_START_MINUTE: Int = 20 * 60
    const val STREAK_WINDOW_END_MINUTE: Int = 21 * 60 + 30

    /** No reminder within this time of the person leaving the app: they know. */
    const val AFTER_OPEN_MINUTES: Int = 60

    /** A reminder that fires later than this after its planned moment is no longer shown (the phone slept, the clock moved). */
    const val LATE_TOLERANCE_MINUTES: Int = 120

    /** A reminder that fires this little before its planned moment (the clock was set back a few minutes) is still shown. */
    const val EARLY_TOLERANCE_MINUTES: Int = 5

    // ---- what is worth saying ----

    const val STREAK_MIN_DAYS: Int = 3

    /** "S'efface": an idea whose retrievability goes under this within [FADING_LOOKAHEAD_HOURS]. */
    const val FADING_BELOW: Float = 0.8f
    const val FADING_LOOKAHEAD_HOURS: Int = 24

    // ---- the return after an absence, in local days since the last opening ----

    const val RETURN_AFTER_DAYS: Int = 3
    const val RETURN_SILENT_FROM_DAYS: Int = 7

    /** One last message on this day away, then silence until the person comes back. */
    const val RETURN_LAST_DAY: Int = 14
}
