package io.github.benidrissa.lectio.model

import kotlinx.coroutines.flow.Flow

@JvmInline value class FactId(val value: String)
enum class ItemKind { CARD, CLOZE, SAY_AGAIN, EXPLAIN, PREDICT }
val ItemKind.cued: Boolean get() = this == ItemKind.CLOZE || this == ItemKind.PREDICT
enum class Freshness { OVERDUE, DUE, NEW, EARLY, RELEARN }
enum class Confidence { SURE, UNSURE }
enum class Verdict { RIGHT, PARTIAL, WRONG, DECLINED, REJECTED }
/** Who vouches for a verdict. Named EvidenceClass because model.Evidence already exists (research evidence). */
enum class EvidenceClass { EXACT, AI, RULES, SELF }
enum class FactSourceKind { CARD, QUESTION, RECALL_IDEA, HARVEST }
enum class JudgeMode { RULES, SELF }
enum class NudgeMode { NONE, DAILY, DAILY_AND_STREAK }
enum class SurpriseKind { GOLD_CARD, PAST_RETURN, CHEST, HYPERCORRECTION, REST_GIFT, MILESTONE, MEMORY_RETURN, DOUBLE_DAY }
enum class FactLevel { NEW, TRIED, RECALLED, RETAINED_7, ANCHORED_30, DURABLE_90 }
enum class DailyGoal(val points: Int) { SOFT(12), NORMAL(24), STEADY(48) }

data class Fact(
    val id: FactId, val documentId: String, val documentTitle: String, val language: String,
    val passage: Passage, val sentence: String, val section: Int,
    val question: String? = null, val answer: String? = null,
    val cardId: Long? = null, val questionId: Long? = null,
    val source: FactSourceKind, val origin: AiEngineKind = AiEngineKind.RULES,
    val missedInRecall: Boolean = false, val createdAt: Long = 0,
)

/** What the old review card says about a fact, so the owner's history counts from the first launch. */
data class LegacyCard(val step: Int, val reviews: Int, val lastReviewedAt: Long?, val dueAt: Long)
data class FactSnapshot(val fact: Fact, val legacy: LegacyCard? = null)

data class FeedItem(
    val key: String, val fact: Fact, val kind: ItemKind, val variant: Int = 0,
    val freshness: Freshness, val prompt: String, val cue: String? = null,
    val expected: String, val minWords: Int = 1, val retrievability: Float = 1f,
    val longAnswer: Boolean = false,
)

data class FeedAttempt(
    val text: String, val mode: AnswerMode, val confidence: Confidence?,
    val declined: Boolean = false, val hintUsed: Boolean = false,
    val pasted: Boolean = false, val sourceVisible: Boolean = false, val elapsedMs: Long = 0,
    val selfGrade: Verdict? = null,
)

data class Judgement(
    val verdict: Verdict, val evidence: EvidenceClass, val engine: AiEngineKind,
    val coverage: Float = 0f, val matched: List<String> = emptyList(), val note: String? = null,
)

data class PointLine(val label: String, val points: Int)
data class Surprise(val kind: SurpriseKind, val text: String, val bonusPoints: Int = 0)

data class FeedEvent(
    val id: Long = 0, val at: Long, val day: Long, val documentId: String, val factId: FactId, val itemKey: String,
    val kind: ItemKind, val variant: Int, val freshness: Freshness, val verdict: Verdict, val evidence: EvidenceClass,
    val engine: AiEngineKind, val confidence: Confidence?, val mode: AnswerMode, val words: Int,
    val hintUsed: Boolean, val contested: Boolean, val points: Int, val anchorPoints: Int,
    val gapDays: Float?, val runId: Long, val durationMs: Long, val seed: Long = 0, val coverage: Float = 0f,
    val gold: Boolean = false, val textHash: Long = 0,
)

data class FactState(
    val factId: FactId, val level: FactLevel, val step: Int, val lastRetrievalAt: Long?, val dueAt: Long?,
    val retrievability: Float, val fading: Boolean, val legacy: Boolean = false,
)

data class WeeklyGoal(val target: Int, val done: Int)
data class Scoreboard(
    val todayPoints: Int, val goalPoints: Int, val goalReached: Boolean,
    val streakDays: Int, val bestStreak: Int, val rests: Int, val streakAtRisk: Boolean,
    val totalPoints: Long, val anchorPoints: Int, val level: Int, val levelName: String, val toNextLevel: Int,
    val ideasRetained7: Int, val ideasAnchored30: Int, val dueCount: Int, val welcomeDays: Boolean,
    val validAttemptsToday: Int = 0, val doubleDay: Boolean = false, val weeklyGoal: WeeklyGoal? = null,
)

/** One line per local day, from the log; supplyItems is written when Flux first opens that day. */
data class DayStat(val day: Long, val points: Int, val distinctFacts: Int, val supplyItems: Int, val paused: Boolean = false)

data class FeedRun(
    val id: Long, val items: List<FeedItem>, val reprise: Boolean, val exhausted: Boolean,
    val payableCount: Int, val nextAppointmentAt: Long?, val nextAppointmentCount: Int,
)

data class FeedOutcome(
    val event: FeedEvent, val judgement: Judgement, val lines: List<PointLine>, val board: Scoreboard,
    val levelFrom: FactLevel, val levelTo: FactLevel, val surprise: Surprise? = null, val requeue: FeedItem? = null,
    val source: String, val rejectedReason: String? = null, val contestable: Boolean = false,
)

data class EngagementPrefs(
    val enabled: Boolean = true, val goal: DailyGoal = DailyGoal.NORMAL,
    val quietStartHour: Int = 22, val quietEndHour: Int = 8,
    val nudges: NudgeMode = NudgeMode.DAILY_AND_STREAK, val haptics: Boolean = true, val sound: Boolean = false,
    val dictationEnabled: Boolean = true, val sober: Boolean = false, val judgeMode: JudgeMode = JudgeMode.RULES,
    val pausedUntil: Long = 0, val firstUseDay: Long = 0, val appointmentAt: Long = 0,
    val ignoredNudges: Int = 0, val lastNudgeDay: Long = -1, val resetAt: Long = 0,
    /** The moment the pause was set: it covers the days from this one to that of [pausedUntil]. 0 when not recorded. */
    val pausedFrom: Long = 0,
)

/** Append-only store of the engagement database. Implemented by Room in :core:engagement, in memory in :core:testing. */
interface FeedEventStore {
    suspend fun append(event: FeedEvent): Long
    suspend fun all(): List<FeedEvent>
    suspend fun markContested(id: Long)
    suspend fun recordSupply(day: Long, items: Int)
    suspend fun supply(): Map<Long, Int>
    suspend fun kvGet(key: String): String?
    suspend fun kvPut(key: String, value: String)
    /** Emits a new number after every write; used to refresh the board. */
    fun changes(): Flow<Long>
}

/** Assembles facts from the existing stores, read only. Implemented in :core:feed (service package). */
interface FeedSources { suspend fun snapshots(now: Long): List<FactSnapshot> }

fun interface SurprisePolicy { fun draw(seed: Long, ctx: SurpriseContext): Surprise? }
data class SurpriseContext(
    val verdict: Verdict, val confidence: Confidence?, val gapDays: Float?, val goldToday: Int,
    val doubleDay: Boolean, val pastReturnAvailable: Boolean, val daysSincePastReturn: Int, val atRunEnd: Boolean,
)

/**
 * What the feed would ask, as the reminders need it. As of the `now` given to [FeedService.offer].
 * [facts]: one state per idea the feed can ask in some form on that day, due or not yet: no idea marked as useless, none that no
 * form can ask that day, none seen less than an hour before `now` (an answer would pay nothing). Same states as
 * [FeedService.facts] for those ideas.
 * [restingToday]: among them, the ideas the feed leaves out until that day ends (skipped twice that day, or already asked).
 * [anchorIfRight]: for the ideas of [facts] that are not resting and not asked ahead of time, the anchor points a right answer
 * without a hint would pay if the feed asked the idea now, in the form it would choose and with the judge that would grade it
 * (the self-graded mode, a long answer and a sentence with a blank stop at RECALLED). Absent: nothing to gain.
 * [paidLeft]: how many more answers are paid on that day, the daily cap taken off; 0 when the cap is reached.
 */
data class FeedOffer(
    val facts: List<FactState>,
    val restingToday: Set<FactId> = emptySet(),
    val anchorIfRight: Map<FactId, Int> = emptyMap(),
    val paidLeft: Int = Int.MAX_VALUE,
)

interface FeedService {
    val board: Flow<Scoreboard>
    /** Also records the day's supplyItems the first time it is called on a local day. Never on the main thread. */
    suspend fun nextRun(now: Long = System.currentTimeMillis(), size: Int = 5): FeedRun
    suspend fun submit(item: FeedItem, attempt: FeedAttempt, runId: Long, now: Long = System.currentTimeMillis()): FeedOutcome
    suspend fun skip(item: FeedItem)
    suspend fun contest(eventId: Long)
    suspend fun flagUseless(item: FeedItem)
    suspend fun prefs(): EngagementPrefs
    suspend fun updatePrefs(transform: (EngagementPrefs) -> EngagementPrefs)
    suspend fun facts(): List<FactState>
    suspend fun events(): List<FeedEvent>

    /**
     * What the feed would ask at [now] (see [FeedOffer]). Read only: it records nothing (no supply of the day, no run number,
     * no first day of use). A background job calls it. A service that does not know better answers with all its facts.
     */
    suspend fun offer(now: Long = System.currentTimeMillis()): FeedOffer = FeedOffer(facts())
}
