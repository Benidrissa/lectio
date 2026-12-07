package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.ReviewCard
import io.github.benidrissa.lectio.model.ReviewScheduler
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guesses, answers and flags: what happens to a stored question once the person works with it. */
class QuestionServiceTest {
    private fun generated(): Env = Env().also { it.generate(max = 12) }

    private fun card(question: io.github.benidrissa.lectio.model.Question, id: Long) =
        ReviewCard(
            id = id,
            questionId = question.id,
            documentId = question.documentId,
            documentTitle = "Titre",
            question = question.text,
            answer = question.answer,
            quote = question.quote,
            passage = question.passage,
            dueAt = ReviewScheduler.firstDue(0),
        )

    @Test
    fun `a typed guess is stored with its mode and the time`() {
        val env = generated()
        val question = env.stored().first()
        env.now = 12_345L
        runBlocking { env.questions.saveGuess(question.id, "  Le sommeil consolide les souvenirs  ", AnswerMode.TYPED) }
        val saved = env.stored().first { it.id == question.id }
        assertEquals("Le sommeil consolide les souvenirs", saved.guess)
        assertEquals(AnswerMode.TYPED, saved.guessMode)
        assertEquals(12_345L, saved.guessedAt)
        assertFalse(saved.revealed)
        assertEquals(question.text, saved.text)
    }

    @Test
    fun `a dictated guess keeps its mode`() {
        val env = generated()
        val question = env.stored()[1]
        runBlocking { env.questions.saveGuess(question.id, "je dirais vingt minutes", AnswerMode.DICTATED) }
        val saved = env.stored().first { it.id == question.id }
        assertEquals(AnswerMode.DICTATED, saved.guessMode)
        assertEquals("je dirais vingt minutes", saved.guess)
    }

    @Test
    fun `thinking in one's head stores no text`() {
        val env = generated()
        val question = env.stored()[2]
        env.now = 777L
        runBlocking { env.questions.saveGuess(question.id, null, AnswerMode.MENTAL) }
        val saved = env.stored().first { it.id == question.id }
        assertNull(saved.guess)
        assertEquals(AnswerMode.MENTAL, saved.guessMode)
        assertEquals(777L, saved.guessedAt)
        // Whatever text is passed with the mental mode, none is kept.
        runBlocking { env.questions.saveGuess(question.id, "texte tapé par erreur", AnswerMode.MENTAL) }
        assertNull(env.stored().first { it.id == question.id }.guess)
    }

    @Test
    fun `a blank typed guess is not kept as an answer`() {
        val env = generated()
        val question = env.stored().first()
        runBlocking { env.questions.saveGuess(question.id, "   ", AnswerMode.TYPED) }
        assertNull(env.stored().first { it.id == question.id }.guess)
    }

    @Test
    fun `a guess can be corrected until the answers are shown`() {
        val env = generated()
        val question = env.stored().first()
        runBlocking {
            env.questions.saveGuess(question.id, "premier essai", AnswerMode.TYPED)
            env.questions.saveGuess(question.id, "second essai", AnswerMode.TYPED)
        }
        assertEquals("second essai", env.stored().first { it.id == question.id }.guess)
    }

    @Test
    fun `revealing marks every answer of the document as shown and touches no other document`() {
        val env = generated()
        runBlocking { env.questions.revealAll(env.id) }
        assertTrue(env.stored().isNotEmpty())
        assertTrue(env.stored().all { it.revealed })
        // Other documents are left alone.
        val other = Env().also { it.generate(max = 4) }
        runBlocking { other.questions.revealAll("autre") }
        assertTrue(other.stored().none { it.revealed })
    }

    @Test
    fun `the verdict on a guess is stored and can be changed`() {
        val env = generated()
        val question = env.stored().first()
        runBlocking { env.questions.judgeGuess(question.id, true) }
        assertEquals(true, env.stored().first { it.id == question.id }.guessWasRight)
        runBlocking { env.questions.judgeGuess(question.id, false) }
        assertEquals(false, env.stored().first { it.id == question.id }.guessWasRight)
    }

    @Test
    fun `flagging marks the question and removes its review card, and only its card`() {
        val env = generated()
        val flagged = env.stored()[0]
        val kept = env.stored()[1]
        env.reviews.cards.value = listOf(card(flagged, 10), card(kept, 11))
        runBlocking { env.questions.flag(flagged.id) }
        assertTrue(env.stored().first { it.id == flagged.id }.flagged)
        assertFalse(env.stored().first { it.id == kept.id }.flagged)
        assertEquals(listOf(10L), env.reviews.removed)
        assertEquals(listOf(11L), runBlocking { env.reviews.observeAll().first() }.map { it.id })
    }

    @Test
    fun `flagging a question without a card, twice, or an unknown one does no harm`() {
        val env = generated()
        val question = env.stored()[3]
        runBlocking {
            env.questions.flag(question.id)
            env.questions.flag(question.id)
            env.questions.flag(99_999L)
            env.questions.saveGuess(99_999L, "x", AnswerMode.TYPED)
            env.questions.judgeGuess(99_999L, true)
        }
        assertTrue(env.stored().first { it.id == question.id }.flagged)
        assertTrue(env.reviews.removed.isEmpty())
    }

    @Test
    fun `a flagged question stays out of the next generation`() {
        val env = generated()
        val before = env.stored().size
        runBlocking { env.questions.flag(env.stored().first().id) }
        env.generate(max = 12)
        assertEquals("nothing comes back to replace or duplicate it", before, env.stored().size)
    }

    @Test
    fun `observe follows the store`() {
        val env = generated()
        val seen = runBlocking { env.questions.observe(env.id).first() }
        assertEquals(env.stored(), seen)
        assertTrue(runBlocking { env.questions.observe("autre").first() }.isEmpty())
    }

    @Test
    fun `a question keeps its passage as given`() {
        val env = generated()
        val question = env.stored().first()
        assertEquals(Passage(question.passage.block, question.passage.start, question.passage.end), question.passage)
    }
}
