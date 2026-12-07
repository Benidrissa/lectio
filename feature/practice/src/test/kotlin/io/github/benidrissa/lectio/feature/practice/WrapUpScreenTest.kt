package io.github.benidrissa.lectio.feature.practice

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.SessionRating
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

internal val PreQuestionsPlan = ReadingPlan(prequestions = true, reading = ReadingMode.FULL, recall = true)
internal val SkimPlan = ReadingPlan(reading = ReadingMode.SKIM)

/** What the person did before reading: a typed guess, a guess made in their head, and one question left alone. */
internal fun FakeGraph.answeredBeforeReading() =
    storeQuestions { question ->
        when (question.id) {
            1L -> question.copy(guess = "Les détails", guessMode = AnswerMode.TYPED)
            3L -> question.copy(guessMode = AnswerMode.MENTAL)
            else -> question
        }
    }

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class WrapUpScreenTest {
    @get:Rule val compose = createComposeRule()

    private var finished = 0
    private var sources = 0
    private val passages = mutableListOf<Int>()
    private val questions = Samples.questions()

    private fun show(graph: LectioGraph, sessionId: Long?) {
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph) {
                LectioTheme(ThemeMode.LIGHT) {
                    WrapUpScreen(
                        documentId = ArticleId,
                        sessionId = sessionId,
                        onFinished = { finished++ },
                        onOpenPassage = { passages.add(it) },
                        onOpenSources = { sources++ },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun inCard(id: Long, matcher: androidx.compose.ui.test.SemanticsMatcher) =
        compose.onNode(matcher and hasAnyAncestor(hasTestTag(answerCardTag(id))))

    @Test
    fun `the session is said to be over`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        show(graph, graph.session(PreQuestionsPlan).id)

        compose.onNodeWithText("Session terminée.").assertIsDisplayed()
    }

    @Test
    fun `each question is shown with the guess and the right answer, and the passage`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        show(graph, graph.session(PreQuestionsPlan).id)

        inCard(1, hasText(questions[0].text)).assertExists()
        inCard(1, hasText("Les détails")).assertExists()
        inCard(1, hasText(questions[0].answer)).assertExists()
        inCard(1, hasText("Votre réponse")).assertExists()
        inCard(1, hasText("Bonne réponse")).assertExists()
        inCard(1, hasText(questions[0].quote, substring = true)).assertExists()
        inCard(1, hasText("Voir le passage")).assertExists()
        // A guess made in one's head and a question left alone are said as such, next to their answers.
        inCard(3, hasText("Vous avez réfléchi dans votre tête, sans écrire.")).assertExists()
        inCard(3, hasText(questions[2].answer)).assertExists()
        inCard(2, hasText("Vous n'aviez pas répondu à cette question.")).assertExists()
        inCard(2, hasText(questions[1].answer)).assertExists()
    }

    @Test
    fun `the answers were revealed when the screen opened`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        show(graph, graph.session(PreQuestionsPlan).id)

        assertTrue(graph.questions.all.value.all { it.revealed })
    }

    @Test
    fun `saying whether the guess was right is kept and counted in the session`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        val session = graph.session(PreQuestionsPlan)
        show(graph, session.id)

        compose.onNodeWithTag(rightTag(1)).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(true, graph.question(1).guessWasRight)
        compose.onNodeWithTag(rightTag(1)).assertIsSelected()
        compose.onNodeWithText("1 réponse juste sur 1").assertExists()

        compose.onNodeWithTag(wrongTag(3)).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(false, graph.question(3).guessWasRight)
        compose.onNodeWithText("1 réponse juste sur 2").assertExists()
        assertEquals(1, graph.sessions.all.value.first().quizCorrect)
        assertEquals(2, graph.sessions.all.value.first().quizTotal)
    }

    @Test
    fun `a question that was not answered cannot be judged`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        show(graph, graph.session(PreQuestionsPlan).id)

        compose.onNodeWithTag(rightTag(2)).assertDoesNotExist()
        compose.onNodeWithTag(rightTag(3)).assertExists()
    }

    @Test
    fun `a touch on the passage opens it in the reader`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        show(graph, graph.session(PreQuestionsPlan).id)

        compose.onNodeWithTag(passageTag(1)).performScrollTo().performClick()

        assertEquals(listOf(questions[0].passage.block), passages)
    }

    @Test
    fun `reporting a question removes it from the list`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        show(graph, graph.session(PreQuestionsPlan).id)

        compose.onNodeWithTag(wrapFlagTag(1)).performScrollTo().performClick()
        compose.waitForIdle()

        assertTrue(graph.question(1).flagged)
        compose.onNodeWithTag(answerCardTag(1)).assertDoesNotExist()
        compose.onNodeWithText("Question signalée comme incorrecte. Elle ne sera plus proposée.").assertExists()
    }

    @Test
    fun `only the questions of the part are shown`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        show(graph, graph.session(PartPlan).id)

        compose.onNodeWithTag(answerCardTag(1)).assertDoesNotExist()
        compose.onNodeWithTag(answerCardTag(2)).assertExists()
        compose.onNodeWithTag(answerCardTag(3)).assertExists()
        compose.onNodeWithText(fr("Partie travaillée : Méthode")).assertIsDisplayed()
    }

    // ---- the optional mini-quiz ----

    @Test
    fun `a session without pre-questions offers the optional mini-quiz`() {
        val graph = FakeGraph()
        show(graph, graph.session(SkimPlan).id)

        compose.onNodeWithText("Vérifier ce que j'ai retenu (facultatif)").assertIsDisplayed()
        compose.onNodeWithText("Aucune question n'a été posée pendant cette session.").assertDoesNotExist()
    }

    @Test
    fun `after pre-questions there is no mini-quiz`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        show(graph, graph.session(PreQuestionsPlan).id)

        compose.onNodeWithTag(MiniQuizTag).assertDoesNotExist()
    }

    @Test
    fun `the mini-quiz asks three questions, then shows the answers beside the guesses`() {
        val graph = FakeGraph()
        val session = graph.session(SkimPlan)
        show(graph, session.id)

        compose.onNodeWithTag(MiniQuizTag).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Question 1 sur 3").assertExists()
        compose.onNodeWithText(questions[0].text).assertExists()
        // Nothing of the answers yet.
        compose.onNodeWithText(questions[0].answer).assertDoesNotExist()
        compose.onNodeWithText("Bonne réponse").assertDoesNotExist()

        compose.onNodeWithTag(AnswerFieldTag).performTextInput("Les détails")
        compose.onNodeWithTag(SaveAnswerTag).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Question 2 sur 3").assertExists()
        compose.onNodeWithTag(ThinkTag).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Question 3 sur 3").assertExists()
        compose.onNodeWithTag(SkipTag).performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNodeWithText(fr("Vérification faite : les réponses sont affichées ci-dessous, à côté des vôtres.")).assertExists()
        compose.onAllNodesWithText("Bonne réponse").assertCountEquals(3)
        inCard(1, hasText("Les détails")).assertExists()
        inCard(1, hasText(questions[0].answer)).assertExists()
        assertEquals(AnswerMode.TYPED, graph.question(1).guessMode)
        assertEquals(AnswerMode.MENTAL, graph.question(3).guessMode)

        compose.onNodeWithTag(rightTag(1)).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, graph.sessions.all.value.first().quizCorrect)
        assertEquals(1, graph.sessions.all.value.first().quizTotal)
    }

    @Test
    fun `the mini-quiz can be answered by dictation too`() {
        org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
            .grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        val graph = FakeGraph()
        show(graph, graph.session(SkimPlan).id)

        compose.onNodeWithTag(MiniQuizTag).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(MicButtonTag).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(SaveAnswerTag).performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals(AnswerMode.DICTATED, graph.question(1).guessMode)
    }

    @Test
    fun `the cloud is announced before the mini-quiz starts`() {
        val graph = FakeGraph()
        graph.questions.currentEngine = io.github.benidrissa.lectio.model.AiEngineKind.CLOUD
        show(graph, graph.session(SkimPlan).id)

        compose.onNodeWithText("sera envoyé au service cloud", substring = true).assertExists()
    }

    // ---- reviews ----

    @Test
    fun `reviews are planned when the plan asks, and what will happen is said plainly`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        show(graph, graph.session(PreQuestionsPlan.copy(spacedReviews = true)).id)

        assertEquals(3, graph.reviews.all.value.size)
        compose.onNodeWithText("3 fiches créées à partir des questions vérifiées.", substring = true).assertExists()
        compose.onNodeWithText(
            "Prochaine révision demain, puis dans 7 jours et dans 30 jours — des intervalles indicatifs, qui s'ajustent selon vos réussites.",
            substring = true,
        ).assertExists()
        compose.onNodeWithContentDescription("Preuve élevée", substring = true).assertExists()
    }

    @Test
    fun `the person can switch the reviews on here`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        show(graph, graph.session(PreQuestionsPlan).id)
        assertTrue(graph.reviews.all.value.isEmpty())

        compose.onNodeWithTag(EnableReviewsTag).performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals(3, graph.reviews.all.value.size)
        compose.onNodeWithText("3 fiches créées à partir des questions vérifiées.", substring = true).assertExists()
        compose.onNodeWithTag(EnableReviewsTag).assertDoesNotExist()
    }

    @Test
    fun `the cards are said to come from verified questions only`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        show(graph, graph.session(PreQuestionsPlan).id)

        compose.onNodeWithText("Elles ne viennent jamais de questions inventées.", substring = true).assertExists()
    }

    // ---- rating, routine, end ----

    @Test
    fun `the session can be rated useful or not, and the rating is kept`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        val session = graph.session(PreQuestionsPlan)
        show(graph, session.id)

        compose.onNodeWithText(fr("Cette session vous a-t-elle été utile ?")).assertExists()
        compose.onNodeWithText("Vos réponses restent sur ce téléphone et servent à ajuster les suggestions.").assertExists()
        compose.onNodeWithTag(UsefulTag).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(SessionRating.USEFUL, graph.sessions.all.value.first().rating)
        compose.onNodeWithTag(UsefulTag).assertIsSelected()

        compose.onNodeWithTag(NotUsefulTag).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(SessionRating.NOT_USEFUL, graph.sessions.all.value.first().rating)
    }

    @Test
    fun `there is nothing to rate without a session`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        show(graph, null)

        compose.onNodeWithTag(UsefulTag).assertDoesNotExist()
        compose.onNodeWithTag(FinishTag).assertIsDisplayed()
    }

    @Test
    fun `the full routine carries the note that it was never tested as such`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        show(graph, graph.session(PreQuestionsPlan).id)

        compose.onNodeWithTag(RoutineNoteTag).performScrollTo()
        compose.onNodeWithText("Cette combinaison de techniques n'a pas été testée telle quelle par la recherche.").assertExists()
        compose.onNodeWithContentDescription("Non testé tel quel", substring = true).assertExists()
    }

    @Test
    fun `a plan that is not the full routine has no such note`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        show(graph, graph.session(ReadingPlan(prequestions = true)).id)

        compose.onNodeWithTag(RoutineNoteTag).assertDoesNotExist()
    }

    @Test
    fun `finishing closes the session and goes back to the library`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        val session = graph.session(PreQuestionsPlan)
        show(graph, session.id)

        compose.onNodeWithTag(FinishTag).assertIsDisplayed().performClick()
        compose.waitForIdle()

        assertNotNull(graph.sessions.all.value.first().endedAt)
        assertEquals(1, finished)
    }

    @Test
    fun `every control is a touch target of at least 48 dp`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        show(graph, graph.session(PreQuestionsPlan.copy(spacedReviews = true)).id)

        compose.onNodeWithTag(FinishTag).assertHeightIsAtLeast(48.dp)
        listOf(rightTag(1), wrongTag(1), passageTag(1), wrapFlagTag(1), UsefulTag, NotUsefulTag).forEach { tag ->
            compose.onNodeWithTag(tag).performScrollTo().assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun `guess and answer are one above the other on a phone`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        show(graph, graph.session(PreQuestionsPlan).id)

        val guess = inCard(1, hasText("Les détails")).getUnclippedBoundsInRoot()
        val answer = inCard(1, hasText(questions[0].answer)).getUnclippedBoundsInRoot()
        assertTrue("the answer comes below the guess", answer.top >= guess.bottom)
    }
}

/** On a wide screen, the guess and the right answer sit next to each other. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w840dp-h900dp-xhdpi")
class WrapUpWideScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `guess and answer are side by side`() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        val session = graph.session(PreQuestionsPlan)
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph) {
                LectioTheme(ThemeMode.LIGHT) {
                    WrapUpScreen(documentId = ArticleId, sessionId = session.id, onFinished = {}, onOpenPassage = {}, onOpenSources = {})
                }
            }
        }
        compose.waitForIdle()

        val card = hasAnyAncestor(hasTestTag(answerCardTag(1)))
        val guess = compose.onNode(hasText("Les détails") and card).getUnclippedBoundsInRoot()
        val answer = compose.onNode(hasText(Samples.questions()[0].answer) and card).getUnclippedBoundsInRoot()
        assertTrue("the answer is to the right of the guess", answer.left >= guess.right)
        assertTrue("both are at the same height", kotlin.math.abs(answer.top.value - guess.top.value) < 24f)
    }
}
