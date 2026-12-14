package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.PageClip
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfTextLine
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Lays a scanned page out again from its picture, where the text a machine read from it cannot be shown as it stands.
 *
 * A scanned mathematics book is the case: its text was read by a recognition engine that knows words, not formulas. "10³" comes
 * out as "10°" or "103", "÷" as "+", a fraction as two numbers on two lines; the items of an exercise set in four columns are read
 * across as one line; a drawing is read as a word or two of nonsense. Shown as text, such a page is wrong, and nothing says so.
 *
 * The picture of the page cannot be wrong. So the page is cut from its ink: the paper (and the pale tint of a panel) is what most
 * of the page is, the rest is ink; rows of ink parted by a blank, then columns parted by a wide blank, give the cells of the page
 * in the order they are read (the line that opens an exercise, then its items, column by column). Each cell is then one of three
 * things:
 * - text, when every line the machine read in it is made of words (a number may stand among them): it is read as text, and what
 *   cannot be trusted inside a line of words (an expression) is shown in its place as the piece of the page;
 * - a piece of the page shown as it is printed, in the ink of the text ([PdfTextLine.clips]): an expression, the items of an
 *   exercise side by side, the steps of a calculation one under the other;
 * - a picture ([PdfTextLine.figure]): a drawing, a photograph, the title bar of a box, a table drawn with rules, kept whole.
 *
 * Nothing is recognised here and nothing is guessed: a cell that is not surely text is shown, not read.
 */
internal object PageCut {
    /**
     * [page] laid out from [pixels], its picture [width] by [height] (one ARGB value a pixel, row by row). It comes back
     * [PdfPage.laidOut] when its text could not be shown as it was read; with the new lines set aside ([PdfPage.relaid]) when it
     * reads well enough as it is (nothing much in it had to be shown as printed); and as it was when there is nothing to lay out:
     * too coarse a picture, or a page that is one picture (the opening of a chapter).
     */
    fun find(page: PdfPage, pixels: IntArray, width: Int, height: Int): PdfPage {
        if (page.lines.isEmpty() || width < 200 || height < 200) return page
        if (!(page.width > 0f) || !(page.height > 0f) || pixels.size.toLong() < width.toLong() * height) return page
        if (width.toLong() * height > MAX_PIXELS) return page
        // Only a page whose text was read from its picture: text that the file itself prints over a picture (a slide on a
        // photograph) is right as it stands, with its "iPhone" and its "C++".
        if (page.lines.count { it.hidden } * 2 <= page.lines.size) return page
        val px = width / page.width
        val py = height / page.height
        if (px < MIN_SCALE || abs(px - py) > 0.05f * px) return page
        val cut = Cut(page, pixels, width, height, px)
        val lines = cut.run() ?: return page
        return if (cut.needed) {
            PdfPage(page.number, page.width, page.height, lines, page.shapes, laidOut = true)
        } else {
            PdfPage(page.number, page.width, page.height, page.lines, page.shapes, relaid = lines)
        }
    }

    /**
     * Settles the pages that were left as they read ([PdfPage.relaid]): in a book most of whose scanned pages had to be laid out
     * from their pictures (a mathematics textbook), they are laid out that way too, so that the book is one from end to end: its
     * title bars, its panels, its lists are then shown the same way on every page. Elsewhere they stay as they were read.
     */
    fun settle(pages: List<PdfPage>): List<PdfPage> {
        var laidOut = 0
        var left = 0
        for (page in pages) {
            if (page.laidOut) laidOut++ else if (page.relaid != null) left++
        }
        if (left == 0) return pages
        val throughout = laidOut >= MIN_PAGES_THROUGHOUT && laidOut >= left
        return pages.map { page ->
            val lines = page.relaid
            when {
                lines == null -> page
                throughout -> PdfPage(page.number, page.width, page.height, lines, page.shapes, laidOut = true)
                else -> PdfPage(page.number, page.width, page.height, page.lines, page.shapes)
            }
        }
    }

    /** Pixels a point under which the picture is too coarse to tell a blank between two lines from the lines. */
    const val MIN_SCALE = 1.5f

    /** The most pixels of a picture that is looked at: beyond, the work would not fit a phone at ease. */
    private const val MAX_PIXELS = 6_000_000L

    private const val LEAF = 0
    private const val ROWS = 1
    private const val COLUMNS = 2

    private const val NONE = 1
    private const val PICTURE = 2
    private const val PROSE = 3
    private const val PRINTED = 4

    private const val WORD = 0
    private const val NUMBER = 1
    private const val MISREAD = 2

    private const val LINE_PROSE = 0
    private const val LINE_MIXED = 1
    private const val LINE_PRINTED = 2

    private val WORD_FORM = Regex("^[(\"'“‘«]*\\p{L}+(?:['’-]\\p{L}+)*[)\"'”’».,;:!?]*$")
    private val NUMBER_FORM = Regex("^[(]?[$€£]?\\d+(?:[.,:]\\d+)*[A-Z]?(?:\\.\\d{1,2})?[)]?[.,;:!?]*$")
    private val INNER_CAPITAL = Regex("\\p{Ll}\\p{Lu}")
    private val SAME_THRICE = Regex("(.)\\1\\1")

    /** The words of one letter that a language writes: any other letter alone is a label, or a misreading. */
    private const val ONE_LETTER_WORDS = "aAIàÀyYoOeEéèuUiôóÓ"

    /** A word of the page: its text and its place, in points. [base] is its baseline. */
    private class Word(val text: String, val x0: Float, val x1: Float, var top: Float, var bottom: Float, val base: Float, var size: Float, val line: Int) {
        var kind = WORD
        val letters: Int = text.count { it.isLetter() }

        /** The box is the one the reader of the page gave (it holds the letters), not one worked out from a size. */
        var boxed = false
    }

    /** The words that stand on one line inside a cell. */
    private class TLine(val words: List<Word>) {
        val x0 = words.minOf { it.x0 }
        val x1 = words.maxOf { it.x1 }
        val top = words.minOf { it.top }
        val bottom = words.maxOf { it.bottom }
        val base = words.maxOf { it.base }
        val text: String get() = words.joinToString(" ") { it.text }

        fun klass(): Int {
            var real = 0
            var bad = 0
            var numbers = 0
            for (w in words) {
                when (w.kind) {
                    WORD -> if (w.letters >= 2) real++
                    NUMBER -> numbers++
                    else -> bad++
                }
            }
            val n = words.size
            if (bad == 0) {
                if (real >= 2) return LINE_PROSE
                // "Contents", "staff": a word alone. "EXERCISE 3B", "Chapter 2": a word and its number.
                if (real == 1 && n <= 2 && numbers == 0 && text.length >= 4) return LINE_PROSE
                if (real == 1 && n <= 3 && numbers >= 1 && words[0].kind == WORD && words[0].letters >= 4) return LINE_PROSE
                return LINE_PRINTED
            }
            return if (real >= 3 && real >= 0.6f * n) LINE_MIXED else LINE_PRINTED
        }
    }

    private class Node(val kind: Int, val x0: Int, val y0: Int, val x1: Int, val y1: Int, val children: List<Node> = emptyList()) {
        var klass = 0
        var words: List<Word> = emptyList()
        var lines: List<TLine> = emptyList()

        /** The running head or the folio of the page. */
        var head = false

        /** A table drawn with rules: kept whole. */
        var whole = false
        val width: Int get() = x1 - x0
        val height: Int get() = y1 - y0
    }

    /** Counts of the set pixels of a mask in any rectangle, in constant time. */
    private class Sums(mask: BooleanArray, val w: Int, val h: Int) {
        private val s = IntArray((w + 1) * (h + 1))

        init {
            val stride = w + 1
            for (y in 0 until h) {
                var row = 0
                val base = y * w
                val above = y * stride
                val here = (y + 1) * stride
                for (x in 0 until w) {
                    if (mask[base + x]) row++
                    s[here + x + 1] = s[above + x + 1] + row
                }
            }
        }

        fun count(x0: Int, y0: Int, x1: Int, y1: Int): Int {
            val a = x0.coerceIn(0, w)
            val b = x1.coerceIn(0, w)
            val c = y0.coerceIn(0, h)
            val d = y1.coerceIn(0, h)
            if (b <= a || d <= c) return 0
            val stride = w + 1
            return s[d * stride + b] - s[c * stride + b] - s[d * stride + a] + s[c * stride + a]
        }

        fun any(x0: Int, y0: Int, x1: Int, y1: Int): Boolean = count(x0, y0, x1, y1) > 0
    }

    private class Rect(val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
        val width: Int get() = x1 - x0
        val height: Int get() = y1 - y0
        val area: Long get() = width.toLong() * height
    }

    /** A panel of the page, with the rows where a rule of its own crosses it. */
    private class Panel(val rect: Rect, val seams: List<IntArray>)

    /** A long thin stroke: [at] is its row (or its column), [from] and [to] its ends, [low] to [high] the rows (or columns) it covers. */
    private class Stroke(val across: Boolean, val at: Int, val from: Int, val to: Int, val low: Int, val high: Int)

    private class Part(val word: String?, val clip: IntArray?, val source: Any? = null)

    private class Cut(private val page: PdfPage, private val pixels: IntArray, private val w: Int, private val h: Int, private val px: Float) {
        private val words = ArrayList<Word>()

        /** Every word read with the page, and those given back as words of its text. */
        private var all: List<Word> = emptyList()
        private val given = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Word, Boolean>())

        /** Something of the page was given back already: what comes next does not open the page. */
        private var begun = false
        private var em = 10f
        private var emPx = 20f

        private lateinit var mask: BooleanArray
        private lateinit var maskSums: Sums
        private lateinit var solidSums: Sums
        private val out = ArrayList<PdfTextLine>()
        private var printedWithWords = 0
        private var inlineClips = 0

        /** True when the page had to be laid out: enough of it is shown as printed. */
        var needed = false
            private set

        fun run(): List<PdfTextLine>? {
            readWords()
            if (words.isEmpty()) return null
            all = ArrayList(words)
            emPx = em * px

            // --- the ink ---
            val n = w * h
            val ink = BooleanArray(n)
            val strong = BooleanArray(n)
            val tint = BooleanArray(n)
            if (!tones(ink, strong, tint)) return null
            val frames = ArrayList<List<Stroke>>()
            val rules = rules(strong, frames)
            for (i in 0 until n) {
                if (rules[i]) {
                    strong[i] = false
                    ink[i] = false
                }
            }
            despeckle(strong)
            grow(strong, ink)
            despeckle(strong)
            mask = strong
            measure()
            emPx = em * px
            val solid = filled(mask, max(3, (0.5f * emPx).toInt()))
            val panels = panels(tint, solid, rules)
            maskSums = Sums(mask, w, h)
            solidSums = Sums(solid, w, h)
            val tables = tables(frames)
            val boxes = panels.map { it.rect }.filter { p -> tables.none { t -> min(p.x1, t.x1) > max(p.x0, t.x0) && min(p.y1, t.y1) > max(p.y0, t.y0) } }

            // A page that is one picture (the opening of a chapter, a plate) is not a page of text to lay out.
            val solidShare = solidSums.count(0, 0, w, h).toFloat() / n
            if (solidShare >= PLATE_SOLID && words.size < PLATE_WORDS) return null

            // --- the cut ---
            val pad = (2f * px).toInt()
            val pageMask = mask.copyOf()
            for (r in boxes + tables) {
                for (y in max(0, r.y0 - pad) until min(h, r.y1 + pad)) java.util.Arrays.fill(pageMask, y * w + max(0, r.x0 - pad), y * w + min(w, r.x1 + pad), true)
            }
            val outer = Cutter(Sums(pageMask, w, h))
            inner = Cutter(maskSums)
            val root = carve(expand(outer.cut(0, 0, w, h), boxes, tables, pad) ?: return null, 0)
            emit(root)

            if (out.none { it.figure == null && it.clips.isEmpty() && it.text.isNotBlank() } && printedWithWords == 0) return null
            // Every word the machine read must be in the text given back, or printed in a piece or a picture that is shown.
            // Words left out (type too pale to count as ink, a corner this cut did not see) mean the cut missed part of the
            // page: the page is then left as it was read, whole.
            var lost = 0
            for (word in all) {
                if (word.letters < 2 || word in given) continue
                val cx = (word.x0 + word.x1) / 2f
                val cy = (word.top + word.bottom) / 2f
                val shown =
                    out.any { line ->
                        val figure = line.figure
                        (figure != null && cx >= figure.x && cx <= figure.x + figure.width && cy >= figure.y && cy <= figure.y + figure.height) ||
                            line.clips.any { cx >= it.x - 1f && cx <= it.x + it.width + 1f && cy >= it.y - 1f && cy <= it.y + it.height + 1f }
                    }
                if (!shown) lost++
            }
            if (lost > max(MAX_LOST, (LOST_SHARE * all.size).toInt())) return null
            // A page whose text reads well is left to what reads such pages (their figures, their captions, their columns),
            // unless the book it is in is laid out from its pictures throughout: see [settle].
            needed = printedWithWords + inlineClips >= MIN_EVIDENCE
            return out
        }

        private lateinit var inner: Cutter

        // --- the words -----------------------------------------------------------------------------------------------------------

        private fun readWords() {
            val sizes = ArrayList<Float>()
            for ((index, line) in page.lines.withIndex()) {
                if (line.figure != null || line.clips.isNotEmpty()) continue
                if (!line.x.isFinite() || !line.y.isFinite()) continue
                val tokens = line.text.split(' ').filter { it.isNotEmpty() }
                if (tokens.isEmpty()) continue
                val size = if (line.fontSize.isFinite() && line.fontSize > 0f) line.fontSize else 10f
                val height = if (line.height.isFinite() && line.height > 0f) line.height else size
                val base = line.y + (if (line.baseline > 0f && line.baseline <= height + 0.01f) line.baseline else height)
                // A line whose box is that of its letters keeps it; one that only says its baseline gets the room of its type.
                val top = min(line.y, base - 0.72f * size)
                val bottom = max(line.y + height, base + 0.22f * size)
                val edges = line.words
                val known = edges.size == 2 * tokens.size
                val width = if (line.width.isFinite() && line.width > 0f) line.width else tokens.sumOf { it.length + 1 } * size * 0.5f
                var at = 0
                val total = max(1, tokens.sumOf { it.length } + tokens.size - 1)
                for ((k, token) in tokens.withIndex()) {
                    val x0 = if (known) edges[2 * k] else line.x + width * at / total
                    val x1 = if (known) edges[2 * k + 1] else line.x + width * (at + token.length) / total
                    at += token.length + 1
                    if (!x0.isFinite() || !x1.isFinite() || x1 < x0) continue
                    val word = Word(token, x0, x1, top, bottom, base, size, index)
                    word.kind = kindOf(token)
                    word.boxed = height >= 0.6f * size
                    words.add(word)
                }
                if (tokens.size >= 3) repeat(tokens.size) { sizes.add(size) }
            }
            val all = if (sizes.isEmpty()) words.map { it.size } else sizes
            if (all.isNotEmpty()) em = all.sorted()[all.size / 2].coerceIn(6f, 18f)
        }

        /**
         * The size of the text of the page, from its ink. The sizes a machine wrote down when it read the page are guesses, off by
         * a third from one page to the next in some books, and every measure here is taken in sizes of the text. A word of text
         * stands, more often than not, as high as its capitals and its tall letters: the usual height of the words gives the size.
         */
        private fun measure() {
            val sums = Sums(mask, w, h)
            val heights = ArrayList<Float>()
            for (word in words) {
                if (word.text.count { it.isLetterOrDigit() } < 3) continue
                val x0 = (word.x0 * px).toInt().coerceIn(0, w)
                val x1 = ((word.x1 * px).toInt() + 1).coerceIn(0, w)
                if (x1 - x0 < 4) continue
                val base = (word.base * px).toInt()
                val reach = (2.5f * word.size * px).toInt()
                // From just above the baseline, as far up and down as the ink holds (a blank row inside a letter does not end it).
                var at = -1
                for (y in base - 2 downTo max(0, base - 6)) {
                    if (y in 0 until h && sums.any(x0, y, x1, y + 1)) {
                        at = y
                        break
                    }
                }
                if (at < 0) continue
                var up = at
                var blank = 0
                while (up > max(0, at - reach) && blank <= 1) {
                    up--
                    blank = if (sums.any(x0, up, x1, up + 1)) 0 else blank + 1
                }
                up += blank
                var down = at
                blank = 0
                while (down < min(h - 1, at + reach) && blank <= 1) {
                    down++
                    blank = if (sums.any(x0, down, x1, down + 1)) 0 else blank + 1
                }
                down -= blank
                val height = (down - up + 1) / px
                // (Not what is plainly not a word of text: a rule read as dashes, a drawing read as a word.)
                if (height >= 0.25f * word.size && height <= 2.5f * word.size) heights.add(height)
            }
            if (heights.size < MIN_MEASURED) return
            heights.sort()
            val measured = (heights[heights.size / 2] / TALL_LETTERS).coerceIn(5f, 40f)
            val ratio = measured / em
            em = measured
            // The words get the room of type of that size, and a size in proportion to the one they were given.
            for (word in words) {
                word.size = (word.size * ratio).coerceIn(3f, 200f)
                if (!word.boxed) {
                    word.top = word.base - 0.72f * word.size
                    word.bottom = word.base + 0.22f * word.size
                }
            }
            scale = ratio
        }

        /** By how much the sizes read with the page were off from the size measured on it. */
        private var scale = 1f

        private fun kindOf(token: String): Int {
            if (WORD_FORM.matches(token)) {
                val letters = token.filter { it.isLetter() }
                if (letters.length == 1 && letters[0] !in ONE_LETTER_WORDS) return MISREAD
                // aN, hI: a capital inside a word is a misreading; so is the same letter three times running (IIII, AAA).
                if (INNER_CAPITAL.containsMatchIn(letters) || SAME_THRICE.containsMatchIn(letters)) return MISREAD
                return WORD
            }
            return if (NUMBER_FORM.matches(token)) NUMBER else MISREAD
        }

        // --- the ink -------------------------------------------------------------------------------------------------------------

        /**
         * What the page prints. The paper is every tone that a good share of the page has and that is light: the sheet, and the
         * pale tint of a panel. [ink] is what is neither (less the palest tones, the highlight behind a word or two); [strong] is
         * the ink that is dark or vivid; [tint] the paper that is not the sheet itself. False when the page has no paper to speak of.
         */
        private fun tones(ink: BooleanArray, strong: BooleanArray, tint: BooleanArray): Boolean {
            val n = w * h
            val counts = IntArray(TONES)
            for (i in 0 until n) counts[key(pixels[i])]++
            // The sheet is the tone most of the page has: white, or the cream of an old book. A page that is dark from edge to
            // edge is not a page of text.
            var main = 0
            for (k in 1 until TONES) if (counts[k] > counts[main]) main = k
            val sheet = lightOf(main)
            if (sheet < MIN_SHEET_LIGHT) return false
            val paper = BooleanArray(TONES)
            val least = (PAPER_SHARE * n).toInt()
            for (k in 0 until TONES) {
                if (counts[k] >= least && counts[k] > 0 && lightOf(k) >= sheet - PAPER_BELOW) paper[k] = true
            }
            paper[main] = true
            // A tone next to a paper tone is paper too: the grain of the scan, the edges the compression leaves.
            val grown = spread(paper)
            val sheetOnly = BooleanArray(TONES)
            sheetOnly[main] = true
            val nearSheet = spread(spread(sheetOnly))
            for (i in 0 until n) {
                val p = pixels[i]
                val k = key(p)
                if (grown[k]) {
                    if (paper[k] && !nearSheet[k]) tint[i] = true
                    continue
                }
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val light = (r * 299 + g * 587 + b * 114) / 1000
                val chroma = max(r, max(g, b)) - min(r, min(g, b))
                if (light <= sheet - INK_BELOW || chroma >= INK_CHROMA) {
                    ink[i] = true
                    if (light <= sheet - STRONG_BELOW || (chroma >= STRONG_CHROMA && light <= sheet - STRONG_VIVID_BELOW)) strong[i] = true
                }
            }
            return true
        }

        /** How light a tone of the cube is, 0 to 255. */
        private fun lightOf(k: Int): Int = (((k shr 10) * 8 + 4) * 299 + (((k shr 5) and 31) * 8 + 4) * 587 + ((k and 31) * 8 + 4) * 114) / 1000

        private fun key(p: Int): Int = (((p shr 19) and 31) shl 10) or (((p shr 11) and 31) shl 5) or ((p shr 3) and 31)

        /** [set] with the tones that touch it in the cube of tones. */
        private fun spread(set: BooleanArray): BooleanArray {
            val grown = set.copyOf()
            for (k in 0 until TONES) {
                if (!set[k]) continue
                val r = k shr 10
                val g = (k shr 5) and 31
                val b = k and 31
                if (r > 0) grown[k - 1024] = true
                if (r < 31) grown[k + 1024] = true
                if (g > 0) grown[k - 32] = true
                if (g < 31) grown[k + 32] = true
                if (b > 0) grown[k - 1] = true
                if (b < 31) grown[k + 1] = true
            }
            return grown
        }

        /** Takes out of [mask] the ink that has fewer than two inked neighbours: the specks of a scan. */
        private fun despeckle(mask: BooleanArray) {
            val drop = ArrayList<Int>()
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    if (!mask[row + x]) continue
                    var count = 0
                    for (dy in -1..1) {
                        val yy = y + dy
                        if (yy < 0 || yy >= h) continue
                        for (dx in -1..1) {
                            val xx = x + dx
                            if (xx < 0 || xx >= w) continue
                            if (mask[yy * w + xx]) count++
                        }
                    }
                    if (count < 3) drop.add(row + x)
                }
            }
            for (i in drop) mask[i] = false
        }

        /** Grows [seed] through [allowed], pixel by pixel: the pale end of a gradient is ink where it holds to strong ink. */
        private fun grow(seed: BooleanArray, allowed: BooleanArray) {
            val n = w * h
            val queue = IntArray(n)
            var head = 0
            var tail = 0
            for (i in 0 until n) if (seed[i]) queue[tail++] = i
            while (head < tail) {
                val i = queue[head++]
                val x = i % w
                if (x > 0 && allowed[i - 1] && !seed[i - 1]) {
                    seed[i - 1] = true
                    queue[tail++] = i - 1
                }
                if (x < w - 1 && allowed[i + 1] && !seed[i + 1]) {
                    seed[i + 1] = true
                    queue[tail++] = i + 1
                }
                if (i >= w && allowed[i - w] && !seed[i - w]) {
                    seed[i - w] = true
                    queue[tail++] = i - w
                }
                if (i < n - w && allowed[i + w] && !seed[i + w]) {
                    seed[i + w] = true
                    queue[tail++] = i + w
                }
            }
        }

        /** The filled areas of [mask]: what a square of [k] pixels fits in. Thin strokes (letters, lines) are not in it. */
        private fun filled(mask: BooleanArray, k: Int): BooleanArray {
            val n = w * h
            val result = BooleanArray(n)
            if (w < k || h < k) return result
            val sums = Sums(mask, w, h)
            val corner = BooleanArray(n)
            val full = k * k
            for (y in 0..h - k) {
                for (x in 0..w - k) {
                    if (mask[y * w + x] && sums.count(x, y, x + k, y + k) == full) corner[y * w + x] = true
                }
            }
            val corners = Sums(corner, w, h)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    if (mask[y * w + x] && corners.any(x - k + 1, y - k + 1, x + 1, y + 1)) result[y * w + x] = true
                }
            }
            return result
        }

        /**
         * The rules that frame something: long thin strokes that stand alone and hold to one another, three and more together (the
         * frame of a box, the grid of a table). True where they are, and each such set noted in [frames]. They are not what the
         * page says, and they would tie together all they frame. A stroke on its own, or two that meet, stay ink: the line of a
         * number line, the axes of a plot are drawings.
         */
        private fun rules(strong: BooleanArray, frames: MutableList<List<Stroke>>): BooleanArray {
            val result = BooleanArray(w * h)
            val sums = Sums(strong, w, h)
            val least = (RULE_LENGTH * px).toInt()
            val thick = max(2, (RULE_THICK * px).toInt())
            val strokes = ArrayList<Stroke>()
            sweep(true, strong, sums, least, thick, strokes)
            sweep(false, strong, sums, least, thick, strokes)
            if (strokes.size < 3) return result
            val parent = IntArray(strokes.size) { it }
            fun root(i: Int): Int {
                var k = i
                while (parent[k] != k) {
                    parent[k] = parent[parent[k]]
                    k = parent[k]
                }
                return k
            }
            val near = (3f * px).toInt()
            for (i in strokes.indices) {
                for (j in i + 1 until strokes.size) {
                    val s = strokes[i]
                    val t = strokes[j]
                    val touch =
                        if (s.across == t.across) {
                            abs(s.at - t.at) <= near && min(s.to, t.to) - max(s.from, t.from) >= -2 * near
                        } else {
                            val a = if (s.across) s else t
                            val u = if (s.across) t else s
                            u.at >= a.from - near && u.at <= a.to + near && a.at >= u.from - near && a.at <= u.to + near
                        }
                    if (touch) parent[root(i)] = root(j)
                }
            }
            val groups = HashMap<Int, ArrayList<Stroke>>()
            for (i in strokes.indices) groups.getOrPut(root(i)) { ArrayList() }.add(strokes[i])
            for (group in groups.values) {
                // (Two pieces of one broken line are one stroke: what counts is strokes both ways.)
                if (group.size < 3 || group.none { it.across } || group.all { it.across }) continue
                frames.add(group)
                for (stroke in group) {
                    for (o in stroke.low..stroke.high) {
                        for (a in stroke.from until stroke.to) {
                            if (stroke.across) result[o * w + a] = true else result[a * w + o] = true
                        }
                    }
                }
            }
            return result
        }

        private fun sweep(across: Boolean, strong: BooleanArray, sums: Sums, least: Int, thick: Int, strokes: MutableList<Stroke>) {
            // (along: the direction of the stroke; over: the direction it is thin in)
            val along = if (across) w else h
            val over = if (across) h else w
            fun count(a0: Int, a1: Int, o0: Int, o1: Int): Int = if (across) sums.count(a0, o0, a1, o1) else sums.count(o0, a0, o1, a1)
            fun at(a: Int, o: Int): Boolean = if (across) strong[o * w + a] else strong[a * w + o]
            for (o in 0 until over) {
                if (count(0, along, o, o + 1) < least) continue
                var a = 0
                while (a < along) {
                    if (!at(a, o)) {
                        a++
                        continue
                    }
                    // A run of ink, small breaks bridged.
                    var end = a
                    var last = a
                    while (end < along) {
                        if (at(end, o)) {
                            last = end
                        } else if (end - last > RULE_BRIDGE) {
                            break
                        }
                        end++
                    }
                    val from = a
                    val to = last + 1
                    a = to
                    val n = to - from
                    if (n < least || count(from, to, o, o + 1) < 0.85f * n) continue
                    var up = o
                    while (up > 0 && o - up <= thick && count(from, to, up - 1, up) >= 0.6f * n) up--
                    var down = o
                    while (down < over - 1 && down - o <= thick && count(from, to, down + 1, down + 2) >= 0.6f * n) down++
                    if (down - up + 1 > thick) continue
                    // Alone: little ink right above it and right under it (the feet of a line of letters have letters above).
                    // (Not the rows that touch it: they are the blur of the stroke itself.)
                    val aboveRows = max(0, up - 2) - max(0, up - 5)
                    if (aboveRows > 0 && count(from, to, max(0, up - 5), max(0, up - 2)) > RULE_ALONE * n * aboveRows) continue
                    val belowRows = min(over, down + 6) - min(over, down + 3)
                    if (belowRows > 0 && count(from, to, min(over, down + 3), min(over, down + 6)) > RULE_ALONE * n * belowRows) continue
                    val known = strokes.indexOfFirst { it.across == across && abs(it.at - o) <= 6 && min(it.to, to) - max(it.from, from) > 0.5f * n }
                    val low = max(0, up - 1)
                    val high = min(over - 1, down + 1)
                    if (known < 0) {
                        strokes.add(Stroke(across, o, from, to, low, high))
                    } else {
                        // The same stroke met again on its next row: it covers both.
                        val k = strokes[known]
                        strokes[known] = Stroke(across, k.at, min(k.from, from), max(k.to, to), min(k.low, low), max(k.high, high))
                    }
                }
            }
        }

        // --- panels and tables ---------------------------------------------------------------------------------------------------

        /**
         * The tinted panels of the page (a worked example, a box of rules), each one block of the page; their frames and the rules
         * across them are taken out of [mask]. A panel is found from its tint on a coarse grid, then its edges to the pixel.
         */
        private fun panels(tint: BooleanArray, solid: BooleanArray, rules: BooleanArray): List<Panel> {
            val cell = max(2, (0.4f * emPx).toInt())
            val gw = w / cell
            val gh = h / cell
            if (gw < 4 || gh < 4) return emptyList()
            val grid = BooleanArray(gw * gh)
            for (gy in 0 until gh) {
                for (gx in 0 until gw) {
                    var count = 0
                    for (y in gy * cell until (gy + 1) * cell) {
                        val row = y * w
                        for (x in gx * cell until (gx + 1) * cell) if (tint[row + x]) count++
                    }
                    if (count * 2 >= cell * cell) grid[gy * gw + gx] = true
                }
            }
            val seen = BooleanArray(gw * gh)
            val stack = IntArray(gw * gh)
            val found = ArrayList<Rect>()
            for (start in 0 until gw * gh) {
                if (!grid[start] || seen[start]) continue
                var top = 0
                stack[top++] = start
                seen[start] = true
                var x0 = start % gw
                var x1 = x0
                var y0 = start / gw
                var y1 = y0
                var count = 0
                while (top > 0) {
                    val c = stack[--top]
                    count++
                    val cx = c % gw
                    val cy = c / gw
                    if (cx < x0) x0 = cx
                    if (cx > x1) x1 = cx
                    if (cy < y0) y0 = cy
                    if (cy > y1) y1 = cy
                    if (cx > 0 && grid[c - 1] && !seen[c - 1]) {
                        seen[c - 1] = true
                        stack[top++] = c - 1
                    }
                    if (cx < gw - 1 && grid[c + 1] && !seen[c + 1]) {
                        seen[c + 1] = true
                        stack[top++] = c + 1
                    }
                    if (cy > 0 && grid[c - gw] && !seen[c - gw]) {
                        seen[c - gw] = true
                        stack[top++] = c - gw
                    }
                    if (cy < gh - 1 && grid[c + gw] && !seen[c + gw]) {
                        seen[c + gw] = true
                        stack[top++] = c + gw
                    }
                }
                val cw = x1 - x0 + 1
                val ch = y1 - y0 + 1
                if (cw * cell >= PANEL_WIDTH * emPx && ch * cell >= PANEL_HEIGHT * emPx && count >= 0.45f * cw * ch) {
                    found.add(Rect(x0 * cell, y0 * cell, (x1 + 1) * cell, (y1 + 1) * cell))
                }
            }
            if (found.isEmpty()) return emptyList()

            // The pieces of one panel that a rule of the panel parts are one panel; the rows between them are that rule.
            var items = found.map { Panel(it, emptyList()) }
            val apart = 1.3f * emPx
            var changed = true
            while (changed) {
                changed = false
                outer@ for (i in items.indices) {
                    for (j in items.indices) {
                        if (i == j) continue
                        val a = items[i].rect
                        val b = items[j].rect
                        // (b under a, not in it: a panel inside another, the bubble of a drawing in a box, is a panel of its own.)
                        if (b.y0 < a.y0 || b.y0 < a.y1 - 2 * cell) continue
                        val overlap = min(a.x1, b.x1) - max(a.x0, b.x0)
                        if (overlap < 0.8f * min(a.width, b.width) || b.y0 - a.y1 > apart) continue
                        val seams = items[i].seams + items[j].seams + (if (b.y0 > a.y1) listOf(intArrayOf(a.y1, b.y0)) else emptyList())
                        val merged = Panel(Rect(min(a.x0, b.x0), min(a.y0, b.y0), max(a.x1, b.x1), max(a.y1, b.y1)), seams)
                        items = items.filterIndexed { k, _ -> k != i && k != j } + merged
                        changed = true
                        break@outer
                    }
                }
            }
            val tintSums = Sums(tint, w, h)
            val refined = items.map { panel ->
                val r = refine(panel.rect, tintSums)
                Panel(r, panel.seams.map { seam(r, it, tintSums) })
            }
            // The frame of a panel and the rules across it: their thin ink is taken out, so that what the panel holds can be cut.
            // The frame is a line that runs along an edge of the tint, a little outside it: it is sought there, and only it is
            // taken out, for a title may stand right above the panel.
            val close = (2f * px).toInt()
            val reach = (FRAME_REACH * px).toInt()
            val inwards = max(1, px.toInt())
            fun clear(x0: Int, y0: Int, x1: Int, y1: Int) {
                for (y in max(0, y0) until min(h, y1)) {
                    val row = y * w
                    for (x in max(0, x0) until min(w, x1)) if (!solid[row + x]) mask[row + x] = false
                }
            }
            for (panel in refined) {
                val r = panel.rect
                clear(r.x0 - close, r.y0 - close, r.x0 + inwards, r.y1 + close)
                clear(r.x1 - inwards, r.y0 - close, r.x1 + close, r.y1 + close)
                clear(r.x0 - close, r.y0 - close, r.x1 + close, r.y0 + inwards)
                clear(r.x0 - close, r.y1 - inwards, r.x1 + close, r.y1 + close)
                for (s in panel.seams) clear(r.x0 - reach, s[0] - inwards, r.x1 + reach, s[1] + inwards)
                // Upright edges: the columns, near an edge, that ink runs along for half the height of the panel and more.
                for (x in (max(0, r.x0 - reach) until min(w, r.x0 + inwards)) + (max(0, r.x1 - inwards) until min(w, r.x1 + reach))) {
                    var count = 0
                    for (y in max(0, r.y0) until min(h, r.y1)) if (mask[y * w + x] || rules[y * w + x]) count++
                    if (count * 2 >= r.height) clear(x - 2, r.y0 - reach, x + 3, r.y1 + reach)
                }
                for (y in (max(0, r.y0 - reach) until min(h, r.y0 + inwards)) + (max(0, r.y1 - inwards) until min(h, r.y1 + reach))) {
                    var count = 0
                    val row = y * w
                    for (x in max(0, r.x0) until min(w, r.x1)) if ((mask[row + x] && !solid[row + x]) || rules[row + x]) count++
                    if (count * 2 >= r.width) clear(r.x0 - reach, y - 2, r.x1 + reach, y + 3)
                }
            }
            return refined
        }

        /** The edges of a panel to the pixel: where its tint starts and stops. */
        private fun refine(r: Rect, tint: Sums): Rect {
            val pad = 12
            val ax0 = max(0, r.x0 - pad)
            val ay0 = max(0, r.y0 - pad)
            val ax1 = min(w, r.x1 + pad)
            val ay1 = min(h, r.y1 + pad)
            // (looked at in the middle of the panel, where its corners do not count)
            val mx0 = min(ax1 - 1, ax0 + pad)
            val mx1 = max(mx0 + 1, ax1 - pad)
            val my0 = min(ay1 - 1, ay0 + pad)
            val my1 = max(my0 + 1, ay1 - pad)
            var top = -1
            var bottom = -1
            for (y in ay0 until ay1) {
                if (tint.count(mx0, y, mx1, y + 1) * 2 >= mx1 - mx0) {
                    if (top < 0) top = y
                    bottom = y
                }
            }
            var left = -1
            var right = -1
            for (x in ax0 until ax1) {
                if (tint.count(x, my0, x + 1, my1) * 2 >= my1 - my0) {
                    if (left < 0) left = x
                    right = x
                }
            }
            if (top < 0 || left < 0) return r
            return Rect(left, top, right + 1, bottom + 1)
        }

        private fun seam(r: Rect, s: IntArray, tint: Sums): IntArray {
            val lo = max(0, s[0] - 12)
            val hi = min(h, s[1] + 12)
            var first = -1
            var last = -1
            for (y in lo until hi) {
                if (tint.count(r.x0, y, r.x1, y + 1) * 2 < r.width) {
                    if (first < 0) first = y
                    last = y
                }
            }
            return if (first < 0) s else intArrayOf(first, last + 1)
        }

        /** Grids drawn with rules: among the sets of rules that hold together, those with three one way and two the other at least. */
        private fun tables(frames: List<List<Stroke>>): List<Rect> {
            val near = (3f * px).toInt()
            val found = ArrayList<Rect>()
            for (group in frames) {
                fun distinct(values: List<Int>): Int {
                    var count = 0
                    var last = Int.MIN_VALUE / 2
                    for (v in values.sorted()) {
                        if (v - last > 2 * near) count++
                        last = v
                    }
                    return count
                }
                val rows = group.filter { it.across }
                val columns = group.filter { !it.across }
                val nr = distinct(rows.map { it.at })
                val nc = distinct(columns.map { it.at })
                if (!((nr >= 3 && nc >= 2) || (nr >= 2 && nc >= 3))) continue
                val left = min(rows.minOfOrNull { it.from } ?: Int.MAX_VALUE, columns.minOfOrNull { it.at } ?: Int.MAX_VALUE)
                val right = max(rows.maxOfOrNull { it.to } ?: 0, columns.maxOfOrNull { it.at } ?: 0)
                val top = min(columns.minOfOrNull { it.from } ?: Int.MAX_VALUE, rows.minOfOrNull { it.at } ?: Int.MAX_VALUE)
                val bottom = max(columns.maxOfOrNull { it.to } ?: 0, rows.maxOfOrNull { it.at } ?: 0)
                if (right - left >= 6f * emPx && bottom - top >= 3f * emPx) found.add(Rect(left, top, right, bottom))
            }
            return found
        }

        // --- the cut -------------------------------------------------------------------------------------------------------------

        /**
         * Cuts a mask into cells. Rows parted by a tall blank first; then rows parted by a small one, where the rows that share a
         * blank column are cut into columns together (the grid of an exercise); then columns.
         */
        private inner class Cutter(private val sums: Sums) {
            private val tall = (H_BIG * emPx).toInt()
            private val wide = (V_MIN * emPx).toInt()
            private val small = max(3, (H_SMALL * emPx).toInt())

            fun trim(x0: Int, y0: Int, x1: Int, y1: Int): IntArray? {
                var top = y0
                while (top < y1 && !sums.any(x0, top, x1, top + 1)) top++
                if (top >= y1) return null
                var bottom = y1
                while (bottom > top && !sums.any(x0, bottom - 1, x1, bottom)) bottom--
                var left = x0
                while (left < x1 && !sums.any(left, top, left + 1, bottom)) left++
                var right = x1
                while (right > left && !sums.any(right - 1, top, right, bottom)) right--
                return intArrayOf(left, top, right, bottom)
            }

            /** The blank rows inside a box (it is trimmed: they are all between two inked rows): starts and ends, two numbers each. */
            private fun rowGaps(b: IntArray): IntArray {
                val found = ArrayList<Int>()
                var y = b[1]
                while (y < b[3]) {
                    if (sums.any(b[0], y, b[2], y + 1)) {
                        y++
                        continue
                    }
                    val from = y
                    while (y < b[3] && !sums.any(b[0], y, b[2], y + 1)) y++
                    found.add(from)
                    found.add(y)
                }
                return found.toIntArray()
            }

            private fun columnGaps(b: IntArray): IntArray {
                val found = ArrayList<Int>()
                var x = b[0]
                while (x < b[2]) {
                    if (sums.any(x, b[1], x + 1, b[3])) {
                        x++
                        continue
                    }
                    val from = x
                    while (x < b[2] && !sums.any(x, b[1], x + 1, b[3])) x++
                    found.add(from)
                    found.add(x)
                }
                return found.toIntArray()
            }

            private fun widest(gaps: IntArray): Int {
                var best = 0
                var i = 0
                while (i < gaps.size) {
                    best = max(best, gaps[i + 1] - gaps[i])
                    i += 2
                }
                return best
            }

            /** How many blank columns wide enough to part two columns of text a box holds. */
            private fun wideGaps(b: IntArray): Int {
                val gaps = columnGaps(b)
                var count = 0
                var i = 0
                while (i < gaps.size) {
                    if (gaps[i + 1] - gaps[i] >= wide) count++
                    i += 2
                }
                return count
            }

            /** A row of one line that is mostly filled areas: the title bar of a box. */
            private fun bar(b: IntArray): Boolean {
                if (b[3] - b[1] > BAR_HEIGHT * emPx) return false
                val ink = maskSums.count(b[0], b[1], b[2], b[3])
                return ink > 0 && solidSums.count(b[0], b[1], b[2], b[3]) * 2 >= ink
            }

            /**
             * The columns of a box: cut again each, unless the box is one line of text, whose pieces between two wide blanks are
             * what they are.
             */
            private fun columns(b: IntArray, gaps: IntArray, depth: Int): List<Node?> {
                val bands = bandsOfColumns(b, gaps, wide)
                return if (b[3] - b[1] <= ONE_LINE * emPx) leaves(bands) else bands.map { cut(it[0], it[1], it[2], it[3], depth + 1) }
            }

            private fun bandsOfRows(b: IntArray, gaps: IntArray, least: Int): List<IntArray> {
                val bands = ArrayList<IntArray>()
                var top = b[1]
                var i = 0
                while (i < gaps.size) {
                    if (gaps[i + 1] - gaps[i] >= least) {
                        bands.add(intArrayOf(b[0], top, b[2], gaps[i]))
                        top = gaps[i + 1]
                    }
                    i += 2
                }
                bands.add(intArrayOf(b[0], top, b[2], b[3]))
                return bands
            }

            private fun bandsOfColumns(b: IntArray, gaps: IntArray, least: Int): List<IntArray> {
                val bands = ArrayList<IntArray>()
                var left = b[0]
                var i = 0
                while (i < gaps.size) {
                    if (gaps[i + 1] - gaps[i] >= least) {
                        bands.add(intArrayOf(left, b[1], gaps[i], b[3]))
                        left = gaps[i + 1]
                    }
                    i += 2
                }
                bands.add(intArrayOf(left, b[1], b[2], b[3]))
                return bands
            }

            private fun node(kind: Int, b: IntArray, children: List<Node?>): Node? {
                val kept = children.filterNotNull()
                if (kept.isEmpty()) return null
                if (kept.size == 1) return kept[0]
                return Node(kind, b[0], b[1], b[2], b[3], kept)
            }

            private fun leaf(b: IntArray): Node = Node(LEAF, b[0], b[1], b[2], b[3])

            private fun leaves(bands: List<IntArray>): List<Node?> = bands.map { band -> trim(band[0], band[1], band[2], band[3])?.let { leaf(it) } }

            fun cut(x0: Int, y0: Int, x1: Int, y1: Int, depth: Int = 0): Node? {
                val b = trim(x0, y0, x1, y1) ?: return null
                if (depth > MAX_DEPTH) return leaf(b)
                val rowGaps = rowGaps(b)
                val tallest = widest(rowGaps)
                if (tallest >= tall) return node(ROWS, b, bandsOfRows(b, rowGaps, tall).map { cut(it[0], it[1], it[2], it[3], depth + 1) })
                if (tallest >= small) {
                    // Rows first: a row that runs across the blank between two columns (the line that opens an exercise, the
                    // title bar of a box) is read before them; the rows that share a blank column are then cut into columns
                    // together.
                    val rows = bandsOfRows(b, rowGaps, small).mapNotNull { trim(it[0], it[1], it[2], it[3]) }
                    val children = ArrayList<Node?>()
                    var i = 0
                    while (i < rows.size) {
                        var best = -1
                        var k = i
                        var count = if (bar(rows[i])) 0 else wideGaps(rows[i])
                        var left = rows[i][0]
                        var right = rows[i][2]
                        var leftmost = rows[i][0]
                        while (k < rows.size && count > 0) {
                            // A row that starts to the left of the rows above it opens something new (the next exercise); so
                            // does a title bar.
                            if (k > i && (rows[k][0] < leftmost - 0.8f * emPx || bar(rows[k]))) break
                            val l = min(left, rows[k][0])
                            val r = max(right, rows[k][2])
                            // A row that closes one of the blanks is not a row of this grid.
                            val n = wideGaps(intArrayOf(l, rows[i][1], r, rows[k][3]))
                            if (n >= count || (k == i + 1 && n > 0 && wideGaps(rows[k]) >= n)) {
                                best = k
                                count = if (k == i) max(count, n) else n
                                left = l
                                right = r
                                leftmost = min(leftmost, rows[k][0])
                                k++
                            } else {
                                break
                            }
                        }
                        if (best >= i) {
                            val union = intArrayOf(left, rows[i][1], right, rows[best][3])
                            children.add(node(COLUMNS, union, columns(union, columnGaps(union), depth)))
                            i = best + 1
                        } else {
                            children.add(leaf(rows[i]))
                            i++
                        }
                    }
                    return node(ROWS, b, children)
                }
                val columnGaps = columnGaps(b)
                if (widest(columnGaps) >= wide) return node(COLUMNS, b, columns(b, columnGaps, depth))
                return leaf(b)
            }
        }

        /**
         * The leaf that holds a panel is cut again, from what the panel prints; the one that holds a table keeps it whole. A panel
         * set inside the panel (a tinted list, the bubble of a drawing) is one block of it in its turn.
         */
        private fun expand(node: Node?, panels: List<Rect>, tables: List<Rect>, pad: Int): Node? {
            if (node == null) return null
            if (node.kind != LEAF) {
                val kids = node.children.mapNotNull { expand(it, panels, tables, pad) }
                if (kids.isEmpty()) return null
                if (kids.size == 1) return kids[0]
                return Node(node.kind, node.x0, node.y0, node.x1, node.y1, kids)
            }
            for (t in tables) {
                val ow = min(node.x1, t.x1) - max(node.x0, t.x0)
                val oh = min(node.y1, t.y1) - max(node.y0, t.y0)
                if (ow <= 0 || oh <= 0 || ow.toLong() * oh < 0.5f * t.area) continue
                // What the leaf holds above and under the grid (the line that opens the exercise) is read on its own.
                val edge = (0.7f * emPx).toInt()
                val parts = ArrayList<Node>()
                val above = t.y0 - node.y0 >= edge
                val below = node.y1 - t.y1 >= edge
                if (above) expand(inner.cut(node.x0, node.y0, node.x1, t.y0 - pad), panels, emptyList(), pad)?.let { parts.add(it) }
                val table = Node(LEAF, node.x0, if (above) max(node.y0, t.y0 - pad) else node.y0, node.x1, if (below) min(node.y1, t.y1 + pad) else node.y1)
                table.klass = PICTURE
                table.whole = true
                parts.add(table)
                if (below) expand(inner.cut(node.x0, t.y1 + pad, node.x1, node.y1), panels, emptyList(), pad)?.let { parts.add(it) }
                return if (parts.size == 1) parts[0] else Node(ROWS, node.x0, node.y0, node.x1, node.y1, parts)
            }
            for (p in panels.sortedByDescending { it.area }) {
                val ow = min(node.x1, p.x1) - max(node.x0, p.x0)
                val oh = min(node.y1, p.y1) - max(node.y0, p.y0)
                if (ow <= 0 || oh <= 0) continue
                val shared = ow.toLong() * oh
                if (shared < 0.5f * p.area || shared < 0.55f * node.width.toLong() * node.height) continue
                val nested =
                    panels.filter { q ->
                        if (q === p || q.area >= 0.6f * p.area) return@filter false
                        val qw = min(q.x1, p.x1) - max(q.x0, p.x0)
                        val qh = min(q.y1, p.y1) - max(q.y0, p.y0)
                        qw > 0 && qh > 0 && qw.toLong() * qh >= 0.8f * q.area
                    }
                if (nested.isEmpty()) return inner.cut(node.x0, node.y0, node.x1, node.y1) ?: node
                val filled = mask.copyOf()
                for (q in nested) {
                    for (y in max(0, q.y0 - pad) until min(h, q.y1 + pad)) java.util.Arrays.fill(filled, y * w + max(0, q.x0 - pad), y * w + min(w, q.x1 + pad), true)
                }
                val sub = Cutter(Sums(filled, w, h)).cut(node.x0, node.y0, node.x1, node.y1) ?: return node
                return expand(sub, nested, emptyList(), pad) ?: node
            }
            return node
        }

        /**
         * A drawing set into a block of text (a figure the lines run beside, a character with its speech bubble in the corner of
         * a box) cannot be parted from it by a blank row or a blank column: the two share both. Where a cell of text holds a good
         * deal of ink that no word accounts for, that ink is taken out of the page as a picture of its own, with the words printed
         * in it, and what is left of the cell is cut again as text.
         */
        private fun carve(node: Node, depth: Int): Node {
            if (node.kind != LEAF) {
                return Node(node.kind, node.x0, node.y0, node.x1, node.y1, node.children.map { carve(it, depth) })
            }
            // (A cell that is mostly filled areas, a title bar over its line, is parted another way: see [splitPicture].)
            if (node.whole || node.klass != 0 || depth >= MAX_CARVES || isPicture(node)) return node
            val picture = drawingIn(node) ?: return node
            // (What is left inside the picture's own rectangle is shown in it already: the words of a bubble whose edge is too
            // pale to be seen.)
            val rest = inner.cut(node.x0, node.y0, node.x1, node.y1)?.let { without(it, picture) }?.let { carve(it, depth + 1) } ?: return picture
            // Read where it stands: above the text, or after it (beside it or under it).
            val first = picture.y1 <= rest.y0 + emPx
            return Node(ROWS, node.x0, node.y0, node.x1, node.y1, if (first) listOf(picture, rest) else listOf(rest, picture))
        }

        /** [node] without the cells that lie in the rectangle of [picture]; null when nothing is left. */
        private fun without(node: Node, picture: Node): Node? {
            if (node.kind == LEAF) {
                val ow = min(node.x1, picture.x1) - max(node.x0, picture.x0)
                val oh = min(node.y1, picture.y1) - max(node.y0, picture.y0)
                return if (ow > 0 && oh > 0 && ow.toLong() * oh >= 0.8f * node.width.toLong() * node.height) null else node
            }
            val kids = node.children.mapNotNull { without(it, picture) }
            if (kids.isEmpty()) return null
            if (kids.size == 1) return kids[0]
            return Node(node.kind, kids.minOf { it.x0 }, kids.minOf { it.y0 }, kids.maxOf { it.x1 }, kids.maxOf { it.y1 }, kids)
        }

        /**
         * The drawing that stands in a cell of text, taken out of the page: its ink leaves [mask], its words leave [words], and
         * the cell that shows it comes back. Null when the cell holds no such drawing, or little text besides it (a figure with its
         * labels is a figure: it stays whole).
         */
        private fun drawingIn(node: Node): Node? {
            val found = wordsIn(node.x0, node.y0, node.x1, node.y1)
            if (found.size < CARVE_WORDS) return null
            val bw = node.width
            val bh = node.height
            if (bw < 4f * emPx || bh < 2.5f * emPx) return null
            // The ink that no word accounts for. (Each word with little room around it: the edge of a bubble passes close to
            // the words it holds, and it is the drawing's.)
            val covered = BooleanArray(bw * bh)
            for (word in found) {
                val size = max(em, word.bottom - word.top)
                val a = (((word.x0 - 0.15f * size) * px).toInt() - node.x0).coerceIn(0, bw)
                val b = (((word.x1 + 0.15f * size) * px).toInt() - node.x0).coerceIn(0, bw)
                val c = (((word.top - 0.2f * size) * px).toInt() - node.y0).coerceIn(0, bh)
                val d = (((word.bottom + 0.15f * size) * px).toInt() - node.y0).coerceIn(0, bh)
                for (y in c until d) java.util.Arrays.fill(covered, y * bw + a, y * bw + b, true)
            }
            // On a coarse grid, the cells that hold such ink; those that hold together are one drawing.
            val cell = max(3, (0.4f * emPx).toInt())
            val gw = (bw + cell - 1) / cell
            val gh = (bh + cell - 1) / cell
            val counts = IntArray(gw * gh)
            for (y in 0 until bh) {
                val row = (node.y0 + y) * w + node.x0
                for (x in 0 until bw) if (mask[row + x] && !covered[y * bw + x]) counts[(y / cell) * gw + x / cell]++
            }
            val seen = BooleanArray(gw * gh)
            val stack = IntArray(gw * gh)
            var best: IntArray? = null
            var bestInk = 0
            val pieces = ArrayList<IntArray>()
            val inks = ArrayList<Int>()
            for (start in 0 until gw * gh) {
                if (counts[start] == 0 || seen[start]) continue
                var top = 0
                stack[top++] = start
                seen[start] = true
                val members = ArrayList<Int>()
                var inkOfIt = 0
                while (top > 0) {
                    val c = stack[--top]
                    members.add(c)
                    inkOfIt += counts[c]
                    val cx = c % gw
                    val cy = c / gw
                    // (Cells two apart hold together: the strokes of a drawing leave such blanks.)
                    for (dy in -2..2) {
                        val yy = cy + dy
                        if (yy < 0 || yy >= gh) continue
                        for (dx in -2..2) {
                            val xx = cx + dx
                            if (xx < 0 || xx >= gw) continue
                            val k = yy * gw + xx
                            if (counts[k] > 0 && !seen[k]) {
                                seen[k] = true
                                stack[top++] = k
                            }
                        }
                    }
                }
                pieces.add(members.toIntArray())
                inks.add(inkOfIt)
                if (inkOfIt > bestInk) {
                    bestInk = inkOfIt
                    best = members.toIntArray()
                }
            }
            var members = best ?: return null
            if (bestInk < CARVE_INK * emPx * emPx) return null
            // The other pieces of the same drawing: those of some size that stand right by it (a bubble and who speaks it).
            run {
                fun boxOf(cells: IntArray): IntArray {
                    val b = intArrayOf(Int.MAX_VALUE, Int.MAX_VALUE, -1, -1)
                    for (c in cells) {
                        b[0] = min(b[0], c % gw)
                        b[1] = min(b[1], c / gw)
                        b[2] = max(b[2], c % gw)
                        b[3] = max(b[3], c / gw)
                    }
                    return b
                }
                val near = max(1, (1.5f * emPx / cell).toInt())
                val joined = BooleanArray(pieces.size)
                var changed = true
                while (changed) {
                    changed = false
                    val box = boxOf(members)
                    for (k in pieces.indices) {
                        if (joined[k] || pieces[k].contentEquals(best) || inks[k] < 0.5f * emPx * emPx) continue
                        val other = boxOf(pieces[k])
                        val dx = max(0, max(other[0] - box[2], box[0] - other[2]))
                        val dy = max(0, max(other[1] - box[3], box[1] - other[3]))
                        if (dx <= near && dy <= near) {
                            joined[k] = true
                            members += pieces[k]
                            changed = true
                            break
                        }
                    }
                }
            }
            // Row by row, from its first cell to its last: what a drawing encloses (the words of a bubble) is the drawing's.
            val from = IntArray(gh) { Int.MAX_VALUE }
            val to = IntArray(gh) { -1 }
            for (c in members) {
                val cy = c / gw
                val cx = c % gw
                if (cx < from[cy]) from[cy] = cx
                if (cx > to[cy]) to[cy] = cx
            }
            // A little more on every side: the strokes that stand right against a word of the drawing (the edge of a bubble by
            // its first letter) were counted as that word's.
            run {
                val firstRow = (0 until gh).firstOrNull { to[it] >= 0 } ?: return null
                val lastRow = (0 until gh).last { to[it] >= 0 }
                for (cy in firstRow..lastRow) {
                    if (to[cy] < 0) continue
                    from[cy] = max(0, from[cy] - 2)
                    to[cy] = min(gw - 1, to[cy] + 2)
                }
                if (firstRow > 0) {
                    from[firstRow - 1] = from[firstRow]
                    to[firstRow - 1] = to[firstRow]
                }
                if (lastRow < gh - 1) {
                    from[lastRow + 1] = from[lastRow]
                    to[lastRow + 1] = to[lastRow]
                }
            }
            var x0 = Int.MAX_VALUE
            var x1 = -1
            var y0 = Int.MAX_VALUE
            var y1 = -1
            for (cy in 0 until gh) {
                if (to[cy] < 0) continue
                x0 = min(x0, from[cy])
                x1 = max(x1, to[cy])
                y0 = min(y0, cy)
                y1 = max(y1, cy)
            }
            if ((x1 - x0 + 1) * cell < 2.5f * emPx || (y1 - y0 + 1) * cell < 2.5f * emPx) return null
            fun inside(xp: Int, yp: Int): Boolean {
                val cy = (yp - node.y0) / cell
                val cx = (xp - node.x0) / cell
                return cy in 0 until gh && to[cy] >= 0 && cx >= from[cy] && cx <= to[cy]
            }
            // The words printed in it are its own, and so are those a machine read off its strokes (a star read as a word): they
            // stand on it. The cell must hold text enough besides them.
            val drawn = BooleanArray(gw * gh)
            for (c in members) drawn[c] = true
            fun onIt(xp: Int, yp: Int): Boolean {
                val cy = (yp - node.y0) / cell
                val cx = (xp - node.x0) / cell
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        val yy = cy + dy
                        val xx = cx + dx
                        if (yy in 0 until gh && xx in 0 until gw && drawn[yy * gw + xx]) return true
                    }
                }
                return false
            }
            val own =
                found.filter {
                    val cx = ((it.x0 + it.x1) / 2f * px).toInt()
                    val cy = ((it.top + it.bottom) / 2f * px).toInt()
                    inside(cx, cy) || onIt(cx, cy)
                }
            val others = found.size - own.size
            if (others < CARVE_WORDS || others < 2 * own.size) return null
            val box = intArrayOf(node.x0 + x0 * cell, node.y0 + y0 * cell, min(node.x1, node.x0 + (x1 + 1) * cell), min(node.y1, node.y0 + (y1 + 1) * cell))
            val solid = solidSums.count(box[0], box[1], box[2], box[3])
            for (cy in 0 until gh) {
                if (to[cy] < 0) continue
                for (y in node.y0 + cy * cell until min(node.y1, node.y0 + (cy + 1) * cell)) {
                    java.util.Arrays.fill(mask, y * w + node.x0 + from[cy] * cell, y * w + min(node.x1, node.x0 + (to[cy] + 1) * cell), false)
                }
            }
            if (own.isNotEmpty()) words.removeAll(own.toSet())
            maskSums = Sums(mask, w, h)
            inner = Cutter(maskSums)
            val picture = Node(LEAF, box[0], box[1], box[2], box[3])
            picture.klass = if (solid >= 0.5f * emPx * emPx) PICTURE else PRINTED
            picture.whole = true
            return picture
        }

        // --- what a cell is ------------------------------------------------------------------------------------------------------

        private fun wordsIn(x0: Int, y0: Int, x1: Int, y1: Int): List<Word> {
            val left = x0 / px - 1f
            val right = x1 / px + 1f
            val top = y0 / px - 1f
            val bottom = y1 / px + 1f
            val found = ArrayList<Word>()
            for (word in words) {
                val cx = (word.x0 + word.x1) / 2f
                val cy = (word.top + word.bottom) / 2f
                if (cx in left..right && cy in top..bottom) found.add(word)
            }
            return found
        }

        /** Words gathered into lines by their height on the page. */
        private fun linesOf(found: List<Word>): List<TLine> {
            class Row(var top: Float, var bottom: Float, val words: ArrayList<Word>)
            val rows = ArrayList<Row>()
            for (word in found.sortedWith(compareBy({ (it.top + it.bottom) / 2f }, { it.x0 }))) {
                val cy = (word.top + word.bottom) / 2f
                var placed = false
                for (row in rows) {
                    val shared = min(word.bottom, row.bottom) - max(word.top, row.top)
                    if (cy >= row.top - 1f && cy <= row.bottom + 1f && shared >= 0.4f * min(word.bottom - word.top, row.bottom - row.top)) {
                        row.words.add(word)
                        row.top = min(row.top, word.top)
                        row.bottom = max(row.bottom, word.bottom)
                        placed = true
                        break
                    }
                }
                if (!placed) rows.add(Row(word.top, word.bottom, arrayListOf(word)))
            }
            return rows.sortedBy { it.top }.map { row -> TLine(row.words.sortedBy { it.x0 }) }
        }

        private fun isPicture(node: Node): Boolean {
            val ink = maskSums.count(node.x0, node.y0, node.x1, node.y1)
            if (ink == 0) return false
            val solid = solidSums.count(node.x0, node.y0, node.x1, node.y1)
            return solid >= 0.9f * emPx * emPx && solid >= 0.25f * ink
        }

        /** True when much of the ink of a cell stands where it has no word: a drawing among the lines, a speech bubble. */
        private fun unexplained(node: Node): Boolean {
            val total = maskSums.count(node.x0, node.y0, node.x1, node.y1)
            if (total == 0) return false
            val bw = node.width
            val bh = node.height
            val covered = BooleanArray(bw * bh)
            for (word in node.words) {
                val size = max(em, word.bottom - word.top)
                val a = (((word.x0 - 0.25f * size) * px).toInt() - node.x0).coerceIn(0, bw)
                val b = (((word.x1 + 0.25f * size) * px).toInt() - node.x0).coerceIn(0, bw)
                val c = (((word.top - 0.45f * size) * px).toInt() - node.y0).coerceIn(0, bh)
                val d = (((word.bottom + 0.35f * size) * px).toInt() - node.y0).coerceIn(0, bh)
                for (y in c until d) java.util.Arrays.fill(covered, y * bw + a, y * bw + b, true)
            }
            var left = 0
            for (y in 0 until bh) {
                val row = (node.y0 + y) * w + node.x0
                for (x in 0 until bw) if (mask[row + x] && !covered[y * bw + x]) left++
            }
            return (left >= 0.3f * total && left >= 0.375f * emPx * emPx) || left >= 2f * CARVE_INK * emPx * emPx
        }

        /**
         * How high the ink stands where a word is, in points, between [upper] and [lower] (rows of the picture that keep the lines
         * above and under out of it): a word of text is never much higher than its type, a fraction set in the line is.
         */
        private fun inkHeight(word: Word, node: Node, upper: Int, lower: Int): Float {
            val x0 = max(node.x0, (word.x0 * px).toInt())
            val x1 = min(node.x1, (word.x1 * px).toInt() + 1)
            if (x1 <= x0) return 0f
            val mid = ((word.top + word.bottom) / 2f * px).toInt()
            val top = max(node.y0, upper)
            val bottom = min(node.y1, lower)
            if (bottom <= top) return 0f
            val at = mid.coerceIn(top, bottom - 1)
            // The run of inked rows around the middle of the word: the blank between a fraction's bar and its numbers does not
            // end it.
            val open = max(2, (0.35f * emPx).toInt())
            var a = at
            var blank = 0
            while (a > top && blank <= open) {
                a--
                blank = if (maskSums.any(x0, a, x1, a + 1)) 0 else blank + 1
            }
            a += blank
            var b = at
            blank = 0
            while (b < bottom - 1 && blank <= open) {
                b++
                blank = if (maskSums.any(x0, b, x1, b + 1)) 0 else blank + 1
            }
            b -= blank
            return max(0, b - a + 1) / px
        }

        private fun classify(node: Node): Int {
            if (node.klass != 0) return node.klass
            val wp = node.width / px
            val hp = node.height / px
            // (A word where the page prints nothing was read off a drawing that has left the page since: see [carve].)
            node.words = wordsIn(node.x0, node.y0, node.x1, node.y1).filter { maskSums.any((it.x0 * px).toInt(), (it.top * px).toInt(), (it.x1 * px).toInt() + 1, (it.bottom * px).toInt() + 1) }
            node.lines = if (node.words.isEmpty()) emptyList() else linesOf(node.words)
            val edge = node.y0 / px < TOP_EDGE * page.height || node.y1 / px > BOTTOM_EDGE * page.height
            val oneLine = hp <= ONE_LINE * em
            node.klass =
                when {
                    wp < 0.35f * em && hp < 0.35f * em -> NONE
                    isPicture(node) -> PICTURE
                    node.lines.isEmpty() -> {
                        // Ink without a word: a drawing in thin strokes, a symbol. A mark too small to be either, a rule, or a
                        // thin mark in the margin (the shade of the edge of the sheet) is dropped.
                        val big = wp >= 0.6f * em && hp >= 0.5f * em
                        val rule = min(wp, hp) <= 0.35f * em && max(wp, hp) >= 3f * em
                        if (big && !rule && !(edge && min(wp, hp) < 1.2f * em)) PRINTED else NONE
                    }
                    edge && oneLine -> {
                        // The running head and the folio: text, so that what follows knows them for what they are.
                        node.head = true
                        PROSE
                    }
                    unexplained(node) -> if (solidSums.count(node.x0, node.y0, node.x1, node.y1) >= 0.5f * emPx * emPx) PICTURE else PRINTED
                    else -> {
                        // A word that stands where the ink is too high to be type of its size was read from a drawing.
                        val lines = node.lines
                        for ((li, line) in lines.withIndex()) {
                            // (No further up than the tails of the line above, no further down than the heads of the line under.)
                            val upper = if (li == 0) node.y0 else ((lines[li - 1].base + 0.25f * em) * px).toInt()
                            val lower = if (li == lines.size - 1) node.y1 else ((lines[li + 1].base - 0.8f * em) * px).toInt()
                            for (word in line.words) {
                                if (word.kind != MISREAD && inkHeight(word, node, upper, lower) > TALL * max(em, word.size)) word.kind = MISREAD
                            }
                        }
                        if (node.lines.all { it.klass() != LINE_PRINTED }) PROSE else PRINTED
                    }
                }
            return node.klass
        }

        private fun singleLine(node: Node): Boolean = node.height / px <= ONE_LINE * em

        private fun rowClass(node: Node): Int = if (node.kind == LEAF) classify(node) else 0

        /** Two rows of one stack: they start together, or one stands under the other (the steps of a calculation). */
        private fun aligned(a: Node, b: Node): Boolean {
            if (abs(a.x0 - b.x0) <= 0.9f * emPx) return true
            val overlap = min(a.x1, b.x1) - max(a.x0, b.x0)
            return overlap >= 0.5f * min(a.width, b.width)
        }

        /** A column of short rows of which one at least is shown as printed: shown whole, as one piece. */
        private fun isStack(node: Node): Boolean {
            if (node.kind == LEAF) return classify(node) == PRINTED
            if (node.kind != ROWS) return false
            val kids = node.children
            val classes = IntArray(kids.size)
            for ((i, k) in kids.withIndex()) {
                classes[i] =
                    when {
                        k.kind == LEAF -> classify(k)
                        k.kind == COLUMNS && singleLine(k) && k.children.all { it.kind == LEAF } -> {
                            val sub = k.children.map { classify(it) }
                            if (PICTURE in sub) PICTURE else if (PRINTED in sub) PRINTED else PROSE
                        }
                        else -> return false
                    }
            }
            if (classes.any { it == PICTURE } || classes.none { it == PRINTED }) return false
            var left = Int.MAX_VALUE
            for ((i, k) in kids.withIndex()) if (classes[i] == PRINTED) left = min(left, k.x0)
            for ((i, k) in kids.withIndex()) {
                if (classes[i] == PROSE && (abs(k.x0 - left) > 0.9f * emPx || wordsIn(k.x0, k.y0, k.x1, k.y1).size > 6)) return false
            }
            return true
        }

        // --- what is given back --------------------------------------------------------------------------------------------------

        private fun emit(node: Node) {
            when (node.kind) {
                LEAF -> emitLeaf(node)
                ROWS -> {
                    val kids = node.children
                    var i = 0
                    while (i < kids.size) {
                        val k = kids[i]
                        // A run of rows that stack: one piece.
                        if (rowClass(k) == PRINTED && singleLine(k)) {
                            var j = i
                            while (j + 1 < kids.size && singleLine(kids[j + 1]) && rowClass(kids[j + 1]) == PRINTED && aligned(kids[j], kids[j + 1]) &&
                                kids[j + 1].y0 - kids[j].y1 <= 0.95f * emPx
                            ) {
                                j++
                            }
                            if (j > i) {
                                var x0 = Int.MAX_VALUE
                                var x1 = 0
                                for (c in i..j) {
                                    x0 = min(x0, kids[c].x0)
                                    x1 = max(x1, kids[c].x1)
                                }
                                flow(listOf(intArrayOf(x0, kids[i].y0, x1, kids[j].y1)))
                                i = j + 1
                                continue
                            }
                        }
                        // A line of a paragraph that has no letter hanging under it stands apart from the next by as much as two
                        // rows of an exercise: the next cell is then the rest of its sentence, not a block of its own.
                        if (i > 0 && goesOn(kids[i - 1], k)) emitLeaf(k, joins = true) else emit(k)
                        i++
                    }
                }
                else -> emitColumns(node)
            }
        }

        /** True when the cell [next] reads as the rest of the sentence that the cell [before] leaves open, right above it. */
        private fun goesOn(before: Node, next: Node): Boolean {
            if (before.kind != LEAF || next.kind != LEAF || classify(before) != PROSE || classify(next) != PROSE) return false
            if (before.head || next.head || next.y0 - before.y1 > 0.95f * emPx) return false
            val last = before.lines.lastOrNull()?.words?.lastOrNull()?.text ?: return false
            val first = next.lines.firstOrNull()?.words?.firstOrNull() ?: return false
            if (last.last() in ".:?!;") return false
            return first.letters >= 2 && first.text[0].isLowerCase() && first.kind == WORD
        }

        private fun emitColumns(node: Node) {
            val kids = node.children
            if (singleLine(node) && kids.all { it.kind == LEAF }) {
                emitRow(node)
                return
            }
            if (kids.all { isStack(it) }) {
                flow(kids.map { intArrayOf(it.x0, it.y0, it.x1, it.y1) })
                return
            }
            // A first column that opens with text, then stacks beside the stacks of the other columns.
            val first = kids[0]
            if (first.kind == ROWS && kids.size >= 2 && kids.drop(1).all { isStack(it) }) {
                for (at in 1 until first.children.size) {
                    val head = first.children.subList(0, at)
                    val tail = first.children.subList(at, first.children.size)
                    var x0 = Int.MAX_VALUE
                    var x1 = 0
                    for (c in tail) {
                        x0 = min(x0, c.x0)
                        x1 = max(x1, c.x1)
                    }
                    val tailNode = if (tail.size > 1) Node(ROWS, x0, tail[0].y0, x1, tail[tail.size - 1].y1, tail) else tail[0]
                    if (isStack(tailNode) && head.all { it.kind == LEAF && classify(it) == PROSE }) {
                        for (c in head) emit(c)
                        flow(listOf(intArrayOf(tailNode.x0, tailNode.y0, tailNode.x1, tailNode.y1)) + kids.drop(1).map { intArrayOf(it.x0, it.y0, it.x1, it.y1) })
                        return
                    }
                }
            }
            for (k in kids) emit(k)
        }

        /** One printed line cut by wide blanks: its pieces of prose are text, the others are shown as printed, in the line. */
        private fun emitRow(node: Node) {
            val live = node.children.filter { classify(it) != NONE }
            if (live.isEmpty()) return
            if (live.all { it.klass == PICTURE }) {
                // The title bar of a box: one picture from its first piece to its last.
                picture(intArrayOf(live.minOf { it.x0 }, live.minOf { it.y0 }, live.maxOf { it.x1 }, live.maxOf { it.y1 }))
                return
            }
            if (live.all { it.klass == PRINTED }) {
                flow(live.map { intArrayOf(it.x0, it.y0, it.x1, it.y1) })
                return
            }
            if (live.any { it.klass == PICTURE }) {
                for (k in live) emit(k)
                return
            }
            if (live.size >= 2 && live.all { it.words.size <= 6 } && live.none { it.head }) {
                // Short pieces set side by side, wide blanks between them: the items of an exercise, the cells of a row. They are
                // shown as printed, side by side: read as one line of text they would run into one another, and the letter that
                // names each is what a machine misreads most.
                flow(live.map { intArrayOf(it.x0, it.y0, it.x1, it.y1) })
                return
            }
            var parts = ArrayList<Part>()
            var source: TLine? = null
            for (k in live) {
                if (k.klass == PROSE) {
                    for (line in k.lines) {
                        val found = if (k.head) line.words.map { Part(it.text, null, it) } else lineParts(line, intArrayOf(k.x0, k.y0, k.x1, k.y1))
                        // Two items of a list set side by side: each is a line of its own.
                        if (found.firstOrNull()?.word == BULLET && parts.isNotEmpty() && source != null) {
                            textLine(parts, source, node.x0, node.x1, opens = true)
                            parts = ArrayList()
                            source = null
                        }
                        if (source == null) source = line
                        parts.addAll(found)
                    }
                } else {
                    parts.add(Part(null, intArrayOf(k.x0, k.y0, k.x1, k.y1)))
                }
            }
            val line = source ?: return
            textLine(parts, line, node.x0, node.x1, opens = true)
        }

        private fun emitLeaf(node: Node, joins: Boolean = false) {
            when (classify(node)) {
                NONE -> Unit
                PICTURE -> if (node.whole || !splitPicture(node)) picture(intArrayOf(node.x0, node.y0, node.x1, node.y1))
                PRINTED -> flow(listOf(intArrayOf(node.x0, node.y0, node.x1, node.y1)))
                else -> {
                    val lines = node.lines
                    var before: List<Part> = emptyList()
                    for ((li, line) in lines.withIndex()) {
                        // The band of the line inside the cell: from halfway to the line above to halfway to the line under.
                        val top = if (li == 0) node.y0 else ((lines[li - 1].bottom + line.top) / 2f * px).toInt().coerceIn(node.y0, node.y1)
                        val bottom = if (li == lines.size - 1) node.y1 else ((line.bottom + lines[li + 1].top) / 2f * px).toInt().coerceIn(node.y0, node.y1)
                        // (The running head and the folio are read as they are: they are dropped further on, by what they say.)
                        val parts = if (node.head) line.words.map { Part(it.text, null, it) } else lineParts(line, intArrayOf(node.x0, top, node.x1, max(bottom, top + 1)))
                        // The lines of a cell are one block, but for an item of a list that starts in it, and for a paragraph that
                        // ended on a short line.
                        val goes =
                            if (li == 0) {
                                joins
                            } else {
                                // (A paragraph ends on a short line, or on a colon; an item opens with its letter, after a line
                                // that ended a sentence.)
                                val last = before.lastOrNull()?.word
                                val stop = last != null && last.last() in ".?!:"
                                val short = lines[li - 1].x1 * px < node.x1 - 2f * emPx
                                val first = parts.firstOrNull()
                                val lettered = first != null && (first.clip != null || first.word!!.count { it.isLetterOrDigit() } == 1)
                                val ended = stop && (short || lettered || last!!.last() == ':')
                                first?.word != BULLET && !ended
                            }
                        // The first words of a page may be the rest of a sentence the page before left open: they do not open
                        // a block by themselves, and what stands before them says (as on any page) whether they go on.
                        val turned = li == 0 && !goes && !begun && !node.head && line.words.firstOrNull()?.let { it.kind == WORD && it.letters >= 2 && it.text[0].isLowerCase() } == true
                        textLine(parts, line, node.x0, node.x1, opens = !goes && !turned, joins = goes)
                        if (!node.head) begun = true
                        before = parts
                    }
                }
            }
        }

        /** A filled bar with lines of text right under or over it: the bar is a picture, the lines are read on their own. */
        private fun splitPicture(node: Node): Boolean {
            if (node.lines.isEmpty()) return false
            val least = (0.9f * emPx).toInt()
            val reach = emPx.toInt()
            // The runs of rows without filled areas.
            var y = node.y0
            while (y < node.y1) {
                if (solidSums.any(node.x0, y, node.x1, y + 1)) {
                    y++
                    continue
                }
                val from = y
                while (y < node.y1 && !solidSums.any(node.x0, y, node.x1, y + 1)) y++
                val to = y
                if (to - from < least) continue
                // The blank row nearest to the edge of the run that touches the filled part.
                var cutAt = -1
                if (from > node.y0) {
                    for (r in from until min(to, from + reach)) {
                        if (!maskSums.any(node.x0, r, node.x1, r + 1)) {
                            cutAt = r
                            break
                        }
                    }
                } else {
                    for (r in to - 1 downTo max(from, to - reach) + 1) {
                        if (!maskSums.any(node.x0, r, node.x1, r + 1)) {
                            cutAt = r
                            break
                        }
                    }
                }
                if (cutAt < 0) continue
                val upper = inner.cut(node.x0, node.y0, node.x1, cutAt)
                val lower = inner.cut(node.x0, cutAt, node.x1, node.y1)
                if (upper == null || lower == null) continue
                emit(upper)
                emit(lower)
                return true
            }
            return false
        }

        /** The blank column nearest to [x] in a band of rows: where a piece of a line may be cut. */
        private fun snap(x: Int, band: IntArray, left: Boolean): Int {
            val reach = (0.7f * emPx).toInt()
            val a = max(band[0], x - reach)
            val b = min(band[2], x + reach)
            if (b <= a) return x
            var best = Float.NEGATIVE_INFINITY
            var bestFrom = -1
            var bestTo = -1
            var c = a
            while (c < b) {
                if (maskSums.any(c, band[1], c + 1, band[3])) {
                    c++
                    continue
                }
                val from = c
                while (c < b && !maskSums.any(c, band[1], c + 1, band[3])) c++
                if (c - from < 2) continue
                val score = (c - from) - 0.5f * abs((from + c) / 2 - x)
                if (score > best) {
                    best = score
                    bestFrom = from
                    bestTo = c
                }
            }
            if (bestFrom < 0) return x
            return if (left) bestTo else bestFrom
        }

        private fun isBullet(word: Word, band: IntArray): Boolean {
            val x0 = max(band[0], (word.x0 * px).toInt() - 2)
            val x1 = min(band[2], (word.x1 * px).toInt() + 2)
            val t = inner.trim(x0, band[1], x1, band[3]) ?: return false
            val bw = t[2] - t[0]
            val bh = t[3] - t[1]
            if (bw > 0.6f * emPx || bh > 0.6f * emPx || abs(bw - bh) > 0.25f * max(bw, bh) + 1) return false
            return bw >= 2 && bh >= 2 && maskSums.count(t[0], t[1], t[2], t[3]) >= BULLET_FILL * bw * bh
        }

        /** The words of a line, and the boxes of what is shown as printed among them. [band] is the room of the line, in pixels. */
        private fun lineParts(line: TLine, band: IntArray): List<Part> {
            val parts = ArrayList<Part>()
            val n = line.words.size
            val bad = BooleanArray(n) { line.words[it].kind == MISREAD }
            // The dot that opens an item of a list is read as a letter ("e", "o") or as a sign: it is known by its shape.
            var bullet = false
            if (n >= 2 && line.words[0].text.length == 1 && !line.words[0].text[0].isDigit() && isBullet(line.words[0], band)) {
                bad[0] = false
                bullet = true
            }
            // A number next to something misread is part of the same expression.
            var changed = true
            while (changed) {
                changed = false
                for (k in 0 until n) {
                    if (!bad[k] && line.words[k].kind == NUMBER && ((k > 0 && bad[k - 1]) || (k + 1 < n && bad[k + 1]))) {
                        bad[k] = true
                        changed = true
                    }
                }
            }
            var i = 0
            while (i < n) {
                if (!bad[i]) {
                    parts.add(Part(if (i == 0 && bullet) BULLET else line.words[i].text, null, line.words[i]))
                    i++
                    continue
                }
                var j = i
                while (j + 1 < n && bad[j + 1]) j++
                val x0 = if (i == 0) band[0] else snap(((line.words[i - 1].x1 + line.words[i].x0) / 2f * px).toInt(), band, true)
                val x1 = if (j == n - 1) band[2] else snap(((line.words[j].x1 + line.words[j + 1].x0) / 2f * px).toInt(), band, false)
                val t = inner.trim(x0, band[1], max(x1, x0 + 1), band[3])
                if (t != null) parts.add(Part(null, intArrayOf(t[0], band[1], t[2], band[3])))
                i = j + 1
            }
            // What the line prints before its first word, apart from it, that no word accounts for: the letter of an item that the
            // machine did not read. It is shown where it stands; nothing that names an item is left out without a word. (Only
            // there: the places a machine gives its words are not sure enough to tell a letter it left out from the last letter
            // of the word before.)
            if (n > 0 && !bullet) {
                val first = (line.words[0].x0 * px).toInt()
                val limit = first - (0.4f * emPx).toInt()
                if (limit - band[0] >= (0.25f * emPx).toInt()) {
                    val t = inner.trim(band[0], band[1], limit, band[3])
                    val least = max(3, (0.25f * emPx).toInt())
                    // (Apart from the word: a blank stands between the two.)
                    if (t != null && t[2] - t[0] >= least && t[3] - t[1] >= least && t[2] <= limit - 1 && !maskSums.any(t[2], band[1], limit, band[3]) &&
                        (parts.firstOrNull()?.clip == null || parts[0].clip!![0] > t[2])
                    ) {
                        parts.add(0, Part(null, intArrayOf(t[0], band[1], t[2], band[3])))
                    }
                }
            }
            return parts
        }

        private fun clipOf(box: IntArray, base: Float): PageClip {
            val x0 = max(0, box[0] - 1) / px
            val y0 = max(0, box[1] - 1) / px
            val x1 = min(w, box[2] + 1) / px
            val y1 = min(h, box[3] + 1) / px
            val descent = if (base.isNaN()) 0f else (y1 - base).coerceIn(0f, max(0f, y1 - y0))
            return PageClip(page.number, x0, y0, x1 - x0, y1 - y0, em, descent)
        }

        /** A line of text, with the pieces of the page that stand in it. */
        private fun textLine(parts: List<Part>, line: TLine, x0: Int, x1: Int, opens: Boolean, joins: Boolean = false) {
            if (parts.isEmpty()) return
            val sb = StringBuilder()
            val clips = ArrayList<PageClip>()
            for (part in parts) {
                if (sb.isNotEmpty()) sb.append(' ')
                if (part.word != null) {
                    sb.append(part.word)
                    (part.source as? Word)?.let { given.add(it) }
                } else {
                    sb.append(TextUtil.CLIP)
                    clips.add(clipOf(part.clip!!, line.base))
                    inlineClips++
                }
            }
            val source = page.lines[line.words[0].line]
            // A machine guessed the size of each line, a point or two off from one line to the next: what is about the size of the
            // page's text is that size. Only type that is plainly larger or smaller keeps its own.
            val own = (if (source.fontSize.isFinite() && source.fontSize > 0f) source.fontSize else em) * scale
            val size = if (abs(own - em) <= SAME_SIZE * em) em else own
            val left = min(line.x0, if (clips.isEmpty()) line.x0 else clips.minOf { it.x })
            val right = max(line.x1, if (clips.isEmpty()) line.x1 else clips.maxOf { it.x + it.width })
            out.add(
                PdfTextLine(
                    text = sb.toString(),
                    x = left,
                    y = source.y,
                    width = max(1f, right - left),
                    height = source.height,
                    fontSize = size,
                    baseline = source.baseline,
                    clips = clips,
                    opens = opens,
                    joins = joins,
                ),
            )
        }

        /**
         * Pieces of the page set side by side, each shown as it is printed: one block. They get the same height, so that the rows
         * of two columns stay level, and a little of the blank to their right, which is what parts them on the page.
         */
        private fun flow(boxes: List<IntArray>) {
            if (boxes.isEmpty()) return
            begun = true
            val top = boxes.minOf { it[1] }
            val bottom = boxes.maxOf { it[3] }
            var base = Float.NaN
            var withWords = false
            for (box in boxes) {
                for (word in wordsIn(box[0], box[1], box[2], box[3])) {
                    withWords = true
                    if (base.isNaN() || word.base > base) base = word.base
                }
            }
            if (withWords) printedWithWords++
            val clips = ArrayList<PageClip>(boxes.size)
            for ((k, box) in boxes.withIndex()) {
                var right = box[2]
                if (k < boxes.size - 1) {
                    // The blank to the right, as far as it is blank, up to the width of a letter or two.
                    val most = min(w, box[2] + (FLOW_GAP * emPx).toInt())
                    while (right < most && !maskSums.any(right, top, right + 1, bottom)) right++
                    if (right < most) right = max(box[2], right - (0.25f * emPx).toInt())
                }
                clips.add(clipOf(intArrayOf(box[0], top, right, bottom), base))
            }
            val sb = StringBuilder()
            for (k in clips.indices) {
                if (k > 0) sb.append(' ')
                sb.append(TextUtil.CLIP)
            }
            val left = clips.minOf { it.x }
            val right = clips.maxOf { it.x + it.width }
            val y = top / px
            val height = (bottom - top) / px
            out.add(PdfTextLine(text = sb.toString(), x = left, y = y, width = right - left, height = height, fontSize = em, baseline = height, clips = clips, opens = true, apart = true))
        }

        private fun picture(box: IntArray) {
            begun = true
            val clip = clipOf(box, Float.NaN)
            out.add(PdfTextLine(text = "", x = clip.x, y = clip.y, width = clip.width, height = clip.height, fontSize = em, figure = clip, opens = true, apart = true))
        }
    }

    private const val TONES = 32768
    private const val BULLET = "•"

    /** The dot of a list fills its box; a small letter does not. */
    private const val BULLET_FILL = 0.78f

    /** The share of a page that a tone must have to be paper, and how far under the lightness of the sheet (0 to 255) it may be. */
    private const val PAPER_SHARE = 0.004f
    private const val PAPER_BELOW = 60

    /** A sheet darker than this is not paper (the cream of an old book is 190 and more, grey paper 170): the page is a plate. */
    private const val MIN_SHEET_LIGHT = 160

    /** Ink is this much darker than the sheet, or this vivid; the rest is a highlight behind a word or two. */
    private const val INK_BELOW = 37
    private const val INK_CHROMA = 100

    /** Strong ink: much darker than the sheet, or vivid and not pale. */
    private const val STRONG_BELOW = 70
    private const val STRONG_CHROMA = 70
    private const val STRONG_VIVID_BELOW = 27

    /**
     * The height of a word of text as a share of "the size of the text" as it is meant here, and the least words from which it is
     * measured. A capital is about seven tenths of the size a typesetter would name; the measure used here is a little smaller
     * than that size, so that a piece of the page shown in the reader's text is read as easily as that text (the faces of screens
     * have larger small letters than those of books).
     */
    private const val TALL_LETTERS = 0.8f
    private const val MIN_MEASURED = 12

    /** A rule is this long at least, in points, and no thicker than this; breaks of this many pixels do not end it. */
    private const val RULE_LENGTH = 36f
    private const val RULE_THICK = 3f
    private const val RULE_BRIDGE = 3

    /** The most ink, as a share of its length, that may stand right against a rule on either side. */
    private const val RULE_ALONE = 0.2f

    /** How far outside the tint of a panel its frame is sought, in points. */
    private const val FRAME_REACH = 7f

    /** A panel is this wide and this high at least, in sizes of the text. */
    private const val PANEL_WIDTH = 5f
    private const val PANEL_HEIGHT = 2f

    /**
     * A drawing is taken out of a cell of text when its ink would cover this many squares of the size of the text, and the cell
     * holds this many words besides it; no more than this many times in one cell.
     */
    private const val CARVE_INK = 3f
    private const val CARVE_WORDS = 8
    private const val MAX_CARVES = 3

    /** The blanks that part, in sizes of the text: two blocks of the page, two columns, two rows. */
    private const val H_BIG = 1.25f
    private const val V_MIN = 1.5f
    private const val H_SMALL = 0.45f
    private const val MAX_DEPTH = 24

    /** The title bar of a box is no higher than this, in sizes of the text. */
    private const val BAR_HEIGHT = 2.4f

    /** A cell this high, in sizes of the text, is one line. */
    private const val ONE_LINE = 1.9f

    /** Ink this many times the size of a word's type is not that word. */
    private const val TALL = 1.45f

    /** The top and the bottom of the page, as shares of its height: where the running head and the folio stand. */
    private const val TOP_EDGE = 0.07f
    private const val BOTTOM_EDGE = 0.95f

    /** The blank kept to the right of a piece set beside another, in sizes of the text. */
    private const val FLOW_GAP = 1.1f

    /** A page with this share of filled areas and fewer words than this is a plate. */
    private const val PLATE_SOLID = 0.09f
    private const val PLATE_WORDS = 80

    /** The most words of a page that may be neither in its text nor shown, as a number and as a share of its words. */
    private const val MAX_LOST = 4
    private const val LOST_SHARE = 0.05f

    /** The least pieces shown as printed for which a page is laid out from its picture. */
    private const val MIN_EVIDENCE = 3

    /** The least pages laid out from their pictures for the book to be laid out that way throughout. */
    private const val MIN_PAGES_THROUGHOUT = 4

    /** How far from the size of the page's text, as a share of it, a line may be guessed and still be of that size. */
    private const val SAME_SIZE = 0.35f
}
