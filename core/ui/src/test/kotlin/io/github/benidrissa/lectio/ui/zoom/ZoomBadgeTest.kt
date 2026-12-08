package io.github.benidrissa.lectio.ui.zoom

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.ui.LectioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ZoomBadgeTest {
    @get:Rule val compose = createComposeRule()

    private val zoom = ReflowZoomState()

    private fun show() {
        compose.setContent { LectioTheme(ThemeMode.LIGHT) { ZoomBadge(zoom) } }
        compose.waitForIdle()
    }

    private fun percent(n: Int, suffix: String = "") = "$n %$suffix"

    @Test
    fun `nothing is shown at rest and nothing is announced when the reader opens`() {
        show()
        compose.onNodeWithTag(ZoomBadgeTags.BADGE).assertDoesNotExist()
        compose.onNodeWithTag(ZoomBadgeTags.ANNOUNCEMENT).assertDoesNotExist()
    }

    @Test
    fun `while the fingers are down it shows the size the text will settle on`() {
        show()
        compose.runOnUiThread {
            zoom.begin(Offset.Zero)
            zoom.update(1.372f, Offset.Zero)
        }
        compose.waitForIdle()
        compose.onNodeWithTag(ZoomBadgeTags.BADGE).assertIsDisplayed()
        compose.onNodeWithText(percent(135)).assertIsDisplayed()
        compose.runOnUiThread { zoom.update(0.75f, Offset.Zero) } // 1.029: within 4 % of the normal size
        compose.waitForIdle()
        compose.onNodeWithText(percent(100)).assertIsDisplayed()
    }

    @Test
    fun `it stays a second after the fingers lift, then goes`() {
        show()
        compose.runOnUiThread {
            zoom.begin(Offset.Zero)
            zoom.update(1.5f, Offset.Zero)
        }
        compose.waitForIdle()
        compose.runOnUiThread {
            zoom.commit(1.5f)
            zoom.end()
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithTag(ZoomBadgeTags.BADGE).assertIsDisplayed()
        compose.mainClock.advanceTimeBy(700)
        compose.waitForIdle()
        compose.onNodeWithTag(ZoomBadgeTags.BADGE).assertDoesNotExist()
    }

    @Test
    fun `it says maximum and minimum at the limits`() {
        show()
        compose.runOnUiThread {
            zoom.begin(Offset.Zero)
            zoom.update(9f, Offset.Zero)
        }
        compose.waitForIdle()
        compose.onNodeWithText(percent(400, " (maximum)")).assertIsDisplayed()
        compose.runOnUiThread { zoom.update(0.01f, Offset.Zero) }
        compose.waitForIdle()
        compose.onNodeWithText(percent(80, " (minimum)")).assertIsDisplayed()
    }

    @Test
    fun `it is hidden from a screen reader while it moves`() {
        show()
        compose.runOnUiThread { zoom.begin(Offset.Zero) }
        compose.waitForIdle()
        val config = compose.onNodeWithTag(ZoomBadgeTags.BADGE).fetchSemanticsNode().config
        assertNotNull(config.getOrNull(SemanticsProperties.HideFromAccessibility))
    }

    @Test
    fun `the size is announced politely once it is committed and the fingers are up`() {
        show()
        compose.runOnUiThread {
            zoom.begin(Offset.Zero)
            zoom.update(1.5f, Offset.Zero)
            zoom.commit(1.5f, Offset.Zero) // a reflow in the middle of the pinch
        }
        compose.waitForIdle()
        compose.onNodeWithTag(ZoomBadgeTags.ANNOUNCEMENT).assertDoesNotExist()

        compose.runOnUiThread {
            zoom.update(1.2f, Offset.Zero)
            zoom.commit(1.8f)
            zoom.end()
        }
        compose.waitForIdle()
        val config = compose.onNodeWithTag(ZoomBadgeTags.ANNOUNCEMENT).fetchSemanticsNode().config
        assertEquals(LiveRegionMode.Polite, config.getOrNull(SemanticsProperties.LiveRegion))
        assertEquals(listOf("Texte à ${percent(180)}"), config.getOrNull(SemanticsProperties.ContentDescription))
    }

    @Test
    fun `a change that is not a pinch is announced too`() {
        show()
        compose.runOnUiThread { zoom.set(2.5f) }
        compose.waitForIdle()
        val config = compose.onNodeWithTag(ZoomBadgeTags.ANNOUNCEMENT).fetchSemanticsNode().config
        assertEquals(listOf("Texte à ${percent(250)}"), config.getOrNull(SemanticsProperties.ContentDescription))
    }
}
