package io.github.benidrissa.lectio.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.PronunciationEntry
import io.github.benidrissa.lectio.model.QuestionKind
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.RecallIdea
import io.github.benidrissa.lectio.model.RecallResult
import io.github.benidrissa.lectio.model.ReviewGrade
import io.github.benidrissa.lectio.model.ReviewScheduler
import io.github.benidrissa.lectio.model.SessionRating
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SessionRepositoryTest : DataTestBase() {
    private val plan = ReadingPlan(prequestions = true, reading = ReadingMode.SKIM_THEN_TARGETED, recall = true, spacedReviews = true, listen = true, focus = PlanFocus.KEY_SECTIONS)

    @Test
    fun aSessionGoesThroughItsWholeLifeCycle() = runBlocking {
        val doc = addDocument()
        clock.now = 1_000_000L
        val started = data.sessions.start(doc.id, DocType.SCIENTIFIC_ARTICLE, Goal.RETAIN, 30, plan, "article-retain")

        assertTrue(started.id > 0)
        assertEquals(doc.id, started.documentId)
        assertEquals(plan, started.plan)
        assertEquals(Goal.RETAIN, started.goal)
        assertEquals(30, started.minutes)
        assertEquals("article-retain", started.ruleId)
        assertEquals(1_000_000L, started.startedAt)
        assertNull(started.endedAt)
        assertEquals(started, data.sessions.get(started.id))
        assertEquals(started, data.sessions.unfinished(doc.id))

        data.sessions.addActiveSeconds(started.id, 90)
        data.sessions.addActiveSeconds(started.id, 30)
        data.sessions.addActiveSeconds(started.id, -50)
        data.sessions.setQuiz(started.id, 2, 3)
        data.sessions.setRecall(started.id, 4, 6)
        data.sessions.rate(started.id, SessionRating.USEFUL)
        clock.now = 1_600_000L
        data.sessions.finish(started.id)
        clock.now = 9_999_999L
        data.sessions.finish(started.id) // a second finish does not move the end

        val done = data.sessions.get(started.id)!!
        assertEquals(120, done.activeSeconds)
        assertEquals(2, done.quizCorrect)
        assertEquals(3, done.quizTotal)
        assertEquals(4, done.recallFound)
        assertEquals(6, done.recallTotal)
        assertEquals(SessionRating.USEFUL, done.rating)
        assertEquals(1_600_000L, done.endedAt)
        assertNull(data.sessions.unfinished(doc.id))
        assertEquals(listOf(done), data.sessions.history())
        assertEquals(listOf(done), data.sessions.observeAll().first())
        assertNull(data.sessions.get(424242))
    }

    @Test
    fun startingClosesTheEarlierUnfinishedSessionOfTheSameDocumentOnly() = runBlocking {
        val doc = addDocument("A")
        val other = addDocument("B")
        clock.now = 10_000L
        val first = data.sessions.start(doc.id, DocType.TEXTBOOK, Goal.UNDERSTAND, 15, ReadingPlan(), null)
        val otherSession = data.sessions.start(other.id, DocType.TEXTBOOK, Goal.UNDERSTAND, 15, ReadingPlan(), null)
        data.sessions.addActiveSeconds(first.id, 20)

        clock.now = 5_000_000L
        val second = data.sessions.start(doc.id, DocType.TEXTBOOK, Goal.TRIAGE, 5, ReadingPlan(), null)

        // The abandoned session ended when its last activity did, not when the next one began.
        assertEquals(10_000L + 20_000L, data.sessions.get(first.id)!!.endedAt)
        assertNull(data.sessions.get(otherSession.id)!!.endedAt)
        assertEquals(second, data.sessions.unfinished(doc.id))
        assertEquals(listOf(second.id, otherSession.id, first.id), data.sessions.history().map { it.id })
        assertEquals(2, data.sessions.observeAll().first().count { it.documentId == doc.id })
    }

    @Test
    fun startingForAnUnknownDocumentFailsClearly() = runBlocking {
        try {
            data.sessions.start("absent", DocType.TEXTBOOK, Goal.TRIAGE, 5, ReadingPlan(), null)
            fail("Expected NoSuchElementException")
        } catch (expected: NoSuchElementException) {
            // contract: no session without a document
        }
        assertEquals(emptyList<Any>(), data.sessions.history())
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class QuestionAndRecallStoreTest : DataTestBase() {
    @Test
    fun questionsAreStoredWithIdsAndRoundTrip() = runBlocking {
        val doc = addDocument()
        clock.now = 777L
        val stored =
            data.questionStore.insert(
                listOf(
                    question(doc.id, "Première ?", block = 2).copy(id = 99, kind = QuestionKind.COMPARISON, origin = AiEngineKind.LOCAL_MODEL),
                    question(doc.id, "Seconde ?", block = 5),
                ),
            )

        assertEquals(2, stored.size)
        assertTrue(stored.all { it.id > 0 && it.createdAt == 777L })
        assertTrue("incoming ids are ignored", stored[0].id != 99L)
        assertEquals(stored, data.questionStore.list(doc.id))
        assertEquals(stored, data.questionStore.observe(doc.id).first())
        assertEquals(stored[1], data.questionStore.get(stored[1].id))
        assertEquals(Passage(2, 0, 25), stored[0].passage)
        assertEquals(QuestionKind.COMPARISON, stored[0].kind)
        assertEquals(AiEngineKind.LOCAL_MODEL, stored[0].origin)
        assertNull(data.questionStore.get(12345))
        assertEquals(emptyList<Any>(), data.questionStore.insert(emptyList()))
    }

    @Test
    fun theGuessAndTheJudgementAreUpdatedAndDeletedWithTheDocumentOrOnDemand() = runBlocking {
        val doc = addDocument()
        val q = data.questionStore.insert(listOf(question(doc.id))).single()

        data.questionStore.update(q.copy(guess = "peut-être ceci", guessMode = AnswerMode.DICTATED, guessedAt = 55L, revealed = true, guessWasRight = false))

        val updated = data.questionStore.get(q.id)!!
        assertEquals("peut-être ceci", updated.guess)
        assertEquals(AnswerMode.DICTATED, updated.guessMode)
        assertEquals(55L, updated.guessedAt)
        assertTrue(updated.revealed)
        assertEquals(false, updated.guessWasRight)
        assertEquals(q.createdAt, updated.createdAt)

        data.questionStore.deleteForDocument(doc.id)
        assertEquals(emptyList<Any>(), data.questionStore.list(doc.id))
    }

    @Test
    fun questionsOfADeletedDocumentAreNotStored() = runBlocking {
        val doc = addDocument()
        data.documents.delete(doc.id)
        assertEquals(emptyList<Any>(), data.questionStore.insert(listOf(question(doc.id))))
    }

    @Test
    fun flaggingAQuestionRemovesItsCard() = runBlocking {
        val doc = addDocument()
        val questions = data.questionStore.insert(listOf(question(doc.id, "A ?"), question(doc.id, "B ?", block = 3)))
        assertEquals(2, data.reviews.createForDocument(doc.id, clock.now))

        data.questionStore.update(questions[0].copy(flagged = true))

        val cards = data.reviews.observeAll().first()
        assertEquals(listOf("B ?"), cards.map { it.question })
        assertEquals(1, data.progress.observe().first().cardsTotal)
    }

    @Test
    fun recallsAreStoredNewestFirstWithTheirIdeas() = runBlocking {
        val doc = addDocument()
        val session = data.sessions.start(doc.id, DocType.REPORT, Goal.UNDERSTAND, 15, ReadingPlan(recall = true), null)
        val ideas = listOf(RecallIdea("Le survol couvre tout le texte", Passage(3, 0, 40), true), RecallIdea("Les détails sont perdus", Passage(4, 5, 30), false))
        clock.now = 100L
        val first = data.recallStore.insert(RecallResult(documentId = doc.id, sessionId = session.id, text = "Je me souviens du survol", mode = AnswerMode.TYPED, ideas = ideas, engine = AiEngineKind.RULES))
        clock.now = 200L
        val second = data.recallStore.insert(RecallResult(documentId = doc.id, text = "Autre rappel", mode = AnswerMode.MENTAL, ideas = emptyList(), engine = AiEngineKind.LOCAL_MODEL, createdAt = 150L))

        assertTrue(first.id > 0 && second.id > first.id)
        assertEquals(100L, first.createdAt)
        assertEquals(150L, second.createdAt)
        assertEquals(listOf(second, first), data.recallStore.observe(doc.id).first())
        assertEquals(second, data.recallStore.latest(doc.id))
        val stored = data.recallStore.observe(doc.id).first().last()
        assertEquals(ideas, stored.ideas)
        assertEquals(session.id, stored.sessionId)
        assertEquals(AnswerMode.TYPED, stored.mode)
        assertNull(data.recallStore.latest("absent"))
    }

    @Test
    fun aRecallForAnUnknownDocumentFails() = runBlocking {
        try {
            data.recallStore.insert(RecallResult(documentId = "absent", text = "x", mode = AnswerMode.TYPED, ideas = emptyList(), engine = AiEngineKind.RULES))
            fail("Expected NoSuchElementException")
        } catch (expected: NoSuchElementException) {
            // contract
        }
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReviewRepositoryTest : DataTestBase() {
    @Test
    fun cardsAreMadeForVerifiedUnflaggedQuestionsWithoutACardYet() = runBlocking {
        val doc = addDocument("Le survol")
        val questions =
            data.questionStore.insert(
                listOf(question(doc.id, "Une ?", block = 1), question(doc.id, "Deux ?", block = 2), question(doc.id, "Signalée ?", block = 3, flagged = true)),
            )
        val now = 2_000_000L

        assertEquals(2, data.reviews.createForDocument(doc.id, now))
        assertEquals("a second call has nothing to add", 0, data.reviews.createForDocument(doc.id, now))
        assertEquals(0, data.reviews.createForDocument("absent", now))

        val cards = data.reviews.observeAll().first()
        assertEquals(listOf("Une ?", "Deux ?"), cards.map { it.question })
        val card = cards.first()
        assertEquals(questions[0].id, card.questionId)
        assertEquals(doc.id, card.documentId)
        assertEquals("Le survol", card.documentTitle)
        assertEquals(questions[0].answer, card.answer)
        assertEquals(questions[0].quote, card.quote)
        assertEquals(questions[0].passage, card.passage)
        assertEquals(ReviewScheduler.firstDue(now), card.dueAt)
        assertEquals(0, card.step)
        assertEquals(0, card.reviews)
        assertNull(card.lastReviewedAt)

        // A question added later gets its card at the next call.
        data.questionStore.insert(listOf(question(doc.id, "Trois ?", block = 4)))
        assertEquals(1, data.reviews.createForDocument(doc.id, now + 10))
        assertEquals(3, data.reviews.observeAll().first().size)
    }

    @Test
    fun dueCardsComeOldestFirstAndFlaggedOnesNeverAppear() = runBlocking {
        val doc = addDocument()
        val questions = data.questionStore.insert((1..4).map { question(doc.id, "Q$it ?", block = it) })
        // Three different days: cards made at different times.
        data.reviews.createForDocument(doc.id, 3 * DAY) // all four, due at 4 * DAY
        val cards = data.reviews.observeAll().first()
        // Move them apart through real reviews: Q2 reviewed GOOD at day 10 (due day 17), Q3 FORGOT at day 4 (due day 5).
        data.reviews.review(cards.first { it.question == "Q2 ?" }.id, ReviewGrade.GOOD, 10 * DAY)
        data.reviews.review(cards.first { it.question == "Q3 ?" }.id, ReviewGrade.FORGOT, 4 * DAY)

        assertEquals(listOf("Q1 ?", "Q4 ?", "Q3 ?", "Q2 ?"), data.reviews.due(100 * DAY).map { it.question })
        assertEquals(listOf("Q1 ?", "Q4 ?"), data.reviews.due(4 * DAY).map { it.question })
        assertEquals(2, data.reviews.dueCount(4 * DAY))
        assertEquals(0, data.reviews.dueCount(DAY))
        assertEquals(4 * DAY, data.reviews.nextDueAt())

        // The question is flagged behind the store's back (as a bug elsewhere might): its card still never shows.
        data.database.questions().update(data.database.questions().get(questions[0].id)!!.copy(flagged = true))
        assertEquals(listOf("Q4 ?", "Q3 ?", "Q2 ?"), data.reviews.due(100 * DAY).map { it.question })
        assertEquals(3, data.reviews.dueCount(100 * DAY))
        assertEquals(3, data.reviews.observeAll().first().size)
    }

    @Test
    fun reviewingAppliesTheSchedulerAndWritesTheLog() = runBlocking {
        val doc = addDocument()
        data.questionStore.insert(listOf(question(doc.id)))
        data.reviews.createForDocument(doc.id, 0)
        val card = data.reviews.observeAll().first().single()

        data.reviews.review(card.id, ReviewGrade.GOOD, DAY)
        var now = data.reviews.observeAll().first().single()
        assertEquals(ReviewScheduler.next(card, ReviewGrade.GOOD, DAY), now)
        assertEquals(1, now.step)
        assertEquals(DAY + 7 * DAY, now.dueAt)
        assertEquals(1, now.reviews)
        assertEquals(DAY, now.lastReviewedAt)

        data.reviews.review(card.id, ReviewGrade.EASY, 8 * DAY)
        now = data.reviews.observeAll().first().single()
        assertEquals(3, now.step)
        assertEquals(8 * DAY + 75 * DAY, now.dueAt)

        data.reviews.review(card.id, ReviewGrade.FORGOT, 90 * DAY)
        now = data.reviews.observeAll().first().single()
        assertEquals(0, now.step)
        assertEquals(1, now.lapses)
        assertEquals(3, now.reviews)
        assertEquals(91 * DAY, now.dueAt)

        val summary = data.progress.observe().first()
        assertEquals(3, summary.reviewsDone)
        assertEquals(2, summary.reviewsRemembered)
    }

    @Test
    fun reviewingARemovedCardDoesNothingAndRemovalKeepsTheHistory() = runBlocking {
        val doc = addDocument()
        data.questionStore.insert(listOf(question(doc.id), question(doc.id, "Autre ?", block = 2)))
        data.reviews.createForDocument(doc.id, 0)
        val cards = data.reviews.observeAll().first()
        data.reviews.review(cards[0].id, ReviewGrade.GOOD, DAY)

        data.reviews.remove(cards[0].id)
        data.reviews.review(cards[0].id, ReviewGrade.GOOD, 2 * DAY)

        assertEquals(listOf(cards[1].id), data.reviews.observeAll().first().map { it.id })
        assertEquals("the log line of the removed card stays", 1, data.progress.observe().first().reviewsDone)
        assertNotNull(data.reviews.nextDueAt())
        data.reviews.remove(cards[1].id)
        assertNull(data.reviews.nextDueAt())
        assertEquals(0, data.reviews.dueCount(1000 * DAY))
        assertFalse(data.reviews.due(1000 * DAY).isNotEmpty())
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PronunciationRepositoryTest : DataTestBase() {
    @Test
    fun entriesAreAddedReplacedSortedAndDeleted() = runBlocking {
        data.pronunciation.save(PronunciationEntry(written = "IRM", spoken = "i-r-m"))
        data.pronunciation.save(PronunciationEntry(written = "dunlosky", spoken = "Dun-los-ki", language = "fr"))
        data.pronunciation.save(PronunciationEntry(written = "Anova", spoken = "a-nova", language = " "))

        val all = data.pronunciation.all()
        assertEquals(listOf("Anova", "dunlosky", "IRM"), all.map { it.written })
        assertTrue(all.all { it.id > 0 })
        assertNull(all[0].language)
        assertEquals("fr", all[1].language)
        assertEquals(all, data.pronunciation.observe().first())

        val irm = all.first { it.written == "IRM" }
        data.pronunciation.save(irm.copy(spoken = "i-èr-èm"))
        assertEquals(3, data.pronunciation.all().size)
        assertEquals("i-èr-èm", data.pronunciation.all().first { it.id == irm.id }.spoken)

        data.pronunciation.save(PronunciationEntry(written = "   ", spoken = "rien"))
        assertEquals(3, data.pronunciation.all().size)

        data.pronunciation.delete(irm.id)
        data.pronunciation.delete(987654)
        assertEquals(listOf("Anova", "dunlosky"), data.pronunciation.all().map { it.written })
    }
}
