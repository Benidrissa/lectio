package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.click
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.TwoPages
import io.github.benidrissa.lectio.testing.FakeGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The reader showing two pages, through the whole screen, at the size of a tablet. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = TABLET)
class SpreadScreenTest {
    @get:Rule val compose = createComposeRule()

    private val exits = mutableListOf<ReaderExit>()

    private fun show(graph: FakeGraph, documentId: String) {
        compose.setContent {
            Themed(graph, ThemeMode.LIGHT) {
                ReaderScreen(
                    documentId = documentId,
                    sessionId = null,
                    onExit = { exits.add(it) },
                    onOpenVoices = {},
                    onOpenSources = {},
                    onBack = {},
                )
            }
        }
    }

    /** A graph with a document of this content, shown in the "Pages" layout; waits for the two pages. */
    private fun showSpread(content: DocumentContent, settings: AppSettings = pagedSettings()): FakeGraph {
        val graph = FakeGraph()
        graph.settings.state.value = settings
        graph.addDocument("doc-spread", content)
        show(graph, "doc-spread")
        compose.waitForSpread()
        return graph
    }

    /** Shows [content] with these settings and waits for the scrolling list. */
    private fun showList(settings: AppSettings, content: DocumentContent = syntheticContent(60)) {
        val graph = FakeGraph()
        graph.settings.state.value = settings
        graph.addDocument("doc-list", content)
        show(graph, "doc-list")
        compose.await { compose.exists("reader_list") }
        compose.waitForIdle()
    }

    /** Turns forward until nothing changes any more; the spreads in order, the first one included. */
    private fun walkForward(): List<List<SpreadFragment>> {
        val spreads = mutableListOf(compose.fragments())
        repeat(400) {
            if (!compose.turnPage()) return spreads
            spreads.add(compose.fragments())
        }
        error("The end of the document was not reached after 400 page turns")
    }

    /** What every spread of a walk has to satisfy, and what the walk as a whole has to cover. */
    private fun checkWalk(content: DocumentContent, spreads: List<List<SpreadFragment>>) {
        for (spread in spreads) assertTrue("a spread holds something", spread.isNotEmpty())
        spreads.forEach { assertContiguous(it) }
        for (i in 1 until spreads.size) assertFollows(spreads[i - 1], spreads[i])
        val all = spreads.flatten()
        val blocks = content.blocks
        // The end card is the block after the last one of the document.
        for (index in 0..blocks.size) {
            val pieces = all.filter { it.block == index }
            assertTrue("block $index is shown", pieces.isNotEmpty())
            assertEquals("block $index starts at its top", 0, pieces.first().top)
            assertEquals("block $index starts at its first character", 0, pieces.first().startOffset)
            for (j in 1 until pieces.size) {
                assertEquals("block $index: no gap or overlap in pixels", pieces[j - 1].bottom, pieces[j].top)
                assertEquals("block $index: no gap or overlap in characters", pieces[j - 1].endOffset, pieces[j].startOffset)
            }
            val block = blocks.getOrNull(index)
            if (block != null && (block.kind == BlockKind.PARAGRAPH || block.kind == BlockKind.HEADING)) {
                assertEquals("block $index is shown to its last character", block.text.length, pieces.last().endOffset)
            }
        }
        assertTrue("nothing beyond the end card", all.all { it.block <= blocks.size })
    }

    private fun progressText(): String = compose.onNodeWithTag("reader_progress").fetchSemanticsNode().config[SemanticsProperties.Text].first().text

    // ---- two pages or one --------------------------------------------------------------------------------------------------

    @Test
    fun thePagesLayoutShowsTwoPagesAndATouchInTheRightMarginTurnsToWhereTheFirstStopped() {
        showSpread(syntheticContent(120))
        assertFalse("the list is not there", compose.exists("reader_list"))
        val first = compose.fragments()
        assertEquals(setOf(0, 1), first.map { it.page }.toSet())
        assertContiguous(first)
        assertEquals(0, compose.spreadFirstBlock())
        assertEquals(first.first().block, compose.spreadFirstBlock())
        assertTrue(compose.turnPage())
        val second = compose.fragments()
        assertNotEquals(first, second)
        assertContiguous(second)
        assertFollows(first, second)
        assertEquals(second.first().block, compose.spreadFirstBlock())
    }

    @Test
    fun theScrollingLayoutKeepsTheListAtTheSameSize() {
        showList(AppSettings(reader = ReaderSettings(paged = false)))
        assertFalse(compose.spreadExists())
        assertTrue(compose.exists("reader_list"))
    }

    // ---- reading a whole document ------------------------------------------------------------------------------------------

    @Test
    fun walkingAWholeDocumentShowsEveryBlockOnceInFullThenTurnsBackThroughTheSameSpreads() {
        val content = syntheticContent(120)
        showSpread(content)
        assertFalse("no finish button on the first spread", compose.exists("reader_finish"))
        compose.settlePages()
        val spreads = walkForward()
        assertTrue("a long document takes several spreads", spreads.size > 3)
        checkWalk(content, spreads)
        assertEquals("the last spread holds the end card", content.blocks.size, spreads.last().last().block)
        assertTrue(compose.exists("reader_finish"))
        assertFalse("a touch in the right margin at the end changes nothing", compose.turnPage())
        assertEquals(spreads.last(), compose.fragments())

        // The way back shows the same pages, down to the first.
        for (i in spreads.lastIndex - 1 downTo 0) {
            assertTrue("turning back to spread $i", compose.turnPage(forward = false))
            assertEquals("spread $i", spreads[i], compose.fragments())
        }
        assertFalse("no page before the first", compose.turnPage(forward = false))
        assertEquals(spreads.first(), compose.fragments())

        // And forward once more, to finish.
        for (i in 1..spreads.lastIndex) {
            assertTrue(compose.turnPage())
            assertEquals(spreads[i], compose.fragments())
        }
        compose.onNodeWithTag("reader_finish").performSemanticsAction(SemanticsActions.OnClick)
        compose.await { exits.isNotEmpty() }
        assertEquals(listOf(ReaderExit.DONE), exits)
    }

    @Test
    fun aDocumentWithEveryKindOfBlockIsShownWholeAcrossTheSpreads() {
        val content = richContent()
        showSpread(content, pagedSettings(reader = ReaderSettings(fontScale = 1.6f)))
        val spreads = walkForward()
        checkWalk(content, spreads)
        assertTrue(compose.exists("reader_finish"))
        assertFalse(compose.turnPage())
    }

    // ---- touches and swipes ------------------------------------------------------------------------------------------------

    @Test
    fun atTheFirstSpreadTheLeftMarginChangesNothingAndSwipesTurnInBothDirections() {
        showSpread(syntheticContent(120))
        compose.settlePages()
        val first = compose.fragments()
        assertFalse(compose.turnPage(forward = false))
        assertEquals(first, compose.fragments())
        compose.swipePages(0.2f, 0.8f)
        assertEquals("a swipe to the right at the start changes nothing", first, compose.fragments())

        compose.swipePages(0.8f, 0.2f)
        val second = compose.fragments()
        assertNotEquals(first, second)
        assertFollows(first, second)

        compose.swipePages(0.2f, 0.8f)
        assertEquals("a swipe to the right turns back", first, compose.fragments())

        compose.onNodeWithTag("reader_spread").performTouchInput { swipeUp(startY = height * 0.7f, endY = height * 0.3f) }
        compose.advance(300)
        assertEquals("a swipe upwards turns forward", second, compose.fragments())
    }

    @Test
    fun aSpreadThatLandsWhileTheBarsAreShownKeepsClearOfThemAndGetsTheHeightBackOnceTheyAreGone() {
        showSpread(syntheticContent(120))
        // The document opens with the bars shown: the first line lies under the top bar, not behind it.
        val barBottom = compose.onNodeWithTag("reader_search").fetchSemanticsNode().boundsInRoot.bottom
        val firstLineTop = compose.onNode(hasText("Chapitre 1")).fetchSemanticsNode().boundsInRoot.top
        assertTrue("the first line ($firstLineTop) is below the top bar ($barBottom)", firstLineTop >= barBottom)
        val toolbarTop = compose.onNodeWithTag("reader_tool_skim").fetchSemanticsNode().boundsInRoot.top
        val atOpening = compose.fragments()
        val lastShown = compose.onNode(hasText("Première phrase du bloc ${atOpening.last().block}.", substring = true)).fetchSemanticsNode().boundsInRoot
        assertTrue("the last block (${lastShown.top}) starts above the toolbar ($toolbarTop)", lastShown.top < toolbarTop)

        // One page forward and back: the bars are gone, and the same spread now holds more.
        compose.settlePages()
        assertFalse(compose.exists("reader_tool_skim"))
        val settled = compose.fragments()
        assertEquals("it starts at the same place", atOpening.first(), settled.first())
        val before = atOpening.last()
        val after = settled.last()
        assertTrue("it reaches further: $after after $before", after.block > before.block || (after.block == before.block && after.bottom > before.bottom))
    }

    @Test
    fun aScreenReaderTurnsThePagesByScrollingOrByTheNamedActions() {
        showSpread(syntheticContent(120))
        val first = compose.fragments()
        val node = compose.onNodeWithTag("reader_spread")
        val range = node.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertEquals("nothing before the first spread", 0f, range.value())
        assertTrue("something after it", range.maxValue() > range.value())

        // The gesture for scrolling forward.
        node.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 500f) }
        compose.advance(300)
        val second = compose.fragments()
        assertNotEquals(first, second)
        assertFollows(first, second)
        assertTrue("now there is a spread before", node.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f)

        // The actions with a name: forward, then back.
        val actions = node.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Page suivante", "Page précédente"), actions.map { it.label })
        compose.runOnUiThread { actions[1].action() }
        compose.advance(300)
        assertEquals("back to where the first spread started", first.first(), compose.fragments().first())
    }

    @Test
    fun aLongPressDoesNotTurnThePage() {
        showSpread(syntheticContent(120))
        val first = compose.fragments()
        compose.onNodeWithTag("reader_spread").performTouchInput {
            down(Offset(width - 4f, height * 0.5f))
            advanceEventTime(1_500)
            up()
        }
        compose.advance(300)
        assertEquals("a finger that rests on the page asks for nothing", first, compose.fragments())
        assertTrue("and the bars stay", compose.exists("reader_tool_skim"))
        assertTrue("a short touch at the same place turns the page", compose.turnPage())
    }

    @Test
    fun aTouchInTheMiddleHidesAndShowsTheBarsAndATurnHidesThem() {
        showSpread(syntheticContent(120))
        assertTrue(compose.exists("reader_tool_skim"))
        compose.touchMiddle()
        assertFalse("the bars went away", compose.exists("reader_tool_skim"))
        compose.touchMiddle()
        assertTrue("and came back", compose.exists("reader_tool_skim"))
        assertEquals("the middle turned no page", 0, compose.spreadFirstBlock())
        assertTrue(compose.turnPage())
        assertFalse("a page turned by hand hides the bars", compose.exists("reader_tool_skim"))
    }

    // ---- when two pages apply ----------------------------------------------------------------------------------------------

    @Test
    fun neverKeepsTheListEvenOnATablet() {
        showList(pagedSettings(TwoPages.NEVER))
        assertFalse(compose.spreadExists())
    }

    @Test
    @Config(qualifiers = PHONE_LANDSCAPE)
    fun aLargePhoneInLandscapeShowsTwoPagesOnlyWhenAskedFor() {
        showList(pagedSettings(TwoPages.AUTO))
        assertFalse("AUTO needs 840 dp", compose.spreadExists())
    }

    @Test
    @Config(qualifiers = PHONE_LANDSCAPE)
    fun theLandscapeSettingShowsTwoPagesOnALargePhoneInLandscape() {
        showSpread(syntheticContent(60), pagedSettings(TwoPages.LANDSCAPE))
        assertFalse(compose.exists("reader_list"))
        assertContiguous(compose.fragments())
    }

    @Test
    @Config(qualifiers = "w840dp-h800dp-land-mdpi")
    fun aTextTooLargeForTwoReadablePagesGivesTheList() {
        showList(pagedSettings(reader = ReaderSettings(fontScale = 2f)))
        assertFalse(compose.spreadExists())
    }

    // ---- the progress line -------------------------------------------------------------------------------------------------

    @Test
    fun theProgressLineGivesTheRangeOfSourcePagesAndOnlyThePercentageWithoutPages() {
        showSpread(syntheticContent(120))
        val single = Regex("p\\.\u00A0\\d+ \u00B7 \\d+\u00A0%")
        val range = Regex("p\\.\u00A0(\\d+)\u2013(\\d+) \u00B7 \\d+\u00A0%")
        var seen: String? = null
        var spreadsLooked = 0
        do {
            val text = progressText()
            assertTrue("the line says pages and percent: $text", single.matches(text) || range.matches(text))
            if (range.matches(text)) seen = text
            spreadsLooked++
        } while (seen == null && compose.turnPage() && spreadsLooked < 100)
        val found = seen ?: error("no spread showed a range of source pages")
        val (from, to) = range.matchEntire(found)!!.destructured
        assertTrue("$found goes from a lower to a higher page", from.toInt() < to.toInt())
    }

    @Test
    fun withoutSourcePagesTheProgressLineIsOnlyThePercentage() {
        val content = syntheticContent(60).let { it.copy(blocks = it.blocks.map { block -> block.copy(page = null) }) }
        showSpread(content)
        assertTrue(progressText(), Regex("\\d+\u00A0%").matches(progressText()))
        assertFalse(progressText().contains("p."))
    }
}
