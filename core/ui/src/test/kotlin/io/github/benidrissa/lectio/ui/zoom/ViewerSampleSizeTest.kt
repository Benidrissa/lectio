package io.github.benidrissa.lectio.ui.zoom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerSampleSizeTest {
    private fun decoded(size: Int, sample: Int): Long = (size + sample - 1L) / sample

    @Test
    fun `a small picture is read whole`() {
        assertEquals(1, viewerSampleSize(600, 400, 1080))
        assertEquals(1, viewerSampleSize(2000, 1500, 1080))
    }

    @Test
    fun `a picture is kept at least two viewports wide when the limits allow it`() {
        // 6000 / 2 = 3000 >= 2160 but 6000 / 4 = 1500 < 2160: reduce once.
        assertEquals(2, viewerSampleSize(6000, 4000, 1080))
        // 4000 x 3000 is exactly 12 million pixels, with a side under 4096: read whole.
        assertEquals(1, viewerSampleSize(4000, 3000, 1080))
    }

    @Test
    fun `never more than twelve million pixels`() {
        for ((w, h) in listOf(4000 to 3200, 5000 to 5000, 8000 to 6000, 12000 to 9000, 3000 to 4000)) {
            val s = viewerSampleSize(w, h, 1080)
            assertTrue("$w x $h at sample $s", decoded(w, s) * decoded(h, s) <= PictureLimits.MAX_PIXELS)
        }
    }

    @Test
    fun `never a side longer than 4096`() {
        // A tall narrow picture: few pixels, a very long side.
        val s = viewerSampleSize(1000, 8000, 1080)
        assertEquals(2, s)
        assertTrue(decoded(8000, s) <= PictureLimits.MAX_SIDE)
        val t = viewerSampleSize(100, 40_000, 1080)
        assertTrue(decoded(40_000, t) <= PictureLimits.MAX_SIDE)
        assertEquals(16, t)
    }

    @Test
    fun `the result is a power of two`() {
        for ((w, h) in listOf(1 to 1, 5000 to 3333, 7001 to 4999, 20000 to 100, 123 to 45678)) {
            val s = viewerSampleSize(w, h, 720)
            assertTrue("$w x $h gave $s", s >= 1 && (s and (s - 1)) == 0)
        }
    }

    @Test
    fun `a wider view keeps more detail, a narrower view reduces more`() {
        assertTrue(viewerSampleSize(9000, 2000, 400) >= viewerSampleSize(9000, 2000, 1600))
    }

    @Test
    fun `degenerate sizes read whole`() {
        assertEquals(1, viewerSampleSize(0, 100, 1080))
        assertEquals(1, viewerSampleSize(100, -5, 1080))
        assertEquals(1, viewerSampleSize(600, 400, 0))
    }

    @Test
    fun `the limits can be changed`() {
        // A very wide view asks for no reduction, so that only the limits are seen.
        assertEquals(4, viewerSampleSize(4000, 3000, 10_000, maxPixels = 1_000_000, maxSide = 4096))
        assertEquals(2, viewerSampleSize(4000, 1000, 10_000, maxPixels = 12_000_000, maxSide = 2048))
    }

    @Test
    fun `an impossible request still ends`() {
        val s = viewerSampleSize(Int.MAX_VALUE, Int.MAX_VALUE, 1080)
        assertTrue(s > 1)
    }
}
