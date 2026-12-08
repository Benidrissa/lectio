package io.github.benidrissa.lectio.ui.zoom

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.ui.LectioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class TextSizeControlTest {
    @get:Rule val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private var current = 1f

    private fun show(initial: Float, hint: String? = null, useDefaultHint: Boolean = true) {
        compose.setContent {
            var scale by remember { mutableFloatStateOf(initial) }
            current = scale
            LectioTheme(ThemeMode.LIGHT) {
                if (useDefaultHint) {
                    TextSizeControl(
                        scale = scale,
                        onScale = {
                            calls += "scale $it"
                            scale = it
                        },
                        onReset = {
                            calls += "reset"
                            scale = 1f
                        },
                    )
                } else {
                    TextSizeControl(scale = scale, onScale = { scale = it }, onReset = { scale = 1f }, hint = hint)
                }
            }
        }
    }

    private fun percentText(percent: Int) = "$percent %"

    @Test
    fun `the plus button goes to the next stop and the minus button to the previous one`() {
        show(1f)
        compose.onNodeWithTag(TextSizeControlTags.LARGER).performClick()
        compose.onNodeWithTag(TextSizeControlTags.VALUE).assertTextEquals(percentText(110))
        compose.onNodeWithTag(TextSizeControlTags.LARGER).performClick()
        compose.onNodeWithTag(TextSizeControlTags.VALUE).assertTextEquals(percentText(120))
        compose.onNodeWithTag(TextSizeControlTags.SMALLER).performClick()
        compose.onNodeWithTag(TextSizeControlTags.SMALLER).performClick()
        compose.onNodeWithTag(TextSizeControlTags.SMALLER).performClick()
        compose.onNodeWithTag(TextSizeControlTags.VALUE).assertTextEquals(percentText(90))
        assertEquals(listOf("scale 1.1", "scale 1.2", "scale 1.1", "scale 1.0", "scale 0.9"), calls)
    }

    @Test
    fun `a size between two stops steps to the next stop in the direction pressed`() {
        show(1.4f)
        compose.onNodeWithTag(TextSizeControlTags.VALUE).assertTextEquals(percentText(140))
        compose.onNodeWithTag(TextSizeControlTags.LARGER).performClick()
        assertEquals(listOf("scale 1.5"), calls)
        compose.onNodeWithTag(TextSizeControlTags.SMALLER).performClick()
        assertEquals("scale 1.35", calls.last())
    }

    @Test
    fun `the buttons are disabled at the limits`() {
        show(4f)
        compose.onNodeWithTag(TextSizeControlTags.LARGER).assertIsNotEnabled()
        compose.onNodeWithTag(TextSizeControlTags.SMALLER).assertIsEnabled()
        compose.onNodeWithTag(TextSizeControlTags.SMALLER).performClick()
        compose.onNodeWithTag(TextSizeControlTags.LARGER).assertIsEnabled()
        compose.onNodeWithTag(TextSizeControlTags.VALUE).assertTextEquals(percentText(350))
    }

    @Test
    fun `the minimum disables the minus button`() {
        show(0.8f)
        compose.onNodeWithTag(TextSizeControlTags.SMALLER).assertIsNotEnabled()
        compose.onNodeWithTag(TextSizeControlTags.LARGER).assertIsEnabled()
    }

    @Test
    fun `the reset goes back to the normal size and is only offered when the size is not normal`() {
        show(2.5f)
        compose.onNodeWithTag(TextSizeControlTags.RESET).assertIsEnabled()
        compose.onNodeWithTag(TextSizeControlTags.RESET).performClick()
        compose.onNodeWithTag(TextSizeControlTags.VALUE).assertTextEquals(percentText(100))
        compose.onNodeWithTag(TextSizeControlTags.RESET).assertIsNotEnabled()
        assertEquals(listOf("reset"), calls)
    }

    @Test
    fun `the slider has a stop for each size and its thumb follows the size`() {
        show(1f)
        val info = compose.onNodeWithTag(TextSizeControlTags.SLIDER).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
        assertNotNull(info)
        info as ProgressBarRangeInfo
        assertEquals(2f, info.current, 0f)
        assertEquals(0f..12f, info.range)
        assertEquals(11, info.steps)
    }

    @Test
    fun `the slider moves to a stop and reports it`() {
        show(1f)
        compose.onNodeWithTag(TextSizeControlTags.SLIDER).performSemanticsAction(SemanticsActions.SetProgress) { it(8f) }
        compose.onNodeWithTag(TextSizeControlTags.VALUE).assertTextEquals(percentText(200))
        assertEquals("scale 2.0", calls.last())
        compose.onNodeWithTag(TextSizeControlTags.SLIDER).performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        compose.onNodeWithTag(TextSizeControlTags.VALUE).assertTextEquals(percentText(80))
    }

    @Test
    fun `dragging the slider to the end reaches the largest size`() {
        show(1f)
        compose.onNodeWithTag(TextSizeControlTags.SLIDER).performTouchInput {
            down(Offset(centerX, centerY))
            moveTo(Offset(centerX + width / 4f, centerY))
            moveTo(Offset(right - 1f, centerY))
            up()
        }
        compose.waitForIdle()
        compose.onNodeWithTag(TextSizeControlTags.VALUE).assertTextEquals(percentText(400))
    }

    @Test
    fun `a size that is not a stop is shown as it is and the slider sits on the nearest stop`() {
        show(1.37f)
        compose.onNodeWithTag(TextSizeControlTags.VALUE).assertTextEquals(percentText(137))
        val info = compose.onNodeWithTag(TextSizeControlTags.SLIDER).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
        assertEquals(5f, info?.current)
    }

    @Test
    fun `the buttons have names and are at least 48 dp`() {
        show(1f)
        compose.onNodeWithContentDescription("Réduire le texte").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        compose.onNodeWithContentDescription("Agrandir le texte").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag(TextSizeControlTags.RESET).assertHeightIsAtLeast(48.dp)
        // The slider keeps Material's own 44 dp of thumb and track; the 48 dp are for the buttons.
        compose.onNodeWithTag(TextSizeControlTags.SLIDER).assertHeightIsAtLeast(44.dp)
    }

    @Test
    fun `the slider says what it is and its state for a screen reader`() {
        show(1.5f)
        val config = compose.onNodeWithTag(TextSizeControlTags.SLIDER).fetchSemanticsNode().config
        assertEquals(listOf("Taille du texte"), config.getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(percentText(150), config.getOrNull(SemanticsProperties.StateDescription))
    }

    @Test
    fun `the hint is there by default and can be replaced or left out`() {
        show(1f)
        compose.onNodeWithText("Vous pouvez aussi pincer le texte avec deux doigts pour l'agrandir ou le réduire.").assertExists()
    }

    @Test
    fun `a given hint replaces the default one`() {
        show(1f, hint = "Un autre conseil.", useDefaultHint = false)
        compose.onNodeWithText("Un autre conseil.").assertExists()
    }

    @Test
    fun `without a hint the line is left out`() {
        show(1f, hint = null, useDefaultHint = false)
        compose.onNodeWithTag(TextSizeControlTags.HINT).assertDoesNotExist()
    }

    @Test
    fun `a value that is not a number is shown as the normal size`() {
        show(Float.NaN)
        compose.onNodeWithTag(TextSizeControlTags.VALUE).assertTextEquals(percentText(100))
    }
}
