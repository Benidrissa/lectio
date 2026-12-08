package io.github.benidrissa.lectio.feed

/**
 * The numbers of the quests of the day. Indicative, like those of [Thresholds], and kept apart from them so that the table of the
 * rules of the points is not touched: a quest pays no point.
 */
object QuestThresholds {
    /** Under this many facts to work on in the day, no quest is set: three goals on two ideas would be a chore. */
    const val MIN_FACTS: Int = 3

    /** How many quests a day has. */
    const val PER_DAY: Int = 3

    /** « Sans filet »: this many answers from memory without a hint, or as many as the day has facts when it has fewer. */
    const val EFFORT_TARGET: Int = 5

    /** « De tête »: this many right answers without a hint. */
    const val RIGHT_TARGET: Int = 3

    /** « Lucide »: this many bets in a row that matched the outcome. */
    const val LUCID_TARGET: Int = 3

    /** « Revanche »: this many ideas missed on an earlier day and found again. */
    const val REVENGE_TARGET: Int = 1

    /** « Longue mémoire »: this many ideas found again after [Thresholds.RETAINED_GAP_DAYS] days or more. */
    const val LONG_MEMORY_TARGET: Int = 1

    /** « Mélange »: right answers on this many different documents. */
    const val TWO_BOOKS_TARGET: Int = 2

    /** « De vive voix »: this many dictated answers. */
    const val ALOUD_TARGET: Int = 2
}
