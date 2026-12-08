package io.github.benidrissa.lectio.ui.zoom

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performMultiModalInput
import androidx.compose.ui.test.performTrackpadInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Ctrl + wheel, Ctrl + "+", "-", "0", the touch pad and the screen reader's actions: the routes that need no pinch. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
@OptIn(ExperimentalTestApi::class)
class ReflowInputTest {
    @get:Rule val compose = createComposeRule()

    private val paragraphs = harnessParagraphs(300)
    private val focus = FocusRequester()

    private class Setup(val listState: LazyListState, val persisted: MutableList<Float>, val controller: () -> ReaderZoomController)

    private fun open(initialScale: Float = 1f): Setup {
        val listState = LazyListState()
        val persisted = mutableListOf<Float>()
        var controller: ReaderZoomController? = null
        compose.setContent {
            ReaderHarness(paragraphs, listState, initialScale = initialScale, focusRequester = focus, persisted = persisted, onController = { controller = it })
        }
        compose.waitForIdle()
        compose.runOnIdle { focus.requestFocus() }
        compose.waitForIdle()
        return Setup(listState, persisted) { checkNotNull(controller) }
    }

    private fun scrolled(state: LazyListState): Int = state.firstVisibleItemIndex * 100_000 + state.firstVisibleItemScrollOffset

    @Test
    fun `Ctrl and the wheel turned away from the person zoom in one stop`() {
        val setup = open()
        compose.onNodeWithTag("harness").performMultiModalInput {
            key { keyDown(Key.CtrlLeft) }
            mouse {
                moveTo(center)
                scroll(-1f)
            }
            key { keyUp(Key.CtrlLeft) }
        }
        compose.waitForIdle()
        assertEquals(1.1f, setup.controller().zoom.committed, 0f)
        assertEquals(listOf(1.1f), setup.persisted)
    }

    @Test
    fun `Ctrl and the wheel turned toward the person zoom out one stop`() {
        val setup = open()
        compose.onNodeWithTag("harness").performMultiModalInput {
            key { keyDown(Key.CtrlLeft) }
            mouse {
                moveTo(center)
                scroll(1f)
            }
            key { keyUp(Key.CtrlLeft) }
        }
        compose.waitForIdle()
        assertEquals(0.9f, setup.controller().zoom.committed, 0f)
    }

    @Test
    fun `Ctrl and the wheel hand a step to the listener and the list does not scroll`() {
        val listState = LazyListState()
        val steps = mutableListOf<Int>()
        val scales = mutableListOf<Float>()
        compose.setContent { WheelHarness(paragraphs, listState, steps, scales) }
        compose.onNodeWithTag("harness").performMultiModalInput {
            key { keyDown(Key.CtrlLeft) }
            mouse {
                moveTo(center)
                scroll(-1f)
                scroll(-1f)
                scroll(1f)
            }
            key { keyUp(Key.CtrlLeft) }
        }
        compose.waitForIdle()
        assertEquals("away from the person is larger", listOf(1, 1, -1), steps)
        assertEquals("the list did not scroll", 0, scrolled(listState))
    }

    @Test
    fun `the wheel without Ctrl scrolls the list and hands nothing over`() {
        val listState = LazyListState()
        val steps = mutableListOf<Int>()
        val scales = mutableListOf<Float>()
        compose.setContent { WheelHarness(paragraphs, listState, steps, scales) }
        compose.onNodeWithTag("harness").performMouseInput {
            moveTo(center)
            scroll(3f)
        }
        compose.waitForIdle()
        assertTrue("nothing handed over: $steps", steps.isEmpty())
        assertTrue("the list scrolled: ${scrolled(listState)}", scrolled(listState) > 0)
    }

    @Test
    fun `a touch pad pinch hands its factor to the listener and the list does not scroll`() {
        val listState = LazyListState()
        val steps = mutableListOf<Int>()
        val scales = mutableListOf<Float>()
        compose.setContent { WheelHarness(paragraphs, listState, steps, scales) }
        compose.onNodeWithTag("harness").performTrackpadInput {
            moveTo(center)
            scaleStart()
            scaleChangeBy(1.1f)
            scaleChangeBy(1.2f)
            scaleEnd()
        }
        compose.waitForIdle()
        assertTrue("the factors arrived: $scales", scales.isNotEmpty())
        assertEquals(1.32f, scales.fold(1f) { a, b -> a * b }, 0.01f)
        assertEquals(0, scrolled(listState))
    }

    @Test
    fun `the wheel alone does not zoom the reader`() {
        val setup = open()
        compose.onNodeWithTag("harness").performMouseInput {
            moveTo(center)
            scroll(3f)
        }
        compose.waitForIdle()
        assertEquals(1f, setup.controller().zoom.committed, 0f)
        assertTrue("scrolled: ${scrolled(setup.listState)}", scrolled(setup.listState) > 0)
    }

    @Test
    fun `Ctrl and plus, minus and zero go through the stops and back to the normal size`() {
        val setup = open()
        val node = compose.onNodeWithTag("harness")
        node.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Equals) } }
        compose.waitForIdle()
        assertEquals(1.1f, setup.controller().zoom.committed, 0f)
        node.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Plus) } }
        compose.waitForIdle()
        assertEquals(1.2f, setup.controller().zoom.committed, 0f)
        node.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.NumPadAdd) } }
        compose.waitForIdle()
        assertEquals(1.35f, setup.controller().zoom.committed, 0f)
        node.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Minus) } }
        compose.waitForIdle()
        assertEquals(1.2f, setup.controller().zoom.committed, 0f)
        node.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Zero) } }
        compose.waitForIdle()
        assertEquals(1f, setup.controller().zoom.committed, 0f)
    }

    @Test
    fun `plus and minus without Ctrl do nothing`() {
        val setup = open()
        compose.onNodeWithTag("harness").performKeyInput { pressKey(Key.Plus) }
        compose.waitForIdle()
        assertEquals(1f, setup.controller().zoom.committed, 0f)
    }

    @Test
    fun `the stops stop at the ends`() {
        val setup = open(3.5f)
        val node = compose.onNodeWithTag("harness")
        repeat(3) {
            node.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Equals) } }
            compose.waitForIdle()
        }
        assertEquals(4f, setup.controller().zoom.committed, 0f)
        assertEquals("one write for 3.5 to 4, none after", listOf(4f), setup.persisted)
    }

    @Test
    fun `a touch pad pinch previews and lays the text out when it stops`() {
        val setup = open()
        val controller = setup.controller()
        compose.runOnUiThread {
            controller.onTouchpadScale(1.1f, Offset(360f, 500f))
            controller.onTouchpadScale(1.1f, Offset(360f, 500f))
        }
        compose.waitForIdle()
        assertTrue("the preview is on while the events go on", controller.zoom.active)
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        // 1.1 x 1.1 = 1.21 settles on 1.2 once the events have stopped for a moment.
        assertEquals(1.2f, controller.zoom.committed, 1e-5f)
        assertFalse(controller.zoom.active)
        assertEquals(listOf(1.2f), setup.persisted)
    }

    @Test
    fun `a size changed from outside is shown, unless a pinch is on`() {
        val setup = open()
        val controller = setup.controller()
        compose.runOnUiThread { controller.syncFromSettings(1.75f) }
        compose.waitForIdle()
        assertEquals(1.75f, controller.zoom.committed, 0f)
        assertTrue("nothing is written back: ${setup.persisted}", setup.persisted.isEmpty())
        compose.runOnUiThread {
            controller.onBegin(Offset(100f, 100f))
            controller.syncFromSettings(3f)
        }
        assertEquals(1.75f, controller.zoom.committed, 0f)
    }

    @Test
    fun `the list offers larger, smaller and normal size to a screen reader`() {
        val setup = open()
        val actions = compose.onNodeWithTag("list").fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        val labels = actions.map(CustomAccessibilityAction::label)
        assertEquals(listOf("Agrandir le texte", "Réduire le texte", "Taille normale"), labels)
        compose.runOnUiThread { actions[0].action() }
        compose.waitForIdle()
        assertEquals(1.1f, setup.controller().zoom.committed, 0f)
        compose.runOnUiThread { actions[1].action() }
        compose.runOnUiThread { actions[1].action() }
        compose.waitForIdle()
        assertEquals(0.9f, setup.controller().zoom.committed, 0f)
        compose.runOnUiThread { actions[2].action() }
        compose.waitForIdle()
        assertEquals(1f, setup.controller().zoom.committed, 0f)
    }

    @Test
    fun `the store handing back what was written does not put the text back to an older size`() {
        val setup = open()
        val controller = setup.controller()
        compose.runOnUiThread {
            controller.setScale(1.5f)
            controller.setScale(2f)
        }
        compose.waitForIdle()
        assertEquals(listOf(1.5f, 2f), setup.persisted)
        // The settings flow comes back late: first the older write, then the last one.
        compose.runOnUiThread { controller.syncFromSettings(1.5f) }
        compose.waitForIdle()
        assertEquals("the older write came back after the newer size was shown", 2f, controller.zoom.committed, 0f)
        compose.runOnUiThread { controller.syncFromSettings(2f) }
        compose.waitForIdle()
        assertEquals(2f, controller.zoom.committed, 0f)
        // A value nobody here wrote is a change made elsewhere: it is shown.
        compose.runOnUiThread { controller.syncFromSettings(3f) }
        compose.waitForIdle()
        assertEquals(3f, controller.zoom.committed, 0f)
        assertEquals("nothing was written back", listOf(1.5f, 2f), setup.persisted)
        // And the older echo is forgotten once something else has been seen: the same number from elsewhere counts.
        compose.runOnUiThread { controller.syncFromSettings(1.5f) }
        compose.waitForIdle()
        assertEquals(1.5f, controller.zoom.committed, 0f)
    }

    @Test
    fun `a pinch that does not change the size leaves a size that is not a multiple of five percent alone`() {
        val setup = open(1.37f)
        val controller = setup.controller()
        compose.runOnUiThread {
            controller.onBegin(Offset(360f, 500f))
            controller.onEnd(Offset(360f, 500f))
        }
        compose.waitForIdle()
        assertEquals(1.37f, controller.zoom.committed, 0f)
        assertTrue("nothing was written: ${setup.persisted}", setup.persisted.isEmpty())
        assertFalse(controller.zoom.active)
    }
}
