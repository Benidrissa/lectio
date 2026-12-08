package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.LlmUsage
import io.github.benidrissa.lectio.model.ThemeMode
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

/** The sentences an AI chooses for the skim mode, on the screen: the way to them, the sheet, and what the text shows afterwards. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ReaderKeySentencesScreenTest {
    @get:Rule val compose = createComposeRule()

    private val graph =
        FakeGraph().apply {
            ai.set(AiStatus(localSupported = true, cloudKeySet = true, cloudConsent = true))
            ai.model = "claude-opus-5-5"
            ai.usage = LlmUsage(inputTokens = 900, outputTokens = 420, thinkingTokens = 380)
            // Whatever the screen holds: the second sentence of every paragraph asked about.
            ai.reply = (1..12).joinToString("\n") { "$it: 2" }
        }

    private val opening = "Lire coûte du temps"
    private val second = "La lecture accélérée"

    private fun show(mode: ThemeMode = ThemeMode.LIGHT) {
        compose.setContent {
            Themed(graph, mode) {
                ReaderScreen(documentId = Samples.ARTICLE_ID, sessionId = null, onExit = {}, onOpenVoices = {}, onOpenSources = {}, onBack = {})
            }
        }
        compose.waitForReader()
    }

    private fun skimOn() {
        compose.onNodeWithTag("reader_tool_skim").performClick()
        compose.await { compose.exists("reader_skim_keys") }
    }

    /** Where the heavier weight of the skim mode starts in the opening paragraph. */
    private fun heavyStarts(): List<Int> = compose.paragraph(opening).styledText().spanStyles.filter { it.item.fontWeight == SKIM_EMPHASIS_WEIGHT }.map { it.start }

    private fun askFromTheSkimLine() {
        compose.onNodeWithTag("reader_skim_keys").performClick()
        compose.await { compose.exists("reader_keys_ask") }
        compose.onNodeWithTag("reader_keys_ask").performClick()
        compose.await { compose.exists("reader_keys_figures") }
    }

    @Test
    fun `the way to the sentences of the AI exists only in skim mode`() {
        show()
        assertFalse(compose.exists("reader_skim_keys"))
        compose.onNodeWithTag("reader_menu").performClick()
        compose.waitForIdle()
        assertFalse(compose.exists("reader_menu_keys"))
    }

    @Test
    fun `the sheet says what would be sent, and one touch puts the chosen sentences forward`() {
        show()
        skimOn()
        assertEquals("the first sentence is put forward", listOf(0), heavyStarts())
        compose.onNodeWithTag("reader_skim_keys").performClick()
        compose.await { compose.exists("reader_keys_ask") }
        assertTrue(graph.ai.requests.isEmpty())
        compose.onNodeWithTag("reader_keys_offer").assertTextContains("Rien d'autre", substring = true)
        compose.onRoot().saveScreenshot("reader_keys_sheet_light")

        compose.onNodeWithTag("reader_keys_ask").performClick()
        compose.await { compose.exists("reader_keys_figures") }
        assertEquals(1, graph.ai.requests.size)
        compose.onNodeWithTag("reader_keys_moved").assertTextContains("une autre phrase que la première", substring = true)
        compose.onNodeWithTag("reader_keys_cost").assertTextContains("0,0120 $", substring = true)
        compose.onRoot().saveScreenshot("reader_keys_result_light")

        compose.onNodeWithTag("reader_sheet_close").performClick()
        compose.await { !compose.exists("reader_sheet") }
        val text = compose.paragraph(opening).styledText()
        val at = text.text.indexOf(second)
        assertEquals("the sentence the AI chose is put forward in place of the first", listOf(at), heavyStarts())
        // The rest of the paragraph is dimmed on both sides of it.
        val coloured = text.spanStyles.filter { it.item.color.isSpecified }
        assertTrue("dimmed before: $coloured", coloured.any { it.start == 0 && it.end <= at })
        assertTrue("dimmed after: $coloured", coloured.any { it.start > at && it.end == text.text.length })

        // The switch of the skim line puts the first sentences back, and the AI's again.
        compose.onNodeWithTag("reader_skim_keys_compare").performClick()
        compose.await { heavyStarts() == listOf(0) }
        compose.onNodeWithTag("reader_skim_keys_compare").performClick()
        compose.await { heavyStarts() == listOf(at) }
        compose.onNodeWithTag("reader_list").performScrollToIndex(Samples.articleContent().blocks.first { it.text.startsWith(opening) }.index)
        compose.advance(60)
        compose.onRoot().saveScreenshot("reader_keys_text_light")
    }

    @Test
    fun `the menu leads there too, and the dark theme shows the chosen sentence`() {
        show(ThemeMode.DARK)
        skimOn()
        compose.onNodeWithTag("reader_menu").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("reader_menu_keys").performClick()
        compose.await { compose.exists("reader_keys_ask") }
        compose.onRoot().saveScreenshot("reader_keys_sheet_dark")
        compose.onNodeWithTag("reader_keys_ask").performClick()
        compose.await { compose.exists("reader_keys_figures") }
        compose.onRoot().saveScreenshot("reader_keys_result_dark")
        compose.onNodeWithTag("reader_sheet_close").performClick()
        compose.await { !compose.exists("reader_sheet") }
        assertEquals(listOf(compose.paragraph(opening).styledText().text.indexOf(second)), heavyStarts())
        // The paragraph itself, for the eye: its second sentence forward, the first and the third dimmed.
        compose.onNodeWithTag("reader_list").performScrollToIndex(Samples.articleContent().blocks.first { it.text.startsWith(opening) }.index)
        compose.advance(60)
        compose.onRoot().saveScreenshot("reader_keys_text_dark")
    }

    @Test
    fun `without a key the sheet says what is missing and offers no button`() {
        graph.ai.set(AiStatus(localSupported = true))
        show()
        skimOn()
        compose.onNodeWithTag("reader_skim_keys").performClick()
        compose.await { compose.exists("reader_keys_not_ready") }
        assertFalse(compose.exists("reader_keys_ask"))
        assertFalse(compose.exists("reader_keys_model"))
        compose.onRoot().saveScreenshot("reader_keys_not_ready_light")
    }

    @Test
    fun `a page already asked about has nothing left to send`() {
        show()
        skimOn()
        askFromTheSkimLine()
        compose.await { compose.exists("reader_keys_nothing") }
        assertFalse(compose.exists("reader_keys_ask"))
        assertEquals(1, graph.ai.requests.size)
    }
}
