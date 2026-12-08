package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.Fact
import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.FactSourceKind
import io.github.benidrissa.lectio.model.FeedAttempt
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.LegacyCard
import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.Verdict
import java.time.ZoneId

/**
 * Made-up data shared by the tests of the feed. Nothing comes from a real document. Time is counted from [T0], a Monday at noon
 * in UTC: `at(3)` is Thursday at noon, `at(3, 20)` Friday at 08:00.
 */
internal object Fx {
    /** Monday 5 January 2026, 12:00 UTC. Its day number, with the day starting at 04:00, is [DAY0]. */
    const val T0: Long = 1_767_614_400_000L
    const val DAY0: Long = 20_458L

    val UTC: ZoneId = ZoneId.of("UTC")

    /** The moment [days] days, [hours] hours and [minutes] minutes after [T0]. */
    fun at(days: Int, hours: Int = 0, minutes: Int = 0): Long = T0 + days * Thresholds.DAY_MILLIS + hours * Thresholds.HOUR_MILLIS + minutes * 60_000L

    /** The day number of a moment, in UTC, the day starting at 04:00: the same rule as DayClock, written out for the fixtures. */
    fun dayOf(at: Long): Long = Math.floorDiv(at - 4 * Thresholds.HOUR_MILLIS, Thresholds.DAY_MILLIS)

    private val lines =
        listOf(
            Triple("Pendant quelle phase du sommeil les souvenirs se consolident-ils ?", "Pendant le sommeil profond", "Les souvenirs de la journée se consolident pendant le sommeil profond."),
            Triple("Que fait le cerveau des événements de la journée pendant la nuit ?", "Il les rejoue", "Pendant la nuit, le cerveau rejoue les événements de la journée."),
            Triple("Quel effet a une nuit trop courte sur ce qui vient d'être appris ?", "Elle le fragilise", "Une nuit trop courte fragilise ce qui vient d'être appris."),
            Triple("Combien d'éléments la mémoire de travail garde-t-elle à la fois ?", "Environ 4 éléments", "La mémoire de travail garde environ 4 éléments à la fois."),
            Triple("Qu'est-ce qui aide le plus à retenir : relire ou se tester ?", "Se tester plutôt que relire", "Se tester aide davantage à retenir que relire le même texte."),
            Triple("Pourquoi espacer les révisions ?", "Parce que l'oubli partiel rend le rappel plus utile", "Espacer les révisions laisse un oubli partiel, qui rend le rappel plus utile."),
        )

    fun factId(n: Int): FactId = FactId("fact-$n")

    /**
     * Fact number [n]. Its question, answer and sentence turn over six made-up lines; facts 0 to 3 of each six belong to
     * document "doc-a", facts 4 and 5 to "doc-b", unless [document] says otherwise.
     */
    fun fact(
        n: Int,
        document: String = if (n % 6 >= 4) "doc-b" else "doc-a",
        question: String? = lines[n % 6].first,
        answer: String? = lines[n % 6].second,
        sentence: String = lines[n % 6].third,
        createdAt: Long = at(-30),
        missedInRecall: Boolean = false,
        source: FactSourceKind = FactSourceKind.CARD,
        language: String = "fr",
    ): Fact =
        Fact(
            id = factId(n), documentId = document, documentTitle = "Document $document", language = language,
            passage = Passage(10 + n, 0, sentence.length), sentence = sentence, section = 1,
            question = question, answer = answer, cardId = 100L + n, questionId = 200L + n,
            source = source, origin = AiEngineKind.RULES, missedInRecall = missedInRecall, createdAt = createdAt,
        )

    /** Fact [n] with no old card. */
    fun fresh(n: Int): FactSnapshot = FactSnapshot(fact(n))

    /** Fact [n] with an old card: at [step] of the ladder, last reviewed at [lastReviewedAt], due at [dueAt]. */
    fun old(n: Int, step: Int, lastReviewedAt: Long?, dueAt: Long, reviews: Int = if (lastReviewedAt == null) 0 else step + 1): FactSnapshot =
        FactSnapshot(fact(n), LegacyCard(step, reviews, lastReviewedAt, dueAt))

    /** A card item of fact [n], built by hand (not by the factory): two words at least are asked. */
    fun item(n: Int, freshness: Freshness = Freshness.DUE, kind: ItemKind = ItemKind.CARD, longAnswer: Boolean = false, fact: Fact = fact(n)): FeedItem =
        FeedItem(
            key = "${fact.id.value}:${kind.name}:0", fact = fact, kind = kind, freshness = freshness,
            prompt = fact.question.orEmpty(), expected = fact.answer.orEmpty(), minWords = 2, longAnswer = longAnswer,
        )

    fun attempt(
        text: String,
        confidence: Confidence? = Confidence.SURE,
        mode: AnswerMode = AnswerMode.TYPED,
        declined: Boolean = false,
        hintUsed: Boolean = false,
        pasted: Boolean = false,
        sourceVisible: Boolean = false,
        selfGrade: Verdict? = null,
    ): FeedAttempt = FeedAttempt(text, mode, confidence, declined, hintUsed, pasted, sourceVisible, 0, selfGrade)

    /**
     * An event of fact [n] at [at]: by default a card answered right, judged by the rules, typed, sure. [day] follows [at] in
     * UTC with the day starting at 04:00. [id] 0 leaves the order to [at]. [gapDays] is what the service measured at the time
     * (null: a first exposure); [coverage] follows the verdict unless given (right 1, partly right 0.5, else 0).
     */
    fun event(
        n: Int,
        at: Long,
        verdict: Verdict = Verdict.RIGHT,
        kind: ItemKind = ItemKind.CARD,
        evidence: EvidenceClass = EvidenceClass.RULES,
        confidence: Confidence? = Confidence.SURE,
        freshness: Freshness = Freshness.DUE,
        hintUsed: Boolean = false,
        contested: Boolean = false,
        points: Int = 0,
        anchorPoints: Int = 0,
        gapDays: Float? = null,
        id: Long = 0,
        textHash: Long = 0,
        document: String = if (n % 6 >= 4) "doc-b" else "doc-a",
        day: Long = dayOf(at),
        runId: Long = 1,
        coverage: Float = if (verdict == Verdict.RIGHT) 1f else if (verdict == Verdict.PARTIAL) 0.5f else 0f,
        itemKey: String = "fact-$n:${kind.name}:0",
    ): FeedEvent =
        FeedEvent(
            id = id, at = at, day = day, documentId = document, factId = factId(n), itemKey = itemKey,
            kind = kind, variant = 0, freshness = freshness, verdict = verdict, evidence = evidence, engine = AiEngineKind.RULES,
            confidence = confidence, mode = AnswerMode.TYPED, words = 4, hintUsed = hintUsed, contested = contested,
            points = points, anchorPoints = anchorPoints, gapDays = gapDays, runId = runId, durationMs = 4_000,
            textHash = textHash, coverage = coverage,
        )
}
