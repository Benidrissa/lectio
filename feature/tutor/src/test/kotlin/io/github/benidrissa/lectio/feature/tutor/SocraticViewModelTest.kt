package io.github.benidrissa.lectio.feature.tutor

import io.github.benidrissa.lectio.model.AiPreference
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.DocumentSocratic
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmUsage
import io.github.benidrissa.lectio.model.SocraticChapter
import io.github.benidrissa.lectio.model.SocraticSpeaker
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.tutor.SocraticCut
import io.github.benidrissa.lectio.tutor.SocraticLimits
import io.github.benidrissa.lectio.tutor.SocraticTutor
import io.github.benidrissa.lectio.tutor.SocraticUnits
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

/** The sample article is a few hundred words: cut finely, it gives several chapters to work with. */
internal val FineCut = SocraticCut(maxWords = 100, smallWords = 40, minWords = 15, sliceWords = 60)

internal const val FirstAnswer =
    "<plan>\n1. Survoler, c'est ne lire qu'une partie des phrases.\n2. Le survol aide à retenir les idées importantes.\n3. Il n'aide pas à retenir les détails.\n</plan>\n" +
        "Ce chapitre présente le survol. D'après vous, que gagne-t-on à ne lire qu'une partie des phrases ?\n[idée 1/3]"

@OptIn(ExperimentalCoroutinesApi::class)
class SocraticViewModelTest {
    private val graph = FakeGraph()
    private val ai = ScriptedAi(graph.ai)
    private val replies = ArrayDeque<String>()
    private var clock = 1_000L

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        graph.ai.set(CloudReady)
        // What the test lined up, in order; after that, an answer that changes nothing (a failure of the service comes after it).
        ai.answer = { replies.removeFirstOrNull() ?: "Poursuivons.\n[idée 1/3]" }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun TestScope.viewModelOf(documentId: String = ArticleId, limit: Int = 60): SocraticViewModel {
        val tutor = SocraticTutor(ai, SocraticLimits(maxReaderMessages = limit), phoneOnly = { graph.ai.status.value.preference == AiPreference.LOCAL_ONLY })
        val viewModel = SocraticViewModel(documentId, graph.documents, ai, graph.socratic, tutor, now = { clock++ }, cut = FineCut)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect { } }
        return viewModel
    }

    private suspend fun units() = SocraticUnits.of(graph.documents.content(ArticleId), FineCut)

    private suspend fun kept() = graph.socratic.read(ArticleId)

    @Test
    fun `opens on the chapters of the document, all to do, with nothing sent`() =
        runTest {
            val viewModel = viewModelOf()
            val state = viewModel.state.value
            val units = units()
            assertTrue("the sample gives several chapters", units.size >= 3)
            assertEquals(SocraticPhase.READY, state.phase)
            assertEquals(units.map { it.key }, state.chapters.map { it.unit.key })
            assertTrue(state.chapters.all { it.status == ChapterStatus.NEW })
            assertEquals(units.first().key, state.proposed?.unit?.key)
            assertNull(state.open)
            assertEquals(0, state.done)
            // Opening the screen, and opening a chapter, cost nothing: the model is asked only when the person starts.
            viewModel.open(units.first().key)
            assertEquals(ChapterStatus.NEW, viewModel.state.value.open?.status)
            assertTrue(ai.requests.isEmpty())
            assertEquals(DocumentSocratic(), kept())
        }

    @Test
    fun `without the online model it says what it needs, and never sends anything under phone only`() =
        runTest {
            graph.ai.set(AiStatus(localSupported = true))
            val viewModel = viewModelOf()
            assertEquals(SocraticPhase.NEEDS_CLOUD, viewModel.state.value.phase)
            viewModel.open(units().first().key)
            viewModel.start()
            assertTrue(ai.requests.isEmpty())

            graph.ai.set(CloudReady)
            assertEquals(SocraticPhase.READY, viewModel.state.value.phase)

            // A key and the agreement are there, but the person chose the phone alone: this tutor does not run.
            graph.ai.set(CloudReady.copy(preference = AiPreference.LOCAL_ONLY))
            assertEquals(SocraticPhase.PHONE_ONLY, viewModel.state.value.phase)
            viewModel.start()
            assertTrue(ai.requests.isEmpty())
        }

    @Test
    fun `starting a chapter has the tutor plan it and speak first, and the conversation is kept as it was held`() =
        runTest {
            val viewModel = viewModelOf()
            val unit = units().first()
            replies.add(FirstAnswer)
            viewModel.open(unit.key)
            viewModel.start()

            val open = viewModel.state.value.open!!
            assertEquals(ChapterStatus.STARTED, open.status)
            // The plan and the mark stay out of sight.
            assertEquals(listOf(TutorMessage(true, "Ce chapitre présente le survol. D'après vous, que gagne-t-on à ne lire qu'une partie des phrases ?")), open.messages)
            assertEquals(1, open.idea)
            assertEquals(3, open.ideas)
            assertFalse(open.waiting)

            val request = ai.requests.single()
            assertTrue(request.system.orEmpty().contains("<chapitre"))
            assertTrue(request.prompt.startsWith("[Application : début de la séance sur ce chapitre."))
            assertTrue(request.history.isEmpty())

            val chapter = kept().chapters.getValue(unit.key)
            assertEquals(listOf(SocraticSpeaker.APP, SocraticSpeaker.TUTOR), chapter.turns.map { it.speaker })
            assertEquals(FirstAnswer, chapter.turns[1].text)
            assertFalse(chapter.done)
            assertTrue(chapter.updatedAt >= 1_000)
            assertEquals(1, kept().requests)
            // The list says so when the person comes back to it.
            viewModel.close()
            val row = viewModel.state.value.chapters.first()
            assertEquals(ChapterStatus.STARTED, row.status)
            assertEquals(1, row.idea)
            assertEquals(3, row.ideas)
        }

    @Test
    fun `a message of the reader goes with where the work stands, and the answer moves the work on`() =
        runTest {
            val viewModel = viewModelOf()
            val unit = units().first()
            replies.add(FirstAnswer)
            replies.add("C'est cela : on va plus vite. Et que retient-on, d'après vous ?\n[idée 2/3]")
            viewModel.open(unit.key)
            viewModel.start()
            viewModel.onDraft("  On gagne du temps  ")
            viewModel.send()

            assertEquals("", viewModel.draft)
            val open = viewModel.state.value.open!!
            assertEquals(3, open.messages.size)
            assertEquals(TutorMessage(false, "On gagne du temps"), open.messages[1])
            assertEquals("C'est cela : on va plus vite. Et que retient-on, d'après vous ?", open.messages[2].text)
            assertEquals(2, open.idea)

            val request = ai.requests.last()
            // The conversation goes again as it was held, then the new message with the app's line under it.
            assertEquals(listOf(false, true), request.history.map { it.fromModel })
            assertEquals(FirstAnswer, request.history[1].text)
            assertTrue(request.prompt.startsWith("On gagne du temps\n\n[Application : idée en cours 1/3 : « Survoler, c'est ne lire qu'une partie des phrases. »."))
            assertEquals(ai.requests.first().system, request.system)

            val turns = kept().chapters.getValue(unit.key).turns
            assertEquals(listOf(SocraticSpeaker.APP, SocraticSpeaker.TUTOR, SocraticSpeaker.READER, SocraticSpeaker.TUTOR), turns.map { it.speaker })
            assertEquals("On gagne du temps", turns[2].text)
            assertTrue(turns[2].app.startsWith("[Application : idée en cours 1/3"))
        }

    @Test
    fun `a message that gets no answer goes back to the field and nothing is kept of it`() =
        runTest {
            val viewModel = viewModelOf()
            val unit = units().first()
            replies.add(FirstAnswer)
            viewModel.open(unit.key)
            viewModel.start()
            graph.ai.failure = LlmException(LlmFailure.NETWORK, "Le service est injoignable.")
            viewModel.onDraft("On gagne du temps")
            viewModel.send()

            val open = viewModel.state.value.open!!
            assertEquals("On gagne du temps", viewModel.draft)
            assertEquals(1, open.messages.size)
            assertEquals("Le service est injoignable.", open.error?.message)
            assertFalse(open.error!!.needsSettings)
            assertFalse(open.waiting)
            assertEquals(2, kept().chapters.getValue(unit.key).turns.size)

            viewModel.dismissError()
            assertNull(viewModel.state.value.open?.error)
            // It can be sent again once the service is back.
            graph.ai.failure = null
            replies.add("Oui.\n[idée 2/3]")
            viewModel.send()
            assertEquals(3, viewModel.state.value.open!!.messages.size)
        }

    @Test
    fun `a chapter that could not start stays to do, with the reason`() =
        runTest {
            val viewModel = viewModelOf()
            val unit = units().first()
            graph.ai.failure = LlmException(LlmFailure.UNAUTHORIZED, "La clé d'API est refusée.")
            viewModel.open(unit.key)
            viewModel.start()
            val open = viewModel.state.value.open!!
            assertEquals(ChapterStatus.NEW, open.status)
            assertTrue(open.error!!.needsSettings)
            assertTrue(open.messages.isEmpty())
            assertEquals(DocumentSocratic(), kept())
        }

    @Test
    fun `the tutor closes the chapter with its mark, and the next chapter opens on what was concluded`() =
        runTest {
            val viewModel = viewModelOf()
            val units = units()
            replies.add(FirstAnswer)
            replies.add("Vous tenez l'idée du survol. Les détails restent à revoir.\n[chapitre terminé]")
            viewModel.open(units[0].key)
            viewModel.start()
            viewModel.onDraft("On retient l'essentiel, pas les détails")
            viewModel.send()

            val open = viewModel.state.value.open!!
            assertEquals(ChapterStatus.DONE, open.status)
            assertEquals(units[1].key, open.next)
            assertTrue(kept().chapters.getValue(units[0].key).done)
            // Nothing more is sent on a closed chapter.
            viewModel.onDraft("Encore une question")
            viewModel.send()
            assertEquals(2, ai.requests.size)

            viewModel.close()
            val state = viewModel.state.value
            assertEquals(1, state.done)
            assertEquals(ChapterStatus.DONE, state.chapters[0].status)
            assertEquals(units[1].key, state.proposed?.unit?.key)

            // The next chapter is told what was concluded, and opens on a recall of the chapter just worked.
            replies.add("<plan>\n1. Une idée.\n</plan>\nAvant de continuer : que retenez-vous du survol ?\n[idée 1/1]")
            viewModel.open(units[1].key)
            viewModel.draftShouldBeEmpty()
            viewModel.start()
            val opening = ai.requests.last().prompt
            assertTrue(opening.contains("Vous tenez l'idée du survol. Les détails restent à revoir."))
            assertTrue(opening.contains("question de rappel, de mémoire"))
            assertFalse(opening.contains("[chapitre terminé]"))
        }

    private fun SocraticViewModel.draftShouldBeEmpty() = assertEquals("", draft)

    @Test
    fun `the person can end a chapter before its plan is through`() =
        runTest {
            val viewModel = viewModelOf()
            val unit = units().first()
            replies.add(FirstAnswer)
            // The tutor forgets its mark: the chapter is closed all the same, because the person asked for it.
            replies.add("Vous tenez la première idée. Les deux autres restent à voir.")
            viewModel.open(unit.key)
            viewModel.start()
            viewModel.finish()

            assertEquals(ChapterStatus.DONE, viewModel.state.value.open?.status)
            assertTrue(ai.requests.last().prompt.contains("veut terminer ce chapitre maintenant"))
            val chapter = kept().chapters.getValue(unit.key)
            assertTrue(chapter.done)
            assertEquals(listOf(SocraticSpeaker.APP, SocraticSpeaker.TUTOR, SocraticSpeaker.APP, SocraticSpeaker.TUTOR), chapter.turns.map { it.speaker })
            // The app's own messages are never shown.
            assertEquals(2, viewModel.state.value.open!!.messages.size)
        }

    @Test
    fun `starting a chapter again forgets its conversation, with a date that carries to the other devices`() =
        runTest {
            val viewModel = viewModelOf()
            val unit = units().first()
            replies.add(FirstAnswer)
            viewModel.open(unit.key)
            viewModel.start()
            val before = kept().chapters.getValue(unit.key).updatedAt
            viewModel.restart()

            val open = viewModel.state.value.open!!
            assertEquals(ChapterStatus.NEW, open.status)
            assertTrue(open.messages.isEmpty())
            val chapter = kept().chapters.getValue(unit.key)
            assertTrue(chapter.turns.isEmpty())
            assertTrue(chapter.updatedAt > before)
            // What the erased talk cost stays counted.
            assertEquals(1, chapter.requests)
            assertEquals(ChapterStatus.NEW, viewModel.state.value.chapters.first().status)
        }

    @Test
    fun `a conversation is taken up where it was left when the screen is opened again`() =
        runTest {
            val unit = units().first()
            replies.add(FirstAnswer)
            viewModelOf().apply {
                open(unit.key)
                start()
            }
            val again = viewModelOf()
            assertEquals(ChapterStatus.STARTED, again.state.value.chapters.first().status)
            again.open(unit.key)
            val open = again.state.value.open!!
            assertEquals(ChapterStatus.STARTED, open.status)
            assertEquals(1, open.messages.size)
            assertEquals(1, open.idea)
            // Taking it up costs nothing.
            assertEquals(1, ai.requests.size)
        }

    @Test
    fun `a conversation kept for another text under the same blocks is not taken up`() =
        runTest {
            val unit = units().first()
            replies.add(FirstAnswer)
            viewModelOf().apply {
                open(unit.key)
                start()
            }
            // The document was imported again and its text changed: what was said was about another text.
            graph.socratic.update(ArticleId) { all -> all.copy(chapters = all.chapters.mapValues { (_, chapter) -> chapter.copy(text = chapter.text + 1) }) }
            val again = viewModelOf()
            // The list does not say « en cours » for a chapter that would open as new.
            assertEquals(ChapterStatus.NEW, again.state.value.chapters.first().status)
            assertEquals(unit.key, again.state.value.proposed?.unit?.key)
            again.open(unit.key)
            assertEquals(ChapterStatus.NEW, again.state.value.open?.status)
            assertTrue(again.state.value.open!!.messages.isEmpty())
        }

    @Test
    fun `what the service says each answer used adds up to what the document has cost`() =
        runTest {
            graph.ai.model = "claude-opus-5-5"
            graph.ai.usage = LlmUsage(inputTokens = 1_000, outputTokens = 500, cacheReadTokens = 0, cacheWriteTokens = 20_000)
            val viewModel = viewModelOf()
            val unit = units().first()
            replies.add(FirstAnswer)
            replies.add("Oui.\n[idée 2/3]")
            viewModel.open(unit.key)
            viewModel.start()
            // 1 000 × 4 $ + 20 000 × 5 $ + 500 × 20 $, per million tokens.
            assertEquals(0.114, viewModel.state.value.spentUsd, 1e-9)
            graph.ai.usage = LlmUsage(inputTokens = 100, outputTokens = 300, cacheReadTokens = 21_000, cacheWriteTokens = 400)
            viewModel.onDraft("On gagne du temps")
            viewModel.send()
            // The chapter is read back from the cache: 100 × 4 $ + 400 × 5 $ + 21 000 × 0,20 $ + 300 × 20 $.
            assertEquals(0.114 + 0.0126, viewModel.state.value.spentUsd, 1e-9)
            assertEquals(0.1266, kept().spentUsd, 1e-9)
            assertEquals(2, kept().requests)
        }

    @Test
    fun `one answer at a time, whatever chapter is on screen, and an answer that comes after the person went back is kept`() =
        runTest {
            val gate = CompletableDeferred<String>()
            ai.answer = { gate.await() }
            val viewModel = viewModelOf()
            val units = units()
            val unit = units.first()
            viewModel.open(unit.key)
            viewModel.start()
            assertTrue(viewModel.state.value.open!!.waiting)
            assertEquals(unit.key, viewModel.state.value.pending)
            // A second touch on the same button sends nothing more.
            viewModel.start()
            assertEquals(1, ai.requests.size)

            // Back to the list, then into another chapter: it can be looked at, but nothing leaves until the answer has come.
            viewModel.close()
            assertNull(viewModel.state.value.open)
            assertEquals(ChapterStatus.STARTED, viewModel.state.value.chapters.first().status)
            viewModel.open(units[1].key)
            assertTrue(viewModel.state.value.busyElsewhere)
            assertFalse(viewModel.state.value.open!!.waiting)
            viewModel.start()
            assertEquals(1, ai.requests.size)

            // Back into the first chapter: it shows that the tutor is writing, not the page that offers to start it again.
            viewModel.open(unit.key)
            val waiting = viewModel.state.value.open!!
            assertTrue(waiting.waiting)
            assertEquals(ChapterStatus.STARTED, waiting.status)
            assertFalse(viewModel.state.value.busyElsewhere)
            viewModel.start()
            assertEquals(1, ai.requests.size)

            viewModel.close()
            gate.complete(FirstAnswer)
            assertNotNull(kept().chapters[unit.key])
            assertEquals(1, kept().requests)
            val state = viewModel.state.value
            assertEquals(ChapterStatus.STARTED, state.chapters.first().status)
            assertEquals(1, state.chapters.first().idea)
            assertNull(state.open)
            assertNull(state.pending)
            // Now the other chapter can start.
            ai.answer = { FirstAnswer }
            viewModel.open(units[1].key)
            assertFalse(viewModel.state.value.busyElsewhere)
            viewModel.start()
            assertEquals(2, ai.requests.size)
        }

    @Test
    fun `a message waiting for its answer is still shown when the chapter is opened again`() =
        runTest {
            val viewModel = viewModelOf()
            val unit = units().first()
            replies.add(FirstAnswer)
            viewModel.open(unit.key)
            viewModel.start()
            val gate = CompletableDeferred<String>()
            ai.answer = { gate.await() }
            viewModel.onDraft("On gagne du temps")
            viewModel.send()
            viewModel.close()
            viewModel.open(unit.key)
            val open = viewModel.state.value.open!!
            assertTrue(open.waiting)
            assertEquals(listOf(true, false), open.messages.map { it.fromTutor })
            assertEquals("On gagne du temps", open.messages.last().text)
            gate.complete("Oui.\n[idée 2/3]")
            assertEquals(3, viewModel.state.value.open!!.messages.size)
            assertFalse(viewModel.state.value.open!!.waiting)
        }

    @Test
    fun `the last message a chapter allows closes it, whether or not the tutor writes its mark`() =
        runTest {
            val viewModel = viewModelOf(limit = 2)
            val unit = units().first()
            replies.add(FirstAnswer)
            replies.add("Oui.\n[idée 2/3]")
            // No mark at the end of the last answer: the chapter is closed all the same, and the field does not stay open on nothing.
            replies.add("Vous tenez les deux premières idées. La troisième reste à voir.")
            viewModel.open(unit.key)
            viewModel.start()
            viewModel.onDraft("On gagne du temps")
            viewModel.send()
            assertEquals(ChapterStatus.STARTED, viewModel.state.value.open?.status)
            viewModel.onDraft("L'essentiel")
            viewModel.send()
            assertTrue(ai.requests.last().prompt.contains("dernier message de cette conversation"))
            assertEquals(ChapterStatus.DONE, viewModel.state.value.open?.status)
            assertTrue(kept().chapters.getValue(unit.key).done)
        }

    @Test
    fun `a document that is gone, or holds no text, says so`() =
        runTest {
            assertEquals(SocraticPhase.MISSING, viewModelOf("un-document-qui-n-existe-pas").state.value.phase)
            assertTrue(ai.requests.isEmpty())
        }

    @Test
    fun `a chapter kept by another device shows as it is in the list`() =
        runTest {
            val units = units()
            graph.socratic.update(ArticleId) {
                DocumentSocratic(chapters = mapOf(units[1].key to SocraticChapter(turns = emptyList(), updatedAt = 5, spentUsd = 0.5, requests = 4)))
            }
            val viewModel = viewModelOf()
            // A chapter that was started again elsewhere and holds nothing is a chapter to do.
            assertTrue(viewModel.state.value.chapters.all { it.status == ChapterStatus.NEW })
            assertEquals(0.5, viewModel.state.value.spentUsd, 1e-9)
        }
}
