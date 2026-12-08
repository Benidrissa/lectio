package io.github.benidrissa.lectio.feature.reader

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.TranslationPhase
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import io.github.benidrissa.lectio.ui.zoom.PictureViewerTags
import io.github.benidrissa.lectio.ui.zoom.TextSizeControlTags
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Translation and zoom in the two-page layout, through the whole screen at the size of a tablet: the translation follows the
 * spreads, the strip and the problem card show, a long press opens the peek without turning the page, a pinch and the size
 * control of the display sheet change the size (and one column comes back when pages would be too small), the button over a
 * picture opens the viewer without turning the page, and a picture keeps the page's height.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = TABLET)
class SpreadTranslationZoomTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    private val id = Samples.ARTICLE_ID

    private fun graph(display: TranslationDisplay = TranslationDisplay.ORIGINAL, scale: Float = 1f): FakeGraph =
        FakeGraph().also {
            it.settings.state.value =
                pagedSettings(reader = AppSettings().reader.copy(fontScale = scale))
                    .copy(hintsSeen = setOf(AppSettings.HINT_READER_ZOOM, AppSettings.HINT_TRANSLATION_NOTE, AppSettings.HINT_TRANSLATION_USED))
            if (display != TranslationDisplay.ORIGINAL) runBlocking { it.translator.setDisplay(id, display) }
        }

    private fun show(graph: LectioGraph) {
        compose.setContent {
            Themed(graph, ThemeMode.LIGHT) {
                ReaderScreen(documentId = id, sessionId = null, onExit = {}, onOpenVoices = {}, onOpenSources = {}, onBack = {})
            }
        }
        compose.waitForSpread()
    }

    private fun FakeGraph.fontScale(): Float = settings.state.value.reader.fontScale

    private fun FakeGraph.follows(): List<String> = translator.calls.filter { it.startsWith("follow $id") }

    private fun pinch(from: Float, to: Float) {
        compose.onNodeWithTag("reader_spread").performTouchInput {
            val centre = Offset(width / 2f, height * 0.4f)
            pinch(
                Offset(centre.x - from / 2, centre.y), Offset(centre.x - to / 2, centre.y),
                Offset(centre.x + from / 2, centre.y), Offset(centre.x + to / 2, centre.y),
                durationMillis = 400,
            )
        }
        compose.waitForIdle()
        compose.advance(900)
    }

    // ---- translation ------------------------------------------------------------------------------------------------------

    private fun followsTheSpreads(display: TranslationDisplay) {
        val graph = graph(display)
        show(graph)
        compose.await { graph.follows().isNotEmpty() && compose.onAllNodes(hasText("[T] ", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.settlePages()
        compose.advance(300)
        val fragments = compose.fragments()
        val expected = "follow $id ${minOf(fragments.first().block, lastBlock(graph))} ${minOf(fragments.last().block, lastBlock(graph))}"
        assertEquals("the session is told the blocks of the spread", expected, graph.follows().last())
        // The next spread: the session is told that one.
        if (compose.turnPage()) {
            val next = compose.fragments()
            compose.advance(300)
            assertEquals("follow $id ${minOf(next.first().block, lastBlock(graph))} ${minOf(next.last().block, lastBlock(graph))}", graph.follows().last())
        }
    }

    private fun lastBlock(graph: FakeGraph): Int = Samples.articleContent().blocks.lastIndex

    @Test fun theTranslationFollowsTheSpreadsInTranslation() = followsTheSpreads(TranslationDisplay.TRANSLATION)

    @Test fun theTranslationFollowsTheSpreadsInBoth() = followsTheSpreads(TranslationDisplay.BOTH)

    @Test
    fun theSessionRestsWhenTheTextIsCoveredByTheSearch() {
        val graph = graph(TranslationDisplay.TRANSLATION)
        show(graph)
        compose.await { graph.follows().isNotEmpty() }
        compose.onNodeWithTag("reader_search").performClick()
        compose.await { graph.translator.calls.any { it == "rest $id" } }
    }

    @Test
    fun theStripAndTheProblemCardShowOnTheSpread() {
        val graph = graph(TranslationDisplay.TRANSLATION)
        show(graph)
        compose.await { compose.exists("reader_tr_strip") && graph.translator.sessions.isNotEmpty() }
        compose.runOnIdle { graph.translator.sessions.last().set(phase = TranslationPhase.STOPPED, problem = TranslationProblem.OFFLINE) }
        compose.await { compose.exists("reader_tr_problem") }
        // A touch on a button of the card acts and does not turn the page.
        val before = compose.spreadFirstBlock()
        compose.onNodeWithTag("reader_tr_action_retry").performClick()
        compose.advance(300)
        assertTrue(graph.translator.calls.any { it == "resume $id" })
        assertEquals("the page did not turn", before, compose.spreadFirstBlock())
    }

    @Test
    fun aLongPressOnAPassageOpensThePeekAndDoesNotTurnThePage() {
        val graph = graph()
        show(graph)
        val before = compose.fragments()
        compose.onNode(hasText("Lire coûte du temps", substring = true)).performTouchInput { longClick() }
        compose.await { compose.exists("reader_peek_original") }
        assertTrue(graph.translator.calls.any { it == "translateBlock $id 4" })
        compose.onNodeWithTag("reader_peek_close").performClick()
        compose.await { !compose.exists("reader_peek_original") }
        assertEquals("the spread did not change", before, compose.fragments())
    }

    // ---- zoom -------------------------------------------------------------------------------------------------------------

    @Test
    fun aPinchChangesTheSizeAndKeepsTwoPagesWhileTheyAreBigEnough() {
        val graph = graph()
        show(graph)
        pinch(from = 200f, to = 300f)
        val scale = graph.fontScale()
        assertTrue("the text grew: $scale", scale > 1.15f && scale <= 2.2f)
        assertTrue("still two pages", compose.spreadExists())
    }

    @Test
    fun aPinchToAHugeSizeFallsBackToOneColumn() {
        val graph = graph()
        show(graph)
        pinch(from = 160f, to = 460f)
        assertTrue("the text grew: ${graph.fontScale()}", graph.fontScale() >= 1.8f)
        compose.await { compose.exists("reader_list") }
        assertFalse("pages that would be too small give way to the list", compose.spreadExists())
    }

    @Test
    fun theSizeControlOfTheDisplaySheetWorksOnTheSpreadAndFallsBackToOneColumn() {
        val graph = graph()
        show(graph)
        compose.onNodeWithTag("reader_tool_display").performClick()
        compose.await { compose.exists(TextSizeControlTags.LARGER) }
        compose.onNodeWithTag(TextSizeControlTags.LARGER).performClick()
        compose.advance(900)
        assertTrue("one step up: ${graph.fontScale()}", graph.fontScale() > 1f)
        assertTrue(compose.spreadExists())
        repeat(30) {
            if (compose.exists(TextSizeControlTags.LARGER)) compose.onNodeWithTag(TextSizeControlTags.LARGER).performClick()
            compose.advance(100)
        }
        compose.advance(900)
        assertTrue("the largest size: ${graph.fontScale()}", graph.fontScale() > 3f)
        compose.await { compose.exists("reader_list") }
        assertFalse(compose.spreadExists())
        // And back down: the pages return.
        repeat(40) {
            if (compose.exists(TextSizeControlTags.SMALLER)) compose.onNodeWithTag(TextSizeControlTags.SMALLER).performClick()
            compose.advance(100)
        }
        compose.advance(900)
        compose.await { compose.spreadExists() }
    }

    // ---- pictures ---------------------------------------------------------------------------------------------------------

    /**
     * Turns the pages until the picture of block [index] is drawn on the spread. A picture is decoded off the main thread, and its
     * block grows once the size of the picture is known, which can send it to the next page. So a spread that holds the block is
     * given the time to draw it before the page is turned: a slow machine must not turn past a picture that is still being decoded.
     */
    private fun turnToPicture(index: Int) {
        val tag = "reader_image_$index"

        fun onSpread() = compose.fragments().any { it.block == index }
        var turns = 0
        while (!(onSpread() && compose.exists(tag))) {
            if (onSpread()) {
                compose.await { compose.exists(tag) || !onSpread() }
            } else {
                check(turns++ < 20 && compose.turnPage()) { "block $index is on none of the spreads" }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun theViewerOpensFromTheButtonOfAPictureAndDoesNotTurnThePage() {
        val base = graph()
        val png = File(folder.root, "figure1.png")
        val source = Bitmap.createBitmap(600, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(AndroidColor.BLUE) }
        png.outputStream().use { source.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val withPicture =
            object : LectioGraph by base {
                override val documents: DocumentRepository =
                    object : DocumentRepository by base.documents {
                        override fun imagePath(id: String, relative: String): String = png.path
                    }
            }
        show(withPicture)
        turnToPicture(8)
        val before = compose.fragments()
        compose.await { compose.exists("reader_image_open_8") }
        compose.onNodeWithTag("reader_image_open_8").performClick()
        compose.await { compose.exists(PictureViewerTags.ROOT) }
        compose.onNodeWithTag(PictureViewerTags.CLOSE).performClick()
        compose.await { !compose.exists(PictureViewerTags.ROOT) }
        assertEquals("the page did not turn", before, compose.fragments())
    }
    @Test
    fun aPictureNeverIsTallerThanThePageAndIsCentred() {
        val base = graph()
        val png = File(folder.root, "tall.png")
        // Taller than any page of this window, and narrower than the column once it is fitted.
        val source = Bitmap.createBitmap(300, 1800, Bitmap.Config.ARGB_8888).apply { eraseColor(AndroidColor.BLUE) }
        png.outputStream().use { source.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val withPicture =
            object : LectioGraph by base {
                override val documents: DocumentRepository =
                    object : DocumentRepository by base.documents {
                        override fun imagePath(id: String, relative: String): String = png.path
                    }
            }
        show(withPicture)
        turnToPicture(8)
        val picture = compose.onNodeWithTag("reader_image_8").getBoundsInRoot()
        val page = compose.onNodeWithTag("reader_spread").getBoundsInRoot()
        val pageHeight = page.bottom - page.top
        assertTrue("the picture (${picture.bottom - picture.top}) fits in the page ($pageHeight)", picture.bottom - picture.top + 16.dp <= pageHeight)
        val pictureWidth = picture.right - picture.left
        assertTrue("it fills the width of its page: $pictureWidth", pictureWidth > 150.dp)
    }

}
