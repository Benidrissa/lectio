package io.github.benidrissa.lectio.feature.reader

import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.AudioController
import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.AudioRequest
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The voice follows the language of the text on screen: it reads the translation while the translation is what is displayed. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReaderTranslatedVoiceTest {
    private val scopes = ArrayList<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    private fun vmTest(body: suspend TestScope.() -> Unit): TestResult =
        runTest {
            try {
                body()
            } finally {
                scopes.forEach { it.cancel() }
                scopes.clear()
            }
        }

    private inner class Harness(
        testScope: TestScope,
        val graph: FakeGraph,
        private val sessionId: Long? = null,
        private val audio: AudioController = graph.audio,
    ) {
        private val scheduler = testScope.testScheduler
        private val dispatcher = StandardTestDispatcher(scheduler)
        val vm: ReaderViewModel

        init {
            vm = newViewModel()
        }

        fun newViewModel(): ReaderViewModel {
            val scope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes.add(it) }
            return ReaderViewModel(
                Samples.ARTICLE_ID, sessionId, null,
                graph.documents, graph.coach, graph.sessions, graph.questions, audio, graph.voices, graph.pronunciation, graph.settings,
                translator = graph.translator, ai = graph.ai,
                scopeOverride = scope, compute = dispatcher,
            ).also {
                run()
                it.setInFront(true)
                run()
            }
        }

        var current: ReaderViewModel = vm
        val state: ReaderState get() = current.state.value

        fun run(millis: Long = 0) {
            scheduler.advanceTimeBy(millis)
            scheduler.runCurrent()
        }

        fun clickAudio() {
            current.onAudioClicked()
            run()
        }

        fun display(display: TranslationDisplay) {
            runBlocking { graph.translator.setDisplay(Samples.ARTICLE_ID, display) }
            run()
        }
    }

    private fun englishGraph(display: TranslationDisplay, vararg voices: String): FakeGraph {
        val graph = FakeGraph()
        graph.documents.all.value = graph.documents.all.value.map { if (it.id == Samples.ARTICLE_ID) it.copy(language = "en") else it }
        graph.settings.state.value = graph.settings.state.value.copy(hintsSeen = graph.settings.state.value.hintsSeen + AppSettings.HINT_TRANSLATION_NOTE)
        runBlocking {
            graph.translator.setDisplay(Samples.ARTICLE_ID, display)
            if ("fr" in voices) graph.voices.select("system:fr-fr-x-vlf-local")
            if ("en" in voices) {
                val english =
                    io.github.benidrissa.lectio.model.VoiceInfo(
                        "system:en-us-x-test-local", io.github.benidrissa.lectio.model.VoiceEngine.SYSTEM, "Voix du téléphone (anglais)", "en", "en-US",
                        io.github.benidrissa.lectio.model.VoiceGender.FEMALE, io.github.benidrissa.lectio.model.VoiceStatus.READY, recommended = true,
                    )
                graph.voices.set(graph.voices.voices.value + english)
                graph.voices.select(english.id)
            }
        }
        return graph
    }

    private fun Harness.sourceItems() = graph.coach.speech(state.content!!, "en", false, emptyList(), 0)

    @Test
    fun theTranslationDisplayedMakesTheVoiceReadItInTheTargetLanguage() =
        vmTest {
            val h = Harness(this, englishGraph(TranslationDisplay.TRANSLATION, "fr"))
            h.run()
            h.clickAudio()
            val request = h.graph.audio.request
            assertNotNull(request)
            assertEquals("fr", request!!.language)
            assertNotNull(request.source)
            assertTrue(h.graph.audio.state.value.translated)
            assertEquals(h.sourceItems().map { it.block to it.sentence }, request.items.map { it.block to it.sentence })
        }

    @Test
    fun theOriginalAndBothKeepTheVoiceOnTheDocument() =
        vmTest {
            for (display in listOf(TranslationDisplay.ORIGINAL, TranslationDisplay.BOTH)) {
                val h = Harness(this, englishGraph(display, "en"))
                h.run()
                h.clickAudio()
                val request = h.graph.audio.request
                assertNotNull(request)
                assertEquals("en", request!!.language)
                assertNull(request.source)
            }
        }

    @Test
    fun withOnlyAnEnglishVoiceTheTranslationAsksForTheTargetLanguage() =
        vmTest {
            val h = Harness(this, englishGraph(TranslationDisplay.TRANSLATION, "en"))
            h.run()
            h.clickAudio()
            val sheet = h.state.sheet as ReaderSheet.NoVoice
            assertEquals("fr", sheet.readiness.language)
            assertNull(h.graph.audio.request)
        }

    @Test
    fun changingTheDisplayWhileTheVoiceIsOnRestartsItInTheNewLanguageAtTheSpokenPlace() =
        vmTest {
            val h = Harness(this, englishGraph(TranslationDisplay.ORIGINAL, "fr", "en"))
            h.run()
            h.clickAudio()
            val first = h.graph.audio.request
            assertEquals("en", first?.language)
            val target = first!!.items.indexOfFirst { it.sentence >= 1 }
            h.graph.audio.seekTo(target)
            h.run()
            val place = first.items[target]

            h.display(TranslationDisplay.TRANSLATION)
            val second = h.graph.audio.request!!
            assertNotSame(first, second)
            assertEquals("fr", second.language)
            assertNotNull(second.source)
            assertEquals(place.block to place.sentence, second.items[second.startIndex].let { it.block to it.sentence })

            h.display(TranslationDisplay.ORIGINAL)
            val third = h.graph.audio.request!!
            assertNotSame(second, third)
            assertEquals("en", third.language)
            assertNull(third.source)
        }

    @Test
    fun aPausedVoiceChangesLanguageAndStaysPaused() =
        vmTest {
            val h = Harness(this, englishGraph(TranslationDisplay.ORIGINAL, "fr", "en"))
            h.run()
            h.clickAudio()
            h.graph.audio.pause()
            h.run()
            h.display(TranslationDisplay.TRANSLATION)
            assertEquals("fr", h.graph.audio.request?.language)
            assertEquals(AudioStatus.PAUSED, h.graph.audio.state.value.status)
        }

    @Test
    fun aVoiceThatThePlanStartsByItselfReadsTheDisplayedTranslationFromItsFirstRequest() =
        vmTest {
            val graph = englishGraph(TranslationDisplay.TRANSLATION, "fr", "en")
            val languages = ArrayList<String>()
            val counting =
                object : AudioController by graph.audio {
                    override fun start(request: AudioRequest) {
                        languages.add(request.language)
                        graph.audio.start(request)
                    }
                }
            val h = Harness(this, graph, sessionId = graph.startSession(ReadingPlan(listen = true)), audio = counting)
            h.run(2_000)
            // One request, in the language of the translation: the voice did not start on the original to start again.
            assertEquals(listOf("fr"), languages)
            assertNotNull(graph.audio.request?.source)
        }

    @Test
    fun aVoiceStoppedByTheTranslationTakesUpAtTheSentenceItHadReached() =
        vmTest {
            val h = Harness(this, englishGraph(TranslationDisplay.TRANSLATION, "fr"))
            h.run()
            h.clickAudio()
            val first = h.graph.audio.request!!
            val target = first.items.indexOfLast { it.sentence >= 1 }
            h.graph.audio.seekTo(target)
            h.run()
            val place = first.items[target]
            h.graph.audio.set(
                AudioState(status = AudioStatus.ERROR, documentId = Samples.ARTICLE_ID, error = AudioError.TRANSLATION_STOPPED, translated = true),
            )
            h.run()
            h.clickAudio()
            val second = h.graph.audio.request!!
            assertNotSame(first, second)
            assertEquals(place.block to place.sentence, second.items[second.startIndex].let { it.block to it.sentence })

            // Stopped again, the person goes elsewhere in the text: the voice then starts from what they look at.
            h.graph.audio.set(
                AudioState(status = AudioStatus.ERROR, documentId = Samples.ARTICLE_ID, error = AudioError.TRANSLATION_STOPPED, translated = true),
            )
            h.run()
            assertEquals(ReaderNotice.VOICE_WAITS_TRANSLATION, h.state.notice)
            h.current.onUserScrolled()
            h.current.onViewport(0, 3)
            h.clickAudio()
            val third = h.graph.audio.request!!
            assertEquals(0, third.startIndex)
            assertEquals(0, third.items.first().block)
        }

    @Test
    fun aVoiceStoppedBeforeItSaidAnythingStartsAgainFromWhatIsOnScreen() =
        vmTest {
            val h = Harness(this, englishGraph(TranslationDisplay.TRANSLATION, "fr"))
            h.run()
            h.clickAudio()
            val first = h.graph.audio.request!!
            h.graph.audio.seekTo(first.items.indexOfLast { it.sentence >= 1 })
            h.run()
            // The person stops the voice, goes elsewhere and starts it again; the translation cannot give even the first sentence.
            h.graph.audio.stop()
            h.run()
            h.current.onViewport(0, 3)
            h.clickAudio()
            h.graph.audio.set(
                AudioState(status = AudioStatus.ERROR, documentId = Samples.ARTICLE_ID, error = AudioError.TRANSLATION_STOPPED, translated = true),
            )
            h.run()
            h.clickAudio()
            val again = h.graph.audio.request!!
            // Not the sentence an earlier request had reached: what is on screen.
            assertEquals(0, again.startIndex)
            assertEquals(0, again.items.first().block)
        }

    @Test
    fun aReaderReopenedOnAVoiceThatAlreadyReadsTheTranslationDoesNotRestartIt() =
        vmTest {
            val h = Harness(this, englishGraph(TranslationDisplay.TRANSLATION, "fr"))
            h.run()
            h.clickAudio()
            val request = h.graph.audio.request
            assertNotNull(request?.source)
            h.current = h.newViewModel()
            h.run(1_000)
            assertSame(request, h.graph.audio.request)
        }

    @Test
    fun openingTheSearchDoesNotRestartTheVoice() =
        vmTest {
            val h = Harness(this, englishGraph(TranslationDisplay.TRANSLATION, "fr"))
            h.run()
            h.clickAudio()
            val request = h.graph.audio.request
            h.current.openSearch()
            h.run(1_000)
            assertSame(request, h.graph.audio.request)
            h.current.closeSearch()
            h.run(1_000)
            assertSame(request, h.graph.audio.request)
        }

    @Test
    fun aVoiceStoppedByTheTranslationSaysWhatHappened() =
        vmTest {
            val h = Harness(this, englishGraph(TranslationDisplay.TRANSLATION, "fr"))
            h.run()
            h.clickAudio()
            h.graph.audio.set(
                AudioState(status = AudioStatus.ERROR, documentId = Samples.ARTICLE_ID, error = AudioError.TRANSLATION_STOPPED, translated = true),
            )
            h.run()
            assertEquals(ReaderNotice.VOICE_WAITS_TRANSLATION, h.state.notice)
        }
}
