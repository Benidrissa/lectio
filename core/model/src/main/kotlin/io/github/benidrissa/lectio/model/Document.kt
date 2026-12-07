package io.github.benidrissa.lectio.model

import kotlinx.serialization.Serializable

/** How the document was read in. [PDF_SCANNED] means its text comes from on-device OCR. */
@Serializable
enum class DocFormat { EPUB, PDF, PDF_SCANNED, WEB, TEXT }

/** The kinds of document the suggestion engine tells apart (section 2.4 of the design). */
@Serializable
enum class DocType { SCIENTIFIC_ARTICLE, TEXTBOOK, REPORT, ESSAY, NARRATIVE, UNKNOWN }

/** Where the document came from. [DRIVE] is a file picked through the system picker from Google Drive. */
@Serializable
enum class SourceKind { FILE, DRIVE, URL, WEB_PAGE, DOI, SHARED }

@Serializable
enum class BlockKind { HEADING, PARAGRAPH, LIST_ITEM, QUOTE, CAPTION, IMAGE, FORMULA, CODE, TABLE, FOOTNOTE, REFERENCE }

/** What part of the document a section is, found from its heading. Drives the skim mode and the suggestions. */
@Serializable
enum class SectionRole {
    FRONT_MATTER,
    ABSTRACT,
    SUMMARY,
    INTRODUCTION,
    METHODS,
    RESULTS,
    DISCUSSION,
    CONCLUSION,
    RECOMMENDATIONS,
    EXERCISES,
    REFERENCES,
    APPENDIX,
    BODY,
}

@Serializable
enum class SpanKind { BOLD, ITALIC, SUPERSCRIPT, SUBSCRIPT, LINK, CODE }

/** Inline formatting over `[start, end)` of a block's text. [href] is set for [SpanKind.LINK]. */
@Serializable
data class TextSpan(val start: Int, val end: Int, val kind: SpanKind, val href: String? = null)

/**
 * One unit of the document in reading order: a heading, a paragraph, a caption, an image...
 *
 * Everything the reading techniques do is addressed by block [index] and sentence number, whatever the file format was.
 */
@Serializable
data class Block(
    val index: Int,
    val kind: BlockKind,
    /** Plain text. Empty for an image without alternative text. For a table, rows are lines and cells are separated by tabs. */
    val text: String,
    /** Offsets in [text] where each sentence starts, in order. The first is 0 whenever [text] is not blank. */
    val sentenceStarts: List<Int> = emptyList(),
    /** Heading level 1..6 for a heading, nesting depth (0 based) for a list item, 0 otherwise. */
    val level: Int = 0,
    /** Index into [DocumentContent.sections]. */
    val section: Int = 0,
    /** For [BlockKind.IMAGE]: the image file, relative to the document's directory. */
    val image: String? = null,
    /** The source page, 1 based, when the format has pages (PDF). */
    val page: Int? = null,
    val spans: List<TextSpan> = emptyList(),
)

val Block.sentenceCount: Int get() = sentenceStarts.size

/** The character range of sentence [i] in [Block.text], end exclusive. */
fun Block.sentenceBounds(i: Int): Pair<Int, Int> {
    val start = sentenceStarts[i]
    val end = if (i + 1 < sentenceStarts.size) sentenceStarts[i + 1] else text.length
    return start to end
}

fun Block.sentence(i: Int): String {
    val (start, end) = sentenceBounds(i)
    return text.substring(start, end).trim()
}

/** The index of the sentence holding character [offset], or -1 for a block without sentences. */
fun Block.sentenceAt(offset: Int): Int {
    if (sentenceStarts.isEmpty()) return -1
    var found = 0
    for (i in sentenceStarts.indices) if (sentenceStarts[i] <= offset) found = i else break
    return found
}

/** True for blocks made of running text that a reader reads and a voice can speak. */
val Block.isProse: Boolean
    get() = kind == BlockKind.PARAGRAPH || kind == BlockKind.LIST_ITEM || kind == BlockKind.QUOTE

/** A stretch of the document under one heading. A document without headings has one section. */
@Serializable
data class Section(
    val index: Int,
    /** The heading text, or an empty string for text that comes before the first heading. */
    val title: String,
    /** The heading level, 1..6. 0 for the untitled opening section. */
    val level: Int,
    val role: SectionRole,
    /** First block of the section (its heading when it has one) and last block, both inclusive. */
    val firstBlock: Int,
    val lastBlock: Int,
    /** Words of running text in the section. */
    val wordCount: Int,
)

/** The whole document, as stored on the phone after import. */
@Serializable
data class DocumentContent(
    val blocks: List<Block>,
    val sections: List<Section>,
)

/** A stretch of one block: `[start, end)` in its text. Used to tie a question or an idea to its source. */
@Serializable
data class Passage(val block: Int, val start: Int, val end: Int)

/** Figures about the structure of a document, computed once at import. */
@Serializable
data class DocStats(
    val wordCount: Int = 0,
    val sectionCount: Int = 0,
    val headingCount: Int = 0,
    val paragraphCount: Int = 0,
    val figureCount: Int = 0,
    /** Headings for every 1000 words: how well the text is signposted. */
    val headingsPer1000Words: Float = 0f,
    val hasAbstract: Boolean = false,
    val hasConclusion: Boolean = false,
    val hasReferences: Boolean = false,
    /** Share of paragraphs that are dialogue, 0..1. High for novels. */
    val dialogueShare: Float = 0f,
)

@Serializable
enum class ImportWarning {
    /** The text was read by OCR. */
    OCR_USED,

    /** The OCR was unsure of itself: expect mistakes. */
    OCR_LOW_QUALITY,

    /** Columns, tables or formulas that the extraction may have garbled. */
    COMPLEX_LAYOUT,

    /** Only part of the document could be read. */
    TRUNCATED,

    /** No open-access full text was found: only the summary was imported. */
    ABSTRACT_ONLY,
}

/** A document in the library. */
data class DocumentInfo(
    val id: String,
    val title: String,
    val author: String? = null,
    /** ISO 639-1 code such as "fr" or "en", or "und" when unknown. */
    val language: String = "fr",
    val format: DocFormat,
    val source: SourceKind,
    /** Where it came from (file name, URL or DOI), for display. */
    val sourceLabel: String? = null,
    /** The type in use: the person's choice when they corrected it, else [detectedType]. */
    val docType: DocType,
    val detectedType: DocType,
    val stats: DocStats,
    val pageCount: Int? = null,
    val addedAt: Long,
    val lastOpenedAt: Long? = null,
    val finishedAt: Long? = null,
    /** Reading position: the block at the top of the screen when the reader was left. */
    val lastBlock: Int = 0,
    /** Reading position as a share of the document, 0..1. */
    val progress: Float = 0f,
    /** Share of the blocks that have been on screen at least once, 0..1. */
    val coverage: Float = 0f,
    /** Absolute path of the cover picture, if there is one. */
    val coverPath: String? = null,
    /** Absolute path of the stored original file when the original pages can be shown (PDF). */
    val originalPath: String? = null,
    val warnings: Set<ImportWarning> = emptySet(),
)

/** Reading speed used for time estimates only. It is indicative, and never shown as a score. */
const val DEFAULT_WORDS_PER_MINUTE: Int = 230

/** Minutes needed to read [words] at [wordsPerMinute], at least 1. */
fun readingMinutes(words: Int, wordsPerMinute: Int = DEFAULT_WORDS_PER_MINUTE): Int =
    if (words <= 0) 0 else maxOf(1, Math.round(words.toFloat() / wordsPerMinute.coerceAtLeast(60)))

/** Counts words the same way everywhere: runs of letters or digits. */
fun countWords(text: String): Int {
    var count = 0
    var inWord = false
    for (c in text) {
        if (c.isLetterOrDigit()) {
            if (!inWord) {
                count++
                inWord = true
            }
        } else if (c != '\'' && c != '’' && c != '-') {
            inWord = false
        }
    }
    return count
}
