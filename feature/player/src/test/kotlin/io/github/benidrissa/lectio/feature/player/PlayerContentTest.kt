package io.github.benidrissa.lectio.feature.player

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.ReaderFont
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The column of the sheet with a clock that the test controls, so that the time left on the sleep timer can be checked. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h2400dp-xhdpi")
class PlayerContentTest {
    @get:Rule val compose = createComposeRule()

    private fun render(
        graph: FakeGraph,
        now: Long = FAKE_CLOCK,
        sentence: String? = ARTICLE_SENTENCE,
        reader: ReaderSettings = ReaderSettings(),
    ) {
        compose.setContent { Themed(graph, ThemeMode.LIGHT) { ContentHarness(graph, sentence, now, reader = reader) } }
        compose.waitForIdle()
    }

    private fun exists(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test fun theTimeLeftIsShownInMinutes() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        graph.audio.setSleepTimer(15)
        render(graph)
        compose.onNodeWithText("La lecture s'arrêtera dans 15 min.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Minuterie de mise en veille: 15 minutes").assertIsDisplayed()
    }

    @Test fun theTimeLeftGoesDownWithTheClock() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        graph.audio.setSleepTimer(15)
        render(graph, now = FAKE_CLOCK + 10 * 60_000L)
        compose.onNodeWithText("La lecture s'arrêtera dans 5 min.").assertIsDisplayed()
        // A timer set from elsewhere is matched to the closest option that is not shorter.
        compose.onNodeWithContentDescription("Minuterie de mise en veille: 5 minutes").assertIsDisplayed()
    }

    @Test fun lessThanAMinuteIsSaidSo() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        graph.audio.setSleepTimer(5)
        render(graph, now = FAKE_CLOCK + 5 * 60_000L - 20_000L)
        compose.onNodeWithText("La lecture s'arrêtera dans moins d'une minute.").assertIsDisplayed()
    }

    @Test fun anHourIsWrittenInHours() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        graph.audio.setSleepTimer(60)
        render(graph)
        compose.onNodeWithText("La lecture s'arrêtera dans 1 h 00.").assertIsDisplayed()
    }

    @Test fun noTimeLeftWithoutATimer() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        assertTrue(compose.onAllNodesWithText("La lecture s'arrêtera", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test fun choosingATimerThenCancellingGoesBackToOff() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        compose.onNodeWithContentDescription("Minuterie de mise en veille: Désactivée").performClickAndIdle()
        compose.onNodeWithText("5 minutes").performClickAndIdle()
        compose.onNodeWithText("La lecture s'arrêtera dans 5 min.").assertIsDisplayed()
        compose.onNodeWithTag(SLEEP_CANCEL_TAG).performClickAndIdle()
        compose.onNodeWithContentDescription("Minuterie de mise en veille: Désactivée").assertIsDisplayed()
    }

    private fun SemanticsNodeInteraction.performClickAndIdle() {
        performClick()
        compose.waitForIdle()
    }

    // ---- the sentence ------------------------------------------------------------------------------------------------------

    @Test fun theSentenceIsShownLarge() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph)
        compose.onNodeWithText(ARTICLE_SENTENCE).assertIsDisplayed()
        val sentence = compose.onNodeWithTag(SENTENCE_TAG).fetchSemanticsNode()
        // A fixed card: its height does not depend on the sentence.
        assertEquals(400, sentence.size.height)
    }

    @Test fun theCardKeepsItsHeightForAShortSentence() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph, sentence = "Résumé")
        assertEquals(400, compose.onNodeWithTag(SENTENCE_TAG).fetchSemanticsNode().size.height)
    }

    @Test fun theCardIsTallerForALargeReaderText() {
        val graph = FakeGraph()
        graph.audio.set(playing())
        render(graph, reader = ReaderSettings(fontScale = 1.6f, font = ReaderFont.SANS))
        assertEquals(560, compose.onNodeWithTag(SENTENCE_TAG).fetchSemanticsNode().size.height)
    }

    @Test fun withoutASentenceThereIsAHint() {
        val graph = FakeGraph()
        graph.audio.set(playing().copy(block = null, sentence = null))
        render(graph, sentence = null)
        assertTrue(exists(str(R.string.player_sentence_hint)))
    }
}
