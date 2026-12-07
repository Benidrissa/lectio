package io.github.benidrissa.lectio.feature.settings

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.TwoPages
import io.github.benidrissa.lectio.testing.FakeGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class TwoPagesDisplayTest {
    @get:Rule val compose = createComposeRule()

    private val graph = FakeGraph()
    private val settings get() = graph.settings.state.value

    private fun open(paged: Boolean) {
        graph.settings.state.value = AppSettings(reader = ReaderSettings(paged = paged))
        compose.show(graph) { SettingsHost(start = SettingsPage.DISPLAY) }
    }

    private fun choose(option: String) {
        compose.onNode(hasContentDescription("Deux pages côte à côte", substring = true)).performScrollTo().performClick()
        compose.settle()
        compose.onNodeWithText(option).performClick()
        compose.settle()
    }

    @Test
    fun `in the pages layout the two-page choice is saved`() {
        open(paged = true)
        assertEquals(TwoPages.AUTO, settings.reader.twoPages)
        choose("Jamais")
        assertEquals(TwoPages.NEVER, settings.reader.twoPages)
        choose("Aussi en paysage")
        assertEquals(TwoPages.LANDSCAPE, settings.reader.twoPages)
        assertTrue(settings.reader.paged)
    }

    @Test
    fun `while scrolling the page says the choice needs the pages layout`() {
        open(paged = false)
        compose.onNodeWithTag(TwoPagesDropdownTag).performScrollTo()
        compose.onNodeWithText("Le texte s'affiche sur deux pages", substring = true).assertExists()
    }

    @Test
    fun `the hint goes away once the pages layout is chosen`() {
        open(paged = true)
        compose.onNodeWithText("Le texte s'affiche sur deux pages", substring = true).assertDoesNotExist()
    }
}
