package io.github.benidrissa.lectio.feed.service

import io.github.benidrissa.lectio.feed.FactIndex
import io.github.benidrissa.lectio.feed.Thresholds
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.Fact
import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.FactSourceKind
import io.github.benidrissa.lectio.model.FeedSources
import io.github.benidrissa.lectio.model.LegacyCard
import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.RecallResult
import io.github.benidrissa.lectio.model.ReviewCard
import io.github.benidrissa.lectio.model.ReviewRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/**
 * Builds the facts of the feed from the stores that already exist. Reads only, never writes.
 *
 * One fact per verified sentence: a review card, a question that has no card and is not flagged, or an idea of a recall. Passages of
 * one block that overlap are one fact; it keeps the card's question, answer and ids when there is a card, else the question's.
 * A read that fails loses what it would have given, never more: the other documents and sources still count.
 */
class FeedSourcesImpl(
    private val documents: DocumentRepository,
    private val reviews: ReviewRepository,
    private val questionsOf: suspend (documentId: String) -> List<Question>,
    private val recallsOf: suspend (documentId: String) -> List<RecallResult>,
) : FeedSources, FeedSupplySource {
    /**
     * Every fact, the most urgent first: cards by due date, then the others, newest first. There is no cap here: the planner cuts
     * by class itself (due, new, early, up to [Thresholds.FACTS_MAX] looked at), and a cap by order of this list would starve the
     * questions without a card behind hundreds of cards, and hide facts from the board. The cost is one read of the stores and
     * one pass over their rows, as in [supply]; it grows with the library, not with the run.
     */
    override suspend fun snapshots(now: Long): List<FactSnapshot> {
        val (cards, others) = gather().partition { it.legacy != null }
        val urgent = cards.sortedWith(compareBy<FactSnapshot> { it.legacy?.dueAt }.thenBy { it.fact.id.value })
        val newest = others.sortedWith(compareByDescending<FactSnapshot> { it.fact.createdAt }.thenBy { it.fact.id.value })
        return urgent + newest
    }

    /** All the facts by source. */
    override suspend fun supply(now: Long): FeedSupply {
        val facts = gather().map { it.fact }
        return FeedSupply(
            cards = facts.count { it.source == FactSourceKind.CARD },
            questions = facts.count { it.source == FactSourceKind.QUESTION },
            recallIdeas = facts.count { it.source == FactSourceKind.RECALL_IDEA },
        )
    }

    private suspend fun gather(): List<FactSnapshot> {
        val infos = safely(emptyList()) { documents.observeAll().first() }
        val cards = safely(emptyList()) { reviews.observeAll().first() }
        val known = infos.associateBy { it.id }
        val result = ArrayList<FactSnapshot>()
        for (info in infos) {
            result += factsOf(info.id, info, cards.filter { it.documentId == info.id })
        }
        // A card whose document is gone keeps its own title and is taken as French; nothing else is read for it.
        for ((documentId, orphans) in cards.filter { it.documentId !in known }.groupBy { it.documentId }) {
            result += factsOf(documentId, null, orphans, readSources = false)
        }
        return result
    }

    private suspend fun factsOf(documentId: String, info: DocumentInfo?, cards: List<ReviewCard>, readSources: Boolean = true): List<FactSnapshot> {
        val questions = if (readSources) safely(emptyList()) { questionsOf(documentId) } else emptyList()
        val recalls = if (readSources) safely(emptyList()) { recallsOf(documentId) } else emptyList()
        val cardQuestionIds = cards.map { it.questionId }.toSet()
        val loose = questions.filter { !it.flagged && it.id !in cardQuestionIds }
        val questionsById = questions.associateBy { it.id }

        val members = ArrayList<Member>()
        cards.forEach { members += Member.OfCard(it, questionsById[it.questionId]) }
        loose.forEach { members += Member.OfQuestion(it) }
        // The latest result holding a passage counts: its idea, found or missed, replaces the older ones.
        recalls.sortedWith(compareBy<RecallResult> { it.createdAt }.thenBy { it.id })
            .flatMap { result -> result.ideas.map { idea -> Member.OfIdea(idea.text, idea.passage, !idea.found, result.createdAt) } }
            .associateBy { it.passage }
            .values
            .forEach { members += it }
        if (members.isEmpty()) return emptyList()

        val merged = FactIndex.merge(members.map { it.passage })
        return members
            .groupBy { member -> merged.firstOrNull { it.contains(member.passage) } ?: member.passage }
            .map { (passage, group) -> snapshotOf(documentId, info, passage, group) }
    }

    private fun snapshotOf(documentId: String, info: DocumentInfo?, passage: Passage, group: List<Member>): FactSnapshot {
        val card = group.filterIsInstance<Member.OfCard>().minByOrNull { it.card.dueAt }
        val question = group.filterIsInstance<Member.OfQuestion>().minByOrNull { it.question.id }
        val ideas = group.filterIsInstance<Member.OfIdea>()
        val latestIdea = ideas.maxByOrNull { it.createdAt }
        val source = if (card != null) FactSourceKind.CARD else if (question != null) FactSourceKind.QUESTION else FactSourceKind.RECALL_IDEA
        val linked = card?.question ?: question?.question
        val sentence =
            listOfNotNull(card?.card?.quote, question?.question?.quote, latestIdea?.text)
                .firstOrNull { it.isNotBlank() }
                .orEmpty()
        val fact =
            Fact(
                id = FactIndex.id(documentId, passage),
                documentId = documentId,
                documentTitle = info?.title ?: card?.card?.documentTitle.orEmpty(),
                language = info?.language ?: FRENCH,
                passage = passage,
                sentence = sentence,
                section = linked?.section ?: 0,
                question = card?.card?.question ?: question?.question?.text,
                answer = card?.card?.answer ?: question?.question?.answer,
                cardId = card?.card?.id,
                questionId = card?.card?.questionId ?: question?.question?.id,
                source = source,
                origin = linked?.origin ?: AiEngineKind.RULES,
                missedInRecall = latestIdea?.missed ?: false,
                createdAt = linked?.createdAt ?: latestIdea?.createdAt ?: 0L,
            )
        val legacy = card?.card?.let { LegacyCard(step = it.step, reviews = it.reviews, lastReviewedAt = it.lastReviewedAt, dueAt = it.dueAt) }
        return FactSnapshot(fact, legacy)
    }

    /** What one store gives to a fact. */
    private sealed interface Member {
        val passage: Passage

        class OfCard(val card: ReviewCard, val question: Question?) : Member {
            override val passage: Passage get() = card.passage
        }

        class OfQuestion(val question: Question) : Member {
            override val passage: Passage get() = question.passage
        }

        class OfIdea(val text: String, override val passage: Passage, val missed: Boolean, val createdAt: Long) : Member
    }

    private fun Passage.contains(other: Passage): Boolean = block == other.block && start <= other.start && other.end <= end

    private suspend inline fun <T> safely(fallback: T, read: () -> T): T =
        try {
            read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fallback
        }

    private companion object {
        const val FRENCH = "fr"
    }
}
