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
     * The forms a fact can be asked in: the card, which proves the memory, and the sentence with a blank, which is a cue and
     * proves nothing beyond RECALLED. [makeItem] says which one a fact gets.
     */
    private val kinds: List<ItemKind> = listOf(ItemKind.CARD, ItemKind.CLOZE)

    /** A fact looked at by the planner, with what is known about it. */
    private class Entry(
        val snapshot: FactSnapshot,
        val state: FactState,
        val exposed: Boolean,
        val freshness: Freshness,
        val events: List<FeedEvent>,
        /** The item asked of this fact, in the form chosen once by [makeItem]: a fact that cannot be asked in any form never gets an entry. */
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
                    val item = makeItem(snapshot, own, Freshness.RELEARN, now, seed, today) ?: continue
                    relearn.add(Entry(snapshot, state, true, Freshness.RELEARN, own, item))
                }
                continue
            }
            val lastRows = exposedEvents.filter { it.freshness != Freshness.RELEARN }.takeLast(Thresholds.RIGHT_IN_A_ROW_THEN_REST)
            val resting = lastRows.size == Thresholds.RIGHT_IN_A_ROW_THEN_REST && lastRows.all { it.verdict == Verdict.RIGHT }
            val dueAt = state.dueAt
            if (resting && dueAt != null && dueAt > now) continue
            val freshness = freshnessOf(exposed, state, now)
            // A fact seen less than an hour ago pays nothing (its card may have been reviewed in the old "Fiches" screen a moment
            // ago): asking it now would spend it for nothing, and the count of what still pays would promise points it cannot give.
            val gap = FactLevels.gapDays(snapshot, own, now)
            if (gap != null && Scoring.delayFactor(gap, freshness) == 0f) continue
            // A fact that cannot be asked in any form is dropped here, before the cut to FACTS_MAX: three hundred of them must
            // not push the facts that can be asked out of the run.
            val item = makeItem(snapshot, own, freshness, now, seed, today) ?: continue
            regular.add(Entry(snapshot, state, exposed, freshness, own, item))
        }

        // At most FACTS_MAX facts are looked at, class by class: what is due (the most urgent first), then the new facts, then
        // those asked ahead of time, which are the first to go. A reader with hundreds of facts seen and not yet due must
        // still be given new ones.
        val byDueDate = compareBy<Entry>({ it.state.dueAt ?: Long.MIN_VALUE }, { it.snapshot.fact.id.value })
        val looked =
            regular.filter { it.freshness == Freshness.OVERDUE || it.freshness == Freshness.DUE }.sortedWith(byDueDate) +
                regular.filter { it.freshness == Freshness.NEW }.sortedWith(newOrder) +
                regular.filter { it.freshness == Freshness.EARLY && offeredEarly(it, now) }.sortedWith(earlyOrder)
        val kept = looked.take(Thresholds.FACTS_MAX)

        // Supply order: due first, then new, then early (as many as still pay today).
        val due = candidates(kept.filter { it.freshness == Freshness.OVERDUE || it.freshness == Freshness.DUE }, byRetrievability)
        val fresh = candidates(kept.filter { it.freshness == Freshness.NEW }, newOrder)
        val early = candidates(kept.filter { it.freshness == Freshness.EARLY && offeredEarly(it, now) }, earlyOrder).take(earlyAllowed)
        val supply = due + fresh + early
        val all = if (supply.size < runSize) supply + candidates(relearn, byRetrievability) else supply

        val run = pickRun(all, minOf(runSize, all.size))
        return FeedPlan(
            items = arrange(run).map { it.item },
            reprise = reprise,
            exhausted = all.size < runSize,
            payableCount = maxOf(0, minOf(run.size, Thresholds.DAILY_REDUCED_UP_TO - validToday)),
        )
    }

    /**
     * Whether a fact that is not yet due may be asked ahead of time. Any exposure sets back the clock of the next proof, so a fact
     * at RECALLED or above whose proof falls within [Thresholds.EARLY_NOT_WITHIN_DAYS] days is left for its own day. A fact below
     * RECALLED has no proof at stake and is always welcome.
     */
    private fun offeredEarly(entry: Entry, now: Long): Boolean {
        if (entry.state.level.ordinal < FactLevel.RECALLED.ordinal) return true
        val dueAt = entry.state.dueAt ?: return true
        return dueAt - now > Thresholds.EARLY_NOT_WITHIN_DAYS * Thresholds.DAY_MILLIS
    }

    /**
     * The order of the facts asked ahead of time: those below RECALLED first (a right answer is what they need), then those
     * whose due date is the farthest (the proof least in danger of being set back); the id settles ties.
     */
    private val earlyOrder: Comparator<Entry> =
        compareBy<Entry> { if (it.state.level.ordinal < FactLevel.RECALLED.ordinal) 0 else 1 }
            .thenByDescending { it.state.dueAt ?: Long.MIN_VALUE }
            .thenBy { it.snapshot.fact.id.value }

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
     * Whether the fact of [snapshot] can be asked today in some form, as a fact that is due: a card when it has a question and
     * an answer, else a blank when its sentence gives one and it had none in the last [Thresholds.CLOZE_PER_FACT_DAYS] days.
     * [events] are the counted events (those of other facts are left out here). This is what the supply of a day counts: a
     * fact that cannot be asked is not something there was to retrieve.
     */
    fun askable(snapshot: FactSnapshot, events: List<FeedEvent>, now: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val own = FeedHistory.inOrder(events.filter { it.factId == snapshot.fact.id })
        return makeItem(snapshot, own, Freshness.DUE, now, 0L, DayClock.dayOf(now, zone)) != null
    }

    /**
     * The item of a fact, and the one place where its form is chosen. A blank is a cue: answering it proves nothing beyond
     * RECALLED, and any exposure sets the clock of the next proof back. So a fact that can be a card keeps its card for the day
     * it is due, and the blank is used where it costs no proof:
     *  - a second chance (RELEARN) is asked in the form that was just missed, or in the other one when that cannot be made;
     *  - a fact that can be a card is a card, except when it is asked ahead of time (EARLY): then a blank, a light reminder,
     *    unless it had a blank in the last [Thresholds.CLOZE_PER_FACT_DAYS] days;
     *  - a fact that cannot be a card (an idea, a quote) is a blank, unless it had one in the last
     *    [Thresholds.CLOZE_PER_FACT_DAYS] days: then it is not askable today and null is returned.
     * A due card never vanishes because of a blank. [today] is the day of [now], needed to find the form just missed.
     */
    private fun makeItem(snapshot: FactSnapshot, events: List<FeedEvent>, freshness: Freshness, now: Long, seed: Long, today: Long): FeedItem? {
        fun make(kind: ItemKind): FeedItem? = ItemFactories.make(snapshot, kind, freshness, now, seed)
        if (freshness == Freshness.RELEARN) {
            val missed = events.lastOrNull { it.day == today && FeedHistory.isExposure(it) }?.kind
            val order = (listOfNotNull(missed) + kinds).filter { it in kinds }.distinct()
            for (kind in order) make(kind)?.let { return it }
            return null
        }
        val since = now - Thresholds.CLOZE_PER_FACT_DAYS * Thresholds.DAY_MILLIS
        val hadBlank = events.any { FeedHistory.isExposure(it) && it.kind == ItemKind.CLOZE && it.at > since }
        val card = make(ItemKind.CARD)
        if (card != null) {
            if (freshness != Freshness.EARLY || hadBlank) return card
            return make(ItemKind.CLOZE) ?: card
        }
        return if (hadBlank) null else make(ItemKind.CLOZE)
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
     * The order of the run. Slot 1 stays where it is. After it, of all the orders, the one with the fewest pairs of neighbours of
     * one document and the fewest items that make more than [Thresholds.SAME_KIND_IN_A_ROW_MAX] of one form in a row; among those,
     * the one closest to the planned order (the earliest planned item first). Every order is tried up to
     * [Thresholds.ARRANGE_ALL_ORDERS_UP_TO] items: one pass that swaps neighbours cannot see that [A, A, B, C, C] has an order
     * without neighbours of one document. A longer run is put in order by the two passes.
     */
    private fun arrange(run: List<Candidate>): List<Candidate> {
        val size = run.size
        if (size <= 2) return run
        if (size > Thresholds.ARRANGE_ALL_ORDERS_UP_TO) return separateKinds(separateDocuments(run))
        val order = IntArray(size)
        val used = BooleanArray(size)
        used[0] = true
        var best: IntArray? = null
        var bestCost = Int.MAX_VALUE

        fun clashes(position: Int, candidate: Int): Int {
            var cost = 0
            if (run[candidate].item.fact.documentId == run[order[position - 1]].item.fact.documentId) cost++
            val most = Thresholds.SAME_KIND_IN_A_ROW_MAX
            if (position >= most && (1..most).all { run[order[position - it]].item.kind == run[candidate].item.kind }) cost++
            return cost
        }

        fun search(position: Int, cost: Int) {
            // Orders are tried from the planned one on: only a strictly better order replaces the best so far.
            if (cost >= bestCost) return
            if (position == size) {
                best = order.copyOf()
                bestCost = cost
                return
            }
            for (candidate in 1 until size) {
                if (used[candidate]) continue
                used[candidate] = true
                order[position] = candidate
                search(position + 1, cost + clashes(position, candidate))
                used[candidate] = false
                if (bestCost == 0) return
            }
        }
        search(1, 0)
        return best?.map { run[it] } ?: run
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

    /**
     * One pass over the run: when three items in a row have the same kind, the third swaps with the first later item of another
     * kind, so that the run is not three blanks or three cards in a row (the limit is [Thresholds.SAME_KIND_IN_A_ROW_MAX]).
     * A swap that does not put two items of one document side by side is preferred. Slot 1 never moves. When no later item has
     * another kind, the run stays as it is.
     */
    private fun separateKinds(run: List<Candidate>): List<Candidate> {
        val out = run.toMutableList()
        val tooMany = Thresholds.SAME_KIND_IN_A_ROW_MAX
        fun neighbours(list: List<Candidate>): Int = (1 until list.size).count { list[it].item.fact.documentId == list[it - 1].item.fact.documentId }
        for (i in tooMany until out.size) {
            val kind = out[i].item.kind
            if ((1..tooMany).any { out[i - it].item.kind != kind }) continue
            val later = (i + 1 until out.size).filter { out[it].item.kind != kind }
            val before = neighbours(out)
            val target =
                later.firstOrNull { t ->
                    val trial = out.toMutableList()
                    trial[t] = out[i]
                    trial[i] = out[t]
                    neighbours(trial) <= before
                } ?: later.firstOrNull() ?: continue
            val moved = out[target]
            out[target] = out[i]
            out[i] = moved
        }
        return out
    }
}
