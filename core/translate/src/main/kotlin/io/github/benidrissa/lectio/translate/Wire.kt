package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.CELL_BREAK
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.TranslationDirection

/**
 * A stretch of one block, as one request carries it. Sentence numbers are those of the whole block, counted from 0. [covers] is the
 * number of source sentences the stretch stands for: more than [sentences] when several sentences were joined into one segment (the
 * last resort, when the model fails to keep them apart).
 */
internal class ReqBlock(
    /** Number of the block in the request, from 1. */
    val local: Int,
    /** Index of the block in the document. */
    val docBlock: Int,
    val kind: BlockKind,
    val level: Int,
    val firstSentence: Int,
    val sentences: List<String>,
    val covers: Int = sentences.size,
    /**
     * What stands right after this block in the document and is not translated (code, a formula, a picture, a reference, a text
     * kept as it is), one short description per block, for example "formula, shown as it is". The excerpt names it where it stands, so
     * that "the following formula:" is not left dangling. Only the last piece of a block carries it.
     */
    val after: List<String> = emptyList(),
) {
    val lastSentence: Int get() = firstSentence + covers - 1

    fun withLocal(n: Int) = ReqBlock(n, docBlock, kind, level, firstSentence, sentences, covers, after)
}

/** What a request says about the document, around the text to translate. Nothing here is about the person: no author, no file name. */
internal data class ContextInfo(
    val title: String,
    val docType: DocType,
    val sectionPath: String,
    val terminology: List<Pair<String, String>>,
    val preceding: List<Preceding>,
    val following: String?,
)

/** A block that comes just before the excerpt, with its translation when it has one. */
internal class Preceding(val source: String, val translation: String?)

/**
 * The text format between the module and the cloud model, in both directions. Markers are `⟦block.sentence⟧` (1-based) at the start of
 * a line. They are not characters of running text, so quotes, apostrophes, angle brackets and brackets in the document cannot confuse
 * them; any `⟦` or `⟧` that the document does contain is replaced by `[` or `]` before it is sent.
 */
internal object Wire {
    const val OPEN = '⟦'
    const val CLOSE = '⟧'

    private val lineStartBrackets = Regex("""(?m)^([ \t]*)\[\[""")

    /**
     * What the document says, made safe to send: no `⟦` or `⟧`, and no line that starts with `[[` (the reply parser reads that as a
     * marker too, and a line of a table or of a multi-line sentence could otherwise be taken for one).
     */
    fun clean(text: String): String = text.replace(OPEN, '[').replace(CLOSE, ']').replace(lineStartBrackets, "$1[ [")

    /** What a block is, for the line before it; null for an ordinary paragraph, which needs no line (the markers already delimit it). */
    private fun kindLabel(block: ReqBlock): String? =
        when (block.kind) {
            BlockKind.HEADING -> "heading, level ${block.level.coerceIn(1, 6)}"
            BlockKind.LIST_ITEM -> "list item"
            BlockKind.QUOTE -> "quote"
            BlockKind.CAPTION -> "caption"
            BlockKind.FOOTNOTE -> "footnote"
            BlockKind.TABLE -> "table, keep tabs and line breaks, and keep $CELL_MARK where it stands inside a cell"
            BlockKind.IMAGE -> "figure description"
            else -> null
        }

    private fun docKind(type: DocType): String =
        when (type) {
            DocType.SCIENTIFIC_ARTICLE -> "scientific article"
            DocType.TEXTBOOK -> "textbook"
            DocType.REPORT -> "report"
            DocType.ESSAY -> "essay"
            DocType.NARRATIVE -> "narrative (a story, fiction or not)"
            DocType.UNKNOWN -> "document"
        }

    /**
     * The user message of a cloud request. [id] is random for each request. [askTerms] asks the model for terminology lines, [careful]
     * says that this excerpt was translated before and the reader did not like it.
     */
    fun render(direction: TranslationDirection, context: ContextInfo, blocks: List<ReqBlock>, id: String, askTerms: Boolean = false, careful: Boolean = false): String =
        buildString {
            fun open(tag: String) = append('<').append(tag).append(" id=\"").append(id).append("\">\n")

            fun close(tag: String) = append("</").append(tag).append(" id=\"").append(id).append("\">\n")
            open("document_info")
            if (context.title.isNotBlank()) append("Title: ").append(clean(oneLine(context.title))).append('\n')
            append("Kind: ").append(docKind(context.docType)).append('\n')
            if (context.sectionPath.isNotBlank()) append("Section: ").append(clean(oneLine(context.sectionPath))).append('\n')
            close("document_info")
            if (context.terminology.isNotEmpty()) {
                append('\n')
                open("terminology")
                for ((from, to) in context.terminology) append(clean(oneLine(from))).append(" = ").append(clean(oneLine(to))).append('\n')
                close("terminology")
            }
            if (context.preceding.isNotEmpty()) {
                append('\n')
                open("preceding_text")
                for (prev in context.preceding) {
                    append(clean(oneLine(prev.source))).append('\n')
                    if (prev.translation != null) append("=> ").append(clean(oneLine(prev.translation))).append('\n')
                }
                close("preceding_text")
            }
            append('\n')
            open("source_text")
            for (block in blocks) {
                val label = kindLabel(block)
                if (label != null) append(OPEN).append("block ").append(block.local).append(": ").append(label).append(CLOSE).append('\n')
                block.sentences.forEachIndexed { i, sentence ->
                    append(OPEN).append(block.local).append('.').append(block.firstSentence + i + 1).append(CLOSE).append(' ')
                    append(if (block.kind == BlockKind.TABLE) tableOut(sentence) else clean(sentence.trim())).append('\n')
                }
                for (note in block.after) append(OPEN).append("block: ").append(note).append(CLOSE).append('\n')
            }
            close("source_text")
            if (!context.following.isNullOrBlank()) {
                append('\n')
                open("following_text")
                append(clean(oneLine(context.following))).append('\n')
                close("following_text")
            }
            append('\n').append(PromptBook.closing(direction, askTerms, careful))
        }

    private val lineBreaks = Regex("""\s*\n\s*""")

    /** The mark that stands for a line break inside a cell of a table: a model may fold or drop the raw separator, but it keeps a visible sign. */
    const val CELL_MARK = '\u23CE'

    /** A table as it is sent: the line breaks inside a cell are the mark, and the tabs (an empty first cell starts the text) are kept. */
    private fun tableOut(text: String): String = clean(text.trimEnd().trimStart('\n', '\r')).replace(CELL_BREAK, CELL_MARK)

    private fun oneLine(text: String): String = text.replace(lineBreaks, " ").trim()

    // ---- reading the answer -----------------------------------------------------------------------------------------------

    /** One line of the answer that starts with a marker, with the lines that follow it up to the next marker. */
    internal class Piece(val local: Int, val from: Int, val to: Int, val lines: List<String>)

    internal class Parsed(val pieces: List<Piece>, val terms: List<Pair<String, String>>, val stray: Int)

    private val marker = Regex("""^\s*(?:\*\*|`)?(?:⟦|\[\[)\s*(\d{1,3})\s*[.:]\s*(\d{1,4})(?:\s*[-–—]\s*(\d{1,4}))?\s*(?:⟧|]])(?:\*\*|`)?[ \t]?(.*)$""")
    private val termMarker = Regex("""^\s*(?:⟦|\[\[)\s*g\s*(?:⟧|]])\s*(.+?)\s*=\s*(.+?)\s*$""")
    private val blockEcho = Regex("""^\s*(?:⟦|\[\[)\s*block\b.*$""", RegexOption.IGNORE_CASE)
    private val fence = Regex("""^\s*```.*$""")

    /** A numbered marker in the middle of a line: the model put two segments on one line. */
    private val inlineMarker = Regex("""(?<=\S)[ \t]+(?=⟦\s*\d{1,3}\s*[.:]\s*\d{1,4}(?:\s*[-–—]\s*\d{1,4})?\s*⟧)""")

    private val cellMark = Regex("[ ]*[$CELL_MARK$CELL_BREAK][ ]*")

    /** What is left of a marker inside a piece of text: never shown. */
    private val strayMarker = Regex("""⟦[^⟧\n]{0,24}⟧""")

    /**
     * Never throws. Lines before the first marker (a greeting, a "Here is the translation:") are dropped and counted as stray; so are
     * echoed `⟦block …⟧` lines and code fences. Sentence numbers in the answer are 1-based; the pieces are 0-based.
     */
    fun parse(reply: String): Parsed {
        val pieces = ArrayList<Piece>()
        val terms = ArrayList<Pair<String, String>>()
        var stray = 0
        var local = 0
        var from = 0
        var to = 0
        var lines = ArrayList<String>()
        var open = false

        fun flush() {
            if (open) pieces.add(Piece(local, from, to, lines))
            open = false
            lines = ArrayList()
        }
        for (raw in reply.lines().flatMap { it.split(inlineMarker) }) {
            if (fence.matches(raw)) {
                stray++
                continue
            }
            val term = termMarker.matchEntire(raw)
            if (term != null) {
                flush()
                val from = term.groupValues[1].trim()
                val to = term.groupValues[2].trim()
                // A line whose two sides are the same says nothing (a name, a word that is the same in both languages).
                if (!from.equals(to, ignoreCase = true)) terms.add(from to to)
                continue
            }
            if (blockEcho.matches(raw)) {
                flush()
                stray++
                continue
            }
            val m = marker.matchEntire(raw)
            if (m != null) {
                flush()
                local = m.groupValues[1].toInt()
                from = m.groupValues[2].toInt() - 1
                to = (m.groupValues[3].takeIf { it.isNotEmpty() }?.toInt() ?: m.groupValues[2].toInt()) - 1
                if (to < from) to = from
                lines.add(m.groupValues[4])
                open = true
                continue
            }
            if (open) lines.add(raw) else if (raw.isNotBlank()) stray++
        }
        flush()
        return Parsed(pieces, terms, stray)
    }

    /** What the answer says about one block of the request. */
    internal class BlockAnswer(val block: ReqBlock, val units: List<AnswerUnit>, val missing: List<Int>)

    /** The translation of source sentences [from]..[to] of a block (0-based, inclusive). */
    internal class AnswerUnit(val from: Int, val to: Int, val text: String)

    /**
     * Matches the pieces of the answer to the blocks of the request. A sentence covered twice keeps its first piece; a piece for a block
     * or a sentence that was not asked for is ignored; an empty piece is read as fused into its neighbour (the previous unit when it
     * ends just before, else the next one); text after a blank line in a piece that is not a table is dropped as a stray remark. When
     * [truncated], the last piece is dropped too, because the answer may have been cut in the middle of it.
     */
    fun resolve(blocks: List<ReqBlock>, parsed: Parsed, truncated: Boolean): List<BlockAnswer> {
        val pieces = if (truncated && parsed.pieces.isNotEmpty()) parsed.pieces.dropLast(1) else parsed.pieces
        return blocks.map { block ->
            val numbered = block.firstSentence + block.sentences.size - 1
            val taken = BooleanArray(block.covers)
            val units = ArrayList<AnswerUnit>()
            var pendingFrom = -1 // an empty piece waiting for the unit that follows it
            var pendingTo = -1
            val own = pieces.filter { it.local == block.local }
            for (piece in own) {
                val from = piece.from
                val to = piece.to
                if (from < block.firstSentence || to > numbered) continue
                if ((from..to).any { taken[it - block.firstSentence] }) continue
                for (s in from..to) taken[s - block.firstSentence] = true
                var text = textOf(piece, block.kind)
                // A model that reads the first cell of a table as nothing may drop the tab that says it is empty: the corner stays a cell.
                if (block.kind == BlockKind.TABLE && text.isNotBlank() && block.sentences.firstOrNull()?.startsWith('\t') == true && !text.startsWith('\t')) {
                    text = "\t$text"
                }
                if (text.isBlank()) {
                    val last = units.lastOrNull()
                    when {
                        last != null && last.to == from - 1 -> units[units.lastIndex] = AnswerUnit(last.from, to, last.text)
                        pendingFrom >= 0 && pendingTo == from - 1 -> pendingTo = to
                        else -> {
                            pendingFrom = from
                            pendingTo = to
                        }
                    }
                } else {
                    val start = if (pendingFrom >= 0 && pendingTo == from - 1) pendingFrom else from
                    pendingFrom = -1
                    pendingTo = -1
                    // A joined segment carries every sentence it stands for.
                    units.add(AnswerUnit(start, if (block.covers > block.sentences.size) block.lastSentence else to, text))
                }
            }
            val sorted = units.sortedBy { it.from }
            val covered = BooleanArray(block.covers)
            for (unit in sorted) for (s in unit.from..unit.to) covered[s - block.firstSentence] = true
            BlockAnswer(block, sorted, covered.indices.filter { !covered[it] }.map { it + block.firstSentence })
        }
    }

    private fun textOf(piece: Piece, kind: BlockKind): String {
        if (kind == BlockKind.TABLE) {
            // The tabs of a row that ends (or starts) in an empty cell are cells: only spaces and the carriage return are cut from a line.
            // The text as a whole is trimmed as the source's is (ContentBuilder), so that both have the same tabs.
            // A model that spaces the mark out ("a ⏎ b") or writes the raw separator still gives the cell its line break.
            // The end is trimmed whole, tabs too, as the source's is; the start keeps its tabs (an empty first cell).
            return piece.lines.joinToString("\n") { it.replace(strayMarker, "").trimEnd(' ', '\r') }
                .replace(cellMark, CELL_BREAK.toString())
                .trimStart(' ', '\n', '\r')
                .trimEnd()
        }
        val lines = piece.lines.map { it.replace(strayMarker, "").trimEnd() }
        // The first paragraph of the piece is the translation; what follows a blank line is a remark. A model that puts the text on the
        // line after the marker is still understood.
        val first = ArrayList<String>()
        for (line in lines.dropWhile { it.isBlank() }) {
            if (line.isBlank()) break
            first.add(line.trim())
        }
        return first.joinToString(" ").trim()
    }
}
