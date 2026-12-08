package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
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

/** The way to the tutor from the reader: a button of the top bar and a line of the menu, both on the passage on screen. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ReaderTutorTest {
    @get:Rule val compose = createComposeRule()

    private val graph = FakeGraph()
    private val opened = ArrayList<Pair<Int, Int>>()

    private fun show(withTutor: Boolean, mode: ThemeMode = ThemeMode.LIGHT) {
        compose.setContent {
            Themed(graph, mode) {
                ReaderScreen(
                    documentId = Samples.ARTICLE_ID,
                    sessionId = null,
                    onExit = {},
                    onOpenVoices = {},
                    onOpenSources = {},
                    onBack = {},
                    onOpenTutor = if (withTutor) { first, last -> opened.add(first to last) } else null,
                )
            }
        }
        compose.waitForReader()
    }

    @Test
    fun `the button of the top bar opens the tutor on the blocks that are on screen`() {
        show(withTutor = true)
        compose.onNodeWithTag("reader_tutor").performClick()
        compose.waitForIdle()
        val (first, last) = opened.single()
        assertEquals(compose.firstVisibleBlock(), first)
        assertTrue("last=$last first=$first", last > first)
        assertTrue(last <= Samples.articleContent().blocks.lastIndex)
        compose.onRoot().saveScreenshot("reader_tutor_button_light")
    }

    @Test
    fun `the menu leads to the tutor too`() {
        show(withTutor = true, mode = ThemeMode.DARK)
        compose.onRoot().saveScreenshot("reader_tutor_button_dark")
        compose.onNodeWithTag("reader_menu").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("reader_menu_tutor").performClick()
        compose.waitForIdle()
        assertEquals(1, opened.size)
    }

    @Test
    fun `a reader that is given no tutor shows neither`() {
        show(withTutor = false)
        assertFalse(compose.exists("reader_tutor"))
        compose.onNodeWithTag("reader_menu").performClick()
        compose.waitForIdle()
        assertFalse(compose.exists("reader_menu_tutor"))
    }
}
