package io.github.benidrissa.lectio.ui.zoom

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The pinch detector, from the finger to the listener, on a list that scrolls and has clickable items.
 *
 * The first test is the one that decides whether multi-touch injection works under Robolectric in this project.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ReflowPinchTest {
    @get:Rule val compose = createComposeRule()

    private val paragraphs = harnessParagraphs(300)

    /** A horizontal pinch around the middle of the node: [startSpan] to [endSpan] between the fingers, in pixels. */
    private fun androidx.compose.ui.test.SemanticsNodeInteraction.pinchHorizontal(startSpan: Float, endSpan: Float, millis: Long = 400) {
        performTouchInput {
            val c = center
            pinch(c + Offset(-startSpan / 2, 0f), c + Offset(-endSpan / 2, 0f), c + Offset(startSpan / 2, 0f), c + Offset(endSpan / 2, 0f), millis)
        }
    }

    private fun scrolledPx(state: LazyListState): Int = state.firstVisibleItemIndex * 100_000 + state.firstVisibleItemScrollOffset

    @Test
    fun `smoke - a two finger pinch injected under Robolectric reaches the listener`() {
        val listener = RecordingListener()
        compose.setContent {
            GestureHarness(paragraphs, LazyListState(), listener)
        }
        compose.onNodeWithTag("harness").pinchHorizontal(startSpan = 120f, endSpan = 300f)
        compose.waitForIdle()
        assertEquals("begin", 1, listener.begins)
        assertTrue("updates ${listener.updates}", listener.updates > 3)
        assertEquals("end", 1, listener.ends)
        assertTrue("the fingers went from 120 to 300 px apart, the listener saw x${listener.ratio}", listener.ratio > 1.5f)
    }

    @Test
    fun `a pinch through the controller commits a size that is a multiple of five percent`() {
        val persisted = mutableListOf<Float>()
        var controller: ReaderZoomController? = null
        compose.setContent { ReaderHarness(paragraphs, LazyListState(), persisted = persisted, onController = { controller = it }) }
        compose.onNodeWithTag("harness").pinchHorizontal(startSpan = 120f, endSpan = 300f)
        compose.waitForIdle()
        val zoom = checkNotNull(controller).zoom
        // The first fingers' travel (a few touch slops) is spent recognising the pinch: what is left of 120 -> 300 px is about x1.5.
        assertTrue("committed ${zoom.committed}", zoom.committed >= 1.3f)
        val twentieths = zoom.committed * 20f
        assertEquals("not a multiple of 5 %: ${zoom.committed}", Math.round(twentieths).toFloat(), twentieths, 1e-3f)
        assertFalse(zoom.active)
        assertEquals(1f, zoom.factor, 0f)
        assertTrue("the setting was written", persisted.isNotEmpty())
        assertEquals("the last write is the size shown", zoom.committed, persisted.last(), 0f)
        assertTrue("at most one write per reflow, not per frame: $persisted", persisted.size <= 6)
    }

    @Test
    fun `one finger still scrolls the list and a click still reaches an item with the detector installed`() {
        val listener = RecordingListener()
        val listState = LazyListState()
        val clicks = mutableListOf<Int>()
        compose.setContent { GestureHarness(paragraphs, listState, listener, onClick = { clicks += it }) }

        compose.onNodeWithTag("p1").performClick()
        compose.waitForIdle()
        assertEquals(listOf(1), clicks)

        compose.onNodeWithTag("harness").performTouchInput { click(Offset(100f, 60f)) }
        compose.waitForIdle()
        assertEquals(2, clicks.size)

        compose.onNodeWithTag("harness").performTouchInput { swipeUp() }
        compose.waitForIdle()
        assertTrue("the list scrolled: ${scrolledPx(listState)}", scrolledPx(listState) > 0)
        assertEquals("no pinch was seen", 0, listener.begins)
        assertEquals(0, listener.ends)
    }

    @Test
    fun `a pinch neither scrolls the list nor flings it when the last finger lifts`() {
        val listener = RecordingListener()
        val listState = LazyListState()
        var slop = 0f
        compose.setContent {
            slop = LocalViewConfiguration.current.touchSlop
            GestureHarness(paragraphs, listState, listener)
        }
        // Vertical, and fast: left to the list, the upper finger moving up would scroll it and fling it.
        compose.onNodeWithTag("harness").performTouchInput {
            val c = center
            pinch(c + Offset(0f, -80f), c + Offset(0f, -300f), c + Offset(0f, 80f), c + Offset(0f, 300f), durationMillis = 160)
        }
        compose.waitForIdle()
        val justAfter = scrolledPx(listState)
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals("a fling went on after the last finger lifted", justAfter, scrolledPx(listState))
        assertEquals(1, listener.begins)
        // What can have moved is what the first finger did before the pinch was recognised: less than two slops.
        assertEquals(0, listState.firstVisibleItemIndex)
        assertTrue("scrolled ${listState.firstVisibleItemScrollOffset} px, slop $slop", listState.firstVisibleItemScrollOffset <= 2 * slop)
    }

    @Test
    fun `two fingers moving the same way do not zoom and the list scrolls`() {
        val listener = RecordingListener()
        val listState = LazyListState()
        compose.setContent { GestureHarness(paragraphs, listState, listener) }
        compose.onNodeWithTag("harness").performTouchInput {
            val c = center
            down(0, c + Offset(-100f, 0f))
            down(1, c + Offset(100f, 0f))
            repeat(12) {
                updatePointerBy(0, Offset(0f, -30f))
                updatePointerBy(1, Offset(0f, -30f))
                move()
            }
            up(0)
            up(1)
        }
        compose.waitForIdle()
        assertEquals(0, listener.begins)
        assertEquals(0, listener.updates)
        assertTrue("the list scrolled: ${scrolledPx(listState)}", scrolledPx(listState) > 0)
    }

    @Test
    fun `fingers that start too close together are followed until they are far enough apart`() {
        val listener = RecordingListener()
        compose.setContent { GestureHarness(paragraphs, LazyListState(), listener) }
        compose.onNodeWithTag("harness").pinchHorizontal(startSpan = 20f, endSpan = 300f, millis = 600)
        compose.waitForIdle()
        assertEquals(1, listener.begins)
        assertTrue("x${listener.ratio}", listener.ratio > 1.5f)
    }

    @Test
    fun `a second finger landing during a scroll starts a pinch that stops the scroll`() {
        val listener = RecordingListener()
        val listState = LazyListState()
        compose.setContent { GestureHarness(paragraphs, listState, listener) }
        val node = compose.onNodeWithTag("harness")

        node.performTouchInput {
            down(0, center + Offset(0f, 200f))
            repeat(8) {
                updatePointerBy(0, Offset(0f, -20f))
                move()
            }
        }
        compose.waitForIdle()
        val scrolledBefore = scrolledPx(listState)
        assertTrue("one finger scrolled the list: $scrolledBefore", scrolledBefore > 0)
        assertEquals(0, listener.begins)

        node.performTouchInput {
            down(1, center + Offset(0f, 400f))
            repeat(4) {
                updatePointerBy(0, Offset(0f, -12f))
                updatePointerBy(1, Offset(0f, 12f))
                move()
            }
        }
        compose.waitForIdle()
        assertEquals("the second finger started a pinch", 1, listener.begins)
        val scrolledAtPinch = scrolledPx(listState)

        node.performTouchInput {
            repeat(10) {
                updatePointerBy(0, Offset(0f, -12f))
                updatePointerBy(1, Offset(0f, 12f))
                move()
            }
        }
        compose.waitForIdle()
        assertEquals("the list stays still while the pinch goes on", scrolledAtPinch, scrolledPx(listState))
        assertTrue("the fingers spread: x${listener.ratio}", listener.ratio > 1.2f)

        node.performTouchInput {
            up(0)
            up(1)
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals("no fling when the fingers lift", scrolledAtPinch, scrolledPx(listState))
        assertEquals(1, listener.ends)
    }

    @Test
    fun `a gesture cancelled in the middle commits the size reached`() {
        val persisted = mutableListOf<Float>()
        var controller: ReaderZoomController? = null
        compose.setContent { ReaderHarness(paragraphs, LazyListState(), persisted = persisted, onController = { controller = it }) }
        val node = compose.onNodeWithTag("harness")
        node.performTouchInput {
            val c = center
            down(0, c + Offset(-60f, 0f))
            down(1, c + Offset(60f, 0f))
            repeat(8) { i ->
                updatePointerTo(0, c + Offset(-60f - 12f * (i + 1), 0f))
                updatePointerTo(1, c + Offset(60f + 12f * (i + 1), 0f))
                move()
            }
        }
        compose.waitForIdle()
        val zoom = checkNotNull(controller).zoom
        assertTrue("the pinch is on", zoom.active)
        assertTrue("the preview is enlarged: ${zoom.target}", zoom.target > 1.3f)

        node.performTouchInput { cancel() }
        compose.waitForIdle()
        assertFalse("the pinch is over", zoom.active)
        assertTrue("the size reached is kept: ${zoom.committed}", zoom.committed > 1.3f)
        assertEquals(1f, zoom.factor, 0f)
        assertEquals(zoom.committed, persisted.last(), 0f)
    }

    @Test
    fun `fingers that rest for a moment reflow the text while they are still down`() {
        val persisted = mutableListOf<Float>()
        var controller: ReaderZoomController? = null
        compose.setContent { ReaderHarness(paragraphs, LazyListState(), persisted = persisted, onController = { controller = it }) }
        val node = compose.onNodeWithTag("harness")
        node.performTouchInput {
            val c = center
            down(0, c + Offset(-60f, 0f))
            down(1, c + Offset(60f, 0f))
            // 120 px apart, then 10 px more each step: recognised after a few steps, then x1.4 of preview.
            repeat(11) { i ->
                updatePointerTo(0, c + Offset(-60f - 10f * (i + 1), 0f))
                updatePointerTo(1, c + Offset(60f + 10f * (i + 1), 0f))
                move()
            }
        }
        // The fingers rest. The rest is timed by the detector's coroutine, whose clock under Robolectric is the real one or the
        // test's: let both go by.
        Thread.sleep(400)
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        val zoom = checkNotNull(controller).zoom
        assertTrue("the fingers are still down", zoom.active)
        assertTrue("the text was laid out at the size reached: ${zoom.committed}", zoom.committed > 1f)
        assertTrue("and the setting written once: $persisted", persisted.size == 1)

        node.performTouchInput {
            up(0)
            up(1)
        }
        compose.waitForIdle()
        assertFalse(zoom.active)
    }

    @Test
    fun `with the detector disabled a pinch changes nothing`() {
        var controller: ReaderZoomController? = null
        compose.setContent { ReaderHarness(paragraphs, LazyListState(), pinchEnabled = false, onController = { controller = it }) }
        compose.onNodeWithTag("harness").pinchHorizontal(120f, 300f)
        compose.waitForIdle()
        assertEquals(1f, checkNotNull(controller).zoom.committed, 0f)
    }

    /** Two fingers that spread by 340 px, ready to rest or to tremble; returns nothing, the fingers stay down. */
    private fun androidx.compose.ui.test.TouchInjectionScope.spreadAndHold() {
        val c = center
        down(0, c + Offset(-60f, 0f))
        down(1, c + Offset(60f, 0f))
        repeat(11) { i ->
            updatePointerTo(0, c + Offset(-60f - 10f * (i + 1), 0f))
            updatePointerTo(1, c + Offset(60f + 10f * (i + 1), 0f))
            move()
        }
    }

    @Test
    fun `fingers at rest that tremble a pixel or two still count as a pause`() {
        val listener = RecordingListener()
        compose.setContent { GestureHarness(paragraphs, LazyListState(), listener) }
        compose.onNodeWithTag("harness").performTouchInput {
            spreadAndHold()
            val c = center
            // A fingertip is never quite still: a pixel to and fro, every 40 ms, for 440 ms.
            repeat(11) { i ->
                val d = if (i % 2 == 0) 1.5f else -1.5f
                updatePointerTo(0, c + Offset(-170f - d, 0f))
                updatePointerTo(1, c + Offset(170f + d, 0f))
                move(40)
            }
        }
        compose.waitForIdle()
        val pausesWhileDown = listener.pauses
        compose.onNodeWithTag("harness").performTouchInput {
            up(0)
            up(1)
        }
        compose.waitForIdle()
        assertEquals(1, listener.begins)
        assertEquals("the rest was noticed once, not at every tremor", 1, pausesWhileDown)
        assertEquals(1, listener.ends)
    }

    @Test
    fun `fingers that keep moving are never taken for a rest`() {
        val listener = RecordingListener()
        compose.setContent { GestureHarness(paragraphs, LazyListState(), listener) }
        compose.onNodeWithTag("harness").performTouchInput {
            spreadAndHold()
            val c = center
            // 12 px more every 60 ms for 600 ms: slow, but a real movement.
            repeat(10) { i ->
                updatePointerTo(0, c + Offset(-170f - 12f * (i + 1), 0f))
                updatePointerTo(1, c + Offset(170f + 12f * (i + 1), 0f))
                move(60)
            }
            up(0)
            up(1)
        }
        compose.waitForIdle()
        assertEquals(1, listener.begins)
        assertEquals("a slow pinch is not a rest", 0, listener.pauses)
        assertEquals(1, listener.ends)
    }

    @Test
    fun `a third finger is ignored and the pinch goes on with the first two`() {
        val listener = RecordingListener()
        compose.setContent { GestureHarness(paragraphs, LazyListState(), listener) }
        val node = compose.onNodeWithTag("harness")
        node.performTouchInput { spreadAndHold() }
        compose.waitForIdle()
        val ratioBefore = listener.ratio
        assertEquals(1, listener.begins)
        node.performTouchInput {
            down(2, center + Offset(0f, 300f))
            repeat(5) {
                updatePointerBy(2, Offset(0f, 30f))
                move()
            }
            up(2)
        }
        compose.waitForIdle()
        assertEquals("the third finger moved nothing", ratioBefore, listener.ratio, 1e-4f)
        assertEquals("and did not end the pinch", 0, listener.ends)
        node.performTouchInput {
            up(0)
            up(1)
        }
        compose.waitForIdle()
        assertEquals(1, listener.begins)
        assertEquals(1, listener.ends)
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun `a mouse dragged over the text is not a pinch`() {
        val listener = RecordingListener()
        compose.setContent { GestureHarness(paragraphs, LazyListState(), listener) }
        compose.onNodeWithTag("harness").performMouseInput {
            moveTo(center)
            press()
            moveBy(Offset(120f, 0f))
            moveBy(Offset(120f, 0f))
            release()
        }
        compose.waitForIdle()
        assertEquals(0, listener.begins)
        assertEquals(0, listener.ends)
    }
}
