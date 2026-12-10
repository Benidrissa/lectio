package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.PageClip
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfShapes
import io.github.benidrissa.lectio.model.PdfTextLine
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Finds the figures of a PDF: the photographs, plots and diagrams that a page draws beside its text. A PDF does not say "this is a
 * figure": it draws pictures and shapes, and writes the labels of a drawing (the numbers along an axis, a legend) as lines of text
 * like any other. Left alone, the picture is lost and its labels are read as paragraphs and headings.
 *
 * Nothing is redrawn here. The place of each figure on its page is found, and the reader shows that piece of the page as it is
 * printed. A figure starts from what the page draws: a picture, or a drawing made of strokes. It then takes in what is printed
 * with it and is not the running text (the labels of a drawing, the other pieces of the same figure), and the caption that names
 * it ("Figure 3.2 ..."), which leaves the flow of the page and travels with the figure, so that the two are never parted. Between
 * the running text and a caption, what the page draws is that caption's figure.
 *
 * What is left out, on purpose: the pictograms and ornaments of a layout, what is repeated from page to page, the tinted boxes
 * and frames that hold running text, and the grids of ruled tables, which stay text unless a caption calls them a figure.
 */
internal object PdfFigures {
    /** Where a caption stands relative to its figure. */
    enum class Side { BELOW, ABOVE, BESIDE }

    class Figure(
        val clip: PageClip,
        /** Where it goes among the lines of the page, which come in the order of the file: after line [after] (-1: before the first). */
        val after: Int,
        /** The lines of its caption, in reading order; empty without one. */
        val caption: IntArray,
        /** Where the caption stands; null without one. A caption above its figure is read before it. */
        val side: Side?,
        /** The numbers of the pictures it is made of (see [PdfShapes.pictures]); empty for a drawing. */
        val pictures: IntArray,
        /** Smaller than a figure: a formula or a symbol kept as a picture. Shown, unless the layout repeats it. */
        val small: Boolean = false,
    ) {
        val captioned: Boolean get() = caption.isNotEmpty()
    }

    class Found(
        /** In the order to put them among the lines: by [Figure.after], then from the top of the page. */
        val figures: List<Figure>,
        /**
         * For each line of the page: true when it is printed inside a figure (an axis label, a legend), belongs to a figure's
         * caption, or to one of [captions].
         */
        val taken: BooleanArray,
        /**
         * On a scanned page, the captions whose figure is not on the page (it fills the next one) or was not found: the lines of
         * each, in reading order. A machine read them, often badly ("FIGURE 1 7", "flGURE 2 22"): they are known here, where the
         * misreadings are, and read as captions at the place of their first line.
         */
        val captions: List<IntArray> = emptyList(),
        /** A caption of this page names a figure printed on another: [NEXT], [PREVIOUS], [FACING] added up, 0 for none. */
        val refers: Int = 0,
        /** How many lines of running text the page holds. */
        val bodyLines: Int = 0,
        /** The page is a picture of itself (a scan). */
        val scanned: Boolean = false,
        /**
         * The tables of the page (by their place in the list given to [all]) that a caption calls a figure: they are left to the
         * search for figures, and are not tables of the text.
         */
        val figureTables: Set<Int> = emptySet(),
    )

    const val NEXT = 1
    const val PREVIOUS = 2
    const val FACING = 4

    // --- the whole document ---

    /** The side on which a book puts its captions. [strong] when it does so almost without exception. */
    class Habit(val side: Side, val strong: Boolean)

    /**
     * What is known of the document as a whole: the size of its running text, and where it puts the captions of its figures and
     * the labels of its tables (a book may put the first under and the second above).
     */
    class Doc(val body: Float, val figures: Habit? = null, val tables: Habit? = null, val pitch: Float = Float.NaN, val caption: Style? = null)

    /**
     * The type a book sets the captions of its figures in, when it sets them apart from its text: in italics, in bold, in a
     * smaller size ([small]).
     */
    class Style(val italic: Boolean, val bold: Boolean, val small: Boolean)

    /** Counts, while the document is read a first time, the sides of the captions that leave no doubt. */
    private class Votes {
        val counts = IntArray(2 * Side.values().size)

        fun add(table: Boolean, side: Side) {
            counts[(if (table) Side.values().size else 0) + side.ordinal]++
        }

        fun habit(table: Boolean): Habit? {
            val base = if (table) Side.values().size else 0
            val best = Side.values().maxByOrNull { counts[base + it.ordinal] } ?: return null
            val most = counts[base + best.ordinal]
            if (most == 0) return null
            val vertical = counts[base + Side.BELOW.ordinal] + counts[base + Side.ABOVE.ordinal]
            return Habit(best, best != Side.BESIDE && most >= 4 && most * 5 >= vertical * 4)
        }

        private val styles = IntArray(8)
        private var styled = 0

        /** One more caption that found its figure, set in this type. */
        fun style(line: PdfTextLine, body: Float) {
            val small = line.fontSize.isFinite() && line.fontSize <= SMALL_TYPE * body
            styles[(if (line.italic) 4 else 0) + (if (line.bold) 2 else 0) + (if (small) 1 else 0)]++
            styled++
        }

        /** The type most captions are set in, when nearly all are and it is not the type of the text. */
        fun style(): Style? {
            if (styled < MIN_STYLED) return null
            var best = 0
            for (k in 1 until styles.size) if (styles[k] > styles[best]) best = k
            if (styles[best] * 5 < styled * 3) return null
            val found = Style(italic = best and 4 != 0, bold = best and 2 != 0, small = best and 1 != 0)
            return if (found.italic || found.small) found else null
        }
    }

    /**
     * The figures of every page. The document is read twice: a first time to learn where it puts its captions, from those that
     * leave no doubt, and a second time with that habit, which settles the captions that stand between two figures. What comes
     * back page after page (the same picture, or a drawing at the same place) is an ornament of the layout and is left out, unless
     * a caption names it.
     */
    fun all(pages: List<PdfPage>, tables: List<List<PdfTables.Table>> = emptyList()): List<Found> {
        fun tablesOf(index: Int): List<PdfTables.Table> = tables.getOrNull(index).orEmpty()
        if (pages.none { it.shapes.size > 0 }) return pages.map { empty(it) }
        val body = bodySize(pages)
        val pitch = pitchOf(pages, body)
        val votes = Votes()
        // What the search for figures shows without the tables stays as it is: a grid drawn inside a figure that the book names
        // ("Figure 2.7", "Schéma 3.1"), or inside a drawing a good deal larger than itself, is a part of that drawing, not a
        // table of the text. The pages that hold such grids are searched once without them, to know those figures. A table
        // that a label names is a table wherever it stands.
        val drawings =
            pages.mapIndexed { index, page ->
                val grids = tablesOf(index)
                if (grids.all { it.labelled || it.figure }) return@mapIndexed emptySet<Int>()
                val alone = find(page, Doc(body, pitch = pitch), null).figures
                if (alone.isEmpty()) return@mapIndexed emptySet<Int>()
                grids.indices.filter { k ->
                    val grid = grids[k].clip
                    val area = grid.width * grid.height
                    !grids[k].labelled && area > 0f &&
                        alone.any { f ->
                            val w = min(f.clip.x + f.clip.width, grid.x + grid.width) - max(f.clip.x, grid.x)
                            val h = min(f.clip.y + f.clip.height, grid.y + grid.height) - max(f.clip.y, grid.y)
                            if (w <= 0f || h <= 0f || w * h < PART_OF_DRAWING * area) return@any false
                            // (A grid that would itself be shown as a picture gains nothing over the figure that holds it.)
                            (f.captioned && namesDrawing(page.lines[f.caption[0]].text)) ||
                                (w * h >= INSIDE_DRAWING * area && (grids[k].picture || f.clip.width * f.clip.height >= LARGER_DRAWING * area))
                        }
                }.toSet()
            }

        fun search(index: Int, page: PdfPage, doc: Doc, votes: Votes?, whole: Boolean = false) = find(page, doc, votes, whole, tablesOf(index), drawings[index])
        val first = pages.mapIndexed { index, page -> search(index, page, Doc(body, pitch = pitch), votes) }
        val figures = votes.habit(table = false)
        val tables = votes.habit(table = true)
        val style = votes.style()
        val doc = Doc(body, figures, tables, pitch, style)
        val found = (if (figures != null || tables != null || style != null) pages.mapIndexed { index, page -> search(index, page, doc, null) } else first).toMutableList()
        // "Figure 3 (following page)": the figure fills the page the caption points to. On a scanned book that page is shown
        // whole, when it holds no running text of its own.
        for (index in found.indices) {
            val refers = found[index].refers
            if (refers == 0) continue
            val targets = ArrayList<Int>(2)
            if (refers and NEXT != 0) targets.add(index + 1)
            if (refers and PREVIOUS != 0) targets.add(index - 1)
            if (refers and FACING != 0) {
                // The other page of the spread: of the two neighbours, the one that is a figure already, or holds less text.
                val sides = listOf(index - 1, index + 1).filter { it in found.indices && found[it].scanned }
                sides.firstOrNull { wholePage(found[it], pages[it]) } ?: sides.minByOrNull { found[it].bodyLines }?.let { targets.add(it) }
            }
            for (target in targets) {
                if (target !in found.indices) continue
                val there = found[target]
                if (!there.scanned || there.bodyLines > MAX_TEXT_OF_FIGURE_PAGE || wholePage(there, pages[target])) continue
                if (there.figures.any { it.captioned }) continue
                found[target] = search(target, pages[target], doc, null, whole = true)
            }
        }
        return dropRepeated(pages, titlesOfPlates(pages, found))
    }

    private fun empty(page: PdfPage) = Found(emptyList(), BooleanArray(page.lines.size))

    /** True when [text] opens like the caption of a figure ("Figure 2.7", "Schéma 3"), and not like the label of a table. */
    fun namesFigure(text: String): Boolean = text.isNotBlank() && labelOf(text, false)?.table == false

    /**
     * True when [text] opens like the caption of a drawing ("Figure 2.7", "Schéma 3"): not the label of a table, nor that of a
     * box of text ("Encadré 5.3", "Box 2"), which may well hold a table. ("Exhibit 4" names a chart as often as a table: a drawing.)
     */
    fun namesDrawing(text: String): Boolean {
        if (!namesFigure(text)) return false
        val word = LABEL.find(text)?.groupValues?.get(1)?.lowercase() ?: return true
        return word !in BOX_WORDS
    }

    private val BOX_WORDS = setOf("encadré", "encadre", "box", "listing", "algorithme", "algorithm")

    /**
     * A grid of which this share lies in a figure is a part of it when the book names that figure; so is a grid that lies all but
     * whole in a drawing larger than itself.
     */
    private const val PART_OF_DRAWING = 0.5f
    private const val INSIDE_DRAWING = 0.9f
    private const val LARGER_DRAWING = 1.15f

    /** True when the page is shown as one figure that covers it. */
    private fun wholePage(found: Found, page: PdfPage): Boolean =
        found.figures.size == 1 && found.figures[0].clip.width >= 0.8f * page.width && found.figures[0].clip.height >= 0.7f * page.height

    /** The size most of the characters of the document are set in. */
    fun bodySize(pages: List<PdfPage>): Float {
        val chars = HashMap<Int, Long>()
        for (p in pages) for (l in p.lines) {
            if (!l.fontSize.isFinite() || l.fontSize <= 0f) continue
            chars.merge((l.fontSize * 2f + 0.5f).toInt(), l.text.length.toLong(), Long::plus)
        }
        val best = chars.maxWithOrNull(compareBy<Map.Entry<Int, Long>> { it.value }.thenBy { it.key })?.key ?: return 10f
        return (best / 2f).coerceIn(5f, 24f)
    }

    /**
     * A page shown whole as the picture it is (the page that opens a chapter, printed from edge to edge) keeps its words in the
     * picture. The title of the chapter is more than a word of a picture: it is the name the pages that follow print in their
     * running head. Such a line is given back to the text, before the picture, so that the chapter has its title.
     */
    private fun titlesOfPlates(pages: List<PdfPage>, found: List<Found>): List<Found> =
        found.mapIndexed { index, here ->
            val page = pages[index]
            val plate = here.figures.singleOrNull()?.takeIf { it.clip.width >= WHOLE_PAGE * page.width && it.clip.height >= WHOLE_PAGE * page.height && !it.captioned }
            if (plate == null || page.lines.isEmpty() || page.lines.size > MAX_PLATE_LINES) return@mapIndexed here
            // What the next pages print in their margins, at the head or at the foot.
            val heads = ArrayList<String>()
            for (next in index + 1..min(pages.size - 1, index + HEAD_PAGES)) {
                val p = pages[next]
                val sb = StringBuilder()
                for (l in p.lines) {
                    val cy = l.y + l.height / 2f
                    if (cy < MARGIN * p.height || cy > (1f - MARGIN) * p.height) sb.append(letters(l.text)).append(' ')
                }
                heads.add(sb.toString())
            }
            var last = -1
            val taken = here.taken.copyOf()
            for ((k, l) in page.lines.withIndex()) {
                val name = letters(l.text)
                if (name.length < MIN_TITLE_LETTERS || heads.count { it.contains(name) } < 2) continue
                taken[k] = false
                last = k
            }
            if (last < 0) here else Found(listOf(Figure(plate.clip, last, plate.caption, plate.side, plate.pictures, plate.small)), taken, here.captions, here.refers, here.bodyLines, here.scanned, here.figureTables)
        }

    /** The letters and digits of [text], in lower case: what two prints of the same title share. */
    private fun letters(text: String): String {
        val sb = StringBuilder(text.length)
        for (c in text) if (c.isLetterOrDigit()) sb.append(c.lowercaseChar())
        return sb.toString()
    }

    /**
     * The distance from one line of the running text to the next, the same all through a book: the one most pairs of lines of
     * several words in the size of the text stand at. NaN when the document has too little running text to say.
     */
    private fun pitchOf(pages: List<PdfPage>, body: Float): Float {
        val counts = HashMap<Int, Int>()
        var total = 0
        for (p in pages) {
            var previous: PdfTextLine? = null
            for (l in p.lines) {
                val a = previous
                previous = l
                if (a == null || !l.fontSize.isFinite() || !a.fontSize.isFinite()) continue
                if (abs(l.fontSize - body) > 0.25f * body || abs(l.fontSize - a.fontSize) > 0.7f) continue
                if (TextUtil.wordCount(l.text) < 6 || TextUtil.wordCount(a.text) < 6) continue
                val dy = l.y - a.y
                if (dy < 0.9f * body || dy > 2.2f * body) continue
                val overlap = min(a.x + a.width, l.x + l.width) - max(a.x, l.x)
                if (overlap < 0.5f * min(a.width, l.width)) continue
                counts.merge(Math.round(dy * 2f), 1, Int::plus)
                total++
            }
        }
        if (total < MIN_PITCH_PAIRS) return Float.NaN
        val best = counts.maxWithOrNull(compareBy<Map.Entry<Int, Int>> { it.value }.thenBy { it.key })?.key ?: return Float.NaN
        // A pitch that falls between two half points is counted in both: the three around the best one are weighed together.
        var sum = 0f
        var weight = 0
        for (k in best - 1..best + 1) {
            val n = counts[k] ?: continue
            sum += n * k / 2f
            weight += n
        }
        return if (weight * 4 >= total) sum / weight else Float.NaN
    }

    /**
     * An ornament comes back: the same picture on many pages (a logo, the pictogram of a box), or a drawing or a small picture at
     * the same spot and of the same size page after page (a tab at the edge, a badge). A figure of the content is printed once. A
     * caption settles it the other way: what a caption names is content, wherever else it appears.
     */
    private fun dropRepeated(pages: List<PdfPage>, found: List<Found>): List<Found> {
        val byPicture = HashMap<Int, Int>()
        val byPlace = HashMap<Long, Int>()
        fun place(f: Figure): Long {
            val c = f.clip
            return ((c.x / 4f).toLong() and 0xFFF) or (((c.y / 4f).toLong() and 0xFFF) shl 12) or (((c.width / 4f).toLong() and 0xFFF) shl 24) or (((c.height / 4f).toLong() and 0xFFF) shl 36)
        }
        // A drawing, a small picture, a picture the file gives no name to (one found by looking at a scanned page): the same
        // thing is known by its place. Not a page shown whole: every plate stands at the same place.
        fun placed(f: Figure, page: PdfPage): Boolean =
            (f.small || f.pictures.all { it == 0 }) && f.clip.width * f.clip.height < PLACED_SHARE * page.width * page.height
        for ((index, page) in found.withIndex()) {
            val seen = HashSet<Int>()
            for (f in page.figures) {
                for (id in f.pictures) if (id != 0 && seen.add(id)) byPicture.merge(id, 1, Int::plus)
                if (placed(f, pages[index])) byPlace.merge(place(f), 1, Int::plus)
            }
        }
        if (byPicture.values.none { it >= REPEATS } && byPlace.values.none { it >= REPEATS }) return found
        return found.mapIndexed { index, page ->
            val kept =
                page.figures.filter { f ->
                    if (f.captioned) return@filter true
                    val named = f.pictures.filter { it != 0 }
                    val repeatedPicture = named.isNotEmpty() && named.all { (byPicture[it] ?: 0) >= REPEATS }
                    val repeatedPlace = placed(f, pages[index]) && (byPlace[place(f)] ?: 0) >= REPEATS
                    !repeatedPicture && !repeatedPlace
                }
            if (kept.size == page.figures.size) page else Found(kept, takenBy(pages[index], kept, page), page.captions, page.refers, page.bodyLines, page.scanned, page.figureTables)
        }
    }

    /** The lines a page keeps out of its flow once some of its figures are dropped: only those inside the figures that remain. */
    private fun takenBy(page: PdfPage, kept: List<Figure>, before: Found): BooleanArray {
        val taken = BooleanArray(page.lines.size)
        for (f in kept) for (i in f.caption) if (i in taken.indices) taken[i] = true
        for (c in before.captions) for (i in c) if (i in taken.indices) taken[i] = true
        for (i in taken.indices) {
            if (!before.taken[i] || taken[i]) continue
            val l = page.lines[i]
            val cx = l.x + l.width / 2f
            val cy = l.y + l.height / 2f
            taken[i] = kept.any { f -> cx >= f.clip.x && cx <= f.clip.x + f.clip.width && cy >= f.clip.y && cy <= f.clip.y + f.clip.height }
        }
        return taken
    }

    // --- one page ---

    private class Box(var left: Float, var top: Float, var right: Float, var bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f
        val area: Float get() = max(0f, width) * max(0f, height)

        fun add(o: Box) {
            left = min(left, o.left)
            top = min(top, o.top)
            right = max(right, o.right)
            bottom = max(bottom, o.bottom)
        }

        fun add(l: Float, t: Float, r: Float, b: Float) {
            left = min(left, l)
            top = min(top, t)
            right = max(right, r)
            bottom = max(bottom, b)
        }

        fun touches(o: Box, d: Float): Boolean = left <= o.right + d && o.left <= right + d && top <= o.bottom + d && o.top <= bottom + d

        fun holds(x: Float, y: Float, d: Float = 0f): Boolean = x >= left - d && x <= right + d && y >= top - d && y <= bottom + d

        /** The share of [o] that lies inside this box. */
        fun covers(o: Box): Float {
            val w = min(right, o.right) - max(left, o.left)
            val h = min(bottom, o.bottom) - max(top, o.top)
            if (w <= 0f || h <= 0f) return 0f
            return w * h / o.area.coerceAtLeast(0.01f)
        }

        fun copy() = Box(left, top, right, bottom)
    }

    /** A line of text of the page as the search sees it. Its box is a little larger than its letters: ascenders and descenders count. */
    private class Line(val index: Int, val l: PdfTextLine) {
        val size: Float = if (l.fontSize.isFinite() && l.fontSize > 0f) l.fontSize else 10f
        val left: Float = l.x
        val right: Float = l.x + max(0f, l.width)
        val top: Float = l.y
        val bottom: Float = l.y + max(0f, l.height)
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f
        val boxTop: Float get() = min(top, bottom - 0.72f * size)
        val boxBottom: Float get() = bottom + 0.22f * size
        val words: Int = TextUtil.wordCount(l.text)
        val letters: Int = l.text.count { it.isLetter() }

        /** Part of a paragraph: lines of several words that follow one another. */
        var prose = false

        /** The distance between the lines of the paragraph it is part of; NaN for a line that stands alone. */
        var pitch = Float.NaN

        /** Its paragraph is set at the distance between lines of the running text of the document, from its first line to its last. */
        var regular = false

        /** For a line that goes on a caption ([tail]): the line that opens it. */
        var head: Line? = null

        /** Part of a paragraph of the running text of the document: prose, in the size of its text. */
        var body = false

        /**
         * [body], and set at the distance between lines that the running text keeps all through the document: the words of a
         * diagram set in two lines in the size of the text are not that. It is what ends a figure.
         */
        var flow = false

        /** How many lines the paragraph it is part of has. */
        var run = 1

        /** A line of a note set beside the text of a scanned page ("Note: ..."). */
        var note = false

        /** Opens the way a caption does ("Figure 3.2", "Tableau 4"), and is not a sentence that only cites a figure. */
        var label: Label? = null

        /** Goes on a caption that a line above opens: never a label of a drawing. */
        var tail = false

        /** The number of an exercise or of an answer ("61.", "4.85"): it names what follows, and stays text. */
        var item = false
        var taken = false
    }

    /**
     * [alone]: nothing follows the number, the label stands alone on its line. [guessed]: the line does not say "Figure": it is
     * set where the book sets its captions, in their type, and the machine that read the page lost the word.
     */
    private class Label(val table: Boolean, val alone: Boolean, val guessed: Boolean = false) {
        /** The caption says its figure is on another page: [NEXT], [PREVIOUS] or [FACING]; 0 when it does not. */
        var elsewhere = 0
    }

    /**
     * "(following page)", "(facing page)", "(page suivante)", "(ci-contre)" right after the label of a caption. A machine that
     * read a scan garbles a letter or two ("Fo/lowing"): the end of the word and "page" are enough.
     */
    private fun elsewhere(text: String): Int {
        val sb = StringBuilder()
        for (c in text) {
            if (sb.length >= 60) break
            if (c.isLetter()) sb.append(c.lowercaseChar())
        }
        val t = sb.toString()
        return when {
            t.contains("owingpage") || t.contains("nextpage") || t.contains("pagesuivante") -> NEXT
            t.contains("viouspage") || t.contains("cedingpage") || t.contains("pageprecedente") || t.contains("pageprécédente") -> PREVIOUS
            t.contains("acingpage") || t.contains("ositepage") || t.contains("cicontre") -> FACING
            else -> 0
        }
    }

    private const val GRAPHIC = 1
    private const val RULE = 2
    private const val BLOCK = 3

    private class Part(val box: Box, val kind: Int, val tint: Boolean)

    private class Picture(val box: Box, val number: Int)

    /** A figure being put together. */
    private class Region(val box: Box) {
        val pictures = ArrayList<Int>()
        var hasPicture = false
        var graphics = 0
        var strokes = 0

        /** The box of what it is drawn of, before any label joined it. */
        val core: Box = box.copy()

        /** Too little drawn to be a figure by itself (a few strokes, loose ink, a grid): it is one when a caption says so. */
        var weak = false

        /** A page that is its own picture, shown whole. */
        var plate = false
        var caption: List<Line> = emptyList()
        var side: Side? = null
        var dead = false

        val pictureOnly: Boolean get() = hasPicture && strokes == 0

        fun merge(o: Region) {
            box.add(o.box)
            core.add(o.core)
            pictures.addAll(o.pictures)
            hasPicture = hasPicture || o.hasPicture
            graphics += o.graphics
            strokes += o.strokes
            weak = weak && o.weak
            if (caption.isEmpty()) {
                caption = o.caption
                side = o.side
            }
            o.dead = true
        }
    }

    private class Candidate(val region: Region, val line: Line, val side: Side, val distance: Float)

    /** One page, with what was found on it and the measures every step needs. */
    private class Scene(val page: PdfPage, val doc: Doc, val em: Float) {
        val lines = ArrayList<Line>(page.lines.size)
        val regions = ArrayList<Region>()

        /** Strokes too long to be characters. */
        val parts = ArrayList<Part>()

        /** Ink the size of a character: the glyphs of a formula, or the small pieces of a drawing. */
        val smalls = ArrayList<Box>()

        /** Frames and tinted grounds that hold text: boxes of the layout. They are drawn matter all the same. */
        val frames = ArrayList<Box>()

        /** The page is a picture of itself: a scan, with its text read by a machine. */
        var scanned = false

        /** The page shows no paper at all: it is printed from edge to edge. */
        var covered = false

        /** The tables of the page, found before the figures: a figure stops at them. */
        val tables = ArrayList<Box>()

        /** Those of the tables given that a caption calls a figure. */
        var figureTables: Set<Int> = emptySet()

        fun live(): List<Region> = regions.filter { !it.dead }
    }

    /**
     * The figures of [page]. [doc] is what is known of the document; while its habits are being learnt, [votes] counts the sides
     * of the captions that leave no doubt.
     */
    private fun find(page: PdfPage, doc: Doc, votes: Votes?, whole: Boolean = false, tables: List<PdfTables.Table> = emptyList(), drawings: Set<Int> = emptySet()): Found {
        val pageWidth = page.width
        val pageHeight = page.height
        val shapes = page.shapes
        if (shapes.size == 0 || !(pageWidth > 0f) || !(pageHeight > 0f)) return empty(page)
        val scene = Scene(page, doc, doc.body.coerceIn(5f, 24f))
        val em = scene.em
        val lines = scene.lines
        // A table found on the page is neither text nor drawing here: its lines and its grid are its own.
        val inTable = HashSet<Int>()
        val figureTables = HashSet<Int>()
        for ((k, t) in tables.withIndex()) {
            // A grid that the book itself calls a figure ("Figure 2.7" right under it or over it) is shown as the book prints it.
            val named =
                !t.labelled && page.lines.any { l ->
                    val label = if (l.text.isBlank()) null else labelOf(l.text, false)
                    if (label == null || label.table || !namesDrawing(l.text)) return@any false
                    val reach = CAPTION_GAP_EMS * max(em, l.fontSize.takeIf { it.isFinite() && it > 0f } ?: em)
                    val along = min(l.x + l.width, t.clip.x + t.clip.width) - max(l.x, t.clip.x) > 0f
                    val under = l.y - (t.clip.y + t.clip.height)
                    val over = t.clip.y - (l.y + l.height)
                    along && ((under >= -0.6f * em && under <= reach) || (over >= -0.6f * em && over <= reach))
                }
            if (named || k in drawings || t.figure) {
                figureTables.add(k)
                continue
            }
            for (i in t.lines) inTable.add(i)
            scene.tables.add(Box(t.clip.x, t.clip.y, t.clip.x + t.clip.width, t.clip.y + t.clip.height))
        }
        scene.figureTables = figureTables
        for ((i, l) in page.lines.withIndex()) {
            if (!l.x.isFinite() || !l.y.isFinite() || l.text.isBlank() || i in inTable) continue
            lines.add(Line(i, l))
        }
        markProse(lines, doc.pitch)
        for (line in lines) line.item = ITEM.containsMatchIn(line.l.text)

        // What the page draws, sorted: pictures, strokes too long to be characters, and the small ink that may be part of a drawing.
        val pictures = ArrayList<Picture>()
        var wholePage = 0
        var wholeNumber = 0
        var picture = 0
        for (i in 0 until shapes.size) {
            val kind = shapes.kinds[i]
            val number = if (kind == PdfShapes.PICTURE) shapes.pictures.getOrElse(picture++) { 0 } else 0
            val w = shapes.width(i)
            val h = shapes.height(i)
            if (!w.isFinite() || !h.isFinite() || w < 0f || h < 0f) continue
            val box = Box(shapes.x(i), shapes.y(i), shapes.x(i) + w, shapes.y(i) + h)
            if (box.right <= 0f || box.bottom <= 0f || box.left >= pageWidth || box.top >= pageHeight) continue
            if (scene.tables.any { it.holds(box.centerX, box.centerY, 1f) }) continue
            val whole = w >= WHOLE_PAGE * pageWidth && h >= WHOLE_PAGE * pageHeight
            if (kind == PdfShapes.PICTURE) {
                if (whole) {
                    // The picture of the page itself: a scan, or the paper of a book that was scanned and read by a machine.
                    if (wholePage++ == 0) wholeNumber = number
                    continue
                }
                if (max(w, h) >= MIN_PICTURE) pictures.add(Picture(box, number))
                continue
            }
            if (whole) continue
            // The furniture of the page: tabs at its edges, bands in its margins.
            if (box.centerX < EDGE * pageWidth || box.centerX > (1f - EDGE) * pageWidth || box.centerY < EDGE * pageHeight || box.centerY > (1f - EDGE) * pageHeight) continue
            val tint = shapes.tones[i] > INK_TONE
            // A tint that runs across the page is a band of the layout, not the fill of a drawing.
            if (tint && (w >= BAND * pageWidth || h >= BAND * pageHeight)) {
                scene.frames.add(box)
                continue
            }
            val long = max(w, h) > GLYPH_EMS * em
            if (!long) {
                if (max(w, h) >= 0.3f) scene.smalls.add(box)
                continue
            }
            val thin = min(w, h) <= max(1.5f, 0.15f * em)
            val part =
                when {
                    thin && kind == PdfShapes.BOX -> Part(box, RULE, tint)
                    thin -> Part(box, if (min(w, h) <= 0.5f) RULE else GRAPHIC, tint)
                    kind == PdfShapes.BOX -> Part(box, BLOCK, tint)
                    else -> Part(box, GRAPHIC, tint)
                }
            if ((part.kind == BLOCK || part.kind == GRAPHIC) && isFrame(part, lines)) {
                scene.frames.add(box)
                continue
            }
            scene.parts.add(part)
        }
        scene.scanned = wholePage > 0
        // Twice its own picture: the one of the file, and what looking at it found (no paper to be seen).
        scene.covered = wholePage >= 2
        // The running text of the document: paragraphs in the size of its text. On a scanned page the sizes are what a machine
        // guessed, and the words of a drawing set in two lines read like a paragraph: there the running text is also known by
        // the distance between its lines, the same all through the book.
        for (line in lines) {
            val exact = abs(line.size - doc.body) <= 1.1f
            line.body =
                when {
                    !scene.scanned || doc.pitch.isNaN() -> line.prose && exact
                    // One line that stands alone, in bold: a title (of a part of a chart, of a section), not the running text.
                    line.pitch.isNaN() -> line.prose && exact && !line.l.bold
                    else -> line.prose && abs(line.size - doc.body) <= 0.25f * doc.body && line.regular
                }
        }

        for ((k, line) in lines.withIndex()) {
            line.label = labelOf(line.l.text, scene.scanned)
            // "...as shown in" / "Figure 4-24. The chart...": a line of a paragraph that happens to start with the name of a
            // figure. The line above it is of the same paragraph and has not ended its sentence.
            val before = lines.getOrNull(k - 1)
            if (line.label != null && before != null && before.label == null && before.words >= 4 && follows(before, line) && !TextUtil.endsWithTerminal(before.l.text)) {
                line.label = null
            }
            line.label?.let { if (!it.table) it.elsewhere = elsewhere(line.l.text) }
        }
        for (line in lines) {
            if (line.label == null) continue
            for (next in captionOf(line, scene)) {
                if (next === line) continue
                next.tail = true
                next.head = line
            }
        }
        // A caption is not the running text, however long its line.
        for (line in lines) if (line.label != null || line.tail) line.body = false
        for (line in lines) {
            line.flow =
                when {
                    scene.scanned -> line.body && (doc.pitch.isNaN() || line.pitch.isNaN() || line.regular)
                    // A paragraph of three lines and more is text, whatever its type: an example, a note, the steps of a solution.
                    line.prose && line.run >= 3 -> true
                    // Two lines in the type of the text, set closer than the text is: the words of a diagram.
                    line.run == 2 && !doc.pitch.isNaN() && !line.regular -> false
                    else -> line.body
                }
        }
        if (scene.scanned) markNotes(lines)

        pictureSeeds(scene, pictures)
        drawingSeeds(scene)

        // A page that is nothing but its picture: a plate, a page printed from edge to edge, a scanned page that could not be
        // read. The page is the figure.
        if (scene.scanned && (scene.covered || lines.isEmpty())) {
            for (r in scene.regions) r.dead = true
            val whole = Region(Box(0f, 0f, pageWidth, pageHeight))
            whole.hasPicture = true
            whole.plate = true
            // Each page of a scan is a picture of its own: it is not "the same thing at the same place" as the others.
            whole.pictures.add(wholeNumber)
            scene.regions.add(whole)
        }
        // The page a caption of the page before points to ("Figure 3 (following page)"): all of it is that figure, its words
        // included, save the running head and what captions it holds itself.
        if (whole && scene.scanned && scene.regions.none { it.plate }) {
            var box: Box? = null
            val all = Region(Box(0f, 0f, 0f, 0f))
            for (r in scene.regions) {
                if (r.dead) continue
                val seen = box
                if (seen == null) box = r.box.copy() else seen.add(r.box)
                all.pictures.addAll(r.pictures)
                r.dead = true
            }
            val words = ArrayList<Line>()
            for (line in lines) {
                if (line.label != null || line.tail) continue
                val inMargin = line.centerY < MARGIN * pageHeight || line.centerY > (1f - MARGIN) * pageHeight
                if (inMargin && (PdfRules.isPageNumber(line.l.text) || PdfRules.isFolioWithTitle(line.l.text) || line.words <= 8)) continue
                words.add(line)
                val seen = box
                if (seen == null) box = Box(line.left, line.boxTop, line.right, line.boxBottom) else seen.add(line.left, line.boxTop, line.right, line.boxBottom)
            }
            val found = box
            if (found != null && found.width >= MIN_WIDTH_EMS * em && found.height >= MIN_HEIGHT_EMS * em) {
                val forced = Region(found)
                forced.hasPicture = true
                forced.pictures.addAll(all.pictures.ifEmpty { listOf(wholeNumber) })
                scene.regions.add(forced)
                // Its words are the figure's only now that there is a figure.
                for (line in words) line.taken = true
            }
        }
        // Nothing is drawn on it: no figure. A scanned page may still hold the caption of a figure printed on the next one.
        // (Unless a caption of a scanned page names what is too faint to have been found: its blank is still to be looked at.)
        val faint = scene.scanned && lines.any { it.label != null && it.label?.table == false }
        if (scene.regions.isEmpty() && scene.frames.isEmpty() && scene.parts.isEmpty() && !faint) return result(scene, emptyList())
        guessCaptions(scene)

        for (r in scene.live()) grow(r, scene)
        captions(scene, votes)
        var rounds = 0
        while (merge(scene) && rounds++ < 8) for (r in scene.live()) grow(r, scene)
        bands(scene)
        if (scene.scanned && !scene.covered) wholeFigure(scene)
        // Captions left over may now find the figure that the joining of its pieces brought within reach.
        captions(scene, null)

        val kept = ArrayList<Region>()
        val dropped = ArrayList<Region>()
        var smallKept = 0
        for (r in scene.live()) {
            val captioned = r.caption.isNotEmpty()
            val tableCaption = captioned && r.caption[0].label?.table == true
            val large = r.core.width >= MIN_WIDTH_EMS * em && r.core.height >= MIN_HEIGHT_EMS * em
            val keep =
                when {
                    r.plate -> true
                    // On a scanned page, what is left of a note whose pale letters the machine read badly: lines of words from
                    // edge to edge, with a few marks among them. Text, not a figure.
                    scene.scanned && !captioned && (textFilled(r, scene) || lines.count { it.note && r.box.holds(it.centerX, it.centerY, 0.5f * em) } >= 2) -> false
                    // A grid of rules, a few strokes: a table or an ornament, unless its caption calls it a figure.
                    !r.hasPicture && (r.weak || r.graphics == 0) -> captioned && !tableCaption && large
                    !r.hasPicture && tableCaption -> false
                    captioned -> true
                    large -> true
                    // Smaller than a figure: a formula or a symbol kept as a picture. The layout's own are dropped later, by
                    // their repetition.
                    // On a scanned page a small block of ink is what a machine could not read, not a picture the file put there.
                    r.pictureOnly && !scene.scanned ->
                        r.core.width >= SMALL_WIDTH_EMS * em && r.core.height >= SMALL_HEIGHT_EMS * em && r.core.area >= SMALL_AREA_EMS * em * em && smallKept++ < MAX_SMALL
                    else -> false
                }
            if (keep) kept.add(r) else dropped.add(r)
        }
        for (r in dropped) release(r, lines, kept)
        // A figure that lies inside another one is part of it: shown apart, the same piece of the page would be shown twice.
        val shown = ArrayList<Region>(kept.size)
        for (r in kept.sortedByDescending { it.box.area }) {
            val outer = shown.firstOrNull { o -> !o.plate && !r.plate && o.box.covers(r.box) >= NESTED }
            if (outer == null) {
                shown.add(r)
                continue
            }
            outer.pictures.addAll(r.pictures)
            if (outer.caption.isEmpty()) {
                outer.caption = r.caption
                outer.side = r.side
            } else {
                // Its own caption goes back to the page, where it is read as a caption.
                for (c in r.caption) c.taken = false
            }
        }
        return result(scene, shown)
    }

    /**
     * True when [r] holds little but lines of words: several of them, of several words each, covering a good part of it. The rows
     * of a table shown as a picture are numbers, not words: they do not count.
     */
    private fun textFilled(r: Region, scene: Scene): Boolean {
        var inside = 0
        var words = 0
        var covered = 0f
        for (line in scene.lines) {
            if (!r.box.holds(line.centerX, line.centerY)) continue
            if (line.letters * 10 < 6 * line.l.text.count { !it.isWhitespace() }) continue
            inside++
            words += line.words
            covered += (line.right - line.left) * (line.boxBottom - line.boxTop)
        }
        return inside >= 3 && words >= 4 * inside && covered >= TEXT_FILLED * r.box.area
    }

    /** Gives back to the page the lines of a figure that is not kept. */
    private fun release(r: Region, lines: List<Line>, kept: List<Region>) {
        for (line in lines) {
            if (!line.taken) continue
            if (!(r.caption.any { it === line } || r.box.holds(line.centerX, line.centerY, 0.5f))) continue
            // What a figure that is kept holds, or is named by, stays that figure's.
            if (kept.any { k -> k !== r && (k.caption.any { it === line } || k.box.holds(line.centerX, line.centerY)) }) continue
            line.taken = false
        }
        r.caption = emptyList()
    }

    // --- running text ---

    /**
     * Marks the lines that are running text: lines of several words that follow one another at the distance of a paragraph's lines,
     * with the short line that ends the paragraph. The labels of a drawing are short, scattered, or set far apart on one line.
     */
    private fun markProse(lines: List<Line>, pitch: Float) {
        var start = 0
        while (start < lines.size) {
            var end = start + 1
            while (end < lines.size && follows(lines[end - 1], lines[end])) end++
            var longs = 0
            var total = 0
            for (k in start until end) {
                if (sentence(lines[k])) longs++
                total += lines[k].words
            }
            val count = end - start
            val prose = (count >= 2 && longs >= 1 && total >= 9) || (count == 1 && sentence(lines[start]) && lines[start].words >= 9)
            if (prose) for (k in start until end) lines[k].prose = true
            if (count >= 2) {
                val steps = FloatArray(count - 1) { lines[start + it + 1].top - lines[start + it].top }
                steps.sort()
                val usual = steps[steps.size / 2]
                // The running text keeps its distance from line to line: a title over two lines of a note, set closer, does not.
                val even = !pitch.isNaN() && steps.count { abs(it - pitch) <= PITCH_SHARE * pitch } * 3 >= steps.size * 2
                for (k in start until end) {
                    lines[k].pitch = usual
                    lines[k].regular = even
                    lines[k].run = count
                }
            }
            start = end
        }
    }

    /**
     * On a scanned page a note set beside the text ("Note: ...") is often printed in a pale colour that a machine reads badly: a
     * few scraps of words on each line, which look like the labels of a drawing. The line that opens a note and the lines set
     * under it are text all the same: they end a figure and are never its labels.
     */
    private fun markNotes(lines: List<Line>) {
        var k = 0
        while (k < lines.size) {
            val first = lines[k++]
            if (first.label != null || !NOTE.containsMatchIn(first.l.text)) continue
            var last = first
            var count = 0
            while (true) {
                last.prose = true
                last.body = true
                last.flow = true
                last.note = true
                val next = lines.getOrNull(k) ?: break
                if (++count >= MAX_NOTE_LINES || next.label != null) break
                val dy = next.top - last.top
                if (dy < 0.5f * last.size || dy > 2.4f * max(last.size, next.size)) break
                val overlap = min(next.right, first.right) - max(next.left, first.left)
                if (overlap < 0.3f * min(next.right - next.left, first.right - first.left) && abs(next.left - first.left) > 2f * first.size) break
                last = next
                k++
            }
        }
    }

    private val NOTE = Regex("^(Notes?|Remarques?|N\\.?B\\.?|Tip|Astuce|Attention|Warning|Caution|Important) ?:")
    private const val MAX_NOTE_LINES = 14

    /**
     * A line that reads as part of a sentence: several words, made of letters, with no blank wide enough to part two columns. The
     * two-letter scraps of an axis ("6a 12p 6p") or of a map that a machine tried to read are not sentences.
     */
    private fun sentence(a: Line): Boolean =
        a.words >= 6 && a.l.gaps.size <= max(1, a.words / 6) && a.l.gaps.none { it.right - it.left >= COLUMN_GAP_EMS * a.size } &&
            a.letters * 10 >= 7 * a.l.text.count { !it.isWhitespace() } && a.letters >= 3 * a.words

    /** True when [b] is the next line of the paragraph [a] is in: same type, right under it, in the same column. */
    private fun follows(a: Line, b: Line): Boolean {
        if (abs(a.size - b.size) > 0.7f) return false
        val dy = b.top - a.top
        if (dy < 0.5f * a.size || dy > 2.1f * a.size) return false
        val overlap = min(a.right, b.right) - max(a.left, b.left)
        if (overlap < 0.5f * min(a.right - a.left, b.right - b.left)) return false
        return abs(a.left - b.left) <= 4f * a.size
    }

    /**
     * A frame or a tinted ground that holds text is a box of the layout (an example, a note, the cell of a table), not a piece of
     * a drawing: it holds paragraphs, or, for a plain rectangle or a tint, more than a few words.
     */
    private fun isFrame(part: Part, lines: List<Line>): Boolean {
        var inside = 0
        var prose = 0
        var words = 0
        for (line in lines) {
            if (!part.box.holds(line.centerX, line.centerY)) continue
            inside++
            words += line.words
            if (line.prose) prose++
        }
        if (prose >= 2) return true
        if (part.tint && inside >= 2) return true
        return part.kind == BLOCK && inside >= 3 && words >= 20
    }

    /** A line that names an exercise or an answer: a number and a full stop, or a number alone ("61.", "4.85", "72. Solve"). */
    private val ITEM = Regex("^\\d{1,3}(?:\\.\\d{1,3})?(?:[.)]$|[.)]\\s|$)")

    // --- captions ---

    private val LABEL =
        Regex(
            // "FIG RE", "F1GURE", "FlGURE": the word as a machine reads it from a scan.
            "^(f ?[i1l|] ?g ?u? ?r ?e|figure|fig|table|tableau|tab|graphique|graph|sch[eé]ma|illustration|diagramme|photo|chart|scheme|planche|plate|carte|map|exhibit|image|" +
                // No letter after the word ("Figures" is not a label); a number may follow it at once ("FIGURE6 14").
                "encadr[eé]|box|listing|algorithme?)(?![\\p{L}])[\\s\\u00A0\\u202F.,:;·|\\-]{0,3}((?:[A-Z][.\\-]?)?\\d+(?:[.\\-–]\\d+)*[a-zA-Z]?|[IVX]{1,5})(?![\\p{L}\\d])",
            RegexOption.IGNORE_CASE,
        )
    private val TABLE_WORDS = setOf("table", "tableau", "tab")

    /** On a scan, what stands where "FIGURE 3-12" should: a few letters, then a number in two parts. */
    private val MISREAD = Regex("^([\\p{L}\\d!|\\\\/ ]{3,10}?)[\\s.,:;·]{0,2}(\\d{1,2}\\s?[-–.·]\\s?\\d{1,2})(?![\\p{L}\\d])")

    /** "FIGURE" in capitals as a machine reads it from a scan: a letter taken for another, a blank in the middle. */
    private val UNNUMBERED = Regex("^[Ff] ?[I1l|!] ?G ?[UuVv]? ?R ?E(?![\\p{L}\\d])")

    private fun labelOf(text: String, scanned: Boolean): Label? {
        if (text.length < 4) return null
        val m = LABEL.find(text)
        if (m != null && text[0].isLetter()) {
            val number = m.groupValues[2]
            if (number.none { it.isDigit() } && number.any { it.isLowerCase() }) return null
            val rest = text.substring(m.range.last + 1)
            if (cites(rest)) return null
            return Label(m.groupValues[1].lowercase() in TABLE_WORDS, rest.count { it.isLetterOrDigit() } < 2)
        }
        if (!scanned) return null
        // A machine that read the page may have garbled the word: enough of "FIGURE" left, and a number, are a label still.
        val w = MISREAD.find(text)
        if (w != null && figureLike(w.groupValues[1])) {
            val rest = text.substring(w.range.last + 1)
            if (cites(rest)) return null
            return Label(table = false, alone = rest.count { it.isLetterOrDigit() } < 2)
        }
        // Or it lost the number, or made a letter of it ("FIGURE l 13", "FIG u RE"): the word in capitals opening a short line
        // that goes on in ordinary letters is a label, where a sentence would not start so.
        val u = UNNUMBERED.find(text)
        if (u != null && text.length <= MAX_UNNUMBERED) {
            val rest = text.substring(u.range.last + 1).trim()
            if (rest.length >= 3 && rest.any { it.isLowerCase() } && rest.count { it.isLetter() } >= 3) return Label(table = false, alone = false)
        }
        return null
    }

    /**
     * What follows the number when a sentence only cites a figure: it goes on in lower case ("Figure 3 shows the...") or with a
     * comma. A caption says what the figure is, and starts anew.
     */
    private fun cites(rest: String): Boolean {
        var i = 0
        while (i < rest.length && (rest[i] == ' ' || rest[i] == '\u00A0')) i++
        if (i >= rest.length) return false
        val c = rest[i]
        if (c != ',') return i > 0 && c.isLowerCase()
        // "Figure 2, which shows..." cites; "FIGURE 2 , Sales by region" is a caption whose number a machine misread.
        var k = i + 1
        while (k < rest.length && (rest[k] == ' ' || rest[k] == '\u00A0')) k++
        return k >= rest.length || !rest[k].isUpperCase()
    }

    /** True when [word] is what is left of "FIGURE" after a machine misread it: most of its letters, in their order. */
    private fun figureLike(word: String): Boolean {
        val sb = StringBuilder()
        for (c in word) {
            when {
                c == '1' || c == 'l' || c == 'L' || c == '!' || c == '|' || c == '/' || c == '\\' -> sb.append('I')
                c == 'v' || c == 'V' -> sb.append('U')
                c.isLetter() -> sb.append(c.uppercaseChar())
                else -> Unit
            }
        }
        if (sb.length < 4 || sb.length > 8) return false
        val target = "FIGURE"
        // The longest run of letters the two share, in order.
        val table = Array(sb.length + 1) { IntArray(target.length + 1) }
        for (a in 1..sb.length) for (b in 1..target.length) {
            table[a][b] = if (sb[a - 1] == target[b - 1]) table[a - 1][b - 1] + 1 else max(table[a - 1][b], table[a][b - 1])
        }
        return table[sb.length][target.length] >= 4
    }

    /**
     * Gives each figure the caption that names it. A caption stands under its figure, above it, or beside it in a margin, close
     * to it; where one caption could belong to two figures (it stands between them), the habit of the book decides, and a book
     * that always puts its captions on one side never has one on the other.
     */
    private fun captions(scene: Scene, votes: Votes?) {
        val em = scene.em
        val regions = scene.live().filter { !it.plate }
        val candidates = ArrayList<Candidate>()
        for (line in scene.lines) {
            val label = line.label ?: continue
            if (line.taken || line.tail || label.elsewhere != 0) continue
            val habit = if (label.table) scene.doc.tables else scene.doc.figures
            val reach = CAPTION_GAP_EMS * max(em, line.size)
            val whole = captionOf(line, scene)
            val tail = whole.last()
            // In a margin the caption is a block: a label alone on its line ("FIGURE 7.4") with its words under it, wider.
            val blockLeft = whole.minOf { it.left }
            val blockRight = whole.maxOf { it.right }
            for (r in regions) {
                if (r.caption.isNotEmpty()) continue
                val b = r.box
                val overlap = min(line.right, b.right) - max(line.left, b.left)
                val within = overlap > 0f || abs(line.centerX - b.centerX) <= 0.5f * b.width + 2f * em
                val under = line.top - b.bottom
                if (within && under >= -0.6f * line.size && under <= reach && !(habit != null && habit.strong && habit.side == Side.ABOVE)) {
                    candidates.add(Candidate(r, line, Side.BELOW, max(0f, under)))
                }
                val over = b.top - tail.bottom
                if (within && over >= -0.6f * line.size && over <= reach && !(habit != null && habit.strong && habit.side == Side.BELOW)) {
                    candidates.add(Candidate(r, line, Side.ABOVE, max(0f, over)))
                }
                // In a margin: its first line level with the top of the drawing, anywhere along its height, or right under its
                // bottom edge.
                val level = line.top >= b.top - 1.5f * em && line.top <= b.bottom + BESIDE_LOW_EMS * em
                val gap = if (blockLeft >= b.right) blockLeft - b.right else if (blockRight <= b.left) b.left - blockRight else -1f
                if (level && gap >= 0f && gap <= BESIDE_GAP_EMS * em && !standsUnder(line, r, regions, scene)) {
                    candidates.add(Candidate(r, line, Side.BESIDE, gap + abs(line.top - b.top)))
                }
            }
        }
        if (candidates.isEmpty()) return
        if (votes != null) {
            // A caption with one possible figure, a figure with one possible caption: the book shows where it puts its captions.
            for (c in candidates) {
                if (c.line.label?.guessed == true) continue
                if (candidates.count { it.line === c.line } == 1 && candidates.count { it.region === c.region } == 1) votes.add(c.line.label?.table == true, c.side)
            }
        }
        fun rank(c: Candidate): Float {
            val habit = if (c.line.label?.table == true) scene.doc.tables else scene.doc.figures
            return (if (habit != null && c.side != habit.side) 1000f else 0f) + (if (c.side == Side.BESIDE) 40f else 0f) + c.distance
        }
        val used = HashSet<Line>()
        for (c in candidates.sortedBy { rank(it) }) {
            if (c.region.caption.isNotEmpty() || c.line in used) continue
            val all = captionOf(c.line, scene)
            if (all.any { it.taken }) continue
            c.region.caption = all
            c.region.side = c.side
            used.add(c.line)
            for (line in all) line.taken = true
            if (votes != null && c.line.label?.table == false && c.line.label?.guessed == false) votes.style(c.line.l, scene.doc.body)
        }
    }

    /**
     * True when [line], which stands beside [r], has another piece of a figure right above it in its own column, with none of the
     * text between them: it is the caption set under a figure that spans the page, of which [r] is the other part, not a caption
     * in a margin.
     */
    private fun standsUnder(line: Line, r: Region, regions: List<Region>, scene: Scene): Boolean {
        for (o in regions) {
            if (o === r || o.dead || o.plate || o.caption.isNotEmpty()) continue
            val b = o.box
            if (min(line.right, b.right) - max(line.left, b.left) < 0.3f * min(line.right - line.left, b.width)) continue
            if (b.bottom > line.top + 0.6f * line.size) continue
            val between =
                scene.lines.any { t ->
                    (t.body || t.label != null || t.tail) && t !== line && t.centerY > b.bottom && t.centerY < line.top &&
                        min(t.right, line.right) - max(t.left, line.left) > 0f
                }
            if (!between) return true
        }
        return false
    }

    /**
     * On a scanned page the machine that read it may have lost the word "Figure" (it is often printed in a pale colour): the
     * caption is there all the same. When the book sets its captions in a type of their own, a line in that type that opens a
     * block where a caption would stand (under a figure or beside it in the margin) is the caption of that figure, if no caption
     * that says its name is there for it.
     */
    private fun guessCaptions(scene: Scene) {
        val style = scene.doc.caption ?: return
        if (!scene.scanned) return
        val em = scene.em
        val page = scene.page
        val lines = scene.lines
        val seeds = scene.live().filter { !it.plate }
        if (seeds.isEmpty()) return
        val habit = scene.doc.figures

        fun styled(l: Line): Boolean = l.l.italic == style.italic && l.l.bold == style.bold && (!style.small || l.size <= (SMALL_TYPE + 0.04f) * scene.doc.body)

        fun beside(line: Line, r: Region): Boolean {
            val b = r.core
            val gap = if (line.left >= b.right) line.left - b.right else if (line.right <= b.left) b.left - line.right else -1f
            val level = line.top >= b.top - 1.5f * em && line.top <= b.bottom + BESIDE_LOW_EMS * em
            return level && gap >= 0f && gap <= BESIDE_GAP_EMS * em
        }

        fun reaches(line: Line, r: Region): Boolean {
            if (beside(line, r)) return true
            if (habit?.side == Side.ABOVE) return false
            val b = r.core
            val under = line.top - b.bottom
            return min(line.right, b.right) - max(line.left, b.left) > 0f && under >= -0.6f * line.size && under <= CAPTION_GAP_EMS * max(em, line.size)
        }

        // Further under a figure, with its own words between them (the names of its rows) and none of the running text.
        fun farUnder(line: Line, r: Region): Boolean {
            if (habit?.side == Side.ABOVE) return false
            val b = r.core
            val under = line.top - b.bottom
            if (under <= 0f || under > FAR_CAPTION_EMS * em || min(line.right, b.right) - max(line.left, b.left) <= 0f) return false
            // A caption closes its figure: nothing is drawn under it. Small words in the middle of a large figure are its own.
            if (seeds.any { it.core.centerY > line.top }) return false
            return lines.none { t -> t !== line && (t.flow || t.label != null) && t.centerY > b.bottom && t.centerY < line.top && min(t.right, max(line.right, b.right)) - max(t.left, min(line.left, b.left)) > 0f }
        }
        // A figure that a caption names needs no other: the caption that reaches it, or one further down the page with none of
        // the running text between them (the rows of one figure, each with its small words, over one caption).
        fun claimed(r: Region): Boolean =
            lines.any { c ->
                val label = c.label ?: return@any false
                if (label.table || label.elsewhere != 0) return@any false
                if (reaches(c, r)) return@any true
                if (c.top < r.core.bottom) return@any false
                lines.none { t -> t.body && t.centerY > r.core.bottom && t.centerY < c.top && min(t.right, r.core.right) - max(t.left, r.core.left) > 0f }
            }
        val free = seeds.filter { !claimed(it) }
        if (free.isEmpty()) return
        for ((k, line) in lines.withIndex()) {
            if (line.label != null || line.tail || line.body || line.item || line.letters < 4 || line.words > MAX_GUESSED_WORDS || !styled(line)) continue
            if (line.centerY < MARGIN * page.height || line.centerY > (1f - MARGIN) * page.height) continue
            // It opens a block: the line before it is not a line of the same type right above it.
            val before = lines.getOrNull(k - 1)
            if (before != null && (styled(before) || before.label != null || before.tail)) {
                val dy = line.top - before.top
                if (dy >= 0.5f * line.size && dy <= 2.6f * line.size && min(before.right, line.right) - max(before.left, line.left) > 0f) continue
            }
            if (seeds.any { it.core.holds(line.centerX, line.centerY, 0.3f * em) }) continue
            // In the margin where the page sets a caption that kept its word, beside a figure of its own: one more caption of
            // that kind, whatever caption stands further down.
            val inCaptionColumn = lines.any { c -> c.label != null && c.label?.guessed == false && c.label?.table == false && min(c.right, line.right) - max(c.left, line.left) > 0.5f * min(c.right - c.left, line.right - line.left) }
            val named = free.any { reaches(line, it) || farUnder(line, it) } || (inCaptionColumn && seeds.any { beside(line, it) })
            if (!named) continue
            line.label = Label(table = false, alone = false, guessed = true)
            for (next in captionOf(line, scene)) {
                if (next === line) continue
                next.tail = true
                next.head = line
            }
        }
    }

    /**
     * The lines of the caption that [start] opens: the lines that follow it in the same type, at the same distance from one
     * another, aligned with it, until the type changes, a wider blank comes, or another caption starts. A label that stands alone
     * on its line ("FIGURE 6.11") may have its description right under it in another type; the running text of the page is never
     * part of a caption that a lone label opens.
     */
    private fun captionOf(start: Line, scene: Scene): List<Line> {
        val lines = scene.lines
        val out = arrayListOf(start)
        var previous = start
        var style = start
        var pitch = Float.NaN
        var widest = start.right
        var at = lines.indexOf(start) + 1
        val alone = start.label?.alone == true
        while (at < lines.size && out.size < MAX_CAPTION_LINES) {
            val next = lines[at++]
            val dy = next.top - previous.top
            // A piece of the same printed line (an index, an exponent set apart): it belongs to the line.
            if (abs(dy) < 0.5f * style.size && next.left >= previous.right - 2f && next.left - previous.right <= 3f * style.size) {
                out.add(next)
                previous = next
                continue
            }
            val first = out.size == 1
            if (first && alone) {
                // Under a label that stands alone: its description, set close under it and with it; never the text of the page.
                if (next.body || next.label != null || next.item) break
                if (dy < 0.5f * start.size || dy > 1.9f * max(start.size, next.size)) break
                if (abs(next.left - start.left) > 0.6f * start.size && abs(next.centerX - start.centerX) > start.size) break
                if (next.l.bold != start.l.bold && abs(next.size - start.size) <= 0.7f && abs(next.left - start.left) > 0.6f * start.size) break
                style = next
            } else {
                if (abs(next.size - style.size) > 0.7f) break
                if (dy < 0.5f * style.size || dy > (if (pitch.isNaN()) 2.6f * style.size else 1.25f * pitch)) break
                val aligned =
                    abs(next.left - previous.left) <= 0.6f * style.size || abs(next.left - start.left) <= 0.6f * style.size ||
                        abs(next.centerX - start.centerX) <= style.size || (out.size >= 2 && abs(next.left - out[1].left) <= 0.6f * style.size)
                if (!aligned) break
                val ended = TextUtil.endsWithTerminal(previous.l.text)
                if (next.label != null && ended) break
                // The caption has said its last sentence on a short line: what follows in the same type is the text.
                if (ended && previous.right < widest - 2f * style.size && TextUtil.startsUpper(next.l.text)) break
            }
            // A line printed on another figure belongs to that figure.
            if (scene.regions.any { r -> !r.dead && !r.plate && r.core.holds(next.centerX, next.centerY) }) break
            out.add(next)
            if (pitch.isNaN() && !(first && alone)) pitch = dy
            widest = max(widest, next.right)
            previous = next
        }
        return out
    }

    // --- what a figure starts from ---

    /**
     * The pictures of the page, those that touch taken together (a picture cut in tiles). A picture under the running text is
     * the ground of a box (a shadow, a texture), not a figure; on a scan, so is a block that is all text (a note in a tinted box).
     */
    private fun pictureSeeds(scene: Scene, pictures: List<Picture>) {
        val n = pictures.size
        if (n == 0) return
        val parent = IntArray(n) { it }

        fun root(i: Int): Int {
            var r = i
            while (parent[r] != r) r = parent[r]
            return r
        }
        for (i in 0 until n) for (j in i + 1 until n) {
            if (pictures[i].box.touches(pictures[j].box, TOUCH)) parent[root(i)] = root(j)
        }
        val byRoot = LinkedHashMap<Int, Region>()
        for (i in 0 until n) {
            val p = pictures[i]
            val region = byRoot.getOrPut(root(i)) { Region(p.box.copy()) }
            region.box.add(p.box)
            region.core.add(p.box)
            region.hasPicture = true
            region.pictures.add(p.number)
        }
        for (r in byRoot.values) {
            var body = 0
            var inside = 0
            var words = 0
            var covered = 0f
            for (line in scene.lines) {
                if (!r.core.holds(line.centerX, line.centerY)) continue
                inside++
                words += line.words
                if (line.body) body++
                covered += (line.right - line.left) * (line.boxBottom - line.boxTop)
            }
            if (body >= 2) continue
            // On a scan the ink of the text was taken out before the blocks were found: a block that is mostly lines of several
            // words is what was left of a box of text.
            if (scene.scanned && inside >= 2 && words >= 4 * inside && covered >= TEXT_FILLED * r.core.area) continue
            scene.regions.add(r)
        }
    }

    /**
     * The drawings of the page: strokes and shapes that touch one another. A plot has axes and a curve, a diagram boxes and
     * arrows. Too few strokes, straight rules only (a ruled table), or small ink gathered loosely: the drawing is kept as a weak
     * one, which only a caption can make a figure.
     */
    private fun drawingSeeds(scene: Scene) {
        val em = scene.em
        val parts = scene.parts
        val n = parts.size
        val joined = BooleanArray(scene.smalls.size)
        if (n > 0) {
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
            val order = (0 until n).sortedBy { parts[it].box.left }
            for (a in 0 until n) {
                val i = order[a]
                var b = a + 1
                while (b < n && parts[order[b]].box.left <= parts[i].box.right + TOUCH) {
                    val j = order[b]
                    if (parts[i].box.touches(parts[j].box, TOUCH)) parent[root(i)] = root(j)
                    b++
                }
            }
            val byRoot = LinkedHashMap<Int, Region>()
            for (i in 0 until n) {
                val p = parts[i]
                val region = byRoot.getOrPut(root(i)) { Region(p.box.copy()) }
                region.box.add(p.box)
                region.core.add(p.box)
                if (p.kind == GRAPHIC) region.graphics++
                region.strokes++
            }
            for (r in byRoot.values) {
                // Drawn over a picture (an arrow, a frame on a photograph): it is in the picture's figure already.
                if (scene.regions.any { it.hasPicture && it.core.covers(r.core) >= 0.6f }) continue
                if (r.core.width < MIN_WIDTH_EMS * em || r.core.height < MIN_HEIGHT_EMS * em) continue
                var strokes = r.strokes
                for ((k, s) in scene.smalls.withIndex()) {
                    if (r.core.holds(s.centerX, s.centerY, 0.5f * em)) {
                        strokes++
                        joined[k] = true
                    }
                }
                r.weak = strokes < MIN_STROKES || r.graphics == 0
                r.strokes = strokes
                scene.regions.add(r)
            }
        }
        looseSeeds(scene, joined)
    }

    /**
     * Small ink that stands together over a wide area, with words printed among it: a diagram drawn in short strokes. The glyphs
     * of formulas are small ink too, so that such a gathering is only ever a weak drawing: a caption has to name it.
     */
    private fun looseSeeds(scene: Scene, joined: BooleanArray) {
        val em = scene.em
        val boxes = ArrayList<Box>()
        for ((k, s) in scene.smalls.withIndex()) if (!joined[k]) boxes.add(s)
        if (boxes.size < MIN_LOOSE) return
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
        val reach = LOOSE_GAP_EMS * em
        val order = (0 until n).sortedBy { boxes[it].left }
        for (a in 0 until n) {
            val i = order[a]
            var b = a + 1
            while (b < n && boxes[order[b]].left <= boxes[i].right + reach) {
                val j = order[b]
                if (boxes[i].touches(boxes[j], reach)) parent[root(i)] = root(j)
                b++
            }
        }
        val byRoot = HashMap<Int, Region>()
        for (i in 0 until n) {
            val region = byRoot.getOrPut(root(i)) { Region(boxes[i].copy()) }
            region.box.add(boxes[i])
            region.core.add(boxes[i])
            region.strokes++
        }
        for (r in byRoot.values) {
            if (r.strokes < MIN_LOOSE || r.core.width < LOOSE_WIDTH_EMS * em || r.core.height < LOOSE_HEIGHT_EMS * em) continue
            if (scene.regions.any { it.core.covers(r.core) >= 0.6f }) continue
            // Words among the ink: the labels of a drawing. A block of formulas has none, and running text is not a label.
            if (scene.lines.count { !it.prose && r.core.holds(it.centerX, it.centerY) } < 2) continue
            r.weak = true
            r.graphics = 1
            scene.regions.add(r)
        }
    }

    // --- growing ---

    /**
     * Lets [r] take in what is printed with it. Everything printed on it is the figure's, save the running text and a title set
     * over a photograph. A drawing, and any figure of a scanned page, also takes the short lines right beside it (the numbers
     * along an axis, a legend, the letter of a part) and, for a drawing, the small ink and the loose strokes that stand against
     * it. A picture of a page born digital keeps to itself: what is printed beside it is the text of the page.
     */
    private fun grow(r: Region, scene: Scene) {
        if (r.dead) return
        val em = scene.em
        val box = r.box
        if (!r.hasPicture) {
            // Small ink and loose strokes against it: arrow heads, the ticks of an axis, the box of a legend.
            for (s in scene.smalls) {
                if (box.holds(s.left, s.top) && box.holds(s.right, s.bottom)) continue
                if (box.touches(s, 0.6f * em) && (s.width <= 0.6f * box.width + 2f * em && s.height <= 0.6f * box.height + 2f * em)) {
                    box.add(s)
                    r.core.add(s)
                }
            }
            for (p in scene.parts) {
                val b = p.box
                if (box.holds(b.left, b.top) && box.holds(b.right, b.bottom)) continue
                if (!box.touches(b, 0.6f * em)) continue
                // A rule that runs on far beyond the figure is the rule of a box or of the page, not part of the figure.
                if (b.left < box.left - 2f * em - 0.15f * box.width || b.right > box.right + 2f * em + 0.15f * box.width) continue
                if (b.top < box.top - 2f * em - 0.15f * box.height || b.bottom > box.bottom + 2f * em + 0.15f * box.height) continue
                box.add(b)
                r.core.add(b)
            }
        }
        val beside = !r.plate && (scene.scanned || !r.pictureOnly)
        // Titles set over a picture are few: many large lines on it are its own words (a poster, a slide).
        val titles = scene.lines.count { !it.taken && box.holds(it.centerX, it.centerY) && it.size >= TITLE_EMS * em && it.letters >= 3 }
        var again = true
        while (again) {
            again = false
            for (line in scene.lines) {
                if (line.taken || line.label != null || line.tail) continue
                val inside = box.holds(line.centerX, line.centerY, 0.3f * em)
                if (inside) {
                    if (line.body && !r.plate) continue
                    if (line.size >= TITLE_EMS * em && line.letters >= 3 && titles <= MAX_TITLES) continue
                } else {
                    if (!beside || line.prose || line.item || !joins(r, line, scene)) continue
                }
                // A line that stands on another figure is that figure's.
                if (scene.regions.any { o -> o !== r && !o.dead && !o.plate && o.core.holds(line.centerX, line.centerY) }) continue
                line.taken = true
                if (!r.plate) box.add(line.left, line.boxTop, line.right, line.boxBottom)
                again = true
            }
        }
    }

    /** True when [line], printed beside [r], is a label of it. */
    private fun joins(r: Region, line: Line, scene: Scene): Boolean {
        val em = scene.em
        val box = r.box
        if (!labelLike(line)) return false
        // Near what is drawn: label by label, a figure must not climb a column of short lines (the steps of a calculation).
        val far = GROW_REACH_EMS * em
        if (line.boxBottom < r.core.top - far || line.boxTop > r.core.bottom + far) return false
        val gapLabel = LABEL_GAP_EMS * max(em, min(line.size, 1.5f * em))
        val overlapX = min(line.right, box.right) - max(line.left, box.left)
        val alongX = overlapX >= 0.5f * (line.right - line.left) || (line.centerX >= box.left - em && line.centerX <= box.right + em)
        val above = box.top - line.bottom
        val below = line.top - box.bottom
        if (alongX && below >= -0.4f * em && below <= gapLabel) return true
        // Right above a figure, a title of the text stays text; the title of the drawing goes with the drawing.
        if (alongX && above >= -0.4f * em && above <= gapLabel) return !introducesText(line, scene)
        val level = line.centerY >= box.top - 0.5f * em && line.centerY <= box.bottom + 0.5f * em
        val side = if (line.left >= box.right) line.left - box.right else if (line.right <= box.left) box.left - line.right else -1f
        if (level && side >= 0f && side <= SIDE_GAP_EMS * em) return true
        // The numbers along an axis stand in a column or in a row: one that sticks out beyond the drawing follows the others.
        val reach = AXIS_REACH_EMS * em
        if ((alongX || (side >= 0f && side <= SIDE_GAP_EMS * em)) && (above in 0f..reach || below in 0f..reach)) {
            return scene.lines.any { o -> o.taken && o !== line && abs(o.size - line.size) <= 1.5f && (abs(o.right - line.right) <= 3f || abs(o.left - line.left) <= 3f) && box.holds(o.centerX, o.centerY, em) }
        }
        return false
    }

    /**
     * True for a short line set apart by its weight or its size that the running text follows: the title of a section, "Solution".
     * Such a line stays text. The title of a drawing has the drawing under it, not text, and goes with the drawing.
     */
    private fun introducesText(line: Line, scene: Scene): Boolean {
        if (!(line.l.bold || line.size >= 1.15f * scene.em) || line.letters < 3) return false
        for (o in scene.lines) {
            // The words of a drawing set in two lines read like a paragraph: what a title introduces is the running text, or,
            // on a page born digital, a paragraph of some length in another type (a note, an exercise).
            if (o === line || !(o.flow || (!scene.scanned && o.prose && o.run >= 3))) continue
            val under = o.top - line.bottom
            if (under < -0.5f * line.size || under > 3.2f * max(line.size, o.size)) continue
            if (min(o.right, line.right) - max(o.left, line.left) > 0f) return true
        }
        return false
    }

    /** A line that reads as a label and not as a sentence: a few words, or words set far apart, or numbers. */
    private fun labelLike(line: Line): Boolean {
        if (line.words <= 5) return true
        if (line.l.gaps.size >= 2 && line.l.gaps.size * 2 >= line.words - 1) return true
        if (line.l.monospace && WIDE_BLANK.containsMatchIn(line.l.text)) return true
        return line.letters * 3 < line.l.text.count { !it.isWhitespace() }
    }

    private val WIDE_BLANK = Regex(" {3,}")

    /**
     * Joins the pieces of one figure: pictures and drawings that overlap, that all but touch, or that stand in a row or a column
     * of pieces of one size with nothing of the text between them (the panels of a figure, a picture cut in strips). Two figures
     * that each have their caption, or each their number in a list of exercises, are two figures. True when two were joined.
     */
    private fun merge(scene: Scene): Boolean {
        val regions = scene.regions
        var merged = false
        var again = true
        while (again) {
            again = false
            loop@ for (i in regions.indices) {
                val a = regions[i]
                if (a.dead || a.plate) continue
                for (j in i + 1 until regions.size) {
                    val b = regions[j]
                    if (b.dead || b.plate) continue
                    if (a.caption.isNotEmpty() && b.caption.isNotEmpty()) continue
                    val one = overlap(a.box, b.box) || (near(a.box, b.box, scene) && !textBetween(a.box, b.box, scene.lines) && !(numbered(a, scene) && numbered(b, scene)))
                    if (!one) continue
                    a.merge(b)
                    merged = true
                    again = true
                    continue@loop
                }
            }
        }
        return merged
    }

    /** True when the number of an exercise stands right above [r] or at its top left: the figure is that exercise's own. */
    private fun numbered(r: Region, scene: Scene): Boolean {
        val em = scene.em
        for (line in scene.lines) {
            if (!line.item || line.taken) continue
            val above = r.box.top - line.bottom
            if (above >= -1.2f * em && above <= 2.5f * em && line.left <= r.box.right && line.right >= r.box.left - 3f * em) return true
        }
        return false
    }

    /** Two figures that cover the same ground are one: shown apart, the page would be shown twice. */
    private fun overlap(a: Box, b: Box): Boolean {
        val w = min(a.right, b.right) - max(a.left, b.left)
        val h = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (w <= 0f || h <= 0f) return false
        return w * h >= 0.15f * min(a.area, b.area)
    }

    private fun near(a: Box, b: Box, scene: Scene): Boolean {
        val em = scene.em
        if (a.touches(b, TOUCH)) return true
        val aligned = 0.04f * scene.page.width
        val overlapX = min(a.right, b.right) - max(a.left, b.left)
        if (overlapX >= 0.5f * min(a.width, b.width)) {
            val gap = max(a.top, b.top) - min(a.bottom, b.bottom)
            val same = abs(a.left - b.left) <= aligned && abs(a.right - b.right) <= aligned
            return gap <= (if (same) STACK_GAP_EMS else JOIN_GAP_EMS) * em
        }
        val overlapY = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (overlapY >= 0.5f * min(a.height, b.height)) {
            val gap = max(a.left, b.left) - min(a.right, b.right)
            val same = abs(a.top - b.top) <= aligned && abs(a.bottom - b.bottom) <= aligned
            return gap <= (if (same) STACK_GAP_EMS else JOIN_GAP_EMS) * em
        }
        return false
    }

    /**
     * True when a line of the text (running text, a caption, a title, the number of an exercise) stands in the blank between [a]
     * and [b]: level with the blank, and under (or beside) the two, even when it starts further out than they do, as a caption
     * set at the margin does.
     */
    private fun textBetween(a: Box, b: Box, lines: List<Line>): Boolean {
        val stacked = min(a.right, b.right) - max(a.left, b.left) >= max(a.top, b.top) - min(a.bottom, b.bottom) && min(a.bottom, b.bottom) <= max(a.top, b.top)
        val left = min(a.left, b.left)
        val right = max(a.right, b.right)
        val top = min(a.top, b.top)
        val bottom = max(a.bottom, b.bottom)
        for (line in lines) {
            // A caption between the two parts them, whichever of them it was given to; the other lines taken are labels.
            if (line.taken && line.label == null && !line.tail) continue
            if (a.holds(line.centerX, line.centerY) || b.holds(line.centerX, line.centerY)) continue
            val between =
                if (stacked) {
                    line.centerY > min(a.bottom, b.bottom) && line.centerY < max(a.top, b.top) && line.right > left && line.left < right
                } else {
                    line.centerX > min(a.right, b.right) && line.centerX < max(a.left, b.left) && line.bottom > top && line.top < bottom
                }
            if (!between) continue
            if (line.prose || line.label != null || line.tail || line.item || line.words >= 3) return true
        }
        return false
    }

    // --- between the text and a caption ---

    /**
     * A caption says more than what was found of its figure: between the running text and the caption that names it, what the
     * page draws is that figure. Every piece found in that blank is joined to it; on a scanned page, and for a drawing, the lines
     * printed there are its labels. Where no figure was found but the blank holds drawn matter (boxes with their words, strokes),
     * that matter is the figure. A blank that holds nothing is not a figure: its caption names one of another page. Titles of
     * the text are no part of it: the blank stops at them.
     */
    private fun bands(scene: Scene) {
        for (line in scene.lines.sortedBy { it.top }) {
            val label = line.label ?: continue
            if (label.table || line.tail || label.elsewhere != 0) continue
            val owner = scene.regions.firstOrNull { !it.dead && it.caption.isNotEmpty() && it.caption[0] === line }
            if (owner == null && line.taken) continue
            if (owner != null && owner.plate) continue
            if (owner != null) {
                band(scene, line, owner, owner.side == Side.BESIDE || owner.side == Side.BELOW)
                continue
            }
            // No figure yet: it is above its caption, unless this book puts its captions above. A book that has no firm habit
            // is tried both ways.
            val habit = scene.doc.figures
            val above = habit?.side != Side.ABOVE
            if (band(scene, line, null, above)) continue
            if (habit == null || !habit.strong) band(scene, line, null, !above)
        }
    }

    /**
     * The figure of the caption that [line] opens, looked for [above] it or under it: what was found of it ([owner]) is extended,
     * or the figure is made of what the blank holds. True when the caption has a figure in the end.
     */
    private fun band(scene: Scene, line: Line, owner: Region?, above: Boolean): Boolean {
        val em = scene.em
        val page = scene.page
        val lines = scene.lines
        // A caption set in the margin names what stands beside it: the figure runs up from the foot of what was found of it,
        // in its own column, and nothing of the margin is part of it.
        val beside = owner != null && owner.side == Side.BESIDE
        val caption = owner?.caption ?: captionOf(line, scene)
        if (owner == null && caption.any { it.taken }) return false
        val captionLeft = caption.minOf { it.left }
        val captionRight = caption.maxOf { it.right }
        var edge = if (above) caption.minOf { it.boxTop } else caption.maxOf { it.boxBottom }
        var left = captionLeft
        var right = captionRight
        var marginLeft = 0f
        var marginRight = page.width
        if (owner != null && beside) {
            edge = owner.box.bottom
            left = owner.box.left
            right = owner.box.right
            if (captionRight <= owner.box.left + em) marginLeft = captionRight - 1f else if (captionLeft >= owner.box.right - em) marginRight = captionLeft + 1f
        } else if (owner != null) {
            left = min(left, owner.box.left)
            right = max(right, owner.box.right)
        }
        // The blank ends at the nearest running text, caption or title of the text above (or under) the caption, or at the
        // margin. Sideways it ends at the running text printed beside it, on a page where text stands beside a figure.
        var top = 0f
        var bottom = 0f
        var sideLeft = 0f
        var sideRight = page.width
        var side = if (above) Side.BELOW else Side.ABOVE
        var rounds = 0
        while (rounds++ < 6) {
            var limit = if (above) MARGIN * page.height else (1f - MARGIN) * page.height
            for (o in lines) {
                if (caption.any { it === o }) continue
                if (tableText(o, scene)) continue
                if (!(o.flow || o.label != null || o.tail || (!o.taken && introducesText(o, scene)))) continue
                val overlap = min(o.right, right) - max(o.left, left)
                // The captions set in the same margin, higher up, each end the figure above them.
                val sameMargin = beside && (o.label != null || o.tail) && min(o.right, captionRight) - max(o.left, captionLeft) > 0f
                if (overlap < 0.3f * min(o.right - o.left, right - left) && !sameMargin) continue
                if (above && o.boxBottom <= edge + 0.5f * em && o.boxBottom > limit) limit = o.boxBottom
                if (!above && o.boxTop >= edge - 0.5f * em && o.boxTop < limit) limit = o.boxTop
            }
            // Another figure's caption ends the blank too, wherever it stands.
            for (r in scene.regions) {
                if (r.dead || r === owner || r.caption.isEmpty() || printedTable(r, scene)) continue
                if (min(r.box.right, right) - max(r.box.left, left) <= 0f) continue
                if (above && r.box.bottom <= edge + 0.5f * em && r.box.bottom > limit) limit = r.box.bottom
                if (!above && r.box.top >= edge - 0.5f * em && r.box.top < limit) limit = r.box.top
            }
            // A table of the page ends it as well.
            for (t in scene.tables) {
                if (min(t.right, right) - max(t.left, left) <= 0f) continue
                if (above && t.bottom <= edge + 0.5f * em && t.bottom > limit) limit = t.bottom
                if (!above && t.top >= edge - 0.5f * em && t.top < limit) limit = t.top
            }
            top = if (above) limit else edge
            bottom = if (above) edge else limit
            sideLeft = marginLeft
            sideRight = marginRight
            for (o in lines) {
                if (!o.flow || o.centerY <= top || o.centerY >= bottom) continue
                if (o.right <= left + em && o.right > sideLeft) sideLeft = o.right
                if (o.left >= right - em && o.left < sideRight) sideRight = o.left
            }
            var newLeft = left
            var newRight = right
            // Beside a margin the figure grows from what was found of it, piece by piece: what stands far from it across the
            // page is something else.
            val reach = if (beside) BESIDE_REACH_EMS * em else Float.MAX_VALUE
            for (o in lines) {
                if (o.flow || ((o.taken || o.label != null || o.tail) && !tableText(o, scene)) || o.centerY <= top || o.centerY >= bottom) continue
                if (o.left < sideLeft - 1f || o.right > sideRight + 1f) continue
                if (o.left > right + reach || o.right < left - reach) continue
                newLeft = min(newLeft, o.left)
                newRight = max(newRight, o.right)
            }
            for (r in scene.regions) {
                if (r.dead || r.plate || (r.caption.isNotEmpty() && !printedTable(r, scene)) || r.box.centerY <= top || r.box.centerY >= bottom) continue
                if (r.box.centerX < sideLeft || r.box.centerX > sideRight) continue
                if (r.box.left > right + reach || r.box.right < left - reach) continue
                newLeft = min(newLeft, max(r.box.left, sideLeft))
                newRight = max(newRight, min(r.box.right, sideRight))
            }
            if (newLeft >= left - 0.5f && newRight <= right + 0.5f) break
            left = newLeft
            right = newRight
        }
        if (bottom - top < em) return owner != null
        // Every piece found in the blank is this figure.
        var region = owner
        for (r in scene.regions) {
            if (r.dead || r.plate || r === region) continue
            val table = printedTable(r, scene)
            if (r.caption.isNotEmpty() && !table) continue
            if (r.box.centerY <= top || r.box.centerY >= bottom || r.box.centerX < sideLeft || r.box.centerX > sideRight) continue
            if (min(r.box.right, right) - max(r.box.left, left) <= 0f) continue
            if (table) {
                // The table printed in a figure of a scanned page: its title is one of the figure's own words.
                for (c in r.caption) c.taken = false
                r.caption = emptyList()
                r.side = null
            }
            if (region == null) region = r else region.merge(r)
        }
        if (region == null) {
            // No figure was found there. Boxes with their words, strokes, the dots of a plot: what is drawn in the blank
            // is the figure.
            region = drawnIn(scene, left, top, right, bottom, sideLeft, sideRight)
            if (region == null && above && scene.scanned) {
                // Nothing above it: a caption set in a margin names what is drawn beside it.
                val column = columnBeside(scene, caption) ?: return false
                left = column.left
                right = column.right
                top = column.top
                bottom = column.bottom
                sideLeft = left
                sideRight = right
                side = Side.BESIDE
                // What was found of it there, however little; or else what the page draws there.
                for (r in scene.regions) {
                    if (r.dead || r.plate || r.caption.isNotEmpty()) continue
                    if (r.box.centerY <= top || r.box.centerY >= bottom || r.box.centerX < sideLeft || r.box.centerX > sideRight) continue
                    if (region == null) region = r else region.merge(r)
                }
                if (region == null) region = drawnIn(scene, left, top, right, bottom, sideLeft, sideRight)
            }
            if (region == null) return false
            if (region !in scene.regions) scene.regions.add(region)
        }
        if (owner == null) {
            region.caption = caption
            region.side = side
            for (c in caption) c.taken = true
        }
        // The lines printed in the blank are the labels of the figure: all of them on a scan and for a drawing. A picture of
        // a page born digital has its words in itself: only the short lines level with it (the name of each strip) or set
        // between it and its caption (the letter of each part) are its labels.
        val all = scene.scanned || !region.pictureOnly
        var again = true
        while (again) {
            again = false
            for (o in lines) {
                if (o.taken || o.flow || ((o.label != null || o.tail) && !tableText(o, scene))) continue
                if (o.centerY <= top || o.centerY >= bottom) continue
                val inside = region.box.holds(o.centerX, o.centerY, 0.3f * em)
                if (!inside) {
                    if (o.left < sideLeft - 1f || o.right > sideRight + 1f) continue
                    if (introducesText(o, scene)) continue
                    val box = region.box
                    if (all) {
                        if (min(o.right, box.right + 2f * em) - max(o.left, box.left - 2f * em) <= 0f) continue
                        if (!scene.scanned) {
                            // On a page born digital the labels of a drawing stand near what is drawn, and the numbered steps
                            // printed under a figure ("1. Set x to zero") are text. A number alone is the number of an axis.
                            if (o.prose || (o.item && (o.words >= 2 || o.l.text.trimEnd().endsWith('.') || o.l.text.trimEnd().endsWith(')')))) continue
                            val reach = GROW_REACH_EMS * em
                            if (o.boxBottom < region.core.top - reach || o.boxTop > region.core.bottom + reach) continue
                        }
                    } else {
                        if (o.prose || o.item || !labelLike(o)) continue
                        val gap = if (o.left >= box.right) o.left - box.right else if (o.right <= box.left) box.left - o.right else -1f
                        val level = o.centerY >= box.top && o.centerY <= box.bottom && gap >= 0f && gap <= SIDE_GAP_EMS * em
                        val along = min(o.right, box.right) - max(o.left, box.left) > 0f
                        val towards = along && (if (side == Side.ABOVE) o.centerY < box.top else o.centerY > box.bottom)
                        if (!level && !towards) continue
                    }
                    // Taking it must not stretch the figure over the running text: the last words of a caption set out in the
                    // margin, level with the end of a paragraph, stay where they are.
                    val wide = region.box.copy()
                    wide.add(o.left, o.boxTop, o.right, o.boxBottom)
                    if (lines.any { f -> f.flow && !f.taken && wide.holds(f.centerX, f.centerY) && !region.box.holds(f.centerX, f.centerY) }) continue
                }
                o.taken = true
                region.box.add(o.left, o.boxTop, o.right, o.boxBottom)
                again = true
            }
        }
        return true
    }

    /**
     * On a scanned page, the title of a table ("Table 12.") and what goes on it: when it stands inside what a caption calls a
     * figure, it is a table printed in that figure (a page of a report shown as a picture), not a table of the book.
     */
    private fun tableText(o: Line, scene: Scene): Boolean = scene.scanned && (o.label?.table == true || (o.tail && o.head?.label?.table == true))

    /** The rules of such a table, which its title had claimed. */
    private fun printedTable(r: Region, scene: Scene): Boolean = scene.scanned && !r.hasPicture && r.caption.isNotEmpty() && r.caption[0].label?.table == true

    /**
     * Where the figure of a caption set in a margin stands: beside it, from the text above down to the foot of the caption. Null
     * when the caption is not in a margin (running text stands in its column) or has no room beside it.
     */
    private fun columnBeside(scene: Scene, caption: List<Line>): Box? {
        val em = scene.em
        val page = scene.page
        val cl = caption.minOf { it.left }
        val cr = caption.maxOf { it.right }
        val ct = caption.minOf { it.boxTop }
        val cb = caption.maxOf { it.boxBottom }
        if (scene.lines.any { it.body && min(it.right, cr) - max(it.left, cl) > 0.3f * (cr - cl) }) return null
        val toRight = (cl + cr) / 2f < page.width / 2f
        val left = if (toRight) cr + 1f else EDGE * page.width
        val right = if (toRight) (1f - EDGE) * page.width else cl - 1f
        if (right - left < MIN_WIDTH_EMS * em) return null
        var top = MARGIN * page.height
        for (o in scene.lines) {
            if (caption.any { it === o } || tableText(o, scene)) continue
            if (!(o.body || o.label != null || o.tail || (!o.taken && introducesText(o, scene)))) continue
            val inColumn = min(o.right, right) - max(o.left, left) > 0f
            val sameMargin = (o.label != null || o.tail) && min(o.right, cr) - max(o.left, cl) > 0f
            if (!inColumn && !sameMargin) continue
            if (o.boxBottom <= ct + 0.5f * em && o.boxBottom > top) top = o.boxBottom
        }
        for (r in scene.regions) {
            if (r.dead || r.caption.isEmpty() || min(r.box.right, right) - max(r.box.left, left) <= 0f) continue
            if (r.box.bottom <= ct + 0.5f * em && r.box.bottom > top) top = r.box.bottom
        }
        val bottom = cb + em
        return if (bottom - top < MIN_HEIGHT_EMS * em) null else Box(left, top, right, bottom)
    }

    /**
     * What the page draws inside a blank, when no figure was found there: frames and tints with their words, strokes, small ink.
     * Enough of it, over enough ground, is a figure that a caption names; null otherwise.
     */
    private fun drawnIn(scene: Scene, left: Float, top: Float, right: Float, bottom: Float, sideLeft: Float, sideRight: Float): Region? {
        val em = scene.em
        var box: Box? = null
        var count = 0
        fun take(b: Box) {
            if (b.centerY <= top || b.centerY >= bottom || b.centerX < sideLeft || b.centerX > sideRight) return
            // Only what lies in the blank: a frame that runs on over the text beyond it is the frame of something else.
            if (b.top < top - em || b.bottom > bottom + em) return
            val found = box
            if (found == null) box = b.copy() else found.add(b)
            count++
        }
        for (f in scene.frames) take(f)
        for (p in scene.parts) take(p.box)
        var small = 0
        var dots: Box? = null
        for (s in scene.smalls) {
            if (s.centerY <= top || s.centerY >= bottom || s.centerX < sideLeft || s.centerX > sideRight) continue
            small++
            val seen = dots
            if (seen == null) dots = s.copy() else seen.add(s)
        }
        // Nothing but small ink, and plenty of it: the dots of a plot, a drawing in fine strokes.
        if (box == null && small >= MIN_DOTS) {
            box = dots
            count = MIN_STROKES
        }
        // On a scanned page a faint figure may leave little but its words: the numbers of its axes, the names of its parts, the
        // rows of a table shown as a picture. A few short lines scattered in the blank that a caption names are that figure,
        // with what little is drawn among them.
        if (scene.scanned) {
            var words: Box? = null
            var labels = 0
            for (o in scene.lines) {
                if (o.taken || o.body || o.prose || o.label != null || o.tail || !labelLike(o)) continue
                if (o.centerY <= top || o.centerY >= bottom || o.left < sideLeft - 1f || o.right > sideRight + 1f) continue
                labels++
                val seen = words
                if (seen == null) words = Box(o.left, o.boxTop, o.right, o.boxBottom) else seen.add(o.left, o.boxTop, o.right, o.boxBottom)
            }
            val all = words
            if (labels >= MIN_LABELS && all != null) {
                box?.let { all.add(it) }
                if (small > 0) dots?.let { all.add(it) }
                box = all
                count = max(count, MIN_STROKES)
            }
        }
        val found = box ?: return null
        if (count + small / 4 < MIN_STROKES) return null
        if (found.width < MIN_WIDTH_EMS * em || found.height < MIN_HEIGHT_EMS * em) return null
        if (min(found.right, right + 6f * em) - max(found.left, left - 6f * em) <= 0f) return null
        val region = Region(found)
        region.graphics = 1
        region.strokes = count
        return region
    }

    /**
     * A scanned page that holds no running text at all is a figure from top to bottom (an infographic, the second page of a
     * figure that fills two): its pieces and the lines printed among them are one figure, whatever blanks part them. The running
     * head and the foot stay out.
     */
    private fun wholeFigure(scene: Scene) {
        val page = scene.page
        val em = scene.em
        val lines = scene.lines
        if (lines.any { it.prose && !it.taken }) return
        val loose = scene.regions.filter { !it.dead && !it.plate && it.caption.isEmpty() }
        if (loose.isEmpty()) return
        var top = Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        for (r in loose) {
            top = min(top, r.box.top)
            bottom = max(bottom, r.box.bottom)
        }
        // Only when the drawn matter runs down a good part of the page and covers some of it: a title page with an ornament or
        // two is not a figure.
        if (bottom - top < WHOLE_FIGURE_SHARE * page.height) return
        if (loose.sumOf { it.core.area.toDouble() } < WHOLE_FIGURE_AREA * page.width * page.height) return
        val first = loose[0]
        for (k in 1 until loose.size) first.merge(loose[k])
        for (line in lines) {
            if (line.taken || line.label != null || line.tail) continue
            // What stands in the strip of the running head is the head or the number of the page, unless it is printed on the figure.
            val inMargin = line.centerY < MARGIN * page.height || line.centerY > (1f - MARGIN) * page.height
            if (inMargin && (PdfRules.isPageNumber(line.l.text) || PdfRules.isFolioWithTitle(line.l.text) || !first.box.holds(line.centerX, line.centerY, 2f * em))) continue
            line.taken = true
            first.box.add(line.left, line.boxTop, line.right, line.boxBottom)
        }
        // A captioned figure of the same page that it now covers is part of it too.
        for (r in scene.regions) {
            if (r.dead || r.plate || r === first || !overlap(first.box, r.box)) continue
            val caption = r.caption
            val had = first.caption.isNotEmpty()
            first.merge(r)
            // One caption goes with the figure; a second one goes back to the page, where it is read as a caption of its own.
            if (had) for (c in caption) c.taken = false
        }
    }

    // --- what is handed back ---

    private fun result(scene: Scene, regions: List<Region>): Found {
        val page = scene.page
        val em = scene.em
        val lines = scene.lines
        // The figures that are handed back: at most so many, each a piece of the page large enough to be drawn. One that is not
        // gives back its lines.
        class Shown(val region: Region, val left: Float, val top: Float, val right: Float, val bottom: Float)
        val shown = ArrayList<Shown>()
        val left = ArrayList<Region>()
        for (r in regions.sortedBy { it.box.top }) {
            if (shown.size >= MAX_FIGURES) {
                left.add(r)
                continue
            }
            // A little air around it, and never onto a line of the text that stands close.
            var padTop = PAD_EMS * em
            var padBottom = PAD_EMS * em
            for (line in lines) {
                if (line.taken || line.right <= r.box.left || line.left >= r.box.right) continue
                val above = r.box.top - line.boxBottom
                if (above >= 0f && above < 2f * padTop) padTop = above / 2f
                val below = line.boxTop - r.box.bottom
                if (below >= 0f && below < 2f * padBottom) padBottom = below / 2f
            }
            val pad = PAD_EMS * em
            val x0 = (r.box.left - pad).coerceIn(0f, page.width)
            val y0 = (r.box.top - padTop).coerceIn(0f, page.height)
            val x1 = (r.box.right + pad).coerceIn(0f, page.width)
            val y1 = (r.box.bottom + padBottom).coerceIn(0f, page.height)
            if (x1 - x0 < 4f || y1 - y0 < 4f) left.add(r) else shown.add(Shown(r, x0, y0, x1, y1))
        }
        val keptRegions = shown.map { it.region }
        for (r in left) release(r, lines, keptRegions)
        // On a scanned page, a caption left without a figure is a caption still.
        val lone = ArrayList<IntArray>()
        var refers = 0
        if (scene.scanned) {
            for (line in lines) {
                val label = line.label ?: continue
                if (label.table || label.guessed || line.taken || line.tail) continue
                val all = captionOf(line, scene)
                if (all.any { it.taken }) continue
                for (c in all) c.taken = true
                lone.add(IntArray(all.size) { all[it].index })
                refers = refers or label.elsewhere
            }
        }
        val bodyLines = lines.count { it.body }
        val taken = BooleanArray(page.lines.size)
        for (line in lines) if (line.taken) taken[line.index] = true
        if (shown.isEmpty()) return Found(emptyList(), taken, lone, refers, bodyLines, scene.scanned, scene.figureTables)
        val figures = ArrayList<Figure>(shown.size)
        for (item in shown) {
            val r = item.region
            val clip = PageClip(page = page.number, x = item.left, y = item.top, width = item.right - item.left, height = item.bottom - item.top, textSize = em)
            // The figure and its caption are read together: their place is that of the whole.
            val unit = Box(item.left, item.top, item.right, item.bottom)
            if (r.side != Side.BESIDE) for (c in r.caption) unit.add(c.left, c.boxTop, c.right, c.boxBottom)
            val small = !r.plate && r.caption.isEmpty() && !(r.core.width >= MIN_WIDTH_EMS * em && r.core.height >= MIN_HEIGHT_EMS * em)
            figures.add(Figure(clip, slot(unit, lines, page.height), IntArray(r.caption.size) { r.caption[it].index }, r.side.takeIf { r.caption.isNotEmpty() }, r.pictures.toIntArray(), small))
        }
        return Found(figures.sortedWith(compareBy<Figure>({ it.after }, { it.clip.y })), taken, lone, refers, bodyLines, scene.scanned, scene.figureTables)
    }

    /**
     * Where a figure goes among the lines of the page, which come in the order of the file: after the line of the text that stands
     * closest above it in its own column. When the file writes that line later than the text printed under the figure (a title
     * drawn last, a caption drawn after the page), the figure goes before the first line of what is printed under it instead: it
     * is never read after the text that follows it on the page. Running heads and feet are no neighbours. -1 puts it before the
     * first line.
     */
    private fun slot(box: Box, lines: List<Line>, pageHeight: Float): Int {
        val inPage = lines.filter { !it.taken && it.centerY > MARGIN * pageHeight && it.centerY < (1f - MARGIN) * pageHeight }
        val column = inPage.filter { min(it.right, box.right) - max(it.left, box.left) > 0f }.ifEmpty { inPage }
        var above: Line? = null
        var under: Line? = null
        val edge = box.top + 0.25f * (box.bottom - box.top).coerceAtMost(40f)
        for (line in column) {
            if (line.centerY <= edge) {
                val best = above
                if (best == null || line.centerY > best.centerY + 1f || (abs(line.centerY - best.centerY) <= 1f && line.index > best.index)) above = line
            } else if (line.centerY >= box.bottom) {
                // Of what is printed under it, the line the file writes first.
                val best = under
                if (best == null || line.index < best.index) under = line
            }
        }
        val a = above
        val u = under
        return when {
            a != null && (u == null || a.index < u.index) -> a.index
            u != null -> u.index - 1
            else -> {
                var first: Line? = null
                for (line in column) if (first == null || line.index < first.index) first = line
                (first?.index ?: 0) - 1
            }
        }
    }

    /** Ink is dark: lighter than this (0 black, 100 white) a shape is a tint. */
    private const val INK_TONE = 62

    /** A shape longer than this many text sizes is not a character. */
    private const val GLYPH_EMS = 5f

    /** A blank this wide inside a line, in sizes of its type, stands between two columns. */
    private const val COLUMN_GAP_EMS = 3f

    /** A picture or a fill that covers this share of the page in both directions is the page itself. */
    private const val WHOLE_PAGE = 0.9f

    /** A tint that runs over this share of the width or of the height of the page is a band of the layout. */
    private const val BAND = 0.85f

    /** Nothing of the content is centred this close to an edge of the page: tabs, bands. */
    private const val EDGE = 0.045f

    /** The strip of the running head and of the foot. */
    private const val MARGIN = 0.07f

    /** Pictures smaller than this, in points, are specks. */
    private const val MIN_PICTURE = 6f

    /** Shapes this close, in points, touch. */
    private const val TOUCH = 1.5f

    /** The smallest figure, in text sizes: below it, a picture with no caption is a pictogram, a symbol, a formula. */
    private const val MIN_WIDTH_EMS = 4.5f
    private const val MIN_HEIGHT_EMS = 3f

    /** The smallest picture shown at all: a formula or a symbol kept as a picture. */
    private const val SMALL_WIDTH_EMS = 2f
    private const val SMALL_HEIGHT_EMS = 0.6f
    private const val SMALL_AREA_EMS = 3f
    private const val MAX_SMALL = 16

    /** A drawing is made of several strokes; a frame, a rule or a rounded label is made of one or two. */
    private const val MIN_STROKES = 4

    /** Small ink gathered into a drawing: how many pieces, how close, over how much ground. */
    private const val MIN_LOOSE = 10
    private const val LOOSE_GAP_EMS = 1.2f
    private const val LOOSE_WIDTH_EMS = 8f
    private const val LOOSE_HEIGHT_EMS = 5f

    /** A line set in a type this much larger than the text is a title, even when it is printed over a picture. */
    private const val TITLE_EMS = 1.8f
    private const val MAX_TITLES = 3

    /** On a scan, a block whose lines of text cover this share of it is a box of text. */
    private const val TEXT_FILLED = 0.3f

    /** How far from a figure a label may stand, above or under it, in text sizes. */
    private const val LABEL_GAP_EMS = 1.7f

    /** The same, to its left or right. */
    private const val SIDE_GAP_EMS = 2.5f

    /** How far beyond the drawing a column of axis numbers may reach. */
    private const val AXIS_REACH_EMS = 5f

    /** How far apart two pieces of one figure may stand; further when they are of one size, in a row or a column. */
    private const val JOIN_GAP_EMS = 1.2f
    private const val STACK_GAP_EMS = 8f

    /** How far from its figure a caption may stand, above or under it. */
    private const val CAPTION_GAP_EMS = 3.2f

    /** The same, in a margin beside it. */
    private const val BESIDE_GAP_EMS = 3.5f

    /** How far from what was found of it, in sizes of the type, a piece of a figure captioned in the margin may stand. */
    private const val BESIDE_REACH_EMS = 4f

    /** A plate with more lines than this is not the page that opens a chapter; how far its title is looked for in the heads. */
    private const val MAX_PLATE_LINES = 8
    private const val HEAD_PAGES = 8
    private const val MIN_TITLE_LETTERS = 5

    /** A size this share of that of the text, or less, is small type. */
    private const val SMALL_TYPE = 0.88f

    /** The fewest captions from which the type of a book's captions is learnt. */
    private const val MIN_STYLED = 5

    /** How far under its figure, in sizes of the type, a caption may stand when only the figure's own words lie between. */
    private const val FAR_CAPTION_EMS = 25f

    /** The first line of a caption has no more words than this. */
    private const val MAX_GUESSED_WORDS = 14

    /** A figure this share of the page or more is not an ornament that comes back at the same place. */
    private const val PLACED_SHARE = 0.5f

    /** A figure this much inside another is part of it. */
    private const val NESTED = 0.8f

    /** How far from what is drawn, in sizes of the type, a line may stand and still be one of its labels. */
    private const val GROW_REACH_EMS = 5f

    /** The fewest pieces of small ink that, alone in the blank a caption names, are its figure; the fewest short lines. */
    private const val MIN_DOTS = 12
    private const val MIN_LABELS = 4

    /** How far under the foot of its figure, in sizes of the type, the first line of a caption set in the margin may stand. */
    private const val BESIDE_LOW_EMS = 2.5f

    /** A page with more lines of running text than this is not a figure from top to bottom. */
    private const val MAX_TEXT_OF_FIGURE_PAGE = 3

    /** A label that lost its number is a short line. */
    private const val MAX_UNNUMBERED = 90

    /** The distance between the lines of running text varies by no more than this share; the fewest pairs that say what it is. */
    private const val PITCH_SHARE = 0.12f
    private const val MIN_PITCH_PAIRS = 20
    private const val MAX_CAPTION_LINES = 12

    /** The share of the height of a page that its drawn matter must span for a page without running text to be one figure. */
    private const val WHOLE_FIGURE_SHARE = 0.35f
    private const val WHOLE_FIGURE_AREA = 0.06f

    /** The same picture, or a drawing at the same place, on this many pages is part of the layout. */
    private const val REPEATS = 3
    private const val MAX_FIGURES = 40
    private const val PAD_EMS = 0.35f
}
