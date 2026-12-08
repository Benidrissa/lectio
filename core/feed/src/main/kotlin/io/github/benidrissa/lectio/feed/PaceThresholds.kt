package io.github.benidrissa.lectio.feed

/**
 * The numbers of the adaptation of a run to the person. Indicative, like those of [Thresholds], and kept apart from them: the
 * adaptation changes the order and the length of a run, never a point or a level.
 */
object PaceThresholds {
    // ---- sessions ----

    /** Two answers more than this many minutes apart belong to two sessions. */
    const val SESSION_GAP_MINUTES: Int = 30

    /** How many of the latest sessions the habits are read from. */
    const val PROFILE_SESSIONS: Int = 10

    /** Under this many past sessions, the usual length of a session is not known. */
    const val PROFILE_MIN_SESSIONS: Int = 3

    /** How many of the latest answers the usual time of an answer and the usual rate of success are read from. */
    const val PROFILE_ANSWERS: Int = 30

    /** Under this many answers, neither is known. */
    const val PROFILE_MIN_ANSWERS: Int = 8

    /** Under this many returns, the usual number of days between two days of practice is not known. */
    const val PROFILE_MIN_RETURNS: Int = 3

    // ---- signals ----

    /** This many missed answers in a row are a signal... */
    const val MISSES_IN_A_ROW: Int = 2

    /** ...or this many for a person who usually misses more than half of the time: for them two in a row is an ordinary day. */
    const val MISSES_IN_A_ROW_WHEN_OFTEN_WRONG: Int = 3

    /** The rate of success under which a person is read as "usually missing more than half". */
    const val OFTEN_WRONG_UNDER: Float = 0.5f

    /** An answer this many times slower than the person's usual one breaks the rhythm. */
    const val SLOW_FACTOR: Int = 3

    /** A missed answer given in less than the usual time divided by this was not searched. */
    const val RUSHED_DIVISOR: Int = 4

    /** This many answers in a row with the hint are a signal. */
    const val HINTS_IN_A_ROW: Int = 2

    /** Away for this many days or more (and twice the usual number of days between two days of practice): a return. */
    const val AWAY_MIN_DAYS: Int = 3
    const val AWAY_USUAL_FACTOR: Int = 2

    // ---- weights and levels ----

    const val WEIGHT_MISSES: Int = 2
    const val WEIGHT_MISSES_ONE_MORE: Int = 3
    const val WEIGHT_GAVE_UP: Int = 1
    const val WEIGHT_SKIP: Int = 1
    const val WEIGHT_SKIPS: Int = 2
    const val WEIGHT_PAST_USUAL_LENGTH: Int = 1
    const val WEIGHT_RHYTHM: Int = 1
    const val WEIGHT_HINTS: Int = 1
    const val WEIGHT_START: Int = 2

    /** From this score the drop is coming closer: the surest card left comes next. */
    const val RISING_FROM: Int = 2

    /** From this score it is near: the run ends after the surest card left. */
    const val HIGH_FROM: Int = 3

    // ---- what is done ----

    /** A card is brought forward only when its chance of being found is at least this. */
    const val BREATHER_MIN_CHANCE: Float = 0.6f

    /** The chance given to a fact never asked before: the person read it, and never had to find it. */
    const val NEW_FACT_CHANCE: Float = 0.5f

    /** What a cue (a sentence with a blank) adds to the chance. */
    const val CUE_BONUS: Float = 0.15f

    /** The size of a run that starts gently: after a session that ended on misses, or after days away. */
    const val GENTLE_RUN_SIZE: Int = 3

    // ---- the tutor ----

    /** An idea missed on this many different days in a row, today included, resists: a talk is proposed whatever the risk. */
    const val STUBBORN_DAYS: Int = 2
}
