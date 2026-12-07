package io.github.benidrissa.lectio.feature.document

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class DocumentPartScreenTest {
    @get:Rule val compose = createComposeRule()

    private var started: Long? = null

    private fun show(graph: FakeGraph, documentId: String, mode: () -> ThemeMode = { ThemeMode.LIGHT }) {
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph) {
                LectioTheme(mode()) { DocumentScreen(documentId = documentId, onStart = { started = it }, onOpenSources = {}, onBack = {}) }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `a short document has no part line`() {
        show(FakeGraph(), Samples.ARTICLE_ID)
        assertEquals(0, compose.onAllNodesWithTag(PartLineTag).fetchSemanticsNodes().size)
    }

    @Test
    fun `a long textbook shows its part, and one touch on Commencer starts a session on it`() {
        val graph = FakeGraph()
        val book = graph.withTextbook(lastBlock = 36)
        show(graph, book.id)
        compose.onNodeWithTag(PartLineTag).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Chapitre 5").assertIsDisplayed()
        compose.onNodeWithTag(StartButtonTag).performClick()
        compose.waitForIdle()
        assertNotNull(started)
        val plan = graph.sessions.all.value.single().plan
        assertTrue(plan.hasPart)
        assertEquals(32, plan.firstBlock)
    }

    @Test
    fun `the person picks another part from the table of contents, and the whole document`() {
        val graph = FakeGraph()
        val book = graph.withTextbook(lastBlock = 36)
        show(graph, book.id)
        compose.onNodeWithTag(PartChangeTag).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(PartFilterTag).assertIsDisplayed()
        // The table of contents opens on the part now chosen.
        compose.onNodeWithText("Chapitre 5").assertIsDisplayed()
        compose.onNodeWithTag(PartListTag).performScrollToNode(hasTestTag(PartWholeTag))
        compose.onNodeWithTag(PartWholeTag).assertIsDisplayed()

        compose.onNodeWithTag(PartFilterTag).performTextInput("chapitre 2")
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithTag(PartListTag).fetchSemanticsNodes().size)
        compose.onNodeWithText("Chapitre 2").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(PartLineTag).performScrollTo()
        compose.onNodeWithText("Chapitre 2").assertIsDisplayed()

        compose.onNodeWithTag(PartChangeTag).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(PartListTag).performScrollToNode(hasTestTag(PartWholeTag))
        compose.onNodeWithTag(PartWholeTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(PartLineTag).performScrollTo()
        compose.onNodeWithText("Tout le document").assertIsDisplayed()
        compose.onNodeWithTag(StartButtonTag).performClick()
        compose.waitForIdle()
        assertTrue(!graph.sessions.all.value.single().plan.hasPart)
    }
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h1500dp-xhdpi")
class DocumentPartScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun shoot(name: String, before: () -> Unit = {}) {
        val graph = FakeGraph()
        val book = graph.withTextbook(chapters = 12, sections = 4, lastBlock = 40)
        var mode by mutableStateOf(ThemeMode.LIGHT)
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph) {
                LectioTheme(mode) { DocumentScreen(documentId = book.id, onStart = {}, onOpenSources = {}, onBack = {}) }
            }
        }
        compose.waitForIdle()
        before()
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("${name}_light")
        mode = ThemeMode.DARK
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("${name}_dark")
    }

    @Test
    fun theSheetOfALongBook() = shoot("document_part_sheet")

    @Test
    fun theTableOfContents() = shoot("document_part_picker") { compose.onNodeWithTag(PartChangeTag).performScrollTo().performClick() }
}
