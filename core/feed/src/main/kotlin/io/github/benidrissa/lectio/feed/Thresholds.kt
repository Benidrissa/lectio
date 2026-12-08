package io.github.benidrissa.lectio.feed

/**
 * Indicatif, revu après trois semaines d'usage.
 *
 * Every number of the rules of the game, and nothing else. No other file of the code base writes a rate, a delay or a count:
 * they read it here. The values are judgement and common practice, not results of a study; a test pins them so that a change
 * shows in review.
 */
object Thresholds {
    // ---- time ----

    const val HOUR_MILLIS: Long = 60L * 60 * 1000
    const val DAY_MILLIS: Long = 24 * HOUR_MILLIS
    const val HOURS_PER_DAY: Float = 24f
    const val WEEK_DAYS: Int = 7

    /** A day runs from 04:00 to 04:00, local time: an answer given after midnight still belongs to the evening. */
    const val DAY_ROLLOVER_HOUR: Int = 4

    // ---- judging a card (free answer) ----

    /** Share of the key stems of the expected answer found in the attempt: this much and more is right. */
    const val CARD_RIGHT_COVERAGE: Float = 0.60f

    /** From this much up to [CARD_RIGHT_COVERAGE]: partly right. Below: wrong. */
    const val CARD_PARTIAL_COVERAGE: Float = 0.30f

    /** An expected answer of this many stems or fewer needs all of them to be right. */
    const val CARD_ALL_STEMS_UP_TO: Int = 2

    /** An expected answer longer than this many words is not judged by the rules alone: the person grades too. */
    const val LONG_ANSWER_WORDS: Int = 12

    /** Rules say wrong under this coverage while the person says right: credited as partly right, and logged as a disagreement. */
    const val DISAGREEMENT_COVERAGE: Float = 0.15f

    /** "Ma réponse était juste" is open only to an attempt with at least this coverage: there must be content to contest. */
    const val CONTEST_MIN_COVERAGE: Float = 0.20f

    /**
     * A wrong answer that holds less than this share of what was expected came back empty-handed: it is paid as any attempt,
     * but its fact is not one of the facts worked on that day (a day is not earned by typing four words of any kind).
     */
    const val EMPTY_ANSWER_UNDER_COVERAGE: Float = 0.20f

    // ---- judging a sentence with a blank ----

    const val CLOZE_MIN_TOKENS: Int = 7
    const val CLOZE_MAX_TOKENS: Int = 45

    /** A word must have at least this many letters to be blanked as "the rarest long word". */
    const val CLOZE_LONG_WORD_LETTERS: Int = 6

    /**
     * One wrong letter, never the first, is forgiven in a word of at least this many letters; never two (two letters turn
     * "intracellulaire" into "extracellulaire", and the first letter turns "afférent" into "efférent").
     */
    const val CLOZE_ONE_EDIT_MIN_LENGTH: Int = 7

    /** A figure hidden by a blank may be given with at most this many other words ("3,5 kg", "environ 4 éléments"). */
    const val CLOZE_FIGURE_OTHER_WORDS_MAX: Int = 2

    /** At most one blank per fact in this many days. */
    const val CLOZE_PER_FACT_DAYS: Int = 3

    // ---- what counts as an attempt (the gate before any point) ----

    /** A card needs this many words, or as many as the expected answer has when it has fewer. */
    const val CARD_MIN_WORDS: Int = 4
    const val CLOZE_MIN_WORDS: Int = 1

    /** More than this share of repeated words: not an attempt. */
    const val MAX_REPEATED_TOKEN_SHARE: Float = 0.60f

    /** At least this share of the tokens must be words made of letters. */
    const val MIN_ALPHABETIC_TOKEN_SHARE: Float = 0.50f

    /** An attempt is compared with this many of the person's latest ones... */
    const val RECENT_ATTEMPTS: Int = 20

    /**
     * The specification's "repeat when this share of its words is shared with one of them". NOT APPLIED: the text of an attempt
     * is never stored, only a number made from it, so the repeat test is an exact one (the same words in the same order, on
     * texts of [CARD_MIN_WORDS] words or more). Kept as the number to use the day a comparable trace is stored.
     */
    const val RECENT_ATTEMPT_OVERLAP: Float = 0.90f

    /** More than this share of its words being the question's words, in the same order: a copy of the question. */
    const val QUESTION_COPY_SHARE: Float = 0.70f

    /** Length, in words, of the runs compared with the source sentence. */
    const val COPY_RUN_WORDS: Int = 5

    /** More than this share of its runs of [COPY_RUN_WORDS] words standing as they are in the source: a copy. */
    const val COPY_RUN_SHARE: Float = 0.60f

    /** More characters than this arriving in one change of a typed text: a paste. */
    const val PASTE_CHARS: Int = 20

    /** Keyword salad: this share of the words or more are keywords of the answer... */
    const val SALAD_KEYWORD_SHARE: Float = 0.70f

    /** ...with fewer than this share of function words... */
    const val SALAD_FUNCTION_WORD_SHARE: Float = 0.10f

    /** ...in an attempt of this many words or more. */
    const val SALAD_MIN_WORDS: Int = 8

    /**
     * A list of guesses, refused outright: a card answer with more different content words than this, and more than
     * [GUESS_LIST_KEYS_PER_EXPECTED] times those of the expected answer. Set very high: an honest answer is never refused,
     * even one dictated at length; below it, a list of guesses is not refused but cannot be right (see [DILUTED_SAID_PER_FOUND]).
     */
    const val GUESS_LIST_MIN_KEYS: Int = 20
    const val GUESS_LIST_KEYS_PER_EXPECTED: Int = 4

    /**
     * The little words of an answer ("sur", "mais") are heard as the unaccented spelling of an expected word ("sûr", "maïs")
     * only when the answer has at most this many words more than the expected one. In a longer answer they are what they
     * look like: little words.
     */
    const val LITTLE_WORD_SLACK: Int = 1

    /**
     * A diluted answer: to an expected answer of at most [DILUTED_MAX_EXPECTED_KEYS] keys, an answer that says at least
     * [DILUTED_MIN_SAID_KEYS] different content words beside those of the question, and at least [DILUTED_SAID_PER_FOUND] times as many as the expected keys found: few of them are
     * expected ones. The judge only counts the expected keys it finds, so a dozen guesses would hold the right one: such an
     * answer is at most partly right, and so raises no level. Twelve capitals for "Paris" are diluted (1 in 12); a sentence
     * that gives the answer and explains it in a few words is not.
     */
    const val DILUTED_MAX_EXPECTED_KEYS: Int = 3
    const val DILUTED_MIN_SAID_KEYS: Int = 8
    const val DILUTED_SAID_PER_FOUND: Int = 4

    /**
     * Only an answer that reads like a list can be diluted: one where less than this share of the words are little words. A
     * sentence that gives the answer and explains it, however long, has about half of its words little ones; a row of guesses
     * has almost none. (Guesses joined by "ou" pass: the model judge will close that; an honest reader must not pay for it.)
     */
    const val DILUTED_LITTLE_WORD_SHARE: Float = 0.30f

    // ---- points ----

    const val BASE_CLOZE: Int = 2
    const val BASE_CARD: Int = 3
    const val BASE_SAY_AGAIN: Int = 4
    const val BASE_EXPLAIN: Int = 6
    const val BASE_PREDICT: Int = 2

    const val OUTCOME_RIGHT: Float = 1.0f
    const val OUTCOME_PARTIAL: Float = 0.6f
    const val OUTCOME_WRONG: Float = 0.3f
    const val OUTCOME_CONTESTED: Float = 0.5f

    /** A verdict the person gave themselves pays half. */
    const val EVIDENCE_SELF: Float = 0.5f

    /** So does an answer helped by the hint. */
    const val HINT: Float = 0.5f

    /** Answered before its due date. */
    const val TIMING_EARLY: Float = 0.5f

    /** The second chance after a miss in the same run. */
    const val TIMING_RELEARN: Float = 0.5f

    /** Early answers that still pay in one day; after that they pay nothing. */
    const val EARLY_PAID_PER_DAY: Int = 3

    // The delay since the previous valid attempt on the same fact: waiting, then retrieving, is what pays.
    /** Under this many hours: nothing. */
    const val DELAY_NOTHING_UNDER_HOURS: Int = 1

    /** From there up to this many hours: [DELAY_SAME_DAY]. */
    const val DELAY_SAME_DAY_UNDER_HOURS: Int = 12
    const val DELAY_SAME_DAY: Float = 0.25f

    /** Up to this many days: [DELAY_NEXT_DAY]. A fact never asked before pays the same. */
    const val DELAY_NEXT_DAY_UNDER_DAYS: Int = 2
    const val DELAY_NEXT_DAY: Float = 1.0f

    /** Up to this many days: [DELAY_DAYS]. */
    const val DELAY_DAYS_UNDER_DAYS: Int = 7
    const val DELAY_DAYS: Float = 1.5f

    /** Up to this many days: [DELAY_WEEKS]. Beyond: [DELAY_MONTHS], the ceiling. */
    const val DELAY_WEEKS_UNDER_DAYS: Int = 30
    const val DELAY_WEEKS: Float = 2.5f
    const val DELAY_MONTHS: Float = 4.0f

    /** A gold card doubles a right answer. */
    const val GOLD: Int = 2

    /** On a double day, answers after a gap of [DOUBLE_DAY_MIN_GAP_DAYS] days or more pay this much more. */
    const val DOUBLE_DAY: Float = 1.5f
    const val DOUBLE_DAY_MIN_GAP_DAYS: Int = 7

    /** A confidence that matched the outcome: sure and right, or unsure and not right. */
    const val CALIBRATION_BONUS: Int = 1

    /** The least a valid, answered attempt pays while the day and the delay still pay. */
    const val MIN_POINTS: Int = 1

    /** Valid attempts of a day paid in full, then at [DAILY_REDUCED] up to [DAILY_REDUCED_UP_TO], then nothing. */
    const val DAILY_FULL_UP_TO: Int = 30
    const val DAILY_REDUCED_UP_TO: Int = 50
    const val DAILY_REDUCED: Float = 0.5f

    // ---- the goal of the day ----

    /** The first days are welcome days: the goal is multiplied by [WELCOME_GOAL]. */
    const val WELCOME_DAYS: Int = 3
    const val WELCOME_GOAL: Float = 0.5f

    /** The goal never asks for more than this many points per item there is to retrieve that day. */
    const val GOAL_POINTS_PER_SUPPLY_ITEM: Int = 3

    // ---- the run of days ----

    /** A day counts with the goal reached and at least this many different facts (or all there are, when fewer). */
    const val STREAK_MIN_FACTS: Int = 3

    /** A day with fewer items than this to retrieve, and no valid attempt, is neutral: neither counted nor broken. */
    const val NEUTRAL_SUPPLY_UNDER: Int = 3

    const val RESTS_AT_FIRST_USE: Int = 1

    /** One more rest at every such number of valid days in a row. */
    const val REST_EVERY_VALID_DAYS: Int = 7
    const val RESTS_MAX: Int = 2

    /** The day after a break of one day, this many times the goal restores the run, once in [RESCUE_ONCE_IN_DAYS] days. */
    const val RESCUE_GOAL: Float = 1.5f
    const val RESCUE_ONCE_IN_DAYS: Int = 30

    const val PAUSE_MAX_DAYS: Int = 14

    /** An event dated more than this many days after today is ignored (a clock set forward). */
    const val FUTURE_DAYS_TOLERATED: Int = 1

    // ---- surprises (all true statements, all after a valid answer) ----

    const val GOLD_PROBABILITY: Float = 0.10f
    const val GOLD_MAX_PER_DAY: Int = 2

    /** "Vous aviez vu ça il y a 47 jours": from this gap on. */
    const val MEMORY_RETURN_MIN_GAP_DAYS: Int = 30

    const val PAST_RETURN_PROBABILITY: Float = 0.25f
    const val PAST_RETURN_MIN_AGE_DAYS: Int = 60

    /** Shown for certain when none was shown for this many days and one is there to show. */
    const val PAST_RETURN_PITY_DAYS: Int = 5
    const val PAST_RETURN_POINTS: Int = 10

    const val CHEST_ONE_RUN_IN: Int = 3
    const val CHEST_MIN_POINTS: Int = 3
    const val CHEST_MAX_POINTS: Int = 5
    const val CHEST_BEST_HOUR_MIN_ATTEMPTS: Int = 20

    /** Bonus points of a day (chest and return of the past) never exceed this share of the points earned by attempts. */
    const val BONUS_SHARE_OF_DAY: Float = 0.35f

    const val DOUBLE_DAY_ONE_DAY_IN: Int = 7

    /** The fixed mix of the day number that says which days are double: the same for everyone, for ever. */
    const val DOUBLE_DAY_MIX: Long = 2654435761L
    const val DOUBLE_DAY_SALT: Long = 12345L

    // ---- levels of a fact, and of the reader ----

    /** Held at 7 days: right again at least this many days after the previous retrieval. */
    const val RETAINED_GAP_DAYS: Float = 6.5f

    /** Anchored at 30 days: at least this many days after the retrieval that held it at 7. */
    const val ANCHORED_GAP_DAYS: Float = 28f

    /** Durable at 90 days. */
    const val DURABLE_GAP_DAYS: Float = 85f

    /** A retrieval within this many hours of the reading proves nothing about time. */
    const val JUST_READ_HOURS: Int = 1

    /** The last step of the ladder of intervals (1, 7, 30, 75, 180 and 365 days), for a fact that has no card of its own. */
    const val LADDER_TOP_STEP: Int = 5

    /** Overdue by more than this many intervals, a fact is shown fading. */
    const val FADING_AFTER_INTERVALS: Int = 2

    const val ANCHOR_RECALLED: Int = 2
    const val ANCHOR_RETAINED_7: Int = 10
    const val ANCHOR_ANCHORED_30: Int = 30
    const val ANCHOR_DURABLE_90: Int = 60

    /** A level regained after a lapse gives this share of its anchor points. */
    const val ANCHOR_REGAINED: Float = 0.5f

    /** Reader level n starts at [LEVEL_UNIT] x n x (n + 1) / 2 anchor points: 15, 45, 90, 150, 225, 315... */
    const val LEVEL_UNIT: Int = 15
    const val LEVEL_MAX: Int = 7

    // ---- the planner of the feed ----

    const val RUN_SIZE: Int = 5

    /**
     * Up to this many items, every order of a run is tried to keep the items of one document and the items of one form apart
     * (720 orders at most, slot 1 staying in place); a longer run is put in order by two passes.
     */
    const val ARRANGE_ALL_ORDERS_UP_TO: Int = 7

    /**
     * A fact at "retrieved" or above is not asked ahead of time when it is due within this many days: any exposure, even a
     * blank, sets back the clock of its next proof, and it would be asked on its own day anyway.
     */
    const val EARLY_NOT_WITHIN_DAYS: Int = 2

    /** After this many days away, the first run is short and shows no backlog. */
    const val REPRISE_AFTER_DAYS: Int = 7
    const val REPRISE_RUN_SIZE: Int = 3

    /** Chance that a fact comes back when its interval has just passed: 0.9 to the power of elapsed over interval. */
    const val RETRIEVABILITY_AT_INTERVAL: Float = 0.9f

    /** The same fact in the same form: once in this many days. */
    const val SAME_FORM_ONCE_IN_DAYS: Int = 3

    /** Right this many times in a row at one level, a fact leaves the feed until it is due. */
    const val RIGHT_IN_A_ROW_THEN_REST: Int = 3

    /** A missed item comes back once, at least this many items later. */
    const val RELEARN_AFTER_ITEMS: Int = 3
    const val SAME_KIND_IN_A_ROW_MAX: Int = 2

    /** Replay reads at most this many of the latest events, and the planner the most urgent facts. */
    const val REPLAY_MAX_EVENTS: Int = 20_000
    const val FACTS_MAX: Int = 300

    /** The weekly goal counts ideas retrieved between this many days ago... */
    const val WEEKLY_ELIGIBLE_FROM_DAYS: Int = 1

    /** ...and this many. */
    const val WEEKLY_ELIGIBLE_TO_DAYS: Int = 6

    // ---- when the automatic judge is often contested ----

    const val CONTEST_WINDOW: Int = 20

    /** Above this share of contested verdicts, the app offers self-grading. */
    const val CONTEST_SHARE_TO_SUGGEST_SELF: Float = 0.30f

    // ---- the honest figures ----

    /** A bucket of the forgetting curve with fewer attempts than this reads "pas encore mesuré". */
    const val RETENTION_MIN_ATTEMPTS: Int = 8

    /** How many of the latest judgements the accuracy of one's own judgement looks at. */
    const val CALIBRATION_WINDOW: Int = 30

    /** Points up by this share while retention at 7 days goes down by [DIVERGENCE_RETENTION_DOWN] points: said plainly. */
    const val DIVERGENCE_POINTS_UP: Float = 0.20f
    const val DIVERGENCE_RETENTION_DOWN: Int = 10

    // ---- "Avant Flux": the old review log, read with the rule of the gap ----

    /** A card of the old reviews was held at one week when a review not forgotten came this many days after the one before. */
    const val BASELINE_WEEK_DAYS: Int = 7

    /** The same at one month. */
    const val BASELINE_MONTH_DAYS: Int = 30

    // ---- lists (kept as functions so that nothing can change them) ----

    /** Days of the buckets of the forgetting curve. */
    fun retentionBucketDays(): List<Int> = listOf(1, 3, 7, 14, 30, 90)
}
