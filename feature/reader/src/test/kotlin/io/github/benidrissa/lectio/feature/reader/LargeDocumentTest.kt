package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A course textbook: 50 000 blocks and 625 chapters. Opening it and jumping around must stay fast. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class LargeDocumentTest {
    @get:Rule val compose = createComposeRule()

    private val bigContent = syntheticContent(blockCount = 50_000, sectionEvery = 80)

    private fun open(graph: FakeGraph, startBlock: Int? = null) {
        compose.setContent {
            Themed(graph, ThemeMode.LIGHT) {
                ReaderScreen("doc-big", null, {}, {}, {}, {}, startBlock = startBlock)
            }
        }
        compose.waitForReader()
    }

    private fun graph(): FakeGraph = FakeGraph().also { it.addDocument("doc-big", bigContent) }

    private fun composedParagraphs(): Int = compose.onAllNodesWithText("phrase du bloc", substring = true).fetchSemanticsNodes().size

    private companion object {
        const val HANG_GUARD_MILLIS = 90_000L
    }

    @Test
    fun theFirstCompositionOfAHugeDocumentIsFast() {
        val graph = graph()
        val start = System.nanoTime()
        open(graph)
        val millis = (System.nanoTime() - start) / 1_000_000
        compose.paragraph("Chapitre 1").assertExists()
        assertTrue("only the blocks on screen were built", composedParagraphs() < 40)
        // A guard against a hang, not a benchmark: the first test of a JVM also pays for the start of Robolectric.
        assertTrue("first composition took $millis ms", millis < HANG_GUARD_MILLIS)
    }

    @Test
    fun openingOnABlockFarDownIsFast() {
        val graph = graph()
        val start = System.nanoTime()
        open(graph, startBlock = 40_000)
        compose.await { compose.firstVisibleBlock() >= 40_000 }
        val millis = (System.nanoTime() - start) / 1_000_000
        assertEquals(40_000, compose.firstVisibleBlock())
        assertTrue("only the blocks on screen were built", composedParagraphs() < 40)
        assertTrue("opening at block 40 000 took $millis ms", millis < HANG_GUARD_MILLIS)
    }

    @Test
    fun aJumpFromTheTableOfContentsToBlock40000IsFastAndTheListIsLazy() {
        val graph = graph()
        open(graph)
        compose.onNodeWithTag("reader_menu").performClick()
        compose.onNodeWithTag("reader_menu_toc").performClick()
        compose.await { compose.exists("reader_toc_list") }
        compose.onNodeWithTag("reader_toc_filter").performTextInput("Chapitre 501")
        compose.await { compose.exists("reader_toc_500") }
        val start = System.nanoTime()
        compose.onNodeWithTag("reader_toc_500").performClick()
        compose.await { compose.firstVisibleBlock() >= 40_000 }
        val millis = (System.nanoTime() - start) / 1_000_000
        assertEquals(40_000, compose.firstVisibleBlock())
        assertTrue("the jump took $millis ms", millis < HANG_GUARD_MILLIS)
        compose.onNodeWithTag("reader_progress").assertExists()
        // The text of the blocks nearby is on screen, and the blocks far away were never built.
        compose.paragraph("Première phrase du bloc 40001").assertExists()
        assertEquals(0, compose.onAllNodesWithText("Première phrase du bloc 100.", substring = true).fetchSemanticsNodes().size)
        assertTrue(composedParagraphs() < 40)
    }

    @Test
    fun searchInAHugeDocumentCountsAndJumps() {
        val graph = graph()
        open(graph)
        compose.onNodeWithTag("reader_search").performClick()
        compose.await { compose.exists("reader_search_field") }
        compose.onNodeWithTag("reader_search_field").performTextInput("bloc 40001")
        compose.await { compose.onNodeWithTag("reader_search_count").fetchSemanticsNode().styledText().text.contains(" sur ") }
        compose.await { compose.firstVisibleBlock() >= 39_900 }
        assertTrue(compose.firstVisibleBlock() <= 40_002)
    }

    @Test
    fun theTableOfContentsOfAHugeDocumentListsEverySectionLazily() {
        val graph = graph()
        open(graph, startBlock = 20_000)
        compose.onNodeWithTag("reader_menu").performClick()
        compose.onNodeWithTag("reader_menu_toc").performClick()
        compose.await { compose.exists("reader_toc_list") }
        // It opens on the chapter being read, not at the top.
        compose.await { compose.exists("reader_toc_250") }
        assertEquals("far entries are not built", false, compose.exists("reader_toc_600"))
    }
}
