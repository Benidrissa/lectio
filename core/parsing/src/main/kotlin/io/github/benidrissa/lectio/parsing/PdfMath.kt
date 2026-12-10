package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.PageClip
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfShapes
import io.github.benidrissa.lectio.model.PdfTextLine
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Finds the formulas that a PDF draws as shapes instead of writing them as text. Books made from web pages do this for every piece
 * of mathematics, in the sentences as well as on lines of their own: the text of the file then has a hole wherever a formula stands,
 * and nothing between two paragraphs where an equation is printed.
 *
 * Nothing is recognised here in the sense of reading the formula. Its place on the page is found, and the reader shows that piece
 * of the page as it is printed: what is shown cannot be a wrong formula. The shapes of a page are grouped into clusters the size of
 * a word or an equation; a cluster that stands in a blank of a line of text goes into that line, the others get a line to
 * themselves. Drawings (plots, diagrams, ruled tables) are told apart by their long strokes and left alone.
 */
internal object PdfMath {
    /** A formula inside line [line] of the page: it goes at index [at] of the line's text. */
    class Inline(val line: Int, val at: Int, val clip: PageClip)

    /** A formula on a line of its own: it comes after line [after] of the page (-1: before the first). */
    class Display(val after: Int, val clip: PageClip)

    class Found(
        /** In the order to apply them: by line, then from left to right. */
        val inline: List<Inline>,
        /** In the order to put them back among the lines. */
        val display: List<Display>,
    ) {
        val isEmpty: Boolean get() = inline.isEmpty() && display.isEmpty()
    }

    private val NOTHING = Found(emptyList(), emptyList())

    private class Box(var left: Float, var top: Float, var right: Float, var bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f

        fun add(o: Box) {
            left = min(left, o.left)
            top = min(top, o.top)
            right = max(right, o.right)
            bottom = max(bottom, o.bottom)
        }

        fun touches(o: Box, dx: Float, dy: Float): Boolean = left <= o.right + dx && o.left <= right + dx && top <= o.bottom + dy && o.top <= bottom + dy

        fun copy() = Box(left, top, right, bottom)
    }

    private class Cluster(val box: Box, val members: MutableList<Box>)

    /** A line of text as the search needs it. */
    private class Row(val index: Int, val line: PdfTextLine) {
        val size: Float = if (line.fontSize.isFinite() && line.fontSize > 0f) line.fontSize else 10f
        val left: Float = line.x
        val right: Float = line.x + line.width
        val baseline: Float = line.y + line.baseline
        val bandTop: Float = baseline - BAND_ABOVE * size
        val bandBottom: Float = baseline + BAND_BELOW * size
        val centerY: Float = line.y + line.height / 2f
    }

    private enum class Place { GAP, BEFORE, AFTER, OVER }

    private class Seat(val row: Row, val place: Place, val at: Int, val distance: Float)

    fun find(page: PdfPage): Found {
        val shapes = page.shapes
        // A page that is one big drawing: its thousands of strokes say nothing about formulas.
        if (shapes.size == 0 || shapes.crowded || page.lines.isEmpty()) return NOTHING
        if (!(page.width > 0f) || !(page.height > 0f)) return NOTHING
        val em = textSize(page.lines)

        // Sorting the shapes: ink the size of a character, long strokes, large drawings, pictures. Light fills (tinted boxes, the
        // white a tool paints under its text) are nobody's ink.
        val glyphs = ArrayList<Box>()
        val bars = ArrayList<Box>()
        val parts = ArrayList<Box>()
        val partKinds = ArrayList<Int>()
        for (i in 0 until shapes.size) {
            val w = shapes.width(i)
            val h = shapes.height(i)
            if (!w.isFinite() || !h.isFinite() || w < 0f || h < 0f) continue
            val box = Box(shapes.x(i), shapes.y(i), shapes.x(i) + w, shapes.y(i) + h)
            if (box.right < 0f || box.bottom < 0f || box.left > page.width || box.top > page.height) continue
            val kind = shapes.kinds[i]
            // Ink seen in the picture of a scanned page is no shape of the file: nothing can be said of its form.
            if (kind == PdfShapes.INK) continue
            if (kind == PdfShapes.PICTURE) {
                if (w >= 4f * em && h >= 3f * em) {
                    parts.add(box)
                    partKinds.add(PICTURE)
                }
                continue
            }
            if (shapes.tones[i] > INK_TONE) continue
            if (w >= 0.9f * page.width && h >= 0.9f * page.height) continue
            val long = max(w, h) > GLYPH_EMS * em
            val thin = min(w, h) <= max(1.5f, 0.15f * em)
            when {
                // A solid square or bar the size of a letter is a badge or a tick box, not a character.
                !long && kind == PdfShapes.BOX && min(w, h) >= 0.75f * em -> Unit
                !long -> if (max(w, h) >= 0.3f) glyphs.add(box)
                thin -> {
                    parts.add(box)
                    partKinds.add(if (w >= h) RULE_H else RULE_V)
                    if (w >= h) bars.add(box)
                }
                kind == PdfShapes.BOX -> {
                    parts.add(box)
                    partKinds.add(BLOCK)
                }
                else -> {
                    parts.add(box)
                    partKinds.add(GRAPHIC)
                    // A root sign drawn in one piece with its bar is long and low.
                    if (h <= 3f * em) bars.add(box)
                }
            }
        }
        if (glyphs.isEmpty()) return NOTHING

        val zones = zones(parts, partKinds, em)
        val ink = if (zones.isEmpty()) glyphs else glyphs.filter { g -> zones.none { z -> g.centerX in z.left..z.right && g.centerY in z.top..z.bottom } }
        if (ink.isEmpty()) return NOTHING
        val freeBars = bars.filter { b -> zones.none { z -> b.centerX in z.left..z.right && b.centerY in z.top..z.bottom } }

        val clusters = attachBars(cluster(ink, GAP_X_EMS * em, GAP_Y_EMS * em), freeBars, em)
        val rows = page.lines.mapIndexedNotNull { index, line -> if (line.monospace || line.text.isBlank() || line.width <= 0f) null else Row(index, line) }

        val placed = ArrayList<Placed>()
        val alone = ArrayList<Cluster>()
        for (c in clusters) {
            if (speck(c, em)) continue
            val seats = seats(c.box, rows)
            val good = seats.filter { it.place != Place.OVER }
            // Two formulas one above the other, in two lines of the text, close enough to have been taken for one.
            if (c.members.size >= 2 && good.map { it.row.index }.distinct().size >= 2 && c.box.height > 1.6f * good.minOf { it.row.size }) {
                val pieces = splitByRows(c, good.map { it.row }.distinctBy { it.index })
                val split = ArrayList<Placed>()
                for (piece in pieces) {
                    val seat = seats(piece.box, rows).filter { it.place != Place.OVER }.minByOrNull { rank(it) } ?: break
                    split.add(Placed(piece, seat))
                }
                if (split.size == pieces.size) {
                    placed.addAll(split)
                    continue
                }
            }
            val seat = seats.minByOrNull { rank(it) }
            when {
                seat == null -> alone.add(c)
                // Ink laid over the words themselves: an underline, a strike, a frame around a word.
                seat.place == Place.OVER -> Unit
                seat.place == Place.BEFORE && (markerLike(c, seat) || iconLike(c, seat.row)) -> Unit
                else -> placed.add(Placed(c, seat))
            }
        }
        // A formula that opens or closes a line may be printed in several pieces with wide blanks between them ("{n | n > 0}"):
        // each piece that stands next to one already placed at that end of the line goes there too.
        var grown = true
        while (grown && alone.isNotEmpty()) {
            grown = false
            val waiting = alone.iterator()
            while (waiting.hasNext()) {
                val c = waiting.next()
                val next = placed.firstOrNull { p -> p.seat.place != Place.GAP && continuesLine(c.box, p) } ?: continue
                val seat = next.seat
                placed.add(Placed(c, Seat(seat.row, seat.place, seat.at, 0f)))
                waiting.remove()
                grown = true
            }
        }

        // What stands at one place of one line is one piece of the page, blanks included.
        val inline = ArrayList<Inline>()
        for (group in placed.groupBy { it.seat.row.index to it.seat.at }.values) {
            val box = group[0].cluster.box.copy()
            for (k in 1 until group.size) box.add(group[k].cluster.box)
            val row = group[0].seat.row
            inline.add(Inline(row.index, group[0].seat.at, clipOf(box, page, row.size, row.baseline)))
        }
        inline.sortWith(compareBy<Inline>({ it.line }, { it.at }))

        val display = display(alone, rows, page, em)
        if (inline.isEmpty() && display.isEmpty()) return NOTHING
        return Found(inline, display)
    }

    private class Placed(val cluster: Cluster, val seat: Seat)

    /** True when [box] stands on the line of [placed], just beyond it on the side where it was placed. */
    private fun continuesLine(box: Box, placed: Placed): Boolean {
        val row = placed.seat.row
        val overlap = min(box.bottom, row.bandBottom) - max(box.top, row.bandTop)
        if (overlap < 0.5f * min(max(box.height, 0.1f), row.bandBottom - row.bandTop) || box.height > TALL_EMS * row.size) return false
        val other = placed.cluster.box
        val gap = if (placed.seat.place == Place.BEFORE) other.left - box.right else box.left - other.right
        return gap >= -SLACK_EMS * row.size && gap <= ROW_GAP_EMS * row.size
    }

    /** The size of the running text of the page: the one most of its characters are set in. */
    private fun textSize(lines: List<PdfTextLine>): Float {
        val chars = HashMap<Int, Int>()
        for (l in lines) {
            if (!l.fontSize.isFinite() || l.fontSize <= 0f) continue
            chars.merge((l.fontSize * 2f + 0.5f).toInt(), l.text.length, Int::plus)
        }
        val best = chars.maxWithOrNull(compareBy<Map.Entry<Int, Int>> { it.value }.thenBy { it.key })?.key ?: return 10f
        return (best / 2f).coerceIn(5f, 24f)
    }

    // --- drawings ---

    /**
     * The parts of the page that are drawings: long strokes and large shapes that touch one another. A plot has axes that meet, a
     * diagram has curves, a ruled table has rules in both directions; a picture is one by itself. What is written inside or
     * right beside them (the numbers of an axis, the labels of a diagram) belongs to the drawing, not to the text.
     */
    private fun zones(parts: List<Box>, kinds: List<Int>, em: Float): List<Box> {
        val n = parts.size
        if (n == 0) return emptyList()
        val parent = IntArray(n) { it }

        fun root(i: Int): Int {
            var r = i
            while (parent[r] != r) r = parent[r]
            var k = i
            while (parent[k] != r) {
                val next = parent[k]
                parent[k] = r
                k = next
            }
            return r
        }
        val order = (0 until n).sortedBy { parts[it].left }
        for (a in 0 until n) {
            val i = order[a]
            var b = a + 1
            while (b < n && parts[order[b]].left <= parts[i].right + 1f) {
                val j = order[b]
                if (parts[i].touches(parts[j], 1f, 1f)) parent[root(i)] = root(j)
                b++
            }
        }
        val boxes = HashMap<Int, Box>()
        val has = HashMap<Int, Int>()
        for (i in 0 until n) {
            val r = root(i)
            val box = boxes[r]
            if (box == null) boxes[r] = parts[i].copy() else box.add(parts[i])
            has[r] = (has[r] ?: 0) or (1 shl kinds[i])
        }
        val out = ArrayList<Box>()
        for ((r, box) in boxes) {
            val what = has[r] ?: 0
            val picture = what and (1 shl PICTURE) != 0
            val graphic = what and (1 shl GRAPHIC) != 0
            val crossed = what and (1 shl RULE_H) != 0 && what and (1 shl RULE_V) != 0
            if (!picture && !graphic && !crossed) continue
            if (box.width < 4f * em || box.height < 3f * em) continue
            out.add(Box(box.left - ZONE_X_EMS * em, box.top - ZONE_Y_EMS * em, box.right + ZONE_X_EMS * em, box.bottom + ZONE_Y_EMS * em))
        }
        return out
    }

    // --- clusters ---

    /** Groups boxes that stand within [dx] of each other sideways and within [dy] of each other in height. */
    private fun cluster(boxes: List<Box>, dx: Float, dy: Float): List<Cluster> {
        val n = boxes.size
        val parent = IntArray(n) { it }

        fun root(i: Int): Int {
            var r = i
            while (parent[r] != r) r = parent[r]
            var k = i
            while (parent[k] != r) {
                val next = parent[k]
                parent[k] = r
                k = next
            }
            return r
        }
        val order = (0 until n).sortedBy { boxes[it].left }
        for (a in 0 until n) {
            val i = order[a]
            var b = a + 1
            while (b < n && boxes[order[b]].left <= boxes[i].right + dx) {
                val j = order[b]
                if (boxes[i].touches(boxes[j], dx, dy)) parent[root(i)] = root(j)
                b++
            }
        }
        val byRoot = LinkedHashMap<Int, Cluster>()
        for (i in order) {
            val r = root(i)
            val c = byRoot[r]
            if (c == null) byRoot[r] = Cluster(boxes[i].copy(), arrayListOf(boxes[i])) else {
                c.box.add(boxes[i])
                c.members.add(boxes[i])
            }
        }
        return ArrayList(byRoot.values)
    }

    /**
     * The bar of a long fraction and the roof of a long root are strokes too long to be characters: each joins the cluster it runs
     * through, and two clusters that share one (what is above the bar and what is under it) become one formula. A rule that runs on
     * far beyond a cluster is the rule of a table or of a box, and stays out.
     */
    private fun attachBars(clusters: List<Cluster>, bars: List<Box>, em: Float): List<Cluster> {
        if (bars.isEmpty() || clusters.isEmpty()) return clusters
        val live = ArrayList(clusters)
        for (bar in bars) {
            val near = live.filter { c -> c.box.touches(bar, 0f, 0.45f * em) && min(c.box.right, bar.right) - max(c.box.left, bar.left) > 0f }
            if (near.isEmpty()) continue
            var left = Float.MAX_VALUE
            var right = -Float.MAX_VALUE
            for (c in near) {
                left = min(left, c.box.left)
                right = max(right, c.box.right)
            }
            if (bar.left < left - em || bar.right > right + em) continue
            val first = near[0]
            first.box.add(bar)
            first.members.add(bar)
            for (k in 1 until near.size) {
                first.box.add(near[k].box)
                first.members.addAll(near[k].members)
                live.remove(near[k])
            }
        }
        return live
    }

    /** A dot of ink by itself: dust from a drawing, a full stop that the tool drew. */
    private fun speck(c: Cluster, em: Float): Boolean = c.members.size == 1 && max(c.box.width, c.box.height) < 0.3f * em

    private fun splitByRows(c: Cluster, rows: List<Row>): List<Cluster> {
        val byRow = LinkedHashMap<Int, Cluster>()
        for (m in c.members) {
            val row = rows.minByOrNull { abs(it.baseline - 0.35f * it.size - m.centerY) } ?: continue
            val piece = byRow[row.index]
            if (piece == null) byRow[row.index] = Cluster(m.copy(), arrayListOf(m)) else {
                piece.box.add(m)
                piece.members.add(m)
            }
        }
        return ArrayList(byRow.values)
    }

    // --- formulas inside a line ---

    /** Every way [box] can belong to a line of text: in one of its blanks, right before it, right after it, or over its words. */
    private fun seats(box: Box, rows: List<Row>): List<Seat> {
        val out = ArrayList<Seat>()
        for (row in rows) {
            val overlap = min(box.bottom, row.bandBottom) - max(box.top, row.bandTop)
            val needed = 0.5f * min(max(box.height, 0.1f), row.bandBottom - row.bandTop)
            if (overlap < needed) continue
            val slack = SLACK_EMS * row.size
            // A formula much taller than the line is not part of it, wherever it stands: it is an equation set beside a label.
            if (box.height > TALL_EMS * row.size) continue
            var seated = false
            for (gap in row.line.gaps) {
                if (box.left >= gap.left - slack && box.right <= gap.right + slack) {
                    out.add(Seat(row, Place.GAP, gap.at, 0f))
                    seated = true
                    break
                }
            }
            if (seated) continue
            if (box.right <= row.left + slack) {
                val distance = row.left - box.right
                if (distance <= NEAR_EMS * row.size) out.add(Seat(row, Place.BEFORE, 0, max(0f, distance)))
                continue
            }
            if (box.left >= row.right - slack) {
                val distance = box.left - row.right
                if (distance <= NEAR_EMS * row.size) out.add(Seat(row, Place.AFTER, row.line.text.length, max(0f, distance)))
                continue
            }
            out.add(Seat(row, Place.OVER, 0, 0f))
        }
        return out
    }

    /** The best seat first: a blank of a line, then the nearest end of a line, and only then "over the words". */
    private fun rank(seat: Seat): Float =
        when (seat.place) {
            Place.GAP -> 0f
            Place.BEFORE, Place.AFTER -> 1f + seat.distance
            Place.OVER -> 10_000f
        }

    /**
     * A small mark set apart in front of a line: the bullet of a list, the arrow or the pictogram of a label, drawn. It is about as
     * wide as it is high and keeps its distance; a formula that opens a sentence ("x is the number of...") stands as close to the
     * next word as any word does.
     */
    private fun markerLike(c: Cluster, seat: Seat): Boolean {
        val size = seat.row.size
        if (seat.distance < 0.6f * size) return false
        val ratio = c.box.width / c.box.height.coerceAtLeast(0.1f)
        return c.box.width <= 1.7f * size && c.box.height <= 1.7f * size && ratio in 0.5f..2f
    }

    /**
     * A pictogram at the head of a label ("Exemple", "À retenir"): about square, and either much taller than the text or standing
     * before a label in bold. A formula that opens a sentence is wider than high, or no taller than its line.
     */
    private fun iconLike(c: Cluster, row: Row): Boolean {
        val ratio = c.box.width / c.box.height.coerceAtLeast(0.1f)
        if (ratio !in 0.7f..1.45f) return false
        return c.box.height >= 2.2f * row.size || (row.line.bold && c.box.height >= 1.2f * row.size)
    }

    // --- formulas on a line of their own ---

    private fun display(alone: List<Cluster>, rows: List<Row>, page: PdfPage, em: Float): List<Display> {
        if (alone.isEmpty()) return emptyList()
        // First the pieces of one printed line: the two sides of an equation stand apart from its equal sign, and a calculation
        // set in columns leaves wide blanks between them.
        val pieces = ArrayList<Cluster>(alone.size)
        for (c in alone) pieces.add(Cluster(c.box.copy(), ArrayList(c.members)))
        var merged = true
        while (merged) {
            merged = false
            var i = 0
            while (i < pieces.size && !merged) {
                var j = i + 1
                while (j < pieces.size) {
                    if (sameLine(pieces[i].box, pieces[j].box, em)) {
                        pieces[i].box.add(pieces[j].box)
                        pieces[i].members.addAll(pieces[j].members)
                        pieces.removeAt(j)
                        merged = true
                    } else {
                        j++
                    }
                }
                i++
            }
        }
        // Nothing of the text is printed in the strip of the running head or foot: what is drawn there is the design of the page.
        val kept =
            pieces.filter { c ->
                c.members.size >= 2 && c.box.width >= 0.6f * em && c.box.height <= MAX_HEIGHT_EMS * em && c.box.centerY > MARGIN_STRIP * page.height &&
                    c.box.centerY < (1f - MARGIN_STRIP) * page.height
            }.sortedBy { it.box.top }
        if (kept.isEmpty()) return emptyList()
        // Then the steps of a calculation, set one under the other: one piece, so that their equal signs stay lined up.
        val groups = ArrayList<Box>()
        for (c in kept) {
            val last = groups.lastOrNull()
            val joins =
                last != null && c.box.top - last.bottom <= STACK_EMS * em && c.box.top >= last.top &&
                    min(c.box.right, last.right) - max(c.box.left, last.left) >= -3f * em && max(c.box.bottom, last.bottom) - last.top <= 0.45f * page.height
            if (joins && last != null) last.add(c.box) else groups.add(c.box.copy())
        }
        val out = ArrayList<Display>(groups.size)
        for (box in groups) {
            val after = slot(box, rows, page.height)
            val neighbour = rows.firstOrNull { it.index == after } ?: rows.firstOrNull { it.index > after }
            val size = neighbour?.size?.takeIf { abs(it - em) <= 0.35f * em } ?: em
            out.add(Display(after, clipOf(box, page, size, null)))
        }
        // The order in which they are put back among the lines.
        return out.sortedWith(compareBy<Display>({ it.after }, { it.clip.y }))
    }

    /** Two pieces of ink printed on one line: at the same height, and no further apart than the blanks of a calculation in columns. */
    private fun sameLine(a: Box, b: Box, em: Float): Boolean {
        val gap = max(a.left, b.left) - min(a.right, b.right)
        if (gap > ROW_GAP_EMS * em) return false
        val overlap = min(a.bottom, b.bottom) - max(a.top, b.top)
        return overlap >= 0.3f * min(a.height, b.height).coerceAtLeast(0.2f) || abs(a.centerY - b.centerY) <= 0.3f * em
    }

    /**
     * Where a formula on its own line goes among the lines of the page, which come in the order of the file: after the line that
     * stands closest above it, or, at the top of a page, before the one closest under it. Running heads and feet, which a file
     * often writes last, are no neighbours. -1 puts it before the first line.
     */
    private fun slot(box: Box, rows: List<Row>, pageHeight: Float): Int {
        val center = box.centerY
        val inPage = rows.filter { it.centerY > 0.07f * pageHeight && it.centerY < 0.93f * pageHeight }.ifEmpty { rows }
        var above: Row? = null
        for (row in inPage) {
            if (row.centerY > center) continue
            val best = above
            // Of several pieces of one printed line, the last in the file: the formula comes after the whole line.
            if (best == null || row.centerY > best.centerY + 1f || (abs(row.centerY - best.centerY) <= 1f && row.index > best.index)) above = row
        }
        above?.let { return it.index }
        var below: Row? = null
        for (row in inPage) {
            val best = below
            if (best == null || row.centerY < best.centerY - 1f || (abs(row.centerY - best.centerY) <= 1f && row.index < best.index)) below = row
        }
        return (below?.index ?: 0) - 1
    }

    private fun clipOf(box: Box, page: PdfPage, size: Float, baseline: Float?): PageClip {
        val padX = PAD_X_EMS * size
        val padY = PAD_Y_EMS * size
        val left = (box.left - padX).coerceAtLeast(0f)
        val top = (box.top - padY).coerceAtLeast(0f)
        val right = (box.right + padX).coerceAtMost(page.width)
        val bottom = (box.bottom + padY).coerceAtMost(page.height)
        return PageClip(
            page = page.number,
            x = left,
            y = top,
            width = (right - left).coerceAtLeast(0.5f),
            height = (bottom - top).coerceAtLeast(0.5f),
            textSize = size,
            descent = if (baseline == null) 0f else (bottom - baseline).coerceIn(0f, bottom - top),
        )
    }

    private const val PICTURE = 0
    private const val GRAPHIC = 1
    private const val RULE_H = 2
    private const val RULE_V = 3
    private const val BLOCK = 4

    /** Ink is dark: lighter than this (0 black, 100 white) a shape is a tint, a shadow or a knock-out. */
    private const val INK_TONE = 62

    /** A shape longer than this many text sizes is not a character. */
    private const val GLYPH_EMS = 5f

    /** Shapes closer than this, in text sizes, are parts of one formula: the blank around an equal sign, the bar of a fraction. */
    private const val GAP_X_EMS = 0.75f
    private const val GAP_Y_EMS = 0.35f

    /** How far above and under its baseline a line reaches, in sizes of its text: exponents above, indices and fraction feet under. */
    private const val BAND_ABOVE = 1.05f
    private const val BAND_BELOW = 0.45f

    private const val SLACK_EMS = 0.3f
    private const val NEAR_EMS = 2.5f
    private const val TALL_EMS = 4.5f
    private const val STACK_EMS = 1.1f
    private const val ROW_GAP_EMS = 3.5f
    private const val MARGIN_STRIP = 0.06f
    private const val MAX_HEIGHT_EMS = 16f
    private const val ZONE_X_EMS = 1.5f
    private const val ZONE_Y_EMS = 1.2f
    private const val PAD_X_EMS = 0.14f
    private const val PAD_Y_EMS = 0.2f
}
