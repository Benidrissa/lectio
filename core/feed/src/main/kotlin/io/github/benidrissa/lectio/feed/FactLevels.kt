package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.FactLevel
import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.FactState
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.ReviewScheduler
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.model.cued

/** A level step: where the fact was, where it is, and the anchor points the step earned. */
data class LevelChange(val from: FactLevel, val to: FactLevel, val anchorPoints: Int)

/**
 * The level of a fact, replayed from its events. A level is earned by time: only a right answer given after a real delay,
 * in a form that does not give the answer away, and vouched for by something other than the person, climbs beyond RECALLED.
 * Cramming, hints, self-grading, cued forms, answers that were only shown and contested answers all stop at the lower levels.
 *
 * The gap of an answer is measured once, by the service, before it writes the old card ([gapDays]), and stored in the event.
 * Everywhere else it is read from the event, never recomputed from times: the service rewrites the old card after every
 * answer, so a replay that read the card as it is now would give a different level than the one the person was told.
 */
object FactLevels {
    /**
     * The state of the fact of [snapshot] after [events] (events of any fact: only those of this fact are kept, replayed in
     * the order of their ids, or of their times when ids are missing), seen at [now].
     *
     * The old card is read for the schedule only (`step`, `dueAt`), for the legacy flag, and for the start of a fact that has
     * no event yet. As soon as the fact has an event that is not REJECTED, the level is walked from the events alone.
     */
    fun replay(snapshot: FactSnapshot, events: List<FeedEvent>, now: Long): FactState {
        val tracker = Tracker(snapshot)
        for (event in ordered(snapshot, events)) tracker.apply(event)
        val card = snapshot.legacy
        val step = tracker.step
        val interval = ReviewScheduler.intervalDays(step) * Thresholds.DAY_MILLIS
        val exposure = tracker.lastExposureAt()
        // A card that was never reviewed and never asked is new, not late: its own due date is only the app's default.
        val dueAt =
            if (card != null) {
                if (tracker.cardReviewed || tracker.started) card.dueAt else null
            } else {
                // The schedule of a fact without a card counts from its last answer that was not given ahead of time.
                tracker.scheduledFrom()?.plus(interval)
            }
        val retrievability =
            if (exposure == null) {
                1f
            } else {
                val elapsed = maxOf(0L, now - exposure).toDouble() / interval
                Math.pow(Thresholds.RETRIEVABILITY_AT_INTERVAL.toDouble(), elapsed).toFloat()
            }
        return FactState(
            factId = snapshot.fact.id,
            level = tracker.level,
            step = step,
            lastRetrievalAt = tracker.lastRetrievalAt(),
            dueAt = dueAt,
            retrievability = retrievability,
            fading = dueAt != null && now > dueAt + Thresholds.FADING_AFTER_INTERVALS * interval,
            legacy = tracker.legacy,
        )
    }

    /**
     * Anchor points earned by going from [from] to [to]: the sum of the points of every level above [from] up to [to] (a
     * jump pays every level it crosses), 0 when [to] is not above [from]. A level [regained] after a lapse pays half, rounded
     * half up.
     */
    fun anchorPoints(from: FactLevel, to: FactLevel, regained: Boolean): Int {
        if (to <= from) return 0
        val sum = FactLevel.values().filter { it > from && it <= to }.sumOf { anchorOf(it) }
        return if (regained) TextKit.roundHalfUp(sum * Thresholds.ANCHOR_REGAINED) else sum
    }

    /**
     * The level after one [event] of the fact, from the state [prev], with no history: the gap is read from `event.gapDays`.
     * Without history the second-form rule of DURABLE_90 cannot be known, so ANCHORED_30 stays ANCHORED_30 here; [replay] and
     * [change] apply it.
     */
    @Suppress("UNUSED_PARAMETER")
    fun transition(prev: FactState, event: FeedEvent, snapshot: FactSnapshot): FactLevel =
        decide(prev.level, event, event.gapDays, secondForm = false)

    /**
     * What [event] does to the fact, given the [earlier] events (any fact: only this one's are kept). The gap of [event] is
     * its stored `gapDays`. `from` is the level of `replay(snapshot, earlier)` and `to` the level of
     * `replay(snapshot, earlier + event)`. Levels crossed that the fact had already reached earlier pay half (level by level),
     * the others pay in full; a fact is not paid for the level it starts from, but an old card gets no free start: its first
     * right answer in the feed pays RECALLED like any fact. [now] is not used for the decision; it is kept so that callers
     * pass the same arguments as to [replay].
     */
    @Suppress("UNUSED_PARAMETER")
    fun change(snapshot: FactSnapshot, earlier: List<FeedEvent>, event: FeedEvent, now: Long): LevelChange {
        val tracker = Tracker(snapshot)
        for (past in ordered(snapshot, earlier)) tracker.apply(past)
        val from = tracker.level
        val to = tracker.levelAfter(event)
        // Before the first exposure nothing was reached yet: whatever the walk climbs is new.
        val highest = if (tracker.started) tracker.highest else from
        val points =
            anchorPoints(from, minOf(to, highest), regained = true) + anchorPoints(maxOf(from, highest), to, regained = false)
        return LevelChange(from, to, points)
    }

    /**
     * Days from the latest exposure known now to [now]: the later of the last of the [earlier] events that is not REJECTED
     * and the old card's last review. Null when there is neither (a brand new fact). The service calls this BEFORE it writes
     * the old card, and stores the result in the event: it is the only place where a gap is measured.
     */
    fun gapDays(snapshot: FactSnapshot, earlier: List<FeedEvent>, now: Long): Float? {
        val tracker = Tracker(snapshot)
        for (past in ordered(snapshot, earlier)) tracker.apply(past)
        return tracker.lastExposureAt()?.let { ((now - it).toDouble() / Thresholds.DAY_MILLIS).toFloat() }
    }

    private fun anchorOf(level: FactLevel): Int =
        when (level) {
            FactLevel.NEW, FactLevel.TRIED -> 0
            FactLevel.RECALLED -> Thresholds.ANCHOR_RECALLED
            FactLevel.RETAINED_7 -> Thresholds.ANCHOR_RETAINED_7
            FactLevel.ANCHORED_30 -> Thresholds.ANCHOR_ANCHORED_30
            FactLevel.DURABLE_90 -> Thresholds.ANCHOR_DURABLE_90
        }

    private fun lower(level: FactLevel): FactLevel = FactLevel.values()[level.ordinal - 1]

    /** The events of this fact, in replay order (the one of [FeedHistory.inOrder]). */
    private fun ordered(snapshot: FactSnapshot, events: List<FeedEvent>): List<FeedEvent> =
        FeedHistory.inOrder(events.filter { it.factId == snapshot.fact.id })

    /** The level an old card is held at before the feed has seen the fact: reviewed is TRIED whatever its step, else NEW. */
    private fun cardLevel(snapshot: FactSnapshot): FactLevel = if (isReviewed(snapshot)) FactLevel.TRIED else FactLevel.NEW

    /** Whether the fact has an old card that was reviewed at least once. */
    private fun isReviewed(snapshot: FactSnapshot): Boolean {
        val card = snapshot.legacy ?: return false
        return card.reviews > 0 || card.lastReviewedAt != null
    }

    /**
     * The one decision of a level, used by [transition] and by the walk of [replay] and [change]. The gap is the stored
     * `gapDays` of the event. [secondForm] tells that the fact was already retrieved right in another uncued form.
     * The specification's "within an hour of reading" clause is not applied: the engine does not know when a passage was read.
     */
    private fun decide(prev: FactLevel, event: FeedEvent, gap: Float?, secondForm: Boolean): FactLevel {
        // A contested answer is no evidence for the level, neither up nor down; so is an answer that was only shown.
        val held = maxOf(prev, FactLevel.TRIED)
        // A second chance comes moments after the answer was shown: right, it is a copy of the screen; missed, it is the same
        // miss again, which has already cost its level. Either way it moves nothing.
        if (event.freshness == Freshness.RELEARN && event.verdict != Verdict.REJECTED) return held
        // A form that gives a cue (a blank) is no proof either way: right, it stops at RECALLED; missed, it costs its points
        // and no level.
        if (event.kind.cued && event.verdict == Verdict.WRONG) return held
        if (event.kind.cued && event.verdict == Verdict.DECLINED) return prev
        return when (event.verdict) {
            Verdict.REJECTED -> prev
            Verdict.DECLINED -> if (prev <= FactLevel.TRIED) prev else lower(prev)
            Verdict.WRONG ->
                when {
                    event.contested -> held
                    prev <= FactLevel.TRIED -> FactLevel.TRIED
                    else -> lower(prev)
                }
            Verdict.PARTIAL -> held
            Verdict.RIGHT ->
                when {
                    event.contested || event.hintUsed -> held
                    event.evidence == EvidenceClass.SELF || event.kind.cued -> maxOf(prev, FactLevel.RECALLED)
                    else -> decideRight(prev, gap, secondForm)
                }
        }
    }

    private fun decideRight(prev: FactLevel, gap: Float?, secondForm: Boolean): FactLevel {
        if (gap != null) {
            if (prev == FactLevel.ANCHORED_30 && gap >= Thresholds.DURABLE_GAP_DAYS) {
                return if (secondForm) FactLevel.DURABLE_90 else FactLevel.ANCHORED_30
            }
            if (prev >= FactLevel.RETAINED_7 && gap >= Thresholds.ANCHORED_GAP_DAYS) return maxOf(prev, FactLevel.ANCHORED_30)
            if (gap >= Thresholds.RETAINED_GAP_DAYS) return maxOf(prev, FactLevel.RETAINED_7)
        }
        return maxOf(prev, FactLevel.RECALLED)
    }

    /** What is known of a fact while its events are walked one by one, in order. */
    private class Tracker(private val snapshot: FactSnapshot) {
        private val card = snapshot.legacy

        /** The old card was reviewed at least once. */
        val cardReviewed: Boolean = isReviewed(snapshot)

        /** True once an event that is not REJECTED has been walked: from then on the card is not read for the level. */
        var started: Boolean = false
            private set

        /** Before the first exposure, the level the old card is held at; then the level of the walk. */
        var level: FactLevel = cardLevel(snapshot)
            private set
        var highest: FactLevel = level
            private set

        /** Legacy until the first event that is not REJECTED, and only when there is an old card. */
        val legacy: Boolean get() = card != null && !started

        var step: Int = card?.step ?: 0
            private set
        private var lastEventAt: Long? = null
        private var lastOnTimeAt: Long? = null
        private var lastRightAt: Long? = null
        private val formsRetrieved = HashSet<ItemKind>()

        /** The later of the last event that is not REJECTED and the old card's last review. Null when there is neither. */
        fun lastExposureAt(): Long? {
            val event = lastEventAt
            val review = card?.lastReviewedAt
            return if (event != null && review != null) maxOf(event, review) else event ?: review
        }

        /**
         * Where the due date of a fact without a card counts from: its last answer that was not given ahead of time, or was
         * missed (a right answer given early moves neither the step nor the due date, as an early card does not write the
         * old card; a miss, early or not, puts the fact back at the first step); with only early right answers, the last
         * exposure.
         */
        fun scheduledFrom(): Long? = lastOnTimeAt ?: lastExposureAt()

        /** The last right answer that was neither contested nor shown a moment before; before any event, the card's review. */
        fun lastRetrievalAt(): Long? = if (started) lastRightAt else card?.lastReviewedAt

        /**
         * The level the walk starts from at its first event: TRIED when the fact had been seen before (the event stored a
         * gap), else NEW. The old card is not read: its old grades were the person's own, the feed has no proof yet.
         */
        private fun startOf(event: FeedEvent): FactLevel = if (event.gapDays != null) FactLevel.TRIED else FactLevel.NEW

        fun levelAfter(event: FeedEvent): FactLevel {
            if (event.verdict == Verdict.REJECTED) return level
            val base = if (started) level else startOf(event)
            return decide(base, event, event.gapDays, formsRetrieved.any { it != event.kind })
        }

        fun apply(event: FeedEvent) {
            if (event.verdict == Verdict.REJECTED) return
            val next = levelAfter(event)
            if (!started) {
                started = true
                highest = startOf(event)
            }
            level = next
            if (level > highest) highest = level
            lastEventAt = event.at
            // Ahead of time, only a miss counts for the schedule: a fact that was forgotten must come back soon, while a right
            // answer that came early must not push the due date away.
            val missed = event.verdict == Verdict.WRONG || event.verdict == Verdict.DECLINED
            val early = event.freshness == Freshness.EARLY && !missed
            if (!early) lastOnTimeAt = event.at
            val shown = event.freshness == Freshness.RELEARN
            if (event.verdict == Verdict.RIGHT && !event.contested && !shown) {
                lastRightAt = event.at
                if (event.evidence != EvidenceClass.SELF && !event.kind.cued && !event.hintUsed) formsRetrieved.add(event.kind)
            }
            // With an old card the schedule is the card's own; without one it follows the answers. A right answer that was only
            // shown a moment before climbs no step, and an answer given ahead of time moves nothing of the schedule.
            if (card == null && !early) {
                step =
                    when (event.verdict) {
                        Verdict.RIGHT -> if (shown) step else minOf(step + 1, Thresholds.LADDER_TOP_STEP)
                        Verdict.WRONG, Verdict.DECLINED -> 0
                        else -> step
                    }
            }
        }
    }
}
