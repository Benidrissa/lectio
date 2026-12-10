package io.github.benidrissa.lectio.feature.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The real sheet, in its window, over the fake graph. The window is tall so that the whole column is on screen. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h2400dp-xhdpi")
class PlayerSheetTest {
    @get:Rule val compose = createComposeRule()

    private var dismissed = 0
    private var openedVoices = 0
    private var openedSources = 0

    private fun render(graph: LectioGraph, theme: ThemeMode = ThemeMode.LIGHT) {
        compose.setContent {
            Themed(graph, theme) {
                AudioPlayerSheet(
                    onDismiss = { dismissed++ },
                    onOpenVoices = { openedVoices++ },
                    onOpenSources = { openedSources++ },
                )
            }
        }
        compose.waitForIdle()
    }

    private fun exists(text: String): Boolean = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun awaitText(text: String) = compose.waitUntil(5_000) { exists(text) }

    private fun tagged(tag: String): Boolean = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun setSlider(tag: String, value: Float) {
        compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
        compose.waitForIdle()
    }

    private fun recording(): Pair<GraphWithAudio, RecordingAudio> {
        val base = FakeGraph()
        val audio = RecordingAudio(base.audio)
        return GraphWithAudio(base, audio) to audio
    }

    // ---- the title and the sentence ----------------------------------------------------------------------------------------

    @Test fun showsTheTitleOfTheDocument() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        compose.onNodeWithText(Samples.article().title).assertIsDisplayed()
        compose.onNodeWithText("Lecteur audio").assertIsDisplayed()
    }

    @Test fun showsTheSentenceBeingSpokenFromTheDocument() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        awaitText(ARTICLE_SENTENCE)
        compose.onNodeWithTag(SENTENCE_TAG).assertIsDisplayed()
        assertEquals("La lecture accélérée mot par mot promet des vitesses spectaculaires.", ARTICLE_SENTENCE)
    }

    @Test fun followsTheVoiceFromOneSentenceToTheNext() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        awaitText(ARTICLE_SENTENCE)
        graph.audio.set(playing().copy(sentence = 2))
        val next = Samples.articleContent().blocks[4].let { block ->
            block.text.substring(block.sentenceStarts[2]).trim()
        }
        awaitText(next)
        assertTrue(!exists(ARTICLE_SENTENCE))
    }

    @Test fun aHeadingBeingReadIsShownWhole() {
        val graph = FakeGraph()
        graph.audio.set(playing().copy(block = 3, sentence = null))
        render(graph)
        awaitText("Introduction")
        compose.onNodeWithTag(SENTENCE_TAG).assertIsDisplayed()
    }

    @Test fun keepsTheLastSentenceBetweenTwoItems() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        awaitText(ARTICLE_SENTENCE)
        // A signal between two sections has no block: the text must not blink.
        graph.audio.set(playing().copy(block = null, sentence = null, index = 7))
        compose.waitForIdle()
        assertTrue(exists(ARTICLE_SENTENCE))
    }

    @Test fun saysWhenTheVoiceIsBeingPrepared() {
        val graph = FakeGraph()
        graph.audio.set(playing(AudioStatus.PREPARING).copy(block = null, sentence = null))
        render(graph)
        // Once in the sentence card; the preparation is also what the card says in place of a sentence.
        assertTrue(compose.onAllNodesWithText("Préparation de la voix…").fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun saysWhenTheReadingIsOver() {
        val graph = FakeGraph()
        graph.audio.set(playing(AudioStatus.ENDED).copy(block = null, sentence = null))
        render(graph)
        compose.onNodeWithText(str(R.string.player_sentence_ended)).assertIsDisplayed()
    }

    @Test fun saysSoWhenNothingIsPlaying() {
        render(FakeGraph())
        compose.onNodeWithText("Aucune lecture en cours.").assertIsDisplayed()
        assertTrue(!tagged(PLAY_TAG))
        assertEquals(0, dismissed)
    }

    @Test fun closesByItselfWhenTheVoiceStops() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        assertEquals(0, dismissed)
        graph.audio.set(AudioState())
        compose.waitForIdle()
        assertEquals(1, dismissed)
    }

    // ---- the transport buttons ---------------------------------------------------------------------------------------------

    @Test fun theBigButtonPausesAndPlays() {
        val (graph, audio) = recording()
        audio.fake.set(playing(AudioStatus.PLAYING))
        render(graph)
        compose.onNodeWithTag(PLAY_TAG).assertIsDisplayed()
        compose.onNodeWithContentDescription(str(R.string.player_pause)).performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription(str(R.string.player_play)).performClick()
        compose.waitForIdle()
        assertEquals(listOf("pause", "play"), audio.calls)
    }

    @Test fun theButtonsJumpInTimeAndRepeat() {
        val (graph, audio) = recording()
        audio.fake.set(playing())
        render(graph)
        compose.onNodeWithContentDescription(str(R.string.player_back30)).performClick()
        compose.onNodeWithContentDescription(str(R.string.player_back10)).performClick()
        compose.onNodeWithContentDescription(str(R.string.player_forward10)).performClick()
        compose.onNodeWithContentDescription(str(R.string.player_forward30)).performClick()
        compose.onNodeWithText(str(R.string.player_repeat)).performClick()
        assertEquals(listOf("rewind:30", "rewind:10", "forward:10", "forward:30", "repeat"), audio.calls)
    }

    @Test fun theJumpLabelsUseTheMinusSignAndNonBreakingSpaces() {
        assertEquals("\u221210\u00A0s", str(R.string.player_back10_label))
        assertEquals("\u221230\u00A0s", str(R.string.player_back30_label))
        assertEquals("+10\u00A0s", str(R.string.player_forward10_label))
        assertEquals("+30\u00A0s", str(R.string.player_forward30_label))
    }

    @Test fun stopStopsTheVoiceAndClosesTheSheet() {
        val (graph, audio) = recording()
        audio.fake.set(playing())
        render(graph)
        compose.onNodeWithTag(STOP_TAG).performClick()
        compose.waitForIdle()
        assertEquals(listOf("stop"), audio.calls)
        assertTrue(dismissed >= 1)
        assertEquals(AudioStatus.IDLE, audio.fake.state.value.status)
    }

    @Test fun retriesAfterAFailure() {
        val (graph, audio) = recording()
        audio.fake.set(AudioState(status = AudioStatus.ERROR, documentId = Samples.ARTICLE_ID, title = "T", total = 24, error = AudioError.VOICE_FAILED))
        render(graph)
        compose.onNodeWithContentDescription(str(R.string.player_retry)).performClick()
        assertEquals(listOf("play"), audio.calls)
    }

    @Test fun thePositionSliderMovesTheVoice() {
        val graph = FakeGraph()
        graph.startArticle()
        render(graph)
        compose.onNodeWithText(str(R.string.player_progress_state, "1", graph.audio.state.value.total.toString())).assertIsDisplayed()
        setSlider(POSITION_TAG, 5f)
        assertEquals(5, graph.audio.state.value.index)
        compose.onNodeWithText(str(R.string.player_progress_state, "6", graph.audio.state.value.total.toString())).assertIsDisplayed()
    }

    // ---- speed -------------------------------------------------------------------------------------------------------------

    @Test fun theSliderChangesTheSpeedOfTheController() {
        val (graph, audio) = recording()
        audio.fake.set(playing())
        render(graph)
        compose.onNodeWithTag(SPEED_VALUE_TAG).assertIsDisplayed()
        setSlider(SPEED_SLIDER_TAG, 1.8f)
        assertEquals(1.8f, audio.fake.state.value.speed, 0f)
        assertTrue(audio.calls.last().startsWith("speed:1.8"))
        compose.onNodeWithText("1,8×").assertIsDisplayed()
        setSlider(SPEED_SLIDER_TAG, 0.8f)
        assertEquals(0.8f, audio.fake.state.value.speed, 0f)
    }

    @Test fun theQuickValuesChangeTheSpeed() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        listOf("1,5×" to 1.5f, "0,8×" to 0.8f, "2×" to 2f, "1×" to 1f).forEach { (label, speed) ->
            compose.onNode(hasText(label) and hasClickAction()).performClick()
            compose.waitForIdle()
            assertEquals(label, speed, graph.audio.state.value.speed, 0f)
        }
    }

    @Test fun theReminderAppearsOnlyAboveOneAndAHalf() {
        val graph = FakeGraph()
        graph.audio.set(playing(speed = 1f))
        render(graph)
        val reminder = "Au-delà de 1,5×, la compréhension baisse : c'est le même compromis que pour la lecture rapide."
        assertEquals(reminder, str(R.string.player_speed_reminder))
        listOf(0.8f, 1f, 1.2f, 1.5f).forEach { speed ->
            graph.audio.set(playing(speed = speed))
            compose.waitForIdle()
            assertTrue("no reminder at $speed", !tagged(SPEED_REMINDER_TAG) && !exists(reminder))
        }
        listOf(1.6f, 1.8f, 2f).forEach { speed ->
            graph.audio.set(playing(speed = speed))
            compose.waitForIdle()
            assertTrue("reminder at $speed", tagged(SPEED_REMINDER_TAG))
            compose.onNodeWithText(reminder).assertIsDisplayed()
        }
        graph.audio.set(playing(speed = 1.5f))
        compose.waitForIdle()
        assertTrue(!tagged(SPEED_REMINDER_TAG))
    }

    @Test fun theReminderAppearsWhenTheSliderPassesOneAndAHalf() {
        val (graph, audio) = recording()
        audio.fake.set(playing(speed = 1.4f))
        render(graph)
        assertTrue(!tagged(SPEED_REMINDER_TAG))
        setSlider(SPEED_SLIDER_TAG, 1.9f)
        assertTrue(tagged(SPEED_REMINDER_TAG))
    }

    // ---- sleep timer -------------------------------------------------------------------------------------------------------

    private fun dropdown(current: String) = compose.onNodeWithContentDescription(str(R.string.player_section_sleep) + ": " + current)

    @Test fun sleepTimerIsOffByDefault() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        dropdown("Désactivée").assertIsDisplayed()
        assertTrue(!tagged(SLEEP_CANCEL_TAG))
    }

    @Test fun theSleepTimerIsSetFromTheDropdown() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        dropdown("Désactivée").performClick()
        compose.waitForIdle()
        // Every choice of the design is offered.
        listOf("5 minutes", "15 minutes", "30 minutes", "60 minutes").forEach { assertTrue(it, exists(it)) }
        compose.onNodeWithText("15 minutes").performClick()
        compose.waitForIdle()
        assertNotNull(graph.audio.state.value.sleepTimerEndsAt)
        dropdown("15 minutes").assertIsDisplayed()
        assertTrue(tagged(SLEEP_LEFT_TAG))
    }

    @Test fun theSleepTimerIsCancelledByTheButton() {
        val (graph, audio) = recording()
        audio.fake.set(playing())
        render(graph)
        dropdown("Désactivée").performClick()
        compose.onNodeWithText("30 minutes").performClick()
        compose.waitForIdle()
        assertEquals("sleep:30", audio.calls.last())
        compose.onNodeWithTag(SLEEP_CANCEL_TAG).performClick()
        compose.waitForIdle()
        assertEquals("sleep:null", audio.calls.last())
        assertNull(audio.fake.state.value.sleepTimerEndsAt)
        assertTrue(!tagged(SLEEP_CANCEL_TAG))
        dropdown("Désactivée").assertIsDisplayed()
    }

    @Test fun theSleepTimerIsCancelledByChoosingOff() {
        val (graph, audio) = recording()
        audio.fake.set(playing())
        render(graph)
        dropdown("Désactivée").performClick()
        compose.onNodeWithText("5 minutes").performClick()
        compose.waitForIdle()
        assertNotNull(audio.fake.state.value.sleepTimerEndsAt)
        dropdown("5 minutes").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Désactivée").performClick()
        compose.waitForIdle()
        assertEquals("sleep:null", audio.calls.last())
        assertNull(audio.fake.state.value.sleepTimerEndsAt)
    }

    // ---- errors ------------------------------------------------------------------------------------------------------------

    @Test fun everyErrorShowsItsMessage() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        assertTrue(!tagged(ERROR_TAG))
        mapOf(
            AudioError.NO_VOICE to "Aucune voix n'est prête pour la langue du texte lu.",
            AudioError.VOICE_FAILED to "La voix n'a pas pu être générée.",
            AudioError.STORAGE_FULL to str(R.string.player_error_storage_full),
            AudioError.OTHER to str(R.string.player_error_other),
            AudioError.TRANSLATION_STOPPED to str(R.string.player_error_translation_stopped),
        ).forEach { (error, message) ->
            val status = if (error == AudioError.STORAGE_FULL) AudioStatus.PLAYING else AudioStatus.ERROR
            graph.audio.set(playing(status).copy(error = error))
            compose.waitForIdle()
            assertTrue("$error", exists(message))
            compose.onNodeWithTag(ERROR_TAG).assertIsDisplayed()
        }
    }

    @Test fun noVoiceLeadsToTheChoiceOfAVoice() {
        val graph = FakeGraph()
        graph.audio.set(AudioState(status = AudioStatus.ERROR, documentId = Samples.ARTICLE_ID, title = "T", error = AudioError.NO_VOICE))
        render(graph)
        compose.onNode(hasText(str(R.string.player_voice_choose)) and hasAnyAncestor(hasTestTag(ERROR_TAG))).performClick()
        assertEquals(1, openedVoices)
    }

    @Test fun aFullStorageHasNoButtonToChooseAVoice() {
        val graph = FakeGraph()
        graph.audio.set(playing().copy(error = AudioError.STORAGE_FULL))
        render(graph)
        compose.onNodeWithTag(ERROR_TAG).assertIsDisplayed()
        compose.onNode(hasText(str(R.string.player_voice_choose)) and hasAnyAncestor(hasTestTag(ERROR_TAG))).assertDoesNotExist()
    }

    @Test fun afterAFailureTheEmptySentenceCardIsLeftOut() {
        val graph = FakeGraph()
        graph.audio.set(AudioState(status = AudioStatus.ERROR, documentId = Samples.ARTICLE_ID, title = "T", total = 24, error = AudioError.VOICE_FAILED))
        render(graph)
        compose.onNodeWithTag(ERROR_TAG).assertIsDisplayed()
        assertTrue(!tagged(SENTENCE_TAG))
    }

    @Test fun afterAFailureOnlyRetryAndStopRemain() {
        val graph = FakeGraph()
        graph.audio.set(AudioState(status = AudioStatus.ERROR, documentId = Samples.ARTICLE_ID, title = "T", total = 24, error = AudioError.VOICE_FAILED))
        render(graph)
        compose.onNodeWithTag(PLAY_TAG).assertIsDisplayed()
        compose.onNodeWithTag(STOP_TAG).assertIsDisplayed()
        for (tag in listOf(BACK30_TAG, BACK10_TAG, FORWARD10_TAG, FORWARD30_TAG, REPEAT_TAG, POSITION_TAG)) assertTrue(tag, !tagged(tag))
    }

    @Test fun withoutAVoiceThereIsNothingToPlay() {
        val graph = FakeGraph()
        graph.audio.set(AudioState(status = AudioStatus.ERROR, documentId = Samples.ARTICLE_ID, title = "T", total = 24, error = AudioError.NO_VOICE))
        render(graph)
        assertTrue(!tagged(PLAY_TAG))
        compose.onNodeWithTag(STOP_TAG).assertIsDisplayed()
        compose.onNodeWithTag(VOICE_CHANGE_TAG).assertIsDisplayed()
    }

    @Test fun noErrorBannerWhenAllIsWell() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        assertTrue(!tagged(ERROR_TAG))
    }

    // ---- the voice ---------------------------------------------------------------------------------------------------------

    @Test fun showsTheVoiceItsEngineAndThatItIsAnAI() {
        val graph = FakeGraph()
        graph.audio.set(playing(voice = systemVoice))
        render(graph)
        compose.onNodeWithTag(VOICE_NAME_TAG).assertIsDisplayed()
        compose.onNodeWithText("Voix du téléphone (français)").assertIsDisplayed()
        assertEquals("Voix du téléphone", str(R.string.player_engine_system))
        compose.onNodeWithText("Voix du téléphone").assertIsDisplayed()
        compose.onNodeWithText("Cette voix est générée par une IA.").assertIsDisplayed()
    }

    @Test fun anEmbeddedModelIsSaidSimply() {
        val graph = FakeGraph()
        graph.audio.set(playing(voice = embeddedVoice))
        render(graph)
        compose.onNodeWithText("Siwis (Piper)").assertIsDisplayed()
        compose.onNodeWithText("Modèle sur le téléphone").assertIsDisplayed()
        compose.onNodeWithText("Cette voix est générée par une IA.").assertIsDisplayed()
    }

    @Test fun changeVoiceOpensTheVoices() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        compose.onNodeWithText("Changer de voix").performClick()
        assertEquals(1, openedVoices)
    }

    @Test fun withoutAVoiceOneIsAskedFor() {
        val graph = FakeGraph()
        graph.audio.set(playing(AudioStatus.PREPARING, voice = null))
        render(graph)
        compose.onNodeWithText(str(R.string.player_voice_none_for_language)).assertIsDisplayed()
        assertTrue(!exists("Cette voix est générée par une IA."))
        compose.onNodeWithTag(VOICE_CHANGE_TAG).performClick()
        assertEquals(1, openedVoices)
    }

    // ---- prepare everything ------------------------------------------------------------------------------------------------

    @Test fun showsTheProgressOfThePreparation() {
        val graph = FakeGraph()
        graph.audio.set(playing().copy(total = 20, preparedItems = 5))
        render(graph)
        compose.onNode(hasText("Préparer tout l'audio") and isHeading()).assertIsDisplayed()
        compose.onNodeWithText("Préparé à l'avance : 5 sur 20").assertIsDisplayed()
        compose.onNodeWithTag(PREPARE_PROGRESS_TAG).assertIsDisplayed()
        // The one line that says when it helps.
        compose.onNodeWithText(str(R.string.player_prepare_why)).assertIsDisplayed()
    }

    @Test fun aTranslationIsNeverPreparedForTheWholeDocument() {
        val graph = FakeGraph()
        graph.audio.set(playing().copy(total = 20, preparedItems = 5, translated = true, text = "Une phrase.", preparable = false))
        render(graph)
        assertTrue(!tagged(PREPARE_TAG))
        compose.onNodeWithText(str(R.string.player_prepare_why)).assertDoesNotExist()
        graph.audio.set(playing().copy(total = 20, preparedItems = 5))
        compose.waitForIdle()
        assertTrue(tagged(PREPARE_TAG))
    }

    @Test fun prepareAllCallsTheControllerAndThenShowsItIsDone() {
        val graph = FakeGraph()
        graph.audio.set(playing().copy(total = 20, preparedItems = 5))
        render(graph)
        compose.onNodeWithTag(PREPARE_TAG).performClick()
        compose.waitForIdle()
        assertEquals(20, graph.audio.state.value.preparedItems)
        compose.onNodeWithText("Tout l'audio est prêt.").assertIsDisplayed()
        assertTrue(!tagged(PREPARE_TAG))
    }

    @Test fun whileItWorksTheButtonSaysSoAndWaits() {
        val (graph, audio) = recording()
        audio.fake.set(playing().copy(total = 20, preparedItems = 5))
        render(graph)
        compose.onNodeWithTag(PREPARE_TAG).assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(listOf("prepareAll"), audio.calls)
        compose.onNodeWithTag(PREPARE_TAG).assertIsNotEnabled()
        compose.onNodeWithText(str(R.string.player_prepare_running)).assertIsDisplayed()
        // Progress moves as the player publishes it.
        audio.fake.set(playing().copy(total = 20, preparedItems = 12))
        compose.waitForIdle()
        compose.onNodeWithText("Préparé à l'avance : 12 sur 20").assertIsDisplayed()
    }

    @Test fun aFullStorageStopsThePreparationAndAllowsATryLater() {
        val (graph, audio) = recording()
        audio.fake.set(playing().copy(total = 20, preparedItems = 5))
        render(graph)
        compose.onNodeWithTag(PREPARE_TAG).performClick()
        compose.waitForIdle()
        audio.fake.set(playing().copy(total = 20, preparedItems = 8, error = AudioError.STORAGE_FULL))
        compose.waitForIdle()
        compose.onNodeWithTag(PREPARE_TAG).assertIsEnabled()
    }

    @Test fun preparingIsSuggestedForASlowVoice() {
        val graph = FakeGraph()
        graph.audio.set(playing(voice = embeddedVoice.copy(realTimeFactor = 1.4f)))
        render(graph)
        assertTrue(tagged(PREPARE_SUGGESTION_TAG))
        compose.onNodeWithTag(PREPARE_SUGGESTION_TAG).assertIsDisplayed()
    }

    @Test fun preparingIsNotSuggestedForAFastVoice() {
        val graph = FakeGraph()
        graph.audio.set(playing(voice = embeddedVoice.copy(realTimeFactor = 0.4f)))
        render(graph)
        assertTrue(!tagged(PREPARE_SUGGESTION_TAG))
    }

    @Test fun theMeasureOfTheListOfVoicesCountsWhenTheStateHasNone() {
        val graph = FakeGraph()
        graph.voices.set(listOf(embeddedVoice.copy(realTimeFactor = 2.1f)))
        graph.audio.set(playing(voice = embeddedVoice))
        render(graph)
        assertTrue(tagged(PREPARE_SUGGESTION_TAG))
    }

    @Test fun noSuggestionWhenTheVoiceWasNeverMeasured() {
        val graph = FakeGraph()
        graph.audio.set(playing(voice = embeddedVoice))
        render(graph)
        assertTrue(!tagged(PREPARE_SUGGESTION_TAG))
    }

    // ---- skim, evidence ----------------------------------------------------------------------------------------------------

    @Test fun theAudioSkimIsExplained() {
        val graph = FakeGraph()
        graph.audio.set(playing().copy(skim = true))
        render(graph)
        val note = "Survol audio : seuls les titres, les premières phrases et la conclusion sont lus, avec un signal entre les parties."
        assertEquals(note, str(R.string.player_skim_note))
        compose.onNodeWithText(note).assertIsDisplayed()
    }

    @Test fun noSkimNoteForANormalReading() {
        val graph = FakeGraph()
        graph.audio.set(playing().copy(skim = false))
        render(graph)
        assertTrue(!tagged(SKIM_NOTE_TAG))
    }

    @Test fun theEvidenceNoteAnswersReadOrListen() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        val evidence = graph.coach.evidence(io.github.benidrissa.lectio.model.Technique.LISTENING)
        compose.onNodeWithText("Lire ou écouter ?").assertIsDisplayed()
        compose.onNodeWithText(evidence.summary).assertIsDisplayed()
        compose.onNodeWithContentDescription("Preuve élevée, ${evidence.scope}").assertIsDisplayed()
    }

    @Test fun touchingTheBadgeOpensTheSources() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        val evidence = graph.coach.evidence(io.github.benidrissa.lectio.model.Technique.LISTENING)
        compose.onNodeWithContentDescription("Preuve élevée, ${evidence.scope}").performClick()
        assertEquals(1, openedSources)
        compose.onNodeWithText(str(R.string.player_sources)).performClick()
        assertEquals(2, openedSources)
    }

    // ---- themes ------------------------------------------------------------------------------------------------------------

    @Test fun opensInTheThreeThemes() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        var theme by androidx.compose.runtime.mutableStateOf(ThemeMode.LIGHT)
        compose.setContent { Themed(graph, theme) { AudioPlayerSheet({}, {}, {}) } }
        compose.waitForIdle()
        listOf(ThemeMode.LIGHT, ThemeMode.DARK, ThemeMode.SEPIA).forEach {
            theme = it
            compose.waitForIdle()
            compose.onNodeWithTag(PLAY_TAG).assertIsDisplayed()
        }
    }
}
