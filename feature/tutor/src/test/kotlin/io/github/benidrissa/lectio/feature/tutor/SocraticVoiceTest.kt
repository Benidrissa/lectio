package io.github.benidrissa.lectio.feature.tutor

import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.Dictation
import io.github.benidrissa.lectio.model.DictationEvent
import io.github.benidrissa.lectio.model.SpeechKind
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.tutor.SocraticTutor
import io.github.benidrissa.lectio.tutor.SocraticUnits
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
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

/** The voice of the Socratic tutor: its messages read aloud by the voices of the app, the reader's answer dictated into the field. */
@OptIn(ExperimentalCoroutinesApi::class)
class SocraticVoiceTest {
    private val graph = FakeGraph()
    private val ai = ScriptedAi(graph.ai)
    private val replies = ArrayDeque<String>()
    private var clock = 1_000L

    /** A recogniser that says which language it was asked to listen in, and gives what the test decides. */
    private class Listening(var events: List<DictationEvent>, override var available: Boolean = true) : Dictation {
        val languages = ArrayList<String>()
        var gate: CompletableDeferred<Unit>? = null

        override fun listen(language: String): Flow<DictationEvent> =
            flow {
                languages.add(language)
                for (event in events) {
                    if (event !is DictationEvent.Partial) gate?.await()
                    emit(event)
                }
            }
    }

    private val ears = Listening(listOf(DictationEvent.Partial("On gagne"), DictationEvent.Final("On gagne du temps")))

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        graph.ai.set(CloudReady)
        ai.answer = { replies.removeFirstOrNull() ?: "Poursuivons.\n[idée 1/3]" }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun TestScope.viewModelOf(dictation: Dictation = ears): SocraticViewModel {
        val voice = SocraticVoice(graph.audio, graph.voices, dictation, graph.settings, ArticleId, "Tuteur socratique")
        val viewModel = SocraticViewModel(ArticleId, graph.documents, ai, graph.socratic, SocraticTutor(ai), now = { clock++ }, cut = FineCut, voice = voice)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect { } }
        return viewModel
    }

    /** A chapter started: the tutor's first message is on screen. */
    private suspend fun TestScope.started(dictation: Dictation = ears): SocraticViewModel {
        val viewModel = viewModelOf(dictation)
        replies.add(FirstAnswer)
        viewModel.open(SocraticUnits.of(graph.documents.content(ArticleId), FineCut).first().key)
        viewModel.start()
        return viewModel
    }

    private suspend fun chooseFrenchVoice() = graph.voices.select("system:fr-fr-x-vlf-local")

    private fun ended() = graph.audio.set(graph.audio.state.value.copy(status = AudioStatus.ENDED))

    @Test
    fun `a message of the tutor is read aloud as the screen shows it, sentence by sentence, in its language`() =
        runTest {
            chooseFrenchVoice()
            val viewModel = started()
            assertTrue(viewModel.state.value.voice.available)
            assertNull(graph.audio.request)

            viewModel.speak(0)
            assertEquals(0, viewModel.state.value.voice.speaking)
            val request = graph.audio.request!!
            assertEquals("Tuteur socratique", request.title)
            assertEquals(ArticleId, request.documentId)
            assertEquals("fr", request.language)
            // What is said is what is shown: neither the plan nor the mark is ever spoken.
            assertEquals(
                listOf("Ce chapitre présente le survol.", "D'après vous, que gagne-t-on à ne lire qu'une partie des phrases ?"),
                request.items.map { it.text },
            )
            assertTrue(request.items.all { it.kind == SpeechKind.NOTICE && it.block == -1 })

            ended()
            assertNull(viewModel.state.value.voice.speaking)
            assertNull(viewModel.state.value.voice.speechProblem)
        }

    @Test
    fun `without a chosen voice it says so, and starts nothing`() =
        runTest {
            val viewModel = started()
            viewModel.speak(0)
            assertEquals(SpeechProblem.NO_VOICE, viewModel.state.value.voice.speechProblem)
            assertNull(viewModel.state.value.voice.speaking)
            assertNull(graph.audio.request)
            viewModel.dismissVoiceNotice()
            assertNull(viewModel.state.value.voice.speechProblem)
        }

    @Test
    fun `the reading stops on request, when a message is sent, and when the screen is left`() =
        runTest {
            chooseFrenchVoice()
            val viewModel = started()
            viewModel.speak(0)
            viewModel.stopSpeaking()
            assertNull(viewModel.state.value.voice.speaking)
            assertEquals(AudioStatus.IDLE, graph.audio.state.value.status)

            viewModel.speak(0)
            replies.add("Oui.\n[idée 2/3]")
            viewModel.onDraft("On gagne du temps")
            viewModel.send()
            assertNull(viewModel.state.value.voice.speaking)

            viewModel.speak(0)
            viewModel.onScreenLeft()
            assertNull(viewModel.state.value.voice.speaking)
            assertEquals(AudioStatus.IDLE, graph.audio.state.value.status)
        }

    @Test
    fun `the voice of this screen never stops the reading of a book that took the player since`() =
        runTest {
            chooseFrenchVoice()
            val viewModel = started()
            viewModel.speak(0)
            // The reader starts reading another document aloud: the player is no longer this screen's.
            graph.audio.set(graph.audio.state.value.copy(documentId = "un-autre-document", title = "Un autre livre", status = AudioStatus.PLAYING))
            assertNull(viewModel.state.value.voice.speaking)
            viewModel.onScreenLeft()
            assertEquals(AudioStatus.PLAYING, graph.audio.state.value.status)
            assertEquals("un-autre-document", graph.audio.state.value.documentId)
        }

    @Test
    fun `with reading aloud on, each new answer is read as it comes, and the choice is kept`() =
        runTest {
            chooseFrenchVoice()
            val viewModel = started()
            assertFalse(viewModel.state.value.voice.readAloud)
            assertNull(graph.audio.request)

            viewModel.toggleReadAloud()
            assertTrue(viewModel.state.value.voice.readAloud)
            assertTrue(graph.settings.current().socraticReadAloud)

            replies.add("C'est cela : on va plus vite. Et que retient-on, d'après vous ?\n[idée 2/3]")
            viewModel.onDraft("On gagne du temps")
            viewModel.send()
            assertEquals(2, viewModel.state.value.voice.speaking)
            assertEquals(listOf("C'est cela : on va plus vite.", "Et que retient-on, d'après vous ?"), graph.audio.request!!.items.map { it.text })

            // Another visit starts with the choice as it was left.
            assertTrue(viewModelOf().state.value.voice.readAloud)
            // Turning it off silences what is being read.
            viewModel.toggleReadAloud()
            assertNull(viewModel.state.value.voice.speaking)
            assertFalse(graph.settings.current().socraticReadAloud)
        }

    @Test
    fun `what is dictated goes into the field to be read again, and nothing is sent by the dictation`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            ears.gate = gate
            val viewModel = started()
            viewModel.onDraft("D'abord,")
            viewModel.dictate()
            // The words appear while the person speaks.
            assertTrue(viewModel.state.value.voice.listening)
            assertEquals("On gagne", viewModel.state.value.voice.partial)
            // The reader is spoken to in French: the recogniser listens in French.
            assertEquals(listOf("fr"), ears.languages)

            gate.complete(Unit)
            assertFalse(viewModel.state.value.voice.listening)
            assertEquals("D'abord, On gagne du temps", viewModel.draft)
            assertEquals(1, ai.requests.size)
            assertNull(viewModel.state.value.voice.dictationProblem)
        }

    @Test
    fun `stopping the dictation keeps what was heard`() =
        runTest {
            ears.gate = CompletableDeferred()
            val viewModel = started()
            viewModel.dictate()
            viewModel.stopDictation()
            assertFalse(viewModel.state.value.voice.listening)
            assertEquals("On gagne", viewModel.draft)
        }

    @Test
    fun `a dictation that hears nothing, or cannot run, says so and leaves the field as it was`() =
        runTest {
            val viewModel = started(Listening(listOf(DictationEvent.Final("  "))))
            viewModel.onDraft("Ma réponse")
            viewModel.dictate()
            assertEquals(DictationProblem.NOTHING_HEARD, viewModel.state.value.voice.dictationProblem)
            assertEquals("Ma réponse", viewModel.draft)

            val offline = started(Listening(listOf(DictationEvent.Failed(offlineMissing = true))))
            offline.dictate()
            assertEquals(DictationProblem.OFFLINE_PACK_MISSING, offline.state.value.voice.dictationProblem)
            assertFalse(offline.state.value.voice.listening)

            // A phone without any recogniser: the microphone is not offered, and asking for it does nothing.
            val none = started(Listening(emptyList(), available = false))
            assertFalse(none.state.value.voice.dictationAvailable)
            none.dictate()
            assertFalse(none.state.value.voice.listening)
        }

    @Test
    fun `the microphone and the voice never run together`() =
        runTest {
            chooseFrenchVoice()
            ears.gate = CompletableDeferred()
            val viewModel = started()
            viewModel.speak(0)
            viewModel.dictate()
            // The phone would hear itself: opening the microphone silences the voice.
            assertNull(viewModel.state.value.voice.speaking)
            assertEquals(AudioStatus.IDLE, graph.audio.state.value.status)
            assertTrue(viewModel.state.value.voice.listening)
            // And reading a message closes the microphone, keeping what was heard.
            viewModel.speak(0)
            assertFalse(viewModel.state.value.voice.listening)
            assertEquals("On gagne", viewModel.draft)
            assertEquals(0, viewModel.state.value.voice.speaking)
        }

    @Test
    fun `a message too short to tell its language is read in the language of the conversation`() =
        runTest {
            chooseFrenchVoice()
            // A reader with a voice for French and one for English: « the only language that has a voice » settles nothing.
            graph.voices.download("embedded:kokoro-en")
            graph.voices.select("embedded:kokoro-en")
            val viewModel = started()
            replies.add("Très bien. Pourquoi ?\n[idée 1/3]")
            viewModel.onDraft("On gagne du temps")
            viewModel.send()

            viewModel.speak(2)
            assertNull(viewModel.state.value.voice.speechProblem)
            assertEquals(2, viewModel.state.value.voice.speaking)
            assertEquals("fr", graph.audio.request!!.language)
            assertEquals(listOf("Très bien.", "Pourquoi ?"), graph.audio.request!!.items.map { it.text })
        }

    @Test
    fun `an answer that comes after the screen was left is not read aloud by itself`() =
        runTest {
            chooseFrenchVoice()
            val viewModel = started()
            viewModel.toggleReadAloud()
            val gate = CompletableDeferred<String>()
            ai.answer = { gate.await() }
            viewModel.onDraft("On gagne du temps")
            viewModel.send()
            // The phone is locked while the tutor is writing.
            viewModel.onScreenLeft()
            gate.complete("C'est cela : on va plus vite. Et que retient-on, d'après vous ?\n[idée 2/3]")
            assertEquals(3, viewModel.state.value.open!!.messages.size)
            assertNull(graph.audio.request)
            assertNull(viewModel.state.value.voice.speaking)

            // Back on the screen, the answer is there to be listened to, and the next ones are read again as they come.
            viewModel.onScreenShown()
            viewModel.speak(2)
            assertEquals(2, viewModel.state.value.voice.speaking)
        }

    @Test
    fun `a voice that says nothing for a long while is taken for stuck, unless the person paused it`() =
        runTest {
            chooseFrenchVoice()
            val viewModel = started()
            viewModel.speak(0)
            // Paused from the notification: the reading waits as long as the person does.
            graph.audio.pause()
            testScheduler.advanceTimeBy(300_000)
            testScheduler.runCurrent()
            assertEquals(0, viewModel.state.value.voice.speaking)

            graph.audio.play()
            testScheduler.advanceTimeBy(91_000)
            testScheduler.runCurrent()
            assertNull(viewModel.state.value.voice.speaking)
            assertEquals(SpeechProblem.FAILED, viewModel.state.value.voice.speechProblem)
            // The player is let go: the button does not say « Écouter » over a voice that is still held.
            assertEquals(AudioStatus.IDLE, graph.audio.state.value.status)
        }

    @Test
    fun `what went wrong with the voice does not follow into another chapter, and the microphone closes with the conversation`() =
        runTest {
            val viewModel = started()
            viewModel.speak(0)
            assertEquals(SpeechProblem.NO_VOICE, viewModel.state.value.voice.speechProblem)
            viewModel.close()
            assertNull(viewModel.state.value.voice.speechProblem)

            ears.gate = CompletableDeferred()
            viewModel.open(SocraticUnits.of(graph.documents.content(ArticleId), FineCut).first().key)
            viewModel.dictate()
            assertTrue(viewModel.state.value.voice.listening)
            // The key is withdrawn: the conversation leaves the screen, and so does the only button that stops the microphone.
            graph.ai.set(CloudReady.copy(cloudKeySet = false))
            assertEquals(SocraticPhase.NEEDS_CLOUD, viewModel.state.value.phase)
            assertFalse(viewModel.state.value.voice.listening)
        }

    @Test
    fun `a screen built without the voice offers none`() =
        runTest {
            val viewModel = SocraticViewModel(ArticleId, graph.documents, ai, graph.socratic, SocraticTutor(ai), cut = FineCut)
            assertFalse(viewModel.state.value.voice.available)
            viewModel.speak(0)
            viewModel.dictate()
            viewModel.toggleReadAloud()
            assertNull(graph.audio.request)
            assertFalse(viewModel.state.value.voice.readAloud)
        }
}
