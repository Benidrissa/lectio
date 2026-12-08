package io.github.benidrissa.lectio.feature.reviews

import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.time.ZoneOffset

/** The voice of a spoken review follows the language of the document the way the reader does: a voice is chosen per language. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReviewsVoiceLanguageTest {
    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(graph: FakeGraph, documents: DocumentRepository = graph.documents): ReviewsViewModel =
        ReviewsViewModel(
            reviews = graph.reviews,
            documents = documents,
            questions = graph.questions,
            audio = graph.audio,
            voices = graph.voices,
            dictation = graph.dictation,
            audioTitle = "Révision",
            clock = { 1_700_000_000_000L },
            zone = { ZoneOffset.UTC },
        )

    /** A graph with due cards for the sample document, stored with [language]. */
    private fun graphWith(language: String): FakeGraph =
        FakeGraph().also { graph ->
            graph.reviews.seed(0)
            runBlocking { graph.documents.setLanguage(Samples.ARTICLE_ID, language) }
        }

    private fun chooseFrench(graph: FakeGraph) = runBlocking { graph.voices.select("system:fr-fr-x-vlf-local") }

    private fun chooseEnglish(graph: FakeGraph) =
        runBlocking {
            graph.voices.download("embedded:kokoro-en")
            graph.voices.select("embedded:kokoro-en")
        }

    private fun startVoiceReview(graph: FakeGraph): ReviewsViewModel {
        val vm = viewModel(graph)
        vm.setVoiceMode(true)
        vm.start()
        return vm
    }

    @Test
    fun `a french document with the french voice is spoken in french`() {
        val graph = graphWith("fr")
        chooseFrench(graph)
        val vm = startVoiceReview(graph)
        assertNull(vm.state.value.voiceNotice)
        assertEquals("fr", requireNotNull(graph.audio.request).language)
    }

    @Test
    fun `a document of unknown language is spoken with the only chosen voice`() {
        val graph = graphWith("und")
        chooseFrench(graph)
        val vm = startVoiceReview(graph)
        assertNull(vm.state.value.voiceNotice)
        assertEquals("fr", requireNotNull(graph.audio.request).language)
    }

    @Test
    fun `a document of unknown language with voices for two languages says the language is needed and speaks nothing`() {
        val graph = graphWith("und")
        chooseFrench(graph)
        chooseEnglish(graph)
        val vm = startVoiceReview(graph)
        assertEquals(VoiceNotice.LANGUAGE_UNKNOWN, vm.state.value.voiceNotice)
        assertNull(graph.audio.request)
    }

    @Test
    fun `an english document with only a french voice names english and speaks nothing`() {
        val graph = graphWith("en")
        chooseFrench(graph)
        val vm = startVoiceReview(graph)
        assertEquals(VoiceNotice.NO_NATURAL_VOICE, vm.state.value.voiceNotice)
        assertEquals("en", vm.state.value.voiceNoticeLanguage)
        assertNull(graph.audio.request)
    }

    @Test
    fun `an unknown language with no voice at all says that a voice is missing and names no language`() {
        val graph = graphWith("und")
        graph.voices.set(emptyList())
        val vm = viewModel(graph)
        vm.setVoiceMode(true)
        assertEquals(VoiceNotice.NO_NATURAL_VOICE, vm.state.value.voiceNotice)
        assertEquals("", vm.state.value.voiceNoticeLanguage)
    }

    @Test
    fun `a card whose document cannot be loaded is spoken in french, as before`() {
        val graph = graphWith("und")
        chooseFrench(graph)
        chooseEnglish(graph)
        val gone =
            object : DocumentRepository by graph.documents {
                override suspend fun get(id: String): DocumentInfo? = null
            }
        val vm = viewModel(graph, gone)
        vm.setVoiceMode(true)
        vm.start()
        assertNull(vm.state.value.voiceNotice)
        assertEquals("fr", requireNotNull(graph.audio.request).language)
    }

    @Test
    fun `a card whose document fails to load is spoken in french too`() {
        val graph = graphWith("und")
        chooseFrench(graph)
        chooseEnglish(graph)
        val failing =
            object : DocumentRepository by graph.documents {
                override suspend fun get(id: String): DocumentInfo? = throw IllegalStateException("the read failed")
            }
        val vm = viewModel(graph, failing)
        vm.setVoiceMode(true)
        vm.start()
        assertNull(vm.state.value.voiceNotice)
        assertEquals("fr", requireNotNull(graph.audio.request).language)
    }
}
