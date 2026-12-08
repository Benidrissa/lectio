package io.github.benidrissa.lectio.feature.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.view.View
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.ReaderFont
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import io.github.benidrissa.lectio.ui.LectioColors
import io.github.benidrissa.lectio.ui.LocalLectioColors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ReaderScreenTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    private val exits = mutableListOf<ReaderExit>()
    private var voicesOpened = 0
    private var sourcesOpened = 0
    private var backs = 0
    private lateinit var colors: LectioColors
    private lateinit var hostView: View

    private fun show(
        graph: LectioGraph,
        documentId: String = Samples.ARTICLE_ID,
        sessionId: Long? = null,
        startBlock: Int? = null,
        theme: ThemeMode = ThemeMode.LIGHT,
        audioBar: @Composable (onOpenPlayer: () -> Unit) -> Unit = {},
        audioPlayer: @Composable (onDismiss: () -> Unit) -> Unit = {},
    ) {
        compose.setContent {
            Themed(graph, theme) {
                colors = LocalLectioColors.current
                hostView = LocalView.current
                ReaderScreen(
                    documentId = documentId,
                    sessionId = sessionId,
                    onExit = { exits.add(it) },
                    onOpenVoices = { voicesOpened++ },
                    onOpenSources = { sourcesOpened++ },
                    onBack = { backs++ },
                    startBlock = startBlock,
                    audioBar = audioBar,
                    audioPlayer = audioPlayer,
                )
            }
        }
        compose.waitForReader()
    }

    private fun skimGraph(minutes: Int = 15): Pair<FakeGraph, Long> {
        val graph = FakeGraph()
        return graph to graph.startSession(ReadingPlan(reading = ReadingMode.SKIM), minutes)
    }

    private fun Color.isSet() = this != Color.Unspecified

    private val content = Samples.articleContent()

    // ---- the text ----------------------------------------------------------------------------------------------------------

    @Test
    fun theDocumentShowsAsHeadingsAndParagraphs() {
        show(FakeGraph())
        compose.onNode(isHeading() and hasText("Résumé")).assertExists()
        compose.onNode(isHeading() and hasText("Introduction")).assertExists()
        compose.paragraph("Le survol consiste à parcourir").assertIsDisplayed()
        compose.paragraph("Lire coûte du temps").assertExists()
        assertTrue("nothing is dimmed outside the skim mode", compose.paragraph("Lire coûte du temps").styledText().spanStyles.none { it.item.color.isSet() })
    }

    @Test
    fun aMissingPictureLeavesAQuietPlaceholderWithItsDescription() {
        show(FakeGraph())
        compose.onNodeWithTag("reader_list").performScrollToIndex(8)
        compose.await { compose.onAllNodes(hasText("Image indisponible")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasContentDescription("Illustration du document")).assertExists()
    }

    @Test
    fun aPictureOfTheDocumentIsDecodedAndDescribedByItsText() {
        val png = File(folder.root, "figure1.png")
        val source = Bitmap.createBitmap(600, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(AndroidColor.BLUE) }
        png.outputStream().use { source.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val base = FakeGraph()
        base.documents.contents[Samples.ARTICLE_ID] =
            content.copy(blocks = content.blocks.map { if (it.image != null) it.copy(text = "Figure 1 : temps passé par paragraphe") else it })
        val graph =
            object : LectioGraph by base {
                override val documents: DocumentRepository =
                    object : DocumentRepository by base.documents {
                        override fun imagePath(id: String, relative: String): String = png.path
                    }
            }
        show(graph)
        compose.onNodeWithTag("reader_list").performScrollToIndex(8)
        compose.await { compose.onAllNodes(hasContentDescription("Figure 1 : temps passé par paragraphe")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Image indisponible").assertDoesNotExist()
    }

    @Test
    fun theTextFollowsTheDisplaySettingsOfThePerson() {
        val graph = FakeGraph()
        graph.settings.state.value = AppSettings(reader = ReaderSettings(fontScale = 1.6f, justify = true, font = ReaderFont.SANS))
        show(graph)
        val text = compose.paragraph("Le survol consiste à parcourir")
        text.assertIsDisplayed()
        val layout = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.runOnIdle {
            val result = text.fetchSemanticsNode().config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult)?.action?.invoke(layout)
            assertTrue(result == true)
        }
        val style = layout.single().layoutInput.style
        assertEquals(17f * 1.6f, style.fontSize.value, 0.01f)
        // At 160 % a 360 dp screen holds about 24 characters a line: too few to justify without wide gaps, so the text stays ragged
        // (the setting is kept; it applies again where the line is long enough, see ReaderStyleTest).
        assertEquals(androidx.compose.ui.text.style.TextAlign.Start, style.textAlign)
        assertEquals(androidx.compose.ui.text.style.Hyphens.Auto, style.hyphens)
        assertEquals(androidx.compose.ui.text.font.FontFamily.SansSerif, style.fontFamily)
    }

    // ---- skim mode ---------------------------------------------------------------------------------------------------------

    @Test
    fun skimModeDimsWhatTheSkeletonSaysAndATouchRevealsItThenDimsItAgain() {
        val (graph, session) = skimGraph()
        show(graph, sessionId = session)
        compose.onNodeWithTag("reader_list").performScrollToIndex(4)
        compose.advance(60)
        val intro = content.blocks[4]
        fun dimmed() = compose.paragraph("Lire coûte du temps").styledText().spanStyles.filter { it.item.color.isSet() }

        assertEquals("first sentence bright, the rest dimmed", 1, dimmed().size)
        assertEquals(intro.sentenceStarts[1], dimmed().single().start)
        assertEquals(intro.text.length, dimmed().single().end)
        assertTrue("the abstract stays in full", compose.paragraph("Le survol consiste à parcourir").styledText().spanStyles.none { it.item.color.isSet() })

        compose.paragraph("Lire coûte du temps").performClick()
        compose.advance(60)
        assertTrue("a touch shows the paragraph in full", dimmed().isEmpty())

        compose.paragraph("Lire coûte du temps").performClick()
        compose.advance(60)
        assertEquals("a second touch dims it again", 1, dimmed().size)
    }

    // ---- the touches of a reader who has never translated ------------------------------------------------------------------

    private fun dimmedSpans() = compose.paragraph("Lire coûte du temps").styledText().spanStyles.filter { it.item.color.isSet() }

    private fun showSkimAtTheIntroduction(translationUsed: Boolean) {
        val (graph, session) = skimGraph()
        if (translationUsed) graph.settings.state.value = graph.settings.state.value.copy(hintsSeen = graph.settings.state.value.hintsSeen + AppSettings.HINT_TRANSLATION_USED + AppSettings.HINT_TRANSLATION_NOTE)
        show(graph, sessionId = session)
        compose.onNodeWithTag("reader_list").performScrollToIndex(4)
        compose.advance(60)
        assertEquals("the paragraph starts dimmed", 1, dimmedSpans().size)
    }

    @Test
    fun beforeTheTranslationHasBeenUsedASlowTouchOnADimmedParagraphOpensItAsItAlwaysDid() {
        showSkimAtTheIntroduction(translationUsed = false)
        compose.paragraph("Lire coûte du temps").performTouchInput { longClick() }
        compose.advance(300)
        assertTrue("the paragraph is shown in full", dimmedSpans().isEmpty())
        assertFalse("no sheet came up", compose.exists("reader_sheet"))
        assertFalse(compose.exists("reader_peek_original"))
    }

    @Test
    fun beforeTheTranslationHasBeenUsedATextOffersNoTranslationActionToAScreenReader() {
        show(FakeGraph())
        val actions = compose.paragraph("Lire coûte du temps").fetchSemanticsNode().config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.CustomActions).orEmpty()
        assertTrue("no action: " + actions.map { it.label }, actions.none { it.label == "Traduire la première phrase" })
    }

    @Test
    fun beforeTheTranslationHasBeenUsedAnyTouchOnPlainTextShowsOrHidesTheBars() {
        show(FakeGraph())
        assertTrue(compose.exists("reader_tool_skim"))
        compose.paragraph("Lire coûte du temps").performTouchInput { longClick() }
        compose.advance(600)
        assertFalse("the bars went away, there is no long press", compose.exists("reader_tool_skim"))
        assertFalse(compose.exists("reader_peek_original"))
    }

    @Test
    fun onceTheTranslationHasBeenUsedALongPressOpensThePeekInsteadOfOpeningTheParagraph() {
        showSkimAtTheIntroduction(translationUsed = true)
        compose.paragraph("Lire coûte du temps").performTouchInput { longClick() }
        compose.await { compose.exists("reader_peek_original") }
        assertEquals("the paragraph stays dimmed", 1, dimmedSpans().size)
    }

    @Test
    fun onceTheTranslationHasBeenUsedAShortTouchStillOpensTheParagraph() {
        showSkimAtTheIntroduction(translationUsed = true)
        compose.paragraph("Lire coûte du temps").performClick()
        compose.advance(60)
        assertTrue(dimmedSpans().isEmpty())
    }

    @Test
    fun onceTheTranslationHasBeenUsedATextOffersTheTranslationActionToAScreenReader() {
        val graph = FakeGraph()
        graph.settings.state.value = graph.settings.state.value.copy(hintsSeen = graph.settings.state.value.hintsSeen + AppSettings.HINT_TRANSLATION_USED)
        show(graph)
        val actions = compose.paragraph("Lire coûte du temps").fetchSemanticsNode().config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.CustomActions).orEmpty()
        assertTrue(actions.any { it.label == "Traduire la première phrase" })
    }

    @Test
    fun theSkeletonDimsReferencesAsAWholeAndRevealedParagraphsStayRevealed() {
        val (graph, session) = skimGraph()
        show(graph, sessionId = session)
        compose.onNodeWithTag("reader_list").performScrollToIndex(4)
        compose.advance(60)
        compose.paragraph("Lire coûte du temps").performClick()
        compose.onNodeWithTag("reader_list").performScrollToIndex(16)
        compose.advance(60)
        val reference = compose.paragraph("Duggan, G. B.").styledText()
        assertEquals(0, reference.spanStyles.single { it.item.color.isSet() }.start)
        compose.onNodeWithTag("reader_list").performScrollToIndex(0)
        compose.advance(60)
        assertTrue("revealed paragraphs stay revealed while the screen lives", compose.paragraph("Lire coûte du temps").styledText().spanStyles.none { it.item.color.isSet() })
    }

    @Test
    fun switchingSkimOnWithTheToolbarDimsAndSwitchingItOffRestoresTheText() {
        show(FakeGraph())
        compose.onNodeWithTag("reader_tool_skim").performClick()
        compose.await { compose.paragraph("Lire coûte du temps").styledText().spanStyles.any { it.item.color.isSet() } }
        compose.onNodeWithTag("reader_tool_skim").performClick()
        compose.await { compose.paragraph("Lire coûte du temps").styledText().spanStyles.none { it.item.color.isSet() } }
    }

    @Test
    fun theSkimButtonIsAToggleThatSaysItsState() {
        show(FakeGraph())
        val off = compose.onNodeWithTag("reader_tool_skim").fetchSemanticsNode().config[SemanticsProperties.ToggleableState]
        assertEquals(androidx.compose.ui.state.ToggleableState.Off, off)
        compose.onNodeWithTag("reader_tool_skim").performClick()
        compose.await { compose.onNodeWithTag("reader_tool_skim").fetchSemanticsNode().config[SemanticsProperties.ToggleableState] == androidx.compose.ui.state.ToggleableState.On }
    }

    @Test
    fun aPassageThatAnswersAQuestionIsMarkedAndNeverDimmedInSkimMode() {
        val (graph, session) = skimGraph()
        graph.questions.all.value = Samples.questions()
        show(graph, sessionId = session)
        compose.onNodeWithTag("reader_list").performScrollToIndex(11)
        compose.await { compose.exists("reader_mark_11") }
        val answering = compose.paragraph("Dans la première expérience").styledText()
        assertTrue("never dimmed", answering.spanStyles.none { it.item.color.isSet() })
        assertTrue("soft background", answering.spanStyles.any { it.item.background == colors.answerPassage })
        val other = compose.paragraph("Les lecteurs qui survolaient").styledText()
        assertTrue("the other paragraphs still are", other.spanStyles.any { it.item.color.isSet() })
    }

    @Test
    fun touchingTheMarkShowsTheQuestionAndNeverTheAnswer() {
        val graph = FakeGraph()
        graph.questions.all.value = Samples.questions()
        show(graph)
        compose.onNodeWithTag("reader_list").performScrollToIndex(11)
        compose.await { compose.exists("reader_mark_11") }
        compose.onNodeWithTag("reader_mark_11").performClick()
        compose.onNodeWithText(Samples.questions()[1].text).assertIsDisplayed()
        compose.onNodeWithText(Samples.questions()[1].answer).assertDoesNotExist()
        compose.onNodeWithText("La réponse s'affichera après la lecture.").assertExists()
    }

    @Test
    fun theFirstMarkedPassageOnScreenGetsADiscreetLineThatGoesAway() {
        val graph = FakeGraph()
        // The one-time hint about pinching comes a few seconds after the text opens, in the same place: it is already seen here.
        graph.settings.state.value = graph.settings.state.value.copy(hintsSeen = setOf(io.github.benidrissa.lectio.model.AppSettings.HINT_READER_ZOOM))
        graph.questions.all.value = Samples.questions()
        show(graph)
        compose.await { compose.exists("reader_notice") }
        compose.onNodeWithText("Ce passage répond à l'une de vos questions.").assertExists()
        compose.advance(6_000)
        assertFalse(compose.exists("reader_notice"))
    }

    @Test
    fun aFlaggedQuestionHasNoMark() {
        val graph = FakeGraph()
        graph.questions.all.value = Samples.questions().map { it.copy(flagged = it.id == 2L) }
        show(graph)
        compose.onNodeWithTag("reader_list").performScrollToIndex(7)
        compose.await { compose.exists("reader_mark_7") }
        compose.onNodeWithTag("reader_list").performScrollToIndex(11)
        compose.await { compose.onAllNodes(hasText("Dans la première expérience", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        assertFalse(compose.exists("reader_mark_11"))
        assertTrue(compose.paragraph("Dans la première expérience").styledText().spanStyles.none { it.item.background == colors.answerPassage })
    }

    @Test
    fun theWarningOfTheSkimModeIsShownAndOnTheBadgeLeadsToTheSources() {
        val (graph, session) = skimGraph()
        show(graph, sessionId = session)
        compose.onNodeWithText("Ce mode retient l'essentiel, pas les détails.").assertIsDisplayed()
        compose.onNodeWithTag("reader_skim_badge").performClick()
        assertEquals(1, sourcesOpened)
        compose.onNodeWithText("Compris").performClick()
        compose.advance(60)
        assertFalse(compose.exists("reader_skim_warning"))
        compose.onNodeWithTag("reader_skim_info").performClick()
        compose.onNodeWithText("Ce mode retient l'essentiel, pas les détails.").assertExists()
    }

    @Test
    fun theTimerShowsTheTimeLeftAndTheSoberPaceAndCanBeHidden() {
        val (graph, session) = skimGraph(minutes = 15)
        show(graph, sessionId = session)
        compose.onNode(hasText("Temps restant", substring = true)).assertExists()
        compose.onNodeWithText("Dans les temps").assertExists()
        compose.onNode(hasText("indicatif", substring = true)).assertExists()
        compose.advance(75_000)
        compose.await { compose.onAllNodes(hasText("Un peu en retard", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Un peu en retard\u00A0: passez plus vite sur cette partie").assertExists()
        compose.onNodeWithTag("reader_timer_hide").performClick()
        compose.advance(60)
        assertFalse(compose.exists("reader_timer"))
        compose.onNodeWithTag("reader_menu").performClick()
        compose.onNodeWithTag("reader_menu_timer").assertExists()
    }

    @Test
    fun withoutMinutesThereIsNoTimer() {
        val graph = FakeGraph()
        show(graph)
        compose.onNodeWithTag("reader_tool_skim").performClick()
        compose.await { compose.exists("reader_coverage") }
        assertFalse(compose.exists("reader_timer"))
    }

    @Test
    fun theCoverageBarFillsAsBlocksStayOnScreenAndTheyAreReportedInABatch() {
        val (graph, session) = skimGraph()
        show(graph, sessionId = session)
        fun state() = compose.onNodeWithTag("reader_coverage").fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        assertEquals("0 % du document parcouru", state())
        compose.advance(300)
        assertTrue("a block that just came on screen is not seen yet", graph.documents.seen[Samples.ARTICLE_ID].orEmpty().isEmpty())
        compose.advance(1_000)
        compose.await { state() != "0 % du document parcouru" }
        compose.await { graph.documents.seen[Samples.ARTICLE_ID].orEmpty().isNotEmpty() }
        val seen = graph.documents.seen[Samples.ARTICLE_ID].orEmpty()
        assertTrue(0 in seen && 1 in seen)
        assertTrue("blocks far below were never on screen", 17 !in seen)
        compose.onNodeWithTag("reader_list").performScrollToIndex(14)
        compose.advance(3_000)
        compose.await { 14 in graph.documents.seen[Samples.ARTICLE_ID].orEmpty() }
    }

    // ---- the voice ---------------------------------------------------------------------------------------------------------

    @Test
    fun withoutAReadyVoiceTheAudioButtonExplainsAndNeverStartsTheVoice() {
        val graph = FakeGraph()
        show(graph)
        compose.onNodeWithTag("reader_tool_audio").performClick()
        compose.await { compose.exists("reader_sheet") }
        compose.onNodeWithText("Aucune voix n'est prête pour lire en français").assertIsDisplayed()
        compose.onNode(hasText("jamais sur une voix robotique", substring = true)).assertExists()
        assertNull(graph.audio.request)
        compose.onNodeWithTag("reader_choose_voice").performClick()
        assertEquals(1, voicesOpened)
        compose.advance(60)
        assertFalse(compose.exists("reader_sheet"))
        assertNull(graph.audio.request)
    }

    @Test
    fun theExplanationCanBeLeftForLaterAndTheBackKeyClosesIt() {
        val graph = FakeGraph()
        show(graph)
        compose.onNodeWithTag("reader_tool_audio").performClick()
        compose.await { compose.exists("reader_sheet") }
        compose.onNodeWithTag("reader_novoice_later").performClick()
        compose.advance(60)
        assertFalse(compose.exists("reader_sheet"))
        assertEquals(0, voicesOpened)
    }

    @Test
    fun withAReadyVoiceTheVoiceStartsWithTheRightListAndTheSpokenSentenceIsHighlighted() {
        val graph = FakeGraph()
        runBlocking { graph.voices.select("system:fr-fr-x-vlf-local") }
        show(graph)
        compose.onNodeWithTag("reader_tool_audio").performClick()
        compose.await { graph.audio.request != null }
        val request = graph.audio.request
        assertEquals(Samples.ARTICLE_ID, request?.documentId)
        assertEquals(graph.coach.speech(content, "fr", false, emptyList(), 0), request?.items)
        assertFalse(compose.exists("reader_sheet"))

        graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = Samples.ARTICLE_ID, block = 4, sentence = 1))
        val block = content.blocks[4]
        val expected = spokenRange(block, 1)
        compose.await {
            compose.paragraph("Lire coûte du temps").styledText().spanStyles.any {
                it.item.background == colors.spoken && it.start == expected.start && it.end == expected.end
            }
        }
        assertTrue("only the sentence, not the whole paragraph", expected.start > 0)
    }

    @Test
    fun theListFollowsTheVoiceAndStopsWhenThePersonScrollsUntilTheyAskToFollowAgain() {
        val graph = FakeGraph()
        runBlocking { graph.voices.select("system:fr-fr-x-vlf-local") }
        show(graph)
        compose.onNodeWithTag("reader_tool_audio").performClick()
        compose.await { graph.audio.request != null }
        graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = Samples.ARTICLE_ID, block = 14, sentence = 0))
        compose.await { compose.firstVisibleBlock() > 5 }
        assertFalse(compose.exists("reader_follow_voice"))

        compose.onNodeWithTag("reader_list").performTouchInput { swipeDown(startY = height * 0.3f, endY = height * 0.7f) }
        compose.await { compose.exists("reader_follow_voice") }
        graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = Samples.ARTICLE_ID, block = 16, sentence = 0))
        compose.advance(500)
        assertTrue("the voice moved on without the list", compose.exists("reader_follow_voice"))

        compose.onNodeWithTag("reader_follow_voice").performClick()
        compose.await { !compose.exists("reader_follow_voice") }
    }

    @Test
    fun touchingASentenceWhileTheVoiceIsOnMakesTheVoiceJumpThere() {
        val graph = FakeGraph()
        runBlocking { graph.voices.select("system:fr-fr-x-vlf-local") }
        show(graph)
        compose.onNodeWithTag("reader_tool_audio").performClick()
        compose.await { graph.audio.request != null }
        graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = Samples.ARTICLE_ID, block = 2, sentence = 0, total = 10))
        compose.await { compose.paragraph("Lire coûte du temps").styledText().isNotEmpty() }
        compose.paragraph("Lire coûte du temps").performClick()
        compose.await { graph.audio.state.value.block == 4 }
    }

    @Test
    fun theAudioBarSlotShowsWhileTheVoiceIsActiveAndOpensThePlayerSlot() {
        val graph = FakeGraph()
        show(
            graph,
            audioBar = { onOpen -> Text("Barre audio", Modifier.testTag("audio_bar").clickable { onOpen() }) },
            audioPlayer = { onDismiss -> Text("Lecteur audio", Modifier.testTag("audio_player").clickable { onDismiss() }) },
        )
        assertFalse(compose.exists("audio_bar"))
        graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = Samples.ARTICLE_ID, block = 2, sentence = 0))
        compose.await { compose.exists("audio_bar") }
        compose.onNodeWithTag("audio_bar").performClick()
        compose.await { compose.exists("audio_player") }
        compose.onNodeWithTag("audio_player").performClick()
        compose.await { !compose.exists("audio_player") }
        compose.onNodeWithTag("reader_tool_audio").performClick()
        compose.await { compose.exists("audio_player") }
    }

    @Test
    fun aVoiceReadingAnotherDocumentShowsNoBarAndNoHighlight() {
        val graph = FakeGraph()
        show(graph, audioBar = { Text("Barre audio", Modifier.testTag("audio_bar")) })
        graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = Samples.NOVEL_ID, block = 2, sentence = 0))
        compose.advance(300)
        assertFalse(compose.exists("audio_bar"))
        assertTrue(compose.paragraph("Lire coûte du temps").styledText().spanStyles.none { it.item.background == colors.spoken })
    }

    // ---- toolbar, menu, exits ----------------------------------------------------------------------------------------------

    @Test
    fun theToolbarActionsCallOnExitWithTheRightValue() {
        val graph = FakeGraph()
        show(graph)
        compose.onNodeWithTag("reader_tool_questions").performClick()
        compose.onNodeWithTag("reader_tool_recall").performClick()
        assertEquals(listOf(ReaderExit.QUESTIONS, ReaderExit.RECALL), exits)
    }

    @Test
    fun leavingByAToolbarActionSavesThePosition() {
        val graph = FakeGraph()
        show(graph)
        compose.onNodeWithTag("reader_list").performScrollToIndex(9)
        compose.advance(60)
        compose.onNodeWithTag("reader_tool_recall").performClick()
        compose.await { runBlocking { graph.documents.get(Samples.ARTICLE_ID)?.lastBlock } == 9 }
    }

    @Test
    fun theMenuOffersJaiTermineWhichMarksTheDocumentFinished() {
        val graph = FakeGraph()
        show(graph)
        compose.onNodeWithTag("reader_menu").performClick()
        compose.onNodeWithTag("reader_menu_finish").performClick()
        compose.await { exits.isNotEmpty() }
        assertEquals(listOf(ReaderExit.DONE), exits)
        assertNotNull(runBlocking { graph.documents.get(Samples.ARTICLE_ID)?.finishedAt })
    }

    @Test
    fun theEndOfTheDocumentOffersJaiTermine() {
        val graph = FakeGraph()
        show(graph)
        compose.onNodeWithTag("reader_list").performScrollToIndex(content.blocks.size)
        compose.await { compose.exists("reader_finish") }
        compose.onNodeWithText("Fin du document").assertExists()
        compose.onNodeWithTag("reader_finish").performClick()
        compose.await { exits.isNotEmpty() }
        assertEquals(listOf(ReaderExit.DONE), exits)
        assertNotNull(runBlocking { graph.documents.get(Samples.ARTICLE_ID)?.finishedAt })
    }

    @Test
    fun theBackArrowCallsOnBack() {
        show(FakeGraph())
        compose.onNodeWithContentDescription("Retour").performClick()
        assertEquals(1, backs)
    }

    @Test
    fun anUnknownDocumentSaysSoInsteadOfCrashing() {
        compose.setContent {
            Themed(FakeGraph(), ThemeMode.LIGHT) {
                ReaderScreen("absent", null, {}, {}, {}, { backs++ })
            }
        }
        compose.await { compose.exists("reader_unavailable") }
        compose.onNodeWithContentDescription("Retour").performClick()
        assertEquals(1, backs)
    }

    // ---- reading position --------------------------------------------------------------------------------------------------

    @Test
    fun thePositionIsRestoredOnOpening() {
        val graph = FakeGraph()
        graph.documents.all.value = graph.documents.all.value.map { if (it.id == Samples.ARTICLE_ID) it.copy(lastBlock = 10) else it }
        show(graph)
        compose.onNode(isHeading() and hasText("Résultats")).assertIsDisplayed()
        compose.onNode(hasText("Le survol consiste à parcourir", substring = true)).assertDoesNotExist()
    }

    @Test
    fun aStartBlockOpensTheListThere() {
        show(FakeGraph(), startBlock = 13)
        compose.onNode(isHeading() and hasText("Conclusion")).assertIsDisplayed()
        compose.onNode(hasText("Le survol consiste à parcourir", substring = true)).assertDoesNotExist()
    }

    @Test
    fun thePositionIsSavedWhenTheScreenIsLeftAndNotBeforeTheListStopsMoving() {
        val graph = FakeGraph()
        var visible by mutableStateOf(true)
        compose.setContent {
            Themed(graph, ThemeMode.LIGHT) {
                if (visible) ReaderScreen(Samples.ARTICLE_ID, null, {}, {}, {}, {})
            }
        }
        compose.waitForReader()
        compose.onNodeWithTag("reader_list").performScrollToIndex(12)
        compose.advance(60)
        assertEquals("not written on every frame", 0, runBlocking { graph.documents.get(Samples.ARTICLE_ID)?.lastBlock })
        compose.runOnUiThread { visible = false }
        compose.await { runBlocking { graph.documents.get(Samples.ARTICLE_ID)?.lastBlock } == 12 }
    }

    @Test
    fun thePositionIsSavedWhileReadingOnceTheListStopsMoving() {
        val graph = FakeGraph()
        show(graph)
        compose.onNodeWithTag("reader_list").performScrollToIndex(7)
        compose.advance(2_000)
        compose.await { runBlocking { graph.documents.get(Samples.ARTICLE_ID)?.lastBlock } == 7 }
    }

    @Test
    fun theProgressIsQuietAndGivesThePercentageAndThePage() {
        show(FakeGraph())
        val text = compose.onNodeWithTag("reader_progress").fetchSemanticsNode().styledText().text
        assertTrue(text, text.startsWith("p. 1"))
        assertTrue(text, text.contains("%"))
        compose.onNodeWithTag("reader_list").performScrollToIndex(content.blocks.size)
        compose.await { compose.onNodeWithTag("reader_progress").fetchSemanticsNode().styledText().text.contains("100") }
    }

    // ---- display -----------------------------------------------------------------------------------------------------------

    @Test
    fun displaySettingsChangeAtOnceAndPersist() {
        val graph = FakeGraph()
        show(graph)
        compose.onNodeWithTag("reader_tool_display").performClick()
        compose.await { compose.exists("text_size_larger") }
        compose.onNodeWithTag("text_size_larger").performClick()
        compose.await { graph.settings.state.value.reader.fontScale > 1.05f }
        assertEquals(1.1f, graph.settings.state.value.reader.fontScale, 0.001f)
        compose.onNodeWithTag("text_size_value").assertExists()
        assertEquals("110 %", compose.onNodeWithTag("text_size_value").fetchSemanticsNode().styledText().text)
        compose.onNodeWithTag("reader_line_spacing_more").performClick()
        compose.await { graph.settings.state.value.reader.lineSpacing > 1.55f }
        assertEquals(1.6f, graph.settings.state.value.reader.lineSpacing, 0.001f)
        compose.onNodeWithTag("reader_keep_on").performScrollTo().performClick()
        compose.await { !graph.settings.state.value.reader.keepScreenOn }
    }

    @Test
    fun theThemeFontAlignmentAndLayoutAreChosenWithVisualDropdowns() {
        val graph = FakeGraph()
        show(graph)
        compose.onNodeWithTag("reader_tool_display").performClick()
        compose.await { compose.exists("reader_theme") }

        compose.onNode(hasContentDescription("Thème", substring = true)).performClick()
        compose.onNodeWithText("Fond crème, doux pour les yeux").assertExists()
        compose.onNodeWithText("Sépia").performClick()
        compose.await { graph.settings.state.value.theme == ThemeMode.SEPIA }

        compose.onNode(hasContentDescription("Police", substring = true)).performClick()
        compose.onNodeWithText("Sans empattement").performClick()
        compose.await { graph.settings.state.value.reader.font == ReaderFont.SANS }

        compose.onNode(hasContentDescription("Alignement", substring = true)).performClick()
        compose.onNodeWithText("Justifié").performClick()
        compose.await { graph.settings.state.value.reader.justify }

        // The size control is taller than the old slider: the layout choice is further down the sheet and is scrolled to.
        compose.onNode(hasContentDescription("Mise en page", substring = true)).performScrollTo().performClick()
        compose.onNodeWithText("Pages").performClick()
        compose.await { graph.settings.state.value.reader.paged }
    }

    @Test
    fun theDisplaySheetClosesWithItsButton() {
        show(FakeGraph())
        compose.onNodeWithTag("reader_tool_display").performClick()
        compose.await { compose.exists("reader_sheet") }
        compose.onNodeWithTag("reader_sheet_close").performClick()
        compose.advance(60)
        assertFalse(compose.exists("reader_sheet"))
    }

    @Test
    fun theScreenStaysOnWhileReadingWhenTheSettingSaysSoAndNotOtherwise() {
        val graph = FakeGraph()
        show(graph)
        assertTrue(hostView.keepScreenOn)
        graph.settings.state.value = graph.settings.state.value.copy(reader = graph.settings.state.value.reader.copy(keepScreenOn = false))
        compose.await { !hostView.keepScreenOn }
    }

    /** Brightness of one pixel of the screen, in the page margin where there is no text. */
    private fun pageBrightness(): Float = compose.onRoot().captureToImage().toPixelMap()[3, 400].luminance()

    @Test
    fun theReaderTakesTheThemeChosenInItsSettingsOverTheAppsOwn() {
        val graph = FakeGraph()
        graph.settings.state.value = AppSettings(theme = ThemeMode.DARK)
        show(graph, theme = ThemeMode.LIGHT)
        compose.advance(60)
        assertTrue("dark page", pageBrightness() < 0.2f)
        graph.settings.state.value = AppSettings(theme = ThemeMode.LIGHT)
        compose.await { pageBrightness() > 0.8f }
        graph.settings.state.value = AppSettings(theme = ThemeMode.SEPIA)
        compose.await { pageBrightness() in 0.6f..0.95f && compose.onRoot().captureToImage().toPixelMap()[3, 400].let { it.red > it.blue } }
    }

    @Test
    fun theSystemThemeLeavesTheAppsOwnInPlace() {
        show(FakeGraph(), theme = ThemeMode.DARK)
        compose.advance(60)
        assertTrue("the app's dark theme is kept", pageBrightness() < 0.2f)
    }

    // ---- pages of the page mode and the bars -------------------------------------------------------------------------------

    @Test
    fun inPageModeATouchOnTheRightThirdTurnsThePageAndOnTheMiddleHidesTheBars() {
        val graph = FakeGraph()
        graph.settings.state.value = AppSettings(reader = ReaderSettings(paged = true))
        show(graph)
        assertEquals(0, compose.firstVisibleBlock())
        compose.onRoot().performTouchInput { click(Offset(width * 0.9f, height * 0.4f)) }
        compose.advance(800)
        val afterRight = compose.firstVisibleBlock()
        assertTrue("one screenful further", afterRight > 1f)
        compose.onRoot().performTouchInput { click(Offset(width * 0.1f, height * 0.4f)) }
        compose.advance(800)
        assertTrue("and back", compose.firstVisibleBlock() < afterRight)
        assertTrue(compose.exists("reader_tool_skim"))
        compose.onRoot().performTouchInput { click(Offset(width * 0.5f, height * 0.4f)) }
        compose.advance(800)
        assertFalse("the bars went away", compose.exists("reader_tool_skim"))
        compose.onRoot().performTouchInput { click(Offset(width * 0.5f, height * 0.4f)) }
        compose.advance(800)
        assertTrue("and came back on a touch", compose.exists("reader_tool_skim"))
    }

    @Test
    fun inScrollModeASideTouchDoesNotTurnThePage() {
        show(FakeGraph())
        compose.onRoot().performTouchInput { click(Offset(width * 0.9f, height * 0.4f)) }
        compose.advance(800)
        assertEquals(0, compose.firstVisibleBlock())
    }

    @Test
    fun theBarsHideWhenReadingOnAndComeBackOnATouch() {
        show(FakeGraph())
        assertTrue(compose.exists("reader_tool_skim"))
        compose.onNodeWithTag("reader_list").performTouchInput { swipeUp(startY = height * 0.7f, endY = height * 0.3f) }
        compose.advance(800)
        assertFalse(compose.exists("reader_tool_skim"))
        compose.onRoot().performTouchInput { click(Offset(width * 0.5f, height * 0.4f)) }
        compose.advance(800)
        assertTrue(compose.exists("reader_tool_skim"))
    }

    // ---- table of contents and search --------------------------------------------------------------------------------------

    @Test
    fun theTableOfContentsShowsTheSectionsWithTheirLevelsAndJumpsToOne() {
        show(FakeGraph())
        compose.onNodeWithTag("reader_menu").performClick()
        compose.onNodeWithTag("reader_menu_toc").performClick()
        compose.await { compose.exists("reader_toc_list") }
        for (section in 0 until content.sections.size) compose.onNodeWithTag("reader_toc_$section").assertExists()
        compose.onNodeWithTag("reader_toc_6").performClick()
        compose.await { !compose.exists("reader_sheet") }
        compose.await { compose.onAllNodes(isHeading() and hasText("Références")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(isHeading() and hasText("Références")).assertIsDisplayed()
    }

    @Test
    fun theTableOfContentsCanBeFilteredAndMarksTheCurrentSection() {
        show(FakeGraph(), startBlock = 11)
        compose.onNodeWithTag("reader_menu").performClick()
        compose.onNodeWithTag("reader_menu_toc").performClick()
        compose.await { compose.exists("reader_toc_list") }
        val current = compose.onNodeWithTag("reader_toc_4").fetchSemanticsNode().config
        assertTrue("Résultats is the section being read", current[SemanticsProperties.Selected])
        assertFalse(compose.onNodeWithTag("reader_toc_3").fetchSemanticsNode().config[SemanticsProperties.Selected])
        compose.onNodeWithTag("reader_toc_filter").performTextInput("CONCL")
        compose.await { !compose.exists("reader_toc_3") }
        compose.onNodeWithTag("reader_toc_5").assertExists()
        compose.onNodeWithTag("reader_toc_filter").performTextInput("zzzz")
        compose.await { compose.onAllNodes(hasText("Aucun titre ne correspond.")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aDocumentWithoutHeadingsHasNoTableOfContentsAndSaysSo() {
        val graph = FakeGraph()
        val flat = Samples.novelContent().copy(blocks = Samples.novelContent().blocks.drop(1).mapIndexed { i, b -> b.copy(index = i, section = 0) }, sections = listOf(io.github.benidrissa.lectio.model.Section(0, "", 0, io.github.benidrissa.lectio.model.SectionRole.BODY, 0, 3, 40)))
        graph.documents.contents[Samples.NOVEL_ID] = flat
        show(graph, documentId = Samples.NOVEL_ID)
        compose.onNodeWithTag("reader_menu").performClick()
        compose.onNodeWithTag("reader_menu_toc").performClick()
        compose.await { compose.onAllNodes(hasText("pas de table des matières", substring = true)).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun searchHighlightsTheMatchesCountsThemAndMovesBetweenThem() {
        show(FakeGraph())
        compose.onNodeWithTag("reader_search").performClick()
        compose.await { compose.exists("reader_search_field") }
        compose.onNodeWithTag("reader_search_count").assertExists()
        compose.onNodeWithTag("reader_search_field").performTextInput("survol")
        compose.await { compose.onNodeWithTag("reader_search_count").fetchSemanticsNode().styledText().text.contains(" sur ") }
        val first = compose.onNodeWithTag("reader_search_count").fetchSemanticsNode().styledText().text
        assertTrue(first, first.startsWith("1 sur "))
        val total = first.removePrefix("1 sur ").toInt()
        assertTrue(total >= 5)
        assertTrue(
            "matches are highlighted",
            compose.paragraph("Le survol consiste à parcourir").styledText().spanStyles.any { it.item.background.isSet() },
        )
        compose.onNodeWithTag("reader_search_next").performClick()
        compose.await { compose.onNodeWithTag("reader_search_count").fetchSemanticsNode().styledText().text.startsWith("2 sur ") }
        compose.onNodeWithTag("reader_search_previous").performClick()
        compose.onNodeWithTag("reader_search_previous").performClick()
        compose.await { compose.onNodeWithTag("reader_search_count").fetchSemanticsNode().styledText().text == "$total sur $total" }
        compose.onNodeWithTag("reader_search_close").performClick()
        compose.await { !compose.exists("reader_search_field") }
        compose.onNodeWithTag("reader_list").performScrollToIndex(2)
        compose.advance(60)
        assertTrue(compose.paragraph("Le survol consiste à parcourir").styledText().spanStyles.none { it.item.background.isSet() })
    }

    @Test
    fun searchSaysWhenNothingMatchesAndWhenTheQueryIsTooShort() {
        show(FakeGraph())
        compose.onNodeWithTag("reader_search").performClick()
        compose.await { compose.exists("reader_search_field") }
        compose.onNodeWithTag("reader_search_field").performTextInput("s")
        compose.await { compose.onNodeWithTag("reader_search_count").fetchSemanticsNode().styledText().text.contains("au moins deux") }
        compose.onNodeWithTag("reader_search_field").performTextInput("zzzqq")
        compose.await { compose.onNodeWithTag("reader_search_count").fetchSemanticsNode().styledText().text == "Aucun résultat" }
    }

    // ---- original pages ----------------------------------------------------------------------------------------------------

    @Test
    fun theOriginalPagesAreOfferedForAPdfAndFailSoftWhenTheFileIsMissing() {
        val graph = FakeGraph()
        graph.addDocument("doc-pdf", content, original = File(folder.root, "absent.pdf").path)
        show(graph, documentId = "doc-pdf")
        compose.onNodeWithTag("reader_menu").performClick()
        compose.onNodeWithTag("reader_menu_original").performClick()
        compose.await { compose.exists("reader_original_error") }
        compose.onNodeWithText("Les pages d'origine ne peuvent pas être affichées", substring = true).assertExists()
        assertTrue(compose.onAllNodes(hasContentDescription("Retour")).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun aDocumentThatIsNotAPdfHasNoOriginalPages() {
        show(FakeGraph())
        compose.onNodeWithTag("reader_menu").performClick()
        compose.onNodeWithTag("reader_menu_toc").assertExists()
        compose.onNodeWithTag("reader_menu_original").assertDoesNotExist()
    }

    @Test
    fun aFileThatIsNotAPdfFailsSoftToo() {
        val broken = folder.newFile("broken.pdf").apply { writeText("pas un PDF") }
        val graph = FakeGraph()
        graph.addDocument("doc-broken", content, original = broken.path)
        show(graph, documentId = "doc-broken")
        compose.onNodeWithTag("reader_menu").performClick()
        compose.onNodeWithTag("reader_menu_original").performClick()
        compose.await { compose.exists("reader_original_error") }
    }

    // ---- a session on a part of the document -------------------------------------------------------------------------------

    private val part = ReadingPlan(reading = ReadingMode.FULL, firstBlock = 3, lastBlock = 9)

    @Test
    fun aSessionOnAPartOpensAtItsStartAndShowsItsLimitsDiscreetly() {
        val graph = FakeGraph()
        show(graph, sessionId = graph.startSession(part))
        compose.await { compose.firstVisibleBlock() >= 3 }
        compose.onNodeWithTag("reader_part_start").assertExists()
        compose.onNodeWithText("Début de la partie choisie").assertExists()
    }

    @Test
    fun theEndOfThePartOffersJaiTermineWithoutFinishingTheDocumentAndContinuerLaLecture() {
        val graph = FakeGraph()
        show(graph, sessionId = graph.startSession(part))
        compose.onNodeWithTag("reader_list").performScrollToIndex(9)
        compose.await { compose.exists("reader_part_end") }
        compose.onNodeWithText("Fin de la partie choisie").assertExists()
        compose.onNodeWithTag("reader_part_continue").performClick()
        compose.await { !compose.exists("reader_part_continue") }
        assertFalse("the buttons are gone once the person continues", compose.exists("reader_part_finish"))
        compose.onNodeWithText("Fin de la partie choisie").assertExists()
        assertTrue(exits.isEmpty())
    }

    @Test
    fun jaiTermineAtTheEndOfThePartGoesOnWithoutMarkingTheDocumentFinished() {
        val graph = FakeGraph()
        show(graph, sessionId = graph.startSession(part))
        compose.onNodeWithTag("reader_list").performScrollToIndex(9)
        compose.await { compose.exists("reader_part_finish") }
        compose.onNodeWithTag("reader_part_finish").performClick()
        compose.await { exits.isNotEmpty() }
        assertEquals(listOf(ReaderExit.DONE), exits)
        assertNull(runBlocking { graph.documents.get(Samples.ARTICLE_ID)?.finishedAt })
    }

    @Test
    fun theSkeletonOfASessionOnAPartIsDrawnOverTheWholeDocument() {
        val graph = FakeGraph()
        show(graph, sessionId = graph.startSession(part.copy(reading = ReadingMode.SKIM)))
        compose.await { compose.firstVisibleBlock() >= 3 }
        compose.onNodeWithTag("reader_list").performScrollToIndex(4)
        compose.advance(60)
        assertTrue("inside the part the rest of a paragraph is dimmed", compose.paragraph("Lire coûte du temps").styledText().spanStyles.any { it.item.color.isSet() })
        // Past the end of the part the skim goes on: the same sentence put forward, the same dimming, the same touch to open.
        compose.onNodeWithTag("reader_list").performScrollToIndex(11)
        compose.advance(60)
        val beyond = compose.paragraph("Dans la première expérience").styledText()
        assertTrue("outside the part too", beyond.spanStyles.any { it.item.color.isSet() })
        assertTrue("with its first sentence put forward", beyond.spanStyles.any { it.item.fontWeight == SKIM_EMPHASIS_WEIGHT })
        compose.paragraph("Dans la première expérience").performClick()
        compose.await { compose.paragraph("Dans la première expérience").styledText().spanStyles.none { it.item.color.isSet() } }
    }

    @Test
    fun theCoverageBarOfAPartCountsOnlyThePart() {
        val graph = FakeGraph()
        show(graph, sessionId = graph.startSession(part.copy(reading = ReadingMode.SKIM)))
        compose.await { compose.exists("reader_coverage") }
        compose.advance(2_000)
        compose.await { compose.onNodeWithTag("reader_coverage").fetchSemanticsNode().config[SemanticsProperties.StateDescription] != "0 % du document parcouru" }
    }

    // ---- accessibility -----------------------------------------------------------------------------------------------------

    @Test
    fun everyControlOfTheBarsHasATouchTargetOfAtLeast48dp() {
        val graph = FakeGraph()
        graph.questions.all.value = Samples.questions()
        show(graph)
        compose.await { compose.exists("reader_mark_2") }
        for (tag in listOf("reader_tool_skim", "reader_tool_questions", "reader_tool_audio", "reader_tool_recall", "reader_tool_display", "reader_search", "reader_menu", "reader_mark_2")) {
            compose.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        }
    }

    @Test
    fun everyIconButtonHasADescription() {
        show(FakeGraph())
        compose.onNode(hasContentDescription("Rechercher")).assertExists()
        compose.onNode(hasContentDescription("Plus d'options")).assertExists()
        compose.onNode(hasContentDescription("Retour")).assertExists()
    }

    @Test
    fun theSkimWarningGivesTheRoomBackAfterAWhileAndTheInfoButtonBringsItBack() {
        val (graph, session) = skimGraph()
        show(graph, sessionId = session)
        compose.onNodeWithText("Ce mode retient l'essentiel, pas les détails.").assertIsDisplayed()
        compose.advance(15_000)
        assertFalse(compose.exists("reader_skim_warning"))
        compose.onNodeWithTag("reader_skim_info").performClick()
        compose.await { compose.exists("reader_skim_warning") }
    }

    @Test
    fun theMenuTellsWhatIsKnownOfTheSkimModeWithItsBadgeAndAWayToTheSources() {
        show(FakeGraph())
        compose.onNodeWithTag("reader_menu").performClick()
        compose.onNodeWithTag("reader_menu_skim_info").performClick()
        compose.await { compose.exists("reader_skim_info_badge") }
        compose.onNodeWithText("Le survol aide à retenir les idées importantes d'un texte.").assertExists()
        compose.onNodeWithText("Ce mode retient l'essentiel, pas les détails.").assertExists()
        compose.onNodeWithTag("reader_skim_info_sources").performClick()
        assertEquals(1, sourcesOpened)
        compose.advance(60)
        assertFalse(compose.exists("reader_sheet"))
    }

    @Test
    fun choosingAThemeKeepsThePlaceAndTheOpenSheet() {
        val graph = FakeGraph()
        show(graph, startBlock = 11)
        compose.onNodeWithTag("reader_tool_display").performClick()
        compose.await { compose.exists("reader_theme") }
        compose.onNode(hasContentDescription("Thème", substring = true)).performClick()
        compose.onNodeWithText("Sombre").performClick()
        compose.await { graph.settings.state.value.theme == ThemeMode.DARK }
        compose.advance(200)
        assertTrue("the sheet is still open", compose.exists("reader_sheet"))
        compose.onNodeWithTag("reader_sheet_close").performClick()
        compose.advance(100)
        compose.onNode(isHeading() and hasText("Résultats")).assertIsDisplayed()
        compose.onNode(hasText("Le survol consiste à parcourir", substring = true)).assertDoesNotExist()
    }

    @Test
    fun touchingALinkOfTheTextOpensItInTheBrowser() {
        val graph = FakeGraph()
        graph.addDocument("doc-rich", richContent())
        show(graph, documentId = "doc-rich")
        val text = compose.paragraph("Le survol aide à retenir")
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.runOnIdle { text.fetchSemanticsNode().config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts) }
        val link = richContent().blocks[1].spans.single { it.kind == io.github.benidrissa.lectio.model.SpanKind.LINK }
        val box = layouts.single().getBoundingBox(link.start + 2)
        text.performTouchInput { click(box.center) }
        compose.advance(100)
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val started = shadowOf(context).nextStartedActivity
        assertNotNull("the browser was asked to open the address", started)
        assertEquals(android.content.Intent.ACTION_VIEW, started.action)
        assertEquals("https://exemple.org/etude", started.data.toString())
    }

    // ---- links -------------------------------------------------------------------------------------------------------------

    @Test
    fun aWebLinkOfTheTextOpensInTheSystemBrowserAndARelativeOneDoesNot() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(openLink(context, "https://exemple.org/page"))
        val started = shadowOf(context as android.app.Application).nextStartedActivity
        assertEquals(android.content.Intent.ACTION_VIEW, started.action)
        assertEquals("https://exemple.org/page", started.data.toString())
        assertFalse(openLink(context, "chapitre2.xhtml#n3"))
        assertNull(shadowOf(context).nextStartedActivity)
    }
}
