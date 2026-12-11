package io.github.benidrissa.lectio.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Telling a blank page from a printed one, on pages drawn by hand: 600 by 776 pixels, the size of a cover. */
class PageInkTest {
    private val width = 600
    private val height = 776

    private fun page(paper: Int = WHITE, draw: (IntArray) -> Unit = {}): IntArray = IntArray(width * height) { paper }.also(draw)

    /** Fills the rectangle with [color]. */
    private fun IntArray.fill(left: Int, top: Int, right: Int, bottom: Int, color: Int) {
        for (y in top until bottom) java.util.Arrays.fill(this, y * width + left, y * width + right, color)
    }

    /** Lines of "text": dark strokes that cover about a quarter of their box, as letters do. */
    private fun IntArray.text(left: Int, top: Int, right: Int, lineHeight: Int, lines: Int) {
        for (line in 0 until lines) {
            val y = top + line * lineHeight * 2
            for (x in left until right step 4) fill(x, y, x + 1, y + lineHeight, BLACK)
        }
    }

    @Test
    fun `an empty page is blank, on white paper as on tinted or dark paper`() {
        assertEquals(0f, PageInk.markedShare(page(), width, height), 0f)
        assertTrue(PageInk.isBlank(page(), width, height))
        assertTrue(PageInk.isBlank(page(paper = 0xFFF4ECD8.toInt()), width, height))
        assertTrue(PageInk.isBlank(page(paper = 0xFF101418.toInt()), width, height))
    }

    @Test
    fun `a lone small line or a page number does not make a page`() {
        // "This page intentionally left blank", in small letters in the middle.
        assertTrue(PageInk.isBlank(page { it.text(left = 200, top = 380, right = 400, lineHeight = 9, lines = 1) }, width, height))
        // A page number at the foot.
        assertTrue(PageInk.isBlank(page { it.text(left = 292, top = 720, right = 308, lineHeight = 9, lines = 1) }, width, height))
    }

    @Test
    fun `a title page and a page of text are not blank`() {
        // A title in large letters over two lines, and a name under it.
        val title = page {
            it.text(left = 110, top = 220, right = 490, lineHeight = 26, lines = 2)
            it.text(left = 220, top = 420, right = 380, lineHeight = 12, lines = 1)
        }
        assertFalse(PageInk.isBlank(title, width, height))
        val text = page { it.text(left = 70, top = 70, right = 530, lineHeight = 9, lines = 34) }
        assertFalse(PageInk.isBlank(text, width, height))
        assertTrue("a page of text is far from the limit", PageInk.markedShare(text, width, height) > 10 * PageInk.BLANK_SHARE)
    }

    @Test
    fun `a jacket printed in full colour is a cover, whatever its ground`() {
        // A dark jacket with a light title: the ground is the paper, the title is the print.
        val dark = page(paper = 0xFF12284A.toInt()) { it.fill(80, 150, 520, 260, WHITE) }
        assertFalse(PageInk.isBlank(dark, width, height))
        // A picture over the upper half.
        val picture = page { it.fill(0, 0, width, height / 2, 0xFF2E7D5B.toInt()) }
        assertFalse(PageInk.isBlank(picture, width, height))
    }

    @Test
    fun `a coloured mark counts although it is hardly darker than the paper`() {
        val highlighted = page { it.fill(380, 300, 520, 360, 0xFFFFF176.toInt()) }
        assertFalse(PageInk.isBlank(highlighted, width, height))
    }

    @Test
    fun `the shadow at the edges of a scan and the grain of its paper do not count`() {
        val scan = page(paper = 0xFFEDE9E0.toInt()) {
            // A dark border left by the scanner along the left and the top.
            it.fill(0, 0, 14, height, 0xFF3A3A3A.toInt())
            it.fill(0, 0, width, 18, 0xFF3A3A3A.toInt())
            // Grain: one pixel in seven a little darker or lighter than the paper.
            for (i in it.indices step 7) if (it[i] == 0xFFEDE9E0.toInt()) it[i] = if (i % 2 == 0) 0xFFDDD9D0.toInt() else 0xFFF6F2EA.toInt()
        }
        assertTrue(PageInk.isBlank(scan, width, height))
    }

    @Test
    fun `sizes that make no page are not a page`() {
        assertEquals(0f, PageInk.markedShare(IntArray(0), 0, 0), 0f)
        assertEquals(0f, PageInk.markedShare(IntArray(10), 600, 776), 0f)
        assertEquals(0f, PageInk.markedShare(IntArray(4) { BLACK }, 2, 2), 0f)
    }

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val BLACK = 0xFF000000.toInt()
    }
}
