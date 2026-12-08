package io.github.benidrissa.lectio.feature.reader

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.TwoPages
import io.github.benidrissa.lectio.testing.FakeGraph
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The reading position across a change of layout: a rotation (the activity is recreated, the view model survives), and a change
 * of the setting while the screen stays (the pages and the list take over from each other in place).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = TABLET)
class SpreadRotationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val documentId = "doc-rotation"

    /** Shows the reader on the current activity. */
    private fun open(graph: FakeGraph) {
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Themed(graph, ThemeMode.LIGHT) {
                    ReaderScreen(
                        documentId = documentId,
                        sessionId = null,
                        onExit = {},
                        onOpenVoices = {},
                        onOpenSources = {},
                        onBack = {},
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    /** Turns the device: a new configuration, a new activity, the same graph. */
    private fun rotateTo(qualifiers: String, graph: FakeGraph) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        compose.activityRule.scenario.recreate()
        open(graph)
    }

    private fun graphWith(content: DocumentContent, twoPages: TwoPages = TwoPages.AUTO): FakeGraph {
        val graph = FakeGraph()
        graph.addDocument(documentId, content)
        graph.settings.state.value = pagedSettings(twoPages)
        return graph
    }

    /** A document whose block 1 is one paragraph of about 6 000 characters, which runs over several spreads. */
    private fun longParagraphContent(): DocumentContent {
        val base = syntheticContent(60)
        val text = StringBuilder()
        val starts = ArrayList<Int>()
        var n = 0
        while (text.length < 6_000) {
            starts.add(text.length)
            text.append("Phrase numéro ${++n} du très long paragraphe, qui se poursuit sur beaucoup de lignes de texte. ")
        }
        val blocks = base.blocks.toMutableList()
        blocks[1] = blocks[1].copy(text = text.toString().trimEnd(), sentenceStarts = starts)
        return DocumentContent(blocks, base.sections)
    }

    /** Turns pages until the spread starts inside block 1; returns the start offset there. */
    private fun turnIntoTheLongParagraph(): Int {
        var turns = 0
        while (true) {
            val first = compose.fragments().first()
            if (first.block == 1 && first.startOffset > 0) return first.startOffset
            check(turns++ < 8) { "no spread starts inside the long paragraph: ${compose.fragments()}" }
            assertTrue("the page turns", compose.turnPage())
        }
    }

    @Test
    fun turningTheTabletUprightKeepsTheBlockTheSpreadStartedWith() {
        val graph = graphWith(syntheticContent(200))
        open(graph)
        compose.waitForSpread()
        repeat(3) { assertTrue("the page turns", compose.turnPage()) }
        val block = compose.spreadFirstBlock()
        assertTrue("a few turns into the document", block > 0)

        rotateTo(TABLET_PORTRAIT, graph)
        compose.waitForReader()
        compose.advance(500)

        assertFalse("one page upright", compose.spreadExists())
        assertEquals(block, compose.firstVisibleBlock())
    }

    @Test
    fun turningTheTabletBackShowsTwoPagesStartingWithTheBlockAtTheTop() {
        val graph = graphWith(syntheticContent(200))
        rotateTo(TABLET_PORTRAIT, graph)
        compose.waitForReader()
        assertFalse(compose.spreadExists())
        compose.onNodeWithTag("reader_list").performScrollToIndex(40)
        compose.advance(500)
        val block = compose.firstVisibleBlock()
        assertTrue("scrolled into the document", block > 20)

        rotateTo(TABLET, graph)
        compose.waitForSpread()

        assertFalse("two pages replace the list", compose.exists("reader_list"))
        assertEquals(block, compose.spreadFirstBlock())
        assertEquals(block, compose.fragments().first().block)
    }

    @Test
    fun aSpreadInsideALongParagraphKeepsItsPassageAcrossARotationToAnotherSize() {
        val graph = graphWith(longParagraphContent())
        open(graph)
        compose.waitForSpread()
        val before = turnIntoTheLongParagraph()
        compose.advance(500)

        rotateTo("w1000dp-h700dp-land-mdpi", graph)
        compose.waitForSpread()

        val first = compose.fragments().first()
        assertEquals("still in the long paragraph", 1, first.block)
        assertTrue("never after the old start: ${first.startOffset} > $before", first.startOffset <= before)
        assertTrue("within a line or so of the old start: ${first.startOffset} vs $before", before - first.startOffset <= 200)
    }

    @Test
    fun changingTheSettingInPlaceKeepsTheBlockAndAboutTheLineThroughTheList() {
        val graph = graphWith(longParagraphContent())
        open(graph)
        compose.waitForSpread()
        val before = turnIntoTheLongParagraph()
        compose.advance(500)

        graph.settings.state.value = pagedSettings(TwoPages.NEVER)
        compose.await { compose.exists("reader_list") && !compose.spreadExists() }
        compose.advance(500)
        assertEquals("the list is at the same block", 1, compose.firstVisibleBlock())

        graph.settings.state.value = pagedSettings(TwoPages.AUTO)
        compose.await { compose.spreadExists() }
        compose.waitForSpread()
        assertFalse(compose.exists("reader_list"))

        val first = compose.fragments().first()
        assertEquals("the spread is at the same block", 1, first.block)
        assertTrue("not after the old start: ${first.startOffset} > $before", first.startOffset <= before)
        assertTrue("a little before at most: ${first.startOffset} vs $before", before - first.startOffset <= 600)
    }

    @Test
    fun thePositionSavedIsTheFirstBlockOfTheSpread() {
        val graph = graphWith(syntheticContent(200))
        open(graph)
        compose.waitForSpread()
        repeat(3) { assertTrue("the page turns", compose.turnPage()) }
        val block = compose.spreadFirstBlock()
        assertTrue(block > 0)

        compose.advance(2_000)

        compose.await { runBlocking { graph.documents.get(documentId)?.lastBlock } == block }
        assertEquals(block, runBlocking { graph.documents.get(documentId)?.lastBlock })
    }
}
