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
)

data class PdfPage(val number: Int, val width: Float, val height: Float, val lines: List<PdfTextLine>)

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
