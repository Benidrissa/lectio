package io.github.benidrissa.lectio.feature.practice

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.DictationEvent
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.QuestionService
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.Technique
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PreQuestionsViewModelTest {
    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun TestScope.viewModelOf(graph: LectioGraph, sessionId: Long? = null): PreQuestionsViewModel {
        val viewModel = PreQuestionsViewModel(ArticleId, sessionId, graph.questions, graph.sessions, graph.documents, graph.dictation, graph.coach)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect { } }
        return viewModel
    }

    private fun PreQuestionsViewModel.ui(): PreQuestionsUi = state.value

    @Test
    fun `questions are written when none exist, then asked one at a time in reading order`() =
        runTest {
            val graph = FakeGraph()
            graph.questions.currentEngine = AiEngineKind.LOCAL_MODEL
            val viewModel = viewModelOf(graph)

            val ui = viewModel.ui()
            assertEquals(PrePhase.QUESTION, ui.phase)
            assertEquals(3, ui.questions.size)
            assertEquals(0, ui.index)
            // The questions follow the text: summary, method, results.
            assertEquals(listOf(1L, 3L, 2L), ui.questions.map { it.id })
            assertEquals(1L, ui.current?.id)
            assertEquals(AiEngineKind.LOCAL_MODEL, ui.engine)
            assertEquals(GenerationReport(kept = 3, rejected = 1, engine = AiEngineKind.LOCAL_MODEL), ui.report)
        }

    @Test
    fun `generation asks for eight questions and for the plan of the session`() =
        runTest {
            val graph = FakeGraph()
            val scripted = ScriptedQuestions(graph.questions)
            val plan = ReadingPlan(prequestions = true, firstBlock = 6, lastBlock = 12)
            val session = graph.session(plan)

            viewModelOf(TestGraph(graph, questions = scripted), session.id)

            assertEquals(1, scripted.calls)
            assertEquals(8, scripted.lastMax)
            assertEquals(plan, scripted.lastPlan)
        }

    @Test
    fun `existing questions are not written again`() =
        runTest {
            val graph = FakeGraph()
            graph.storeQuestions()
            val scripted = ScriptedQuestions(graph.questions)
            val viewModel = viewModelOf(TestGraph(graph, questions = scripted))

            assertEquals(0, scripted.calls)
            assertEquals(PrePhase.QUESTION, viewModel.ui().phase)
            assertNull(viewModel.ui().report)
        }

    @Test
    fun `the cloud writes nothing until the person has been told the text will be sent`() =
        runTest {
            val graph = FakeGraph()
            graph.questions.currentEngine = AiEngineKind.CLOUD
            val scripted = ScriptedQuestions(graph.questions)
            val viewModel = viewModelOf(TestGraph(graph, questions = scripted))

            assertEquals(PrePhase.CONFIRM_CLOUD, viewModel.ui().phase)
            assertEquals(0, scripted.calls)
            assertTrue(graph.questions.all.value.isEmpty())

            viewModel.confirmCloud()

            assertEquals(1, scripted.calls)
            assertEquals(PrePhase.QUESTION, viewModel.ui().phase)
            assertEquals(AiEngineKind.CLOUD, viewModel.ui().report?.engine)
        }

    @Test
    fun `progress is reported while the questions are written`() =
        runTest {
            val graph = FakeGraph()
            val progress = MutableSharedFlow<GenerationProgress>(extraBufferCapacity = 8)
            val scripted = ScriptedQuestions(graph.questions) { _, _, _ -> flow { emitAll(progress) } }
            val viewModel = viewModelOf(TestGraph(graph, questions = scripted))

            assertEquals(PrePhase.GENERATING, viewModel.ui().phase)
            progress.emit(GenerationProgress.Working(1, 3, AiEngineKind.LOCAL_MODEL))
            assertEquals(1, viewModel.ui().sectionsDone)
            assertEquals(3, viewModel.ui().sectionsTotal)
            assertEquals(AiEngineKind.LOCAL_MODEL, viewModel.ui().engine)
            assertEquals(PrePhase.GENERATING, viewModel.ui().phase)

            graph.storeQuestions()
            progress.emit(GenerationProgress.Done(3, 0, AiEngineKind.LOCAL_MODEL))
            assertEquals(PrePhase.QUESTION, viewModel.ui().phase)
            assertEquals(0, viewModel.ui().report?.rejected)
        }

    @Test
    fun `a failure can be retried`() =
        runTest {
            val graph = FakeGraph()
            val scripted = ScriptedQuestions(graph.questions) { _, _, _ -> flowOf(GenerationProgress.Failed("Le modèle ne répond pas.")) }
            val viewModel = viewModelOf(TestGraph(graph, questions = scripted))

            assertEquals(PrePhase.FAILED, viewModel.ui().phase)
            assertEquals("Le modèle ne répond pas.", viewModel.ui().failure)

            scripted.script = { id, plan, max -> graph.questions.generate(id, plan.focus, max) }
            viewModel.retry()

            assertEquals(2, scripted.calls)
            assertEquals(PrePhase.QUESTION, viewModel.ui().phase)
            assertNull(viewModel.ui().failure)
        }

    @Test
    fun `a generation that throws is a failure, not a crash`() =
        runTest {
            val graph = FakeGraph()
            val scripted = ScriptedQuestions(graph.questions) { _, _, _ -> flow { throw IllegalStateException("boom") } }
            val viewModel = viewModelOf(TestGraph(graph, questions = scripted))

            assertEquals(PrePhase.FAILED, viewModel.ui().phase)
        }

    @Test
    fun `no question written leaves an empty state`() =
        runTest {
            val graph = FakeGraph()
            val scripted = ScriptedQuestions(graph.questions) { _, _, _ -> flowOf(GenerationProgress.Done(0, 2, AiEngineKind.RULES)) }
            val viewModel = viewModelOf(TestGraph(graph, questions = scripted))

            assertEquals(PrePhase.EMPTY, viewModel.ui().phase)
        }

    @Test
    fun `a typed guess is saved as typed and the next question comes`() =
        runTest {
            val graph = FakeGraph()
            val viewModel = viewModelOf(graph)

            viewModel.onTextChange("  Les idées importantes  ")
            viewModel.saveAnswer()

            val saved = graph.question(1)
            assertEquals("Les idées importantes", saved.guess)
            assertEquals(AnswerMode.TYPED, saved.guessMode)
            assertFalse("the answer is not shown now", saved.revealed)
            assertEquals(1, viewModel.ui().index)
            assertEquals(3L, viewModel.ui().current?.id)
        }

    @Test
    fun `a blank guess is not saved`() =
        runTest {
            val graph = FakeGraph()
            val viewModel = viewModelOf(graph)

            viewModel.onTextChange("   ")
            viewModel.saveAnswer()

            assertNull(graph.question(1).guessMode)
            assertEquals(0, viewModel.ui().index)
        }

    @Test
    fun `thinking in one's head is saved as mental without text`() =
        runTest {
            val graph = FakeGraph()
            val viewModel = viewModelOf(graph)

            viewModel.thinkInstead()

            val saved = graph.question(1)
            assertEquals(AnswerMode.MENTAL, saved.guessMode)
            assertNull(saved.guess)
            assertEquals(1, viewModel.ui().index)
        }

    @Test
    fun `skipping records no guess`() =
        runTest {
            val graph = FakeGraph()
            val viewModel = viewModelOf(graph)

            viewModel.skip()

            assertNull(graph.question(1).guessMode)
            assertEquals(1, viewModel.ui().index)
        }

    @Test
    fun `after the last question the list shows what was answered`() =
        runTest {
            val graph = FakeGraph()
            val viewModel = viewModelOf(graph)

            viewModel.onTextChange("une réponse")
            viewModel.saveAnswer()
            viewModel.skip()
            viewModel.thinkInstead()

            val ui = viewModel.ui()
            assertEquals(PrePhase.OVERVIEW, ui.phase)
            assertEquals(2, ui.answeredCount)
            assertEquals(3, ui.questions.size)
        }

    @Test
    fun `reporting a question removes it and the next one takes its place`() =
        runTest {
            val graph = FakeGraph()
            val viewModel = viewModelOf(graph)

            viewModel.flag()

            assertTrue(graph.question(1).flagged)
            val ui = viewModel.ui()
            assertEquals(listOf(3L, 2L), ui.questions.map { it.id })
            assertEquals(3L, ui.current?.id)
            assertEquals(PreNotice.FLAGGED, ui.notice)
        }

    @Test
    fun `reporting every question leaves an empty state`() =
        runTest {
            val graph = FakeGraph()
            val viewModel = viewModelOf(graph)

            repeat(3) { viewModel.flag() }

            assertEquals(PrePhase.EMPTY, viewModel.ui().phase)
        }

    @Test
    fun `a person who comes back sees the list with what remains to answer`() =
        runTest {
            val graph = FakeGraph()
            graph.storeQuestions { question ->
                when (question.id) {
                    1L -> question.copy(guess = "ma réponse", guessMode = AnswerMode.TYPED)
                    3L -> question.copy(guessMode = AnswerMode.MENTAL)
                    else -> question
                }
            }
            val viewModel = viewModelOf(graph)

            val ui = viewModel.ui()
            assertEquals(PrePhase.OVERVIEW, ui.phase)
            assertEquals(2, ui.answeredCount)

            // The row of the question still to answer opens it, and the answer already given is kept in the field.
            viewModel.open(0)
            assertEquals(PrePhase.QUESTION, viewModel.ui().phase)
            assertEquals("ma réponse", viewModel.drafts[1L].text)
            viewModel.onTextChange("ma réponse corrigée")
            viewModel.saveAnswer()
            assertEquals("ma réponse corrigée", graph.question(1).guess)
            // Editing one answer from the list goes back to the list, not to the next question.
            assertEquals(PrePhase.OVERVIEW, viewModel.ui().phase)
        }

    @Test
    fun `only the questions of the part of the session are asked, and the part is named`() =
        runTest {
            val graph = FakeGraph()
            graph.storeQuestions()
            val session = graph.session(PartPlan)
            val viewModel = viewModelOf(graph, session.id)

            val ui = viewModel.ui()
            assertEquals(listOf(3L, 2L), ui.questions.map { it.id })
            assertTrue(ui.hasPart)
            assertEquals("Méthode", ui.partTitle)
        }

    @Test
    fun `questions of the other parts do not count as questions of this part`() =
        runTest {
            val graph = FakeGraph()
            // Only the question of the summary is stored: nothing lies in the part, so questions are written for it.
            graph.questions.all.value = Samples.questions().take(1)
            val scripted = ScriptedQuestions(graph.questions) { _, _, _ -> flowOf(GenerationProgress.Done(0, 0, AiEngineKind.RULES)) }
            val session = graph.session(PartPlan)
            val viewModel = viewModelOf(TestGraph(graph, questions = scripted), session.id)

            assertEquals(1, scripted.calls)
            assertEquals(PrePhase.EMPTY, viewModel.ui().phase)
        }

    @Test
    fun `dictated words are added to the answer, which is then saved as dictated`() =
        runTest {
            val graph = FakeGraph()
            val viewModel = viewModelOf(graph)

            viewModel.startDictation()

            assertEquals("Le survol aide à retenir les idées importantes.", viewModel.drafts[1L].text)
            assertTrue(viewModel.drafts[1L].dictated)
            assertEquals(DictationUi.Idle, viewModel.ui().dictation)

            viewModel.saveAnswer()
            assertEquals(AnswerMode.DICTATED, graph.question(1).guessMode)
        }

    @Test
    fun `dictation appends to what is already typed and keeps it editable`() =
        runTest {
            val graph = FakeGraph()
            val viewModel = viewModelOf(graph)

            viewModel.onTextChange("Je pense que")
            viewModel.startDictation()
            assertEquals("Je pense que Le survol aide à retenir les idées importantes.", viewModel.drafts[1L].text)
            viewModel.onTextChange("Je pense que le survol aide.")
            assertTrue("the answer was partly dictated", viewModel.drafts[1L].dictated)
            viewModel.onTextChange("")
            assertFalse(viewModel.drafts[1L].dictated)
        }

    @Test
    fun `live words are shown while listening and a missing offline pack is explained`() =
        runTest {
            val graph = FakeGraph()
            val dictation = ControlledDictation()
            val viewModel = viewModelOf(TestGraph(graph, dictation = dictation))

            viewModel.startDictation()
            assertEquals(DictationUi.Listening(""), viewModel.ui().dictation)
            dictation.events.emit(DictationEvent.Partial("le survol"))
            assertEquals(DictationUi.Listening("le survol"), viewModel.ui().dictation)
            assertEquals(listOf("fr"), dictation.languages)

            dictation.events.emit(DictationEvent.Failed(offlineMissing = true))
            assertEquals(DictationUi.Failed(DictationProblem.OFFLINE_PACK_MISSING), viewModel.ui().dictation)
            assertEquals("", viewModel.drafts[1L].text)
        }

    @Test
    fun `stopping a dictation keeps the words heard so far`() =
        runTest {
            val graph = FakeGraph()
            val dictation = ControlledDictation()
            val viewModel = viewModelOf(TestGraph(graph, dictation = dictation))

            viewModel.startDictation()
            dictation.events.emit(DictationEvent.Partial("le survol retient"))
            viewModel.stopDictation()

            assertEquals("le survol retient", viewModel.drafts[1L].text)
            assertEquals(DictationUi.Idle, viewModel.ui().dictation)
        }

    @Test
    fun `leaving a question while listening drops the dictation`() =
        runTest {
            val graph = FakeGraph()
            val dictation = ControlledDictation()
            val viewModel = viewModelOf(TestGraph(graph, dictation = dictation))

            viewModel.startDictation()
            dictation.events.emit(DictationEvent.Partial("trop tôt"))
            viewModel.skip()

            assertEquals(DictationUi.Idle, viewModel.ui().dictation)
            assertEquals("", viewModel.drafts[1L].text)
        }

    @Test
    fun `an empty dictation is reported as nothing heard`() =
        runTest {
            val graph = FakeGraph()
            val dictation = ControlledDictation()
            val viewModel = viewModelOf(TestGraph(graph, dictation = dictation))

            viewModel.startDictation()
            dictation.events.emit(DictationEvent.Final("   "))

            assertEquals(DictationUi.Failed(DictationProblem.NOTHING_HEARD), viewModel.ui().dictation)
        }

    @Test
    fun `the language of the document goes to the recogniser`() =
        runTest {
            val graph = FakeGraph()
            graph.documents.all.value = graph.documents.all.value.map { if (it.id == ArticleId) it.copy(language = "en") else it }
            val dictation = ControlledDictation()
            val viewModel = viewModelOf(TestGraph(graph, dictation = dictation))

            viewModel.startDictation()

            assertEquals(listOf("en"), dictation.languages)
        }

    @Test
    fun `a guess that cannot be saved is reported and the question stays`() =
        runTest {
            val graph = FakeGraph()
            val failing =
                object : QuestionService by graph.questions {
                    override suspend fun saveGuess(questionId: Long, guess: String?, mode: AnswerMode) {
                        throw IllegalStateException("disk full")
                    }
                }
            val viewModel = viewModelOf(TestGraph(graph, questions = failing))

            viewModel.onTextChange("une réponse")
            viewModel.saveAnswer()

            assertEquals(PreNotice.SAVE_FAILED, viewModel.ui().notice)
            assertEquals(0, viewModel.ui().index)
            assertNotNull(viewModel.ui().current)
        }

    @Test
    fun `the evidence of the technique comes from the coach`() =
        runTest {
            val graph = FakeGraph()
            val viewModel = viewModelOf(graph)

            assertEquals(Technique.PREQUESTIONS, viewModel.ui().evidence?.technique)
        }
}
