package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.CELL_BREAK
import io.github.benidrissa.lectio.model.PageClip
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfShapes
import io.github.benidrissa.lectio.model.PdfTextLine
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The tables of a PDF page, found from what the page draws. A table is a grid: the boxes of its cells (a tint or an outline for
 * each), or rules that cross, or rules across the page with the columns of the text between them. The text of a row comes from the
 * file as one line with wide blanks, or as several lines; each piece of it goes to the cell it is printed in, and the table comes
 * back as rows of cells.
 *
 * A table is rebuilt only when its grid leaves no doubt. When its cells hold what text cannot say (formulas drawn as shapes,
 * pictures) or when the pieces of text do not fit the grid, it is shown as the piece of the page it is printed on, like a figure:
 * a picture of a table is never wrong, a table rebuilt wrongly is.
 */
internal object PdfTables {
    class Table(
        /** The piece of the page the table is printed on. */
        val clip: PageClip,
        /** Its rows, each with the same number of cells; empty when the table is shown as a [picture]. */
        val rows: List<List<String>>,
        /** The lines of the page that are its text: they leave the flow of the page. */
        val lines: IntArray,
        /** Where it stands among the lines of the page: at the first of its lines, or after line [after] when it has none. */
        val after: Int,
        /** Shown as the piece of the page: its cells hold drawings, or its text does not fit its grid. */
        val picture: Boolean,
        /**
         * The book shows it as a figure: the caption of a figure is printed inside its frame, or right over it. It is left to
         * the search for figures, and is not a table of the text.
         */
        val figure: Boolean = false,
        /** A label names it ("Table 2.1"). */
        val labelled: Boolean = false,
    )

    /** The tables of each page. [body] is the size of the running text of the document. */
    fun all(pages: List<PdfPage>, body: Float): List<List<Table>> {
        val furniture = furnitureOf(pages)
        return pages.map { page ->
            try {
                find(page, body.coerceIn(5f, 24f), furniture)
            } catch (e: RuntimeException) {
                emptyList()
            }
        }
    }

    /**
     * What the layout draws in the margins of page after page (the tabs of the chapters down the edge, a band at the head): the
     * boxes that come back at one place on many pages. They are no part of a table, even where one touches them.
     */
    private fun furnitureOf(pages: List<PdfPage>): Set<Long> {
        val counts = HashMap<Long, Int>()
        val seen = HashSet<Long>()
        for (page in pages) {
            val shapes = page.shapes
            if (shapes.size == 0 || shapes.crowded || !(page.width > 0f) || !(page.height > 0f)) continue
            seen.clear()
            for (i in 0 until shapes.size) {
                val kind = shapes.kinds[i]
                if (kind == PdfShapes.PICTURE || kind == PdfShapes.INK) continue
                // (Not the dots of a dotted rule; and not more places than a book of ornaments can have.)
                if (shapes.width(i) < MIN_FURNITURE && shapes.height(i) < MIN_FURNITURE) continue
                val key = placeOf(page, shapes.x(i), shapes.y(i), shapes.width(i), shapes.height(i)) ?: continue
                if (!seen.add(key)) continue
                if (counts.size < MAX_FURNITURE || counts.containsKey(key)) counts.merge(key, 1, Int::plus)
            }
        }
        val least = max(MIN_FURNITURE_PAGES, pages.size / 10)
        val out = HashSet<Long>()
        for ((key, count) in counts) if (count >= least) out.add(key)
        return out
    }

    /** The place of a box drawn in a margin of [page], to the nearest two points; null for a box that is not in a margin. */
    private fun placeOf(page: PdfPage, x: Float, y: Float, w: Float, h: Float): Long? {
        if (!x.isFinite() || !y.isFinite() || !w.isFinite() || !h.isFinite() || w < 0f || h < 0f) return null
        val side = MARGIN_SIDE * page.width
        val head = MARGIN_HEAD * page.height
        val inMargin = x + w <= side || x >= page.width - side || y + h <= head || y >= page.height - head
        if (!inMargin) return null

        fun part(v: Float): Long = (Math.round(v / 2f).toLong() and 0xFFFF)
        return (part(x) shl 48) or (part(y) shl 32) or (part(w) shl 16) or part(h)
    }

    private class Box(val left: Float, val top: Float, val right: Float, val bottom: Float, val tone: Int = -1, val joints: FloatArray = NO_JOINTS) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top

        fun touches(o: Box, d: Float): Boolean = left <= o.right + d && o.left <= right + d && top <= o.bottom + d && o.top <= bottom + d
    }

    /** A straight edge of the grid: [at] is its x (upright) or its y (level), [from] to [to] its extent the other way. */
    private class Edge(val at: Float, val from: Float, val to: Float)

    /** A piece of a line of text: what stands between two wide blanks. */
    private class Piece(val line: Int, val text: String, val left: Float, val right: Float, val top: Float, val bottom: Float) {
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f
    }

    private fun find(page: PdfPage, em: Float, furniture: Set<Long>): List<Table> {
        val shapes = page.shapes
        if (shapes.size == 0 || page.lines.isEmpty() || !(page.width > 0f) || !(page.height > 0f)) return emptyList()
        if (shapes.crowded) return emptyList()
        // A page that is a picture of itself (a scan) draws no grid: what its file adds over the picture is not a table.
        for (i in 0 until shapes.size) {
            if (shapes.kinds[i] == PdfShapes.PICTURE && shapes.width(i) >= WHOLE_PICTURE * page.width && shapes.height(i) >= WHOLE_PICTURE * page.height) return emptyList()
        }
        // What may be part of a grid: boxes the size of a cell, and rules.
        val parts = ArrayList<Box>()
        val level = ArrayList<Box>()
        for (i in 0 until shapes.size) {
            val kind = shapes.kinds[i]
            if (kind == PdfShapes.PICTURE || kind == PdfShapes.INK) continue
            val w = shapes.width(i)
            val h = shapes.height(i)
            if (!w.isFinite() || !h.isFinite() || w < 0f || h < 0f || !shapes.x(i).isFinite() || !shapes.y(i).isFinite()) continue
            if (w >= WHOLE * page.width && h >= WHOLE * page.height) continue
            if (furniture.isNotEmpty() && placeOf(page, shapes.x(i), shapes.y(i), w, h)?.let { it in furniture } == true) continue
            // What runs off the page (a band printed from edge to edge, the ground of an opening page) is the page's dress.
            if (shapes.x(i) < -BLEED || shapes.y(i) < -BLEED || shapes.x(i) + w > page.width + BLEED || shapes.y(i) + h > page.height + BLEED) continue
            val box = Box(shapes.x(i), shapes.y(i), shapes.x(i) + w, shapes.y(i) + h, shapes.tones[i].toInt())
            val rule = (h <= RULE && w >= em) || (w <= RULE && h >= em)
            val cell = w >= CELL_WIDTH_EMS * em && h >= CELL_HEIGHT_EMS * em
            if (!rule && !cell) continue
            parts.add(box)
            if (h <= RULE && w >= em) level.add(box)
        }
        // (A page hatched with thousands of strokes is a drawing; the search for grids would cost the square of their number.)
        if (parts.isEmpty() || parts.size > MAX_PARTS) return emptyList()
        // The pictures of the page: a grid drawn over a picture, or the text a file keeps under one, is the picture's own.
        val pictures = ArrayList<Box>()
        for (i in 0 until shapes.size) {
            if (shapes.kinds[i] != PdfShapes.PICTURE) continue
            val w = shapes.width(i)
            val h = shapes.height(i)
            if (!w.isFinite() || !h.isFinite() || !shapes.x(i).isFinite() || !shapes.y(i).isFinite()) continue
            pictures.add(Box(shapes.x(i), shapes.y(i), shapes.x(i) + w, shapes.y(i) + h))
        }
        val labels = page.lines.filter { sound(it) && TABLE_LABEL.containsMatchIn(it.text) }.map { Box(it.x, it.y, it.x + max(0f, it.width), it.y + max(0f, it.height)) }
        // The captions of figures ("Figure 2.7", "Schéma 3"): a frame with such a caption inside it is a figure, whatever it holds.
        val captions = page.lines.filter { sound(it) && PdfFigures.namesDrawing(it.text) }.map { Box(it.x, it.y, it.x + max(0f, it.width), it.y + max(0f, it.height)) }

        val found = ArrayList<Table>()
        val used = ArrayList<Box>()
        // The lines that the tables found so far hold: no other table takes them.
        val owned = HashSet<Int>()
        // The formulas that the page draws as shapes, sought once, and only when a grid asks for them.
        val math = lazy { PdfMath.find(page) }

        fun take(group: List<Box>): Boolean {
            val box = Box(group.minOf { it.left }, group.minOf { it.top }, group.maxOf { it.right }, group.maxOf { it.bottom })
            if (used.any { it.touches(box, 0f) }) return false
            // A panel that holds a table and more (a case study or an exercise in its box: some text, then a table): the table is
            // what is drawn inside the panel, when that leaves room in it for the rest. A panel is a box that holds other boxes.
            val whole = box.width * box.height
            // (A frame that holds the caption of a figure is that figure: nothing is sought inside it.)
            val named = captions.any { c -> (c.left + c.right) / 2f in box.left..box.right && (c.top + c.bottom) / 2f in box.top..box.bottom }
            // (The box of a column that the rules of the rows cross is a part of the grid: a panel holds boxes.)
            val panels =
                if (group.size > MAX_BOXES) emptyList() else group.filter { p -> p.width > RULE && p.height > RULE && group.count { it !== p && it.width > RULE && it.height > RULE && within(it, p) } >= MIN_PARTS }
            val inner = if (panels.isEmpty() || named) emptyList() else group.filter { p -> panels.none { it === p } }
            if (inner.size >= MIN_PARTS) {
                var any = false
                for (part in groups(inner, em).sortedByDescending { g -> (g.maxOf { it.right } - g.minOf { it.left }) * (g.maxOf { it.bottom } - g.minOf { it.top }) }) {
                    if (part.size < MIN_PARTS || box.height - (part.maxOf { it.bottom } - part.minOf { it.top }) < PANEL_MARGIN_EMS * em) continue
                    // (The rest of the panel must be text to read, two lines of sentences at least: the band of a header and the
                    // name of a group of rows over the grid are the table's own.)
                    val inside = Box(part.minOf { it.left }, part.minOf { it.top }, part.maxOf { it.right }, part.maxOf { it.bottom })
                    val prose =
                        page.lines.count { l ->
                            if (!sound(l) || l.text.isBlank()) return@count false
                            val cx = l.x + l.width / 2f
                            val cy = l.y + l.height / 2f
                            cx >= box.left && cx <= box.right && cy >= box.top && cy <= box.bottom && !(cx >= inside.left && cx <= inside.right && cy >= inside.top && cy <= inside.bottom) &&
                                TextUtil.wordCount(l.text) >= PROSE_WORDS
                        }
                    if (prose < 2) continue
                    if (take(part)) any = true
                }
                if (any) return true
            }
            val area = whole
            // Mostly under a picture: the words of that picture.
            if (area > 0f && pictures.any { p -> overlap(p, box) >= 0.6f * area }) return false
            val labelled = !named && labels.any { it.left <= box.right + LABEL_SIDE_EMS * em && it.right >= box.left - LABEL_SIDE_EMS * em && it.top <= box.bottom + LABEL_GAP_EMS * em && it.bottom >= box.top - LABEL_GAP_EMS * em }
            // (A grid that the code cannot read is left alone; the other tables of the page are kept.)
            val read =
                try {
                    fromGrid(page, group, em, labelled, owned, math)
                } catch (e: RuntimeException) {
                    null
                }
            val table = read?.let { Table(it.clip, it.rows, it.lines, it.after, it.picture, figure = named, labelled = labelled) } ?: return false
            found.add(table)
            for (i in table.lines) owned.add(i)
            used.add(Box(table.clip.x, table.clip.y, table.clip.x + table.clip.width, table.clip.y + table.clip.height))
            return true
        }
        // Boxes and rules that touch are one grid. The largest first: a small grid inside a table is part of it.
        for (group in groups(parts, em).sortedByDescending { g -> (g.maxOf { it.right } - g.minOf { it.left }) * (g.maxOf { it.bottom } - g.minOf { it.top }) }) take(group)
        // Rules across the text that do not touch one another (one over the table, one under its header, one at its foot, or
        // one under each row): the rules of one table have the same ends.
        for (family in families(joined(level), em).take(MAX_FAMILIES)) {
            val rules = trimmed(family, page, em)
            if (rules.size >= 3 && rules.last().top - rules.first().top >= 2f * em) take(rules)
        }
        return underCaptions(page, found.sortedBy { it.clip.y }, parts, em)
    }

    /**
     * What a book prints right under or over the caption of a figure ("Schéma 4.1"), with no running text between the two, is
     * that figure, however much its boxes look like the cells of a table: a chart of boxes, a diagram in columns. Such grids are
     * marked as figures. A table that a label names is a table wherever it stands.
     */
    private fun underCaptions(page: PdfPage, tables: List<Table>, parts: List<Box>, em: Float): List<Table> {
        if (tables.all { it.labelled || it.figure }) return tables
        val captions = page.lines.withIndex().filter { (_, l) -> l.text.isNotBlank() && sound(l) && PdfFigures.namesDrawing(l.text) }
        if (captions.isEmpty()) return tables
        val inTables = HashSet<Int>()
        for (t in tables) for (i in t.lines) inTables.add(i)
        // The boxes of a drawing: what is printed in one is a name in that drawing, not the text of the page.
        val small = parts.filter { it.height > RULE && it.width > RULE && it.width < DRAWING_BOX * page.width }.sortedBy { it.top }

        /** True when running text, or the label of a table, stands between [from] and [to] down the page. */
        fun parted(skip: Int, from: Float, to: Float, lead: Float): Boolean =
            page.lines.withIndex().any { (i, l) ->
                if (i == skip || i in inTables || l.text.isBlank() || !sound(l)) return@any false
                val cy = l.y + l.height / 2f
                val cx = l.x + l.width / 2f
                if (cy <= from || cy >= to) return@any false
                if (TABLE_LABEL.containsMatchIn(l.text)) return@any true
                // The lines right under a caption go on with it, or lead in to the figure.
                if (l.y - from <= lead) return@any false
                if (TextUtil.wordCount(l.text) < PROSE_WORDS) return@any false
                small.none { it.top <= cy && cx >= it.left && cx <= it.right && cy <= it.bottom }
            }
        return tables.map { t ->
            if (t.labelled || t.figure) return@map t
            val top = t.clip.y
            val bottom = t.clip.y + t.clip.height
            val right = t.clip.x + t.clip.width

            fun near(l: PdfTextLine) = min(l.x + l.width, right) - max(l.x, t.clip.x) > 0f || l.width >= WIDE_CAPTION * page.width
            // The nearest caption over the table, in its column or set across the page; failing that the nearest under it.
            val over = captions.filter { (_, l) -> l.y + l.height <= top + 1f && near(l) }.maxByOrNull { it.value.y }
            val under = captions.filter { (_, l) -> l.y >= bottom - 1f && near(l) }.minByOrNull { it.value.y }
            val named =
                (over != null && !parted(over.index, over.value.y + over.value.height, top, LEAD_EMS * em)) ||
                    (under != null && !parted(under.index, bottom, under.value.y, 0f))
            if (named) Table(t.clip, t.rows, t.lines, t.after, t.picture, figure = true, labelled = false) else t
        }
    }

    /** A line whose place on the page is known. */
    private fun sound(l: PdfTextLine): Boolean = l.x.isFinite() && l.y.isFinite() && l.width.isFinite() && l.height.isFinite() && l.width >= 0f && l.height >= 0f

    /**
     * The rules of [family] that rule a table: a rule of the layout drawn with the same ends (over a heading, under a boxed
     * exercise) is parted from the table by running text, or by a wide blank, and is left out at the head and at the foot.
     */
    private fun trimmed(family: List<Box>, page: PdfPage, em: Float): List<Box> {
        val rules = family.sortedBy { it.top }
        val left = rules.minOf { it.left }
        val right = rules.maxOf { it.right }

        /** True when what stands between two rules is running text (lines without wide blanks), or nothing over a wide blank. */
        fun apart(a: Box, b: Box): Boolean {
            var lines = 0
            var plain = 0
            var wide = 0
            var words = 0
            for (l in page.lines) {
                if (l.text.isBlank() || !sound(l)) continue
                val cy = l.y + l.height / 2f
                val cx = l.x + l.width / 2f
                if (cy <= a.bottom || cy >= b.top || cx < left || cx > right) continue
                lines++
                if (l.gaps.isEmpty()) plain++
                if (l.width >= BAND * (right - left) || TextUtil.wordCount(l.text) >= PROSE_WORDS) wide++
                words += TextUtil.wordCount(l.text)
            }
            if (lines == 0) return b.top - a.bottom > BLANK_EMS * em
            // (Running text fills the width of the rules or makes sentences; the cells of a narrow column, each on its line, do not.)
            return plain * 5 >= lines * 4 && wide * 2 >= lines && (lines >= 2 || words >= PROSE_WORDS) && words >= lines * WORDY
        }
        var from = 0
        var to = rules.size - 1
        while (to - from >= 2 && apart(rules[from], rules[from + 1])) from++
        while (to - from >= 2 && apart(rules[to - 1], rules[to])) to--
        return rules.subList(from, to + 1)
    }

    /**
     * True when [box] holds pieces of text that stand side by side on one printed line: the names of several columns in one
     * band, where a cell that spans columns holds one piece on each of its lines.
     */
    private fun sideBySide(box: Box, pieces: List<Piece>, em: Float): Boolean {
        val rows = HashSet<Int>()
        for (p in pieces) {
            if (p.centerX < box.left || p.centerX > box.right || p.centerY < box.top || p.centerY > box.bottom) continue
            if (!rows.add(Math.round(p.centerY / (0.5f * em)))) return true
        }
        return false
    }

    /**
     * Where the lines that part the columns start: the top of the run of upright edges that goes down to the foot of the grid.
     * (The ornaments of a band set over the table may draw short lines at the same place, higher up.)
     */
    private fun columnsFrom(upright: List<Edge>, xs: List<Float>, top: Float, bottom: Float, em: Float): Float {
        var best = bottom
        for (k in 1 until xs.size - 1) {
            var from = Float.NaN
            for (e in upright.filter { abs(it.at - xs[k]) <= SAME_LINE }.sortedByDescending { it.to }) {
                if (from.isNaN()) {
                    if (bottom - e.to > 2f * em) break
                    from = e.from
                } else if (e.to >= from - 2f * em) {
                    from = min(from, e.from)
                } else {
                    break
                }
            }
            if (!from.isNaN()) best = min(best, from)
        }
        return if (best >= bottom) top else best
    }

    /** True when [inner] lies in [outer] and is smaller: a rule or a box drawn inside a panel. */
    private fun within(inner: Box, outer: Box): Boolean {
        if (inner.left < outer.left - TOUCH || inner.right > outer.right + TOUCH || inner.top < outer.top - TOUCH || inner.bottom > outer.bottom + TOUCH) return false
        // (Not its own edge drawn again, nor the same box drawn twice.)
        val inside = inner.left > outer.left + MIN_GAP || inner.right < outer.right - MIN_GAP || inner.top > outer.top + MIN_GAP || inner.bottom < outer.bottom - MIN_GAP
        val crosses = (inner.height <= RULE && inner.top > outer.top + MIN_GAP && inner.bottom < outer.bottom - MIN_GAP) || (inner.width <= RULE && inner.left > outer.left + MIN_GAP && inner.right < outer.right - MIN_GAP)
        return if (inner.width <= RULE || inner.height <= RULE) crosses else inside
    }

    private fun overlap(a: Box, b: Box): Float {
        val w = min(a.right, b.right) - max(a.left, b.left)
        val h = min(a.bottom, b.bottom) - max(a.top, b.top)
        return if (w <= 0f || h <= 0f) 0f else w * h
    }

    /** Level rules drawn in pieces (one piece for each cell) put end to end: the rule they draw together. */
    private fun joined(rules: List<Box>): List<Box> {
        val out = ArrayList<Box>()
        for (r in rules.sortedWith(compareBy({ Math.round(it.top) }, { it.left }))) {
            val last = out.lastOrNull()
            if (last != null && abs(last.top - r.top) <= 1.5f && r.left <= last.right + TOUCH && abs(last.tone - r.tone) <= SAME_TONE) {
                // (Where two pieces meet is kept: a rule drawn cell by cell says where the columns part.)
                val joint = if (r.left >= last.right - TOUCH) last.joints + (last.right + r.left) / 2f else last.joints
                out[out.size - 1] = Box(last.left, min(last.top, r.top), max(last.right, r.right), max(last.bottom, r.bottom), last.tone, joint)
            } else {
                out.add(r)
            }
        }
        return out
    }

    /** The parts that touch one another, group by group. */
    private fun groups(parts: List<Box>, em: Float): List<List<Box>> {
        val n = parts.size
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
            while (b < n && parts[order[b]].left <= parts[i].right + TOUCH) {
                val j = order[b]
                if (parts[i].touches(parts[j], TOUCH) || stacked(parts[i], parts[j], em)) parent[root(i)] = root(j)
                b++
            }
        }
        val byRoot = LinkedHashMap<Int, ArrayList<Box>>()
        for (i in 0 until n) byRoot.getOrPut(root(i)) { ArrayList() }.add(parts[i])
        return byRoot.values.toList()
    }

    /**
     * Two boxes of the same width set one right over the other: the band of a header over the panel of its table, or two cells
     * of one column in a grid whose rows are drawn a little apart.
     */
    private fun stacked(a: Box, b: Box, em: Float): Boolean {
        if (abs(a.left - b.left) > 3f || abs(a.right - b.right) > 3f) return false
        val gap = max(a.top, b.top) - min(a.bottom, b.bottom)
        if (a.width >= RULES_WIDTH_EMS * em) return gap <= em
        return a.height > RULE && b.height > RULE && gap <= ROW_GAP_EMS * em
    }

    /** Level rules with the same ends, three or more, one under the other: the rules of one table. From the top of the page down. */
    private fun families(rules: List<Box>, em: Float): List<List<Box>> {
        val out = ArrayList<List<Box>>()
        // Rules that start at one place, then among them those that end at one place.
        val byLeft = rules.sortedBy { it.left }
        var i = 0
        while (i < byLeft.size) {
            var j = i + 1
            while (j < byLeft.size && byLeft[j].left - byLeft[i].left <= 3f) j++
            val byRight = byLeft.subList(i, j).sortedBy { it.right }
            var a = 0
            while (a < byRight.size) {
                var b = a + 1
                while (b < byRight.size && byRight[b].right - byRight[a].right <= 3f) b++
                // The rules of one table are drawn in one ink: a rule of the layout with the same ends (over a heading, under a
                // boxed exercise) is of another tone.
                val byTone = byRight.subList(a, b).sortedBy { it.tone }
                var t = 0
                while (t < byTone.size) {
                    var u = t + 1
                    while (u < byTone.size && byTone[u].tone - byTone[u - 1].tone <= SAME_TONE) u++
                    val family = byTone.subList(t, u).sortedBy { it.top }
                    if (family.size >= 3 && family[0].width >= RULES_WIDTH_EMS * em && family.last().top - family.first().top >= 2f * em) out.add(family)
                    t = u
                }
                a = b
            }
            i = j
        }
        return out.sortedBy { it.first().top }
    }

    /** The table that [parts] draw, with the text of the page printed in it; null when they are not the grid of a table. */
    private fun fromGrid(page: PdfPage, parts: List<Box>, em: Float, labelled: Boolean, owned: Set<Int>, math: Lazy<PdfMath.Found>): Table? {
        val left = parts.minOf { it.left }
        val top = parts.minOf { it.top }
        val right = parts.maxOf { it.right }
        val bottom = parts.maxOf { it.bottom }
        val width = right - left
        val height = bottom - top
        if (width < MIN_WIDTH_EMS * em || height < MIN_HEIGHT_EMS * em) return null
        if (width >= WHOLE * page.width && height >= WHOLE * page.height) return null

        // The lines of the grid: an edge that runs along half of the table or more, on one line.
        val upright = ArrayList<Edge>()
        val across = ArrayList<Edge>()
        for (p in parts) {
            if (p.height > RULE) {
                upright.add(Edge(p.left, p.top, p.bottom))
                upright.add(Edge(p.right, p.top, p.bottom))
            }
            if (p.width > RULE) {
                across.add(Edge(p.top, p.left, p.right))
                across.add(Edge(p.bottom, p.left, p.right))
            }
            if (p.width <= RULE) upright.add(Edge((p.left + p.right) / 2f, p.top, p.bottom))
            if (p.height <= RULE) across.add(Edge((p.top + p.bottom) / 2f, p.left, p.right))
        }
        var xs = boundaries(upright, height, left, right)
        var ys = boundaries(across, width, top, bottom)
        // Rules drawn in pieces, one for each cell: where the pieces of most rules meet, a column ends and the next starts.
        if (xs.size == 2) {
            val ruled = parts.filter { it.height <= RULE }
            val joints = ruled.flatMap { it.joints.toList() }.sorted()
            if (ruled.size >= 3 && joints.isNotEmpty()) {
                val bounds = ArrayList<Float>()
                var i = 0
                while (i < joints.size) {
                    var j = i + 1
                    while (j < joints.size && joints[j] - joints[i] <= SAME_LINE) j++
                    val at = joints[(i + j - 1) / 2]
                    if ((j - i) * 2 >= ruled.size && at - left > MIN_GAP && right - at > MIN_GAP) bounds.add(at)
                    i = j
                }
                if (bounds.isNotEmpty()) xs = listOf(left) + bounds + right
            }
        }
        // A grid that the page draws itself, columns and rows: no doubt that this is a table.
        val drawnGrid = xs.size >= 3 && ys.size >= 3
        // Less than that (a tinted panel, a band over it, a few rules): a table when a label says so ("Table 2.1") or when
        // several parts draw it and its text stands in columns.
        if (!drawnGrid && !labelled && parts.size < MIN_PARTS) return null

        // The text printed in the table, in pieces.
        val pieces = ArrayList<Piece>()
        val lines = ArrayList<Int>()
        for ((index, l) in page.lines.withIndex()) {
            if (!sound(l) || l.text.isBlank() || index in owned) continue
            val cy = l.y + max(0f, l.height) / 2f
            val cx = l.x + max(0f, l.width) / 2f
            if (cy < top - 1f || cy > bottom + 1f || cx < left - 1f || cx > right + 1f) continue
            // A line that runs out of the table on both sides is not in it: the table is drawn over the text.
            if (l.x < left - 2f * em && l.x + l.width > right + 2f * em) return null
            lines.add(index)
            var from = 0
            var x = l.x
            for (gap in l.gaps) {
                val at = gap.at.coerceIn(from, l.text.length)
                val text = l.text.substring(from, at).trim()
                if (text.isNotEmpty()) pieces.add(Piece(index, text, x, gap.left, l.y, l.y + max(0f, l.height)))
                from = at
                x = gap.right
            }
            val rest = l.text.substring(from).trim()
            if (rest.isNotEmpty()) pieces.add(Piece(index, rest, x, l.x + max(0f, l.width), l.y, l.y + max(0f, l.height)))
        }
        if (pieces.size > MAX_PIECES) return null
        val pad = 1.5f
        val clip =
            PageClip(
                page = page.number,
                x = (left - pad).coerceAtLeast(0f),
                y = (top - pad).coerceAtLeast(0f),
                width = min(page.width, right + pad) - (left - pad).coerceAtLeast(0f),
                height = min(page.height, bottom + pad) - (top - pad).coerceAtLeast(0f),
                textSize = em,
            )
        // Columns of running text set in a box (a case study on two columns) are not a table: unless a label names it, the
        // pieces must be the short contents of cells, not lines of sentences.
        val prose = pieces.count { TextUtil.wordCount(it.text) >= PROSE_WORDS }
        if (!labelled && !drawnGrid && pieces.isNotEmpty() && prose * 100 >= pieces.size * 35) return null
        // (In a drawn grid the sentences may all be those of one column, beside a column of names: the columns will tell. Such
        // a grid is not shown as a picture: a box of running text must stay text.)
        val sentences = !labelled && pieces.isNotEmpty() && prose * 100 >= pieces.size * 60
        // Cells that hold what text does not say (formulas drawn as shapes, pictures): the table is shown as it is printed.
        // (A drawing has names and a few words in its boxes; a panel of running text with boxes in it is not one.)
        val wordy = pieces.count { TextUtil.wordCount(it.text) >= WORDY } * 2 >= pieces.size
        // Boxes that lie across one another are the strokes of a drawing (a grid set on its corner, a chart): the cells of a table
        // stand side by side.
        val crossed = crossing(parts)
        val shown = (drawnGrid || labelled) && (lines.isNotEmpty() || drawnGrid) && !sentences
        val formulas = formulas(math.value, page, left, top, right, bottom, em)
        val drawn = shown && (drawnInCells(page, left, top, right, bottom, em) || formulas || ((labelled || !wordy) && (crossed || diagram(parts, xs, ys, em))))
        if (drawn) {
            // With the names of its columns, when they are printed over the grid.
            val header = if (drawnGrid) headerOver(page, top, left, right, xs, em, owned, lines) else null
            if (header != null) lines.addAll(header.lines)
            val y = if (header != null) (header.top - pad).coerceAtLeast(0f) else clip.y
            val piece = PageClip(clip.page, clip.x, y, clip.width, clip.y + clip.height - y, clip.textSize)
            return Table(piece, emptyList(), lines.sorted().toIntArray(), lines.minOrNull() ?: after(page, top), true)
        }
        // (A formula in a table that nothing lets us show as it is printed: the lines are left to the text, where formulas have
        // their place.)
        if (crossed || formulas || lines.size < 2 || pieces.size < MIN_PIECES) return null
        // How many lines of text each box of the grid holds: boxes full of lines are cards set side by side, not cells.
        val perLine = pieces.groupBy { it.line }

        // Without upright lines the columns are those of the text: the blanks that run down the table.
        val columnsDrawn = xs.size > 2
        if (!columnsDrawn) xs = columnsOf(pieces, left, right, em, labelled)
        // Without level lines between the rows (a panel, with or without a band for its header), the rows are the lines of the
        // text: there are many more of them than bands.
        // One band of the grid holds most of the printed rows, six of them and more: that band is the panel, not a row.
        val printed = pieces.map { Math.round(it.centerY / (0.5f * em)) }.distinct()
        var most = 0
        for (k in 1 until ys.size) most = max(most, printed.count { it * 0.5f * em >= ys[k - 1] && it * 0.5f * em < ys[k] })
        // Or the rules are those over the table, under its header and at its foot, and nothing draws the columns: two printed
        // rows and more to each band. (Rules under every row leave one printed row to a band, two where a cell goes on.)
        val headed = !columnsDrawn && most >= 2 && (ys.size - 1) * 2 <= printed.size
        val rowsDrawn = !(ys.size <= 2 || (most >= PANEL_ROWS && most * 2 >= printed.size) || headed)
        if (!rowsDrawn) ys = rowsOf(pieces, ys, top, bottom)
        val columns = xs.size - 1
        val rowCount = ys.size - 1
        if (columns < 2 || rowCount < 2 || rowCount.toLong() * columns > MAX_CELLS) return null

        // Each piece goes to the cell it is printed in.
        val cells = Array(rowCount) { Array(columns) { StringBuilder() } }
        val linesIn = Array(rowCount) { IntArray(columns) }
        var astray = 0
        // How many pieces each column holds, and how many of them are more than a few words.
        val piecesIn = IntArray(columns)
        val wordyIn = IntArray(columns)
        val linesOfRow = Array(rowCount) { HashSet<Int>() }
        // The boxes of the cells, smallest first: a piece printed in a cell that spans several columns or rows goes to the first
        // of them, where a reader looks for it.
        // (A box that holds other parts of the grid is a panel behind several cells, not a cell: its text stays where it is printed.)
        val boxes =
            parts.filter { it.width > RULE && it.height > RULE }.sortedBy { it.width * it.height }.let { all ->
                // (A small mark drawn in a cell, an icon beside its words, is not a part of the grid; a rule, however short, is.)
                // (A rule that runs across the box is a part of the grid; a short one inside it underlines a word.)
                fun mark(p: Box, b: Box): Boolean =
                    when {
                        p.width > RULE && p.height > RULE -> max(p.width, p.height) < ICON_EMS * em
                        p.height <= RULE -> p.width < ACROSS * b.width
                        else -> p.height < ACROSS * b.height
                    }
                if (all.size > MAX_BOXES) emptyList() else all.filter { b -> parts.none { p -> p !== b && !mark(p, b) && within(p, b) } && !sideBySide(b, pieces, em) }
            }
        // Two names of columns set close together come as one piece: it is cut between the words nearest to the line that
        // parts the columns.
        val fitted = ArrayList<Piece>(pieces.size)
        // Where the text of each column starts, for most of its cells: a piece that runs over a line is cut there.
        val starts = FloatArray(xs.size) { xs[it] }
        for (k in 1 until xs.size - 1) {
            val lefts = pieces.filter { it.left >= xs[k] - CROSS && it.right <= xs[k + 1] + CROSS }.map { it.left }.sorted()
            if (lefts.size >= 2) starts[k] = lefts[lefts.size / 2]
        }
        // (Not the text of a cell that spans the columns, a band across the table: it is one piece. Where the columns are drawn,
        // a piece alone on its printed line that runs over them is such a band too, whether a box is drawn for it or not.)
        val onLine = HashMap<Int, Int>()
        for (piece in pieces) onLine.merge(Math.round(piece.centerY / (0.5f * em)), 1, Int::plus)

        fun alone(piece: Piece): Boolean = onLine[Math.round(piece.centerY / (0.5f * em))] == 1

        // (Not on the first printed line of the table: there, one piece over several columns is their names, which the file
        // gave without a blank between them, and it is cut at the lines of the columns.)
        val firstLine = onLine.keys.minOrNull() ?: 0

        fun names(piece: Piece): Boolean = Math.round(piece.centerY / (0.5f * em)) == firstLine && alone(piece)

        fun cellOf(piece: Piece): Box? = boxes.firstOrNull { piece.centerX >= it.left && piece.centerX <= it.right && piece.centerY >= it.top && piece.centerY <= it.bottom }
        for (piece in pieces) {
            val box = if (columnsDrawn) cellOf(piece) else null
            if (!names(piece) && ((box != null && piece.left >= box.left - CROSS && piece.right <= box.right + CROSS) || (columnsDrawn && alone(piece)))) fitted.add(piece) else cut(piece, xs, starts, fitted)
        }
        // (By printed line, then from the left: an exponent set a little higher than its number comes after it.)
        for (piece in fitted.sortedWith(compareBy({ Math.round(it.centerY / (0.5f * em)) }, { it.left }))) {
            val box = cellOf(piece)
            // (Only where the grid itself is drawn: a panel that holds the whole table is not a cell.)
            val spans = box != null && (box.width < 0.98f * width || box.height < 0.98f * height)
            val band = columnsDrawn && box == null && alone(piece) && piece.left < xs[indexOf(xs, piece.centerX)] - CROSS
            val column = if (box != null && spans && columnsDrawn) indexOf(xs, box.left + MIN_GAP) else if (band) indexOf(xs, piece.left + MIN_GAP) else indexOf(xs, piece.centerX)
            val row = if (box != null && spans && rowsDrawn) indexOf(ys, box.top + MIN_GAP) else indexOf(ys, piece.centerY)
            // A piece that lies over two columns: the blank between two cells was too narrow to be seen, or this is no table.
            if (!(spans && columnsDrawn) && !(columnsDrawn && alone(piece))) {
                if (piece.left < xs[column] - CROSS && xs[column] - piece.left > 0.2f * (piece.right - piece.left)) astray++
                if (piece.right > xs[column + 1] + CROSS && piece.right - xs[column + 1] > 0.2f * (piece.right - piece.left)) astray++
            }
            join(cells[row][column], piece.text)
            linesIn[row][column]++
            piecesIn[column]++
            linesOfRow[row].add(piece.line)
            if (TextUtil.wordCount(piece.text) >= WORDY) wordyIn[column]++
        }
        // Running text set in columns inside a panel is not a table: where nothing names a table and the rows are those of the
        // text, one column at least holds what cells hold (names, numbers, a few words).
        if (!labelled && (!rowsDrawn || !drawnGrid || sentences)) {
            val judged = (0 until columns).filter { piecesIn[it] >= 3 }
            val wordyColumns = judged.count { wordyIn[it] * 2 >= piecesIn[it] }
            if (judged.isNotEmpty() && wordyColumns == judged.size) return null
            // Two columns of sentences on a tint that nothing rules (the outline of a chapter beside its aims) are no table either.
            if (!drawnGrid && wordyColumns >= 2) return null
        }
        // Cards: a good share of the boxes hold six lines and more each. A table has short cells, with a long one here and there.
        var filled = 0
        var crowded = 0
        for (r in 0 until rowCount) for (c in 0 until columns) {
            if (linesIn[r][c] == 0) continue
            filled++
            if (linesIn[r][c] >= CARD_LINES) crowded++
        }
        // Where the rows are those of the text, a printed line that starts no row (nothing in the first column) goes on the row
        // above: a cell whose words run over two lines.
        var unsure = false
        if (!rowsDrawn) {
            val firstColumn = (0 until columns).firstOrNull { c -> (0 until rowCount).any { cells[it][c].isNotEmpty() } } ?: 0
            // Some printed lines cannot be read either way: one piece under the first column alone (a first cell that goes on, or a
            // row with one cell?), or several pieces and none under the first column (cells that go on, or a row without its
            // name?). A few of those, and the rows are not known: such a table is shown as it is printed.
            var printedRows = 0
            var doubtful = 0
            for (r in 0 until rowCount) {
                val filledHere = cells[r].count { it.isNotEmpty() }
                if (filledHere == 0) continue
                printedRows++
                if (printedRows == 1) continue
                val named = cells[r][firstColumn].isNotEmpty()
                if ((named && filledHere == 1) || (!named && filledHere >= 2)) doubtful++
            }
            unsure = doubtful >= MIN_DOUBTFUL && doubtful * 10 >= printedRows
            var above = -1
            for (r in 0 until rowCount) {
                if (cells[r].none { it.isNotEmpty() }) continue
                if (above >= 0 && cells[r][firstColumn].isEmpty()) {
                    for (c in 0 until columns) {
                        if (cells[r][c].isEmpty()) continue
                        join(cells[above][c], cells[r][c].toString())
                        cells[r][c].setLength(0)
                    }
                } else {
                    above = r
                }
            }
        }
        if (filled > 0 && crowded * 10 >= filled * 4 && perLine.size >= CARD_LINES) return null
        // Rows and columns that hold nothing are the blank bands of the layout.
        var keptRows = (0 until rowCount).filter { r -> cells[r].any { it.isNotEmpty() } }
        // What stands at the head of the grid without being in its columns (the title of a chapter in a band set against the
        // table under it, the name of the table across its first band) is a title of the text, not a row: the table starts under
        // it. Such a row holds one piece of text, and stands over the lines that part the columns or runs across them.
        var gridTop = top
        val columnsFrom = if (columnsDrawn) columnsFrom(upright, xs, top, bottom, em) else top
        // (So does a band whose type is far larger than that of the table: the number and the name of a chapter.)
        val sizes = lines.map { page.lines[it].fontSize }.filter { it.isFinite() && it > 0f }.sorted()
        val usual = if (sizes.isEmpty()) em else sizes[sizes.size / 2]
        var titles = 0
        while (titles < keptRows.size - 2) {
            val r = keptRows[titles]
            if (linesOfRow[r].isEmpty()) break
            val large = linesOfRow[r].any { page.lines[it].fontSize >= TITLE_TYPE * usual }
            if (!large) {
                if (cells[r].count { it.isNotEmpty() } >= 2) break
                val over = columnsDrawn && ys[r + 1] <= columnsFrom + SAME_LINE
                val across = linesOfRow[r].any { page.lines[it].width >= BAND * width }
                if (!over && !across) break
            }
            titles++
        }
        if (titles > 0) {
            val kept = HashSet<Int>()
            for (r in keptRows.drop(titles)) kept.addAll(linesOfRow[r])
            for (r in keptRows.take(titles)) lines.removeAll(linesOfRow[r].filter { it !in kept })
            keptRows = keptRows.drop(titles)
            gridTop = ys[keptRows[0]]
        }
        val keptColumns = (0 until columns).filter { c -> keptRows.any { r -> cells[r][c].isNotEmpty() } }
        if (keptRows.size < 2 || keptColumns.size < 2) return null
        var rows = keptRows.map { r -> keptColumns.map { c -> clean(cells[r][c].toString()) } }
        // A grid of which most rows hold one cell is a list in a frame, not a table; a table that a label names, or whose grid
        // is drawn, may have such rows (a value that goes on over several lines), as long as some rows are rows.
        val full = rows.count { row -> row.count { it.isNotEmpty() } >= 2 }
        if (full < 2 || (full * 2 < rows.size && !drawnGrid && !labelled)) return null
        // Two boxes side by side with two lines of text each are a part of a diagram: a table that nothing names and whose grid is
        // not drawn has three rows at least.
        if (!drawnGrid && !labelled && full < MIN_PLAIN_ROWS) return null
        // A column of marks (the same bullet or box to tick on every line) or of numbers of items ("a.", "2)") beside one column
        // of text is a list in a frame.
        if (!labelled && keptColumns.size == 2) {
            for (c in 0..1) {
                val marks = rows.map { it[c] }.filter { it.isNotEmpty() }
                if (marks.size < rows.size - 1) continue
                val bullets = marks.all { m -> m.none { it.isLetterOrDigit() } } && marks.distinct().size <= 2
                val numbers = marks.all { ITEM_NUMBER.matches(it) }
                if (bullets || numbers) return null
            }
        }
        // Items numbered down one column and on down the next (1 to 4, then 5 to 8) are a list set in columns: its lines are
        // not rows. And a grid whose every box holds a letter or two is a plan or a diagram. Both are shown as printed.
        val first = rows.mapNotNull { itemNumber(it[0]) }
        val second = rows.mapNotNull { itemNumber(it[1]) }
        val runsOn = first.size >= 2 && second.size >= 2 && first.zipWithNext().all { (a, b) -> b > a } && second.zipWithNext().all { (a, b) -> b > a } && second.first() > first.last()
        val short = rows.all { row -> row.all { cell -> cell.count { it.isLetterOrDigit() } <= 2 } }
        val filledCells = rows.sumOf { row -> row.count { it.isNotEmpty() } }
        val letters = !labelled && short && rows.sumOf { row -> row.count { cell -> cell.any { it.isLetter() } } } * 2 >= filledCells
        // Or each of the two columns is a numbered list of its own (an outline set in two columns).
        val listed = (0..1).all { c ->
            val filledHere = rows.map { it[c] }.filter { it.isNotEmpty() }
            val numbered = filledHere.count { itemNumber(it) != null }
            numbered >= 3 && numbered * 5 >= filledHere.size * 3
        }
        if (runsOn || letters || listed) unsure = true
        // The names of the columns printed right over the grid, outside it: the first row of the table.
        val header = headerOver(page, top, left, right, xs, em, owned, lines)
        var clipTop = gridTop
        if (header != null && gridTop == top) {
            val named = keptColumns.map { c -> clean(header.cells[c].toString()) }
            // (A name over a column that the table does not keep would be lost: those lines are then left in the text.)
            val orphan = (0 until columns).any { it !in keptColumns && header.cells[it].isNotEmpty() }
            if (named.count { it.isNotEmpty() } >= 2 && !orphan) {
                rows = listOf(named) + rows
                lines.addAll(header.lines)
                clipTop = header.top
            }
        }
        val longest = rows.maxOf { row -> row.maxOf { it.length } }
        // Cells full of paragraphs: boxes of text set side by side. They are read as text.
        if (longest > MAX_CELL) return null

        val picture = astray * 10 > pieces.size || unsure
        // Text that does not fit a grid nobody drew is not a table at all.
        if (picture && !drawnGrid && !labelled) return null
        val whole = if (clipTop != top) PageClip(clip.page, clip.x, (clipTop - pad).coerceAtLeast(0f), clip.width, clip.y + clip.height - (clipTop - pad).coerceAtLeast(0f), clip.textSize) else clip
        return Table(whole, if (picture) emptyList() else rows, lines.sorted().toIntArray(), lines.min(), picture)
    }

    /**
     * Adds [text] to what a cell holds already: after a blank when it goes on a sentence (it starts in lower case), on a line of
     * its own otherwise (the next item of a list set in a cell, a second name).
     */
    private fun join(cell: StringBuilder, text: String) {
        if (text.isEmpty()) return
        if (cell.isNotEmpty()) cell.append(if (text[0].isLowerCase() || cell.last() == ',' || cell.last() == '-') ' ' else CELL_BREAK)
        cell.append(text)
    }

    /** The text of a cell, cleaned line by line: the breaks between its lines are kept. */
    private fun clean(text: String): String = text.split(CELL_BREAK).map { TextUtil.collapse(TextUtil.stripClips(it)) }.filter { it.isNotEmpty() }.joinToString(CELL_BREAK.toString())

    /**
     * Puts [piece] in [out], cut in two or more when it lies over several columns: at the blank between two words nearest to
     * the line that parts them, the letters taken as of one width.
     */
    private fun cut(piece: Piece, xs: List<Float>, starts: FloatArray, out: MutableList<Piece>) {
        val width = piece.right - piece.left
        if (width <= 0f || piece.text.length < 3) {
            out.add(piece)
            return
        }
        var from = 0
        var left = piece.left
        for (k in 1 until xs.size - 1) {
            val at = xs[k]
            if (at <= left + CROSS || at >= piece.right - CROSS) continue
            // Enough of the piece on each side of the line for both to be text.
            if (at - left < 0.15f * width || piece.right - at < 0.15f * width) continue
            // The words of the next column start where that column's text starts, which may be well after the line.
            val start = if (starts[k] > at && starts[k] < piece.right - CROSS) starts[k] else at
            if (from >= piece.text.length - 2) break
            val guess = ((start - piece.left) / width * piece.text.length).toInt().coerceIn(from + 1, piece.text.length - 1)
            var best = -1
            for (i in from + 1 until piece.text.length - 1) {
                // (Any blank: a file may set a no-break space between two words.)
                if (!piece.text[i].isWhitespace() && piece.text[i] != '\u00A0' && piece.text[i] != '\u202F') continue
                if (best < 0 || kotlin.math.abs(i - guess) < kotlin.math.abs(best - guess)) best = i
            }
            if (best < 0 || kotlin.math.abs(best - guess) > max(3, piece.text.length / 5)) continue
            val text = piece.text.substring(from, best).trim()
            if (text.isNotEmpty()) out.add(Piece(piece.line, text, left, at - 1f, piece.top, piece.bottom))
            from = best + 1
            left = at + 1f
        }
        val rest = piece.text.substring(from).trim()
        if (rest.isNotEmpty()) out.add(if (from == 0) piece else Piece(piece.line, rest, left, piece.right, piece.top, piece.bottom))
    }

    private class Header(val cells: Array<StringBuilder>, val lines: List<Int>, val top: Float)

    /**
     * The names of the columns when the page prints them over the grid and not in it: the lines right above the table whose
     * pieces stand each in one column, two of them or more. Null when there is none.
     */
    private fun headerOver(page: PdfPage, top: Float, left: Float, right: Float, xs: List<Float>, em: Float, owned: Set<Int>, mine: List<Int>): Header? {
        val columns = xs.size - 1
        val cells = Array(columns) { StringBuilder() }
        val taken = ArrayList<Int>()
        var edge = top
        var highest = top
        // From the grid upwards, line by line, while the lines are names of columns.
        for (round in 0 until MAX_HEADER_LINES) {
            var best = -1
            for ((index, l) in page.lines.withIndex()) {
                // (Not a line of another table, nor one this table holds already, nor a label: "Table 3" is a caption.)
                if (index in taken || index in owned || index in mine || !sound(l) || l.text.isBlank()) continue
                if (TABLE_LABEL.containsMatchIn(l.text) || PdfFigures.namesDrawing(l.text)) continue
                val bottom = l.y + max(0f, l.height)
                if (bottom > edge + 1f || edge - bottom > HEADER_GAP_EMS * em) continue
                if (l.x < left - em || l.x + l.width > right + em) continue
                if (best < 0 || l.y > page.lines[best].y) best = index
            }
            if (best < 0) break
            // Every line of that printed row.
            val y = page.lines[best].y
            val row =
                page.lines.withIndex().filter { (index, l) ->
                    index !in taken && index !in owned && index !in mine && sound(l) && abs(l.y - y) <= 0.5f * em && l.x >= left - em && l.x + l.width <= right + em && l.text.isNotBlank() &&
                        !TABLE_LABEL.containsMatchIn(l.text) && !PdfFigures.namesDrawing(l.text)
                }
            val placed = ArrayList<Pair<Int, String>>()
            var fits = true
            for ((_, l) in row) {
                var from = 0
                var x = l.x
                val ends = l.gaps.map { Triple(it.at.coerceIn(0, l.text.length), it.left, it.right) } + Triple(l.text.length, l.x + max(0f, l.width), 0f)
                for ((at, pieceRight, next) in ends) {
                    val text = l.text.substring(from.coerceAtMost(at), at).trim()
                    if (text.isNotEmpty()) {
                        val column = indexOf(xs, (x + pieceRight) / 2f)
                        // A name of a column stands within its column.
                        if (x < xs[column] - CROSS || pieceRight > xs[column + 1] + CROSS) fits = false
                        placed.add(column to text)
                    }
                    from = at
                    x = next
                }
            }
            if (!fits || placed.map { it.first }.distinct().size < 2 || placed.sumOf { it.second.length } > MAX_HEADER_CHARS) break
            // Lines read from the grid upwards: what was read before stands under what is read now.
            for ((column, text) in placed) {
                val cell = cells[column]
                if (cell.isNotEmpty()) cell.insert(0, ' ')
                cell.insert(0, text)
            }
            for ((index, _) in row) taken.add(index)
            edge = y
            highest = min(highest, row.minOf { it.value.y })
        }
        return if (taken.isEmpty()) null else Header(cells, taken, highest)
    }

    /** Where a table without lines of text stands among the lines of the page: after the last line printed above it. */
    private fun after(page: PdfPage, top: Float): Int {
        var best = -1
        for ((i, l) in page.lines.withIndex()) if (l.y.isFinite() && l.y + max(0f, l.height) <= top + 1f) best = i
        return best + 1
    }

    /** "a.", "12)", "(b)": the number of an item of a list, alone in its cell. */
    private val ITEM_NUMBER = Regex("^\\(?[0-9A-Za-z]{1,3}[.)]$")

    /** The number that opens an item ("3. ...", "b) ..."): its value, letters counted from 1; null when the text opens with none. */
    private fun itemNumber(text: String): Int? {
        val m = ITEM_START.find(text) ?: return null
        val value = m.groupValues[1]
        return value.toIntOrNull() ?: if (value.length == 1) value[0].lowercaseChar() - 'a' + 1 else null
    }

    private val ITEM_START = Regex("^\\(?(\\d{1,3}|[A-Za-z])[.)]\\s")

    /** "Table 3.2", "TABLEAU IV", "Tab. 2": the word, then its number. ("Tableaux de bord" is no label: a letter follows the word.) */
    private val TABLE_LABEL = Regex("^(table|tableau|tab\\.)(?![\\p{L}])[\\s\\u00A0\\u202F]*(\\d|[A-Z][.\\-]?\\d|[IVX]{1,5}\\b)", RegexOption.IGNORE_CASE)

    /**
     * The lines of a grid among [edges] (their place, their extent the other way): the places where edges run along half of
     * [extent] or more, with the two sides of the table. Two lines that all but touch are one (the two edges of two cells).
     */
    private fun boundaries(edges: List<Edge>, extent: Float, first: Float, last: Float): List<Float> {
        val sorted = edges.sortedBy { it.at }
        val out = ArrayList<Float>()
        var i = 0
        while (i < sorted.size) {
            var j = i + 1
            while (j < sorted.size && sorted[j].at - sorted[j - 1].at <= SAME_LINE) j++
            // How much of the table the edges at this place run along, pieces that overlap counted once.
            val spans = sorted.subList(i, j).sortedBy { it.from }
            var covered = 0f
            var end = -Float.MAX_VALUE
            for (e in spans) {
                val from = max(e.from, end)
                if (e.to > from) covered += e.to - from
                end = max(end, e.to)
            }
            val at = (sorted[i].at + sorted[j - 1].at) / 2f
            if (covered >= HALF * extent) out.add(at)
            i = j
        }
        if (out.isEmpty() || out[0] - first > SAME_LINE) out.add(0, first)
        if (last - out[out.size - 1] > SAME_LINE) out.add(last)
        // Lines closer than a letter is wide are one line drawn twice.
        val merged = ArrayList<Float>()
        for (at in out) if (merged.isEmpty() || at - merged[merged.size - 1] > MIN_GAP) merged.add(at)
        return merged
    }

    /**
     * The columns of a table without upright lines: the bands of blank that run down nearly all of its rows, with text on both
     * sides of them.
     */
    private fun columnsOf(pieces: List<Piece>, left: Float, right: Float, em: Float, labelled: Boolean): List<Float> {
        // The printed rows: pieces that stand level, whether the file gave them as one line or as several.
        val rows = pieces.groupBy { Math.round(it.centerY / (0.6f * em)) }.values.toList()
        if (rows.size < 2) return listOf(left, right)
        val marks = (pieces.flatMap { listOf(it.left, it.right) } + left + right).filter { it >= left && it <= right }.distinct().sorted()
        val out = arrayListOf(left)
        // Between two marks nothing starts or ends: the rows that print something there are the same all along.
        var bandStart = Float.NaN
        var bandEnd = Float.NaN

        fun close() {
            if (bandStart.isNaN()) return
            val middle = (bandStart + bandEnd) / 2f
            val wide = bandEnd - bandStart >= 0.5f * em
            val inside = middle - out[out.size - 1] >= 1.5f * em && right - middle >= 1.5f * em
            if (wide && inside) {
                var both = 0
                for (row in rows) if (row.any { it.right <= middle + 1f } && row.any { it.left >= middle - 1f }) both++
                // In a table that a label names, a column may be empty in most rows (a value that goes on over several lines).
                if (both * 2 >= rows.size || (labelled && both >= 3 && both * 8 >= rows.size)) out.add(middle)
            }
            bandStart = Float.NaN
        }
        for (k in 0 until marks.size - 1) {
            val from = marks[k]
            val to = marks[k + 1]
            if (to - from < 0.01f) continue
            val middle = (from + to) / 2f
            var covered = 0
            for (row in rows) if (row.any { it.left < middle && it.right > middle }) covered++
            if (covered * 100 <= rows.size * 8) {
                if (bandStart.isNaN()) bandStart = from
                bandEnd = to
            } else {
                close()
            }
        }
        close()
        out.add(right)
        return out
    }

    /** The rows of a table whose rows are not ruled: one for each line of the text, within the bands the rules give. */
    private fun rowsOf(pieces: List<Piece>, ruled: List<Float>, top: Float, bottom: Float): List<Float> {
        val centers = pieces.groupBy { it.line }.map { (_, row) -> Triple(row.minOf { it.top }, row.maxOf { it.bottom }, row) }.sortedBy { it.first }
        val out = arrayListOf(top)
        var previousBottom = Float.NaN
        for ((lineTop, lineBottom, _) in centers) {
            // Pieces of one printed row that came as several lines stand level: no boundary between them.
            if (!previousBottom.isNaN() && lineTop < previousBottom - 0.3f * (lineBottom - lineTop)) {
                previousBottom = max(previousBottom, lineBottom)
                continue
            }
            if (!previousBottom.isNaN()) out.add((previousBottom + lineTop) / 2f)
            previousBottom = lineBottom
        }
        out.add(bottom)
        // The rules that were there stay: a line of the grid falls on the nearest boundary.
        for (at in ruled) if (out.none { abs(it - at) <= MIN_GAP }) out.add(at)
        out.sort()
        return out
    }

    /**
     * True when formulas that the page draws as shapes (see [PdfMath]) stand in the cells of the grid: what text cannot say.
     * Only those set inside a printed row count, and as tall as a letter: the rules of the grid itself, a dash, or the pictogram
     * beside the title of a band are not formulas.
     */
    private fun formulas(math: PdfMath.Found, page: PdfPage, left: Float, top: Float, right: Float, bottom: Float, em: Float): Boolean {
        if (math.inline.isEmpty()) return false
        var count = 0
        for (piece in math.inline) {
            val clip = piece.clip
            if (clip.height < 0.5f * em || clip.width < 0.3f * em) continue
            val cx = clip.x + clip.width / 2f
            val cy = clip.y + clip.height / 2f
            if (cx < left || cx > right || cy < top || cy > bottom) continue
            if (page.lines.getOrNull(piece.line)?.gaps?.isNotEmpty() == true) count++
        }
        return count >= MIN_FORMULAS
    }

    /**
     * True when boxes of [parts] lie askew across one another, neither inside the other nor right across it: three such pairs
     * and more, among a fifth of the boxes. The bounds of slanted strokes do that; the cells of a table share edges and no more.
     */
    private fun crossing(parts: List<Box>): Boolean {
        val boxes = parts.filter { it.width > RULE && it.height > RULE }
        if (boxes.size < 3 || boxes.size > MAX_BOXES) return false
        val sorted = boxes.sortedBy { it.left }
        var pairs = 0
        for (i in sorted.indices) {
            val a = sorted[i]
            var j = i + 1
            while (j < sorted.size && sorted[j].left < a.right - CROSS) {
                val b = sorted[j]
                j++
                if (min(a.bottom, b.bottom) - max(a.top, b.top) <= CROSS) continue
                // One inside the other is a cell in its panel.
                val aInB = a.left >= b.left - TOUCH && a.right <= b.right + TOUCH && a.top >= b.top - TOUCH && a.bottom <= b.bottom + TOUCH
                val bInA = b.left >= a.left - TOUCH && b.right <= a.right + TOUCH && b.top >= a.top - TOUCH && b.bottom <= a.bottom + TOUCH
                if (aInB || bInA) continue
                // The band of a row laid over the box of a column is how some grids are drawn: one runs right across the other.
                val aOverB = a.left <= b.left + TOUCH && a.right >= b.right - TOUCH && b.top <= a.top + TOUCH && b.bottom >= a.bottom - TOUCH
                val bOverA = b.left <= a.left + TOUCH && b.right >= a.right - TOUCH && a.top <= b.top + TOUCH && a.bottom >= b.bottom - TOUCH
                if (!aOverB && !bOverA) pairs++
            }
        }
        return pairs >= MIN_CROSSING && pairs * 5 >= boxes.size
    }

    /**
     * True when the grid holds a drawing (a flow chart in its lanes): boxes that stand on no line of the grid, where the boxes
     * of a table (its cells, the bands of its headers, the labels of its rows) stand on its lines or right inside them.
     */
    private fun diagram(parts: List<Box>, xs: List<Float>, ys: List<Float>, em: Float): Boolean {
        val reach = 0.8f * em

        fun on(lines: List<Float>, at: Float) = lines.any { abs(it - at) <= reach }
        var boxes = 0
        var stray = 0
        for (p in parts) {
            if (p.width <= RULE || p.height <= RULE) continue
            boxes++
            if (!(on(xs, p.left) || on(xs, p.right)) || !(on(ys, p.top) || on(ys, p.bottom))) stray++
        }
        return stray >= MIN_STRAY && stray * 10 >= boxes * 3
    }

    private fun indexOf(bounds: List<Float>, at: Float): Int {
        for (k in 1 until bounds.size) if (at < bounds[k]) return k - 1
        return bounds.size - 2
    }

    /**
     * True when the cells hold what text does not say: the glyphs of formulas drawn as shapes, or pictures. The edges of the
     * cells themselves are long; a letter of a formula is small, dark and not straight.
     */
    private fun drawnInCells(page: PdfPage, left: Float, top: Float, right: Float, bottom: Float, em: Float): Boolean {
        val shapes = page.shapes
        var glyphs = 0
        for (i in 0 until shapes.size) {
            val w = shapes.width(i)
            val h = shapes.height(i)
            val cx = shapes.x(i) + w / 2f
            val cy = shapes.y(i) + h / 2f
            if (cx < left || cx > right || cy < top || cy > bottom) continue
            when (shapes.kinds[i]) {
                PdfShapes.PICTURE -> if (max(w, h) >= MIN_PICTURE && !(w >= WHOLE * page.width && h >= WHOLE * page.height)) return true
                PdfShapes.PATH -> if (max(w, h) <= GLYPH_EMS * em && max(w, h) >= 1f && shapes.tones[i] <= INK_TONE) glyphs++
                else -> Unit
            }
        }
        return glyphs >= MIN_GLYPHS
    }

    private const val WHOLE = 0.95f

    /** A picture that covers this share of the page makes it a picture of itself (as the search for figures takes it). */
    private const val WHOLE_PICTURE = 0.9f
    private val NO_JOINTS = FloatArray(0)

    /** A rule is this thin, in points. */
    private const val RULE = 2f

    /** The smallest box that may be a cell, in sizes of the type; the least width of a rule that may rule a table alone. */
    private const val CELL_WIDTH_EMS = 1.5f
    private const val CELL_HEIGHT_EMS = 0.8f
    private const val RULES_WIDTH_EMS = 8f

    /** Parts closer than this, in points, touch. */
    private const val TOUCH = 2f

    /** The fewest parts that draw a grid, and the fewest pieces of text that fill a table. */
    private const val MIN_PARTS = 2
    private const val MIN_PLAIN_ROWS = 3

    /** A panel with this much room, in sizes of the type, over or under the grid drawn in it holds more than a table. */
    private const val PANEL_MARGIN_EMS = 5f


    /** Under a caption, the lines this close to it, in sizes of the type, go with it; a box narrower than this share of the page is a box of a drawing. */
    private const val LEAD_EMS = 3.5f
    private const val DRAWING_BOX = 0.45f
    private const val WIDE_CAPTION = 0.4f

    /** This many boxes off the lines of a grid, and three in ten of its boxes, make a drawing of it. */
    private const val MIN_STRAY = 4
    private const val MIN_PIECES = 4

    /** The smallest table, in sizes of the type. */
    private const val MIN_WIDTH_EMS = 6f
    private const val MIN_HEIGHT_EMS = 2f

    /** Edges closer than this are on one line; lines of the grid closer than [MIN_GAP] are one line. */
    private const val SAME_LINE = 2.5f
    private const val MIN_GAP = 4f

    /** A line of the grid runs along this share of the table. */
    private const val HALF = 0.5f

    /** How far over the line between two columns, in points, a piece of text may lie. */
    private const val CROSS = 3f

    /** A cell with more characters than this holds paragraphs. */
    private const val MAX_CELL = 1500

    /** Past this many boxes in one grid, the merged cells are not sought: the work grows with the square of their number. */
    private const val MAX_BOXES = 600

    /** The most parts of grids on one page, pieces of text in one grid, cells in one table, and families of rules tried. */
    private const val MAX_PARTS = 3000
    private const val MAX_PIECES = 1500
    private const val MAX_CELLS = 20000L
    private const val MAX_FAMILIES = 40

    /** A box smaller than this, in sizes of the type, is a mark in a cell; this many pairs of boxes across one another make a drawing. */
    private const val ICON_EMS = 2.5f

    /** A rule that runs along this share of a box crosses it. */
    private const val ACROSS = 0.8f
    private const val MIN_CROSSING = 3
    private const val MIN_FORMULAS = 1

    /** The cells of two rows drawn apart are no farther from one another than this, in sizes of the type. */
    private const val ROW_GAP_EMS = 0.6f

    /** This many printed lines that may or may not start a row, and one line in ten, leave the rows of a table unknown. */
    private const val MIN_DOUBTFUL = 2

    /** A shape that runs this far off the page, in points, bleeds; rules of one table differ by no more than this in tone. */
    private const val BLEED = 2f
    private const val SAME_TONE = 8

    /** Rules with nothing between them over this height, in sizes of the type, do not rule one table. */
    private const val BLANK_EMS = 8f

    /** What repeats in the margins is sought among shapes of this size at least, and at this many places at most. */
    private const val MIN_FURNITURE = 6f
    private const val MAX_FURNITURE = 200_000


    /** A piece of this many words is a line of a sentence. */
    private const val PROSE_WORDS = 7

    /** A piece of this many words is more than a name in a drawing. */
    private const val WORDY = 5

    /** A line of text this wide, as a share of the table, runs across its columns. */
    private const val BAND = 0.6f

    /** A row at the head of a grid with a line set this much larger than the type of the table is a title. */
    private const val TITLE_TYPE = 1.6f

    /** What the layout draws on this many pages at least, within this share of the page from its edges, is no part of a table. */
    private const val MIN_FURNITURE_PAGES = 4
    private const val MARGIN_SIDE = 0.08f
    private const val MARGIN_HEAD = 0.06f

    /** A band of a grid that holds this many printed rows is a panel with a table in it, not a row. */
    private const val PANEL_ROWS = 6

    /** A box of a grid with this many lines of text is a card, not a cell. */
    private const val CARD_LINES = 6

    /** The names of the columns stand this close over the grid, in sizes of the type, on this many lines at most. */
    private const val HEADER_GAP_EMS = 1.6f
    private const val MAX_HEADER_LINES = 3
    private const val MAX_HEADER_CHARS = 240

    /** How far from a table its label may stand, in sizes of the type: beside it in a margin, or over or under it. */
    private const val LABEL_SIDE_EMS = 9f
    private const val LABEL_GAP_EMS = 4f

    private const val INK_TONE = 62
    private const val GLYPH_EMS = 1.2f
    private const val MIN_GLYPHS = 4
    private const val MIN_PICTURE = 12f
}
