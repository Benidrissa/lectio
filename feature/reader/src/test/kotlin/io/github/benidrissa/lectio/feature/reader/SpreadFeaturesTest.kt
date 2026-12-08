package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.TwoPages
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the reader does on the list, checked again on two pages: contents, search, voice, blocks seen, skim mode, marks, right-to-left, layout switch. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = TABLET)
class SpreadFeaturesTest {
    @get:Rule val compose = createComposeRule()

    private companion object {
        const val DOC = "doc-spread-features"
        const val VOICE = "system:fr-fr-x-vlf-local"
    }

    private fun graphOf(blocks: Int = 240): FakeGraph {
        val graph = FakeGraph()
        graph.settings.state.value = pagedSettings()
        graph.addDocument(DOC, syntheticContent(blocks))
        return graph
    }

    private fun show(graph: FakeGraph, documentId: String = DOC, sessionId: Long? = null, startBlock: Int? = null) {
        compose.setContent {
            Themed(graph, ThemeMode.LIGHT) {
                ReaderScreen(
                    documentId = documentId,
                    sessionId = sessionId,
                    onExit = {},
                    onOpenVoices = {},
                    onOpenSources = {},
                    onBack = {},
                    startBlock = startBlock,
                    audioBar = {},
                    audioPlayer = {},
                )
            }
        }
        compose.waitForSpread()
    }

    private fun openSearch(query: String) {
        compose.onNodeWithTag("reader_search").performClick()
        compose.await { compose.exists("reader_search_field") }
        compose.onNodeWithTag("reader_search_field").performTextInput(query)
        compose.await { searchCount().contains(" sur ") }
        compose.advance(300)
    }

    private fun searchCount(): String = compose.onNodeWithTag("reader_search_count").fetchSemanticsNode().styledText().text

    /** Selects a voice, touches the audio button and waits until the fake player has the request. */
    private fun startVoice(graph: FakeGraph) {
        runBlocking { graph.voices.select(VOICE) }
        compose.onNodeWithTag("reader_tool_audio").performClick()
        compose.await { graph.audio.request != null }
        compose.advance(300)
    }

    private fun speak(graph: FakeGraph, block: Int, sentence: Int) {
        graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = DOC, block = block, sentence = sentence))
    }

    // ---- table of contents ---------------------------------------------------------------------------------------------------

    @Test
    fun aSectionOfTheTableOfContentsStartsTheLeftPageAndClosesTheSheet() {
        show(graphOf())
        assertEquals(0, compose.spreadFirstBlock())
        compose.onNodeWithTag("reader_menu").performClick()
        compose.onNodeWithTag("reader_menu_toc").performClick()
        compose.await { compose.exists("reader_toc_list") }
        compose.onNodeWithTag("reader_toc_1").performClick()
        compose.await { !compose.exists("reader_sheet") }
        compose.await { compose.spreadFirstBlock() == 80 }
        compose.advance(300)
        val first = compose.fragments().first()
        assertEquals(80, first.block)
        assertEquals(0, first.top)
        assertEquals(0, first.page)
        assertEquals(80, compose.spreadFirstBlock())
        assertFalse(compose.exists("reader_list"))
    }

    // ---- search --------------------------------------------------------------------------------------------------------------

    @Test
    fun searchingAWordFarDownBringsItsMatchOnTheSpread() {
        val graph = graphOf()
        show(graph)
        val before = compose.fragments()
        assertTrue(before.none { it.block == 150 })
        val text = syntheticContent(240).blocks[150].text
        val matchStart = text.indexOf("bloc 150.")
        assertTrue(matchStart > 0)
        openSearch("bloc 150.")
        assertTrue(searchCount(), searchCount().startsWith("1 sur "))
        compose.await { compose.fragments().any { it.block == 150 } }
        compose.advance(300)
        val fragments = compose.fragments()
        assertTrue(
            "the match at $matchStart is on one of $fragments",
            fragments.any { it.block == 150 && it.startOffset <= matchStart && matchStart < it.endOffset },
        )
        assertContiguous(fragments)
    }

    @Test
    fun aMatchAlreadyOnTheSpreadLeavesItAloneAndNextMatchMovesOn() {
        val graph = graphOf()
        show(graph)
        val before = compose.fragments()
        // "Chapitre" occurs in the headings of blocks 0, 80 and 160 only: the first one is on the first spread.
        openSearch("Chapitre")
        assertTrue(searchCount(), searchCount() == "1 sur 3")
        // The search holds the bars, so the pages may hold a little less: what must not move is where the spread starts.
        assertEquals("nothing moves for a match already on the spread", before.first(), compose.fragments().first())

        compose.onNodeWithTag("reader_search_next").performClick()
        compose.await { searchCount().startsWith("2 sur ") }
        compose.await { compose.spreadFirstBlock() == 80 }
        compose.advance(300)
        assertEquals(80, compose.fragments().first().block)
        assertEquals(0, compose.fragments().first().startOffset)

        compose.onNodeWithTag("reader_search_next").performClick()
        compose.await { searchCount().startsWith("3 sur ") }
        compose.await { compose.spreadFirstBlock() == 160 }
        compose.advance(300)
        assertEquals(160, compose.fragments().first().block)
    }

    @Test
    fun readingOnWithTheSearchOpenIsNotPulledBackToTheMatchWhenThePagesAreLaidOutAgain() {
        val graph = graphOf()
        show(graph)
        openSearch("bloc 150.")
        compose.await { compose.fragments().any { it.block == 150 } }
        compose.advance(300)

        // The person reads on, two spreads further, with the search still open.
        assertTrue(compose.turnPage(forward = true))
        assertTrue(compose.turnPage(forward = true))
        val readingAt = compose.spreadFirstBlock()
        assertTrue("the match is behind: $readingAt", readingAt > 150)
        assertTrue(compose.fragments().none { it.block == 150 })

        // The pages are built anew (here by the setting, as a rotation does): they open where the person was reading.
        graph.settings.state.value = pagedSettings(TwoPages.NEVER)
        compose.await { compose.exists("reader_list") }
        graph.settings.state.value = pagedSettings(TwoPages.AUTO)
        compose.waitForSpread()
        compose.advance(500)
        assertTrue("still past the match: ${compose.fragments().first()}", compose.spreadFirstBlock() > 150)
        assertTrue(compose.fragments().none { it.block == 150 })
    }

    // ---- voice ---------------------------------------------------------------------------------------------------------------

    @Test
    fun theSpreadTurnsToASpokenSentenceBeyondItWithoutOfferingToFollowAgain() {
        val graph = graphOf()
        show(graph)
        startVoice(graph)
        speak(graph, 150, 0)
        compose.await { compose.spreadFirstBlock() == 150 }
        compose.advance(300)
        val first = compose.fragments().first()
        assertEquals(150, first.block)
        assertEquals(0, first.startOffset)
        assertEquals(0, first.page)
        assertFalse("a turn made by the voice is not the person's", compose.exists("reader_follow_voice"))
    }

    @Test
    fun aSentenceOnTheRightPageKeepsTheSpreadAndAfterATurnByHandTheButtonBringsBackTheVoice() {
        val graph = graphOf()
        show(graph)
        startVoice(graph)
        val content = syntheticContent(240)
        val before = compose.fragments()
        val onRight = before.first { it.page == 1 && it.top == 0 && it.endOffset == content.blocks[it.block].text.length }
        speak(graph, onRight.block, 1)
        compose.advance(500)
        assertEquals("a sentence entirely on the spread moves nothing", before, compose.fragments())
        assertFalse(compose.exists("reader_follow_voice"))

        assertTrue("the page turns by hand", compose.turnPage(forward = true))
        compose.await { compose.exists("reader_follow_voice") }
        assertTrue(compose.fragments().none { it.block == onRight.block })

        compose.onNodeWithTag("reader_follow_voice").performClick()
        compose.await { !compose.exists("reader_follow_voice") }
        compose.await { compose.fragments().any { it.block == onRight.block } }
        compose.advance(300)
        val start = spokenRange(content.blocks[onRight.block], 1).start
        assertTrue(
            "the sentence at $start is on the spread again: ${compose.fragments()}",
            compose.fragments().any { it.block == onRight.block && it.startOffset <= start && start < it.endOffset },
        )
    }

    // ---- blocks seen ---------------------------------------------------------------------------------------------------------

    @Test
    fun everyBlockOfTheSpreadIsSeenAfterAWhileAndNoneBeyond() {
        val graph = graphOf()
        show(graph)
        val fragments = compose.fragments()
        val expected = (fragments.first().block..fragments.last().block).toSet()
        assertTrue("a block that just came on screen is not seen yet", graph.documents.seen[DOC].orEmpty().isEmpty())
        compose.await { graph.documents.seen[DOC].orEmpty().isNotEmpty() }
        compose.advance(500)
        assertEquals(expected, graph.documents.seen[DOC].orEmpty().toSet())
        assertTrue(expected.size > 3)
    }

    // ---- skim mode -----------------------------------------------------------------------------------------------------------

    @Test
    fun aDimmedParagraphOpensOnATouchAndTheSpreadStaysWhereItWas() {
        val graph = graphOf()
        val session = graph.startSession(ReadingPlan(reading = ReadingMode.SKIM), documentId = DOC)
        show(graph, sessionId = session, startBlock = 100)
        assertEquals(100, compose.spreadFirstBlock())
        val before = compose.fragments()
        fun dimmed() = compose.paragraph("Première phrase du bloc 100.").styledText().spanStyles.filter { it.item.color != Color.Unspecified }

        assertTrue("the first sentence is bright, the rest dimmed", dimmed().isNotEmpty())
        compose.paragraph("Première phrase du bloc 100.").performClick()
        compose.advance(300)
        assertTrue("a touch shows the paragraph in full", dimmed().isEmpty())
        assertEquals("a touch on a block is not a page turn", before, compose.fragments())
        assertEquals(100, compose.spreadFirstBlock())
    }

    @Test
    fun onTwoPagesTooTheSkimOfASessionOnAPartGoesOnPastThePart() {
        val graph = graphOf()
        // The session works on blocks 100 to 110; the person has read on, to block 150.
        val session = graph.startSession(ReadingPlan(reading = ReadingMode.SKIM, firstBlock = 100, lastBlock = 110), documentId = DOC)
        show(graph, sessionId = session, startBlock = 150)
        assertEquals(150, compose.spreadFirstBlock())
        val styles = compose.paragraph("Première phrase du bloc 150.").styledText().spanStyles
        assertTrue("the rest of the paragraph is dimmed", styles.any { it.item.color != Color.Unspecified })
        assertTrue("its first sentence is put forward", styles.any { it.item.fontWeight == SKIM_EMPHASIS_WEIGHT })
    }

    // ---- marks of the questions ----------------------------------------------------------------------------------------------

    @Test
    fun theMarkOfAQuestionOnTheSpreadOpensTheQuestions() {
        val graph = FakeGraph()
        graph.settings.state.value = pagedSettings()
        graph.questions.all.value = Samples.questions()
        val marked = Samples.questions().map { it.passage.block }.toSet()
        show(graph, documentId = Samples.ARTICLE_ID)
        var turns = 0
        while (compose.fragments().none { it.block in marked } && turns++ < 10) {
            if (!compose.turnPage(forward = true)) break
        }
        val block = compose.fragments().first { it.block in marked }.block
        compose.await { compose.onAllNodesWithTag("reader_mark_$block").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithTag("reader_mark_$block").onFirst().performClick()
        compose.await { compose.exists("reader_sheet") }
        assertTrue(compose.exists("reader_question_text"))
    }

    // ---- right-to-left ------------------------------------------------------------------------------------------------------

    @Test
    fun aRightToLeftDocumentStartsOnTheRightPageAndTheLeftMarginTurnsForward() {
        val graph = graphOf()
        graph.documents.all.value = graph.documents.all.value.map { if (it.id == DOC) it.copy(language = "ar") else it }
        show(graph)
        val spread = compose.onNodeWithTag("reader_spread").fetchSemanticsNode().boundsInRoot
        val first = compose.paragraph("Première phrase du bloc 1.").fetchSemanticsNode().boundsInRoot
        assertTrue("the first page is the right one: $first in $spread", first.center.x > spread.center.x)
        assertEquals(0, compose.fragments().first().block)

        val before = compose.fragments()
        compose.onNodeWithTag("reader_spread").performTouchInput { click(Offset(4f, height * 0.5f)) }
        compose.advance(300)
        val after = compose.fragments()
        assertNotEquals("a touch in the left margin turns forward", before, after)
        assertFollows(before, after)

        compose.onNodeWithTag("reader_spread").performTouchInput { click(Offset(width - 4f, height * 0.5f)) }
        compose.advance(300)
        assertEquals("the right margin turns back to where the pages started", before.first(), compose.fragments().first())
    }

    // ---- changing layout -----------------------------------------------------------------------------------------------------

    @Test
    fun choosingNeverTwoPagesInTheDisplaySheetGivesTheListAtTheSameBlock() {
        val graph = graphOf()
        show(graph, startBlock = 100)
        assertTrue("the page turns", compose.turnPage(forward = true))
        val block = compose.spreadFirstBlock()
        assertTrue(block >= 100)

        // The page turn hid the bars: a touch in the middle brings the toolbar back.
        compose.touchMiddle()
        compose.onNodeWithTag("reader_tool_display").performClick()
        compose.await { compose.exists("reader_two_pages") }
        compose.onNode(hasContentDescription("Deux pages côte à côte", substring = true)).performScrollTo().performClick()
        compose.onNodeWithText("Jamais").performClick()
        compose.await { compose.exists("reader_list") }
        compose.advance(300)
        assertFalse(compose.exists("reader_spread"))
        assertEquals(block, compose.firstVisibleBlock())
    }
}
