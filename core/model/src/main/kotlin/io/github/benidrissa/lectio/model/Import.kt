package io.github.benidrissa.lectio.model

import kotlinx.coroutines.flow.Flow
import java.io.File

/** A block as a parser found it, before sentences and sections are worked out (see `ContentBuilder` in `:core:text`). */
data class RawBlock(
    val kind: BlockKind,
    val text: String,
    val level: Int = 0,
    val spans: List<TextSpan> = emptyList(),
    /**
     * For [BlockKind.IMAGE]: a file name relative to the images directory given to the parser, or, for a web page, the absolute URL of the
     * picture (the importer downloads it and rewrites this to a relative name).
     */
    val image: String? = null,
    val page: Int? = null,
    /** For [BlockKind.IMAGE] in a PDF: the piece of the original page that is the figure (see [Block.clip]). */
    val clip: PageClip? = null,
)

/** What a parser returns for one file. */
data class ParsedDocument(
    val title: String?,
    val author: String?,
    /** ISO 639-1 code when the file declares one. */
    val language: String?,
    val format: DocFormat,
    val blocks: List<RawBlock>,
    /** Cover picture, relative to the images directory. */
    val cover: String? = null,
    val pageCount: Int? = null,
    val warnings: Set<ImportWarning> = emptySet(),
)

enum class SniffedFormat { EPUB, PDF, HTML, TEXT, DRM_EBOOK, UNKNOWN }

/** Why an import failed. Each has a clear message in French in the interface. */
enum class ImportError {
    UNSUPPORTED_FORMAT,

    /** Books locked by DRM (Adobe, Kindle, LCP) are out of scope: the app says so and never tries to get around it. */
    DRM_PROTECTED,
    PASSWORD_PROTECTED,
    EMPTY_DOCUMENT,
    CORRUPTED,
    TOO_LARGE,
    NETWORK,
    NOT_FOUND,

    /** A DOI for which no open-access version exists. */
    NO_OPEN_ACCESS,
    OCR_FAILED,
    STORAGE_FULL,
    UNKNOWN,
}

class DocumentParseException(val error: ImportError, message: String? = null, cause: Throwable? = null) : Exception(message, cause)

/** One line of text of a PDF page with its place on the page, in points, origin at the top left. Lines come in reading order. */
data class PdfTextLine(
    val text: String,
    val x: Float,
    /** Top of the line. */
    val y: Float,
    val width: Float,
    val height: Float,
    /** The most common font size of the line, in points. */
    val fontSize: Float,
    val bold: Boolean = false,
    val italic: Boolean = false,
    /** Most of the line is set in a fixed-width font (Courier, a "Mono" face): the mark of program code in a book. */
    val monospace: Boolean = false,
    /** The distance of the baseline under [y], when the extractor knows it better than "the bottom of the line". */
    val baseline: Float = height,
    /** The wide blanks inside the line, from left to right: where something that is not text may stand (a formula drawn as shapes). */
    val gaps: List<PdfGap> = emptyList(),
    /**
     * Where the words of [text] stand: the left and the right edge of each run of characters between two spaces, two numbers a
     * word, in their order. Empty when the extractor cannot say (the count would not match the words of the text).
     */
    val words: FloatArray = NO_WORDS,
    /**
     * The line is not printed by the file: it is text laid unseen over the picture of a page, as a recognition tool writes what
     * it read of a scan (and as Lectio's own reading of a scanned page is). Such text may be wrong where the page is right.
     */
    val hidden: Boolean = false,
    /**
     * For a line of a page laid out from its picture ([PdfPage.laidOut]): the pieces of the page shown in the line, one for each
     * [CLIP_CHAR] of [text], in their order.
     */
    val clips: List<PageClip> = emptyList(),
    /** For such a page: the line is nothing but a picture of the page, this one. */
    val figure: PageClip? = null,
    /** For such a page: the line opens a block of its own (it is never the continuation of the line before). */
    val opens: Boolean = false,
    /** For such a page: the line is a block by itself (pieces of the page set side by side); no line before or after joins it. */
    val apart: Boolean = false,
    /** For such a page: the line goes on from the line before it, in the same block, whatever its place on the page says. */
    val joins: Boolean = false,
) {
    companion object {
        val NO_WORDS: FloatArray = FloatArray(0)
    }
}

/** A blank inside a line of a PDF: [at] is the index in the line's text where the text goes on after it, [left] and [right] its edges. */
data class PdfGap(val at: Int, val left: Float, val right: Float)

/**
 * What a PDF page draws outside its text: filled or stroked paths and pictures, each as a box in points from the top left of the page.
 * Kept as plain arrays, because a book of two thousand pages holds hundreds of thousands of them during an import.
 */
class PdfShapes(
    /** Four numbers per shape: left, top, width, height. */
    val boxes: FloatArray,
    /** One per shape: how light its colour is, from 0 (black) to 100 (white). Ink is dark; the tints of a drawing are light. */
    val tones: ByteArray,
    /** One per shape: [PATH], [BOX] or [PICTURE]. */
    val kinds: ByteArray,
    /**
     * The page drew more than was kept shape by shape (a map, a plot of thousands of points): what is here says where it draws, not
     * what each stroke is.
     */
    val crowded: Boolean = false,
    /**
     * For each [PICTURE] shape, in their order: a number that names the picture inside the file (the same picture drawn on several
     * pages has the same number), or 0 when the file does not name it. Empty when nothing is known.
     */
    val pictures: IntArray = NO_PICTURES,
) {
    val size: Int get() = tones.size

    fun x(i: Int): Float = boxes[4 * i]

    fun y(i: Int): Float = boxes[4 * i + 1]

    fun width(i: Int): Float = boxes[4 * i + 2]

    fun height(i: Int): Float = boxes[4 * i + 3]

    /** True when one picture covers a page of [width] by [height] almost entirely: the page is an image of itself (a scan). */
    fun coversPage(width: Float, height: Float): Boolean {
        for (i in 0 until size) if (kinds[i] == PICTURE && width(i) >= 0.9f * width && height(i) >= 0.9f * height) return true
        return false
    }

    /**
     * The same without the shapes smaller than [side] points: the pictures and the large strokes, which say where the figures of
     * the page are, without the thousands of small ones that only formulas need.
     */
    fun large(side: Float): PdfShapes {
        var kept = 0
        for (i in 0 until size) if (kinds[i] == PICTURE || maxOf(width(i), height(i)) >= side) kept++
        if (kept == size) return this
        val outBoxes = FloatArray(4 * kept)
        val outTones = ByteArray(kept)
        val outKinds = ByteArray(kept)
        var at = 0
        for (i in 0 until size) {
            if (kinds[i] != PICTURE && maxOf(width(i), height(i)) < side) continue
            System.arraycopy(boxes, 4 * i, outBoxes, 4 * at, 4)
            outTones[at] = tones[i]
            outKinds[at] = kinds[i]
            at++
        }
        // Every picture is kept, in its order: their numbers still match.
        return PdfShapes(outBoxes, outTones, outKinds, crowded = true, pictures = pictures)
    }

    companion object {
        /** Any outline: the shape of a letter, a curve, a slanted line. */
        const val PATH: Byte = 0

        /** Only horizontal and vertical edges: a rule, a frame, a tinted box, a bar. */
        const val BOX: Byte = 1
        const val PICTURE: Byte = 2

        /**
         * Ink seen in the picture of a scanned page, too small to be a picture by itself: a dot of a plot, a tick, a thin stroke.
         * It is no shape of the file: it says only that something is printed there, which a caption may name.
         */
        const val INK: Byte = 3
        private val NO_PICTURES = IntArray(0)
        val NONE = PdfShapes(FloatArray(0), ByteArray(0), ByteArray(0))

        /** One picture that covers a whole page of [width] by [height]: what a page that is only a scan draws. */
        fun wholePage(width: Float, height: Float): PdfShapes = PdfShapes(floatArrayOf(0f, 0f, width, height), byteArrayOf(100), byteArrayOf(PICTURE))
    }
}

/**
 * A page of a PDF as its file gives it. [laidOut] is set on a scanned page that was laid out again from its picture (see
 * [DocumentParsers.findPictures]): its [lines] are then in reading order, each block marked ([PdfTextLine.opens],
 * [PdfTextLine.apart]), with the pieces of the page to show where the text read by a machine cannot be trusted; nothing more is
 * sought on such a page (no figure, no table, no column).
 *
 * [relaid] holds those lines for a page that reads well enough as it is, and was left so: a book most of whose pages had to be
 * laid out from their pictures is laid out that way throughout, which is only known once all its pages were seen.
 */
data class PdfPage(
    val number: Int,
    val width: Float,
    val height: Float,
    val lines: List<PdfTextLine>,
    val shapes: PdfShapes = PdfShapes.NONE,
    val laidOut: Boolean = false,
    val relaid: List<PdfTextLine>? = null,
)

/**
 * The text of a line set in a fixed-width font, rebuilt from where its characters stand on the page. Every character goes to the
 * column it occupies, so the spaces of the original come back in the same number whether the file drew them or only skipped over
 * them: the comments of a listing stay aligned, a directory tree keeps its shape.
 */
object FixedWidthText {
    /**
     * [glyphs] are the characters of one line as the PDF holds them (a glyph may be several characters), [starts] and [widths]
     * their left edges and advances in points. Null when the characters do not sit on a regular grid (the font was not
     * fixed-width after all): the caller then keeps the text as extracted.
     */
    fun rebuild(glyphs: List<String>, starts: FloatArray, widths: FloatArray): String? {
        val order = ArrayList<Int>(glyphs.size)
        for (i in glyphs.indices) {
            if (i < starts.size && i < widths.size && glyphs[i].isNotBlank() && starts[i].isFinite()) order.add(i)
        }
        if (order.isEmpty()) return null
        val single = order.filter { glyphs[it].length == 1 && widths[it].isFinite() && widths[it] > 0f }.map { widths[it] }.sorted()
        if (single.isEmpty()) return null
        val advance = single[single.size / 2]
        // A fixed-width font gives every character the same advance; a proportional one that only claims to be fixed does not.
        val regular = single.count { kotlin.math.abs(it - advance) <= 0.06f * advance }
        if (regular * 10 < single.size * 9) return null
        order.sortBy { starts[it] }
        val left = starts[order[0]]
        val out = StringBuilder()
        // Columns written so far. Not the length of the text: one glyph may be several characters (a ligature, an emoji).
        var written = 0
        for (i in order) {
            val column = Math.round((starts[i] - left) / advance)
            // A gap of more than a few screens of spaces is a mistake of the file, not an alignment.
            var missing = (column - written).coerceAtMost(MAX_GAP)
            while (missing-- > 0) {
                out.append(' ')
                written++
            }
            out.append(glyphs[i])
            written++
        }
        return out.toString()
    }

    private const val MAX_GAP = 120
}

/** One entry of a PDF's own table of contents (its bookmarks). Books and long reports usually have one. */
data class PdfOutlineEntry(
    val title: String,
    /** Depth in the table of contents, 1 for the top level. */
    val level: Int,
    /** The page it points to, 1 based. */
    val page: Int,
    /** Distance from the top of that page in points, when the bookmark gives one. */
    val top: Float? = null,
)

/**
 * The format readers, free of Android so that they run in plain JVM tests. Implemented in `:core:parsing`.
 * Every method throws [DocumentParseException] when the file cannot be read.
 */
interface DocumentParsers {
    /** Tells the format from the first bytes of the file (at least 4 KB when available), its name and its declared MIME type. */
    fun sniff(head: ByteArray, fileName: String?, mimeType: String?): SniffedFormat

    /** Reads an EPUB 2 or 3. Pictures are written into [imagesDir]. Throws [ImportError.DRM_PROTECTED] for a locked book. */
    fun parseEpub(file: File, imagesDir: File): ParsedDocument

    /** Keeps the article of a web page (no menus, no adverts). Picture blocks carry absolute URLs. */
    fun parseHtml(html: String, baseUrl: String?): ParsedDocument

    /** Reads plain text or Markdown. */
    fun parseText(text: String, fileName: String?): ParsedDocument

    /** Turns the positioned lines of a PDF into headings, paragraphs and captions, dropping page numbers and running headers. */
    fun structurePdf(pages: List<PdfPage>, title: String?, author: String?): ParsedDocument

    /**
     * Like [structurePdf], with the PDF's own table of contents: when [outline] is not empty, its entries are the headings (title,
     * level, page), far more reliable in a long book than guessing from font sizes. This default ignores the outline.
     */
    fun structurePdf(pages: List<PdfPage>, title: String?, author: String?, outline: List<PdfOutlineEntry>): ParsedDocument =
        structurePdf(pages, title, author)

    /**
     * Looks at the picture of a page that is an image of itself (a scan, with or without a layer of text read by a machine) and
     * returns the page with the places where it prints something that is not its text noted as pictures ([PdfShapes.PICTURE]), so
     * that its figures are found like those of any other page. [pixels] is the whole page drawn [width] by [height], row by row,
     * one ARGB value per pixel; some 600 pixels of width are enough for that.
     *
     * With two pixels a point and more, a page whose text cannot be trusted as it was read (the formulas of a mathematics book,
     * exercises set in columns) is also laid out again from its picture, and comes back [PdfPage.laidOut]. Never throws. This
     * default finds nothing.
     */
    fun findPictures(page: PdfPage, pixels: IntArray, width: Int, height: Int): PdfPage = page
}

/** Works out the type and the figures of a document at import. Implemented in `:core:coach`. */
interface DocumentAnalyzer {
    fun stats(content: DocumentContent): DocStats

    fun detectType(content: DocumentContent, stats: DocStats, format: DocFormat): DocType
}

enum class ImportStage { DOWNLOADING, READING, EXTRACTING_TEXT, OCR, ANALYZING, SAVING }

sealed interface ImportProgress {
    /** [fraction] is 0..1 when it can be known, else null. */
    data class Working(val stage: ImportStage, val fraction: Float? = null) : ImportProgress

    data class Done(val document: DocumentInfo) : ImportProgress

    data class Failed(val error: ImportError, val detail: String? = null) : ImportProgress
}

/** Brings documents into the library. Implemented in `:core:importer`. Collecting a flow runs the import; cancelling stops it. */
interface ImportService {
    /** A `content://` or `file://` URI from the system picker, or handed over by another app ("Open with Lectio", share). */
    fun importUri(uri: String, source: SourceKind = SourceKind.FILE): Flow<ImportProgress>

    /** A direct link to a PDF or an EPUB, a web article, or a DOI (`10.xxxx/...` or a `doi.org` link). */
    fun importUrl(url: String): Flow<ImportProgress>

    /** Text shared from another app. */
    fun importText(title: String?, text: String): Flow<ImportProgress>
}

/** What the importer hands to the library to be stored. */
data class NewDocument(
    val title: String,
    val author: String?,
    val language: String,
    val format: DocFormat,
    val source: SourceKind,
    val sourceLabel: String?,
    val detectedType: DocType,
    val stats: DocStats,
    val pageCount: Int?,
    val content: DocumentContent,
    val warnings: Set<ImportWarning>,
    /** Directory holding the pictures named by the blocks. The library moves it into the document's own directory. May be null. */
    val imagesDir: File?,
    /** Cover picture, relative to [imagesDir]. */
    val cover: String?,
    /** The original PDF to keep for the page view. The library moves it. May be null. */
    val original: File?,
)
