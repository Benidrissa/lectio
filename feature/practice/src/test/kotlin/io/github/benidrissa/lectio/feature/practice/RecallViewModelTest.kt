package io.github.benidrissa.lectio.feature.practice

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.DictationEvent
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.Technique
import io.github.benidrissa.lectio.testing.FakeGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecallViewModelTest {
    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun TestScope.viewModelOf(graph: LectioGraph, sessionId: Long? = null): RecallViewModel {
        val viewModel = RecallViewModel(ArticleId, sessionId, graph.recall, graph.sessions, graph.documents, graph.dictation, graph.ai, graph.coach)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect { } }
        return viewModel
    }

    @Test
    fun `opens on the input with the evidence of recall`() =
        runTest {
            val viewModel = viewModelOf(FakeGraph())

            assertEquals(RecallPhase.INPUT, viewModel.state.value.phase)
            assertEquals(Technique.RECALL, viewModel.state.value.evidence?.technique)
            assertNull(viewModel.state.value.result)
        }

    @Test
    fun `comparing needs some text`() =
        runTest {
            val graph = FakeGraph()
            val recall = ScriptedRecall(graph.recall)
            val viewModel = viewModelOf(TestGraph(graph, recall = recall))

            viewModel.onTextChange("   ")
            viewModel.compare()

            assertEquals(0, recall.calls)
            assertEquals(RecallPhase.INPUT, viewModel.state.value.phase)
        }

    @Test
    fun `the comparison covers the part of the session and its figures are stored`() =
        runTest {
            val graph = FakeGraph()
            val recall = ScriptedRecall(graph.recall)
            val session = graph.session(PartPlan)
            val viewModel = viewModelOf(TestGraph(graph, recall = recall), session.id)

            viewModel.onTextChange("Le survol aide à retenir l'essentiel.")
            viewModel.compare()

            assertEquals(PartPlan, recall.lastPlan)
            assertEquals("Le survol aide à retenir l'essentiel.", recall.lastText)
            assertEquals(AnswerMode.TYPED, recall.lastMode)
            val ui = viewModel.state.value
            assertEquals(RecallPhase.RESULT, ui.phase)
            assertEquals(4, ui.total)
            assertEquals(2, ui.found)
            assertEquals(2, graph.sessions.all.value.first().recallFound)
            assertEquals(4, graph.sessions.all.value.first().recallTotal)
            assertEquals("Méthode", ui.partTitle)
        }

    @Test
    fun `a recall made without a session is compared but no figure is stored`() =
        runTest {
            val graph = FakeGraph()
            val viewModel = viewModelOf(graph)

            viewModel.onTextChange("quelque chose")
            viewModel.compare()

            assertEquals(RecallPhase.RESULT, viewModel.state.value.phase)
            assertTrue(graph.sessions.all.value.isEmpty())
        }

    @Test
    fun `a dictated recall is compared as dictated`() =
        runTest {
            val graph = FakeGraph()
            val recall = ScriptedRecall(graph.recall)
            val viewModel = viewModelOf(TestGraph(graph, recall = recall))

            viewModel.startDictation()
            assertEquals("Le survol aide à retenir les idées importantes.", viewModel.drafts[RecallDraftKey].text)
            viewModel.compare()

            assertEquals(AnswerMode.DICTATED, recall.lastMode)
        }

    @Test
    fun `dictation adds to what is written and the words stay editable`() =
        runTest {
            val graph = FakeGraph()
            val dictation = ControlledDictation()
            val viewModel = viewModelOf(TestGraph(graph, dictation = dictation))

            viewModel.onTextChange("Premier point.")
            viewModel.startDictation()
            dictation.events.emit(DictationEvent.Partial("deuxième"))
            assertEquals(DictationUi.Listening("deuxième"), viewModel.state.value.dictation)
            dictation.events.emit(DictationEvent.Final("deuxième point"))

            assertEquals("Premier point. deuxième point", viewModel.drafts[RecallDraftKey].text)
            viewModel.onTextChange("Premier point. Deuxième point, corrigé.")
            assertEquals("Premier point. Deuxième point, corrigé.", viewModel.drafts[RecallDraftKey].text)
        }

    @Test
    fun `a failed comparison keeps the text and can be tried again`() =
        runTest {
            val graph = FakeGraph()
            val recall = ScriptedRecall(graph.recall).apply { failures = 1 }
            val viewModel = viewModelOf(TestGraph(graph, recall = recall))

            viewModel.onTextChange("Mon rappel")
            viewModel.compare()
            assertEquals(RecallPhase.FAILED, viewModel.state.value.phase)
            assertEquals("Mon rappel", viewModel.drafts[RecallDraftKey].text)

            viewModel.compare()
            assertEquals(RecallPhase.RESULT, viewModel.state.value.phase)
            assertEquals(2, recall.calls)
        }

    @Test
    fun `a second touch while comparing does not compare twice`() =
        runTest {
            val graph = FakeGraph()
            val recall = ScriptedRecall(graph.recall)
            val viewModel = viewModelOf(TestGraph(graph, recall = recall))

            viewModel.onTextChange("Mon rappel")
            viewModel.compare()
            viewModel.compare()

            assertEquals(1, recall.calls)
        }

    @Test
    fun `coming back to the step of the same session shows the comparison already made`() =
        runTest {
            val graph = FakeGraph()
            val session = graph.session(ReadingPlan(recall = true))
            val first = viewModelOf(graph, session.id)
            first.onTextChange("Mon rappel")
            first.compare()

            val again = viewModelOf(graph, session.id)

            assertEquals(RecallPhase.RESULT, again.state.value.phase)
            assertEquals(4, again.state.value.total)
        }

    @Test
    fun `the person is told when the cloud would do the comparison`() =
        runTest {
            val graph = FakeGraph()
            graph.ai.set(AiStatus(localSupported = true, cloudKeySet = true, cloudConsent = true))

            assertTrue(viewModelOf(graph).state.value.cloud)
            graph.ai.set(AiStatus(localSupported = true))
            assertEquals(false, viewModelOf(graph).state.value.cloud)
        }

    @Test
    fun `the engine that compared is kept in the result`() =
        runTest {
            val graph = FakeGraph()
            graph.recall.engine = AiEngineKind.LOCAL_MODEL
            val viewModel = viewModelOf(graph)

            viewModel.onTextChange("Mon rappel")
            viewModel.compare()

            assertEquals(AiEngineKind.LOCAL_MODEL, viewModel.state.value.result?.engine)
        }
}
