package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.FactState
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.model.cued
import java.time.ZoneId

/**
 * A quest of the day. Each one is a way of learning that works, turned into a goal: what the games call a daily quest, pointed
 * at an act of memory instead of at time spent.
 */
enum class QuestKind {
    /** « Sans filet »: answers from memory without a hint, right or wrong. The search itself is the work. */
    EFFORT,

    /** « De tête »: right answers without a hint. */
    RIGHT,

    /** « Lucide »: bets in a row that matched the outcome (sure and right, or unsure and not right). Knowing what one knows. */
    LUCID,

    /** « Revanche »: an idea missed on an earlier day, found again today. */
    REVENGE,

    /** « Longue mémoire »: an idea found again a week or more after it was last seen. */
    LONG_MEMORY,

    /** « Mélange »: right answers on two different documents. */
    TWO_BOOKS,

    /** « De vive voix »: answers said aloud. */
    ALOUD,
}

/** A quest chosen for a day: what to do [target] times. */
data class QuestPlan(val kind: QuestKind, val target: Int)

/** A quest with how far the person is: [done] never goes above [target]. */
data class Quest(val kind: QuestKind, val target: Int, val done: Int) {
    val complete: Boolean get() = done >= target
}

/** The quests of the local day [day] (the day of [DayClock]); none when the day has too little to work on. */
data class QuestBoard(val day: Long, val quests: List<Quest>) {
    val completed: Int get() = quests.count { it.complete }
    val allComplete: Boolean get() = quests.isNotEmpty() && quests.all { it.complete }
}

/**
 * What a day has to work on, counted when its quests are chosen, so that no quest is set that the feed cannot serve.
 *
 * [open] are the facts the feed can still ask today (new or due, not asked yet today); [worked] those already answered today
 * from memory without a hint. Among the open facts and what was already achieved today: [revenge] were missed the last time
 * they were asked, on an earlier day; [longMemory] come back as a question a week or more after they were last seen;
 * [documents] is the number of documents to answer right on. [dictates] is true when dictation is on and the person has
 * already dictated an answer (the phone is then known to have a recogniser).
 */
data class QuestSupply(
    val open: Int,
    val worked: Int = 0,
    val revenge: Int = 0,
    val longMemory: Int = 0,
    val documents: Int = 1,
    val dictates: Boolean = false,
)

/**
 * The quests of the day: which ones, and how far along. Pure: the same arguments give the same answer.
 *
 * A quest pays no point and moves no level: it only names a goal. What it counts is always an answer given from memory in the
 * feed. The second chance of a miss ([Freshness.RELEARN]) counts for none of them: its answer was shown a moment before.
 */
object Quests {
    /**
     * The three quests of [day], or none under [QuestThresholds.MIN_FACTS] open facts. Always one quest of effort (« Sans filet » and
     * « De tête » take turns), then the challenge of the day when the supply has one, then « Lucide ». The challenge of the day is
     * « Revanche » or « Longue mémoire » when the day can serve one (they take turns when it can serve both), else « Mélange » or
     * « De vive voix »; when there is none, the other quest of effort takes the third place.
     */
    fun choose(day: Long, supply: QuestSupply): List<QuestPlan> {
        if (supply.open < QuestThresholds.MIN_FACTS) return emptyList()
        val efforts = if (Math.floorMod(day, 2L) == 0L) listOf(QuestKind.EFFORT, QuestKind.RIGHT) else listOf(QuestKind.RIGHT, QuestKind.EFFORT)
        val strong = listOfNotNull(QuestKind.REVENGE.takeIf { supply.revenge > 0 }, QuestKind.LONG_MEMORY.takeIf { supply.longMemory > 0 })
        val light = listOfNotNull(QuestKind.TWO_BOOKS.takeIf { supply.documents >= QuestThresholds.TWO_BOOKS_TARGET }, QuestKind.ALOUD.takeIf { supply.dictates })
        val special = turn(strong, day) ?: turn(light, day)
        val kinds = if (special != null) listOf(efforts[0], special, QuestKind.LUCID) else listOf(efforts[0], QuestKind.LUCID, efforts[1])
        return kinds.take(QuestThresholds.PER_DAY).map { QuestPlan(it, targetOf(it, supply)) }
    }

    private fun turn(kinds: List<QuestKind>, day: Long): QuestKind? =
        if (kinds.isEmpty()) null else kinds[Math.floorMod(day, kinds.size.toLong()).toInt()]

    private fun targetOf(kind: QuestKind, supply: QuestSupply): Int =
        when (kind) {
            QuestKind.EFFORT -> minOf(QuestThresholds.EFFORT_TARGET, supply.open + supply.worked)
            QuestKind.RIGHT -> QuestThresholds.RIGHT_TARGET
            QuestKind.LUCID -> QuestThresholds.LUCID_TARGET
            QuestKind.REVENGE -> QuestThresholds.REVENGE_TARGET
            QuestKind.LONG_MEMORY -> QuestThresholds.LONG_MEMORY_TARGET
            QuestKind.TWO_BOOKS -> QuestThresholds.TWO_BOOKS_TARGET
            QuestKind.ALOUD -> QuestThresholds.ALOUD_TARGET
        }

    /**
     * How far each quest of [plans] is on [day], from the counted events ([FeedHistory.counted]; those of earlier days are
     * needed for « Revanche »).
     *
     * An answer the person contested with « Ma réponse était juste » counts as right here: a quest pays nothing, so the benefit
     * of the doubt costs nothing, and a wrong verdict of the judge must not close a quest for the day.
     */
    fun progress(plans: List<QuestPlan>, events: List<FeedEvent>, day: Long): List<Quest> {
        val ordered = FeedHistory.inOrder(events)
        val today = attemptsOf(ordered, day)
        return plans.map { plan -> Quest(plan.kind, plan.target, doneOf(plan.kind, plan.target, today, ordered, day).coerceIn(0, plan.target)) }
    }

    /** The answers of [day] that a quest may count: judged attempts, the second chances left out. */
    private fun attemptsOf(ordered: List<FeedEvent>, day: Long): List<FeedEvent> =
        ordered.filter { it.day == day && it.freshness != Freshness.RELEARN && FeedHistory.isValidAttempt(it) }

    /** What was achieved for [kind], not cut at the target ([target] is only read by « Lucide », which stops at it). */
    private fun doneOf(kind: QuestKind, target: Int, today: List<FeedEvent>, ordered: List<FeedEvent>, day: Long): Int =
        when (kind) {
            QuestKind.EFFORT -> today.filter { !it.hintUsed && FeedHistory.countsForTheDay(it) }.distinctFacts()
            QuestKind.RIGHT -> today.filter { isRight(it) && !it.hintUsed }.distinctFacts()
            QuestKind.LUCID -> lucid(today, target)
            QuestKind.REVENGE -> today.filter { isRight(it) && missedBefore(ordered, it.factId, day) }.distinctFacts()
            QuestKind.LONG_MEMORY -> today.filter { isRight(it) && isLongMemory(it) }.distinctFacts()
            QuestKind.TWO_BOOKS -> rightDocuments(today).size
            QuestKind.ALOUD -> today.filter { it.mode == AnswerMode.DICTATED && FeedHistory.countsForTheDay(it) }.distinctFacts()
        }

    private fun rightDocuments(today: List<FeedEvent>): Set<String> = today.filter { isRight(it) }.mapTo(LinkedHashSet()) { it.documentId }

    private fun List<FeedEvent>.distinctFacts(): Int = map { it.factId }.distinct().size

    private fun isRight(event: FeedEvent): Boolean = event.verdict == Verdict.RIGHT || event.contested

    /** Found again without a cue and without a hint, [Thresholds.RETAINED_GAP_DAYS] days or more after the last time. */
    private fun isLongMemory(event: FeedEvent): Boolean =
        !event.hintUsed && !event.kind.cued && (event.gapDays ?: 0f) >= Thresholds.RETAINED_GAP_DAYS

    /**
     * The bets in a row that matched, read like [Calibration]: sure and right, or unsure and not right. Once [target] in a row
     * was reached in the day the quest stays done; before that, a bet that did not match starts the count again from nothing.
     */
    private fun lucid(today: List<FeedEvent>, target: Int): Int {
        var current = 0
        for (event in today) {
            val confidence = event.confidence ?: continue
            val matched = if (confidence == Confidence.SURE) isRight(event) else !isRight(event)
            current = if (matched) current + 1 else 0
            if (current >= target) return target
        }
        return current
    }

    /**
     * Whether the fact was missed the last time it was asked before [day]: its last exposure of an earlier day, the second
     * chances left out, was wrong or « Je ne sais pas », and the person did not contest it.
     */
    private fun missedBefore(ordered: List<FeedEvent>, factId: FactId, day: Long): Boolean {
        val last = ordered.lastOrNull { it.factId == factId && it.day < day && it.freshness != Freshness.RELEARN && FeedHistory.isExposure(it) }
        return last != null && !last.contested && (last.verdict == Verdict.WRONG || last.verdict == Verdict.DECLINED)
    }

    /**
     * What [day] has to work on. [snapshots] are the facts the feed may ask (those flagged as useless already left out),
     * [states] their replayed states and [counted] the counted events. A fact is open when it was not asked yet today, is new or
     * due, can be asked in some form, and was not seen within the hour (the feed would not ask it: it would pay nothing). What
     * was already achieved today is added to what is open, so that quests chosen late in a day still count the morning.
     */
    fun supply(
        snapshots: List<FactSnapshot>,
        states: Map<FactId, FactState>,
        counted: List<FeedEvent>,
        prefs: EngagementPrefs,
        day: Long,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): QuestSupply {
        val ordered = FeedHistory.inOrder(counted)
        val byFact = ordered.groupBy { it.factId }
        val askedToday = ordered.filter { it.day == day && FeedHistory.isExposure(it) }.mapTo(HashSet()) { it.factId }
        val today = attemptsOf(ordered, day)
        val open =
            snapshots.distinctBy { it.fact.id }.filter { snapshot ->
                val id = snapshot.fact.id
                val own = byFact[id].orEmpty()
                id !in askedToday &&
                    states[id]?.dueAt.let { it == null || it <= now } &&
                    FeedPlanner.askable(snapshot, own, now, zone) &&
                    FactLevels.gapDays(snapshot, own, now).let { it == null || Scoring.delayFactor(it, Freshness.DUE) > 0f }
            }
        val longOpen =
            open.count { snapshot ->
                val gap = FactLevels.gapDays(snapshot, byFact[snapshot.fact.id].orEmpty(), now)
                gap != null && gap >= Thresholds.RETAINED_GAP_DAYS && ItemFactories.make(snapshot, ItemKind.CARD, Freshness.DUE, now, 0L) != null
            }
        return QuestSupply(
            open = open.size,
            worked = doneOf(QuestKind.EFFORT, 0, today, ordered, day),
            revenge = open.count { missedBefore(ordered, it.fact.id, day) } + doneOf(QuestKind.REVENGE, 0, today, ordered, day),
            longMemory = longOpen + doneOf(QuestKind.LONG_MEMORY, 0, today, ordered, day),
            documents = (open.map { it.fact.documentId } + rightDocuments(today)).distinct().size,
            dictates = prefs.dictationEnabled && ordered.any { it.mode == AnswerMode.DICTATED },
        )
    }
}
