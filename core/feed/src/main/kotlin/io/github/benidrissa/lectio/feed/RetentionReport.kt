package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.model.cued

/**
 * What the person really keeps: the "forgetting curve" of the retention screen, drawn from retention probes only.
 *
 * A probe is an answer that cannot be bought. Either a valid attempt (right, partly right or wrong) judged by the exact
 * comparison, the AI or the rules (never by the person) and without hint; or a "Je ne sais pas" (DECLINED), which is a retrieval
 * that failed, whatever its evidence or hint. In both cases the kind gives no cue, the gap since the previous exposure is known,
 * and the answer was not asked a moment after it was shown (RELEARN). Points can be gamed, these figures cannot: pasted attempts
 * (REJECTED, and the correcting row of a contest), self-graded, hinted, cued, relearned or first-time answers are left out
 * whatever they paid.
 *
 * Declining or contesting does not hide a failure: a declined answer and a contested one are probes, and neither is ever a
 * success.
 */
internal object RetentionProbes {
    /** True when [event] is a retention probe. */
    fun isProbe(event: FeedEvent): Boolean {
        if (event.freshness == Freshness.RELEARN || event.kind.cued || event.gapDays == null) return false
        return when {
            event.verdict == Verdict.DECLINED -> true
            FeedHistory.isValidAttempt(event) -> event.evidence in TRUSTED_EVIDENCE && !event.hintUsed
            else -> false
        }
    }

    /** True when [event] is a probe that succeeded: its verdict is RIGHT and it was not contested. */
    fun isSuccess(event: FeedEvent): Boolean = isProbe(event) && event.verdict == Verdict.RIGHT && !event.contested

    private val TRUSTED_EVIDENCE = setOf(EvidenceClass.EXACT, EvidenceClass.AI, EvidenceClass.RULES)
}

/**
 * One point of the forgetting curve: the probes whose gap since the previous exposure falls in the range that starts at [days]
 * days and ends at the next mark. Shown as "[right] sur [total]" (never as a percentage alone), with n visible; under
 * [Thresholds.RETENTION_MIN_ATTEMPTS] probes, [measured] is false and [display] reads "pas encore mesuré".
 */
data class RetentionBucket(val days: Int, val right: Int, val total: Int, val measured: Boolean) {
    /** The line to show next to the day mark: "6 réponses justes sur 8", or "pas encore mesuré". */
    val display: String
        get() = if (measured) "$right réponses justes sur $total" else NOT_MEASURED
}

/** The probes answered less than a day after the previous exposure: shown apart, as "[right] sur [total]", never as a curve point. */
data class SameDayFigure(val right: Int, val total: Int)

/**
 * Ideas held at a given delay: [held] distinct ideas with at least one successful probe at that gap, among the [probed] distinct
 * ideas probed at such a gap. Shown as "6 idées sur 8"; with [probed] under [Thresholds.RETENTION_MIN_ATTEMPTS] it reads
 * "pas encore mesuré".
 */
data class RetainedFigure(val held: Int, val probed: Int) {
    /** The line to show: "6 idées sur 8", or "pas encore mesuré" when too few ideas were probed. */
    val display: String
        get() = if (probed >= Thresholds.RETENTION_MIN_ATTEMPTS) "$held idées sur $probed" else NOT_MEASURED
}

internal const val NOT_MEASURED: String = "pas encore mesuré"

/**
 * The retention screen's figures. [buckets] has one entry per mark of [Thresholds.retentionBucketDays] (a probe goes to the
 * largest mark not above its gap); [retainedAt7] and [retainedAt30] count ideas by the gaps [Thresholds.RETAINED_GAP_DAYS] and
 * [Thresholds.ANCHORED_GAP_DAYS].
 */
data class RetentionReport(
    val buckets: List<RetentionBucket>,
    val sameDay: SameDayFigure,
    val retainedAt7: RetainedFigure,
    val retainedAt30: RetainedFigure,
) {
    companion object {
        /**
         * Builds the report from the whole event log. [now] is not needed by the figures (a probe already carries its gap); it
         * is kept so that every report of the screen is built the same way.
         */
        @Suppress("UNUSED_PARAMETER")
        fun build(events: List<FeedEvent>, now: Long): RetentionReport {
            val probes = events.filter { RetentionProbes.isProbe(it) }
            val marks = Thresholds.retentionBucketDays()
            val rights = IntArray(marks.size)
            val totals = IntArray(marks.size)
            var sameRight = 0
            var sameTotal = 0
            for (probe in probes) {
                val gap = probe.gapDays ?: continue
                val index = marks.indexOfLast { it <= gap }
                if (index < 0) {
                    sameTotal++
                    if (RetentionProbes.isSuccess(probe)) sameRight++
                } else {
                    totals[index]++
                    if (RetentionProbes.isSuccess(probe)) rights[index]++
                }
            }
            val buckets =
                marks.mapIndexed { i, days ->
                    RetentionBucket(days, rights[i], totals[i], totals[i] >= Thresholds.RETENTION_MIN_ATTEMPTS)
                }
            return RetentionReport(
                buckets = buckets,
                sameDay = SameDayFigure(sameRight, sameTotal),
                retainedAt7 = retained(probes, Thresholds.RETAINED_GAP_DAYS),
                retainedAt30 = retained(probes, Thresholds.ANCHORED_GAP_DAYS),
            )
        }

        private fun retained(probes: List<FeedEvent>, minGap: Float): RetainedFigure {
            val late = probes.filter { (it.gapDays ?: 0f) >= minGap }
            val probed: Set<FactId> = late.map { it.factId }.toSet()
            val held: Set<FactId> = late.filter { RetentionProbes.isSuccess(it) }.map { it.factId }.toSet()
            return RetainedFigure(held.size, probed.size)
        }
    }
}
