package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FactLevel
import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.FactState
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.ReviewScheduler
import io.github.benidrissa.lectio.model.Verdict
import java.time.ZoneId

data class FeedPlan(val items: List<FeedItem>, val reprise: Boolean, val exhausted: Boolean, val payableCount: Int)

/**
 * Chooses the next run: what to ask, in which order, and whether the person has been away. Pure: the same arguments give the
 * same plan, whatever the order of the snapshots. Nothing is random; [FeedPlanner.plan] only hands the seed to the item makers.
 */
object FeedPlanner {
    /**
     * The forms a fact can be asked in, by order of preference. Only the card exists tonight; a second form is one more entry
     * here and one more factory in [ItemFactories].
     */
    private val kinds: List<ItemKind> = listOf(ItemKind.CARD)

    /** A fact looked at by the planner, with what is known about it. */
    private class Entry(
        val snapshot: FactSnapshot,
        val state: FactState,
        val exposed: Boolean,
        val freshness: Freshness,
        val events: List<FeedEvent>,
        /** The card asked of this fact, made once: a fact that cannot be asked in any form never gets an entry. */
        val item: FeedItem,
    )

    /** A fact that can be asked, with its item. */
    private class Candidate(val item: FeedItem, val state: FactState)

    /**
     * The next run for [snapshots] at [now]. [states] holds the replayed state of the facts; a fact missing from it is replayed
     * on the spot from its COUNTED events only (after the reset, not from the future): an event the game ignores must not give
     * the fact a past. [size] is the number of items wanted; after a long absence the run is [Thresholds.REPRISE_RUN_SIZE]
     * items at most. The day of [now] is read in [zone].
     *
     * Simple readings where the rules are silent: events of the person's reset, or dated after tomorrow, are ignored everywhere;
     * "the last counted event" of the reprise is the latest of those, whatever its verdict; "right three times in a row at one
     * level" is read as "right on its last three exposures", the exposures that were a second chance of the same day (RELEARN) being skipped: the
     * answer was just shown, so it says nothing of what the person remembers.
     */
    fun plan(
        snapshots: List<FactSnapshot>,
        states: Map<FactId, FactState>,
        events: List<FeedEvent>,
        prefs: EngagementPrefs,
        now: Long,
        seed: Long,
        size: Int = Thresholds.RUN_SIZE,
        zone: ZoneId = ZoneId.systemDefault(),
    ): FeedPlan {
        val today = DayClock.dayOf(now, zone)
        val counted = FeedHistory.counted(events, prefs, today)
        val byFact = counted.groupBy { it.factId }.mapValues { FeedHistory.inOrder(it.value) }
        val eventsOfToday = counted.filter { it.day == today && FeedHistory.isExposure(it) }
        val validToday = counted.count { it.day == today && FeedHistory.isValidAttempt(it) }
        val earlyAllowed = maxOf(0, Thresholds.EARLY_PAID_PER_DAY - eventsOfToday.count { it.freshness == Freshness.EARLY })

        val reprise = counted.isNotEmpty() && now - counted.maxOf { it.at } >= Thresholds.REPRISE_AFTER_DAYS * Thresholds.DAY_MILLIS
        val runSize = maxOf(0, if (reprise) minOf(size, Thresholds.REPRISE_RUN_SIZE) else size)

        // Which facts are in, which are out, and which come back as a second chance.
        val regular = ArrayList<Entry>()
        val relearn = ArrayList<Entry>()
        for (snapshot in snapshots.sortedBy { it.fact.id.value }.distinctBy { it.fact.id.value }) {
            val factId = snapshot.fact.id
            val own = byFact[factId].orEmpty()
            val askedToday = own.filter { it.day == today && FeedHistory.isExposure(it) }
            val state = states[factId] ?: FactLevels.replay(snapshot, own, now)
            val exposedEvents = own.filter { FeedHistory.isExposure(it) }
            val exposed = exposedEvents.isNotEmpty() || hasLegacyReview(snapshot)
            if (askedToday.isNotEmpty()) {
                val missed = askedToday.last().verdict.let { it == Verdict.WRONG || it == Verdict.DECLINED }
                if (missed && askedToday.none { it.freshness == Freshness.RELEARN }) {
                    val item = makeItem(snapshot, own, Freshness.RELEARN, now, seed) ?: continue
                    relearn.add(Entry(snapshot, state, true, Freshness.RELEARN, own, item))
                }
                continue
            }
            val lastRows = exposedEvents.filter { it.freshness != Freshness.RELEARN }.takeLast(Thresholds.RIGHT_IN_A_ROW_THEN_REST)
            val resting = lastRows.size == Thresholds.RIGHT_IN_A_ROW_THEN_REST && lastRows.all { it.verdict == Verdict.RIGHT }
            val dueAt = state.dueAt
            if (resting && dueAt != null && dueAt > now) continue
            val freshness = freshnessOf(exposed, state, now)
            // A fact that cannot be asked in any form is dropped here, before the cut to FACTS_MAX: three hundred of them must
            // not push the facts that can be asked out of the run.
            val item = makeItem(snapshot, own, freshness, now, seed) ?: continue
            regular.add(Entry(snapshot, state, exposed, freshness, own, item))
        }

        // At most FACTS_MAX facts are looked at, class by class: what is due (the most urgent first), then the new facts, then
        // those asked ahead of time, which are the first to go. A reader with hundreds of facts seen and not yet due must
        // still be given new ones.
        val byDueDate = compareBy<Entry>({ it.state.dueAt ?: Long.MIN_VALUE }, { it.snapshot.fact.id.value })
        val looked =
            regular.filter { it.freshness == Freshness.OVERDUE || it.freshness == Freshness.DUE }.sortedWith(byDueDate) +
                regular.filter { it.freshness == Freshness.NEW }.sortedWith(newOrder) +
                regular.filter { it.freshness == Freshness.EARLY }.sortedWith(byDueDate)
        val kept = looked.take(Thresholds.FACTS_MAX)

        // Supply order: due first, then new, then early (as many as still pay today).
        val due = candidates(kept.filter { it.freshness == Freshness.OVERDUE || it.freshness == Freshness.DUE }, byRetrievability)
        val fresh = candidates(kept.filter { it.freshness == Freshness.NEW }, newOrder)
        val early = candidates(kept.filter { it.freshness == Freshness.EARLY }, byRetrievability).take(earlyAllowed)
        val supply = due + fresh + early
        val all = if (supply.size < runSize) supply + candidates(relearn, byRetrievability) else supply

        val run = pickRun(all, minOf(runSize, all.size))
        return FeedPlan(
            items = separateDocuments(run).map { it.item },
            reprise = reprise,
            exhausted = all.size < runSize,
            payableCount = maxOf(0, minOf(run.size, Thresholds.DAILY_REDUCED_UP_TO - validToday)),
        )
    }

    private val byRetrievability: Comparator<Entry> = compareBy<Entry>({ it.state.retrievability }, { it.snapshot.fact.id.value })

    /** New facts: those missed in a recall first, then the most recently created; the id settles ties. */
    private val newOrder: Comparator<Entry> =
        compareBy<Entry> { if (it.snapshot.fact.missedInRecall) 0 else 1 }
            .thenByDescending { it.snapshot.fact.createdAt }
            .thenBy { it.snapshot.fact.id.value }

    private fun hasLegacyReview(snapshot: FactSnapshot): Boolean =
        snapshot.legacy?.let { it.reviews > 0 || it.lastReviewedAt != null } ?: false

    /** NEW without any exposure; else OVERDUE when more than one interval late, DUE when late, EARLY when not yet due. */
    private fun freshnessOf(exposed: Boolean, state: FactState, now: Long): Freshness {
        if (!exposed) return Freshness.NEW
        val dueAt = state.dueAt ?: return Freshness.DUE
        if (dueAt > now) return Freshness.EARLY
        val interval = ReviewScheduler.intervalDays(state.step) * Thresholds.DAY_MILLIS
        return if (now > dueAt + interval) Freshness.OVERDUE else Freshness.DUE
    }

    /** The items of [entries] in the order of [order], each carrying the retrievability of its fact. */
    private fun candidates(entries: List<Entry>, order: Comparator<Entry>): List<Candidate> =
        entries.sortedWith(order).map { Candidate(it.item.copy(retrievability = it.state.retrievability), it.state) }

    /**
     * The item of an entry, in the first form that was not asked of this fact in the last [Thresholds.SAME_FORM_ONCE_IN_DAYS]
     * days. When every form was, the one asked longest ago is used again (tonight only the card exists, and a due card must
     * not vanish for that).
     */
    private fun makeItem(snapshot: FactSnapshot, events: List<FeedEvent>, freshness: Freshness, now: Long, seed: Long): FeedItem? {
        val since = now - Thresholds.SAME_FORM_ONCE_IN_DAYS * Thresholds.DAY_MILLIS
        val lastAsked = events.filter { FeedHistory.isExposure(it) }.groupBy { it.kind }.mapValues { e -> e.value.maxOf { it.at } }
        val ordered = kinds.sortedBy { (lastAsked[it] ?: Long.MIN_VALUE).let { at -> if (at <= since) Long.MIN_VALUE else at } }
        for (kind in ordered) {
            val item = ItemFactories.make(snapshot, kind, freshness, now, seed)
            if (item != null) return item
        }
        return null
    }

    private fun isDue(candidate: Candidate): Boolean =
        candidate.item.freshness == Freshness.OVERDUE || candidate.item.freshness == Freshness.DUE

    // The numbers of the slots of a run (counted from 1), named so that the rules below can be read against them.
    private const val SLOT_STARTING_WIN = 1
    private const val SLOT_MOST_URGENT = 2
    private const val SLOT_NEW_FACT = 3
    private const val SLOT_OTHER_DOCUMENT = 4

    /**
     * The run, slot by slot, from the candidates in supply order. Slot 1: the due or early fact most likely to be right among
     * those at RECALLED or above (a start that is a win). Slot 2: the most urgent due. Slot 3: a new fact. Slot 4: the most urgent
     * due of another document than slot 2. After that, and whenever a slot has nobody of its kind, the most urgent remaining.
     */
    private fun pickRun(candidates: List<Candidate>, count: Int): List<Candidate> {
        val remaining = candidates.toMutableList()
        val run = ArrayList<Candidate>()
        for (slot in 1..count) {
            val choice =
                when (slot) {
                    SLOT_STARTING_WIN ->
                        remaining
                            .filter { it.item.freshness != Freshness.NEW && it.item.freshness != Freshness.RELEARN }
                            .filter { it.state.level.ordinal >= FactLevel.RECALLED.ordinal }
                            .sortedWith(compareByDescending<Candidate> { it.state.retrievability }.thenBy { it.item.fact.id.value })
                            .firstOrNull()
                    SLOT_MOST_URGENT -> remaining.firstOrNull { isDue(it) }
                    SLOT_NEW_FACT -> remaining.firstOrNull { it.item.freshness == Freshness.NEW }
                    SLOT_OTHER_DOCUMENT -> run.getOrNull(SLOT_MOST_URGENT - 1)?.let { second -> remaining.firstOrNull { isDue(it) && it.item.fact.documentId != second.item.fact.documentId } }
                    else -> null
                } ?: remaining.first()
            remaining.remove(choice)
            run.add(choice)
        }
        return run
    }

    /**
     * One pass over the run: when an item has the document of the one before, it swaps with a later item of another document,
     * preferably one that does not create a new neighbour of the same document. Slot 1 never moves.
     */
    private fun separateDocuments(run: List<Candidate>): List<Candidate> {
        val out = run.toMutableList()
        fun document(index: Int): String? = out.getOrNull(index)?.let { it.item.fact.documentId }
        for (i in 1 until out.size) {
            val previous = document(i - 1)
            if (document(i) != previous) continue
            val clash = document(i)
            val later = (i + 1 until out.size).filter { document(it) != previous }
            // After the swap, position t holds the item of the clash: its two neighbours must be of another document.
            val clean = later.firstOrNull { t -> (t - 1 == i || document(t - 1) != clash) && document(t + 1) != clash }
            val target = clean ?: later.firstOrNull() ?: continue
            val moved = out[target]
            out[target] = out[i]
            out[i] = moved
        }
        return out
    }
}
