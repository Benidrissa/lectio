package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.TimeBudget
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/*
 * The pure parts of the reader: nothing here touches Android views, storage or coroutines, so each rule is tested on its own.
 */

/** What the coverage bar draws: one segment per section, as wide as the section is long, filled by the share of blocks seen. */
internal data class Coverage(
    /** Blocks in each section, which gives the segment widths. */
    val weights: List<Float>,
    /** 0..1 for each section. */
    val fills: List<Float>,
    /** 0..1 for the whole document. */
    val overall: Float,
    val seenBlocks: Int,
    val totalBlocks: Int,
) {
    companion object {
        val EMPTY = Coverage(emptyList(), emptyList(), 0f, 0, 0)
    }
}

/**
 * Keeps the count of blocks seen in each section up to date without rescanning the document. A session on a part of the document
 * counts only the blocks of that part ([first]..[last]): the bar then shows the sections of the part and nothing else.
 */
internal class CoverageTracker(
    content: DocumentContent,
    initiallySeen: Collection<Int>,
    first: Int = 0,
    last: Int = content.blocks.lastIndex,
) {
    private val total = content.blocks.size
    private val from = first.coerceAtLeast(0)
    private val to = last.coerceAtMost(total - 1)
    private val sectionCount = maxOf(1, content.sections.size)
    private val sectionOfBlock = IntArray(total)
    private val sizes = IntArray(sectionCount)
    private val seenInSection = IntArray(sectionCount)
    private val seen = BooleanArray(total)
    private var seenTotal = 0
    private var counted = 0

    init {
        for (i in 0 until total) sectionOfBlock[i] = content.blocks[i].section.coerceIn(0, sectionCount - 1)
        for (i in from..to) {
            sizes[sectionOfBlock[i]]++
            counted++
        }
        mark(initiallySeen)
    }

    /** Records blocks as seen. Returns true when at least one of them was new. Blocks outside the counted range are ignored. */
    fun mark(blocks: Collection<Int>): Boolean {
        var changed = false
        for (block in blocks) {
            if (block < from || block > to || seen[block]) continue
            seen[block] = true
            seenTotal++
            seenInSection[sectionOfBlock[block]]++
            changed = true
        }
        return changed
    }

    fun isSeen(block: Int): Boolean = block in 0 until total && seen[block]

    fun snapshot(): Coverage =
        Coverage(
            weights = sizes.map { it.toFloat() },
            fills = sizes.mapIndexed { i, size -> if (size == 0) 0f else seenInSection[i].toFloat() / size },
            overall = if (counted == 0) 0f else seenTotal.toFloat() / counted,
            seenBlocks = seenTotal,
            totalBlocks = counted,
        )
}

internal enum class Pace { ON_TIME, LATE }

private const val PACE_MIN_GRACE_SECONDS = 15

/**
 * Compares the time spent with the time the budget gave to everything before [section]. Half a section of slack is allowed, so that
 * a slow start on one part is not called "late" until it really eats into the next ones.
 */
internal fun paceOf(budget: TimeBudget, section: Int, elapsedSeconds: Int): Pace {
    val before = budget.secondsBefore(section)
    val own = budget.secondsBySection.getOrElse(section) { 0 }
    val grace = maxOf(PACE_MIN_GRACE_SECONDS, own / 2)
    return if (elapsedSeconds > before + grace) Pace.LATE else Pace.ON_TIME
}

internal fun remainingSeconds(budget: TimeBudget, elapsedSeconds: Int): Int = (budget.totalSeconds - elapsedSeconds).coerceAtLeast(0)

/** One place of the document that matches a search: `[start, end)` of the block's text. */
internal data class SearchMatch(val block: Int, val start: Int, val end: Int)

internal class SearchResult(val matches: List<SearchMatch>, val truncated: Boolean)

/**
 * Search that ignores case and accents ("ete" finds "Été") and treats no-break spaces and curly apostrophes as the plain ones that a
 * keyboard types. Folding keeps the text length, so offsets found in the folded text are offsets of the original.
 */
internal object DocumentSearch {
    const val MIN_QUERY_LENGTH = 2
    const val MAX_MATCHES = 5000

    private val foldCache = ConcurrentHashMap<Char, Char>()

    private fun foldChar(c: Char): Char {
        if (c.code < 0x80) return c.lowercaseChar()
        return foldCache.getOrPut(c) {
            when (c) {
                ' ', ' ', ' ' -> ' '
                '’', '‘' -> '\''
                '«', '»', '“', '”' -> '"'
                '–', '—' -> '-'
                else -> {
                    val decomposed = Normalizer.normalize(c.toString(), Normalizer.Form.NFD)
                    decomposed[0].lowercaseChar()
                }
            }
        }
    }

    fun fold(text: String): String {
        val out = CharArray(text.length)
        for (i in text.indices) out[i] = foldChar(text[i])
        return String(out)
    }

    /** All matches in reading order. Stops at [MAX_MATCHES] and says so. A query shorter than [MIN_QUERY_LENGTH] finds nothing. */
    fun find(content: DocumentContent, query: String, isCancelled: () -> Boolean = { false }): SearchResult {
        val needle = fold(query.trim())
        if (needle.length < MIN_QUERY_LENGTH) return SearchResult(emptyList(), false)
        val matches = ArrayList<SearchMatch>()
        for (block in content.blocks) {
            if (isCancelled()) break
            if (block.text.length < needle.length || block.kind == BlockKind.IMAGE) continue
            val haystack = fold(block.text)
            var from = 0
            while (true) {
                val at = haystack.indexOf(needle, from)
                if (at < 0) break
                matches.add(SearchMatch(block.index, at, at + needle.length))
                if (matches.size >= MAX_MATCHES) return SearchResult(matches, true)
                from = at + needle.length
            }
        }
        return SearchResult(matches, false)
    }
}

/** One line of the table of contents. */
internal data class TocEntry(val section: Int, val title: String, val level: Int, val indent: Int, val firstBlock: Int)

/** The titled sections, with an indent counted from the shallowest heading level present. */
internal fun tocEntries(content: DocumentContent): List<TocEntry> {
    val titled = content.sections.filter { it.title.isNotBlank() && it.level >= 1 }
    val shallowest = titled.minOfOrNull { it.level } ?: 1
    return titled.map { TocEntry(it.index, it.title.trim(), it.level, (it.level - shallowest).coerceIn(0, 5), it.firstBlock) }
}

/** The entry holding [block]: the last one that starts at or before it. */
internal fun currentTocEntry(entries: List<TocEntry>, block: Int): Int = entries.indexOfLast { it.firstBlock <= block }

/** The table of contents asks for the translation of this many titles at a time at most. */
internal const val TOC_TITLES_AT_ONCE = 40

/**
 * The titles whose translation the table of contents asks for, as their heading blocks: those of the lines [first]..[last] of
 * [shown] that are on screen and, with [ahead] (the person's "a few pages ahead" setting), of as many lines after them: the next
 * screen, so that a short scroll finds its titles ready. [TOC_TITLES_AT_ONCE] at most, and never the whole table of a book.
 */
internal fun tocTitlesWanted(shown: List<TocEntry>, first: Int, last: Int, ahead: Boolean = true): List<Int> {
    if (first < 0 || last < first || first > shown.lastIndex) return emptyList()
    val onScreen = last - first + 1
    val end = minOf(shown.lastIndex, if (ahead) last + onScreen else last, first + TOC_TITLES_AT_ONCE - 1)
    return (first..end).map { shown[it].firstBlock }
}

/** The source page of [block], or of the nearest block before it (then after it) that has one. Null when no block carries a page. */
internal fun pageOfBlock(content: DocumentContent, block: Int): Int? {
    val blocks = content.blocks
    if (blocks.isEmpty()) return null
    val start = block.coerceIn(0, blocks.lastIndex)
    for (i in start downTo 0) blocks[i].page?.let { return it }
    for (i in start + 1..blocks.lastIndex) blocks[i].page?.let { return it }
    return null
}

/**
 * Share of the document reached when [lastVisibleBlock] is the last block on screen, as a whole percentage. For a session on a part
 * ([firstBlock]..[lastBlock] of the part), the share of the part while the reader is inside it.
 */
internal fun progressPercent(lastVisibleBlock: Int, totalBlocks: Int, part: IntRange? = null): Int {
    if (totalBlocks <= 0) return 0
    if (part != null && lastVisibleBlock in part) {
        val size = part.last - part.first + 1
        return (((lastVisibleBlock - part.first + 1).coerceIn(0, size)) * 100L / size).toInt()
    }
    return (((lastVisibleBlock + 1).coerceIn(0, totalBlocks)) * 100L / totalBlocks).toInt()
}

/** What a touch on a block of text does. */
internal enum class TapAction { TOGGLE_REVEAL, SEEK_VOICE, NONE }

/**
 * Decides the meaning of a touch on a text block.
 * - On the dimmed part of a skim paragraph: show it in full (or dim it again).
 * - Elsewhere, while the voice is on: make the voice jump to the touched sentence.
 * - Else, on a paragraph that the skim mode manages: the same reveal, so that touching the paragraph anywhere works.
 * - Else nothing: the touch is left to the screen (page turn, bars).
 *
 * [dimStart] is where the dimmed part starts in the text while it is dimmed, or null when nothing is dimmed.
 */
internal fun tapAction(skimManaged: Boolean, dimStart: Int?, tapOffset: Int, audioActive: Boolean): TapAction =
    when {
        dimStart != null && tapOffset >= dimStart -> TapAction.TOGGLE_REVEAL
        audioActive -> TapAction.SEEK_VOICE
        skimManaged -> TapAction.TOGGLE_REVEAL
        else -> TapAction.NONE
    }

/** WCAG contrast ratio between two opaque colours, 1 to 21. */
internal fun contrastRatio(a: Color, b: Color): Float {
    val la = a.luminance()
    val lb = b.luminance()
    return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
}

/**
 * Raises the opacity of [dimmed] text until it reads at [minRatio] against [background]. Dimmed text must stay legible, because it is
 * only dim to say "you may skip this", not to hide it (the dimmed colour of the theme is quite faint in the dark theme).
 */
internal fun readableDimmed(dimmed: Color, background: Color, minRatio: Float = 3f): Color {
    var candidate = dimmed
    var step = 0
    while (step < 40) {
        if (contrastRatio(candidate.compositeOver(background), background) >= minRatio) return candidate
        candidate = dimmed.copy(alpha = minOf(1f, candidate.alpha + 0.025f))
        step++
    }
    return candidate
}

/**
 * Brings the opaque [color] to [minRatio] against [panel] by mixing it, a tenth at a time, with [ink], the colour of the text (the
 * most readable there is on that panel). A colour that already reads is left alone.
 */
internal fun readableOn(color: Color, panel: Color, ink: Color, minRatio: Float = 4.5f): Color {
    var candidate = color
    var step = 0
    while (step < 10 && contrastRatio(candidate, panel) < minRatio) {
        step++
        candidate = lerp(color, ink, step / 10f)
    }
    return candidate
}

/** One cell of a table block: its text and where that text starts in the block's text (-1 for an empty or padded cell). */
internal data class TableCell(val text: String, val start: Int)

/** Rows and cells of a table block: rows are lines and cells are separated by tabs. Short rows are padded so the grid is rectangular. */
internal fun parseTable(text: String): List<List<TableCell>> {
    val rows = ArrayList<List<TableCell>>()
    var lineOffset = 0
    for (line in text.split('\n')) {
        if (line.isNotBlank()) {
            val cells = ArrayList<TableCell>()
            var cellOffset = lineOffset
            for (raw in line.split('\t')) {
                val trimmed = raw.trim()
                val lead = raw.length - raw.trimStart().length
                cells.add(TableCell(trimmed, if (trimmed.isEmpty()) -1 else cellOffset + lead))
                cellOffset += raw.length + 1
            }
            rows.add(cells)
        }
        lineOffset += line.length + 1
    }
    val columns = rows.maxOfOrNull { it.size } ?: 0
    return rows.map { row -> row + List(columns - row.size) { TableCell("", -1) } }
}

/**
 * How many rows at the top of a table name its columns. [level] is the block's own: 0 = the file does not say, so the first row is
 * the header when there are two rows or more; n >= 1 = the first n rows, though never all of them; -1 = no header row.
 */
internal fun headerRowsOf(level: Int, rows: Int): Int =
    when {
        level < 0 -> 0
        level == 0 -> if (rows > 1) 1 else 0
        else -> level.coerceAtMost((rows - 1).coerceAtLeast(0))
    }

/** Only these kinds of address are opened from a link: the book may hold relative links that mean nothing outside it. */
internal fun isOpenableLink(href: String?): Boolean {
    if (href.isNullOrBlank()) return false
    val lower = href.trim().lowercase()
    return lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:") || lower.startsWith("tel:")
}

/** Counts the seconds during which the reader was in use, and says when a batch is worth writing. */
internal class ActiveTimeTracker(private val flushAfterSeconds: Int = 15) {
    private var pending = 0

    /** One second of use. Returns the seconds to write when a batch is full, else 0. */
    fun tick(): Int {
        pending++
        if (pending < flushAfterSeconds) return 0
        val batch = pending
        pending = 0
        return batch
    }

    /** Takes what is left, for when the screen is left. */
    fun drain(): Int {
        val rest = pending
        pending = 0
        return rest
    }
}
