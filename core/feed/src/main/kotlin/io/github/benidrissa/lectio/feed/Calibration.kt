package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.Verdict

/**
 * How well the person knows what they know: of the latest valid attempts that carry a "Sûr" or "Pas sûr", how many times the
 * confidence matched the outcome (sure and right, or unsure and not right).
 *
 * Shown as "[hits] sur [total]" next to what a fixed answer would have made: [alwaysSure] and [alwaysUnsure] are the hits that
 * always answering "sûr" (resp. "pas sûr") would have scored on the same attempts. A fixed answer can never beat the better
 * fixed answer, so [tellsApart] is true only when the person did better than both and used both answers. Under
 * [Thresholds.RETENTION_MIN_ATTEMPTS] attempts nothing is said: [display] reads "pas encore mesuré".
 */
data class CalibrationReport(
    val hits: Int,
    val total: Int,
    val alwaysSure: Int,
    val alwaysUnsure: Int,
    val tellsApart: Boolean,
) {
    /** The line to show: "26 sur 30", or "pas encore mesuré" under the minimum. */
    val display: String
        get() = if (total >= Thresholds.RETENTION_MIN_ATTEMPTS) "$hits sur $total" else NOT_MEASURED
}

/** Builds the [CalibrationReport] of the person's own judgement. */
object Calibration {
    /**
     * Looks at the last [Thresholds.CALIBRATION_WINDOW] valid attempts (right, partly right or wrong) that carry a confidence,
     * in the replay order. Attempts without confidence do not use a place of the window, and neither do answers given a moment
     * after the answer was shown (RELEARN): the bet is not one, so it says nothing of how well the person knows what they know.
     * "Je ne sais pas", refused answers and the correcting rows of a contest are no attempts.
     */
    fun build(events: List<FeedEvent>): CalibrationReport {
        val window =
            FeedHistory.inOrder(events)
                .filter { FeedHistory.isValidAttempt(it) && it.freshness != Freshness.RELEARN && it.confidence != null }
                .takeLast(Thresholds.CALIBRATION_WINDOW)
        val total = window.size
        val hits = window.count { hit(it) }
        val alwaysSure = window.count { it.verdict == Verdict.RIGHT }
        val alwaysUnsure = total - alwaysSure
        val bothUsed = window.any { it.confidence == Confidence.SURE } && window.any { it.confidence == Confidence.UNSURE }
        val tellsApart = total >= Thresholds.RETENTION_MIN_ATTEMPTS && hits > maxOf(alwaysSure, alwaysUnsure) && bothUsed
        return CalibrationReport(hits, total, alwaysSure, alwaysUnsure, tellsApart)
    }

    private fun hit(event: FeedEvent): Boolean =
        when (event.confidence) {
            Confidence.SURE -> event.verdict == Verdict.RIGHT
            Confidence.UNSURE -> event.verdict != Verdict.RIGHT
            null -> false
        }
}
