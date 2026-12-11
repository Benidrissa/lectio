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
enum class SpanKind { BOLD, ITALIC, SUPERSCRIPT, SUBSCRIPT, LINK, CODE, CLIP }

/**
 * Inline formatting over `[start, end)` of a block's text. [href] is set for [SpanKind.LINK]. A [SpanKind.CLIP] span covers one
 * [CLIP_MARK] of the text and carries in [clip] the piece of the original page that the reader shows in its place.
 */
@Serializable
data class TextSpan(val start: Int, val end: Int, val kind: SpanKind, val href: String? = null, val clip: PageClip? = null)

/**
 * A rectangle of a page of the original PDF, shown as it is printed where the text of the file cannot say it: a formula that the
 * book draws as shapes, not as characters, or a figure (a photograph, a plot, a diagram with its labels). In points, origin at the
 * top left of the page.
 */
@Serializable
data class PageClip(
    /** The page, 1 based. */
    val page: Int,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    /** The size of the text around it on the page, in points: the reader scales the clip so that this becomes the size of its own text. */
    val textSize: Float,
    /** How far it reaches under the baseline of the line it stands in, in points. 0 for a clip that has a line to itself. */
    val descent: Float = 0f,
)

/**
 * What a block's text holds where a [PageClip] is shown: the sign of an omission, which reads as one wherever the text is used
 * without its pictures (a question, a card, a translation). The sentence splitter never ends a sentence on it.
 */
const val CLIP_MARK: String = "[…]"

/** Stands for a clip while a file is being read, before the text is final: the Unicode "object replacement character". Never stored. */
const val CLIP_CHAR: Char = '\uFFFC'

/**
 * Between two lines of one cell of a table ([BlockKind.TABLE]): the Unicode "line separator". The rows of a table are parted by
 * line feeds and its cells by tabs, so a break inside a cell needs a character of its own.
 */
const val CELL_BREAK: Char = '\u2028'

/** The clips of a block, in the order of its text. */
val Block.clips: List<TextSpan>
    get() = if (spans.isEmpty()) emptyList() else spans.filter { it.kind == SpanKind.CLIP && it.clip != null && it.start >= 0 && it.end <= text.length && it.start < it.end }

/** True for a formula that is one piece of the original page and nothing else, save its number: it is shown alone, centred. */
val Block.isClipFormula: Boolean
    get() = kind == BlockKind.FORMULA && spans.count { it.kind == SpanKind.CLIP } == 1 && spans.any { it.kind == SpanKind.CLIP && it.start == 0 && it.clip != null }

/**
 * One unit of the document in reading order: a heading, a paragraph, a caption, an image...
 *
 * Everything the reading techniques do is addressed by block [index] and sentence number, whatever the file format was.
 */
@Serializable
data class Block(
    val index: Int,
    val kind: BlockKind,
    /**
     * Plain text. Empty for an image without alternative text. For a table, rows are lines and cells are separated by tabs; a
     * cell printed on several lines holds [CELL_BREAK] between them.
     */
    val text: String,
    /** Offsets in [text] where each sentence starts, in order. The first is 0 whenever [text] is not blank. */
    val sentenceStarts: List<Int> = emptyList(),
    /**
     * Heading level 1..6 for a heading, nesting depth (0 based) for a list item, 0 otherwise. For a table: how many rows at its
     * top name its columns; -1 when it has none; 0 when the file does not say (the first row is then taken for the names).
     */
    val level: Int = 0,
    /** Index into [DocumentContent.sections]. */
    val section: Int = 0,
    /** For [BlockKind.IMAGE]: the image file, relative to the document's directory. Null for a figure taken from a page ([clip]). */
    val image: String? = null,
    /** The source page, 1 based, when the format has pages (PDF). */
    val page: Int? = null,
    val spans: List<TextSpan> = emptyList(),
    /**
     * For [BlockKind.IMAGE] in a PDF: the piece of the original page that is the figure, labels included. The reader draws it from
     * the stored file, in its own colours. [PageClip.textSize] is the size of the text of that page, so that a small figure is not
     * blown up to the width of the screen.
     */
    val clip: PageClip? = null,
)

/** True for a picture that is a piece of a page of the original PDF and not a file of its own. */
val Block.isPageFigure: Boolean
    get() = kind == BlockKind.IMAGE && image.isNullOrBlank() && clip != null

val Block.sentenceCount: Int get() = sentenceStarts.size

/** The character range of sentence [i] in [Block.text], end exclusive. */
fun Block.sentenceBounds(i: Int): Pair<Int, Int> {
    val start = sentenceStarts[i]
    val end = if (i + 1 < sentenceStarts.size) sentenceStarts[i + 1] else text.length
    return start to end
}

fun Block.sentence(i: Int): String {
    val (start, end) = sentenceBounds(i)
    // (The text of a table may open with a tab, its first cell being empty: that tab is a cell, not a blank to take off.)
    return if (kind == BlockKind.TABLE) text.substring(start, end).trimEnd() else text.substring(start, end).trim()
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

/**
 * A part of a document that can be worked on by itself: a chapter of a book, a section of a course. It is one heading together
 * with everything under it, up to the next heading of the same or a higher level. Blocks are inclusive.
 */
data class DocumentPart(
    /** The section that opens the part. */
    val section: Int,
    val title: String,
    val level: Int,
    val firstBlock: Int,
    val lastBlock: Int,
    /** Words of running text in the part, sub-sections included. */
    val wordCount: Int,
)

/** The part opened by section [sectionIndex]: that section and its sub-sections. */
fun DocumentContent.partOf(sectionIndex: Int): DocumentPart {
    val start = sections[sectionIndex.coerceIn(0, sections.lastIndex)]
    var end = start.index
    var words = start.wordCount
    // An untitled opening section (level 0) stands alone.
    if (start.level > 0) {
        var next = start.index + 1
        while (next < sections.size && sections[next].level > start.level) {
            end = next
            words += sections[next].wordCount
            next++
        }
    }
    return DocumentPart(start.index, start.title, start.level, start.firstBlock, sections[end].lastBlock, words)
}

/** The index of the section holding [block]. */
fun DocumentContent.sectionOfBlock(block: Int): Int {
    if (blocks.isEmpty()) return 0
    return blocks[block.coerceIn(0, blocks.lastIndex)].section.coerceIn(0, sections.lastIndex)
}

/** A part with fewer words than this is not worth a sitting: a title page, a dedication, a bare heading. */
private const val MIN_PART_WORDS = 250

/**
 * The part to propose for one sitting when the whole document is too long: the first part with real text at or after [block]
 * (title pages and other parts of a few words are skipped), narrowed to its first sub-part when it holds more than [maxWords]
 * words, or widened to the largest enclosing part that still fits. Null when the document has no headings to divide it, or
 * when it is short enough to be taken whole.
 */
fun DocumentContent.suggestedPart(block: Int, maxWords: Int): DocumentPart? {
    val total = sections.sumOf { it.wordCount }
    if (total <= maxWords || sections.size < 2) return null
    val minWords = minOf(MIN_PART_WORDS, maxWords)

    // The first section at or after the reading position that opens a part with real text; failing that, the last one before.
    val start = sectionOfBlock(block)
    var anchor = start
    while (anchor < sections.size && partOf(anchor).wordCount < minWords) anchor++
    if (anchor >= sections.size) {
        anchor = start
        while (anchor >= 0 && partOf(anchor).wordCount < minWords) anchor--
        if (anchor < 0) return null
    }

    var index = anchor
    var chosen = partOf(index)
    // Too long for one sitting: go down to its first sub-part with real text, as far as needed.
    while (chosen.wordCount > maxWords) {
        val level = sections[index].level
        if (level <= 0) break
        var child = index + 1
        var found = -1
        while (child < sections.size && sections[child].level > level) {
            if (partOf(child).wordCount >= minWords) {
                found = child
                break
            }
            child++
        }
        if (found < 0) break
        index = found
        chosen = partOf(found)
    }
    // Short enough: widen to the largest enclosing part that still fits.
    if (chosen.wordCount <= maxWords) {
        var up = index
        while (true) {
            val level = sections[up].level
            if (level <= 1) break
            var parent = up - 1
            while (parent >= 0 && sections[parent].level >= level) parent--
            if (parent < 0) break
            val wider = partOf(parent)
            if (wider.wordCount > maxWords) break
            up = parent
            chosen = wider
        }
    }
    return if (chosen.firstBlock == 0 && chosen.lastBlock == blocks.lastIndex) null else chosen
}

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
    /** True when the person chose this cover, false when it is the one the import made. */
    val coverChosen: Boolean = false,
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
