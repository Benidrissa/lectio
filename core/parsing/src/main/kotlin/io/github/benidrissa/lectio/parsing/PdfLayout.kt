package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.PageClip
import io.github.benidrissa.lectio.model.PdfPage
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One line of a PDF page as the structurer works on it (text cleaned, geometry in points, origin at the top left). */
internal class Ln(
    val pageIdx: Int,
    val pageNo: Int,
    var text: String,
    var x: Float,
    val y: Float,
    var w: Float,
    val h: Float,
    val size: Float,
    val bold: Boolean,
    val italic: Boolean,
    /** Set in a fixed-width font: a line of program code, unless the whole document is typed that way. */
    var mono: Boolean = false,
) {
    val right: Float get() = x + w
    val bottom: Float get() = y + h
    var dropped = false

    /** Set on a line that stands for a whole table: rows separated by newlines, cells by tabs. */
    var tableText: String? = null

    /** For a table found from the grid the page draws: the piece of the page it is printed on. */
    var tableClip: PageClip? = null
    var footnote = false
    var footnoteStart = false

    /** The stream (column or run of full-width lines) the line belongs to, set once the page is laid out. */
    var streamId = -1

    /** The extracted text began with a blank or an unmapped character: often a bullet whose glyph has no Unicode value. */
    var leadBlank = false

    /** The pieces of the page shown in this line, one for each [TextUtil.CLIP] of [text], in the same order. */
    var clips: List<PageClip> = emptyList()

    /** A formula that the page draws on a line of its own: the line is nothing but its place. */
    var display = false

    /** A figure of the page: the line is nothing but its place, and this the piece of the page that is shown. */
    var figure: PageClip? = null

    /** The lines of the figure's caption: they left the flow of the page and travel with the figure. */
    var captionLines: List<Ln> = emptyList()

    /** The caption is printed above the figure: it is read before it. */
    var captionFirst = false

    /** The first line of a caption that has no figure on its page: [captionLines] are its lines, this one included. */
    var captionOnly = false

    /** A line of a scanned page laid out from its picture (see [PageCut]): what it is was settled there. */
    var laidOut = false

    /** On such a page: the line opens a block; it never goes on from the line before. */
    var opens = false

    /** On such a page: the line is a block by itself (pieces of the page set side by side). */
    var apart = false

    /** On such a page: the line goes on from the one before it, in the same block. */
    var joins = false
    val isTable: Boolean get() = tableText != null
    val words: Int by lazy(LazyThreadSafetyMode.NONE) { TextUtil.wordCount(text) }
}

internal enum class Listing { NONE, TOC, INDEX }

/** Lines that read as one flow: a column, or a stretch of full-width lines. Side streams are margin columns. */
internal class Stream(val id: Int, val lines: List<Ln>, val side: Boolean)

internal class Pg(val idx: Int, val number: Int, val width: Float, val height: Float, val lines: List<Ln>) {
    /** A scanned page laid out from its picture: its lines are in the order they are read, in one flow. */
    var laidOut = false
    var streams: List<Stream> = emptyList()
    var complex = false
    var listing = Listing.NONE
}

internal class PdfStats(val bodySize: Float, val pitch: Float) {
    /** The normal distance between two lines of [size] points. */
    fun pitchFor(size: Float): Float = pitch * (size / bodySize).coerceIn(0.7f, 3f)

    /**
     * Whether two font sizes are the same for the eye. Extractors round sizes to whole points, so a 9.5 pt text comes out as a
     * mix of 9 and 10 from one line to the next: a difference of one point is no difference.
     */
    fun same(a: Float, b: Float): Boolean = abs(a - b) <= maxOf(1.1f, 0.08f * maxOf(a, b))

    fun isBody(size: Float): Boolean = same(size, bodySize)
}

/** Page-level work: cleaning, running headers and footers, columns, tables, footnotes. Every step is linear or n log n. */
internal object PdfLayout {
    fun prepare(pagesIn: List<PdfPage>): List<Pg> {
        val out = ArrayList<Pg>(pagesIn.size)
        // A scanned page laid out from its picture has its figures and its pieces already: nothing more is sought on it.
        val sought = if (pagesIn.none { it.laidOut }) pagesIn else pagesIn.map { if (it.laidOut) PdfPage(it.number, it.width, it.height, emptyList()) else it }
        // The tables of every page, from the grids the pages draw; then the figures, which leave the tables alone.
        val tablesByPage = PdfTables.all(sought, PdfFigures.bodySize(sought))
        // The figures of every page: the pieces of the pages that are shown as they are printed, with the lines printed in them.
        val figuresByPage = PdfFigures.all(sought, tablesByPage)
        val pieceSize = pieceSize(pagesIn)
        pagesIn.forEachIndexed { idx, page ->
            if (page.laidOut) {
                out.add(laidOut(idx, page, pieceSize))
                return@forEachIndexed
            }
            val lines = ArrayList<Ln>(page.lines.size)
            val figures = figuresByPage[idx]
            // A grid that a caption calls a figure is left to the figures. When one shows it, the words of its cells are in that
            // picture; when none does, they are read as text, as they were before tables were sought.
            val shownAsFigure = HashSet<Int>()
            for (k in figures.figureTables) {
                val grid = tablesByPage[idx].getOrNull(k) ?: continue
                val shown =
                    figures.figures.any { f ->
                        val w = minOf(f.clip.x + f.clip.width, grid.clip.x + grid.clip.width) - maxOf(f.clip.x, grid.clip.x)
                        val h = minOf(f.clip.y + f.clip.height, grid.clip.y + grid.clip.height) - maxOf(f.clip.y, grid.clip.y)
                        w > 0f && h > 0f && w * h >= 0.8f * grid.clip.width * grid.clip.height
                    }
                if (shown) shownAsFigure.add(k)
            }
            val tables = tablesByPage[idx].filterIndexed { k, _ -> k !in figures.figureTables }
            val tableAt = HashMap<Int, ArrayList<PdfTables.Table>>()
            val inTable = HashSet<Int>()
            for (t in tables) {
                // (A table without text of its own stands after the last line printed above it, which may be the last of the page.)
                tableAt.getOrPut(t.after.coerceIn(0, page.lines.size)) { ArrayList() }.add(t)
                for (i in t.lines) inTable.add(i)
            }
            if (shownAsFigure.isNotEmpty()) {
                val captions = HashSet<Int>()
                for (f in figures.figures) for (i in f.caption) captions.add(i)
                for (c in figures.captions) for (i in c) captions.add(i)
                // (Only the lines that stand in a picture: what a figure leaves out of its piece of the page stays text.)
                for (k in shownAsFigure) for (i in tablesByPage[idx][k].lines) {
                    val l = page.lines.getOrNull(i) ?: continue
                    val cx = l.x + l.width / 2f
                    val cy = l.y + l.height / 2f
                    val inPicture = figures.figures.any { f -> cx >= f.clip.x && cx <= f.clip.x + f.clip.width && cy >= f.clip.y && cy <= f.clip.y + f.clip.height }
                    if (i !in captions && inPicture) inTable.add(i)
                }
            }
            // Formulas that the page draws as shapes: those inside a line take their place in its text, the others get a line.
            // What a figure holds is the figure's: a curve or a symbol of a diagram is not a formula of the text.
            val math = PdfMath.find(page)
            fun inFigure(clip: PageClip): Boolean {
                val cx = clip.x + clip.width / 2f
                val cy = clip.y + clip.height / 2f
                return figures.figures.any { f -> cx >= f.clip.x && cx <= f.clip.x + f.clip.width && cy >= f.clip.y && cy <= f.clip.y + f.clip.height } ||
                    tables.any { t -> cx >= t.clip.x && cx <= t.clip.x + t.clip.width && cy >= t.clip.y && cy <= t.clip.y + t.clip.height }
            }
            val inlineByLine = HashMap<Int, ArrayList<PdfMath.Inline>>()
            for (piece in math.inline) if (!inFigure(piece.clip)) inlineByLine.getOrPut(piece.line) { ArrayList() }.add(piece)
            val displays = if (figures.figures.isEmpty() && tables.isEmpty()) math.display else math.display.filter { !inFigure(it.clip) }

            fun lineOf(rawIndex: Int): Ln? {
                val raw = page.lines[rawIndex]
                var source = raw.text.replace(TextUtil.CLIP, ' ')
                var clips: ArrayList<PageClip>? = null
                var left = Float.MAX_VALUE
                var right = -Float.MAX_VALUE
                val pieces = inlineByLine[rawIndex]
                if (pieces != null) {
                    val sb = StringBuilder(source)
                    val found = ArrayList<PageClip>(pieces.size)
                    // From the last to the first, so that the places given in the untouched text stay right.
                    for (k in pieces.size - 1 downTo 0) {
                        val piece = pieces[k]
                        val at = piece.at.coerceIn(0, sb.length)
                        sb.insert(at, " " + TextUtil.CLIP + " ")
                        left = minOf(left, piece.clip.x)
                        right = maxOf(right, piece.clip.x + piece.clip.width)
                    }
                    for (piece in pieces) found.add(piece.clip)
                    source = sb.toString()
                    clips = found
                }
                var text = if (raw.monospace) TextUtil.cleanPdfCode(source) else TextUtil.cleanPdfText(source)
                if (clips != null) text = TextUtil.spaceClips(text)
                if (clips != null && text.count { it == TextUtil.CLIP } != clips.size) {
                    // The cleaning took one away: without a sure place for each, none is shown.
                    text = TextUtil.stripClips(text)
                    clips = null
                }
                if (text.isEmpty()) return null
                val size = if (raw.fontSize.isFinite() && raw.fontSize > 0f) raw.fontSize else (if (raw.height > 0f) raw.height * 0.8f else 10f)
                val h = if (raw.height.isFinite() && raw.height > 0f) raw.height else size * 1.2f
                var x = if (raw.x.isFinite()) raw.x else 0f
                val y = if (raw.y.isFinite()) raw.y else 0f
                var w = if (raw.width.isFinite() && raw.width > 0f) raw.width else text.length * size * 0.5f
                if (clips != null) {
                    val end = maxOf(x + w, right)
                    x = minOf(x, left)
                    w = end - x
                }
                val line = Ln(idx, page.number, text, x, y, w, h, size, raw.bold, raw.italic, raw.monospace)
                line.leadBlank = raw.text.isNotEmpty() && (raw.text[0].isWhitespace() || raw.text[0] == TextUtil.REPLACEMENT || raw.text[0].code == 0)
                if (clips != null) line.clips = clips
                return line
            }

            var nextDisplay = 0
            var nextFigure = 0
            // What stands between two lines of the page without being text: formulas on a line of their own, and figures, from the
            // top of the page down.
            fun addDrawn(upTo: Int) {
                while (true) {
                    val formula = displays.getOrNull(nextDisplay)?.takeIf { it.after <= upTo }
                    val figure = figures.figures.getOrNull(nextFigure)?.takeIf { it.after <= upTo }
                    if (formula == null && figure == null) break
                    if (figure == null || (formula != null && formula.clip.y <= figure.clip.y)) {
                        val clip = formula!!.clip
                        nextDisplay++
                        val ln = Ln(idx, page.number, TextUtil.CLIP.toString(), clip.x, clip.y, clip.width, clip.height, clip.textSize, false, false)
                        ln.clips = listOf(clip)
                        ln.display = true
                        lines.add(ln)
                    } else {
                        nextFigure++
                        lines.add(figureLine(idx, page, figure, ::lineOf))
                    }
                }
            }
            addDrawn(-1)
            for (rawIndex in page.lines.indices) {
                tableAt[rawIndex]?.forEach { lines.add(tableLine(idx, page, it, math)) }
                if (rawIndex in inTable) {
                    // The text of a table is in the table.
                    addDrawn(rawIndex)
                    continue
                }
                val lone = figures.captions.firstOrNull { it.isNotEmpty() && it[0] == rawIndex }
                if (lone != null) {
                    // A caption without a figure on this page: its lines are read together, as a caption, where it starts.
                    val parts = ArrayList<Ln>(lone.size)
                    for (index in lone) if (index in page.lines.indices) lineOf(index)?.let { parts.add(it) }
                    parts.firstOrNull()?.let { first ->
                        first.captionLines = parts
                        first.captionOnly = true
                        lines.add(first)
                    }
                } else if (!(rawIndex < figures.taken.size && figures.taken[rawIndex])) {
                    // A line printed in a figure, or the caption of one, is not part of the flow: it is in the picture, or goes with it.
                    lineOf(rawIndex)?.let { lines.add(it) }
                }
                addDrawn(rawIndex)
            }
            tableAt[page.lines.size]?.forEach { lines.add(tableLine(idx, page, it, math)) }
            addDrawn(Int.MAX_VALUE)
            val height = if (page.height.isFinite() && page.height > 0f) page.height else (lines.maxOfOrNull { it.bottom } ?: 0f) + 36f
            val width = if (page.width.isFinite() && page.width > 0f) page.width else (lines.maxOfOrNull { it.right } ?: 0f) + 36f
            out.add(Pg(idx, page.number, width, height, lines))
        }
        dropMonoOfTypedDocuments(out)
        dropRepeatedDrawings(out)
        return out
    }

    /**
     * The size of the text of the scanned pages laid out from their pictures: each page measured its own, to half a point or so,
     * and the pieces of a book set in one size must all be shown at one scale. The one most pages gave.
     */
    private fun pieceSize(pages: List<PdfPage>): Float {
        val sizes = ArrayList<Float>()
        for (page in pages) {
            if (!page.laidOut) continue
            val first = page.lines.firstNotNullOfOrNull { line -> line.figure ?: line.clips.firstOrNull() } ?: continue
            sizes.add(first.textSize)
        }
        if (sizes.isEmpty()) return 0f
        sizes.sort()
        return sizes[sizes.size / 2]
    }

    /** The lines of a page laid out from its picture, as it gave them: in order, each with its pieces of the page. */
    private fun laidOut(idx: Int, page: PdfPage, pieceSize: Float): Pg {
        // (A page that measured a size plainly other than the book's is a page set, or scanned, at another size: it keeps it.)
        fun sized(clip: PageClip): PageClip = if (pieceSize > 0f && abs(clip.textSize - pieceSize) <= 0.1f * pieceSize) clip.copy(textSize = pieceSize) else clip
        val lines = ArrayList<Ln>(page.lines.size)
        for (raw in page.lines) {
            val size = if (raw.fontSize.isFinite() && raw.fontSize > 0f) raw.fontSize else 10f
            val h = if (raw.height.isFinite() && raw.height > 0f) raw.height else size * 1.2f
            val figure = raw.figure
            if (figure != null) {
                val clip = sized(figure)
                val ln = Ln(idx, page.number, TextUtil.CLIP.toString(), clip.x, clip.y, clip.width, clip.height, clip.textSize, false, false)
                ln.figure = clip
                ln.laidOut = true
                ln.opens = true
                ln.apart = true
                lines.add(ln)
                continue
            }
            var text = TextUtil.cleanPdfText(raw.text)
            var clips = raw.clips.map { sized(it) }
            if (clips.isNotEmpty()) {
                text = TextUtil.spaceClips(text)
                if (text.count { it == TextUtil.CLIP } != clips.size) {
                    // The cleaning took one away: without a sure place for each, none is shown.
                    text = TextUtil.stripClips(text)
                    clips = emptyList()
                }
            } else {
                text = TextUtil.stripClips(text)
            }
            if (text.isEmpty()) continue
            val ln = Ln(idx, page.number, text, raw.x, raw.y, if (raw.width > 0f) raw.width else text.length * size * 0.5f, h, size, raw.bold, raw.italic)
            ln.clips = clips
            ln.laidOut = true
            ln.opens = raw.opens
            ln.joins = raw.joins && !raw.opens
            ln.apart = raw.apart && clips.isNotEmpty()
            lines.add(ln)
        }
        val height = if (page.height.isFinite() && page.height > 0f) page.height else (lines.maxOfOrNull { it.bottom } ?: 0f) + 36f
        val width = if (page.width.isFinite() && page.width > 0f) page.width else (lines.maxOfOrNull { it.right } ?: 0f) + 36f
        return Pg(idx, page.number, width, height, lines).also { it.laidOut = true }
    }

    /**
     * The line that stands for a table found from its grid: its rows as text, with the piece of the page it is printed on; or
     * that piece alone, as a figure, when the table is shown as it is printed.
     */
    private fun tableLine(idx: Int, page: PdfPage, table: PdfTables.Table, math: PdfMath.Found): Ln {
        // The piece of the page holds all that the table takes out of the text: its lines, and the formulas drawn in it (a line
        // whose middle is in the grid may reach over its edge; a formula of several lines may start above it).
        var left = table.clip.x
        var top = table.clip.y
        var right = table.clip.x + table.clip.width
        var bottom = table.clip.y + table.clip.height

        fun take(x: Float, y: Float, w: Float, h: Float) {
            if (!x.isFinite() || !y.isFinite() || !w.isFinite() || !h.isFinite() || w < 0f || h < 0f) return
            left = minOf(left, x)
            top = minOf(top, y)
            right = maxOf(right, x + w)
            bottom = maxOf(bottom, y + h)
        }
        for (i in table.lines) page.lines.getOrNull(i)?.let { take(it.x, it.y - 1f, it.width, it.height + 2f) }
        val inside = { c: PageClip -> c.x + c.width / 2f in table.clip.x..(table.clip.x + table.clip.width) && c.y + c.height / 2f in table.clip.y..(table.clip.y + table.clip.height) }
        for (piece in math.inline) if (inside(piece.clip)) take(piece.clip.x, piece.clip.y, piece.clip.width, piece.clip.height)
        for (piece in math.display) if (inside(piece.clip)) take(piece.clip.x, piece.clip.y, piece.clip.width, piece.clip.height)
        left = left.coerceAtLeast(0f)
        top = top.coerceAtLeast(0f)
        if (page.width > 0f) right = minOf(right, page.width)
        if (page.height > 0f) bottom = minOf(bottom, page.height)
        val clip = PageClip(table.clip.page, left, top, right - left, bottom - top, table.clip.textSize)
        if (table.picture) {
            val ln = Ln(idx, page.number, TextUtil.CLIP.toString(), clip.x, clip.y, clip.width, clip.height, clip.textSize, false, false)
            ln.figure = clip
            return ln
        }
        val text = table.rows.joinToString("\n") { row -> row.joinToString("\t") }
        val ln = Ln(idx, page.number, text.replace('\n', ' ').replace('\t', ' ').take(60), clip.x, clip.y, clip.width, clip.height, clip.textSize, false, false)
        ln.tableText = text
        ln.tableClip = clip
        return ln
    }

    /**
     * The line that stands for a figure. Its place on the page is that of the figure together with its caption, which is how the
     * two are read: the columns and the order of the page are worked out from it. The caption's lines go with it.
     */
    private fun figureLine(idx: Int, page: PdfPage, figure: PdfFigures.Figure, lineOf: (Int) -> Ln?): Ln {
        val clip = figure.clip
        val caption = ArrayList<Ln>(figure.caption.size)
        for (index in figure.caption) if (index in page.lines.indices) lineOf(index)?.let { caption.add(it) }
        var left = clip.x
        var top = clip.y
        var right = clip.x + clip.width
        var bottom = clip.y + clip.height
        // A caption in a margin does not widen the figure: it would make it straddle the columns.
        if (figure.side != PdfFigures.Side.BESIDE) {
            for (c in caption) {
                left = min(left, c.x)
                top = min(top, c.y)
                right = max(right, c.right)
                bottom = max(bottom, c.bottom)
            }
        }
        val ln = Ln(idx, page.number, TextUtil.CLIP.toString(), left, top, right - left, bottom - top, clip.textSize, false, false)
        ln.figure = clip
        ln.captionLines = caption
        ln.captionFirst = figure.side == PdfFigures.Side.ABOVE
        return ln
    }

    /**
     * A drawing that comes back at the same place page after page (the mark of a publisher, an ornament of the margin) is part of
     * the page design, not a formula of the text: no formula is printed three times at the same spot.
     */
    private fun dropRepeatedDrawings(pages: List<Pg>) {
        val seen = HashMap<Long, Int>()
        fun key(ln: Ln): Long = ((ln.x / 3f).roundToInt().toLong() shl 40) or ((ln.y / 3f).roundToInt().toLong() shl 20) or (ln.w / 3f).roundToInt().toLong()
        for (pg in pages) for (ln in pg.lines) if (ln.display) seen.merge(key(ln), 1, Int::plus)
        if (seen.values.none { it >= 3 }) return
        for (pg in pages) for (ln in pg.lines) if (ln.display && (seen[key(ln)] ?: 0) >= 3) ln.dropped = true
    }

    /**
     * A fixed-width font marks code only where it stands out from the text around it. A document typed in Courier from end to end
     * (a typescript, a printed text file), or one whose fonts all claim a fixed pitch, is running text to read.
     */
    private fun dropMonoOfTypedDocuments(pages: List<Pg>) {
        var all = 0L
        var mono = 0L
        for (pg in pages) for (ln in pg.lines) {
            all += ln.text.length
            if (ln.mono) mono += ln.text.length
        }
        if (mono * 2 <= all) return
        for (pg in pages) for (ln in pg.lines) {
            if (!ln.mono) continue
            ln.mono = false
            ln.text = TextUtil.collapse(ln.text)
        }
    }

    // --- running headers, footers, page numbers ---

    /**
     * A key that stays the same when a title is written with or without its number or its "Chapter 3" label: the words of the title.
     */
    fun titleKey(text: String): String {
        var f = TextUtil.fold(text)
        f = f.replace(Regex("^(?:(?:chapter|chapitre|section|part|partie|annexe|appendix|unit|unite|lesson|lecon)\\s+)?(?:(?:\\d+|[ivxlc]+)\\s+)+"), "")
        return f.trim()
    }

    private fun sameTitle(a: String, b: String): Boolean =
        a == b || (b.length >= 8 && (a.endsWith(b) || a.startsWith(b))) || (a.length >= 8 && (b.endsWith(a) || b.startsWith(a)))

    /**
     * Running heads that repeat the title of the section ("Chapter 1. The way of the program" above every page of it) are known from
     * the PDF's outline: a line near the top or bottom that carries the title of an entry of a nearby page is that head, unless it
     * is the one real heading of its own page.
     */
    private fun dropTitleHeads(pages: List<Pg>, titles: Map<Int, List<String>>) {
        for (pg in pages) {
            val zone = pg.lines.filter { !it.dropped && (it.y < pg.height * 0.15f || it.bottom > pg.height * 0.85f) }
            if (zone.isEmpty()) continue
            var allKeys: List<Pair<Ln, String>>? = null
            for (ln in zone) {
                if (ln.text.length > 100) continue
                // A table, a figure or the label of one printed at the top of a page is no running head, even when it opens with
                // the words of a title ("Table 6.5 Progress" in the section "Progress").
                if (ln.isTable || ln.figure != null || ln.captionOnly || PdfRules.captionStart(ln.text) != null) continue
                val key = titleKey(ln.text)
                if (key.length < 4) continue
                var near = false
                for (n in pg.number - 30..pg.number + 3) {
                    if (titles[n].orEmpty().any { sameTitle(key, it) }) {
                        near = true
                        break
                    }
                }
                if (!near) continue
                val here = titles[pg.number].orEmpty().any { sameTitle(key, it) }
                val keys = allKeys ?: pg.lines.filter { !it.dropped }.map { it to titleKey(it.text) }.also { allKeys = it }
                // The same words again, further into the page: this line is the running head and that one the real heading.
                val topZone = ln.y < pg.height * 0.15f
                val repeated = keys.any { (other, k) -> other !== ln && k == key && (if (topZone) other.y > ln.y + 2f else other.y < ln.y - 2f) }
                if (!here || repeated) ln.dropped = true
            }
        }
    }

    fun dropRunning(pages: List<Pg>, titles: Map<Int, List<String>> = emptyMap()) {
        val total = pages.size
        val seen = HashMap<String, ArrayList<Int>>()
        val candidates = ArrayList<Pair<Ln, Array<String>>>()
        for (pg in pages) {
            val top = pg.lines.filter { it.y < pg.height * 0.15f }.sortedBy { it.y }.take(4)
            val bottom = pg.lines.filter { it.bottom > pg.height * 0.85f && it !in top }.sortedByDescending { it.bottom }.take(4)
            for ((zone, group) in listOf("T" to top, "B" to bottom)) {
                for (ln in group) {
                    // The label of a figure or of a table printed at the top of a page ("FIGURE 6.9") has the same shape on every
                    // page that has one, and is no running head for that.
                    // Nor is a table: its text is its rows, and two tables that start alike are two tables.
                    // Nor are pieces of a scanned page set side by side: the items of the exercise a page opens with.
                    if (ln.figure != null || ln.captionOnly || ln.isTable || ln.apart || PdfRules.captionStart(ln.text) != null) continue
                    // "42" at the top of a page is the number of the page, unless it is what a program printed: a line of a listing.
                    val folio = PdfRules.isPageNumber(ln.text) && !(ln.mono && besideListing(ln, pg.lines))
                    if (folio || PdfRules.isWatermark(ln.text)) {
                        ln.dropped = true
                        continue
                    }
                    // "Title | 25": the title changes with every section, so the words do not repeat, but the shape comes back
                    // page after page. Seen once, it is a line of the text ("Total | 45") and stays.
                    val key = if (!ln.mono && PdfRules.isFolioWithTitle(ln.text)) FOLIO_KEY else PdfRules.runningKey(ln.text)
                    if (key.length < 2) continue
                    val keys = arrayOf("$zone|$key", "$zone|${pg.number and 1}|$key")
                    for (k in keys) {
                        val list = seen.getOrPut(k) { ArrayList() }
                        if (list.isEmpty() || list.last() != pg.idx) list.add(pg.idx)
                    }
                    candidates.add(ln to keys)
                }
            }
        }
        for ((ln, keys) in candidates) {
            if (qualifies(seen.getValue(keys[0]), total, false) || qualifies(seen.getValue(keys[1]), total, true)) ln.dropped = true
        }
        if (titles.isNotEmpty()) dropTitleHeads(pages, titles)
    }

    /** Stands for every running foot of the "title | number" shape, whatever its words. No real line gives this key. */
    private const val FOLIO_KEY = "\u0001folio"

    /** True when another line in the listing font stands just above or just below [ln]: it is one line of a listing. */
    private fun besideListing(ln: Ln, lines: List<Ln>): Boolean =
        lines.any { it !== ln && it.mono && kotlin.math.abs(it.y - ln.y) <= 2.2f * max(ln.h, it.h) && kotlin.math.abs(it.y - ln.y) > 0.3f * ln.h }

    private fun qualifies(pagesWith: List<Int>, total: Int, parity: Boolean): Boolean {
        val n = pagesWith.size
        if (total <= 4) return n >= 2 && n * 10 >= total * 6
        if (n < 3) return false
        if (n * 100 >= total * (if (parity) 12 else 25)) return true
        return hasRun(pagesWith, 3, 2)
    }

    /** True when the list holds [minRun] entries in a row with no gap wider than [maxGap] pages. */
    private fun hasRun(sorted: List<Int>, minRun: Int, maxGap: Int): Boolean {
        var run = 1
        for (i in 1 until sorted.size) {
            if (sorted[i] - sorted[i - 1] <= maxGap) {
                run++
                if (run >= minRun) return true
            } else {
                run = 1
            }
        }
        return false
    }

    // --- body size and line spacing ---

    fun stats(pages: List<Pg>): PdfStats {
        val chars = HashMap<Int, Long>()
        for (pg in pages) for (ln in pg.lines) {
            if (ln.dropped) continue
            val key = (ln.size * 2f).roundToInt()
            chars[key] = (chars[key] ?: 0L) + ln.text.length
        }
        // The body size is where most characters are within a one-point window (sizes are rounded to whole points by extractors).
        var bestKey = 20
        var bestSum = -1L
        for (k in chars.keys) {
            var sum = 0L
            for (j in k - 2..k + 2) sum += chars[j] ?: 0L
            if (sum > bestSum || (sum == bestSum && k > bestKey)) {
                bestSum = sum
                bestKey = k
            }
        }
        var weighted = 0.0
        var total = 0L
        for (j in bestKey - 2..bestKey + 2) {
            val c = chars[j] ?: 0L
            weighted += c * (j / 2.0)
            total += c
        }
        val bodySize = if (total > 0) (weighted / total).toFloat() else bestKey / 2f
        val tolerance = maxOf(1.1f, 0.08f * bodySize)
        val pitches = HashMap<Int, Int>()
        for (pg in pages) {
            // Lines are grouped by left edge first, so that the lines of one column follow one another whatever the page-wide order was.
            val inBody = pg.lines.filter { !it.dropped && abs(it.size - bodySize) <= tolerance }
            if (inBody.size < 2) continue
            val sorted = inBody.sortedWith(compareBy<Ln>({ (it.x / 4f).roundToInt() }, { it.y }))
            for (i in 1 until sorted.size) {
                val a = sorted[i - 1]
                val b = sorted[i]
                if ((a.x / 4f).roundToInt() != (b.x / 4f).roundToInt()) continue
                val dy = b.y - a.y
                if (dy > 0.9f * bodySize && dy < 2.4f * bodySize) {
                    val key = (dy * 2f).roundToInt()
                    pitches[key] = (pitches[key] ?: 0) + 1
                }
            }
        }
        // The most frequent distance, smoothed over neighbouring half-points (line positions jitter with the rounded sizes).
        var pitchKey = -1
        var pitchBest = -1
        for (k in pitches.keys) {
            val sum = (pitches[k] ?: 0) + (pitches[k - 1] ?: 0) + (pitches[k + 1] ?: 0)
            if (sum > pitchBest || (sum == pitchBest && k < pitchKey)) {
                pitchBest = sum
                pitchKey = k
            }
        }
        val pitch = if (pitchKey > 0) pitchKey / 2f else bodySize * 1.2f
        return PdfStats(bodySize, pitch)
    }

    // --- streams: columns, tables, merged rows, footnotes ---

    fun build(pages: List<Pg>, stats: PdfStats) {
        var streamId = 0
        var previousListing = Listing.NONE
        for (pg in pages) {
            val lines = pg.lines.filter { !it.dropped }
            if (lines.isEmpty()) {
                pg.streams = emptyList()
                continue
            }
            if (pg.laidOut) {
                // Laid out from its picture: its lines are in their order already, and they are one flow.
                for (ln in lines) ln.streamId = streamId
                pg.streams = listOf(Stream(streamId++, lines, false))
                pg.listing = Listing.NONE
                previousListing = Listing.NONE
                continue
            }
            val raw = splitStreams(pg, lines, stats)
            val streams = ArrayList<Stream>(raw.size)
            for ((list, side) in raw) {
                val withTables = detectTables(list, stats, pg)
                dropFigureText(withTables)
                val kept = withTables.filter { !it.dropped }
                markFootnotes(kept, pg, stats)
                if (kept.isNotEmpty()) {
                    for (ln in kept) ln.streamId = streamId
                    streams.add(Stream(streamId++, kept, side))
                }
            }
            pg.streams = streams
            pg.listing = listingOf(pg, previousListing)
            previousListing = pg.listing
        }
    }

    private fun splitStreams(pg: Pg, lines: List<Ln>, stats: PdfStats): List<Pair<List<Ln>, Boolean>> {
        val gutters = findGutters(lines, 0)
        if (gutters.isEmpty()) return listOf(lines to false)
        pg.complex = pg.complex || gutters.size >= 2
        val sorted = lines.sortedBy { it.y }
        val buckets = List(gutters.size + 1) { ArrayList<Ln>() }
        val out = ArrayList<Pair<List<Ln>, Boolean>>()
        var wide: ArrayList<Ln>? = null
        var straddlers = 0
        val minLeft = lines.minOf { it.x }
        val maxRight = lines.maxOf { it.right }
        val regionWidth = maxRight - minLeft

        fun flushColumns() {
            for (b in buckets.indices) {
                if (buckets[b].isEmpty()) continue
                val left = if (b == 0) minLeft else gutters[b - 1]
                val right = if (b == gutters.size) maxRight else gutters[b]
                val side = (right - left) < 0.38f * regionWidth && gutters.size >= 1 && buckets[b].size < lines.size / 2
                out.add(ArrayList(buckets[b]) to side)
                buckets[b].clear()
            }
        }
        for (ln in sorted) {
            val column = columnOf(ln, gutters)
            if (column < 0) {
                straddlers++
                var current = wide
                if (current == null || buckets.any { it.isNotEmpty() }) {
                    flushColumns()
                    current = ArrayList()
                    out.add(current to false)
                    wide = current
                }
                current.add(ln)
            } else {
                wide = null
                buckets[column].add(ln)
            }
        }
        flushColumns()
        if (straddlers * 100 > lines.size * 15) pg.complex = true
        return out
    }

    private fun columnOf(ln: Ln, gutters: List<Float>): Int {
        var column = 0
        for (g in gutters) {
            if (ln.x < g - 1f && ln.right > g + 1f) return -1
            if (ln.x >= g - 1f) column++
        }
        return column
    }

    /**
     * Finds the vertical gutters of a page from the x extents of its lines: a band where almost no line crosses, with real text of
     * similar shape on both sides (long lines, several words each). Tables do not pass, because their cells are short.
     */
    private fun findGutters(lines: List<Ln>, depth: Int): List<Float> {
        if (lines.size < 8 || depth > 1) return emptyList()
        var minLeft = Float.MAX_VALUE
        var maxRight = -Float.MAX_VALUE
        for (l in lines) {
            if (l.x < minLeft) minLeft = l.x
            if (l.right > maxRight) maxRight = l.right
        }
        val width = maxRight - minLeft
        if (width < 120f) return emptyList()
        val n = ceil(width.toDouble()).toInt() + 2
        val diff = IntArray(n + 2)
        for (l in lines) {
            val a = (l.x - minLeft + 1f).toInt().coerceIn(0, n)
            val b = (l.right - minLeft - 1f).toInt().coerceIn(0, n)
            if (b > a) {
                diff[a]++
                diff[b]--
            }
        }
        val cover = IntArray(n + 1)
        var running = 0
        for (i in 0..n) {
            running += diff[i]
            cover[i] = running
        }
        val lo = (0.2f * width).toInt()
        val hi = (0.8f * width).toInt().coerceAtMost(n)
        // The gutter is where the fewest lines cross, not merely where few do: a longer stretch inside a column, crossed by
        // all of its lines, must not win over a narrow band that only titles and captions cross.
        var minCover = Int.MAX_VALUE
        for (g in lo..hi) if (cover[g] < minCover) minCover = cover[g]
        val allowed = minOf(max(1, (0.35f * lines.size).toInt()), minCover + max(2, (0.12f * lines.size).toInt()))
        var bestStart = -1
        var bestEnd = -1
        var bestSum = Int.MAX_VALUE
        var g = lo
        while (g <= hi) {
            if (cover[g] <= allowed) {
                var e = g
                var sum = 0
                while (e <= hi && cover[e] <= allowed) {
                    sum += cover[e]
                    e++
                }
                val length = e - g
                val bestLength = bestEnd - bestStart
                if (length >= 7 && (length > bestLength || (length == bestLength && sum < bestSum))) {
                    bestStart = g
                    bestEnd = e
                    bestSum = sum
                }
                g = e
            } else {
                g++
            }
        }
        if (bestStart < 0) return emptyList()
        val center = minLeft + (bestStart + bestEnd) / 2f
        val left = ArrayList<Ln>()
        val right = ArrayList<Ln>()
        var straddling = 0
        for (l in lines) {
            when {
                l.right <= center + 1f -> left.add(l)
                l.x >= center - 1f -> right.add(l)
                else -> straddling++
            }
        }
        if (left.size < 4 || right.size < 4 || straddling * 100 > lines.size * 40) return emptyList()
        // The comments of a listing, lined up to the right of their statements, are not a second column of text.
        if (right.all { it.mono && PdfRules.isCommentStart(it.text) }) return emptyList()
        if (!looksLikeText(left) || !looksLikeText(right)) return emptyList()
        val result = ArrayList<Float>()
        result.addAll(findGutters(left, depth + 1))
        result.add(center)
        result.addAll(findGutters(right, depth + 1))
        return result
    }

    private fun looksLikeText(side: List<Ln>): Boolean {
        var minLeft = Float.MAX_VALUE
        var maxRight = -Float.MAX_VALUE
        var words = 0
        for (l in side) {
            if (l.x < minLeft) minLeft = l.x
            if (l.right > maxRight) maxRight = l.right
            words += l.words
        }
        if (words < side.size * 2.5f) return false
        val span = maxRight - minLeft
        val full = side.count { it.w >= 0.55f * span }
        return full >= 3
    }

    // --- text inside figures ---

    /**
     * Axis labels, legends and boxes of a drawing come out of an extractor as a run of short, unpunctuated lines scattered over
     * the page. Six or more in a row, with at least three different left edges, are not text to read.
     */
    private fun dropFigureText(lines: List<Ln>) {
        dropOverlapping(lines)
        var start = 0
        while (start < lines.size) {
            var end = start
            while (end < lines.size && isFigureFragment(lines[end])) end++
            if (end - start >= 6) {
                val edges = HashSet<Int>()
                for (k in start until end) edges.add((lines[k].x / 6f).toInt())
                if (edges.size >= 3) for (k in start until end) lines[k].dropped = true
            }
            start = if (end == start) start + 1 else end
        }
    }

    /** A short line printed over a longer one (a rotated axis label, a stamp): it is not part of the text that is under it. */
    private fun dropOverlapping(lines: List<Ln>) {
        for (i in lines.indices) {
            val l = lines[i]
            if (l.isTable || l.dropped || l.display || l.figure != null || l.captionOnly || l.words > 3 || l.w <= 0f) continue
            for (j in maxOf(0, i - 4)..minOf(lines.size - 1, i + 4)) {
                if (j == i) continue
                val o = lines[j]
                if (o.isTable || o.figure != null || o.w < 2f * l.w || abs(o.y - l.y) > 0.6f * maxOf(o.h, l.h)) continue
                val overlap = minOf(l.right, o.right) - maxOf(l.x, o.x)
                if (overlap >= 0.5f * l.w) {
                    l.dropped = true
                    break
                }
            }
        }
    }

    private fun isFigureFragment(l: Ln): Boolean =
        !l.isTable && !l.mono && l.clips.isEmpty() && l.figure == null && !l.captionOnly && l.words <= 3 && l.text.length <= 24 && !l.bold && !TextUtil.endsWithTerminal(l.text) && !PdfRules.bulletStart(l.text) &&
            !PdfRules.enumeratorStart(l.text) && PdfRules.captionStart(l.text) == null

    // --- tables ---

    private class Row(val cells: MutableList<Ln>)

    private fun detectTables(lines: List<Ln>, stats: PdfStats, pg: Pg): List<Ln> {
        // Too few lines for a table; the pieces of a line of code still have to be put back together.
        if (lines.size < 3 && lines.none { it.mono }) return lines
        val rows = ArrayList<Row>()
        var anchorY = 0f
        var current: Row? = null
        for (l in lines) {
            val tolerance = max(2f, 0.4f * min(l.h, l.size * 1.3f))
            val row = current
            // A figure is never a cell of a row, nor a piece of a line: it stands alone.
            if (row != null && l.figure == null && !l.captionOnly && !l.isTable && row.cells[0].figure == null && !row.cells[0].captionOnly && !row.cells[0].isTable && abs(l.y - anchorY) <= tolerance) {
                row.cells.add(l)
            } else {
                val fresh = Row(arrayListOf(l))
                rows.add(fresh)
                current = fresh
                anchorY = l.y
            }
        }
        val out = ArrayList<Ln>(lines.size)
        var i = 0
        while (i < rows.size) {
            var j = i
            var multi = 0
            while (j < rows.size && qualifies(rows[j]) && (j == i || rows[j].cells[0].y - rows[j - 1].cells[0].y <= 2.8f * stats.pitchFor(rows[j].cells[0].size))) {
                if (rows[j].cells.size >= 3) multi++
                j++
            }
            val count = j - i
            if (count >= 3 && (multi >= 1 || count >= 5) && aligned(rows, i, j) && looksTabular(rows, i, j)) {
                out.add(tableLine(rows, i, j))
                pg.complex = true
                i = j
            } else {
                out.addAll(mergeRow(rows[i]))
                i++
            }
        }
        return out
    }

    /** Short runs of rows are a table when numbers fill it; names and e-mail addresses in columns are an author block, not a table. */
    private fun looksTabular(rows: List<Row>, from: Int, to: Int): Boolean {
        var cells = 0
        var digitCells = 0
        for (k in from until to) for (c in rows[k].cells) {
            // Dot leaders mean a table of contents or an index, which has its own treatment.
            if (c.text.contains('@') || c.text.contains(". .") || c.text.contains("..") || c.text.contains('…')) return false
            cells++
            if (c.text.any { it.isDigit() }) digitCells++
        }
        return to - from >= 5 || digitCells * 100 >= cells * 30
    }

    /**
     * Rows of a listing are not rows of a table, however neatly their comments line up: a row all in the listing font does not
     * count. A table whose first column holds names of functions in that font is still a table.
     */
    private fun qualifies(row: Row): Boolean = row.cells.size >= 2 && row.cells.all { it.text.length <= 45 && !it.display && it.figure == null && !it.captionOnly && !it.isTable } && row.cells.any { !it.mono }

    private fun aligned(rows: List<Row>, from: Int, to: Int): Boolean {
        val first = ArrayList<Float>()
        for (k in from until to) first.add(rows[k].cells.minOf { it.x })
        first.sort()
        val median = first[first.size / 2]
        val close = first.count { abs(it - median) <= 6f }
        if (close * 100 < first.size * 70) return false
        if (rows.subList(from, to).all { it.cells.size == 2 }) {
            val second = rows.subList(from, to).map { r -> r.cells.sortedBy { it.x }[1].x }.sorted()
            val m2 = second[second.size / 2]
            return second.count { abs(it - m2) <= 8f } * 100 >= second.size * 70
        }
        return true
    }

    private fun tableLine(rows: List<Row>, from: Int, to: Int): Ln {
        val text = StringBuilder()
        var minX = Float.MAX_VALUE
        var maxRight = 0f
        for (k in from until to) {
            val cells = rows[k].cells.sortedBy { it.x }
            if (k > from) text.append('\n')
            // The cells of a table are plain text: a formula drawn in one has no place to be shown yet.
            text.append(cells.joinToString("\t") { TextUtil.stripClips(it.text) })
            for (c in cells) {
                minX = min(minX, c.x)
                maxRight = max(maxRight, c.right)
            }
        }
        val first = rows[from].cells[0]
        val last = rows[to - 1].cells[0]
        val ln = Ln(first.pageIdx, first.pageNo, text.toString().replace('\n', ' ').take(60), minX, first.y, maxRight - minX, (last.bottom - first.y).coerceAtLeast(first.h), first.size, false, false)
        ln.tableText = text.toString()
        return ln
    }

    /** Segments of one row become one line when they sit close together (a heading cut at a tab), or when the last is a page number. */
    private fun mergeRow(row: Row): List<Ln> {
        if (row.cells.size == 1) return row.cells
        val cells = row.cells.sortedBy { it.x }
        val out = ArrayList<Ln>(cells.size)
        var current = cells[0]
        for (k in 1 until cells.size) {
            val next = cells[k]
            val gap = next.x - current.right
            val similar = abs(next.size - current.size) <= max(1f, 0.2f * current.size)
            val pageRef = next.text.length <= 6 && next.text.all { it.isDigit() || it in "ivxlcIVXLC" } && current.text.any { it.isLetter() }
            if (current.mono && next.mono && gap >= -0.5f * current.size) {
                // One line of code cut at a run of spaces (a comment set apart from the statement): the spaces go back in.
                val unit = if (current.text.length >= 4) (current.w / current.text.length).coerceIn(0.4f * current.size, 0.75f * current.size) else 0.55f * current.size
                val spaces = (gap / unit).roundToInt().coerceIn(1, 60)
                current = Ln(current.pageIdx, current.pageNo, current.text + " ".repeat(spaces) + next.text, current.x, min(current.y, next.y), next.right - current.x, max(current.bottom, next.bottom) - min(current.y, next.y), current.size, current.bold && next.bold, current.italic && next.italic, true)
                continue
            }
            // Segments that overlap are not neighbours (a rotated label printed over a line): they are not joined.
            if ((gap <= 2.2f * current.size || pageRef && gap > 0f) && gap >= -0.5f * current.size && similar) {
                val joined = if (gap >= 0.2f * current.size) current.text + " " + next.text else current.text + next.text
                val merged = Ln(current.pageIdx, current.pageNo, joined, current.x, min(current.y, next.y), next.right - current.x, max(current.bottom, next.bottom) - min(current.y, next.y), current.size, current.bold && next.bold, current.italic && next.italic)
                merged.clips = current.clips + next.clips
                merged.display = current.display || next.display
                current = merged
            } else {
                out.add(current)
                current = next
            }
        }
        out.add(current)
        return out
    }

    // --- footnotes ---

    private fun markFootnotes(lines: List<Ln>, pg: Pg, stats: PdfStats) {
        val n = lines.size
        if (n < 3) return
        val body = stats.bodySize
        var i = n
        while (i > 0 && !lines[i - 1].isTable && noteText(lines, i - 1, stats) && lines[i - 1].y > pg.height * 0.4f) i--
        if (i == n || i == 0) return
        var start = -1
        for (j in i until n) {
            val text = lines[j].text
            // The marker may stand alone, as a tiny superscript line of its own, ahead of the note.
            val loneMarker = text.length <= 2 && text.all { it.isDigit() || it in "*∗†‡§¶" } && lines[j].size <= body - 2.5f && j + 1 < n
            if ((loneMarker || PdfRules.footnoteMarkerStart(text)) && PdfRules.captionStart(text) == null) {
                start = j
                break
            }
        }
        if (start < 0) return
        for (j in start until n) {
            val l = lines[j]
            if (PdfRules.captionStart(l.text) != null) break
            l.footnote = true
            l.footnoteStart = PdfRules.footnoteMarkerStart(l.text) || (l.text.length <= 2 && l.size <= body - 2.5f)
        }
    }

    private fun isSmall(l: Ln, body: Float): Boolean = l.size <= body - 1.2f && l.size <= body * 0.9f

    /**
     * Small text at the foot of the page. A small line in the listing font is a listing, not a note, unless it hangs right under
     * a small line of ordinary text: the address or the name of a function that ends a note.
     */
    private fun noteText(lines: List<Ln>, k: Int, stats: PdfStats): Boolean {
        val l = lines[k]
        if (!isSmall(l, stats.bodySize)) return false
        if (!l.mono) return true
        val above = lines.getOrNull(k - 1) ?: return false
        return !above.mono && !above.isTable && isSmall(above, stats.bodySize) && l.y > above.y && l.y - above.y <= 1.3f * stats.pitchFor(l.size)
    }

    // --- tables of contents and indexes ---

    private fun listingOf(pg: Pg, previous: Listing): Listing {
        var total = 0
        var withRef = 0
        var withIndex = 0
        for (s in pg.streams) for (l in s.lines) {
            if (l.isTable) return Listing.NONE
            total++
            if (PdfRules.endsWithPageReference(l.text)) {
                withRef++
                if (PdfRules.hasIndexEnding(l.text) && !PdfRules.hasLeaderEnding(l.text)) withIndex++
            }
        }
        if (total < 8) return Listing.NONE
        val ratio = withRef * 100 / total
        val needed = if (previous != Listing.NONE) 40 else 58
        if (ratio < needed) return Listing.NONE
        if (previous == Listing.INDEX || withIndex * 100 >= withRef * 55) return Listing.INDEX
        return Listing.TOC
    }
}
