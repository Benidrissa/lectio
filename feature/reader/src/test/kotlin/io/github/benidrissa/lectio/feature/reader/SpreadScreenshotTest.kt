package io.github.benidrissa.lectio.feature.reader

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.TwoPages
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * Renders the two pages in the themes and saves PNGs under `build/screenshots` (reader_spread_<what>_<theme>), to be looked at.
 * Each look also checks the captured image: the margin has the colour of the theme, both halves of the page area hold text, and,
 * with the bars hidden, nothing is drawn in the gutter between the pages.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = TABLET)
class SpreadScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun render(
        graph: FakeGraph,
        theme: ThemeMode,
        twoPages: TwoPages = TwoPages.AUTO,
        fontScale: Float = 1.6f,
        documentId: String = Samples.ARTICLE_ID,
        sessionId: Long? = null,
        withAudioBar: Boolean = false,
    ) {
        // The pinch hint is a line over the middle of the bottom edge, where these tests look for an empty gutter: it is already seen.
        graph.settings.state.value =
            pagedSettings(twoPages, ReaderSettings(fontScale = fontScale)).copy(theme = theme, hintsSeen = setOf(io.github.benidrissa.lectio.model.AppSettings.HINT_READER_ZOOM))
        compose.setContent {
            Themed(graph, theme) {
                ReaderScreen(
                    documentId = documentId,
                    sessionId = sessionId,
                    onExit = {},
                    onOpenVoices = {},
                    onOpenSources = {},
                    onBack = {},
                    startBlock = null,
                    audioBar =
                        if (withAudioBar) {
                            { _ ->
                                Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.secondaryContainer) {
                                    Text("Lecture en cours · Voix du téléphone", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        } else {
                            {}
                        },
                )
            }
        }
        compose.waitForSpread()
        compose.advance(900)
    }

    private fun shoot(name: String, theme: ThemeMode) {
        compose.advance(60)
        compose.onRoot().saveScreenshot("reader_spread_${name}_${theme.name.lowercase()}")
    }

    // ---- reading the captured image ----------------------------------------------------------------------------------------

    private fun pixels() = compose.onRoot().captureToImage().toPixelMap()

    private fun background(): Color {
        val map = pixels()
        return map[3, map.height / 2]
    }

    private fun matchesTheme(color: Color, theme: ThemeMode): Boolean =
        when (theme) {
            ThemeMode.DARK -> color.luminance() < 0.2f
            ThemeMode.LIGHT -> color.luminance() > 0.8f
            else -> color.luminance() in 0.6f..0.95f && color.red > color.blue
        }

    private fun differs(a: Color, b: Color): Boolean = abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue) > 0.08f

    /** The theme's colour in the outer margin, text on both halves of the page area, and a piece of text on each page. */
    private fun looksRight(theme: ThemeMode) {
        compose.await { matchesTheme(background(), theme) }
        val map = pixels()
        val bg = map[3, map.height / 2]
        assertTrue("margin in the colour of the $theme theme", matchesTheme(bg, theme))
        val top = map.height / 10
        val bottom = map.height * 88 / 100
        fun textIn(from: Int, to: Int): Boolean {
            var y = top
            while (y < bottom) {
                var x = from
                while (x < to) {
                    if (differs(map[x, y], bg)) return true
                    x += 2
                }
                y += 2
            }
            return false
        }
        assertTrue("text on the left half", textIn(map.width / 20, map.width / 2 - 8))
        assertTrue("text on the right half", textIn(map.width / 2 + 8, map.width - map.width / 20))
        val pages = compose.fragments().map { it.page }.toSet()
        assertEquals("both pages hold fragments", setOf(0, 1), pages)
    }

    /** With the bars hidden, the gutter between the pages shows nothing but the page. */
    private fun gutterIsEmpty() {
        assertFalse("the bars are hidden", compose.exists("reader_tool_skim"))
        val map = pixels()
        val bg = map[3, map.height / 2]
        val x0 = map.width / 2 - 1
        var y = map.height / 10
        while (y < map.height * 88 / 100) {
            for (x in x0..x0 + 2) {
                assertFalse("no text in the gutter at ($x, $y)", differs(map[x, y], bg))
            }
            y += 2
        }
    }

    /** Changes the theme in place and waits for the page to take it. */
    private fun flipTo(graph: FakeGraph, theme: ThemeMode) {
        graph.settings.state.value = graph.settings.state.value.copy(theme = theme)
        compose.await { matchesTheme(background(), theme) }
        compose.advance(300)
    }

    // ---- plain reading -----------------------------------------------------------------------------------------------------

    @Test
    fun plainReadingInTheThreeThemes() {
        val graph = FakeGraph()
        render(graph, ThemeMode.DARK)
        for (theme in listOf(ThemeMode.DARK, ThemeMode.LIGHT, ThemeMode.SEPIA)) {
            if (theme != ThemeMode.DARK) flipTo(graph, theme)
            if (!compose.exists("reader_tool_skim")) compose.touchMiddle()
            looksRight(theme)
            shoot("plain_bars", theme)
            compose.touchMiddle()
            looksRight(theme)
            gutterIsEmpty()
            shoot("plain", theme)
        }
    }

    // ---- every kind of block -----------------------------------------------------------------------------------------------

    @Test
    fun aRichDocumentInDarkAndLight() {
        val graph = FakeGraph()
        graph.addDocument("doc-rich", richContent())
        render(graph, ThemeMode.DARK, fontScale = 1.4f, documentId = "doc-rich")
        looksRight(ThemeMode.DARK)
        shoot("rich", ThemeMode.DARK)
        flipTo(graph, ThemeMode.LIGHT)
        looksRight(ThemeMode.LIGHT)
        shoot("rich", ThemeMode.LIGHT)
    }

    // ---- skim mode with marks ----------------------------------------------------------------------------------------------

    @Test
    fun skimModeWithMarksInDarkAndLight() {
        val graph = FakeGraph()
        graph.questions.all.value = Samples.questions()
        val session = graph.startSession(ReadingPlan(reading = ReadingMode.SKIM), minutes = 15)
        render(graph, ThemeMode.DARK, sessionId = session)
        looksRight(ThemeMode.DARK)
        shoot("skim", ThemeMode.DARK)
        flipTo(graph, ThemeMode.LIGHT)
        looksRight(ThemeMode.LIGHT)
        shoot("skim", ThemeMode.LIGHT)
    }

    // ---- the spoken sentence -----------------------------------------------------------------------------------------------

    @Test
    fun theSpokenSentenceInDark() {
        val graph = FakeGraph()
        runBlocking { graph.voices.select("system:fr-fr-x-vlf-local") }
        render(graph, ThemeMode.DARK, withAudioBar = true)
        compose.onNodeWithTag("reader_tool_audio").performClick()
        compose.await { graph.audio.request != null }
        graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = Samples.ARTICLE_ID, block = 4, sentence = 1, total = 20))
        compose.await {
            compose.onAllNodes(hasText("Lire coûte du temps", substring = true)).fetchSemanticsNodes().any { node ->
                node.styledText().spanStyles.any { it.item.background != Color.Unspecified }
            }
        }
        compose.advance(600)
        looksRight(ThemeMode.DARK)
        shoot("spoken", ThemeMode.DARK)
    }

    // ---- search ------------------------------------------------------------------------------------------------------------

    @Test
    fun searchWithMatchesInDark() {
        render(FakeGraph(), ThemeMode.DARK)
        compose.onNodeWithTag("reader_search").performClick()
        compose.await { compose.exists("reader_search_field") }
        compose.onNodeWithTag("reader_search_field").performTextInput("survol")
        compose.await { compose.onNodeWithTag("reader_search_count").fetchSemanticsNode().styledText().text.contains(" sur ") }
        compose.advance(600)
        assertTrue(compose.fragments().isNotEmpty())
        looksRight(ThemeMode.DARK)
        shoot("search", ThemeMode.DARK)
    }

    // ---- the display sheet, scrolled to the new drop-down ------------------------------------------------------------------

    @Test
    fun theDisplaySheetOnASpreadInDarkAndLight() {
        val graph = FakeGraph()
        render(graph, ThemeMode.DARK)
        looksRight(ThemeMode.DARK)
        compose.onNodeWithTag("reader_tool_display").performClick()
        compose.await { compose.exists(io.github.benidrissa.lectio.ui.zoom.TextSizeControlTags.LARGER) }
        compose.onNodeWithTag("reader_two_pages").performScrollTo()
        compose.advance(300)
        assertTrue(compose.exists("reader_two_pages"))
        assertFalse("the hint only shows in the scrolling layout", compose.exists("reader_two_pages_hint"))
        assertTrue("the pages stay behind the sheet", compose.spreadExists())
        shoot("display", ThemeMode.DARK)
        flipTo(graph, ThemeMode.LIGHT)
        compose.onNodeWithTag("reader_two_pages").performScrollTo()
        compose.advance(300)
        assertTrue(compose.exists("reader_two_pages"))
        shoot("display", ThemeMode.LIGHT)
    }

    // ---- a large phone in landscape ----------------------------------------------------------------------------------------

    @Test
    @Config(qualifiers = PHONE_LANDSCAPE)
    fun aLargePhoneInLandscapeInDarkAndLight() {
        val graph = FakeGraph()
        render(graph, ThemeMode.DARK, twoPages = TwoPages.LANDSCAPE, fontScale = 1.0f)
        looksRight(ThemeMode.DARK)
        shoot("landscape", ThemeMode.DARK)
        flipTo(graph, ThemeMode.LIGHT)
        looksRight(ThemeMode.LIGHT)
        shoot("landscape", ThemeMode.LIGHT)
    }

    // ---- the middle of a long document -------------------------------------------------------------------------------------

    @Test
    fun aSpreadInTheMiddleOfALongDocumentAfterTwoPageTurnsInDark() {
        val graph = FakeGraph()
        graph.addDocument("doc-long", syntheticContent(300))
        render(graph, ThemeMode.DARK, fontScale = 1.0f, documentId = "doc-long")
        val first = compose.fragments()
        assertTrue("first turn", compose.turnPage())
        val second = compose.fragments()
        assertFollows(first, second)
        assertTrue("second turn", compose.turnPage())
        val third = compose.fragments()
        assertFollows(second, third)
        assertContiguous(third)
        assertTrue("further into the text", compose.spreadFirstBlock() > 0)
        looksRight(ThemeMode.DARK)
        gutterIsEmpty()
        shoot("long_middle", ThemeMode.DARK)
    }
}
