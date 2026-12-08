package io.github.benidrissa.lectio.feature.player

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class MiniBarTest {
    @get:Rule val compose = createComposeRule()

    private var opened = 0

    private fun render(graph: LectioGraph) {
        compose.setContent { Themed(graph, ThemeMode.LIGHT) { AudioMiniBar(onOpenPlayer = { opened++ }) } }
        compose.waitForIdle()
    }

    private fun exists(description: String): Boolean = compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()

    private fun recording(): Pair<GraphWithAudio, RecordingAudio> {
        val base = FakeGraph()
        val audio = RecordingAudio(base.audio)
        return GraphWithAudio(base, audio) to audio
    }

    // ---- when it is there --------------------------------------------------------------------------------------------------

    @Test fun absentWhenIdle() {
        render(FakeGraph())
        compose.onNodeWithTag(MINI_BAR_TAG).assertDoesNotExist()
    }

    @Test fun absentOnceTheVoiceHasEnded() {
        val graph = FakeGraph()
        graph.audio.set(playing(AudioStatus.ENDED))
        render(graph)
        compose.onNodeWithTag(MINI_BAR_TAG).assertDoesNotExist()
    }

    @Test fun appearsAndDisappearsWithTheVoice() {
        val graph = FakeGraph()
        render(graph)
        compose.onNodeWithTag(MINI_BAR_TAG).assertDoesNotExist()
        graph.audio.set(playing())
        compose.waitForIdle()
        compose.onNodeWithTag(MINI_BAR_TAG).assertIsDisplayed()
        graph.audio.set(AudioState())
        compose.waitForIdle()
        compose.onNodeWithTag(MINI_BAR_TAG).assertDoesNotExist()
    }

    // ---- play and pause ----------------------------------------------------------------------------------------------------

    @Test fun offersPauseWhilePlaying() {
        val graph = FakeGraph()
        graph.audio.set(playing(AudioStatus.PLAYING))
        render(graph)
        assertTrue(exists(str(R.string.player_pause)))
        assertTrue(!exists(str(R.string.player_play)))
    }

    @Test fun offersPlayWhilePaused() {
        val graph = FakeGraph()
        graph.audio.set(playing(AudioStatus.PAUSED))
        render(graph)
        assertTrue(exists(str(R.string.player_play)))
        assertTrue(!exists(str(R.string.player_pause)))
    }

    @Test fun theButtonFollowsTheState() {
        val graph = FakeGraph()
        graph.audio.set(playing(AudioStatus.PLAYING))
        render(graph)
        compose.onNodeWithContentDescription(str(R.string.player_pause)).performClick()
        compose.waitForIdle()
        assertEquals(AudioStatus.PAUSED, graph.audio.state.value.status)
        compose.onNodeWithContentDescription(str(R.string.player_play)).performClick()
        compose.waitForIdle()
        assertEquals(AudioStatus.PLAYING, graph.audio.state.value.status)
        assertTrue(exists(str(R.string.player_pause)))
    }

    @Test fun playPauseCallsTheController() {
        val (graph, audio) = recording()
        audio.fake.set(playing(AudioStatus.PLAYING))
        render(graph)
        compose.onNodeWithTag(MINI_PLAY_TAG).performClick()
        assertEquals(listOf("pause"), audio.calls)
        compose.waitForIdle()
        compose.onNodeWithTag(MINI_PLAY_TAG).performClick()
        assertEquals(listOf("pause", "play"), audio.calls)
    }

    // ---- the other buttons -------------------------------------------------------------------------------------------------

    @Test fun backTenSecondsCallsTheController() {
        val (graph, audio) = recording()
        audio.fake.set(playing())
        render(graph)
        compose.onNodeWithContentDescription(str(R.string.player_back10)).performClick()
        assertEquals(listOf("rewind:10"), audio.calls)
    }

    @Test fun repeatTheSentenceCallsTheController() {
        val (graph, audio) = recording()
        audio.fake.set(playing())
        render(graph)
        compose.onNodeWithContentDescription(str(R.string.player_repeat)).performClick()
        assertEquals(listOf("repeat"), audio.calls)
    }

    @Test fun theSpeedIsShownAndOpensThePlayer() {
        val graph = FakeGraph()
        graph.audio.set(playing(speed = 1.2f))
        render(graph)
        compose.onNodeWithText("1,2×").assertIsDisplayed()
        compose.onNodeWithContentDescription(str(R.string.player_speed_button, str(R.string.player_speed_spoken, "1,2"))).performClick()
        assertEquals(1, opened)
    }

    @Test fun theArrowAndTheTitleOpenThePlayer() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        compose.onNodeWithContentDescription(str(R.string.player_open)).performClick()
        assertEquals(1, opened)
        compose.onNodeWithText(playing().title).performClick()
        assertEquals(2, opened)
    }

    @Test fun theBarFollowsTheSpeedOfTheController() {
        val graph = FakeGraph()
        graph.audio.set(playing(speed = 1f))
        render(graph)
        compose.onNodeWithText("1×").assertIsDisplayed()
        graph.audio.setSpeed(1.8f)
        compose.waitForIdle()
        compose.onNodeWithText("1,8×").assertIsDisplayed()
    }

    // ---- status and errors -------------------------------------------------------------------------------------------------

    @Test fun saysWhenTheVoiceIsBeingPrepared() {
        val graph = FakeGraph()
        graph.audio.set(playing(AudioStatus.PREPARING))
        render(graph)
        compose.onNodeWithText("Préparation de la voix…").assertIsDisplayed()
    }

    @Test fun saysWhenItWaitsForTheNextSentence() {
        val graph = FakeGraph()
        graph.audio.set(playing(AudioStatus.BUFFERING))
        render(graph)
        compose.onNodeWithText(str(R.string.player_status_buffering)).assertIsDisplayed()
    }

    @Test fun saysNothingWhilePlayingNormally() {
        val graph = FakeGraph()
        graph.audio.set(playing(AudioStatus.PLAYING))
        render(graph)
        compose.onNodeWithText(str(R.string.player_status_preparing)).assertDoesNotExist()
        compose.onNodeWithText(str(R.string.player_status_buffering)).assertDoesNotExist()
    }

    @Test fun noNaturalVoiceIsToldPlainly() {
        val graph = FakeGraph()
        graph.audio.set(AudioState(status = AudioStatus.ERROR, documentId = "doc", title = "Un texte", error = AudioError.NO_VOICE))
        render(graph)
        compose.onNodeWithText("Aucune voix n'est prête pour la langue de ce document.").assertIsDisplayed()
        // Nothing to play without a voice: only the way to the player, where another voice is chosen.
        assertTrue(!exists(str(R.string.player_pause)))
        assertTrue(!exists(str(R.string.player_play)))
        assertTrue(!exists(str(R.string.player_retry)))
        assertTrue(exists(str(R.string.player_open)))
    }

    @Test fun aVoiceFailureIsToldAndCanBeRetried() {
        val (graph, audio) = recording()
        audio.fake.set(AudioState(status = AudioStatus.ERROR, documentId = "doc", title = "Un texte", error = AudioError.VOICE_FAILED))
        render(graph)
        compose.onNodeWithText("La voix n'a pas pu être générée.").assertIsDisplayed()
        compose.onNodeWithContentDescription(str(R.string.player_retry)).performClick()
        assertEquals(listOf("play"), audio.calls)
    }

    @Test fun aFullStorageIsToldWhilePlayingGoesOn() {
        val graph = FakeGraph()
        graph.audio.set(playing(AudioStatus.PLAYING).copy(error = AudioError.STORAGE_FULL))
        render(graph)
        compose.onNodeWithText(str(R.string.player_error_storage_full)).assertIsDisplayed()
        assertTrue(exists(str(R.string.player_pause)))
    }

    @Test fun anyOtherErrorHasItsOwnSentence() {
        val graph = FakeGraph()
        graph.audio.set(AudioState(status = AudioStatus.ERROR, documentId = "doc", error = AudioError.OTHER))
        render(graph)
        compose.onNodeWithText(str(R.string.player_error_other)).assertIsDisplayed()
    }

    // ---- targets and labels ------------------------------------------------------------------------------------------------

    @Test fun everyButtonIsAtLeastFortyEightDpAndLabelled() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        listOf(R.string.player_pause, R.string.player_back10, R.string.player_repeat, R.string.player_open).forEach { id ->
            val node = compose.onNodeWithContentDescription(str(id)).assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
            val size = node.size
            val density = 2f
            assertTrue("${str(id)} is ${size.width / density}x${size.height / density} dp", size.width / density >= 48f && size.height / density >= 48f)
        }
        // The play button is the large one.
        val play = compose.onNodeWithTag(MINI_PLAY_TAG).fetchSemanticsNode().size
        assertTrue(play.width / 2f >= 56f)
    }

    @Test fun theProgressLineTellsTheItemReached() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        // Item 7 of 24 (index 6): the state description of the thin line.
        val expected = str(R.string.player_progress_state, "7", "24")
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expected), useUnmergedTree = true).assertExists()
    }
}
