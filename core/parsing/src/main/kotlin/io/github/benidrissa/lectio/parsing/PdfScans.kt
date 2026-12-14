package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfShapes
import io.github.benidrissa.lectio.model.PdfTextLine
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The sizes of the text of scanned pages. A scanned book that comes with its text had that text read by a machine, which guessed
 * the size of the type page by page: the same running text is 10 points on one page and 12 on the next, and inside a paragraph
 * one line may be a point or two off its neighbours. Read as they stand, those sizes turn the paragraphs of whole pages into
 * titles, and hide from the search for figures where the running text is. The running text of a book is set in one size: every
 * scanned page is brought to it, its titles and its small type in proportion.
 *
 * A page born digital says its sizes itself and is left alone.
 */
internal object PdfScans {
    fun level(pages: List<PdfPage>): List<PdfPage> {
        if (pages.isEmpty()) return pages
        val scan = BooleanArray(pages.size) { isScan(pages[it]) }
        if (scan.none { it }) return pages
        val own = FloatArray(pages.size) { if (scan[it]) runningSize(pages[it]).takeIf { size -> size > 0f } ?: laidOutSize(pages[it]) else 0f }
        val target = documentSize(pages, scan, own) ?: return pages
        var changed = false
        val out =
            pages.mapIndexed { i, page ->
                if (!scan[i] || own[i] <= 0f) {
                    page
                } else {
                    val levelled = levelled(page, own[i], target)
                    if (levelled !== page) changed = true
                    levelled
                }
            }
        return if (changed) out else pages
    }

    /** A page that is a picture of itself: one picture covers it. */
    private fun isScan(page: PdfPage): Boolean {
        val shapes = page.shapes
        if (!(page.width > 0f) || !(page.height > 0f)) return false
        for (i in 0 until shapes.size) {
            if (shapes.kinds[i] != PdfShapes.PICTURE) continue
            if (shapes.width(i) >= WHOLE_PAGE * page.width && shapes.height(i) >= WHOLE_PAGE * page.height) return true
        }
        return false
    }

    private fun key(size: Float): Int = Math.round(size * 2f)

    private fun running(line: PdfTextLine): Boolean = line.fontSize.isFinite() && line.fontSize > 0f && TextUtil.wordCount(line.text) >= RUNNING_WORDS

    /**
     * The size the page gives its running text: the one most of its lines of several words are set in. 0 when the page has too
     * little running text to say, or no size that prevails.
     */
    private fun runningSize(page: PdfPage): Float {
        val chars = HashMap<Int, Int>()
        var lines = 0
        var total = 0
        for (line in page.lines) {
            if (!running(line)) continue
            lines++
            total += line.text.length
            chars.merge(key(line.fontSize), line.text.length, Int::plus)
        }
        if (lines < MIN_LINES) return 0f
        val best = chars.maxWithOrNull(compareBy<Map.Entry<Int, Int>> { it.value }.thenBy { -it.key }) ?: return 0f
        if (best.value < PREVAILS * total) return 0f
        return best.key / 2f
    }

    /**
     * A page laid out from its picture ([PdfPage.laidOut]) says its size even when it has next to no running text (a page of
     * exercises): its lines of text were all brought to the size of the page there. 0 for any other page.
     */
    private fun laidOutSize(page: PdfPage): Float {
        if (!page.laidOut) return 0f
        val chars = HashMap<Int, Int>()
        for (line in page.lines) {
            if (line.figure != null || line.apart || !line.fontSize.isFinite() || line.fontSize <= 0f) continue
            chars.merge(key(line.fontSize), line.text.length, Int::plus)
        }
        val best = chars.maxWithOrNull(compareBy<Map.Entry<Int, Int>> { it.value }.thenBy { -it.key }) ?: return 0f
        return best.key / 2f
    }

    /**
     * The size of the running text of the document: what its pages born digital say when they hold enough text, and otherwise
     * the size most of the running text of its scanned pages was given.
     */
    private fun documentSize(pages: List<PdfPage>, scan: BooleanArray, own: FloatArray): Float? {
        val digital = HashMap<Int, Long>()
        var digitalChars = 0L
        val scanned = HashMap<Int, Long>()
        for ((i, page) in pages.withIndex()) {
            if (scan[i]) {
                if (own[i] <= 0f) continue
                var chars = 0L
                for (line in page.lines) if (running(line) && key(line.fontSize) == key(own[i])) chars += line.text.length
                scanned.merge(key(own[i]), chars, Long::plus)
            } else {
                for (line in page.lines) {
                    if (!running(line)) continue
                    digital.merge(key(line.fontSize), line.text.length.toLong(), Long::plus)
                    digitalChars += line.text.length
                }
            }
        }
        val from = if (digitalChars >= MIN_DIGITAL_TEXT) digital else scanned
        val best = from.maxWithOrNull(compareBy<Map.Entry<Int, Long>> { it.value }.thenBy { -it.key }) ?: return null
        return (best.key / 2f).coerceIn(4f, 72f)
    }

    /**
     * [page] with its sizes brought from [own], the size it gives its running text, to [target]. Inside a paragraph, a line whose
     * size is a little off that of the lines around it is a line of that paragraph all the same.
     */
    private fun levelled(page: PdfPage, own: Float, target: Float): PdfPage {
        val ratio = target / own
        if (ratio < MIN_RATIO || ratio > MAX_RATIO) return page
        val lines = page.lines
        var changed = false
        val out = ArrayList<PdfTextLine>(lines.size)
        for ((k, line) in lines.withIndex()) {
            val size = line.fontSize
            if (!size.isFinite() || size <= 0f) {
                out.add(line)
                continue
            }
            val isOwn = abs(size - own) <= SAME
            val near = !isOwn && abs(size - own) <= JITTER * own
            val inParagraph = near && (neighbour(line, lines.getOrNull(k - 1), own) || neighbour(line, lines.getOrNull(k + 1), own))
            val to = if (isOwn || inParagraph) target else (Math.round(size * ratio * 2f) / 2f).coerceIn(2f, 400f)
            if (to != size) {
                changed = true
                out.add(line.copy(fontSize = to))
            } else {
                out.add(line)
            }
        }
        return if (changed) PdfPage(page.number, page.width, page.height, out, page.shapes, page.laidOut) else page
    }

    /** True when [other] is a line of running text in the page's own size set right above or right under [line], in its column. */
    private fun neighbour(line: PdfTextLine, other: PdfTextLine?, own: Float): Boolean {
        if (other == null || !other.fontSize.isFinite() || abs(other.fontSize - own) > SAME) return false
        if (line.bold != other.bold) return false
        val dy = abs(other.y - line.y)
        if (dy < 0.6f * own || dy > 1.9f * own) return false
        val overlap = min(line.x + line.width, other.x + other.width) - max(line.x, other.x)
        return overlap >= 0.5f * min(line.width, other.width) && abs(line.x - other.x) <= 3f * own
    }

    /** The share of a page that its own picture covers. */
    private const val WHOLE_PAGE = 0.9f

    /** A line of this many words is running text, not a label. */
    private const val RUNNING_WORDS = 6

    /** The least lines of running text from which a page says what size it gives it. */
    private const val MIN_LINES = 4

    /** The share of the running text of a page that its size must hold to prevail. */
    private const val PREVAILS = 0.5f

    /** The least running text, in characters, from which the pages born digital say the size of the document. */
    private const val MIN_DIGITAL_TEXT = 2000L

    /** Two sizes this close are one size. */
    private const val SAME = 0.26f

    /** How far, as a share of the size, a line inside a paragraph may be off its neighbours. */
    private const val JITTER = 0.18f

    /** Beyond these, the page is not the running text of the book set a little larger or smaller: it is something else. */
    private const val MIN_RATIO = 0.6f
    private const val MAX_RATIO = 1.6f
}
