package io.github.benidrissa.lectio.feature.reviews

import android.Manifest
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.ReviewCard
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ReviewsScreenTest {
    @get:Rule val compose = createComposeRule()

    private val now = 1_700_000_000_000L
    private val day = 24L * 60 * 60 * 1000
    private val passages = mutableListOf<Pair<String, Int>>()
    private var sources = 0
    private var voiceChoices = 0
    private val visible = mutableStateOf(true)

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun plural(id: Int, count: Int): String = context.resources.getQuantityString(id, count, count)

    private fun viewModelOf(graph: FakeGraph) =
        ReviewsViewModel(
            reviews = graph.reviews,
            documents = graph.documents,
            questions = graph.questions,
            audio = graph.audio,
            voices = graph.voices,
            dictation = graph.dictation,
            audioTitle = text(R.string.reviews_audio_title),
            clock = { now },
            zone = { ZoneOffset.UTC },
        )

    private fun show(graph: FakeGraph, mode: ThemeMode = ThemeMode.LIGHT, fontScale: Float? = null) {
        val viewModel = viewModelOf(graph)
        compose.setContent {
            val density = LocalDensity.current
            val provided = if (fontScale == null) density else Density(density.density, fontScale)
            CompositionLocalProvider(LocalGraph provides graph, LocalDensity provides provided) {
                LectioTheme(mode) {
                    if (visible.value) {
                        ReviewsRoute(
                            viewModel = viewModel,
                            coach = graph.coach,
                            onOpenPassage = { document, block -> passages.add(document to block) },
                            onOpenSources = { sources++ },
                            onOpenVoices = { voiceChoices++ },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun seeded(): FakeGraph = FakeGraph().also { it.reviews.seed(dueAt = 0) }

    /** Nine cards from two documents, all due: a deck like the one of a person who reads every day. */
    private fun busyDeck(graph: FakeGraph) {
        val article = Samples.questions()
        graph.reviews.all.value =
            (1L..9L).map { i ->
                val question = article[((i - 1) % article.size).toInt()]
                val report = i > 6
                ReviewCard(
                    id = i,
                    questionId = i,
                    documentId = if (report) Samples.REPORT_ID else Samples.ARTICLE_ID,
                    documentTitle = if (report) Samples.report().title else Samples.article().title,
                    question = question.text,
                    answer = question.answer,
                    quote = question.quote,
                    passage = question.passage,
                    dueAt = 0,
                    step = (i % 3).toInt(),
                )
            }
    }

    private fun startSession() {
        compose.onNodeWithTag(StartTag).performClick()
        compose.waitForIdle()
    }

    private fun reveal() {
        compose.onNodeWithTag(RevealTag).performClick()
        compose.waitForIdle()
    }

    // ---------------------------------------------------------------------------------------------------------- overview

    @Test
    fun `the overview counts the due cards and calls the duration indicative`() {
        show(seeded())
        compose.onNodeWithText(plural(R.plurals.reviews_due_count, 3)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.reviews_estimate, "2 min")).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.reviews_estimate, "2 min")).assertTextContains("indicatif", substring = true)
        compose.onNodeWithText(Samples.article().title).assertIsDisplayed()
        compose.onNodeWithText(plural(R.plurals.reviews_document_cards, 3)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.reviews_start)).assertIsDisplayed()
    }

    @Test
    fun `the evidence badge of spaced review opens the sources and the cards are explained`() {
        show(seeded())
        compose.onNodeWithText(text(R.string.reviews_evidence_line)).assertIsDisplayed()
        compose.onNodeWithTag(EvidenceTag).assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag(EvidenceTag).performClick()
        assertEquals(1, sources)
    }

    @Test
    fun `nothing due says calmly when the next review falls`() {
        val graph = FakeGraph()
        graph.reviews.seed(dueAt = now + day)
        show(graph)
        compose.onNodeWithText(text(R.string.reviews_nothing_due)).assertIsDisplayed()
        compose.onNodeWithText("Prochaine révision demain.").assertIsDisplayed()
        compose.onNodeWithTag(StartTag).assertDoesNotExist()
    }

    @Test
    fun `nothing due in a week says dans 7 jours`() {
        val graph = FakeGraph()
        graph.reviews.seed(dueAt = now + 7 * day)
        show(graph)
        compose.onNodeWithText("Prochaine révision dans 7 jours.").assertIsDisplayed()
    }

    @Test
    fun `without any card the screen explains where the cards come from`() {
        show(FakeGraph())
        compose.onNodeWithText(text(R.string.reviews_no_cards_title)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.reviews_no_cards_body)).assertIsDisplayed()
        compose.onNodeWithTag(StartTag).assertDoesNotExist()
        compose.onNodeWithTag(VoiceSwitchTag).assertDoesNotExist()
    }

    // ----------------------------------------------------------------------------------------------------------- a review

    @Test
    fun `the question comes first and the answer stays hidden until it is asked for`() {
        val graph = seeded()
        show(graph)
        startSession()
        val card = graph.reviews.all.value.first()
        compose.onNodeWithText(card.question).assertIsDisplayed()
        compose.onNodeWithText(card.documentTitle).assertIsDisplayed()
        compose.onNodeWithText("1 sur 3").assertIsDisplayed()
        compose.onNodeWithTag(CorrectAnswerTag).assertDoesNotExist()
        compose.onNodeWithTag(GoodTag).assertDoesNotExist()
        compose.onNodeWithText("Voir la réponse").assertIsDisplayed()

        reveal()
        compose.onNodeWithTag(CorrectAnswerTag).assertIsDisplayed()
        compose.onNodeWithText(card.answer).assertIsDisplayed()
        compose.onNodeWithTag(PassageTag).assertExists()
    }

    @Test
    fun `a typed answer is shown beside the right one`() {
        val graph = seeded()
        show(graph)
        startSession()
        compose.onNodeWithTag(AnswerFieldTag).performTextInput("Les idées importantes")
        reveal()
        compose.onNodeWithText(text(R.string.reviews_your_answer)).assertIsDisplayed()
        compose.onNodeWithText("Les idées importantes").assertIsDisplayed()
    }

    @Test
    fun `each grade button says when the card will come back`() {
        show(seeded())
        startSession()
        reveal()
        compose.onNodeWithText("Oublié").assertIsDisplayed()
        compose.onNodeWithText("Su").assertIsDisplayed()
        compose.onNodeWithText("Facile").assertIsDisplayed()
        compose.onNodeWithText("demain").assertIsDisplayed()
        compose.onNodeWithText("dans 7 jours").assertIsDisplayed()
        compose.onNodeWithText("dans 30 jours").assertIsDisplayed()
        listOf(ForgotTag, GoodTag, EasyTag).forEach { compose.onNodeWithTag(it).assertHeightIsAtLeast(72.dp) }
        compose.onNodeWithTag(RevealTag).assertDoesNotExist()
    }

    @Test
    fun `grading calls the repository and shows the next card`() {
        val graph = seeded()
        show(graph)
        startSession()
        reveal()
        compose.onNodeWithTag(GoodTag).performClick()
        compose.waitForIdle()
        val saved = graph.reviews.all.value.first { it.id == 1L }
        assertEquals(1, saved.step)
        assertEquals(1, saved.reviews)
        assertEquals(now + 7 * day, saved.dueAt)
        compose.onNodeWithText("2 sur 3").assertIsDisplayed()
        compose.onNodeWithText(graph.reviews.all.value.first { it.id == 2L }.question).assertIsDisplayed()
        compose.onNodeWithTag(CorrectAnswerTag).assertDoesNotExist()
    }

    @Test
    fun `the quoted passage opens in the document at its block`() {
        val graph = seeded()
        show(graph)
        startSession()
        reveal()
        compose.onNodeWithTag(PassageTag).performScrollTo().performClick()
        val card = graph.reviews.all.value.first()
        assertEquals(listOf(card.documentId to card.passage.block), passages)
    }

    @Test
    fun `removing a card asks first and keeps it until the person agrees`() {
        val graph = seeded()
        show(graph)
        startSession()
        compose.onNodeWithTag(FlagTag).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.reviews_flag_title)).assertIsDisplayed()
        assertEquals(3, graph.reviews.all.value.size)

        compose.onNodeWithText(text(R.string.reviews_flag_cancel)).performClick()
        compose.waitForIdle()
        assertEquals(3, graph.reviews.all.value.size)

        compose.onNodeWithTag(FlagTag).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.reviews_flag_confirm)).performClick()
        compose.waitForIdle()
        assertEquals(2, graph.reviews.all.value.size)
        assertTrue(graph.reviews.all.value.none { it.id == 1L })
        compose.onNodeWithText("2 sur 3").assertIsDisplayed()
    }

    @Test
    fun `the session ends with a sober summary and the next review`() {
        val graph = seeded()
        show(graph)
        startSession()
        listOf(GoodTag, GoodTag, ForgotTag).forEach { grade ->
            reveal()
            compose.onNodeWithTag(grade).performClick()
            compose.waitForIdle()
        }
        compose.onNodeWithTag(SummaryLineTag).assertTextContains("3 cartes revues, 2 sues.")
        compose.onNodeWithText("Prochaine révision demain.").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.reviews_summary_back)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.reviews_nothing_due)).assertIsDisplayed()
    }

    @Test
    fun `leaving the session in the middle saves what was graded`() {
        val graph = seeded()
        show(graph)
        startSession()
        reveal()
        compose.onNodeWithTag(EasyTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.reviews_finish)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(SummaryLineTag).assertTextContains("1 carte revue, 1 sue.")
        assertEquals(1, graph.reviews.all.value.first { it.id == 1L }.reviews)
    }

    @Test
    fun `no grade button is smaller than a finger and the big ones are large`() {
        show(seeded())
        compose.onNodeWithTag(StartTag).assertHeightIsAtLeast(56.dp)
        compose.onNodeWithTag(VoiceSwitchTag).assertHeightIsAtLeast(48.dp)
        startSession()
        compose.onNodeWithTag(RevealTag).assertHeightIsAtLeast(56.dp)
        compose.onNodeWithTag(DictateTag).assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag(FlagTag).assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `with a very large system font the grades stay reachable`() {
        show(seeded(), fontScale = 2f)
        startSession()
        reveal()
        listOf(ForgotTag, GoodTag, EasyTag).forEach { compose.onNodeWithTag(it).assertIsDisplayed() }
    }

    // -------------------------------------------------------------------------------------------------------- dictation

    @Test
    fun `the dictation button asks for the microphone, then fills the answer`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        show(seeded())
        startSession()
        compose.onNodeWithTag(DictateTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(AnswerFieldTag).assertTextContains("Le survol aide à retenir les idées importantes.")
    }

    @Test
    fun `without a speech recogniser the screen says so and the typed way stays`() {
        val graph = seeded()
        graph.dictation.available = false
        show(graph)
        startSession()
        compose.onNodeWithText(text(R.string.reviews_dictation_unavailable)).assertIsDisplayed()
        compose.onNodeWithTag(DictateTag).assertDoesNotExist()
        compose.onNodeWithTag(AnswerFieldTag).assertIsDisplayed()
    }

    // ----------------------------------------------------------------------------------------------------- voice recall

    @Test
    fun `voice mode without a ready voice offers to choose one and never starts the voice`() {
        val graph = seeded()
        graph.voices.set(emptyList())
        show(graph)
        compose.onNodeWithTag(VoiceSwitchTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(VoiceSwitchTag).assertIsOn()
        compose.onNodeWithText(text(R.string.reviews_voice_no_voice_language, "en français")).assertIsDisplayed()
        compose.onNodeWithText("Choisir une voix").assertIsDisplayed()  // right under the switch: no scrolling needed

        startSession()
        assertNull(graph.audio.request)
        compose.onNodeWithText("Choisir une voix").performScrollTo().performClick()
        assertEquals(1, voiceChoices)
        // The touch way is untouched.
        compose.onNodeWithTag(RevealTag).assertIsDisplayed()
        assertNull(graph.audio.request)
    }

    @Test
    fun `the notice for a language that is not recognised has no button to the voices, the others keep it`() {
        // Voices for French and English and a document of unknown language: the person is told to say the language in the document.
        val unknown = seeded()
        runBlocking {
            unknown.documents.setLanguage(Samples.ARTICLE_ID, "und")
            unknown.voices.select("system:fr-fr-x-vlf-local")
            unknown.voices.download("embedded:kokoro-en")
            unknown.voices.select("embedded:kokoro-en")
        }
        show(unknown)
        compose.onNodeWithTag(VoiceSwitchTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.reviews_voice_language_unknown)).assertIsDisplayed()
        compose.onNodeWithTag(ChooseVoiceTag).assertDoesNotExist()
    }

    @Test
    fun `the notice for a missing voice keeps the button to the voices`() {
        val graph = seeded()
        graph.voices.set(emptyList())
        show(graph)
        compose.onNodeWithTag(VoiceSwitchTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(ChooseVoiceTag).assertIsDisplayed()
    }

    @Test
    fun `an installed voice that was never accepted is not spoken with`() {
        val graph = seeded()
        show(graph)
        compose.onNodeWithTag(VoiceSwitchTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.reviews_voice_needs_validation)).assertIsDisplayed()
        assertNull(graph.audio.request)
    }

    @Test
    fun `voice mode with a ready voice reads the question and says so`() {
        val graph = seeded()
        runBlocking { graph.voices.select("system:fr-fr-x-vlf-local") }
        show(graph)
        compose.onNodeWithTag(VoiceSwitchTag).performClick()
        compose.waitForIdle()
        startSession()
        val request = requireNotNull(graph.audio.request)
        assertEquals(graph.reviews.all.value.first().question, request.items.single().text)
        compose.onNodeWithText(text(R.string.reviews_voice_speaking)).assertIsDisplayed()
        compose.onNodeWithTag(AnswerNowTag).assertIsDisplayed()
    }

    @Test
    fun `leaving the screen stops the voice of the review`() {
        val graph = seeded()
        runBlocking { graph.voices.select("system:fr-fr-x-vlf-local") }
        show(graph)
        compose.onNodeWithTag(VoiceSwitchTag).performClick()
        compose.waitForIdle()
        startSession()
        assertTrue(graph.audio.state.value.isActive)
        visible.value = false
        compose.waitForIdle()
        assertTrue(!graph.audio.state.value.isActive)
    }

    // -------------------------------------------------------------------------------------------------- the public entry

    @Test
    fun `the public screen is wired from the graph`() {
        val graph = seeded()
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph) {
                LectioTheme(ThemeMode.LIGHT) {
                    ReviewsScreen(onOpenPassage = { d, b -> passages.add(d to b) }, onOpenSources = { sources++ }, onOpenVoices = { voiceChoices++ })
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.reviews_title)).assertIsDisplayed()
        compose.onNodeWithText(plural(R.plurals.reviews_due_count, 3)).assertIsDisplayed()
        compose.onNodeWithTag(StartTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(RevealTag).assertIsDisplayed()
    }

    // ------------------------------------------------------------------------------------------------------ screenshots

    private fun walkAndShoot(mode: ThemeMode, suffix: String) {
        val graph = FakeGraph()
        busyDeck(graph)
        show(graph, mode)
        compose.onRoot().saveScreenshot("reviews_start_$suffix")
        startSession()
        compose.onRoot().saveScreenshot("reviews_question_$suffix")
        reveal()
        compose.onRoot().saveScreenshot("reviews_answer_$suffix")
        repeat(9) { i ->
            if (i > 0) reveal()
            compose.onNodeWithTag(if (i % 3 == 1) ForgotTag else if (i % 3 == 2) EasyTag else GoodTag).performClick()
            compose.waitForIdle()
        }
        compose.onRoot().saveScreenshot("reviews_summary_$suffix")
    }

    @Test
    fun `screenshots of a review in the light theme`() = walkAndShoot(ThemeMode.LIGHT, "light")

    @Test
    fun `screenshots of a review in the dark theme`() = walkAndShoot(ThemeMode.DARK, "dark")

    @Test
    fun `screenshots of the empty state in both themes`() {
        show(FakeGraph(), ThemeMode.LIGHT)
        compose.onRoot().saveScreenshot("reviews_empty_light")
    }

    @Test
    fun `screenshot of the empty state in the dark theme`() {
        show(FakeGraph(), ThemeMode.DARK)
        compose.onRoot().saveScreenshot("reviews_empty_dark")
    }

    @Test
    fun `screenshots of the state where nothing is due`() {
        val graph = FakeGraph()
        graph.reviews.seed(dueAt = now + 3 * day)
        show(graph, ThemeMode.LIGHT)
        compose.onRoot().saveScreenshot("reviews_nothing_due_light")
    }

    @Test
    fun `screenshot of the state where nothing is due in the dark theme`() {
        val graph = FakeGraph()
        graph.reviews.seed(dueAt = now + 3 * day)
        show(graph, ThemeMode.DARK)
        compose.onRoot().saveScreenshot("reviews_nothing_due_dark")
    }

    @Test
    fun `screenshots of the voice mode without a voice`() {
        val graph = seeded()
        graph.voices.set(emptyList())
        show(graph, ThemeMode.LIGHT)
        compose.onNodeWithTag(VoiceSwitchTag).performClick()
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("reviews_voice_none_light")
    }

    @Test
    fun `screenshots of the voice mode listening in the dark theme`() {
        val graph = seeded()
        runBlocking { graph.voices.select("system:fr-fr-x-vlf-local") }
        show(graph, ThemeMode.DARK)
        compose.onNodeWithTag(VoiceSwitchTag).performClick()
        compose.waitForIdle()
        startSession()
        compose.onRoot().saveScreenshot("reviews_voice_speaking_dark")
    }
}
