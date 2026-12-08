package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.PointLine
import io.github.benidrissa.lectio.model.Verdict

/**
 * Where a line of points comes from. Every entry is tied to an attempt: nothing that is not an answer (opening, reading,
 * scrolling, time spent) can ever be a source of points. [label] is the French text shown on the line.
 */
enum class PointSource(val label: String) {
    ATTEMPT_RIGHT("Réponse juste"),
    ATTEMPT_PARTIAL("Réponse presque juste"),
    ATTEMPT_WRONG("Essai"),
    CONTESTED("Réponse contestée"),
    CALIBRATION("Pari juste"),
    GOLD("Carte en or"),
    RETOUR("Retour du passé"),
    CHEST("Coffre"),
}

/** The points an attempt earns, line by line. The lines sum to the total; an empty list is 0. */
object Scoring {
    /**
     * The lines of points of one attempt. Empty (0 points, no calibration bonus either) for DECLINED and REJECTED, when the
     * delay factor is 0 (a repeat within the hour) and when the daily cap is passed. Otherwise: the attempt line, never under
     * [Thresholds.MIN_POINTS]; a gold line when [gold] on a right, uncontested answer (it brings the pair to twice the attempt
     * line); a calibration line when the confidence matched the verdict. The calibration line is never paid on a contested
     * answer, on a RELEARN answer (the answer was shown a moment ago: the bet is not one) or on an empty-handed wrong answer
     * (see [FeedHistory.isEmptyHanded]: four words of any kind must not earn a bonus for "Pas sûr"). A [coverage] that is not
     * given (null) is never empty-handed. A [dailyIndex] under 1 is paid in full.
     */
    fun points(
        kind: ItemKind,
        verdict: Verdict,
        evidence: EvidenceClass,
        freshness: Freshness,
        hint: Boolean,
        contested: Boolean,
        gapDays: Float?,
        dailyIndex: Int,
        confidence: Confidence?,
        gold: Boolean,
        doubleDay: Boolean = false,
        coverage: Float? = null,
    ): List<PointLine> {
        if (verdict == Verdict.DECLINED || verdict == Verdict.REJECTED) return emptyList()
        val delay = delayFactor(gapDays, freshness)
        val daily = dailyFactor(dailyIndex)
        if (delay == 0f || daily == 0f) return emptyList()

        val outcome =
            if (contested) {
                Thresholds.OUTCOME_CONTESTED
            } else {
                when (verdict) {
                    Verdict.RIGHT -> Thresholds.OUTCOME_RIGHT
                    Verdict.PARTIAL -> Thresholds.OUTCOME_PARTIAL
                    else -> Thresholds.OUTCOME_WRONG
                }
            }
        val evidenceFactor = if (evidence == EvidenceClass.SELF) Thresholds.EVIDENCE_SELF else 1f
        val hintFactor = if (hint) Thresholds.HINT else 1f
        val timing =
            when (freshness) {
                Freshness.EARLY -> Thresholds.TIMING_EARLY
                Freshness.RELEARN -> Thresholds.TIMING_RELEARN
                else -> 1f
            }
        val doubleFactor = if (doubleDay && gapDays != null && gapDays >= Thresholds.DOUBLE_DAY_MIN_GAP_DAYS) Thresholds.DOUBLE_DAY else 1f

        val product = base(kind) * outcome * evidenceFactor * hintFactor * timing * delay * doubleFactor
        val core = maxOf(Thresholds.MIN_POINTS, TextKit.roundHalfUp(TextKit.roundHalfUp(product).coerceAtLeast(Thresholds.MIN_POINTS) * daily))

        val source =
            when {
                contested -> PointSource.CONTESTED
                verdict == Verdict.RIGHT -> PointSource.ATTEMPT_RIGHT
                verdict == Verdict.PARTIAL -> PointSource.ATTEMPT_PARTIAL
                else -> PointSource.ATTEMPT_WRONG
            }
        val lines = mutableListOf(PointLine(source.label, core))
        if (gold && verdict == Verdict.RIGHT && !contested) {
            lines += PointLine(PointSource.GOLD.label, core * (Thresholds.GOLD - 1))
        }
        val matched =
            (confidence == Confidence.SURE && verdict == Verdict.RIGHT) ||
                (confidence == Confidence.UNSURE && verdict != Verdict.RIGHT)
        val noBet = contested || freshness == Freshness.RELEARN || FeedHistory.isEmptyHanded(verdict, coverage)
        if (matched && !noBet) {
            lines += PointLine(PointSource.CALIBRATION.label, Thresholds.CALIBRATION_BONUS)
        }
        return lines
    }

    /**
     * What a contest adds to what [original] was paid: the points the same attempt would have earned judged as contested (same
     * kind, evidence, freshness, hint, gap, confidence, double day and coverage, no gold), minus [FeedEvent.points], never
     * under 0. Points never go down, so a contest that would pay less than was paid adds nothing. [dailyIndex] is the rank
     * the original had among the valid attempts of its day.
     */
    fun contestDelta(original: FeedEvent, dailyIndex: Int): Int {
        val ifContested =
            points(
                kind = original.kind, verdict = original.verdict, evidence = original.evidence, freshness = original.freshness,
                hint = original.hintUsed, contested = true, gapDays = original.gapDays, dailyIndex = dailyIndex,
                confidence = original.confidence, gold = false, doubleDay = DayClock.isDoubleDay(original.day),
                coverage = original.coverage,
            ).sumOf { it.points }
        return maxOf(0, ifContested - original.points)
    }

    /**
     * The delay factor of a gap since the previous exposure. A new fact (null gap) and a second chance (RELEARN) count as one
     * ordinary day. Lower bounds are included: exactly 2 days is the 1.5 band, exactly 7 days the 2.5 band.
     */
    fun delayFactor(gapDays: Float?, freshness: Freshness): Float {
        if (freshness == Freshness.RELEARN || gapDays == null) return Thresholds.DELAY_NEXT_DAY
        return when {
            gapDays < Thresholds.DELAY_NOTHING_UNDER_HOURS / Thresholds.HOURS_PER_DAY -> 0f
            gapDays < Thresholds.DELAY_SAME_DAY_UNDER_HOURS / Thresholds.HOURS_PER_DAY -> Thresholds.DELAY_SAME_DAY
            gapDays < Thresholds.DELAY_NEXT_DAY_UNDER_DAYS -> Thresholds.DELAY_NEXT_DAY
            gapDays < Thresholds.DELAY_DAYS_UNDER_DAYS -> Thresholds.DELAY_DAYS
            gapDays < Thresholds.DELAY_WEEKS_UNDER_DAYS -> Thresholds.DELAY_WEEKS
            else -> Thresholds.DELAY_MONTHS
        }
    }

    /** The share paid for the [dailyIndex]-th valid attempt of a day: full up to the first cap, reduced up to the second, then 0. */
    fun dailyFactor(dailyIndex: Int): Float =
        when {
            dailyIndex <= Thresholds.DAILY_FULL_UP_TO -> 1f
            dailyIndex <= Thresholds.DAILY_REDUCED_UP_TO -> Thresholds.DAILY_REDUCED
            else -> 0f
        }

    private fun base(kind: ItemKind): Int =
        when (kind) {
            ItemKind.CARD -> Thresholds.BASE_CARD
            ItemKind.CLOZE -> Thresholds.BASE_CLOZE
            ItemKind.SAY_AGAIN -> Thresholds.BASE_SAY_AGAIN
            ItemKind.EXPLAIN -> Thresholds.BASE_EXPLAIN
            ItemKind.PREDICT -> Thresholds.BASE_PREDICT
        }
}
