package io.github.benidrissa.lectio.importer

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.contentstream.operator.text.SetTextRenderingMode
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageTree
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitRectangleDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import io.github.benidrissa.lectio.model.CLIP_CHAR
import io.github.benidrissa.lectio.model.FixedWidthText
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.PdfOutlineEntry
import io.github.benidrissa.lectio.model.PdfGap
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfShapes
import io.github.benidrissa.lectio.model.PdfTextLine
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.Writer
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** What the text layer of a PDF holds, page by page, with what the pipeline needs to decide whether OCR is called for. */
internal class PdfExtraction(
    /** One entry per page read, in order. A page without a text layer has no lines. */
    val pages: List<PdfPage>,
    /** Numbers (1 based) of the pages that look like scans: pictures and almost no text. */
    val scanPages: List<Int>,
    /** Pages in the file, which may be more than were read. */
    val pageCount: Int,
    val truncated: Boolean,
    val title: String?,
    val author: String?,
    /** Language declared by the PDF (`/Lang`), as written. */
    val language: String?,
    /** The PDF's own table of contents; empty when it has none or when it is broken. */
    val outline: List<PdfOutlineEntry>,
)

/**
 * Reads the text of a PDF with PdfBox-Android, one page at a time, with the place and the style of every line.
 *
 * Memory stays flat whatever the size of the file: PdfBox keeps its buffers in a scratch file, only one page of text is held at once, the
 * pictures are never decoded, and the document is closed and opened again every [REOPEN_EVERY] pages so that nothing it has parsed
 * accumulates. Encrypted files that need a password and files whose owner forbids extracting the text are refused, not forced.
 */
internal class PdfTextExtractor(private val context: Context, private val messages: Messages) {
    suspend fun extract(
        file: File,
        scratchDir: File,
        maxPages: Int,
        minCharsForText: Int,
        onPage: (page: Int, total: Int) -> Unit,
    ): PdfExtraction {
        ensureLoader(context)
        scratchDir.mkdirs()
        var document = open(file, scratchDir)
        try {
            if (document.isEncrypted) {
                val permission = document.currentAccessPermission
                if (!permission.canExtractContent() && !permission.canExtractForAccessibility()) {
                    throw ImportFailure(ImportError.DRM_PROTECTED, messages.pdfLocked())
                }
            }
            val total = document.numberOfPages
            if (total <= 0) throw ImportFailure(ImportError.CORRUPTED, messages.noPages())
            val limit = minOf(total, maxPages)

            val title = text { document.documentInformation?.title }
            val author = text { document.documentInformation?.author }
            val language = text { document.documentCatalog.language }
            val outline = readOutline(document, limit)

            val stripper = LineStripper()
            val pages = ArrayList<PdfPage>(limit)
            var shapesKept = 0
            val scans = ArrayList<Int>()
            for (number in 1..limit) {
                currentCoroutineContext().ensureActive()
                if (number > 1 && (number - 1) % REOPEN_EVERY == 0) {
                    document.close()
                    document = open(file, scratchDir)
                }
                val page = try { document.getPage(number - 1) } catch (e: Exception) { null }
                val (width, height) = sizeOf(page)
                // A page PdfBox cannot read is a page without text, not the end of the import.
                val lines =
                    try {
                        stripper.linesOf(document, number)
                    } catch (e: IOException) {
                        // A full disk is not a page without text: PdfBox keeps its buffers in a scratch file.
                        if (isNoSpace(e)) throw ImportFailure(ImportError.STORAGE_FULL, cause = e)
                        emptyList()
                    } catch (e: RuntimeException) {
                        emptyList()
                    }
                val characters = lines.sumOf { line -> line.text.count { !it.isWhitespace() } }
                if (characters < minCharsForText && page != null && hasPictures(page)) scans.add(number)
                // The shapes of a page are kept until the document is structured: a book that draws on every page must not fill the
                // memory of the phone with them. Past the limit only the pictures and the large strokes are kept: they still say
                // where the figures are. A page without text keeps its shapes too: it may be nothing but a figure.
                val drawn = stripper.shapes()
                val shapes = if (shapesKept >= MAX_SHAPES_KEPT) drawn.large(LARGE_SHAPE) else drawn
                shapesKept += shapes.size
                pages.add(PdfPage(number, width, height, lines, shapes))
                onPage(number, limit)
            }
            return PdfExtraction(pages, scans, total, total > limit, title, author, language, outline)
        } finally {
            try {
                document.close()
            } catch (e: IOException) {
                // Already closed, or the scratch file is gone: nothing left to release.
            }
        }
    }

    private fun open(file: File, scratchDir: File): PDDocument =
        try {
            PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly().setTempDir(scratchDir))
        } catch (e: InvalidPasswordException) {
            throw ImportFailure(ImportError.PASSWORD_PROTECTED, cause = e)
        } catch (e: IOException) {
            if (isNoSpace(e)) throw ImportFailure(ImportError.STORAGE_FULL, cause = e)
            // A lock that is not the usual password one (Adobe's rights management, a vendor's own handler) is a locked book.
            if (e.message.orEmpty().startsWith("No security handler")) throw ImportFailure(ImportError.DRM_PROTECTED, cause = e)
            throw ImportFailure(ImportError.CORRUPTED, messages.unreadable(), e)
        } catch (e: RuntimeException) {
            throw ImportFailure(ImportError.CORRUPTED, messages.unreadable(), e)
        }

    private inline fun text(read: () -> String?): String? =
        try {
            read()?.trim()?.takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            null
        }

    private fun sizeOf(page: PDPage?): Pair<Float, Float> {
        if (page == null) return DEFAULT_WIDTH to DEFAULT_HEIGHT
        return try {
            val box = page.cropBox
            val quarterTurn = (page.rotation / 90) % 2 != 0
            val width = if (quarterTurn) box.height else box.width
            val height = if (quarterTurn) box.width else box.height
            if (width > 0f && height > 0f) width to height else DEFAULT_WIDTH to DEFAULT_HEIGHT
        } catch (e: Exception) {
            DEFAULT_WIDTH to DEFAULT_HEIGHT
        }
    }

    /** True when the page draws a picture (directly, or through a form), looked at without decoding anything. */
    private fun hasPictures(page: PDPage): Boolean =
        try {
            page.resources?.let { picturesIn(it, 0) } ?: false
        } catch (e: Exception) {
            false
        }

    private fun picturesIn(resources: com.tom_roush.pdfbox.pdmodel.PDResources, depth: Int): Boolean {
        var checked = 0
        for (name in resources.getXObjectNames()) {
            if (++checked > MAX_XOBJECTS_CHECKED) break
            if (resources.isImageXObject(name)) return true
            if (depth < 2) {
                val form = resources.getXObject(name) as? com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject ?: continue
                val inner = form.resources ?: continue
                if (picturesIn(inner, depth + 1)) return true
            }
        }
        return false
    }

    // --- Table of contents ---------------------------------------------------------------------------------------------------------

    /**
     * The bookmarks, in document order, with their depth, page and offset from the top of the page. Cyclic or broken outlines are
     * cut short; whatever goes wrong, the answer is a shorter list, never a failure.
     */
    private fun readOutline(document: PDDocument, pageLimit: Int): List<PdfOutlineEntry> {
        val entries = ArrayList<PdfOutlineEntry>()
        try {
            val root = document.documentCatalog.documentOutline ?: return emptyList()
            val seen = IdentityHashMap<Any, Boolean>()
            val stack = ArrayDeque<Pair<Iterator<PDOutlineItem>, Int>>()
            stack.addLast(root.children().iterator() to 1)
            var steps = 0
            while (stack.isNotEmpty() && entries.size < MAX_OUTLINE_ENTRIES && steps++ < MAX_OUTLINE_STEPS) {
                val (iterator, level) = stack.last()
                if (!iterator.hasNext()) {
                    stack.removeLast()
                    continue
                }
                val item = iterator.next()
                // A bookmark that points back to one already seen would make the walk endless: drop the rest of that list.
                if (seen.put(item.getCOSObject(), true) != null) {
                    stack.removeLast()
                    continue
                }
                entryOf(item, level, document, pageLimit)?.let { entries.add(it) }
                if (level < MAX_OUTLINE_DEPTH && item.hasChildren()) stack.addLast(item.children().iterator() to level + 1)
            }
        } catch (e: Exception) {
            // Keep what was read.
        } catch (e: StackOverflowError) {
            // Same.
        }
        return entries
    }

    private fun entryOf(item: PDOutlineItem, level: Int, document: PDDocument, pageLimit: Int): PdfOutlineEntry? {
        val title = item.title?.replace(Regex("\\s+"), " ")?.trim()
        if (title.isNullOrEmpty()) return null
        return try {
            val target = item.findDestinationPage(document) ?: return null
            val index = document.pages.indexOf(target)
            if (index < 0 || index >= pageLimit) return null
            PdfOutlineEntry(title, level, index + 1, topOf(destinationOf(item, document), target))
        } catch (e: Exception) {
            null
        }
    }

    private fun destinationOf(item: PDOutlineItem, document: PDDocument): PDDestination? {
        var destination: PDDestination? = item.getDestination()
        if (destination == null) {
            val action = item.getAction()
            if (action is PDActionGoTo) destination = action.getDestination()
        }
        if (destination is PDNamedDestination) destination = document.documentCatalog.findNamedDestinationPage(destination)
        return destination
    }

    /** The offset from the top of the page, in points, when the destination gives one and the page is not rotated. */
    private fun topOf(destination: PDDestination?, page: PDPage): Float? {
        val raw =
            when (destination) {
                is PDPageXYZDestination -> destination.getTop()
                is PDPageFitWidthDestination -> destination.getTop()
                is PDPageFitRectangleDestination -> destination.getTop()
                else -> return null
            }
        if (raw < 0 || page.rotation % 360 != 0) return null
        val box = page.cropBox
        val fromTop = box.upperRightY - raw
        return fromTop.takeIf { it >= 0f && it <= box.height }
    }

    companion object {
        /** The document is closed and reopened this often, so that what PdfBox has parsed and buffered does not pile up. */
        const val REOPEN_EVERY = 100

        /** Shapes kept for a whole document, at 18 bytes each: a textbook of 2 000 pages full of formulas has a third of this. */
        const val MAX_SHAPES_KEPT = 1_500_000

        /** A shape of this many points or more is part of a drawing, not of a formula. */
        const val LARGE_SHAPE = 24f
        private const val MAX_XOBJECTS_CHECKED = 40
        private const val MAX_OUTLINE_ENTRIES = 20_000
        private const val MAX_OUTLINE_STEPS = 200_000
        private const val MAX_OUTLINE_DEPTH = 8
        private const val DEFAULT_WIDTH = 595f
        private const val DEFAULT_HEIGHT = 842f

        private val loaderReady = AtomicBoolean(false)

        private fun ensureLoader(context: Context) {
            if (loaderReady.compareAndSet(false, true)) PDFBoxResourceLoader.init(context.applicationContext)
        }
    }
}

/** A [PDFTextStripper] that keeps what it reads as positioned lines instead of one long string. */
internal class LineStripper : PDFTextStripper() {
    private val lines = ArrayList<PdfTextLine>()
    private val words = StringBuilder()
    private val positions = ArrayList<TextPosition>()
    private val styles = IdentityHashMap<PDFont, Style>()

    /** What the page draws besides its text, noted during the same pass. */
    private val tracker = PdfShapeTracker(this).also { it.install() }
    private var drawn = PdfShapes.NONE

    /** The characters of the page that the file writes without painting them: the text a recognition tool laid over a scan. */
    private val unseen = IdentityHashMap<TextPosition, Boolean>()

    init {
        // Keep the order of the content stream: sorting a whole page would weave the columns together.
        sortByPosition = false
        suppressDuplicateOverlappingText = true
        // How the text is painted ("3 Tr": not at all) is not something a reader of text follows by itself.
        addOperator(SetTextRenderingMode())
    }

    override fun processTextPosition(text: TextPosition) {
        val mode = try { graphicsState?.textState?.renderingMode } catch (e: RuntimeException) { null }
        if (mode == RenderingMode.NEITHER || mode == RenderingMode.NEITHER_CLIP) unseen[text] = true
        super.processTextPosition(text)
    }

    /** The one page [linesOf] is reading, 1 based. */
    private var target = 0

    /**
     * The default walks every page of the file to find the ones in the range, and looks at the content of each: asked page after page,
     * that makes a long book quadratic and keeps the content of every page it passed. Here only the wanted page is touched.
     */
    override fun processPages(pages: PDPageTree) {
        if (target < 1 || target > pages.count) return
        val page = pages.get(target - 1)
        if (page.hasContents()) {
            tracker.begin(page)
            processPage(page)
        }
    }

    /** The shapes drawn on the page that [linesOf] read last. */
    fun shapes(): PdfShapes = drawn

    /** The lines of page [number] (1 based) of [document], in the order the stripper gives them. */
    fun linesOf(document: PDDocument, number: Int): List<PdfTextLine> {
        lines.clear()
        words.setLength(0)
        positions.clear()
        // The styles are remembered for one page only. A font object holds all it has parsed, and a file may give every page a
        // font of its own: the invisible text a recognition tool lays over a scan comes with a table of 65 536 characters for
        // each page, which no phone can keep for four hundred pages.
        styles.clear()
        unseen.clear()
        target = number
        drawn = PdfShapes.NONE
        tracker.begin(null)
        // The stripper counts pages itself and, since the loop that counts them is bypassed, it stays at zero: let it read from zero.
        startPage = 0
        endPage = Int.MAX_VALUE
        try {
            writeText(document, DiscardingWriter)
            flushLine()
        } finally {
            // The masks a scanner paints the ink of a sheet with are not pictures; a mask drawn on a page whose text is the
            // file's own is one (a drawing in one colour): the text of the page says which page this is.
            val scan = lines.isNotEmpty() && lines.count { it.hidden } * 2 > lines.size
            drawn = tracker.end(dropMasks = scan)
            unseen.clear()
        }
        val found = ArrayList(lines)
        lines.clear()
        return found
    }

    override fun writeString(text: String, textPositions: List<TextPosition>) {
        if (textPositions.isEmpty()) return
        // Text that runs up or down the margin (a stamp, a watermark) is not part of the reading flow.
        val direction = textPositions[0].getDir()
        if (direction == 90f || direction == 270f) return
        words.append(text)
        positions.addAll(textPositions)
    }

    override fun writeWordSeparator() {
        if (words.isNotEmpty() && words.last() != ' ') words.append(' ')
    }

    override fun writeLineSeparator() = flushLine()

    override fun writeParagraphStart() = flushLine()

    override fun writeParagraphEnd() = flushLine()

    override fun writePageEnd() = flushLine()

    override fun endArticle() = flushLine()

    private fun flushLine() {
        if (positions.isNotEmpty()) buildLine(words.toString(), positions)?.let { lines.add(it) }
        words.setLength(0)
        positions.clear()
    }

    private fun buildLine(raw: String, source: List<TextPosition>): PdfTextLine? {
        val text = LineText.clean(raw)
        if (text.isEmpty()) return null
        var left = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        val sizes = HashMap<Int, Int>()
        var total = 0
        var boldChars = 0
        var italicChars = 0
        var monoChars = 0
        var unseenChars = 0
        val baselines = HashMap<Int, Int>()
        // Wide blanks between two characters that follow each other: counted in characters that are not spaces, placed in the text below.
        var gapsAt: ArrayList<Int>? = null
        var gapEdges: ArrayList<Float>? = null
        var solid = 0
        var lastRight = Float.NaN
        // The left and the right edge of every character that is not a space, in their order: where the words stand.
        var edges = FloatArray(2 * source.size + 8)
        for (position in source) {
            val unicode = position.unicode ?: continue
            var weight = 0
            for (c in unicode) if (!c.isWhitespace()) weight++
            if (weight == 0) continue
            val x = position.getXDirAdj()
            val y = position.getYDirAdj()
            val width = position.getWidthDirAdj()
            if (!x.isFinite() || !y.isFinite()) continue
            val size = position.fontSizeInPt
            val glyphSolid = LineText.solid(unicode)
            if (glyphSolid > 0) {
                val reference = if (size.isFinite() && size > 0f) size else 10f
                if (solid > 0 && lastRight.isFinite() && x - lastRight >= GAP_EMS * reference) {
                    val at = gapsAt ?: ArrayList<Int>().also { gapsAt = it }
                    val edges = gapEdges ?: ArrayList<Float>().also { gapEdges = it }
                    at.add(solid)
                    edges.add(lastRight)
                    edges.add(x)
                }
                lastRight = x + if (width.isFinite() && width > 0f) width else 0f
                if (edges.size < 2 * (solid + glyphSolid)) edges = edges.copyOf(2 * (solid + glyphSolid) + 16)
                for (k in solid until solid + glyphSolid) {
                    edges[2 * k] = x
                    edges[2 * k + 1] = lastRight
                }
                solid += glyphSolid
            }
            baselines.merge(Math.round(y * 2f), weight) { a, b -> a + b }
            var height = position.heightDir
            if (!height.isFinite() || height <= 0f) height = if (size.isFinite() && size > 0f) size * 0.8f else 0f
            left = minOf(left, x)
            right = maxOf(right, x + if (width.isFinite() && width > 0f) width else 0f)
            top = minOf(top, y - height)
            bottom = maxOf(bottom, y)
            if (size.isFinite() && size > 0f) sizes.merge(Math.round(size * 10f), weight) { a, b -> a + b }
            total += weight
            val style = styleOf(position.font)
            if (style.bold) boldChars += weight
            if (style.italic) italicChars += weight
            if (style.monospace) monoChars += weight
            if (style.layer || unseen.containsKey(position)) unseenChars += weight
        }
        if (total == 0 || left > right || top > bottom) return null
        val dominant = sizes.maxByOrNull { it.value }?.key?.let { it / 10f } ?: (bottom - top)
        // A line of prose with a word or two of code in it is still prose: only a line that is nearly all fixed-width counts, and
        // only if its characters really sit on a grid ("American Typewriter" is a proportional face, whatever its name says).
        val code = if (monoChars * 10 >= total * 8) codeText(source) else null
        val monospace = code != null
        // Where most of the characters stand: a line that ends on a subscript keeps the baseline of its words.
        val baseline = baselines.maxByOrNull { it.value }?.key?.let { it / 2f } ?: bottom
        return PdfTextLine(
            text = code ?: text,
            x = left,
            y = top,
            width = right - left,
            height = bottom - top,
            fontSize = dominant,
            bold = boldChars * 2 > total,
            italic = italicChars * 2 > total,
            monospace = monospace,
            baseline = (baseline - top).coerceIn(0f, bottom - top),
            gaps = if (monospace) emptyList() else gapsIn(text, solid, gapsAt, gapEdges),
            words = if (monospace) PdfTextLine.NO_WORDS else wordsIn(text, solid, edges),
            hidden = unseenChars * 2 > total,
        )
    }

    /**
     * The left and right edges of each word of the cleaned [text], from those of its characters; none when the two do not agree
     * (see [gapsIn]).
     */
    private fun wordsIn(text: String, solid: Int, edges: FloatArray): FloatArray {
        var inText = 0
        var count = 0
        var inside = false
        for (c in text) {
            if (c.isWhitespace()) {
                inside = false
            } else {
                inText++
                if (!inside) count++
                inside = true
            }
        }
        // (A line that is nothing but a soft hyphen has a character in its text and none that was counted.)
        if (count == 0 || solid <= 0 || (inText != solid && !(inText == solid + 1 && text.endsWith('-')))) return PdfTextLine.NO_WORDS
        val out = FloatArray(2 * count)
        var word = -1
        var seen = 0
        inside = false
        for (c in text) {
            if (c.isWhitespace()) {
                inside = false
                continue
            }
            if (!inside) {
                word++
                out[2 * word] = Float.MAX_VALUE
                out[2 * word + 1] = -Float.MAX_VALUE
                inside = true
            }
            // (The hyphen that a soft hyphen became at the end of the line has the place of the last character.)
            val k = minOf(seen, solid - 1).coerceAtLeast(0)
            out[2 * word] = minOf(out[2 * word], edges[2 * k])
            out[2 * word + 1] = maxOf(out[2 * word + 1], edges[2 * k + 1])
            seen++
        }
        return out
    }

    /** The blanks found among the characters, each given its place in the cleaned [text]. None when the two do not agree. */
    private fun gapsIn(text: String, solid: Int, at: List<Int>?, edges: List<Float>?): List<PdfGap> {
        if (at == null || edges == null) return emptyList()
        var inText = 0
        for (c in text) if (!c.isWhitespace()) inText++
        // The words went through the stripper's own normalisation: when it changed their letters, the count no longer says where.
        // (A soft hyphen that ends the line was turned into a real one: one character more, after every blank.)
        if (inText != solid && !(inText == solid + 1 && text.endsWith('-'))) return emptyList()
        val out = ArrayList<PdfGap>(at.size)
        var seen = 0
        var index = 0
        for (k in at.indices) {
            while (index < text.length && seen < at[k]) {
                if (!text[index].isWhitespace()) seen++
                index++
            }
            out.add(PdfGap(index, edges[2 * k], edges[2 * k + 1]))
        }
        return out
    }

    /** A line of code keeps its spacing: its characters are put back in their columns. Null when they do not sit on a grid. */
    private fun codeText(source: List<TextPosition>): String? {
        val glyphs = ArrayList<String>(source.size)
        val starts = FloatArray(source.size)
        val widths = FloatArray(source.size)
        for ((i, position) in source.withIndex()) {
            glyphs.add(position.unicode.orEmpty())
            starts[i] = position.getXDirAdj()
            widths[i] = position.getWidthDirAdj()
        }
        return FixedWidthText.rebuild(glyphs, starts, widths)?.let(LineText::cleanCode)?.takeIf { it.isNotEmpty() }
    }

    private fun styleOf(font: PDFont?): Style {
        if (font == null) return NO_STYLE
        return styles.getOrPut(font) {
            val descriptor = try { font.getFontDescriptor() } catch (e: Exception) { null }
            val ownName = try { font.getName() } catch (e: Exception) { null }
            val name = ownName ?: descriptor?.getFontName()
            val bold = FontStyle.isBold(name, descriptor?.fontWeight ?: 0f, descriptor?.isForceBold ?: false)
            val italic = FontStyle.isItalic(name, descriptor?.italicAngle ?: 0f, descriptor?.isItalic ?: false)
            val fixedPitch = try { descriptor?.isFixedPitch ?: false } catch (e: Exception) { false }
            Style(bold, italic, FontStyle.isMonospace(name, fixedPitch), FontStyle.isOcrLayer(name))
        }
    }

    /** [layer]: the font is the one a recognition tool writes its unseen text in. */
    private class Style(val bold: Boolean, val italic: Boolean, val monospace: Boolean, val layer: Boolean = false)

    private object DiscardingWriter : Writer() {
        override fun write(cbuf: CharArray, off: Int, len: Int) = Unit

        override fun flush() = Unit

        override fun close() = Unit
    }

    private companion object {
        val NO_STYLE = Style(bold = false, italic = false, monospace = false)

        /** A blank this wide, in font sizes, is more than the space between two words, even on a line stretched to fill its width. */
        const val GAP_EMS = 0.8f
    }
}

/** Bold and italic from a font's name and descriptor: "Bold", "Black", "Semibold", "Italic", "Oblique", or a weight of 600 and more. */
internal object FontStyle {
    private val subsetPrefix = Regex("^[A-Z]{6}\\+")
    private val boldMarkers = listOf("bold", "black", "heavy", "demi", "cmbx", "semib")

    // Nimbus (the free Times of most LaTeX papers) calls its bold "Medi", and Linux Libertine / Biolinum end theirs with "TB".
    private val boldName = Regex("medi(ital)?$|(libertine|biolinum)[a-z]*t(b|bi)$")
    private val italicName =
        Regex("italic|oblique|slanted|kursiv|reguital|(medi|bold)ital$|-ital\\b|-it$|cmti\\d|cmsl\\d|cmbxti|(libertine|biolinum)[a-z]*t(i|bi)$")

    fun isBold(fontName: String?, weight: Float, forceBold: Boolean): Boolean {
        if (forceBold || weight >= 600f) return true
        val name = plain(fontName)
        return boldMarkers.any { it in name } || boldName.containsMatchIn(name)
    }

    fun isItalic(fontName: String?, italicAngle: Float, flaggedItalic: Boolean): Boolean {
        if (flaggedItalic || italicAngle != 0f) return true
        return italicName.containsMatchIn(fontName.orEmpty().replace(subsetPrefix, "").lowercase())
    }

    /**
     * A fixed-width face, the type of program listings: the font says so itself, or its name does ("UbuntuMono", "Courier New",
     * "Consolas", the "tt" typewriter faces of LaTeX such as CMTT10 and SFTT1000).
     */
    fun isMonospace(fontName: String?, fixedPitch: Boolean): Boolean {
        val name = plain(fontName)
        // The invisible text that an OCR tool lays over a scan claims a fixed pitch: it is the text of the page, not code.
        if (ocrLayerName.containsMatchIn(name)) return false
        return fixedPitch || monoName.containsMatchIn(name)
    }

    private val ocrLayerName = Regex("glyphless|invisible|hidden(horz|vert)?ocr")

    /** True for the font of the unseen text a recognition tool lays over a scan ("GlyphLessFont", "HiddenHorzOCR"). */
    fun isOcrLayer(fontName: String?): Boolean = ocrLayerName.containsMatchIn(plain(fontName))

    private val monoName =
        Regex(
            "mono(?!type)|courier|consol|menlo|monaco|typewriter|inconsolata|sourcecode|firacode|cascadia|lettergothic|lucidacon|andalemo|" +
                "prestige|terminal|fixedsys|ocrb|hack(regular|bold|italic)?$|^(lm|nimbus)mon|txtt|" +
                // The typewriter faces of TeX: Computer Modern and Latin Modern (cmtt10, cmsltt10, lmtt10), then EC and CM-Super,
                // which call theirs tt, st (slanted), it (italic: their text italic is "ti") and tc (capitals). A bare "TT2" or
                // "F1TT3" is the name some programs give any embedded font: it says nothing about its width.
                "^(cm|lm)(b|sl|i|u|v|cs)?tt[a-z]*\\d*$|^(ec|sf|tc|la|lh)(tt|st|it|tc)\\d+$",
        )

    private fun plain(name: String?): String = name.orEmpty().replace(subsetPrefix, "").lowercase().replace(Regex("[\\s_-]"), "")
}

/** Cleans the text of one line: ligatures spelled out, control characters and soft hyphens handled, spaces collapsed. */
internal object LineText {
    private val ligatures =
        mapOf('ﬀ' to "ff", 'ﬁ' to "fi", 'ﬂ' to "fl", 'ﬃ' to "ffi", 'ﬄ' to "ffl", 'ﬅ' to "st", 'ﬆ' to "st")
    private val spaces = Regex("[ \\t\\u000B\\u000C\\r\\n]+")

    /** How many characters of the cleaned text [glyph] gives that are not spaces: what [clean] keeps of it. */
    fun solid(glyph: String): Int {
        var n = 0
        for (c in glyph) {
            val ligature = ligatures[c]
            when {
                ligature != null -> n += ligature.length
                c.isISOControl() || c == '￾' || c == '￿' || c == CLIP_CHAR || c == '­' || c.isWhitespace() -> Unit
                else -> n++
            }
        }
        return n
    }

    fun clean(raw: String): String {
        val out = StringBuilder(raw.length)
        for (c in raw) {
            val ligature = ligatures[c]
            when {
                ligature != null -> out.append(ligature)
                // The character that stands for a formula taken from the page is ours to place: one found in a file is a blank.
                c.isISOControl() || c == '￾' || c == '￿' || c == CLIP_CHAR -> out.append(' ')
                else -> out.append(c)
            }
        }
        var text = out.toString().replace(spaces, " ").trim()
        // A soft hyphen at the end of a line is the hyphen of a split word; inside a line it is invisible.
        if (text.endsWith('­')) text = text.dropLast(1) + "-"
        return text.replace("­", "")
    }

    /** The same for a line of code, whose runs of spaces mean something: they are kept. */
    fun cleanCode(raw: String): String {
        val out = StringBuilder(raw.length)
        for (c in raw) {
            val ligature = ligatures[c]
            when {
                ligature != null -> out.append(ligature)
                c == '\t' || c == ' ' -> out.append(' ')
                c.isISOControl() || c == '￾' || c == '￿' || c == '­' -> Unit
                else -> out.append(c)
            }
        }
        return out.toString().trim()
    }
}
