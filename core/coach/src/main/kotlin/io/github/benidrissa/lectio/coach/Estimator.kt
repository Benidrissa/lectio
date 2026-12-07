package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.DocStats
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan

/** The time buckets of the design: "très court" about 5 minutes, "court" 15, "moyen" 30 and "long" 60 or more. */
enum class TimeBucket(val minutes: Int) {
    VERY_SHORT(5),
    SHORT(15),
    MEDIUM(30),
    LONG(60),
    ;

    companion object {
        /** The bucket of a number of minutes: below 10 very short, up to 22 short, up to 59 medium, from 60 long. */
        fun of(minutes: Int): TimeBucket =
            when {
                minutes < 10 -> VERY_SHORT
                minutes < 23 -> SHORT
                minutes < 60 -> MEDIUM
                else -> LONG
            }
    }
}

/**
 * How long a plan takes. Every figure here comes from practice, not from a study: the interface says the durations are indicative.
 */
internal object Estimator {
    /** Share of the text a skim goes through: headings, abstract, conclusion, captions and the first sentence of each paragraph. */
    const val SKIM_SHARE = 0.25

    /** Share of the text read closely after a skim, on the passages that matter. */
    const val TARGETED_SHARE = 0.35

    /** The abstract, summary, conclusion and recommendations make up about this share of a text. */
    const val KEY_SHARE = 0.15
    const val KEY_MIN_WORDS = 200

    /** French speech at normal speed runs at about this many words per minute. */
    const val LISTEN_WPM = 160

    const val PREQUESTION_MINUTES = 3.0
    const val PREQUESTION_MINUTES_KEY = 2.0
    const val RECALL_MINUTES = 4.0
    const val RECALL_MINUTES_KEY = 3.0

    /** Same floor as `readingMinutes` of the model, so that the two never disagree about a slow reader. */
    private const val MIN_WPM = 60

    fun fullMinutes(words: Int, wordsPerMinute: Int): Double = if (words <= 0) 0.0 else words.toDouble() / wordsPerMinute.coerceAtLeast(MIN_WPM)

    /** Words in the part of the document the plan works on, once the focus is applied. */
    fun focusWords(words: Int, focus: PlanFocus): Int =
        if (focus == PlanFocus.KEY_SECTIONS) minOf(words, maxOf(KEY_MIN_WORDS, Math.round(words * KEY_SHARE).toInt())) else words

    /**
     * [stats] describe what the plan covers: for a session on one part of a long document, the word count is the part's (that is how the
     * model's own default `suggest(document, part, ...)` and the app pass it). The block numbers of the plan are not used to shrink it again.
     */
    fun rawMinutes(stats: DocStats, plan: ReadingPlan, wordsPerMinute: Int): Double {
        if (stats.wordCount <= 0) return 0.0
        val speed = (if (plan.listen) minOf(wordsPerMinute, LISTEN_WPM) else wordsPerMinute).coerceAtLeast(MIN_WPM)
        val key = plan.focus == PlanFocus.KEY_SECTIONS
        // The key sections are shown in full in the skim, so reading only them takes their whole length.
        val share =
            if (key) {
                1.0
            } else {
                when (plan.reading) {
                    ReadingMode.FULL -> 1.0
                    ReadingMode.SKIM -> SKIM_SHARE
                    ReadingMode.SKIM_THEN_TARGETED -> SKIM_SHARE + TARGETED_SHARE
                }
            }
        var minutes = focusWords(stats.wordCount, plan.focus) * share / speed
        if (plan.prequestions) minutes += if (key) PREQUESTION_MINUTES_KEY else PREQUESTION_MINUTES
        if (plan.recall) minutes += if (key) RECALL_MINUTES_KEY else RECALL_MINUTES
        return minutes
    }

    /** Whole minutes, at least 1 for a document that has text. */
    fun minutes(stats: DocStats, plan: ReadingPlan, wordsPerMinute: Int): Int {
        if (stats.wordCount <= 0) return 0
        return maxOf(1, Math.round(rawMinutes(stats, plan, wordsPerMinute)).toInt())
    }
}
