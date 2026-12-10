package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfShapes
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Looks at the picture of a page to find where it prints something that is not its text. A page that was scanned, with or
 * without a layer of text read by a machine, is one image: the file does not say where its plots and photographs are, and parts of
 * a figure may be nowhere but in that image. Classic image processing answers: the paper is the tone most of the page has, ink is
 * what differs from it, the ink of the text is known from the lines of text and is taken out, and what is left, gathered into
 * blocks, is drawn matter: a photograph, the bars and the grid of a plot, the lines of a map.
 *
 * Each block comes back as a picture of the page ([PdfShapes.PICTURE]), beside the shapes the file itself gave: from there on a
 * scanned figure is found like any other (see [PdfFigures]): its labels, its neighbours and its caption join it.
 */
internal object PagePictures {
    /**
     * [pixels] is the whole page drawn [width] by [height], row by row, one ARGB value per pixel. A width of 500 to 800 pixels is
     * plenty: the search works on a coarser grid. Returns [page] itself when nothing was found or the picture cannot be used.
     */
    fun find(page: PdfPage, pixels: IntArray, width: Int, height: Int): PdfPage {
        if (width < MIN_SIDE || height < MIN_SIDE || pixels.size.toLong() < width.toLong() * height) return page
        if (!(page.width > 0f) || !(page.height > 0f)) return page
        val step = max(1, (width + GRID / 2) / GRID)
        val gw = (width + step - 1) / step
        val gh = (height + step - 1) / step
        val cells = gw * gh

        val paper = paperOf(pixels, width, height, step)
        // A page with almost no paper to be seen is a picture from edge to edge (a photograph, a dark plate): the page is the figure.
        if (paper < 0) return with(page, listOf(floatArrayOf(0f, 0f, page.width, page.height)))
        val pr = (paper shr 16) and 0xFF
        val pg = (paper shr 8) and 0xFF
        val pb = paper and 0xFF

        // Ink: a cell of the grid where enough pixels differ from the paper.
        val ink = BooleanArray(cells)
        val needed = max(1, step * step / 4)
        for (gy in 0 until gh) {
            val y0 = gy * step
            val y1 = min(height, y0 + step)
            for (gx in 0 until gw) {
                val x0 = gx * step
                val x1 = min(width, x0 + step)
                var count = 0
                var y = y0
                while (y < y1 && count < needed) {
                    val row = y * width
                    var x = x0
                    while (x < x1) {
                        val p = pixels[row + x]
                        val d = abs(((p shr 16) and 0xFF) - pr) + abs(((p shr 8) and 0xFF) - pg) + abs((p and 0xFF) - pb)
                        if (d > INK_DIFFERENCE) count++
                        x++
                    }
                    y++
                }
                if (count >= needed) ink[gy * gw + gx] = true
            }
        }

        // The ink of the text is not drawn matter: every line of text is taken out, with room for its ascenders and descenders.
        // Not the "lines" a machine read out of a picture (the cells of a grid taken for a row of bullets, a bar for the figure
        // one), nor a number printed on the bar it measures: there the ink fills the place, where letters on paper leave most of
        // it blank.
        val sx = gw / page.width
        val sy = gh / page.height
        val px = width / page.width
        val py = height / page.height
        for (l in page.lines) {
            if (!l.x.isFinite() || !l.y.isFinite() || l.text.isBlank()) continue
            val size = if (l.fontSize.isFinite() && l.fontSize > 0f) l.fontSize else max(l.height, 6f)
            val bottom = l.y + max(0f, l.height)
            val tight = min(l.y, bottom - 0.75f * size)
            val x0 = (l.x * px).toInt()
            val x1 = ((l.x + max(0f, l.width)) * px).toInt() + 1
            val y1 = (bottom * py).toInt() + 1
            // Looked at in the box the line gives itself, and in the one its size gives it: a machine's guess of a size may be
            // far off, and reach into the blank above.
            val share = max(inkShare(pixels, width, height, x0, (l.y * py).toInt(), x1, y1, pr, pg, pb), inkShare(pixels, width, height, x0, (tight * py).toInt(), x1, y1, pr, pg, pb))
            if (filled(share, l.text)) continue
            val top = tight - 0.12f * size
            val c0 = ((l.x - 1.5f) * sx).toInt().coerceIn(0, gw - 1)
            val c1 = ((l.x + max(0f, l.width) + 1.5f) * sx).toInt().coerceIn(0, gw - 1)
            val r0 = (top * sy).toInt().coerceIn(0, gh - 1)
            val r1 = ((bottom + 0.3f * size) * sy).toInt().coerceIn(0, gh - 1)
            for (r in r0..r1) java.util.Arrays.fill(ink, r * gw + c0, r * gw + c1 + 1, false)
        }

        // The shade a scanner leaves along an edge of the sheet runs its whole length: it is taken out, so that it does not tie a
        // picture that touches the edge to the rest of the page.
        val border = max(2, (BORDER_SHARE * gw).toInt())
        for (c in (0 until min(border, gw)) + (max(0, gw - border) until gw)) {
            var n = 0
            for (r in 0 until gh) if (ink[r * gw + c]) n++
            if (n >= SHADE_SHARE * gh) for (r in 0 until gh) ink[r * gw + c] = false
        }
        for (r in (0 until min(border, gh)) + (max(0, gh - border) until gh)) {
            var n = 0
            for (c in 0 until gw) if (ink[r * gw + c]) n++
            if (n >= SHADE_SHARE * gw) java.util.Arrays.fill(ink, r * gw, r * gw + gw, false)
        }

        // The pieces of one drawing stand close to one another: blanks narrower than a few points are closed, along the rows, then
        // along the columns.
        val closed = ink.copyOf()
        val reach = max(2, (CLOSE_SHARE * gw + 0.5f).toInt())
        for (r in 0 until gh) {
            var last = -1
            val base = r * gw
            for (c in 0 until gw) {
                if (!ink[base + c]) continue
                if (last >= 0 && c - last - 1 in 1..reach) java.util.Arrays.fill(closed, base + last + 1, base + c, true)
                last = c
            }
        }
        for (c in 0 until gw) {
            var last = -1
            for (r in 0 until gh) {
                if (!closed[r * gw + c]) continue
                if (last >= 0 && r - last - 1 in 1..reach) for (k in last + 1 until r) closed[k * gw + c] = true
                last = r
            }
        }

        // Blocks of ink that hold together.
        val seen = BooleanArray(cells)
        val stack = IntArray(cells)
        val found = ArrayList<FloatArray>()
        // Ink too small to be a picture: kept apart, for the dots of a plot and its thin strokes are all a faint figure leaves.
        val specks = ArrayList<FloatArray>()
        val minWidth = MIN_WIDTH_POINTS * sx
        val minHeight = MIN_HEIGHT_POINTS * sy
        for (start in 0 until cells) {
            if (!closed[start] || seen[start]) continue
            var top = 0
            stack[top++] = start
            seen[start] = true
            var left = gw
            var right = -1
            var high = gh
            var low = -1
            var mass = 0
            // The box of the ink itself: the closing may have stretched the block a little beyond it.
            var inkLeft = gw
            var inkRight = -1
            var inkHigh = gh
            var inkLow = -1
            while (top > 0) {
                val at = stack[--top]
                val c = at % gw
                val r = at / gw
                if (c < left) left = c
                if (c > right) right = c
                if (r < high) high = r
                if (r > low) low = r
                if (ink[at]) {
                    mass++
                    if (c < inkLeft) inkLeft = c
                    if (c > inkRight) inkRight = c
                    if (r < inkHigh) inkHigh = r
                    if (r > inkLow) inkLow = r
                }
                if (c > 0 && closed[at - 1] && !seen[at - 1]) {
                    seen[at - 1] = true
                    stack[top++] = at - 1
                }
                if (c < gw - 1 && closed[at + 1] && !seen[at + 1]) {
                    seen[at + 1] = true
                    stack[top++] = at + 1
                }
                if (r > 0 && closed[at - gw] && !seen[at - gw]) {
                    seen[at - gw] = true
                    stack[top++] = at - gw
                }
                if (r < gh - 1 && closed[at + gw] && !seen[at + gw]) {
                    seen[at + gw] = true
                    stack[top++] = at + gw
                }
            }
            if (inkRight < inkLeft || inkLow < inkHigh) continue
            val w = inkRight - inkLeft + 1
            val h = inkLow - inkHigh + 1
            // Too small to be a figure: a speck, a bullet, a letter the machine did not read.
            if (w < minWidth || h < minHeight) {
                val inPage = inkLeft > 2 && inkHigh > 2 && inkRight < gw - 3 && inkLow < gh - 3
                if (inPage && mass >= MIN_SPECK) specks.add(floatArrayOf(inkLeft / sx, inkHigh / sy, (inkRight + 1) / sx, (inkLow + 1) / sy))
                continue
            }
            // A few specks that the closing strung together.
            if (mass < MIN_MASS || mass < SPARSE * w * h) continue
            // Lines of text that the machine did not read (a note printed in a pale colour): not a picture.
            if (unreadText(ink, gw, inkLeft, inkHigh, inkRight, inkLow, sy) { r0, r1 ->
                    // The rows of a coloured grid are filled from end to end; the letters of a line leave most of it blank.
                    inkShare(pixels, width, height, (inkLeft / sx * px).toInt(), (r0 / sy * py).toInt(), ((inkRight + 1) / sx * px).toInt(), (r1 / sy * py).toInt(), pr, pg, pb) < FILLED
                }
            ) {
                continue
            }
            // As large as the page and mostly blank: a frame printed around it, or stains strung together. A picture that large
            // would leave no paper to be seen.
            if (w >= PAGE_SHARE * gw && h >= PAGE_SHARE * gh && mass < HALF * w * h) continue
            // The dark edge that a scanner leaves along the side of a page.
            val atEdge = inkLeft <= 1 || inkHigh <= 1 || inkRight >= gw - 2 || inkLow >= gh - 2
            if (atEdge && (w <= EDGE_SHARE * gw || h <= EDGE_SHARE * gh)) continue
            // And the shade in a corner of the sheet, where the page curls away from the glass.
            val atCorner = (inkLeft <= 1 || inkRight >= gw - 2) && (inkHigh <= 1 || inkLow >= gh - 2)
            if (atCorner && w <= CORNER_SHARE * gw && h <= CORNER_SHARE * gh) continue
            found.add(floatArrayOf(inkLeft / sx, inkHigh / sy, (inkRight + 1) / sx, (inkLow + 1) / sy))
        }
        if (found.isEmpty() && specks.isEmpty()) return page
        // The largest specks only, when a page has too many: dust has no end.
        val kept = if (specks.size <= MAX_SPECKS) specks else specks.sortedByDescending { (it[2] - it[0]) * (it[3] - it[1]) }.take(MAX_SPECKS)
        return with(page, found, kept)
    }

    /**
     * True when the ink of a block lies in rows the height of a line of text, three or more, set at one distance from each other,
     * most of them running across the block: a paragraph. A drawing has no such blank rows from side to side, or not at one
     * distance; the rules of a table are thinner than letters; [lettered] says, of the rows of the grid from one to the other,
     * whether their ink is that of letters and not a fill.
     */
    private fun unreadText(ink: BooleanArray, gw: Int, left: Int, top: Int, right: Int, bottom: Int, sy: Float, lettered: (Int, Int) -> Boolean): Boolean {
        val width = right - left + 1
        if (width < 8) return false
        val tallest = max(3, (MAX_LINE_POINTS * sy).toInt())
        val tops = ArrayList<Int>()
        var wide = 0
        var letters = 0
        var start = -1
        val columns = BooleanArray(width)
        for (r in top..bottom + 1) {
            var n = 0
            if (r <= bottom) for (c in left..right) if (ink[r * gw + c]) n++
            if (n * 25 > width) {
                if (start < 0) {
                    start = r
                    java.util.Arrays.fill(columns, false)
                }
                for (c in left..right) if (ink[r * gw + c]) columns[c - left] = true
            } else if (start >= 0) {
                val rows = r - start
                // Thinner than letters (a rule), or taller than a line: not a line of text.
                if (rows < 2 || rows > tallest) return false
                tops.add(start)
                if (columns.count { it } * 2 >= width) wide++
                if (lettered(start, r)) letters++
                start = -1
            }
        }
        if (tops.size < MIN_TEXT_LINES) return false
        val steps = IntArray(tops.size - 1) { tops[it + 1] - tops[it] }
        val sorted = steps.sortedArray()
        val usual = sorted[sorted.size / 2]
        var even = 0
        for (step in steps) if (kotlin.math.abs(step - usual) <= max(1, usual / 4)) even++
        return even * 3 >= steps.size * 2 && wide * 3 >= tops.size * 2 && letters * 3 >= tops.size * 2
    }

    /** The share of the pixels of a box that are ink; 0 for a box too small to say. */
    private fun inkShare(pixels: IntArray, width: Int, height: Int, left: Int, top: Int, right: Int, bottom: Int, pr: Int, pg: Int, pb: Int): Float {
        val x0 = left.coerceIn(0, width)
        val x1 = right.coerceIn(0, width)
        val y0 = top.coerceIn(0, height)
        val y1 = bottom.coerceIn(0, height)
        val total = (x1 - x0) * (y1 - y0)
        if (total < MIN_LINE_PIXELS) return 0f
        var ink = 0
        for (y in y0 until y1) {
            val row = y * width
            for (x in x0 until x1) {
                val p = pixels[row + x]
                if (abs(((p shr 16) and 0xFF) - pr) + abs(((p shr 8) and 0xFF) - pg) + abs((p and 0xFF) - pb) > INK_DIFFERENCE) ink++
            }
        }
        return ink.toFloat() / total
    }

    /**
     * True when the box of a line of text is filled with ink: three quarters of it and more, or half of it under a "line" that is
     * mostly marks and digits. Letters printed on paper cover less than half of their box, the heaviest type two thirds.
     */
    private fun filled(share: Float, text: String): Boolean {
        if (share >= FILLED) return true
        if (share < HALF_FILLED) return false
        var letters = 0
        var marks = 0
        for (c in text) {
            if (c.isWhitespace()) continue
            if (c.isLetter()) letters++ else marks++
        }
        return letters <= marks
    }

    /**
     * The colour of the paper: the tone most of the light part of the page has. -1 when the page shows next to no paper (it is
     * covered by a picture, or printed white on black).
     */
    private fun paperOf(pixels: IntArray, width: Int, height: Int, step: Int): Int {
        val counts = IntArray(4096)
        val reds = LongArray(4096)
        val greens = LongArray(4096)
        val blues = LongArray(4096)
        var light = 0
        var all = 0
        var y = 0
        while (y < height) {
            val row = y * width
            var x = 0
            while (x < width) {
                val p = pixels[row + x]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                all++
                if ((r * 299 + g * 587 + b * 114) / 1000 >= LIGHT) {
                    light++
                    val key = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
                    counts[key]++
                    reds[key] += r.toLong()
                    greens[key] += g.toLong()
                    blues[key] += b.toLong()
                }
                x += step
            }
            y += step
        }
        if (all == 0 || light < PAPER_SHARE * all) return -1
        var best = 0
        for (k in 1 until counts.size) if (counts[k] > counts[best]) best = k
        val n = counts[best]
        if (n == 0) return -1
        return ((reds[best] / n).toInt() shl 16) or ((greens[best] / n).toInt() shl 8) or (blues[best] / n).toInt()
    }

    /** [page] with one more picture for each box of [found] (left, top, right, bottom, in points). */
    private fun with(page: PdfPage, found: List<FloatArray>, specks: List<FloatArray> = emptyList()): PdfPage {
        val old = page.shapes
        val total = old.size + found.size + specks.size
        val boxes = old.boxes.copyOf(4 * total)
        val tones = old.tones.copyOf(total)
        val kinds = old.kinds.copyOf(total)
        var pictures = 0
        for (i in 0 until old.size) if (old.kinds[i] == PdfShapes.PICTURE) pictures++
        // The pictures the file named keep their numbers; the ones found here have none.
        val numbers = IntArray(pictures + found.size)
        for (i in 0 until min(pictures, old.pictures.size)) numbers[i] = old.pictures[i]
        for ((k, box) in found.withIndex()) {
            val at = old.size + k
            boxes[4 * at] = box[0].coerceIn(0f, page.width)
            boxes[4 * at + 1] = box[1].coerceIn(0f, page.height)
            boxes[4 * at + 2] = (box[2] - box[0]).coerceIn(0f, page.width)
            boxes[4 * at + 3] = (box[3] - box[1]).coerceIn(0f, page.height)
            tones[at] = 100
            kinds[at] = PdfShapes.PICTURE
        }
        for ((k, box) in specks.withIndex()) {
            val at = old.size + found.size + k
            boxes[4 * at] = box[0].coerceIn(0f, page.width)
            boxes[4 * at + 1] = box[1].coerceIn(0f, page.height)
            boxes[4 * at + 2] = (box[2] - box[0]).coerceIn(0f, page.width)
            boxes[4 * at + 3] = (box[3] - box[1]).coerceIn(0f, page.height)
            tones[at] = 0
            kinds[at] = PdfShapes.INK
        }
        return PdfPage(page.number, page.width, page.height, page.lines, PdfShapes(boxes, tones, kinds, old.crowded, numbers))
    }

    /** The page is looked at on a grid about this many cells wide: two points to a cell on an ordinary page. */
    private const val GRID = 300
    private const val MIN_SIDE = 60

    /** A pixel is light, and may be paper, from this brightness on (0 to 255). */
    private const val LIGHT = 150

    /** Below this share of light pixels the page shows no paper. */
    private const val PAPER_SHARE = 0.25f

    /** How far a pixel must be from the paper, the three colours added, to be ink: more than the grain of a scan or a faint tint. */
    private const val INK_DIFFERENCE = 60

    /** The share of its box that the ink of a line of text never reaches: beyond it the "line" was read out of a picture. */
    private const val FILLED = 0.75f

    /** The same, for a line that is mostly marks and digits. */
    private const val HALF_FILLED = 0.52f

    /** Under this many pixels a box says nothing. */
    private const val MIN_LINE_PIXELS = 12

    /** Blanks up to this share of the width of the page are closed: about seven points. */
    private const val CLOSE_SHARE = 0.012f

    /** The smallest block kept, in points: under it, a pictogram, a rule, a line of text that was not read. */
    private const val MIN_WIDTH_POINTS = 28f
    private const val MIN_HEIGHT_POINTS = 18f
    private const val MIN_MASS = 12

    /** The tallest a line of text is, in points; the fewest lines that make a paragraph. */
    private const val MAX_LINE_POINTS = 14f
    private const val MIN_TEXT_LINES = 3

    /** The least ink, in cells of the grid, that is kept as a speck; the most specks kept for one page. */
    private const val MIN_SPECK = 2
    private const val MAX_SPECKS = 300

    /** A block with less ink than this share of its box is dust. */
    private const val SPARSE = 0.004f

    /** A block against the edge of the page and no wider (or higher) than this share of it is the shadow of the scanner. */
    private const val EDGE_SHARE = 0.03f

    /** Within this share of the width from an edge, a row or a column of the grid that is ink over this share of its length is shade. */
    private const val BORDER_SHARE = 0.05f
    private const val SHADE_SHARE = 0.7f

    /** A block this share of the page both ways is as large as the page; with less than half of it ink, it is not a picture. */
    private const val PAGE_SHARE = 0.85f
    private const val HALF = 0.5f

    /** A block in a corner of the page, no wider and no higher than this share of it, is the shade of a curled corner. */
    private const val CORNER_SHARE = 0.15f
}
