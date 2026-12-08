package io.github.benidrissa.lectio.feed.service

import io.github.benidrissa.lectio.feed.FeedPlanner
import io.github.benidrissa.lectio.feed.Thresholds
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FactSourceKind
import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.RecallIdea
import io.github.benidrissa.lectio.model.RecallResult
import io.github.benidrissa.lectio.model.ReviewCard
import io.github.benidrissa.lectio.testing.FakeDocuments
import io.github.benidrissa.lectio.testing.FakeQuestions
import io.github.benidrissa.lectio.testing.FakeRecall
import io.github.benidrissa.lectio.testing.FakeReviews
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class FeedSourcesImplTest {
    private val documents = FakeDocuments(listOf(Samples.article(), Samples.novel()))
    private val reviews = FakeReviews()
    private val questions = FakeQuestions()
    private val recall = FakeRecall()
    private var failingQuestionsFor: String? = null

    private val sources =
        FeedSourcesImpl(
            documents = documents,
            reviews = reviews,
            questionsOf = { id -> if (id == failingQuestionsFor) error("unreadable") else questions.observe(id).first() },
            recallsOf = { id -> recall.observe(id).first() },
        )

    private val sample: List<Question> = Samples.questions()

    private fun cardOf(question: Question, dueAt: Long = 1_000, documentId: String = question.documentId, title: String = "Survol") =
        ReviewCard(
            id = question.id, questionId = question.id, documentId = documentId, documentTitle = title, question = question.text,
            answer = question.answer, quote = question.quote, passage = question.passage, dueAt = dueAt, step = 1, reviews = 2,
            lastReviewedAt = 500,
        )

    private fun idea(text: String, block: Int, found: Boolean, start: Int = 0, end: Int = text.length) = RecallIdea(text, Passage(block, start, end), found)

    private fun recallOf(id: Long, createdAt: Long, vararg ideas: RecallIdea, documentId: String = Samples.ARTICLE_ID) =
        RecallResult(id, documentId, null, "", AnswerMode.TYPED, ideas.toList(), AiEngineKind.RULES, createdAt)

    @Test
    fun aReviewCardIsOneFactWithItsOldHistory() = runTest {
        reviews.all.value = listOf(cardOf(sample[0], dueAt = 1_000))

        val snapshot = sources.snapshots(0).single()

        assertEquals(FactSourceKind.CARD, snapshot.fact.source)
        assertEquals(sample[0].text, snapshot.fact.question)
        assertEquals(sample[0].answer, snapshot.fact.answer)
        assertEquals(sample[0].quote, snapshot.fact.sentence)
        assertEquals(1L, snapshot.fact.cardId)
        assertEquals(sample[0].passage, snapshot.fact.passage)
        assertEquals(Samples.article().title, snapshot.fact.documentTitle)
        assertEquals("fr", snapshot.fact.language)
        val legacy = snapshot.legacy
        assertNotNull(legacy)
        assertEquals(1, legacy!!.step)
        assertEquals(2, legacy.reviews)
        assertEquals(500L, legacy.lastReviewedAt)
        assertEquals(1_000L, legacy.dueAt)
    }

    @Test
    fun aQuestionWithoutCardIsAFactWithNoHistory() = runTest {
        questions.all.value = listOf(sample[1])

        val snapshot = sources.snapshots(0).single()

        assertEquals(FactSourceKind.QUESTION, snapshot.fact.source)
        assertEquals(sample[1].text, snapshot.fact.question)
        assertEquals(sample[1].id, snapshot.fact.questionId)
        assertNull(snapshot.fact.cardId)
        assertNull(snapshot.legacy)
    }

    @Test
    fun aQuestionThatHasACardIsNotCountedTwice() = runTest {
        questions.all.value = sample
        reviews.all.value = listOf(cardOf(sample[0]))

        val facts = sources.snapshots(0).map { it.fact }

        assertEquals(3, facts.size)
        assertEquals(1, facts.count { it.source == FactSourceKind.CARD })
        assertEquals(2, facts.count { it.source == FactSourceKind.QUESTION })
    }

    @Test
    fun aFlaggedQuestionIsLeftOut() = runTest {
        questions.all.value = listOf(sample[0], sample[1].copy(flagged = true))

        val facts = sources.snapshots(0).map { it.fact }

        assertEquals(listOf(sample[0].id), facts.map { it.questionId })
    }

    @Test
    fun aRecallIdeaIsAFactAndMissedIdeasAreMarked() = runTest {
        recall.all.value = listOf(recallOf(1, 10, idea("Le survol aide à retenir.", block = 0, found = false), idea("Les détails se perdent.", block = 1, found = true)))

        val facts = sources.snapshots(0).map { it.fact }

        assertEquals(2, facts.size)
        assertTrue(facts.all { it.source == FactSourceKind.RECALL_IDEA && it.cardId == null })
        assertTrue(facts.single { it.sentence == "Le survol aide à retenir." }.missedInRecall)
        assertFalse(facts.single { it.sentence == "Les détails se perdent." }.missedInRecall)
    }

    @Test
    fun whenSeveralResultsHoldThePassageTheLatestCounts() = runTest {
        recall.all.value =
            listOf(
                recallOf(1, 10, idea("Le survol aide à retenir.", block = 0, found = false)),
                recallOf(2, 20, idea("Le survol aide à retenir.", block = 0, found = true)),
            )

        val fact = sources.snapshots(0).single().fact

        assertFalse(fact.missedInRecall)
    }

    @Test
    fun overlappingPassagesOfOneBlockAreOneFactWithTheCardsQuestion() = runTest {
        val p = sample[0].passage
        reviews.all.value = listOf(cardOf(sample[0]))
        questions.all.value = listOf(sample[0])
        recall.all.value = listOf(recallOf(1, 10, idea("Un recoupement.", block = p.block, found = false, start = p.start + 3, end = p.end + 5)))

        val snapshot = sources.snapshots(0).single()

        assertEquals(FactSourceKind.CARD, snapshot.fact.source)
        assertEquals(sample[0].text, snapshot.fact.question)
        assertEquals(1L, snapshot.fact.cardId)
        assertEquals(p.start, snapshot.fact.passage.start)
        assertEquals(p.end + 5, snapshot.fact.passage.end)
        assertNotNull(snapshot.legacy)
        assertEquals(FeedSupply(cards = 1), sources.supply(0))
    }

    @Test
    fun aQuestionAndARecallIdeaOnTheSameSentenceTakeTheQuestionsForm() = runTest {
        val p = sample[1].passage
        questions.all.value = listOf(sample[1])
        recall.all.value = listOf(recallOf(1, 10, idea("Même phrase.", block = p.block, found = true, start = p.start, end = p.end)))

        val fact = sources.snapshots(0).single().fact

        assertEquals(FactSourceKind.QUESTION, fact.source)
        assertEquals(sample[1].answer, fact.answer)
        assertNull(fact.cardId)
    }

    @Test
    fun aCardWhoseDocumentIsGoneKeepsItsTitleAndIsFrench() = runTest {
        reviews.all.value = listOf(cardOf(sample[0], documentId = "doc-disparu", title = "Un titre conservé"))

        val fact = sources.snapshots(0).single().fact

        assertEquals("doc-disparu", fact.documentId)
        assertEquals("Un titre conservé", fact.documentTitle)
        assertEquals("fr", fact.language)
    }

    @Test
    fun manyCardsNeverPushOutTheQuestionsWithoutACardAndTheCountsSeeAll() = runTest {
        val cards = Thresholds.FACTS_MAX + 20
        val now = 10_000L
        // 250 cards are due, the others are resting: the planner has room for the new questions after the due cards.
        reviews.all.value =
            List(cards) { i ->
                cardOf(sample[0].copy(id = i + 1L, passage = Passage(block = i, start = 0, end = 10)), dueAt = if (i < 250) i + 1L else now + 1_000 + i)
            }
        val fresh = List(12) { i -> sample[1].copy(id = 1_000L + i, passage = Passage(block = 1_000 + i, start = 0, end = 10), flagged = false, createdAt = 50L + i) }
        questions.all.value = fresh

        val snapshots = sources.snapshots(now)

        assertEquals(cards + 12, snapshots.size)
        assertEquals(12, snapshots.count { it.fact.source == FactSourceKind.QUESTION })
        assertEquals(FeedSupply(cards = cards, questions = 12), sources.supply(now))
        val plan = FeedPlanner.plan(snapshots, emptyMap(), emptyList(), EngagementPrefs(), now, seed = 1, size = 300, zone = ZoneOffset.UTC)
        assertEquals(12, plan.items.count { it.fact.source == FactSourceKind.QUESTION })
    }

    @Test
    fun cardsComeBeforeTheOthersAndTheNewestOthersComeFirst() = runTest {
        reviews.all.value = listOf(cardOf(sample[2].copy(passage = Passage(30, 0, 10)), dueAt = 9_000))
        questions.all.value = listOf(sample[0].copy(createdAt = 100), sample[1].copy(createdAt = 300))

        val order = sources.snapshots(0).map { it.fact.source to it.fact.createdAt }

        assertEquals(FactSourceKind.CARD, order[0].first)
        assertEquals(listOf(300L, 100L), order.drop(1).map { it.second })
    }

    @Test
    fun theSupplyCountsEverySource() = runTest {
        reviews.all.value = listOf(cardOf(sample[0]))
        questions.all.value = listOf(sample[1])
        recall.all.value = listOf(recallOf(1, 10, idea("Une idée seule.", block = 40, found = false)))

        assertEquals(FeedSupply(cards = 1, questions = 1, recallIdeas = 1), sources.supply(0))
        assertEquals(3, sources.supply(0).total)
    }

    @Test
    fun aDocumentThatCannotBeReadDoesNotEmptyTheFeed() = runTest {
        questions.all.value = listOf(sample[0], sample[1].copy(documentId = Samples.NOVEL_ID, id = 20))
        failingQuestionsFor = Samples.NOVEL_ID

        val facts = sources.snapshots(0).map { it.fact }

        assertEquals(listOf(Samples.ARTICLE_ID), facts.map { it.documentId })
        assertEquals(FeedSupply(questions = 1), sources.supply(0))
    }

    @Test
    fun noDocumentAndNoCardGivesAnEmptyFeed() = runTest {
        documents.all.value = emptyList()

        assertTrue(sources.snapshots(0).isEmpty())
        assertEquals(FeedSupply(), sources.supply(0))
    }
}
