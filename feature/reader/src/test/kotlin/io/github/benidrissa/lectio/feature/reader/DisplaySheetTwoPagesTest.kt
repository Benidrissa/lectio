package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.TwoPages
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class DisplaySheetTwoPagesTest {
    @get:Rule val compose = createComposeRule()

    private fun openDisplaySheet(graph: FakeGraph) {
        compose.setContent {
            Themed(graph, ThemeMode.LIGHT) {
                ReaderScreen(
                    documentId = Samples.ARTICLE_ID,
                    sessionId = null,
                    onExit = {},
                    onOpenVoices = {},
                    onOpenSources = {},
                    onBack = {},
                    startBlock = null,
                    audioBar = {},
                    audioPlayer = {},
                )
            }
        }
        compose.waitForReader()
        compose.onNodeWithTag("reader_tool_display").performClick()
        compose.await { compose.exists("reader_two_pages") }
    }

    @Test
    fun theChoiceOfTwoPagesIsSavedInPageMode() {
        val graph = FakeGraph()
        graph.settings.state.value = AppSettings(reader = ReaderSettings(paged = true))
        openDisplaySheet(graph)
        assertEquals(TwoPages.AUTO, graph.settings.state.value.reader.twoPages)

        compose.onNode(hasContentDescription("Deux pages côte à côte", substring = true)).performScrollTo().performClick()
        compose.onNodeWithText("Aussi en paysage").performClick()
        compose.await { graph.settings.state.value.reader.twoPages == TwoPages.LANDSCAPE }

        compose.onNode(hasContentDescription("Deux pages côte à côte", substring = true)).performScrollTo().performClick()
        compose.onNodeWithText("Jamais").performClick()
        compose.await { graph.settings.state.value.reader.twoPages == TwoPages.NEVER }
        assertTrue(graph.settings.state.value.reader.paged)
        assertFalse(compose.exists("reader_two_pages_hint"))
    }

    @Test
    fun whileScrollingTheSheetSaysTheChoiceNeedsThePagesLayout() {
        val graph = FakeGraph()
        openDisplaySheet(graph)
        compose.onNodeWithTag("reader_two_pages_hint").performScrollTo()
        assertTrue(compose.exists("reader_two_pages_hint"))
        // The choice can still be made: it also decides how the original pages of a PDF are shown.
        compose.onNode(hasContentDescription("Deux pages côte à côte", substring = true)).performScrollTo().performClick()
        compose.advance(100)
        assertTrue(compose.onAllNodesWithTextExists("Jamais"))
        compose.onNodeWithText("Jamais").performClick()
        compose.await { graph.settings.state.value.reader.twoPages == TwoPages.NEVER }
        assertFalse(graph.settings.state.value.reader.paged)
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextExists(text: String): Boolean =
        onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
}
