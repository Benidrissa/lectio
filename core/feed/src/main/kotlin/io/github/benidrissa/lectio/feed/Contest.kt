package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Verdict

/**
 * "Ma réponse était juste": the person disagrees with the rules that judged their answer.
 *
 * The store can only flip `contested` on the original event. The points the contest adds are written as a separate
 * correcting row: a copy of the original that is REJECTED (so it is no exposure, no valid attempt, no probe, no calibration
 * attempt and does not count for the day) and carries only the difference in points. Every part of the engine ignores it,
 * except the sums of points.
 */
object Contest {
    /** The start of the item key of a correcting row; the rest of the key is the id of the original. */
    const val KEY_PREFIX: String = "contest:"

    /**
     * Whether the person may contest [event]: it is not contested yet, the rules said partly right or wrong, the rules (and
     * not the AI or the person) were the judge, there was content to contest ([Thresholds.CONTEST_MIN_COVERAGE]), and it is not
     * itself a correction.
     */
    fun contestable(event: FeedEvent): Boolean =
        !event.contested &&
            (event.verdict == Verdict.PARTIAL || event.verdict == Verdict.WRONG) &&
            event.evidence == EvidenceClass.RULES &&
            event.coverage >= Thresholds.CONTEST_MIN_COVERAGE &&
            !isCorrection(event)

    /** The points a contest of [original] adds, the original being one of [events] (its rank among the day's attempts is read there). */
    fun delta(original: FeedEvent, events: List<FeedEvent>): Int =
        Scoring.contestDelta(original, FeedHistory.dailyIndexOf(original, events))

    /**
     * The correcting row of a contest of [original]: the same moment, day, fact, kind and run, a REJECTED verdict so that nothing
     * but the sums of points reads it, and [delta] as its points. It has no id yet (the store gives one), no anchor points, no
     * confidence, no gold, no text and no duration.
     */
    fun correction(original: FeedEvent, events: List<FeedEvent>): FeedEvent =
        original.copy(
            id = 0, verdict = Verdict.REJECTED, contested = true, itemKey = KEY_PREFIX + original.id,
            points = delta(original, events), anchorPoints = 0, textHash = 0, confidence = null, gold = false, durationMs = 0,
        )

    /** Whether [event] is the correcting row of a contest. */
    fun isCorrection(event: FeedEvent): Boolean =
        event.verdict == Verdict.REJECTED && event.contested && event.itemKey.startsWith(KEY_PREFIX)

    /** The id of the event a correcting row corrects; null for any other event, or when the id is not a number. */
    fun originalId(event: FeedEvent): Long? =
        if (isCorrection(event)) event.itemKey.removePrefix(KEY_PREFIX).toLongOrNull() else null
}
