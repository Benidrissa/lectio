package io.github.benidrissa.lectio.ui.zoom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerZoomTest {
    // A 4000 x 3000 picture in a 1080 x 2200 view (a portrait phone): the width limits it.
    private val viewW = 1080f
    private val viewH = 2200f

    @Test
    fun `fit scale is limited by the width of a landscape picture on a portrait view`() {
        assertEquals(0.27f, ViewerZoom.fitScale(viewW, viewH, 4000f, 3000f), 1e-4f)
    }

    @Test
    fun `fill zoom is the zoom at which the picture covers the view`() {
        // The picture is 1080 x 810 at the whole-picture zoom: 2200 / 810 to cover the height.
        assertEquals(2200f / 810f, ViewerZoom.fillZoom(viewW, viewH, 4000f, 3000f), 1e-3f)
        // A picture of the view's own shape is already filling it.
        assertEquals(1f, ViewerZoom.fillZoom(viewW, viewH, 540f, 1100f), 1e-4f)
    }

    @Test
    fun `max useful zoom is twice one bitmap pixel per screen pixel, between 3 and 8`() {
        assertEquals(2f / (1080f / 3000f), ViewerZoom.maxUsefulZoom(3000f, 2250f, viewW, viewH), 0.01f)
        assertEquals(ViewerZoom.MAX_ZOOM_FLOOR, ViewerZoom.maxUsefulZoom(400f, 300f, viewW, viewH), 0f)
        assertEquals(ViewerZoom.MAX_ZOOM_LIMIT, ViewerZoom.maxUsefulZoom(9000f, 6000f, viewW, viewH), 0f)
        assertTrue(ViewerZoom.maxUsefulZoom(400f, 300f, viewW, viewH) >= 3f)
    }

    @Test
    fun `a double tap goes back to the whole picture when enlarged and in to the fill zoom otherwise`() {
        val fill = ViewerZoom.fillZoom(viewW, viewH, 4000f, 3000f)
        assertEquals(1f, ViewerZoom.doubleTapTarget(2.5f, fill, 6f), 0f)
        assertEquals(1f, ViewerZoom.doubleTapTarget(1.2f, fill, 6f), 0f)
        assertEquals(minOf(6f, maxOf(2.5f, fill)), ViewerZoom.doubleTapTarget(1f, fill, 6f), 1e-4f)
        // A picture that is already as large as the view still gets a visible step in.
        assertEquals(2.5f, ViewerZoom.doubleTapTarget(1f, 1f, 6f), 0f)
        // And never more than the maximum.
        assertEquals(3f, ViewerZoom.doubleTapTarget(1f, 5f, 3f), 0f)
    }

    @Test
    fun `the buttons step by half again and stop at the whole picture and at the maximum`() {
        assertEquals(1.5f, ViewerZoom.stepIn(1f, 6f), 1e-4f)
        assertEquals(2.25f, ViewerZoom.stepIn(1.5f, 6f), 1e-4f)
        assertEquals(6f, ViewerZoom.stepIn(5f, 6f), 0f)
        assertEquals(1.5f, ViewerZoom.stepOut(2.25f), 1e-4f)
        assertEquals(1f, ViewerZoom.stepOut(1.5f), 0f)
        assertEquals(1f, ViewerZoom.stepOut(1f), 0f)
        assertEquals(1f, ViewerZoom.stepOut(1.2f), 0f)
    }

    @Test
    fun `the buttons reach the maximum from the whole picture and come back`() {
        var z = 1f
        var presses = 0
        while (z < 6f && presses < 20) {
            z = ViewerZoom.stepIn(z, 6f)
            presses++
        }
        assertEquals(6f, z, 0f)
        presses = 0
        while (z > 1f && presses < 20) {
            z = ViewerZoom.stepOut(z)
            presses++
        }
        assertEquals(1f, z, 0f)
    }

    @Test
    fun `percent is relative to the whole picture`() {
        assertEquals(100, ViewerZoom.percent(1f))
        assertEquals(250, ViewerZoom.percent(2.5f))
    }

    @Test
    fun `a view or a picture with no size yet gives a number all the same`() {
        assertEquals(1f, ViewerZoom.fillZoom(0f, 0f, 800f, 600f), 0f)
        assertEquals(1f, ViewerZoom.fillZoom(360f, 700f, 0f, 0f), 0f)
        assertEquals(ViewerZoom.MAX_ZOOM_FLOOR, ViewerZoom.maxUsefulZoom(800f, 600f, 0f, 0f), 0f)
        assertEquals(ViewerZoom.MAX_ZOOM_FLOOR, ViewerZoom.maxUsefulZoom(0f, 0f, 360f, 700f), 0f)
    }
}
