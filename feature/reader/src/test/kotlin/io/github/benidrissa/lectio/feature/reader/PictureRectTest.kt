package io.github.benidrissa.lectio.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Where a picture really is in the box that holds it: the button of the viewer sits over that corner, not over the empty band. */
class PictureRectTest {
    @Test
    fun aWidePictureInAColumnTallerThanItIsCentredVertically() {
        val rect = pictureRect(boxWidth = 600f, boxHeight = 400f, bitmapWidth = 600f, bitmapHeight = 300f)!!
        assertEquals(0f, rect.left, 0.001f)
        assertEquals(600f, rect.right, 0.001f)
        assertEquals(50f, rect.top, 0.001f)
        assertEquals(350f, rect.bottom, 0.001f)
    }

    @Test
    fun aTallPictureCappedInHeightIsCentredHorizontally() {
        val rect = pictureRect(boxWidth = 1000f, boxHeight = 500f, bitmapWidth = 300f, bitmapHeight = 1000f)!!
        assertEquals(150f, rect.width, 0.001f)
        assertEquals(500f, rect.height, 0.001f)
        assertEquals(425f, rect.left, 0.001f)
        assertEquals(0f, rect.top, 0.001f)
    }

    @Test
    fun aBoxThatIsNotMeasuredYetHasNoPicture() {
        assertNull(pictureRect(0f, 0f, 600f, 300f))
        assertNull(pictureRect(600f, 300f, 0f, 0f))
    }
}
