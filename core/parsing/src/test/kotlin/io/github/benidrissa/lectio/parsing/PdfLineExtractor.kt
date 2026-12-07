package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.FixedWidthText
import io.github.benidrissa.lectio.model.PdfOutlineEntry
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfTextLine
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.interactive.action.PDActionGoTo
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import java.io.File
import java.io.Writer
import kotlin.math.max

/**
 * The extractor the importer needs on the phone, written here against PDFBox 2.0 (the line pdfbox-android follows): one
 * [PdfTextLine] per visual line, split wherever the horizontal gap is wider than 1.4 times the font size so that two columns
 * (or a table) never end up in one line. `y` is the top of the line measured from the top of the page.
 */
class PdfLineExtractor private constructor() : PDFTextStripper() {
    private val words = ArrayList<List<TextPosition>>()
    private val lines = ArrayList<PdfTextLine>()
    private val result = ArrayList<PdfPage>()

    init {
        sortByPosition = true
    }

    override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
        if (textPositions.isNotEmpty()) words.add(ArrayList(textPositions))
    }

    override fun writeWordSeparator() = Unit

    override fun writeLineSeparator() = flushLine()

    override fun writeParagraphStart() = Unit

    override fun writeParagraphEnd() = flushLine()

    override fun writePageEnd() = flushLine()

    override fun endPage(page: PDPage) {
        flushLine()
        val box = page.mediaBox
        result.add(PdfPage(currentPageNo, box.width, box.height, ArrayList(lines)))
        lines.clear()
    }

    private fun flushLine() {
        if (words.isEmpty()) return
        val segments = ArrayList<MutableList<List<TextPosition>>>()
        var current = ArrayList<List<TextPosition>>()
        for (w in words) {
            if (current.isNotEmpty()) {
                val previous = current.last().last()
                val first = w.first()
                val gap = first.xDirAdj - (previous.xDirAdj + previous.widthDirAdj)
                val size = max(previous.fontSizeInPt, first.fontSizeInPt)
                if (gap > 1.4f * size) {
                    segments.add(current)
                    current = ArrayList()
                }
            }
            current.add(w)
        }
        segments.add(current)
        words.clear()
        for (segment in segments) lines.add(toLine(segment))
    }

    private fun toLine(segment: List<List<TextPosition>>): PdfTextLine {
        val text = segment.joinToString(" ") { word -> word.joinToString("") { it.unicode.orEmpty() } }
        val all = segment.flatten()
        val x = all.minOf { it.xDirAdj }
        val right = all.maxOf { it.xDirAdj + it.widthDirAdj }
        val baseline = all.maxOf { it.yDirAdj }
        val sizes = HashMap<Int, Int>()
        var boldChars = 0
        var italicChars = 0
        var monoChars = 0
        var chars = 0
        for (p in all) {
            val unicode = p.unicode.orEmpty()
            if (unicode.isBlank()) continue
            val key = Math.round(p.fontSizeInPt * 10f)
            sizes[key] = (sizes[key] ?: 0) + unicode.length
            chars += unicode.length
            if (isBold(p)) boldChars += unicode.length
            if (isItalic(p)) italicChars += unicode.length
            if (isMono(p)) monoChars += unicode.length
        }
        val size = (sizes.entries.maxByOrNull { it.value }?.key ?: 100) / 10f
        val monospace = chars > 0 && monoChars * 10 >= chars * 8
        if (monospace) {
            // As on the phone: a line of code is measured from its first visible character and keeps its spacing.
            val visible = all.filter { it.unicode.orEmpty().isNotBlank() }
            val code = FixedWidthText.rebuild(all.map { it.unicode.orEmpty() }, FloatArray(all.size) { all[it].xDirAdj }, FloatArray(all.size) { all[it].widthDirAdj })
            if (code != null && visible.isNotEmpty()) {
                val left = visible.minOf { it.xDirAdj }
                return PdfTextLine(code.trim(), left, baseline - 0.8f * size, visible.maxOf { it.xDirAdj + it.widthDirAdj } - left, size * 1.2f, size, bold = boldChars * 2 >= chars, italic = italicChars * 2 >= chars, monospace = true)
            }
        }
        return PdfTextLine(
            text = text,
            x = x,
            y = baseline - 0.8f * size,
            width = right - x,
            height = size * 1.2f,
            fontSize = size,
            bold = chars > 0 && boldChars * 2 >= chars,
            italic = chars > 0 && italicChars * 2 >= chars,
            // Fixed-width by name only: its characters do not sit on a grid, so it is ordinary text.
            monospace = false,
        )
    }

    private fun isBold(p: TextPosition): Boolean {
        val font = p.font
        val name = font.name.orEmpty().lowercase()
        // Nimbus and Adobe call their bold faces "Medi" and "Bd"; others say Bold, Black, Heavy, Demi.
        if (BOLD_NAME.containsMatchIn(name)) return true
        val descriptor = font.fontDescriptor ?: return false
        return descriptor.isForceBold || descriptor.fontWeight >= 600f
    }

    private fun isItalic(p: TextPosition): Boolean {
        val font = p.font
        val name = font.name.orEmpty().lowercase()
        if (name.contains("italic") || name.contains("oblique")) return true
        return font.fontDescriptor?.isItalic == true
    }

    /** The same rule as the phone's extractor: the font says it is fixed-width, or its name does. */
    private fun isMono(p: TextPosition): Boolean {
        val font = p.font
        val name = font.name.orEmpty().replace(Regex("^[A-Z]{6}\\+"), "").lowercase().replace(Regex("[\\s_-]"), "")
        if (OCR_LAYER_NAME.containsMatchIn(name)) return false
        return font.fontDescriptor?.isFixedPitch == true || MONO_NAME.containsMatchIn(name)
    }

    companion object {
        private val MONO_NAME =
            Regex(
                "mono(?!type)|courier|consol|menlo|monaco|typewriter|inconsolata|sourcecode|firacode|cascadia|lettergothic|lucidacon|andalemo|" +
                    "prestige|terminal|fixedsys|ocrb|hack(regular|bold|italic)?$|^(lm|nimbus)mon|txtt|" +
                    "^(cm|lm)(b|sl|i|u|v|cs)?tt[a-z]*\\d*$|^(ec|sf|tc|la|lh)(tt|st|it|tc)\\d+$",
            )
        private val OCR_LAYER_NAME = Regex("glyphless|invisible|hidden(horz|vert)?ocr")
        private val BOLD_NAME = Regex("bold|black|heavy|demi|medi$|medi[-,]|[-,]bd|[-,]b$|extrabold|semibold")

        fun extract(document: PDDocument): List<PdfPage> {
            val extractor = PdfLineExtractor()
            extractor.writeText(document, Writer.nullWriter())
            return extractor.result
        }

        fun extract(bytes: ByteArray): List<PdfPage> = PDDocument.load(bytes).use { extract(it) }

        fun extract(file: File): List<PdfPage> = PDDocument.load(file).use { extract(it) }

        /** The bookmarks of the file as outline entries (1-based pages, distance of the target from the top of its page). */
        fun outline(document: PDDocument): List<PdfOutlineEntry> {
            val root = document.documentCatalog.documentOutline ?: return emptyList()
            val out = ArrayList<PdfOutlineEntry>()
            fun walk(node: PDOutlineNode, level: Int) {
                var item: PDOutlineItem? = node.firstChild
                while (item != null) {
                    var destination = item.destination
                    if (destination == null) {
                        val action = item.action
                        if (action is PDActionGoTo) destination = action.destination
                    }
                    if (destination is PDNamedDestination) destination = document.documentCatalog.findNamedDestinationPage(destination)
                    if (destination is PDPageDestination) {
                        val pageNumber = destination.retrievePageNumber()
                        if (pageNumber >= 0) {
                            val page = document.getPage(pageNumber)
                            val top = (destination as? PDPageXYZDestination)?.top?.takeIf { it > 0 }?.let { page.mediaBox.height - it.toFloat() }
                            out.add(PdfOutlineEntry(item.title.orEmpty(), level, pageNumber + 1, top))
                        }
                    }
                    walk(item, level + 1)
                    item = item.nextSibling
                }
            }
            walk(root, 1)
            return out
        }
    }
}
