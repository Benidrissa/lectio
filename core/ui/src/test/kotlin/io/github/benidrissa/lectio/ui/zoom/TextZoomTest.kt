package io.github.benidrissa.lectio.ui.zoom

import io.github.benidrissa.lectio.model.ReaderSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextZoomTest {
    @Test
    fun `the limits are those of the contract`() {
        assertEquals(ReaderSettings.MIN_FONT_SCALE, TextZoom.MIN, 0f)
        assertEquals(ReaderSettings.MAX_FONT_SCALE, TextZoom.MAX, 0f)
        assertEquals(0.8f, TextZoom.MIN, 0f)
        assertEquals(4f, TextZoom.MAX, 0f)
    }

    @Test
    fun `the stops span the limits, rise and contain the normal size`() {
        assertEquals(13, TextZoom.STOPS.size)
        assertEquals(TextZoom.MIN, TextZoom.STOPS.first(), 0f)
        assertEquals(TextZoom.MAX, TextZoom.STOPS.last(), 0f)
        assertEquals(TextZoom.STOPS.sorted(), TextZoom.STOPS)
        assertEquals(TextZoom.STOPS.size, TextZoom.STOPS.toSet().size)
        assertTrue(TextZoom.DEFAULT in TextZoom.STOPS)
    }

    @Test
    fun `clamp keeps values in range and turns garbage into the normal size`() {
        assertEquals(0.8f, TextZoom.clamp(0.1f), 0f)
        assertEquals(4f, TextZoom.clamp(9f), 0f)
        assertEquals(1.37f, TextZoom.clamp(1.37f), 0f)
        assertEquals(1f, TextZoom.clamp(Float.NaN), 0f)
        assertEquals(1f, TextZoom.clamp(Float.POSITIVE_INFINITY), 0f)
        assertEquals(1f, TextZoom.clamp(Float.NEGATIVE_INFINITY), 0f)
    }

    @Test
    fun `settle snaps to the normal size within 4 percent`() {
        assertEquals(1f, TextZoom.settle(1.03f), 0f)
        assertEquals(1f, TextZoom.settle(0.97f), 0f)
        assertEquals(1f, TextZoom.settle(1f), 0f)
        assertEquals(1.05f, TextZoom.settle(1.045f), 1e-6f)
        assertEquals(0.95f, TextZoom.settle(0.955f), 1e-6f)
    }

    @Test
    fun `settle rounds to five percent and clamps`() {
        assertEquals(1.35f, TextZoom.settle(1.372f), 1e-6f)
        assertEquals(1.4f, TextZoom.settle(1.38f), 1e-6f)
        assertEquals(4f, TextZoom.settle(9f), 0f)
        assertEquals(0.8f, TextZoom.settle(0.1f), 0f)
        assertEquals(1f, TextZoom.settle(Float.NaN), 0f)
    }

    @Test
    fun `whatever the input settle returns a multiple of five percent inside the limits`() {
        var v = 0.5f
        while (v < 6f) {
            val s = TextZoom.settle(v)
            assertTrue("settle($v) = $s", s in TextZoom.MIN..TextZoom.MAX)
            val steps = s * 20f
            assertEquals("settle($v) = $s is not a multiple of 0.05", Math.round(steps).toFloat(), steps, 1e-3f)
            v += 0.0137f
        }
    }

    @Test
    fun `steps go through the stops`() {
        assertEquals(1.1f, TextZoom.stepUp(1f), 0f)
        assertEquals(0.9f, TextZoom.stepDown(1f), 0f)
        assertEquals(4f, TextZoom.stepUp(4f), 0f)
        assertEquals(0.8f, TextZoom.stepDown(0.8f), 0f)
        assertEquals(4f, TextZoom.stepUp(3.5f), 0f)
        assertEquals(3.5f, TextZoom.stepDown(4f), 0f)
    }

    @Test
    fun `a value between stops steps to the next stop in its direction`() {
        assertEquals(1.5f, TextZoom.stepUp(1.4f), 0f)
        assertEquals(1.35f, TextZoom.stepDown(1.4f), 0f)
        assertEquals(1.1f, TextZoom.stepUp(1.05f), 0f)
        assertEquals(1f, TextZoom.stepDown(1.05f), 0f)
    }

    @Test
    fun `the buttons walk the whole range stop by stop and come back`() {
        var v = TextZoom.MIN
        val up = mutableListOf(v)
        repeat(20) {
            v = TextZoom.stepUp(v)
            if (up.last() != v) up += v
        }
        assertEquals(TextZoom.STOPS, up)
        val down = mutableListOf(v)
        repeat(20) {
            v = TextZoom.stepDown(v)
            if (down.last() != v) down += v
        }
        assertEquals(TextZoom.STOPS.reversed(), down)
    }

    @Test
    fun `nearestStop finds the thumb position`() {
        assertEquals(2, TextZoom.nearestStop(1f))
        assertEquals(0, TextZoom.nearestStop(0.8f))
        assertEquals(12, TextZoom.nearestStop(4f))
        assertEquals(5, TextZoom.nearestStop(1.37f))
        assertEquals(6, TextZoom.nearestStop(1.45f))
    }

    @Test
    fun `percent is the whole percentage`() {
        assertEquals(135, TextZoom.percent(1.35f))
        assertEquals(80, TextZoom.percent(0.1f))
        assertEquals(400, TextZoom.percent(9f))
        assertEquals(100, TextZoom.percent(Float.NaN))
    }

    @Test
    fun `heading factor shrinks with the zoom and keeps its full size below 100 percent`() {
        assertEquals(1.55f, TextZoom.headingFactor(1.55f, 1f), 1e-4f)
        assertEquals(1.1375f, TextZoom.headingFactor(1.55f, 4f), 1e-3f)
        assertEquals(1.275f, TextZoom.headingFactor(1.55f, 2f), 1e-3f)
        assertEquals(1.55f, TextZoom.headingFactor(1.55f, 0.8f), 1e-4f)
        assertTrue(TextZoom.headingFactor(1.55f, 3f) < TextZoom.headingFactor(1.55f, 2f))
    }

    @Test
    fun `a picture keeps its natural size times the zoom, up to the column`() {
        assertEquals(100f, TextZoom.pictureWidthDp(100, 328f, 1f), 1e-3f)
        assertEquals(200f, TextZoom.pictureWidthDp(100, 328f, 2f), 1e-3f)
        assertEquals(328f, TextZoom.pictureWidthDp(100, 328f, 4f), 1e-3f)
        assertEquals(220f, TextZoom.pictureWidthDp(220, 328f, 1f), 1e-3f)
        assertEquals(297f, TextZoom.pictureWidthDp(220, 328f, 1.35f), 1e-3f)
        assertEquals(328f, TextZoom.pictureWidthDp(1200, 328f, 0.8f), 1e-3f)
        assertEquals(328f, TextZoom.pictureWidthDp(0, 328f, 2f), 1e-3f)
    }

    @Test
    fun `a picture grows continuously with the zoom`() {
        var last = 0f
        for (stop in TextZoom.STOPS) {
            val width = TextZoom.pictureWidthDp(150, 360f, stop)
            assertTrue("$stop: $width after $last", width >= last)
            last = width
        }
    }

    @Test
    fun `justification is refused when the lines are short and never changes the request`() {
        assertTrue(TextZoom.justifyAllowed(true, TextZoom.charsPerLine(328f, 17f)))
        assertFalse(TextZoom.justifyAllowed(true, TextZoom.charsPerLine(328f, 34f)))
        assertFalse(TextZoom.justifyAllowed(false, 80f))
    }

    @Test
    fun `characters per line follow the column and the body size`() {
        assertEquals(38.6f, TextZoom.charsPerLine(328f, 17f), 0.1f)
        assertEquals(19.3f, TextZoom.charsPerLine(328f, 34f), 0.1f)
        assertEquals(0f, TextZoom.charsPerLine(328f, 0f), 0f)
    }

    @Test
    fun `hyphenation follows justification and narrow columns`() {
        assertTrue(TextZoom.hyphenate(justified = true, charsPerLine = 50f))
        assertTrue(TextZoom.hyphenate(justified = false, charsPerLine = 12f))
        assertFalse(TextZoom.hyphenate(justified = false, charsPerLine = 45f))
    }

    @Test
    fun `the column is at most thirty-four ems`() {
        assertEquals(578f, TextZoom.maxColumnDp(17f), 1e-3f)
        assertEquals(34f * 68f, TextZoom.maxColumnDp(68f), 1e-3f)
        // Roughly 68 characters at the average letter width.
        assertEquals(68f, TextZoom.charsPerLine(TextZoom.maxColumnDp(17f), 17f), 0.01f)
    }

    @Test
    fun `list indent never exceeds a third of the column`() {
        assertTrue(TextZoom.listIndentDp(6, 68f, 328f) <= 328f / 3f + 0.01f)
        assertEquals(0f, TextZoom.listIndentDp(0, 17f, 328f), 0f)
        assertEquals(0f, TextZoom.listIndentDp(-3, 17f, 328f), 0f)
        // 17 dp of body is below the 20 dp floor of one indent step.
        assertEquals(40f, TextZoom.listIndentDp(2, 17f, 328f), 0.01f)
        assertEquals(64f, TextZoom.listIndentDp(2, 40f, 600f), 0.01f)
    }

    @Test
    fun `the indent step and the bullet cell are kept between their bounds`() {
        assertEquals(20f, TextZoom.listIndentStepDp(13.6f), 0f)
        assertEquals(32f, TextZoom.listIndentStepDp(68f), 0f)
        assertEquals(20f, TextZoom.bulletCellDp(17f), 0f)
        assertEquals(40f, TextZoom.bulletCellDp(68f), 0f)
        assertEquals(30f, TextZoom.bulletCellDp(50f), 1e-4f)
    }

    @Test
    fun `a zoom that is not a number never turns a measure into one`() {
        assertEquals(1f + 0.55f, TextZoom.headingFactor(1.55f, Float.NaN), 1e-6f)
        assertEquals(1f + 0.55f, TextZoom.headingFactor(1.55f, Float.POSITIVE_INFINITY), 1e-6f)
        assertEquals(100f, TextZoom.pictureWidthDp(100, 300f, Float.NaN), 0f)
        assertEquals(100f, TextZoom.pictureWidthDp(100, 300f, Float.POSITIVE_INFINITY), 0f)
    }

    @Test
    fun `the gutter of the marks narrows from 150 percent`() {
        assertEquals(48f, TextZoom.gutterDp(0.8f), 0f)
        assertEquals(48f, TextZoom.gutterDp(1.35f), 0f)
        assertEquals(28f, TextZoom.gutterDp(1.5f), 0f)
        assertEquals(28f, TextZoom.gutterDp(4f), 0f)
        assertEquals(48f, TextZoom.gutterDp(Float.NaN), 0f)
    }

    @Test
    fun `table cells grow with the text above 100 percent and never shrink below their size at 100 percent`() {
        assertEquals(64f, TextZoom.tableCellMinDp(0.8f), 0f)
        assertEquals(260f, TextZoom.tableCellMaxDp(1f), 0f)
        assertEquals(128f, TextZoom.tableCellMinDp(2f), 0f)
        assertEquals(1040f, TextZoom.tableCellMaxDp(4f), 0f)
        assertEquals(260f, TextZoom.tableCellMaxDp(Float.NaN), 0f)
    }

    @Test
    fun `a picture of the flow is at most 560 dp high or 70 percent of the screen`() {
        assertEquals(560f, TextZoom.pictureMaxHeightDp(740f), 0f)
        assertEquals(0.7f * 1000f, TextZoom.pictureMaxHeightDp(1000f), 1e-3f)
        assertEquals(560f, TextZoom.pictureMaxHeightDp(Float.NaN), 0f)
    }
}
