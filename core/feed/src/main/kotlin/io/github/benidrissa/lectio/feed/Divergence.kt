package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.FeedEvent
import java.time.ZoneId

/**
 * The plain warning of the retention screen: "vos points montent, pas ce que vous retenez". True when, between the 7 days before
 * and the last 7 days (today included, days counted with the 04:00 rule through each event's own `day`), the points went up by
 * [Thresholds.DIVERGENCE_POINTS_UP] or more while the share of successful probes at a gap of [Thresholds.RETAINED_GAP_DAYS]
 * days or more went down by [Thresholds.DIVERGENCE_RETENTION_DOWN] percentage points or more.
 *
 * The probes are those of [RetentionProbes]: a declined or contested answer at such a gap is a failed probe, so hiding a failure
 * does not lift the share.
 *
 * Nothing is said (false) when either week has fewer than [Thresholds.RETENTION_MIN_ATTEMPTS] such probes, or when the earlier
 * week has no points (a rise from nothing is not a rise).
 */
object Divergence {

    fun check(events: List<FeedEvent>, now: Long, zone: ZoneId): Boolean {
        val today = DayClock.dayOf(now, zone)
        val lastFrom = today - (Thresholds.WEEK_DAYS - 1)
        val earlierFrom = lastFrom - Thresholds.WEEK_DAYS
        val last = events.filter { it.day in lastFrom..today }
        val earlier = events.filter { it.day in earlierFrom until lastFrom }

        val pointsLast = last.sumOf { it.points.toLong() }
        val pointsEarlier = earlier.sumOf { it.points.toLong() }
        if (pointsEarlier <= 0L) return false

        val lateLast = lateProbes(last)
        val lateEarlier = lateProbes(earlier)
        if (lateLast.size < Thresholds.RETENTION_MIN_ATTEMPTS || lateEarlier.size < Thresholds.RETENTION_MIN_ATTEMPTS) return false

        val pointsUp = (pointsLast - pointsEarlier).toFloat() / pointsEarlier.toFloat() >= Thresholds.DIVERGENCE_POINTS_UP

        // Share down by at least N points, in exact integer arithmetic: (earlierRight/earlierTotal - lastRight/lastTotal) * 100 >= N.
        val rightLast = lateLast.count { RetentionProbes.isSuccess(it) }.toLong()
        val rightEarlier = lateEarlier.count { RetentionProbes.isSuccess(it) }.toLong()
        val totalLast = lateLast.size.toLong()
        val totalEarlier = lateEarlier.size.toLong()
        val drop = (rightEarlier * totalLast - rightLast * totalEarlier) * 100L
        val retentionDown = drop >= Thresholds.DIVERGENCE_RETENTION_DOWN.toLong() * totalLast * totalEarlier

        return pointsUp && retentionDown
    }

    private fun lateProbes(events: List<FeedEvent>): List<FeedEvent> =
        events.filter { RetentionProbes.isProbe(it) && (it.gapDays ?: 0f) >= Thresholds.RETAINED_GAP_DAYS }
}
