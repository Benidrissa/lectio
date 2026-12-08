package io.github.benidrissa.lectio.testing

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.Fact
import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FactLevel
import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.FactSourceKind
import io.github.benidrissa.lectio.model.FactState
import io.github.benidrissa.lectio.model.FeedAttempt
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.FeedEventStore
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.FeedOffer
import io.github.benidrissa.lectio.model.FeedOutcome
import io.github.benidrissa.lectio.model.FeedRun
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.FeedSources
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.Judgement
import io.github.benidrissa.lectio.model.LegacyCard
import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.PointLine
import io.github.benidrissa.lectio.model.Scoreboard
import io.github.benidrissa.lectio.model.Verdict
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** Made-up facts, items and boards for the tests of the feed. Nothing here comes from a real document. */
object FeedSamples {
    const val DOCUMENT_ID: String = "doc-memoire"
    const val OTHER_DOCUMENT_ID: String = "doc-attention"

    /** A moment to count days from; the samples never read the clock. */
    const val NOW: Long = 1_780_000_000_000L
    const val DAY: Long = 24L * 60 * 60 * 1000

    private val lines =
        listOf(
            Triple("Pendant quelle phase du sommeil les souvenirs de la journée se consolident-ils ?", "Pendant le sommeil profond", "Les souvenirs de la journée se consolident pendant le sommeil profond."),
            Triple("Que fait le cerveau des événements de la journée pendant la nuit ?", "Il les rejoue", "Pendant la nuit, le cerveau rejoue les événements de la journée."),
            Triple("Quel effet a une nuit trop courte sur ce qui vient d'être appris ?", "Elle le fragilise", "Une nuit trop courte fragilise ce qui vient d'être appris."),
            Triple("Combien d'éléments la mémoire de travail garde-t-elle à la fois ?", "Environ quatre éléments", "La mémoire de travail garde environ quatre éléments à la fois."),
            Triple("Qu'est-ce qui aide le plus à retenir : relire ou se tester ?", "Se tester", "Se tester aide davantage à retenir que relire le même texte."),
            Triple("Pourquoi espacer les révisions ?", "Parce que l'oubli partiel rend le rappel plus utile", "Espacer les révisions laisse un oubli partiel, qui rend le rappel plus utile."),
        )

    /** Fact number [n] (from 0): the first four belong to one document, the others to a second one. */
    fun fact(n: Int): Fact {
        val (question, answer, sentence) = lines[n % lines.size]
        val second = n % lines.size >= 4
        return Fact(
            id = FactId("fact-$n"),
            documentId = if (second) OTHER_DOCUMENT_ID else DOCUMENT_ID,
            documentTitle = if (second) "Apprendre à apprendre" else "Le sommeil et la mémoire",
            language = "fr",
            passage = Passage(block = 10 + n, start = 0, end = sentence.length),
            sentence = sentence,
            section = 1,
            question = question,
            answer = answer,
            cardId = 100L + n,
            questionId = 200L + n,
            source = FactSourceKind.CARD,
            origin = AiEngineKind.RULES,
            createdAt = NOW - 30 * DAY,
        )
    }

    /** Six facts: two old cards reviewed before the feed existed (one due, one overdue) and four never asked. */
    fun snapshots(): List<FactSnapshot> =
        List(lines.size) { n ->
            val legacy =
                when (n) {
                    0 -> LegacyCard(step = 1, reviews = 2, lastReviewedAt = NOW - 8 * DAY, dueAt = NOW - DAY)
                    1 -> LegacyCard(step = 0, reviews = 1, lastReviewedAt = NOW - 5 * DAY, dueAt = NOW - 4 * DAY)
                    else -> null
                }
            FactSnapshot(fact(n), legacy)
        }

    fun item(n: Int, freshness: Freshness = if (n < 2) Freshness.DUE else Freshness.NEW): FeedItem {
        val fact = fact(n)
        return FeedItem(
            key = "${fact.id.value}:CARD:0",
            fact = fact,
            kind = ItemKind.CARD,
            freshness = freshness,
            prompt = fact.question.orEmpty(),
            expected = fact.answer.orEmpty(),
            minWords = 2,
            retrievability = if (n < 2) 0.6f else 1f,
        )
    }

    /** A run of five items of two documents. */
    fun run(): FeedRun =
        FeedRun(id = 1, items = List(5) { item(it) }, reprise = false, exhausted = false, payableCount = 5, nextAppointmentAt = NOW + DAY, nextAppointmentCount = 4)

    fun board(): Scoreboard =
        Scoreboard(
            todayPoints = 9, goalPoints = 24, goalReached = false,
            streakDays = 3, bestStreak = 6, rests = 1, streakAtRisk = true,
            totalPoints = 212, anchorPoints = 34, level = 1, levelName = "Éveil", toNextLevel = 11,
            ideasRetained7 = 2, ideasAnchored30 = 0, dueCount = 7, welcomeDays = false, validAttemptsToday = 3,
        )

    /**
     * What a plain service would answer, good enough for a screen under test: "Je ne sais pas" is declined, an empty answer is
     * rejected, anything else is right for 3 points, plus 1 when the person said they were sure.
     */
    fun outcome(item: FeedItem, attempt: FeedAttempt, runId: Long, now: Long, board: Scoreboard, eventId: Long = 1): FeedOutcome {
        val verdict =
            when {
                attempt.declined -> Verdict.DECLINED
                attempt.text.isBlank() -> Verdict.REJECTED
                else -> Verdict.RIGHT
            }
        val lines =
            if (verdict != Verdict.RIGHT) {
                emptyList()
            } else {
                listOfNotNull(PointLine("Fiche", 3), if (attempt.confidence == Confidence.SURE) PointLine("Pari juste", 1) else null)
            }
        val points = lines.sumOf { it.points }
        val event =
            FeedEvent(
                id = eventId, at = now, day = now / DAY, documentId = item.fact.documentId, factId = item.fact.id, itemKey = item.key,
                kind = item.kind, variant = item.variant, freshness = item.freshness, verdict = verdict, evidence = EvidenceClass.RULES,
                engine = AiEngineKind.RULES, confidence = attempt.confidence, mode = attempt.mode,
                words = attempt.text.split(' ').count { it.isNotBlank() }, hintUsed = attempt.hintUsed, contested = false, points = points,
                anchorPoints = if (verdict == Verdict.RIGHT) 2 else 0, gapDays = null, runId = runId, durationMs = attempt.elapsedMs,
            )
        val after = board.copy(todayPoints = board.todayPoints + points, totalPoints = board.totalPoints + points, goalReached = board.todayPoints + points >= board.goalPoints)
        return FeedOutcome(
            event = event,
            judgement = Judgement(verdict, EvidenceClass.RULES, AiEngineKind.RULES, coverage = if (verdict == Verdict.RIGHT) 1f else 0f),
            lines = lines,
            board = after,
            levelFrom = FactLevel.NEW,
            levelTo = if (verdict == Verdict.RIGHT) FactLevel.RECALLED else FactLevel.NEW,
            source = item.fact.sentence,
            rejectedReason = if (verdict == Verdict.REJECTED) "Réponse recopiée ou trop courte : reformulez avec vos mots." else null,
            contestable = false,
        )
    }
}

/** The log of the feed, kept in memory. */
class InMemoryFeedEventStore : FeedEventStore {
    private val lock = Any()
    private val events = ArrayList<FeedEvent>()
    private val supplyByDay = LinkedHashMap<Long, Int>()
    private val values = HashMap<String, String>()
    private val version = MutableStateFlow(0L)

    override suspend fun append(event: FeedEvent): Long =
        synchronized(lock) {
            val id = events.size + 1L
            events.add(event.copy(id = id))
            version.value++
            id
        }

    override suspend fun all(): List<FeedEvent> = synchronized(lock) { events.toList() }

    override suspend fun markContested(id: Long) {
        synchronized(lock) {
            val index = events.indexOfFirst { it.id == id }
            if (index >= 0) {
                events[index] = events[index].copy(contested = true)
                version.value++
            }
        }
    }

    /** The first number recorded for a day stays: it is what there was to retrieve when the feed first opened that day. */
    override suspend fun recordSupply(day: Long, items: Int) {
        synchronized(lock) {
            if (day !in supplyByDay) {
                supplyByDay[day] = items
                version.value++
            }
        }
    }

    override suspend fun supply(): Map<Long, Int> = synchronized(lock) { supplyByDay.toMap() }

    override suspend fun kvGet(key: String): String? = synchronized(lock) { values[key] }

    override suspend fun kvPut(key: String, value: String) {
        synchronized(lock) {
            values[key] = value
            version.value++
        }
    }

    override fun changes(): Flow<Long> = version
}

/** Facts handed over as they are. */
class FakeFeedSources(var snapshots: List<FactSnapshot> = FeedSamples.snapshots()) : FeedSources {
    override suspend fun snapshots(now: Long): List<FactSnapshot> = snapshots
}

/**
 * A feed service for the tests of the screens. It hands out [run], answers every attempt with the next of [outcomes] (or, when
 * none is scripted, with [FeedSamples.outcome]) and keeps what it was asked.
 */
class FakeFeedService(var run: FeedRun = FeedSamples.run(), board: Scoreboard = FeedSamples.board()) : FeedService {
    val boardState = MutableStateFlow(board)
    override val board: Flow<Scoreboard> get() = boardState

    /** Outcomes to answer with, in order. */
    val outcomes = ArrayDeque<FeedOutcome>()

    val submitted = ArrayList<Pair<FeedItem, FeedAttempt>>()
    val skipped = ArrayList<FeedItem>()
    val contested = ArrayList<Long>()
    val flagged = ArrayList<FeedItem>()
    val log = ArrayList<FeedEvent>()
    var preferences = EngagementPrefs()
    var states: List<FactState> = emptyList()
    var runsAsked = 0

    /** What [offer] answers; when null, every one of [states], none resting, nothing to gain. */
    var offered: FeedOffer? = null

    override suspend fun nextRun(now: Long, size: Int): FeedRun {
        runsAsked++
        return run.copy(items = run.items.take(size))
    }

    override suspend fun submit(item: FeedItem, attempt: FeedAttempt, runId: Long, now: Long): FeedOutcome {
        submitted.add(item to attempt)
        val outcome = outcomes.removeFirstOrNull() ?: FeedSamples.outcome(item, attempt, runId, now, boardState.value, eventId = log.size + 1L)
        log.add(outcome.event)
        boardState.value = outcome.board
        return outcome
    }

    override suspend fun skip(item: FeedItem) {
        skipped.add(item)
    }

    override suspend fun contest(eventId: Long) {
        contested.add(eventId)
    }

    override suspend fun flagUseless(item: FeedItem) {
        flagged.add(item)
    }

    override suspend fun offer(now: Long): FeedOffer = offered ?: FeedOffer(states)

    override suspend fun prefs(): EngagementPrefs = preferences

    override suspend fun updatePrefs(transform: (EngagementPrefs) -> EngagementPrefs) {
        preferences = transform(preferences)
    }

    override suspend fun facts(): List<FactState> = states

    override suspend fun events(): List<FeedEvent> = log.toList()
}

/** An attempt typed from memory, for the tests. */
fun typedAttempt(text: String, confidence: Confidence? = Confidence.SURE): FeedAttempt = FeedAttempt(text = text, mode = AnswerMode.TYPED, confidence = confidence)
