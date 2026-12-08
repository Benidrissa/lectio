package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.PointLine
import io.github.benidrissa.lectio.model.Surprise
import io.github.benidrissa.lectio.model.SurpriseContext
import io.github.benidrissa.lectio.model.SurpriseKind
import io.github.benidrissa.lectio.model.Verdict

/**
 * The surprises shown after a verdict. At most one per answer, and each is a true statement about the reader's own data: a
 * delay that really passed, a confidence that really was wrong, a gold card that really counts double. A surprise is a text
 * and, for gold, a flag: it never changes a level, anchor points or what counts for a day, so no surprise carries bonus points.
 */
object SurpriseDraw {
    const val GOLD_TEXT: String = "Carte en or : cette réponse compte double."
    const val HYPERCORRECTION_TEXT: String = "Vous étiez sûr, c'était faux. C'est ce qu'on retient le mieux une fois corrigé."

    // Keeps the gold draw unrelated to any other draw made from the same seed. Not a rule of the feed: an identifier.
    private const val GOLD_SALT: Long = 0x601DL

    /** The sentence that tells the reader how long ago the fact was last seen. */
    fun memoryReturnText(days: Int): String = "Vous aviez vu ça il y a $days jours. Toujours là."

    /**
     * A gold card is drawn only on a right answer (a double of nothing is not a gift), never once the day already holds the
     * maximum, and with the probability of the thresholds. The same seed always gives the same answer.
     *
     * The context does not say whether the answer pays or was helped, so this does not know it: the caller drops a GOLD_CARD
     * surprise, and does not store `gold = true`, when [goldCounts] is false.
     */
    fun gold(seed: Long, ctx: SurpriseContext): Boolean =
        ctx.verdict == Verdict.RIGHT &&
            ctx.goldToday < Thresholds.GOLD_MAX_PER_DAY &&
            TextKit.unit(seed, GOLD_SALT) < Thresholds.GOLD_PROBABILITY

    /**
     * Whether a gold card can be announced on an answer: [lines], the points of the answer computed WITHOUT gold, must not be
     * empty (a double of nothing is not a gift), the answer must not be a second chance ([Freshness.RELEARN]) and no hint may
     * have been used.
     */
    fun goldCounts(freshness: Freshness, hintUsed: Boolean, lines: List<PointLine>): Boolean =
        lines.isNotEmpty() && freshness != Freshness.RELEARN && !hintUsed

    /**
     * The whole days since the fact was last seen, when the answer is right and the delay is long enough to be worth saying;
     * null otherwise. Rounded down: the reader is never told a longer time than the real one.
     */
    fun memoryReturnDays(ctx: SurpriseContext): Int? {
        val gap = ctx.gapDays ?: return null
        return if (ctx.verdict == Verdict.RIGHT && gap >= Thresholds.MEMORY_RETURN_MIN_GAP_DAYS) gap.toInt() else null
    }

    /** The reader was sure and wrong: the case that is best remembered once corrected. */
    fun hypercorrection(ctx: SurpriseContext): Boolean = ctx.confidence == Confidence.SURE && ctx.verdict == Verdict.WRONG

    /**
     * The surprise of one answer. Order: the memory return first (a true statement comes before a lucky one, and a long delay
     * already pays more), then the gold card, then the hypercorrection; else none. A partly right, declined or rejected answer
     * never gets one. A GOLD_CARD surprise is only a candidate: the caller drops it, and does not store `gold = true`, when
     * [goldCounts] is false for the answer.
     */
    fun draw(seed: Long, ctx: SurpriseContext): Surprise? {
        val days = memoryReturnDays(ctx)
        return when {
            days != null -> Surprise(SurpriseKind.MEMORY_RETURN, memoryReturnText(days))
            gold(seed, ctx) -> Surprise(SurpriseKind.GOLD_CARD, GOLD_TEXT)
            hypercorrection(ctx) -> Surprise(SurpriseKind.HYPERCORRECTION, HYPERCORRECTION_TEXT)
            else -> null
        }
    }
}
