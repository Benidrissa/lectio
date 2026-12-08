package io.github.benidrissa.lectio.feature.reader

import io.github.benidrissa.lectio.model.AudioAvailability
import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.VoiceEngine
import io.github.benidrissa.lectio.model.VoiceGender
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.model.VoiceStatus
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
import org.junit.Assert.assertNull
import org.junit.Test

/** The voice is chosen per language: what the reader does when the language of the document has no voice, or none is known. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReaderVoiceLanguageTest {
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

    private class Harness(
        testScope: TestScope,
        val graph: FakeGraph,
        scopes: MutableList<CoroutineScope>,
        documents: DocumentRepository = graph.documents,
    ) {
        private val scheduler = testScope.testScheduler
        private val dispatcher = StandardTestDispatcher(scheduler)
        val vm: ReaderViewModel

        init {
            val scope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes.add(it) }
            vm =
                ReaderViewModel(
                    Samples.ARTICLE_ID, null, null,
                    documents, graph.coach, graph.sessions, graph.questions, graph.audio, graph.voices, graph.pronunciation, graph.settings,
                    scopeOverride = scope, compute = dispatcher,
                )
            run()
        }

        val state: ReaderState get() = vm.state.value

        fun run(millis: Long = 0) {
            scheduler.advanceTimeBy(millis)
            scheduler.runCurrent()
        }

        fun clickAudio() {
            vm.onAudioClicked()
            run()
        }
    }

    private fun graphWith(language: String): FakeGraph {
        val graph = FakeGraph()
        graph.documents.all.value = graph.documents.all.value.map { if (it.id == Samples.ARTICLE_ID) it.copy(language = language) else it }
        return graph
    }

    private fun englishVoice() =
        VoiceInfo("system:en-us-x-test-local", VoiceEngine.SYSTEM, "Voix du téléphone (anglais)", "en", "en-US", VoiceGender.FEMALE, VoiceStatus.READY, recommended = true)

    private fun withVoicesFor(graph: FakeGraph, vararg languages: String) {
        if ("en" in languages) graph.voices.set(graph.voices.voices.value + englishVoice())
        runBlocking {
            if ("fr" in languages) graph.voices.select("system:fr-fr-x-vlf-local")
            if ("en" in languages) graph.voices.select("system:en-us-x-test-local")
        }
    }

    @Test
    fun aDocumentOfUnknownLanguageIsReadByTheOnlyChosenVoice() =
        vmTest {
            val graph = graphWith("und")
            withVoicesFor(graph, "fr")
            val h = Harness(this, graph, scopes)
            h.clickAudio()
            assertNotNull(graph.audio.request)
            assertEquals("fr", graph.audio.request?.language)
            assertNull(h.state.sheet)
        }

    @Test
    fun aDocumentInAnotherLanguageIsNeverReadByTheFrenchVoice() =
        vmTest {
            val graph = graphWith("en")
            withVoicesFor(graph, "fr")
            val h = Harness(this, graph, scopes)
            h.clickAudio()
            val sheet = h.state.sheet as ReaderSheet.NoVoice
            assertEquals("en", sheet.readiness.language)
            assertEquals(listOf("fr"), sheet.readiness.chosenLanguages)
            assertNull(graph.audio.request)
        }

    @Test
    fun withVoicesForTwoLanguagesAnUnknownLanguageMustBeSaidAndThenTheAudioStarts() =
        vmTest {
            val graph = graphWith("und")
            withVoicesFor(graph, "fr", "en")
            val h = Harness(this, graph, scopes)
            h.clickAudio()
            val sheet = h.state.sheet as ReaderSheet.NoVoice
            assertEquals(AudioAvailability.NEEDS_LANGUAGE, sheet.readiness.availability)
            assertEquals("", sheet.readiness.language)
            assertNull(graph.audio.request)

            h.vm.setUnknownDocumentLanguage("en")
            h.run()
            assertEquals("en", graph.documents.all.value.first { it.id == Samples.ARTICLE_ID }.language)
            assertEquals("en", h.state.document?.language)
            assertNull(h.state.sheet)
            assertEquals("en", graph.audio.request?.language)
        }

    @Test
    fun whenTheLanguageCannotBeSavedNothingChangesOnTheScreen() =
        vmTest {
            val graph = graphWith("und")
            withVoicesFor(graph, "fr", "en")
            val failing =
                object : DocumentRepository by graph.documents {
                    override suspend fun setLanguage(id: String, language: String) = throw IllegalStateException("the write failed")
                }
            val h = Harness(this, graph, scopes, failing)
            h.clickAudio()
            assertEquals(AudioAvailability.NEEDS_LANGUAGE, (h.state.sheet as ReaderSheet.NoVoice).readiness.availability)

            h.vm.setUnknownDocumentLanguage("en")
            h.run()
            assertEquals("und", h.state.document?.language)
            assertEquals("und", graph.documents.all.value.first { it.id == Samples.ARTICLE_ID }.language)
            assertEquals(AudioAvailability.NEEDS_LANGUAGE, (h.state.sheet as ReaderSheet.NoVoice).readiness.availability)
            assertNull(graph.audio.request)
        }

    @Test
    fun aLanguageTheImportRecognisedIsNeverOverwritten() =
        vmTest {
            // An English document and a French voice: the French voice must not come to read it, by any path.
            val graph = graphWith("en")
            withVoicesFor(graph, "fr")
            val h = Harness(this, graph, scopes)
            h.clickAudio()
            assertNull(graph.audio.request)
            h.vm.setUnknownDocumentLanguage("fr")
            h.run()
            assertEquals("en", graph.documents.all.value.first { it.id == Samples.ARTICLE_ID }.language)
            assertEquals("en", h.state.document?.language)
            assertNull(graph.audio.request)
            assertEquals("en", (h.state.sheet as ReaderSheet.NoVoice).readiness.language)
        }

    @Test
    fun aVoiceAlreadyReadingADocumentOfUnknownLanguageStartsAgainInTheLanguageOfItsVoice() =
        vmTest {
            // The reader is opened while the voice reads the document: nothing was asked on this screen, and switching the skim
            // mode starts the voice again. The language must be the one of the only chosen voice, not "und".
            val graph = graphWith("und")
            withVoicesFor(graph, "fr")
            graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = Samples.ARTICLE_ID, block = 4, sentence = 0))
            val h = Harness(this, graph, scopes)
            assertNull(graph.audio.request)
            h.vm.toggleSkim()
            h.run()
            assertEquals("fr", graph.audio.request?.language)
            assertEquals(true, graph.audio.request?.skim)
        }

    @Test
    fun aDocumentInAKnownLanguageIsSentToTheVoiceAsItIsStored() =
        vmTest {
            val graph = graphWith("fr")
            withVoicesFor(graph, "fr", "en")
            val h = Harness(this, graph, scopes)
            h.clickAudio()
            assertEquals("fr", graph.audio.request?.language)
            assertNull(h.state.sheet)
        }

    @Test
    fun aPlayerWithoutVoiceDoesNotReplaceASheetThatIsOpen() =
        vmTest {
            val graph = graphWith("en")
            withVoicesFor(graph, "fr")
            val h = Harness(this, graph, scopes)
            h.vm.openDisplaySheet()
            graph.audio.set(AudioState(status = AudioStatus.ERROR, documentId = Samples.ARTICLE_ID, error = AudioError.NO_VOICE))
            h.run()
            assertEquals(ReaderSheet.Display, h.state.sheet)
            assertEquals(ReaderNotice.AUDIO_FAILED, h.state.notice)
        }

    @Test
    fun aPlayerWithoutVoiceNamesTheLanguageThatHasNone() =
        vmTest {
            val graph = graphWith("en")
            withVoicesFor(graph, "fr")
            val h = Harness(this, graph, scopes)
            graph.audio.set(AudioState(status = AudioStatus.ERROR, documentId = Samples.ARTICLE_ID, error = AudioError.NO_VOICE))
            h.run()
            val sheet = h.state.sheet as ReaderSheet.NoVoice
            assertEquals("en", sheet.readiness.language)
            assertEquals(listOf("fr"), sheet.readiness.chosenLanguages)
        }

    @Test
    fun aPlayerWithoutVoiceSaysWhatIsReallyMissing() =
        vmTest {
            // A ready voice exists but nobody accepted it: that is a listen-and-accept, not a download.
            val graph = graphWith("fr")
            val h = Harness(this, graph, scopes)
            graph.audio.set(AudioState(status = AudioStatus.ERROR, documentId = Samples.ARTICLE_ID, error = AudioError.NO_VOICE))
            h.run()
            val sheet = h.state.sheet as ReaderSheet.NoVoice
            assertEquals(AudioAvailability.NEEDS_VALIDATION, sheet.readiness.availability)
            assertEquals("fr", sheet.readiness.language)
        }
}
