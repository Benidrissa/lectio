package io.github.benidrissa.lectio.feature.practice

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.SessionRating
import io.github.benidrissa.lectio.testing.FakeGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WrapUpViewModelTest {
    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun TestScope.viewModelOf(graph: LectioGraph, sessionId: Long?): WrapUpViewModel {
        val viewModel =
            WrapUpViewModel(ArticleId, sessionId, graph.questions, graph.reviews, graph.sessions, graph.documents, graph.dictation, graph.coach, clock = { NOW })
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect { } }
        return viewModel
    }

    private fun WrapUpViewModel.ui(): WrapUpUi = state.value

    @Test
    fun `answers are shown beside the guesses, in reading order`() =
        runTest {
            val graph = FakeGraph()
            graph.answeredBeforeReading()
            val session = graph.session(PreQuestionsPlan)
            val viewModel = viewModelOf(graph, session.id)

            val ui = viewModel.ui()
            assertTrue(ui.loaded)
            assertEquals(listOf(1L, 3L, 2L), ui.revealed.map { it.id })
            assertTrue(graph.questions.all.value.all { it.revealed })
            assertEquals("Les détails", ui.revealed.first().guess)
            assertEquals(MiniQuiz.Hidden, ui.miniQuiz)
        }

    @Test
    fun `judging the guesses records the figures of the quiz in the session`() =
        runTest {
            val graph = FakeGraph()
            graph.answeredBeforeReading()
            val session = graph.session(PreQuestionsPlan)
            val viewModel = viewModelOf(graph, session.id)

            viewModel.judge(1, wasRight = true)
            assertEquals(true, graph.question(1).guessWasRight)
            assertEquals(1, graph.sessions.all.value.first().quizCorrect)
            assertEquals(1, graph.sessions.all.value.first().quizTotal)

            // A mental answer is judged like the others.
            viewModel.judge(3, wasRight = false)
            assertEquals(1, graph.sessions.all.value.first().quizCorrect)
            assertEquals(2, graph.sessions.all.value.first().quizTotal)
            assertEquals(QuizTally(1, 2), viewModel.ui().tally)

            viewModel.judge(1, wasRight = false)
            assertEquals(0, graph.sessions.all.value.first().quizCorrect)
            assertEquals(2, graph.sessions.all.value.first().quizTotal)
        }

    @Test
    fun `nothing is recorded before the first judgement`() =
        runTest {
            val graph = FakeGraph()
            graph.answeredBeforeReading()
            val session = graph.session(PreQuestionsPlan)
            viewModelOf(graph, session.id)

            assertNull(graph.sessions.all.value.first().quizTotal)
        }

    @Test
    fun `reporting a question takes it out of the list and out of the figures`() =
        runTest {
            val graph = FakeGraph()
            graph.answeredBeforeReading()
            val session = graph.session(PreQuestionsPlan)
            val viewModel = viewModelOf(graph, session.id)
            viewModel.judge(1, wasRight = true)

            viewModel.flag(1)

            assertTrue(graph.question(1).flagged)
            assertEquals(listOf(3L, 2L), viewModel.ui().revealed.map { it.id })
            assertEquals(0, graph.sessions.all.value.first().quizTotal)
            assertEquals(WrapNotice.FLAGGED, viewModel.ui().notice)
        }

    @Test
    fun `only the questions of the part of the session are shown`() =
        runTest {
            val graph = FakeGraph()
            graph.answeredBeforeReading()
            val session = graph.session(PartPlan)
            val viewModel = viewModelOf(graph, session.id)

            assertEquals(listOf(3L, 2L), viewModel.ui().revealed.map { it.id })
            assertEquals("Méthode", viewModel.ui().partTitle)
            assertTrue(viewModel.ui().hasPart)
        }

    @Test
    fun `the mini-quiz is offered when the session had no pre-questions`() =
        runTest {
            val graph = FakeGraph()
            val session = graph.session(SkimPlan)

            assertEquals(MiniQuiz.Offer, viewModelOf(graph, session.id).ui().miniQuiz)
        }

    @Test
    fun `the mini-quiz is not offered after pre-questions`() =
        runTest {
            val graph = FakeGraph()
            graph.answeredBeforeReading()
            val session = graph.session(PreQuestionsPlan)

            assertEquals(MiniQuiz.Hidden, viewModelOf(graph, session.id).ui().miniQuiz)
        }

    @Test
    fun `the mini-quiz is offered when pre-questions were planned but none exist`() =
        runTest {
            val graph = FakeGraph()
            val session = graph.session(PreQuestionsPlan)

            assertEquals(MiniQuiz.Offer, viewModelOf(graph, session.id).ui().miniQuiz)
        }

    @Test
    fun `the mini-quiz writes three questions, asks them, then shows the answers to be judged`() =
        runTest {
            val graph = FakeGraph()
            val scripted = ScriptedQuestions(graph.questions)
            val session = graph.session(SkimPlan)
            val viewModel = viewModelOf(TestGraph(graph, questions = scripted), session.id)

            viewModel.startMiniQuiz()

            assertEquals(1, scripted.calls)
            assertEquals(3, scripted.lastMax)
            assertEquals(SkimPlan, scripted.lastPlan)
            var ui = viewModel.ui()
            assertEquals(MiniQuiz.Answering(listOf(1L, 3L, 2L), 0), ui.miniQuiz)
            assertEquals(1L, ui.miniQuestion?.id)
            assertEquals(1, ui.miniPosition)
            assertEquals(3, ui.miniTotal)
            // The answers stay hidden until the questions have been answered.
            assertTrue(ui.revealed.isEmpty())
            assertFalse(graph.question(1).revealed)

            viewModel.onMiniTextChange("Les idées")
            viewModel.saveMini()
            viewModel.thinkMini()
            assertEquals(AnswerMode.TYPED, graph.question(1).guessMode)
            assertEquals("Les idées", graph.question(1).guess)
            assertEquals(AnswerMode.MENTAL, graph.question(3).guessMode)
            assertTrue(viewModel.ui().revealed.isEmpty())

            viewModel.skipMini()
            ui = viewModel.ui()
            assertEquals(MiniQuiz.Done, ui.miniQuiz)
            assertEquals(listOf(1L, 3L, 2L), ui.revealed.map { it.id })
            assertNull(graph.question(2).guessMode)

            viewModel.judge(1, wasRight = true)
            assertEquals(1, graph.sessions.all.value.first().quizCorrect)
            assertEquals(1, graph.sessions.all.value.first().quizTotal)
        }

    @Test
    fun `a mini-quiz that fails can be started again`() =
        runTest {
            val graph = FakeGraph()
            val scripted = ScriptedQuestions(graph.questions) { _, _, _ -> flowOf(GenerationProgress.Failed("Pas de réseau.")) }
            val session = graph.session(SkimPlan)
            val viewModel = viewModelOf(TestGraph(graph, questions = scripted), session.id)

            viewModel.startMiniQuiz()
            assertEquals(MiniQuiz.Failed("Pas de réseau."), viewModel.ui().miniQuiz)

            scripted.script = { id, plan, max -> graph.questions.generate(id, plan.focus, max) }
            viewModel.startMiniQuiz()
            assertTrue(viewModel.ui().miniQuiz is MiniQuiz.Answering)
        }

    @Test
    fun `a mini-quiz without any question written says so`() =
        runTest {
            val graph = FakeGraph()
            val scripted = ScriptedQuestions(graph.questions) { _, _, _ -> flowOf(GenerationProgress.Done(0, 0, AiEngineKind.RULES)) }
            val session = graph.session(SkimPlan)
            val viewModel = viewModelOf(TestGraph(graph, questions = scripted), session.id)

            viewModel.startMiniQuiz()

            assertEquals(MiniQuiz.NoneWritten, viewModel.ui().miniQuiz)
        }

    @Test
    fun `a question reported during the mini-quiz is skipped`() =
        runTest {
            val graph = FakeGraph()
            val session = graph.session(SkimPlan)
            val viewModel = viewModelOf(graph, session.id)

            viewModel.startMiniQuiz()
            viewModel.flagMini()

            assertTrue(graph.question(1).flagged)
            assertEquals(3L, viewModel.ui().miniQuestion?.id)
        }

    @Test
    fun `the person is told when the cloud would write the mini-quiz`() =
        runTest {
            val graph = FakeGraph()
            graph.questions.currentEngine = AiEngineKind.CLOUD
            val session = graph.session(SkimPlan)

            assertTrue(viewModelOf(graph, session.id).ui().miniCloud)
        }

    @Test
    fun `reviews are planned when the plan asks for them`() =
        runTest {
            val graph = FakeGraph()
            graph.answeredBeforeReading()
            val session = graph.session(PreQuestionsPlan.copy(spacedReviews = true))
            val viewModel = viewModelOf(graph, session.id)

            assertTrue(viewModel.ui().reviewsOn)
            assertEquals(3, graph.reviews.all.value.size)
            assertEquals(3, viewModel.ui().cards)
            // Cards are due the day after, then at D+7 and D+30.
            assertTrue(graph.reviews.all.value.all { it.dueAt == NOW + 24L * 60 * 60 * 1000 })
        }

    @Test
    fun `no card is made unless the plan or the person asks for them`() =
        runTest {
            val graph = FakeGraph()
            graph.answeredBeforeReading()
            val session = graph.session(PreQuestionsPlan)
            val viewModel = viewModelOf(graph, session.id)

            assertFalse(viewModel.ui().reviewsOn)
            assertTrue(graph.reviews.all.value.isEmpty())

            viewModel.enableReviews()

            assertTrue(viewModel.ui().reviewsOn)
            assertEquals(3, viewModel.ui().cards)
        }

    @Test
    fun `cards are counted for the questions of the session only`() =
        runTest {
            val graph = FakeGraph()
            // The fake reviews make cards for the three sample questions whatever is stored: none of them belongs to this session.
            val session = graph.session(SkimPlan.copy(spacedReviews = true))
            val viewModel = viewModelOf(graph, session.id)

            assertTrue(viewModel.ui().reviewsOn)
            assertEquals(0, viewModel.ui().cards)
        }

    @Test
    fun `reviews are made again for the questions of the mini-quiz`() =
        runTest {
            val graph = FakeGraph()
            val session = graph.session(SkimPlan.copy(spacedReviews = true))
            val viewModel = viewModelOf(graph, session.id)

            viewModel.startMiniQuiz()
            repeat(3) { viewModel.skipMini() }

            assertEquals(MiniQuiz.Done, viewModel.ui().miniQuiz)
            assertEquals(3, viewModel.ui().cards)
        }

    @Test
    fun `the rating is recorded in the session and can be changed`() =
        runTest {
            val graph = FakeGraph()
            val session = graph.session(PreQuestionsPlan)
            val viewModel = viewModelOf(graph, session.id)

            viewModel.rate(SessionRating.USEFUL)
            assertEquals(SessionRating.USEFUL, graph.sessions.all.value.first().rating)
            assertEquals(SessionRating.USEFUL, viewModel.ui().rating)

            viewModel.rate(SessionRating.NOT_USEFUL)
            assertEquals(SessionRating.NOT_USEFUL, graph.sessions.all.value.first().rating)
        }

    @Test
    fun `ending the session finishes it once and leaves`() =
        runTest {
            val graph = FakeGraph()
            val session = graph.session(PreQuestionsPlan)
            val viewModel = viewModelOf(graph, session.id)
            var left = 0

            viewModel.finish { left++ }
            viewModel.finish { left++ }

            assertEquals(1, left)
            assertTrue(graph.sessions.all.value.first().endedAt != null)
        }

    @Test
    fun `without a session everything works but nothing is recorded`() =
        runTest {
            val graph = FakeGraph()
            graph.answeredBeforeReading()
            val viewModel = viewModelOf(graph, null)
            var left = 0

            viewModel.judge(1, wasRight = true)
            viewModel.rate(SessionRating.USEFUL)
            viewModel.finish { left++ }

            assertEquals(true, graph.question(1).guessWasRight)
            assertTrue(graph.sessions.all.value.isEmpty())
            assertEquals(1, left)
            assertFalse(viewModel.ui().hasSession)
        }

    @Test
    fun `a session that cannot be closed does not trap the person`() =
        runTest {
            val graph = FakeGraph()
            val session = graph.session(PreQuestionsPlan)
            val failing =
                object : io.github.benidrissa.lectio.model.SessionRepository by graph.sessions {
                    override suspend fun finish(id: Long) {
                        throw IllegalStateException("database locked")
                    }
                }
            val viewModel =
                WrapUpViewModel(ArticleId, session.id, graph.questions, graph.reviews, failing, graph.documents, graph.dictation, graph.coach)
            var left = 0

            viewModel.finish { left++ }

            assertEquals(1, left)
        }

    @Test
    fun `the full routine is recognised from the plan`() =
        runTest {
            val graph = FakeGraph()
            val session = graph.session(PreQuestionsPlan)

            assertTrue(viewModelOf(graph, session.id).ui().plan.isFullRoutine)
            assertEquals(
                io.github.benidrissa.lectio.model.EvidenceLevel.UNTESTED,
                viewModelOf(graph, session.id).ui().routineEvidence?.level,
            )
        }

    private companion object {
        const val NOW = 1_700_000_000_000L
    }
}
