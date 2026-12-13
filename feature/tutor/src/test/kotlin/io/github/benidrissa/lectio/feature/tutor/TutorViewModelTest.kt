package io.github.benidrissa.lectio.feature.tutor

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AiPreference
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmRoute
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.tutor.Tutor
import io.github.benidrissa.lectio.tutor.TutorLimits
import io.github.benidrissa.lectio.tutor.TutorMessage
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TutorViewModelTest {
    private val graph = FakeGraph()
    private val ai = ScriptedAi(graph.ai)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        graph.ai.set(CloudReady)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun TestScope.viewModelOf(documentId: String = ArticleId, first: Int = 1, last: Int = 2, limit: Int = 8): TutorViewModel {
        val viewModel = TutorViewModel(documentId, first, last, graph.documents, ai, Tutor(ai, TutorLimits(maxReaderMessages = limit)))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect { } }
        return viewModel
    }

    @Test
    fun `opens ready on the passage that was on screen, with nothing sent`() =
        runTest {
            val viewModel = viewModelOf()
            val state = viewModel.state.value
            val blocks = graph.documents.content(ArticleId).blocks
            assertEquals(TutorPhase.READY, state.phase)
            assertEquals(blocks[1].text + "\n\n" + blocks[2].text, state.passage?.text)
            assertTrue(state.messages.isEmpty())
            assertEquals(8, state.remaining)
            // Opening the tutor costs nothing: the model is only asked when the person sends something.
            assertTrue(ai.requests.isEmpty())
        }

    @Test
    fun `without a key the tutor says what it needs, and becomes ready when the key and the agreement come`() =
        runTest {
            graph.ai.set(AiStatus(localSupported = true))
            val viewModel = viewModelOf()
            assertEquals(TutorPhase.NEEDS_AI, viewModel.state.value.phase)
            viewModel.send("Bonjour")
            assertTrue(ai.requests.isEmpty())

            graph.ai.set(CloudReady)
            assertEquals(TutorPhase.READY, viewModel.state.value.phase)

            graph.ai.set(CloudReady.copy(cloudConsent = false))
            assertEquals(TutorPhase.NEEDS_AI, viewModel.state.value.phase)
        }

    @Test
    fun `with a model on the phone and no key the phone's model answers, in its reduced form`() =
        runTest {
            graph.ai.set(AiStatus(localSupported = true, installedModel = graph.ai.catalog.first()))
            val viewModel = viewModelOf()
            assertEquals(TutorPhase.READY, viewModel.state.value.phase)
            assertEquals(AiEngineKind.LOCAL_MODEL, viewModel.state.value.engine)

            viewModel.send("Je ne comprends pas ce passage.")
            val request = ai.requests.single()
            assertEquals(LlmRoute.LOCAL, request.route)
            assertEquals(400, request.maxOutputTokens)
            assertEquals(2, viewModel.state.value.messages.size)

            // The model is deleted while the screen is open: the tutor says what it needs again.
            graph.ai.set(AiStatus(localSupported = true))
            assertEquals(TutorPhase.NEEDS_AI, viewModel.state.value.phase)
            assertNull(viewModel.state.value.engine)
        }

    @Test
    fun `the cloud answers when the key and the agreement are there, and the screen knows who answers`() =
        runTest {
            graph.ai.set(CloudReady)
            val viewModel = viewModelOf()
            assertEquals(AiEngineKind.CLOUD, viewModel.state.value.engine)
        }

    @Test
    fun `when the person asked for the phone alone, a cloud key does not make the tutor ready`() =
        runTest {
            graph.ai.set(CloudReady.copy(preference = AiPreference.LOCAL_ONLY))
            // Built as the app builds it: the tutor reads the person's general choice.
            val viewModel = TutorViewModel(ArticleId, 1, 2, graph.documents, ai)
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect { } }
            assertEquals(TutorPhase.NEEDS_AI, viewModel.state.value.phase)

            graph.ai.set(CloudReady.copy(preference = AiPreference.LOCAL_ONLY, installedModel = graph.ai.catalog.first()))
            assertEquals(TutorPhase.READY, viewModel.state.value.phase)
            assertEquals(AiEngineKind.LOCAL_MODEL, viewModel.state.value.engine)
        }

    @Test
    fun `a document that is gone and a screen without text are said plainly`() =
        runTest {
            assertEquals(TutorPhase.MISSING, viewModelOf(documentId = "nowhere").state.value.phase)
            graph.documents.contents[ArticleId] = graph.documents.content(ArticleId).let { content -> content.copy(blocks = content.blocks.map { it.copy(text = "") }) }
            assertEquals(TutorPhase.NO_TEXT, viewModelOf().state.value.phase)
        }

    @Test
    fun `a message waits for its answer, then the tutor's reply follows it`() =
        runTest {
            val gate = CompletableDeferred<String>()
            ai.answer = { gate.await() }
            val viewModel = viewModelOf()
            viewModel.onDraft("  Je bloque sur la première phrase.  ")
            viewModel.send()

            var state = viewModel.state.value
            assertTrue(state.waiting)
            assertEquals(listOf(TutorMessage(false, "Je bloque sur la première phrase.")), state.messages)
            assertEquals("", viewModel.draft)
            assertEquals(7, state.remaining)
            // While the tutor is writing, nothing else leaves.
            viewModel.send("Encore moi")
            assertEquals(1, ai.requests.size)

            gate.complete("  Que veut dire « survoler », d'après vous ?  ")
            state = viewModel.state.value
            assertFalse(state.waiting)
            assertEquals(TutorMessage(true, "Que veut dire « survoler », d'après vous ?"), state.messages.last())
            assertEquals(2, state.messages.size)

            val request = ai.requests.single()
            assertEquals(LlmRoute.CLOUD, request.route)
            assertTrue(request.system.orEmpty().contains(state.passage!!.text))
            assertEquals("Je bloque sur la première phrase.", request.prompt)
        }

    @Test
    fun `the next message carries the whole conversation`() =
        runTest {
            val viewModel = viewModelOf()
            viewModel.send("Un.")
            viewModel.send("Deux.")
            val second = ai.requests.last()
            assertEquals(listOf("Un.", "Que dit la première phrase, avec vos mots ?"), second.history.map { it.text })
            assertEquals("Deux.", second.prompt)
            assertEquals(ai.requests.first().system, second.system)
            assertEquals(4, viewModel.state.value.messages.size)
        }

    @Test
    fun `a message that gets no answer goes back to the field, with the reason`() =
        runTest {
            val viewModel = viewModelOf()
            viewModel.send("Un.")
            ai.answer = { throw LlmException(LlmFailure.NETWORK, "Pas de connexion.") }
            viewModel.send("Deux.")

            var state = viewModel.state.value
            assertFalse(state.waiting)
            assertEquals(2, state.messages.size)
            assertEquals("Deux.", viewModel.draft)
            assertEquals(TutorError("Pas de connexion.", needsSettings = false), state.error)
            assertEquals(7, state.remaining)

            // A key that is refused sends the person to the settings.
            ai.answer = { throw LlmException(LlmFailure.UNAUTHORIZED, "Clé refusée.") }
            viewModel.send()
            state = viewModel.state.value
            assertEquals(TutorError("Clé refusée.", needsSettings = true), state.error)
            assertEquals("Deux.", viewModel.draft)

            // Sending again once it works clears the error and goes on where the conversation was.
            ai.answer = { "Bien." }
            viewModel.send()
            state = viewModel.state.value
            assertNull(state.error)
            assertEquals(listOf("Un.", "Que dit la première phrase, avec vos mots ?", "Deux.", "Bien."), state.messages.map { it.text })
            assertEquals(listOf("Un.", "Que dit la première phrase, avec vos mots ?"), ai.requests.last().history.map { it.text })
        }

    @Test
    fun `an unexpected failure is reported without a reason of its own`() =
        runTest {
            val viewModel = viewModelOf()
            ai.answer = { error("boom") }
            viewModel.send("Un.")
            assertEquals(TutorError(null, needsSettings = false), viewModel.state.value.error)
            assertEquals("Un.", viewModel.draft)
            viewModel.dismissError()
            assertNull(viewModel.state.value.error)
        }

    @Test
    fun `the conversation ends at its limit, and a new one starts afresh on the same passage`() =
        runTest {
            val viewModel = viewModelOf(limit = 2)
            viewModel.send("Un.")
            assertFalse(viewModel.state.value.over)
            viewModel.send("Deux.")
            var state = viewModel.state.value
            assertTrue(state.over)
            assertEquals(0, state.remaining)
            assertTrue(ai.requests.last().prompt.contains("[Application :"))
            viewModel.send("Trois.")
            assertEquals(2, ai.requests.size)

            val passage = state.passage
            viewModel.restart()
            state = viewModel.state.value
            assertTrue(state.messages.isEmpty())
            assertEquals(2, state.remaining)
            assertFalse(state.over)
            assertEquals(passage, state.passage)
            viewModel.send("Encore.")
            assertTrue(ai.requests.last().history.isEmpty())
        }

    @Test
    fun `starting again while the tutor is writing drops the answer that was on its way`() =
        runTest {
            val gate = CompletableDeferred<String>()
            ai.answer = { gate.await() }
            val viewModel = viewModelOf()
            viewModel.send("Un.")
            viewModel.restart()
            gate.complete("Trop tard.")
            val state = viewModel.state.value
            assertTrue(state.messages.isEmpty())
            assertFalse(state.waiting)
            assertNull(state.error)
        }

    @Test
    fun `a missed question the tutor is opened on is offered, costs nothing until it is taken, and comes back after a restart`() =
        runTest {
            val opening = TutorOpening.of("  Que garde la mémoire de travail ?  ", "  Tout.  ")
            assertEquals(TutorOpening("Que garde la mémoire de travail ?", "Tout."), opening)
            val viewModel = TutorViewModel(ArticleId, 1, 1, graph.documents, ai, Tutor(ai), opening)
            assertEquals(opening, viewModel.state.value.opening)
            assertEquals(TutorPhase.READY, viewModel.state.value.phase)
            assertTrue(ai.requests.isEmpty())

            viewModel.send("Je n'ai pas su répondre à cette question.")
            assertEquals(1, ai.requests.size)
            viewModel.restart()
            assertEquals(opening, viewModel.state.value.opening)
            assertTrue(viewModel.state.value.messages.isEmpty())
        }

    @Test
    fun `an opening needs a question, keeps I do not know as no answer, and stays short`() {
        assertNull(TutorOpening.of(null, "Une réponse"))
        assertNull(TutorOpening.of("   ", "Une réponse"))
        assertEquals(TutorOpening("Pourquoi ?", null), TutorOpening.of("Pourquoi ?", null))
        assertEquals(TutorOpening("Pourquoi ?", null), TutorOpening.of("Pourquoi ?", "  "))
        val long = TutorOpening.of("q".repeat(900), "r".repeat(900))!!
        assertEquals(TutorOpening.MAX_CHARS, long.question.length)
        assertEquals(TutorOpening.MAX_CHARS, long.given?.length)
    }

    @Test
    fun `the field holds no more than a message may carry, and an empty message is not sent`() =
        runTest {
            val viewModel = TutorViewModel(ArticleId, 1, 2, graph.documents, ai, Tutor(ai, TutorLimits(maxMessageChars = 5)))
            viewModel.onDraft("abcdefgh")
            assertEquals("abcde", viewModel.draft)
            viewModel.onDraft("   ")
            viewModel.send()
            assertTrue(ai.requests.isEmpty())
            assertNotNull(viewModel.state.value.passage)
        }
}
