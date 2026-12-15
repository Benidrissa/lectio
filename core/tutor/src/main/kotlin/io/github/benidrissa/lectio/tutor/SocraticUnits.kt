package io.github.benidrissa.lectio.tutor

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.CELL_BREAK
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.clips
import io.github.benidrissa.lectio.model.countWords
import io.github.benidrissa.lectio.model.keyTextMark

/**
 * A stretch of a document that the Socratic tutor works in one conversation: a chapter, a section of a long chapter, or several
 * short sections taken together. Blocks are inclusive.
 */
data class SocraticUnit(
    /** Names the unit in what is kept: its first and last block, as `12-48`. */
    val key: String,
    /** The heading that names it; blank for text without a heading, and for several headings taken together (see [from]). */
    val title: String,
    /** The heading the unit sits under, or blank at the top of the document. */
    val parent: String = "",
    /** When several short sections share the unit: the first and the last of their headings. Blank otherwise. */
    val from: String = "",
    val to: String = "",
    /** When a long text without headings was cut by size: this unit is piece [part] of [parts], from 1. Both 0 otherwise. */
    val part: Int = 0,
    val parts: Int = 0,
    val firstBlock: Int,
    val lastBlock: Int,
    val wordCount: Int,
)

/** How a document is cut into the units of the Socratic tutor. */
data class SocraticCut(
    /** Above this, a part is divided: a conversation that covers more than this many words has too many ideas to hold. */
    val maxWords: Int = 6_000,
    /** Short sections that follow each other are taken together until they hold this many words. */
    val smallWords: Int = 1_000,
    /** A unit with fewer words than this is not offered: a title page, a dedication, a bare heading. */
    val minWords: Int = 60,
    /** The size aimed at when a long text without headings is cut by size. */
    val sliceWords: Int = 3_000,
    /**
     * A unit never runs over more pages of the original than this, in a document that has pages (a PDF): those pages may be given
     * to the tutor, each one at the price of a picture, and a book of pictures has few words on many pages.
     */
    val maxPages: Int = 24,
    /** The most pages a piece holds when a text is cut because of its pages. */
    val slicePages: Int = 12,
)

object SocraticUnits {
    /**
     * The units of [content], in the order of the text. The headings of the document divide it: a part that fits is a unit, a part
     * that is too long is divided along its own sub-headings, and short neighbours are taken together. A long text without
     * headings is cut by size, between two blocks. A document with no text gives no unit.
     */
    fun of(content: DocumentContent, cut: SocraticCut = SocraticCut()): List<SocraticUnit> {
        if (content.blocks.isEmpty() || content.sections.isEmpty()) return emptyList()
        val units =
            Cutter(content, cut).split(topPieces(content), parent = "").map { unit ->
                // The words of running text are what the document counts for its sections. A chapter made of tables, code or
                // formulas written out has few of them and still has something to teach: every block but the headings counts then.
                if (unit.wordCount >= cut.minWords) unit else unit.copy(wordCount = maxOf(unit.wordCount, wordsOfEveryBlock(content, unit)))
            }
        val real = units.filter { it.wordCount >= cut.minWords }
        // A document that is nothing but a few words is still worth one conversation rather than none.
        return real.ifEmpty { units.filter { it.wordCount > 0 }.take(1) }
    }

    private fun wordsOfEveryBlock(content: DocumentContent, unit: SocraticUnit): Int {
        val first = unit.firstBlock.coerceIn(0, content.blocks.lastIndex)
        val last = unit.lastBlock.coerceIn(first, content.blocks.lastIndex)
        return content.blocks.subList(first, last + 1).sumOf { if (it.kind == BlockKind.HEADING) 0 else countWords(it.text) }
    }

    /**
     * The pages of the original that [unit] stands on, from 1, as the file counts them: from the first page any of its blocks is
     * on to the last. Null for a document without pages (an EPUB, a web page).
     */
    fun pages(content: DocumentContent, unit: SocraticUnit): IntRange? {
        if (content.blocks.isEmpty()) return null
        val first = unit.firstBlock.coerceIn(0, content.blocks.lastIndex)
        val last = unit.lastBlock.coerceIn(first, content.blocks.lastIndex)
        var low = Int.MAX_VALUE
        var high = 0
        for (i in first..last) {
            val page = content.blocks[i].page ?: continue
            if (page < 1) continue
            if (page < low) low = page
            if (page > high) high = page
        }
        return if (high == 0) null else low..high
    }

    /**
     * True when [unit] holds what its text cannot say: a picture, a formula, a piece of the page shown in place of words. The
     * tutor then needs the pages themselves to teach from it.
     */
    fun needsPages(content: DocumentContent, unit: SocraticUnit): Boolean {
        if (content.blocks.isEmpty()) return false
        val first = unit.firstBlock.coerceIn(0, content.blocks.lastIndex)
        val last = unit.lastBlock.coerceIn(first, content.blocks.lastIndex)
        for (i in first..last) {
            val block = content.blocks[i]
            if (block.kind == BlockKind.IMAGE || block.kind == BlockKind.FORMULA || block.clips.isNotEmpty()) return true
        }
        return false
    }

    /** What tells one text of a unit from another, stable from one phone to another (see [keyTextMark]). */
    fun textMark(text: String): Int = keyTextMark(text)

    private fun topPieces(content: DocumentContent): List<Piece> {
        val pieces = ArrayList<Piece>()
        var index = 0
        while (index < content.sections.size) {
            val end = extent(content, index)
            pieces.add(pieceOf(content, index, end))
            index = end + 1
        }
        return pieces
    }

    /** The index of the last section of the part that section [index] opens: itself and its sub-sections. */
    internal fun extent(content: DocumentContent, index: Int): Int {
        val level = content.sections[index].level
        // An untitled opening section (level 0) stands alone.
        if (level <= 0) return index
        var end = index
        while (end + 1 < content.sections.size && content.sections[end + 1].level > level) end++
        return end
    }

    internal fun pieceOf(content: DocumentContent, first: Int, last: Int): Piece {
        val opening = content.sections[first]
        var words = 0
        for (i in first..last) words += content.sections[i].wordCount
        return Piece(opening.title.trim(), opening.firstBlock, content.sections[last].lastBlock, words, section = first, lastSection = last)
    }
}

/** A stretch of the document on its way to becoming a unit. [section] is null for text that no heading of its own opens. */
internal class Piece(val title: String, val firstBlock: Int, val lastBlock: Int, val words: Int, val section: Int?, val lastSection: Int?)

private class Cutter(private val content: DocumentContent, private val cut: SocraticCut) {
    fun split(pieces: List<Piece>, parent: String): List<SocraticUnit> {
        val units = ArrayList<SocraticUnit>()
        val held = ArrayList<Piece>()
        var heldWords = 0

        fun flush() {
            if (held.isEmpty()) return
            val first = held.first()
            val last = held.last()
            units.add(
                if (held.size == 1) {
                    unit(first.firstBlock, first.lastBlock, heldWords, title = first.title, parent = parent.takeIf { it != first.title }.orEmpty())
                } else {
                    unit(first.firstBlock, last.lastBlock, heldWords, title = "", parent = parent, from = first.title, to = last.title)
                },
            )
            held.clear()
            heldWords = 0
        }

        for (piece in pieces) {
            if (piece.words > cut.maxWords || span(piece.firstBlock, piece.lastBlock) > cut.maxPages) {
                flush()
                val inside = piece.section?.let { children(it, piece.lastSection ?: it) }.orEmpty()
                // A part with sub-headings is divided along them; a text that has none is cut by size.
                units.addAll(if (inside.size > 1) split(inside, piece.title.ifBlank { parent }) else slices(piece, parent))
            } else {
                val tooManyPages = held.isNotEmpty() && span(held.first().firstBlock, piece.lastBlock) > cut.maxPages
                if (held.isNotEmpty() && (heldWords >= cut.smallWords || heldWords + piece.words > cut.maxWords || tooManyPages)) flush()
                held.add(piece)
                heldWords += piece.words
            }
        }
        flush()
        return units
    }

    /**
     * What section [first] holds, in order: its own text before its first sub-heading, then each of its sub-parts. A heading with
     * next to nothing under it before its first sub-heading is not a piece of its own: it goes with that first sub-part.
     */
    private fun children(first: Int, last: Int): List<Piece> {
        val opening = content.sections[first]
        val pieces = ArrayList<Piece>()
        var carriedFrom: Int? = null
        var carriedWords = 0
        if (last > first) {
            if (opening.wordCount >= cut.minWords) {
                // The section's own text ends where its first sub-section starts.
                pieces.add(Piece(opening.title.trim(), opening.firstBlock, opening.lastBlock, opening.wordCount, section = null, lastSection = null))
            } else {
                carriedFrom = opening.firstBlock
                carriedWords = opening.wordCount
            }
        }
        var index = first + 1
        while (index <= last) {
            val end = minOf(SocraticUnits.extent(content, index), last)
            val piece = SocraticUnits.pieceOf(content, index, end)
            val from = carriedFrom
            pieces.add(if (from == null) piece else Piece(piece.title, from, piece.lastBlock, piece.words + carriedWords, piece.section, piece.lastSection))
            carriedFrom = null
            index = end + 1
        }
        return pieces
    }

    /** How many pages of the original the blocks [first] to [last] run over; 0 in a document without pages. */
    private fun span(first: Int, last: Int): Int {
        val from = first.coerceIn(0, content.blocks.lastIndex)
        val to = last.coerceIn(from, content.blocks.lastIndex)
        var low = Int.MAX_VALUE
        var high = 0
        for (i in from..to) {
            val page = content.blocks[i].page ?: continue
            if (page < 1) continue
            if (page < low) low = page
            if (page > high) high = page
        }
        return if (high == 0) 0 else high - low + 1
    }

    /**
     * [piece] cut by size, between two blocks, into pieces of about [SocraticCut.sliceWords] words. The words decide first, as
     * they do in a document without pages, so that a text is cut the same way whether or not its file has pages. Only a piece
     * the words left on too many pages is cut again, where a page ends, into pieces of [SocraticCut.slicePages] pages at most.
     */
    private fun slices(piece: Piece, parent: String): List<SocraticUnit> {
        val blocks = content.blocks.subList(piece.firstBlock.coerceIn(0, content.blocks.lastIndex), piece.lastBlock.coerceIn(0, content.blocks.lastIndex) + 1)
        val counts = blocks.map { countWords(it.text) }
        val total = counts.sum()
        val wanted = maxOf(1, Math.round(total.toFloat() / cut.sliceWords))
        val target = total / wanted
        // Each stretch: where it starts and ends among [blocks], and its words.
        val stretches = ArrayList<Triple<Int, Int, Int>>()
        var start = 0
        var words = 0
        for (i in blocks.indices) {
            words += counts[i]
            val more = stretches.size < wanted - 1
            // Never cut right after a heading: it goes with the text it announces.
            if (more && words >= target && blocks[i].kind != BlockKind.HEADING && i < blocks.lastIndex) {
                stretches.add(Triple(start, i, words))
                start = i + 1
                words = 0
            }
        }
        if (start <= blocks.lastIndex) stretches.add(Triple(start, blocks.lastIndex, words))
        val ranges =
            stretches.flatMap { (from, to, count) ->
                val pages = span(blocks[from].index, blocks[to].index)
                if (pages > cut.maxPages) byPages(blocks.subList(from, to + 1), counts.subList(from, to + 1), pages) else listOf(Triple(blocks[from].index, blocks[to].index, count))
            }
        return named(piece, parent, ranges)
    }

    /**
     * [blocks], which run over [pages] pages, as stretches of the same number of pages each, [SocraticCut.slicePages] at most.
     * A stretch ends with the last block of a page; one that would hold too many words all the same ends earlier.
     */
    private fun byPages(blocks: List<Block>, counts: List<Int>, pages: Int): List<Triple<Int, Int, Int>> {
        val wanted = (pages + cut.slicePages - 1) / cut.slicePages
        val each = (pages + wanted - 1) / wanted
        val ranges = ArrayList<Triple<Int, Int, Int>>()
        var start = 0
        var words = 0
        // The page the stretch being filled starts on; unknown until one of its blocks says where it stands.
        var opened: Int? = null
        for (i in blocks.indices) {
            words += counts[i]
            // A page that cannot be (none, or below 1) says nothing of where the block stands.
            if (opened == null) opened = blocks[i].page?.takeIf { it >= 1 }
            if (i == blocks.lastIndex || blocks[i].kind == BlockKind.HEADING) continue
            val next = blocks[i + 1].page?.takeIf { it >= 1 }
            val from = opened
            val pageFull = from != null && next != null && next - from >= each
            if (pageFull || words >= cut.maxWords) {
                ranges.add(Triple(blocks[start].index, blocks[i].index, words))
                start = i + 1
                words = 0
                opened = null
            }
        }
        if (start <= blocks.lastIndex) ranges.add(Triple(blocks[start].index, blocks.last().index, words))
        return ranges
    }

    private fun named(piece: Piece, parent: String, ranges: List<Triple<Int, Int, Int>>): List<SocraticUnit> {
        val parentShown = parent.takeIf { it != piece.title }.orEmpty()
        if (ranges.size == 1) return listOf(unit(ranges[0].first, ranges[0].second, ranges[0].third, title = piece.title, parent = parentShown))
        return ranges.mapIndexed { i, (from, to, count) -> unit(from, to, count, title = piece.title, parent = parentShown, part = i + 1, parts = ranges.size) }
    }

    private fun unit(first: Int, last: Int, words: Int, title: String, parent: String, from: String = "", to: String = "", part: Int = 0, parts: Int = 0) =
        SocraticUnit(key = "$first-$last", title = title, parent = parent, from = from, to = to, part = part, parts = parts, firstBlock = first, lastBlock = last, wordCount = words)
}

/** The text of a stretch of a document as Markdown: what the Socratic tutor is given to teach from. */
object SocraticMarkdown {
    /**
     * Blocks [first] to [last] of [content] (inclusive, brought back inside the document). Headings, lists, quotations, code and
     * tables keep their shape; a picture is its caption or a bare mark; pieces of the page that the text cannot say stay as the
     * sign of an omission the blocks already hold.
     */
    fun of(content: DocumentContent, first: Int, last: Int): String {
        if (content.blocks.isEmpty()) return ""
        val from = minOf(first, last).coerceIn(0, content.blocks.lastIndex)
        val to = maxOf(first, last).coerceIn(0, content.blocks.lastIndex)
        val out = StringBuilder()
        var previous: Block? = null
        for (block in content.blocks.subList(from, to + 1)) {
            val text = render(block) ?: continue
            if (out.isNotEmpty()) {
                // The items of one list follow each other; everything else is parted by a blank line.
                out.append(if (previous?.kind == BlockKind.LIST_ITEM && block.kind == BlockKind.LIST_ITEM) "\n" else "\n\n")
            }
            out.append(text)
            previous = block
        }
        return out.toString()
    }

    private fun render(block: Block): String? {
        val text = block.text.trim()
        return when (block.kind) {
            BlockKind.HEADING -> if (text.isEmpty()) null else "#".repeat(block.level.coerceIn(1, 6)) + " " + oneLine(text)
            BlockKind.LIST_ITEM -> if (text.isEmpty()) null else "  ".repeat(block.level.coerceIn(0, 6)) + "- " + oneLine(text)
            BlockKind.QUOTE -> if (text.isEmpty()) null else text.lines().joinToString("\n") { "> $it" }
            BlockKind.CAPTION -> if (text.isEmpty()) null else "*${oneLine(text)}*"
            BlockKind.IMAGE -> if (text.isEmpty()) "[Figure]" else "[Figure : ${oneLine(text)}]"
            BlockKind.CODE -> if (text.isEmpty()) null else "```\n${block.text.trimEnd()}\n```"
            BlockKind.TABLE -> table(block)
            BlockKind.FOOTNOTE -> if (text.isEmpty()) null else "Note : ${oneLine(text)}"
            BlockKind.PARAGRAPH, BlockKind.FORMULA, BlockKind.REFERENCE -> text.ifEmpty { null }
        }
    }

    private fun table(block: Block): String? {
        val rows = block.text.split('\n').filter { it.isNotBlank() }.map { row -> row.split('\t').map { cell(it) } }
        if (rows.isEmpty()) return null
        val width = rows.maxOf { it.size }
        // How many rows name the columns: -1 for none, 0 when the file does not say (the first row is then taken for the names).
        val head = if (block.level < 0) 0 else maxOf(1, block.level).coerceAtMost(rows.size)
        val out = StringBuilder()
        rows.forEachIndexed { index, row ->
            if (index > 0) out.append('\n')
            out.append("| ").append((row + List(width - row.size) { "" }).joinToString(" | ")).append(" |")
            if (head > 0 && index == head - 1) out.append('\n').append("|").append(" --- |".repeat(width))
        }
        return out.toString()
    }

    private fun cell(text: String): String = text.replace(CELL_BREAK, ' ').replace("|", "\\|").trim()

    private fun oneLine(text: String): String = text.replace(Whitespace, " ")

    private val Whitespace = Regex("\\s+")
}
