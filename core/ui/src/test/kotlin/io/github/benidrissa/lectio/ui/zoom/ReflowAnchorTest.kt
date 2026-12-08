package io.github.benidrissa.lectio.ui.zoom

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * The anchor: the passage under the fingers is still under them after the text has been laid out again at another size.
 * The harness imitates the reader (content padding for the bars, blocks registered with the controller, a style from the committed size).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ReflowAnchorTest {
    @get:Rule val compose = createComposeRule()

    private val paragraphs = harnessParagraphs(300)
    private val density = 2f // xhdpi

    /** The off-screen layout puts the passage on the row to within a pixel; the correction after the real layout leaves 1.5 px. */
    private val anchorTolerancePx = 3f

    private class Probe(val paragraph: Int, val offset: Int)

    /** The character under [point] (root pixels), found with the layouts of the blocks on screen: independent of the controller. */
    private fun probeAt(controller: ReaderZoomController, listState: LazyListState, point: Offset): Probe {
        for (item in listState.layoutInfo.visibleItemsInfo) {
            val layout = controller.registry.layoutOf(item.index) ?: continue
            val coords = controller.registry.coordsOf(item.index) ?: continue
            val local = point - coords.positionInRoot()
            if (local.y >= 0f && local.y < layout.size.height) return Probe(item.index, layout.getOffsetForPosition(local))
        }
        error("no text under $point")
    }

    /** Where that character is now: the middle of its box, in root pixels. */
    private fun whereIs(controller: ReaderZoomController, probe: Probe): Offset {
        val layout = checkNotNull(controller.registry.layoutOf(probe.paragraph)) { "block ${probe.paragraph} is not on screen" }
        val coords = checkNotNull(controller.registry.coordsOf(probe.paragraph))
        return coords.positionInRoot() + layout.getBoundingBox(probe.offset).center
    }

    private class Setup(val listState: LazyListState, val controller: () -> ReaderZoomController)

    private fun open(
        initialScale: Float,
        blocks: List<String> = paragraphs,
        startAt: Int = 40,
        startOffset: Int = 30,
        columnCap: Boolean = false,
        resolverSkew: Float = 1f,
        pictureEvery: Int = 0,
        areaUnderText: Boolean = false,
        settle: Boolean = true,
    ): Setup {
        val listState = LazyListState()
        var controller: ReaderZoomController? = null
        compose.setContent {
            ReaderHarness(
                blocks,
                listState,
                initialScale = initialScale,
                columnCap = columnCap,
                resolverSkew = resolverSkew,
                pictureEvery = pictureEvery,
                areaUnderText = areaUnderText,
                onController = { controller = it },
            )
        }
        compose.waitForIdle()
        compose.runOnIdle {
            checkNotNull(controller).settleEnabled = settle
            listState.requestScrollToItem(startAt, startOffset)
        }
        compose.waitForIdle()
        return Setup(listState) { checkNotNull(controller) }
    }

    /** From 100 % to 200 % with the buttons' rule (the middle of the list stays put): how far the probe ends from the middle, in px. */
    private fun errorAfterDoubling(setup: Setup): Float {
        val controller = setup.controller()
        val middle = Offset(360f, 740f)
        val probe = compose.runOnIdle { probeAt(controller, setup.listState, middle) }
        compose.runOnUiThread { controller.setScale(2f) }
        settled()
        // A passage that has left the screen altogether is as far from the row as can be.
        val after = compose.runOnIdle { runCatching { whereIs(controller, probe) }.getOrNull() }
        return if (after == null) 10_000f else abs(after.y - middle.y)
    }

    /** The correction after a reflow looks at a few frames: let them go by. */
    private fun settled() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(800)
        compose.waitForIdle()
    }

    private fun lineHeightPx(zoom: Float): Float = HARNESS_BASE_SP * zoom * 1.5f * density

    /**
     * Pinches around (360, [centreY]) from [startSpan] to [endSpan] px between the fingers (side by side, or one above the other when
     * [vertical]) and returns how far the passage ended from the fingers' row, and the size reached.
     */
    private fun pinchAndMeasure(
        setup: Setup,
        centreY: Float,
        startSpan: Float,
        endSpan: Float,
        vertical: Boolean = false,
        centreX: Float = 360f,
    ): Pair<Float, Float> {
        val controller = setup.controller()
        val centre = Offset(centreX, centreY)
        val probe = compose.runOnIdle { probeAt(controller, setup.listState, centre) }
        val half = if (vertical) Offset(0f, 1f) else Offset(1f, 0f)
        compose.onNodeWithTag("harness").performTouchInput {
            pinch(centre - half * (startSpan / 2f), centre - half * (endSpan / 2f), centre + half * (startSpan / 2f), centre + half * (endSpan / 2f), durationMillis = 400)
        }
        compose.waitForIdle()
        settled()
        val after = compose.runOnIdle { whereIs(controller, probe) }
        val error = abs(after.y - centre.y)
        return error to controller.zoom.committed
    }

    @Test
    fun `the passage under the fingers stays under them from 100 percent to 200 percent`() {
        val setup = open(1f)
        val (error, committed) = pinchAndMeasure(setup, centreY = 520f, startSpan = 100f, endSpan = 420f)
        assertTrue("the size reached is $committed", committed >= 1.8f)
        assertTrue("the passage is ${error} px from the fingers", error <= anchorTolerancePx)
    }

    @Test
    fun `the passage under the fingers stays under them from 100 percent to 400 percent`() {
        val setup = open(1f)
        // Fingers one above the other, 130 px apart to 1300 px apart: the first stretch is spent recognising the pinch.
        val (error, committed) = pinchAndMeasure(setup, centreY = 740f, startSpan = 130f, endSpan = 1300f, vertical = true)
        assertTrue("the size reached is $committed", committed >= 3.5f)
        assertTrue("the passage is ${error} px from the fingers", error <= anchorTolerancePx)
    }

    @Test
    fun `the passage under the fingers stays under them when the fingers come together`() {
        val setup = open(2f)
        val (error, committed) = pinchAndMeasure(setup, centreY = 700f, startSpan = 560f, endSpan = 160f)
        assertTrue("the size reached is $committed", committed <= 1.2f)
        assertTrue("the passage is ${error} px from the fingers", error <= anchorTolerancePx)
    }

    @Test
    fun `the buttons keep the middle of the list where it is`() {
        val setup = open(1f)
        val controller = setup.controller()
        val middle = Offset(360f, 740f)
        val probe = compose.runOnIdle { probeAt(controller, setup.listState, middle) }
        compose.runOnUiThread { controller.setScale(2f) }
        settled()
        val first = compose.runOnIdle { whereIs(controller, probe) }
        assertEquals(2f, controller.zoom.committed, 0f)
        assertTrue("after 100 % to 200 %: ${first.y - middle.y} px", abs(first.y - middle.y) <= anchorTolerancePx)

        compose.runOnUiThread { controller.setScale(4f) }
        settled()
        val second = compose.runOnIdle { whereIs(controller, probe) }
        assertTrue("after 200 % to 400 %: ${second.y - middle.y} px", abs(second.y - middle.y) <= anchorTolerancePx)

        compose.runOnUiThread { controller.reset() }
        settled()
        val back = compose.runOnIdle { whereIs(controller, probe) }
        assertEquals(1f, controller.zoom.committed, 0f)
        assertTrue("after the way back: ${back.y - middle.y} px", abs(back.y - middle.y) <= anchorTolerancePx)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h740dp-xhdpi")
    fun `on a wide screen the column widens with the zoom and the passage still stays under the fingers`() {
        val setup = open(1f, columnCap = true)
        // 34 em of 17 sp is 578 dp on an 800 dp screen at 100 %: narrower than the screen, so the lines are not the same width at 200 %.
        val (error, committed) = pinchAndMeasure(setup, centreY = 600f, startSpan = 130f, endSpan = 700f, centreX = 800f)
        assertTrue("the size reached is $committed", committed >= 1.8f)
        assertTrue("the passage is $error px from the fingers", error <= anchorTolerancePx)
    }

    @Test
    fun `a document of fifty thousand blocks zooms from block 40000 as a short one does`() {
        val blocks = harnessParagraphs(50_000)
        val setup = open(1f, blocks = blocks, startAt = 40_000, startOffset = 20)
        val controller = setup.controller()
        assertTrue("only the blocks on screen are registered: ${controller.registry.size}", controller.registry.size < 30)
        val (error, committed) = pinchAndMeasure(setup, centreY = 600f, startSpan = 100f, endSpan = 420f)
        assertTrue("the size reached is $committed", committed >= 1.8f)
        assertTrue("the passage is $error px from the fingers", error <= anchorTolerancePx)
        assertTrue("the list is still around block 40000: ${setup.listState.firstVisibleItemIndex}", abs(setup.listState.firstVisibleItemIndex - 40_000) < 40)
        assertTrue("the registry is still small: ${controller.registry.size}", controller.registry.size < 30)
    }

    @Test
    fun `the plan alone, before any correction, puts the passage on the row with the theme's own text style underneath`() {
        // Material's body style carries a letter spacing that a style resolver does not mention: the plan must measure with it.
        val setup = open(1f, settle = false)
        val error = errorAfterDoubling(setup)
        assertTrue("the plan alone left the passage $error px from the row", error <= 6f)
    }

    @Test
    fun `a style resolver that is wrong is corrected after the real layout`() {
        val corrected = errorAfterDoubling(open(1f, resolverSkew = 1.15f))
        assertTrue("with the correction the passage is $corrected px from the row", corrected <= anchorTolerancePx)
    }

    @Test
    fun `without the correction a wrong resolver does show, so the test above proves something`() {
        val uncorrected = errorAfterDoubling(open(1f, resolverSkew = 1.15f, settle = false))
        assertTrue("without the correction the passage is only $uncorrected px from the row", uncorrected > 6f)
    }

    @Test
    fun `a paragraph too long to be planned is corrected after the real layout`() {
        val longText = "Une très longue phrase qui se répète pour que ce bloc dépasse de loin quatre mille caractères. ".repeat(48)
        assertTrue(longText.length > 4_000)
        val blocks = paragraphs.mapIndexed { i, text -> if (i in 38..44) "§$i. $longText" else text }
        val corrected = errorAfterDoubling(open(1f, blocks = blocks, startAt = 40, startOffset = 30))
        assertTrue("the passage is $corrected px from the row", corrected <= anchorTolerancePx)
    }

    @Test
    fun `a block that is not text keeps the fraction of its height under the fingers`() {
        val setup = open(1f, pictureEvery = 1)
        val controller = setup.controller()
        val middle = 740f
        assertEquals("nothing is registered for a block that holds no text", 0, controller.registry.size)
        val info = setup.listState.layoutInfo
        val pad = info.beforeContentPadding
        val hit = info.visibleItemsInfo.first { middle >= it.offset + pad && middle < it.offset + pad + it.size }
        val fraction = (middle - (hit.offset + pad)) / hit.size
        compose.runOnUiThread { controller.setScale(2f) }
        settled()
        val after = setup.listState.layoutInfo
        val item = after.visibleItemsInfo.first { it.index == hit.index }
        val where = item.offset + after.beforeContentPadding + fraction * item.size
        assertTrue("the block grew with the zoom: ${hit.size} -> ${item.size}", item.size > hit.size * 1.8f)
        assertTrue("the picture is ${where - middle} px from the row", abs(where - middle) <= anchorTolerancePx)
    }

    @Test
    fun `a finger on something under the registered text keeps its place in the block, not the text's last line`() {
        // The translation under the original in the reader: part of the same item, but not registered.
        val setup = open(1f, areaUnderText = true, startAt = 40, startOffset = 30)
        val controller = setup.controller()
        val fingers = compose.runOnIdle { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("under40")).fetchSemanticsNodes().firstOrNull() }
        val box = checkNotNull(fingers) { "the area under block 40 is not on screen" }.boundsInRoot
        val row = box.center.y
        val half = Offset(1f, 0f)
        compose.onNodeWithTag("harness").performTouchInput {
            pinch(
                Offset(360f, row) - half * 80f, Offset(360f, row) - half * 220f,
                Offset(360f, row) + half * 80f, Offset(360f, row) + half * 220f,
                durationMillis = 400,
            )
        }
        compose.waitForIdle()
        settled()
        assertTrue("the text grew", controller.zoom.committed > 1.5f)
        val after = compose.onAllNodes(androidx.compose.ui.test.hasTestTag("under40")).fetchSemanticsNodes().firstOrNull()
        val bounds = checkNotNull(after) { "the area left the screen" }.boundsInRoot
        assertTrue("the area is still under the fingers' row $row: ${bounds.top}..${bounds.bottom}", bounds.top <= row && bounds.bottom >= row)
    }
}
