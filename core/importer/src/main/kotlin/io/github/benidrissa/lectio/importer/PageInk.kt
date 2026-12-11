package io.github.benidrissa.lectio.importer

import kotlin.math.abs

/**
 * How much of a page is printed, to tell a page worth showing as a cover from a blank one. Books often open on an empty page, or
 * on one that carries a single small line ("This page intentionally left blank", a page number).
 */
internal object PageInk {
    /** Below this share of marked pixels a page is taken for blank: a title in large letters is well above, a lone small line below. */
    const val BLANK_SHARE: Float = 0.002f

    /** A pixel is marked when one of its colours is this far from the colour of the paper. Scanned paper is never even. */
    private const val MARK_DISTANCE = 48

    /** The edges are left out: a scan often has a shadow or a dark border there, on a page that is otherwise empty. */
    private const val EDGE_SHARE = 0.04f

    /**
     * The share, 0 to 1, of the pixels of a page that are not paper. The paper is the colour most of the page has (the middle
     * value of each of red, green and blue), so a page printed on a dark or tinted ground is judged like one on white, and a
     * coloured mark on white counts although it is hardly darker. [pixels] are ARGB, row by row, [width] to a row.
     */
    fun markedShare(pixels: IntArray, width: Int, height: Int): Float {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return 0f
        val left = (width * EDGE_SHARE).toInt()
        val top = (height * EDGE_SHARE).toInt()
        val right = width - left
        val bottom = height - top
        if (right <= left || bottom <= top) return 0f
        val red = IntArray(256)
        val green = IntArray(256)
        val blue = IntArray(256)
        for (y in top until bottom) {
            val row = y * width
            for (x in left until right) {
                val pixel = pixels[row + x]
                red[(pixel shr 16) and 0xFF]++
                green[(pixel shr 8) and 0xFF]++
                blue[pixel and 0xFF]++
            }
        }
        val total = (right - left) * (bottom - top)
        val paperRed = middle(red, total)
        val paperGreen = middle(green, total)
        val paperBlue = middle(blue, total)
        var marked = 0
        for (y in top until bottom) {
            val row = y * width
            for (x in left until right) {
                val pixel = pixels[row + x]
                if (abs(((pixel shr 16) and 0xFF) - paperRed) > MARK_DISTANCE ||
                    abs(((pixel shr 8) and 0xFF) - paperGreen) > MARK_DISTANCE ||
                    abs((pixel and 0xFF) - paperBlue) > MARK_DISTANCE
                ) {
                    marked++
                }
            }
        }
        return marked.toFloat() / total
    }

    fun isBlank(pixels: IntArray, width: Int, height: Int): Boolean = markedShare(pixels, width, height) < BLANK_SHARE

    /** The middle value of a histogram of [total] values. */
    private fun middle(histogram: IntArray, total: Int): Int {
        var seen = 0
        for (value in histogram.indices) {
            seen += histogram[value]
            if (seen * 2 >= total) return value
        }
        return histogram.lastIndex
    }
}
