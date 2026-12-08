package io.github.benidrissa.lectio.feature.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.HorizontalAlignmentLine
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.verticalScrollAxisRange
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt

/*
 * Two pages side by side. The text is the same list of blocks as in the scrolling reader, drawn by the same [BlockItem]; what
 * changes is where the blocks go. A layout measures them one after the other at the width of a page, asks [fillPage] what fits,
 * and shows of each block the band that belongs to each page. A paragraph that runs from the left page to the right one is
 * composed twice, each copy clipped to its part.
 *
 * Nothing is paginated ahead: a spread is laid out from the place where it starts, and its end is where the next one starts.
 */

/**
 * A place in the text that holds when the layout changes (another text size, a rotation): [block], and in it the character
 * [offset] of the first line shown. For a block without lines of text (a picture, a table), [offset] counts pixels from its top.
 */
@Immutable
internal data class SpreadAnchor(val block: Int, val offset: Int = 0) : Comparable<SpreadAnchor> {
    override fun compareTo(other: SpreadAnchor): Int = if (block != other.block) block.compareTo(other.block) else offset.compareTo(other.offset)
}

/**
 * A piece of a block as a page shows it: pixels `[top, bottom)` of the block, which hold its characters
 * `[startOffset, endOffset)` (pixels again for a block without lines). [page] is 0 for the page read first.
 */
@Immutable
internal data class SpreadFragment(val page: Int, val block: Int, val top: Int, val bottom: Int, val startOffset: Int, val endOffset: Int)

/** What a spread shows. [end] is where the next spread starts, or null when this one reaches the end of the document. */
@Immutable
internal data class SpreadResult(
    val start: SpreadAnchor,
    val end: SpreadAnchor?,
    val firstBlock: Int,
    val lastBlock: Int,
    val fragments: List<SpreadFragment>,
)

/** What the layout knows of a block it has measured: what [fillPage] needs, and how its characters map to its pixels. */
internal interface MeasuredBlock {
    val measure: BlockMeasure

    /** Pixels from the top of the block to the top of the line that holds the character [offset]. */
    fun topOf(offset: Int): Int

    /** The character at which the line starting [top] pixels down begins. The reverse of [topOf]. */
    fun offsetAt(top: Int): Int

    /** Pixels, from the top of the block, of the lines that hold [range]: first and last. Null for a block without lines of text. */
    fun bounds(range: TextRange): IntRange?
}

/**
 * Which spread is on screen, and how to move to another. The screen keeps one for as long as it shows two pages.
 *
 * The layout reads the request ([target], [focus]) and writes back what it showed ([result]). Everything else it needs from one
 * pass to the next is kept in plain fields: writing them while measuring must not ask for another pass.
 */
@Stable
internal class SpreadState(initial: SpreadAnchor) {
    private class Target(val anchor: SpreadAnchor, val backward: Boolean, val token: Long)

    private class Focus(val block: Int, val range: TextRange, val token: Long)

    private var counter = 0L
    private var target by mutableStateOf(Target(initial, backward = false, token = 0L))
    private var focus by mutableStateOf<Focus?>(null)

    /** What the last layout showed; null until the first one. */
    var result: SpreadResult? by mutableStateOf(null)
        private set

    private var handledTarget = -1L
    private var handledFocus = 0L
    private var current = initial
    private var latest: SpreadResult? = null
    private var layoutKey: Any? = null

    /** Starts of the spreads left by turning forward, so that turning back shows exactly the same pages again. */
    private val history = ArrayDeque<SpreadAnchor>()

    /** True when [block] has a part on the spread. Read from effects, outside composition. */
    fun isOnScreen(block: Int): Boolean = latest?.let { block in it.firstBlock..it.lastBlock } ?: false

    /** Shows the spread that starts at [anchor] (the table of contents, a restored position). */
    fun jumpTo(anchor: SpreadAnchor) {
        history.clear()
        target = Target(anchor, backward = false, token = ++counter)
    }

    /** A move has been asked for and not laid out yet: what is "shown" is about to change, so another turn waits. */
    private fun moving(): Boolean = target.token != handledTarget

    /** Turns to the next spread. False at the end of the document. */
    fun next(): Boolean {
        if (moving()) return false
        val shown = latest ?: return false
        val end = shown.end ?: return false
        keep(shown.start)
        target = Target(end, backward = false, token = ++counter)
        return true
    }

    /** Turns to the previous spread. False at the start of the document. */
    fun previous(): Boolean {
        if (moving()) return false
        val shown = latest ?: return false
        if (shown.start <= SpreadAnchor(0, 0)) return false
        val before = history.removeLastOrNull()
        target = if (before != null) Target(before, backward = false, token = ++counter) else Target(shown.start, backward = true, token = ++counter)
        return true
    }

    /**
     * Makes sure the characters [range] of [block] are on screen (the search match in focus, the sentence the voice reads). Nothing
     * moves when they already are; otherwise the spread starts again at the line that holds them.
     */
    fun ensureVisible(block: Int, range: TextRange) {
        focus = Focus(block, range, ++counter)
    }

    private fun keep(start: SpreadAnchor) {
        history.addLast(start)
        if (history.size > MAX_HISTORY) history.removeFirst()
    }

    /**
     * Decides what the spread holds. Called by the layout while it measures: [block] measures a block on demand (the layout
     * composes it then), so only the blocks of the spread and the first one that does not fit are ever measured.
     *
     * @param blockCount the blocks of the document, plus one for the end card when there is one.
     * @param key changes when the text is laid out differently (page width, text style): the history of page starts is dropped.
     */
    fun layout(pageHeight: Int, blockCount: Int, key: Any?, block: (Int) -> MeasuredBlock): List<PageFill> {
        if (key != layoutKey) {
            layoutKey = key
            history.clear()
        }
        val last = (blockCount - 1).coerceAtLeast(0)

        fun cutOf(anchor: SpreadAnchor): PageCut = PageCut(anchor.block, block(anchor.block).topOf(anchor.offset))

        fun fill(from: SpreadAnchor): List<PageFill> = fillSpread(cutOf(from), pageHeight, blockCount, PAGES) { block(it).measure }

        val wanted = target
        if (wanted.token != handledTarget) {
            handledTarget = wanted.token
            val anchor = wanted.anchor.copy(block = wanted.anchor.block.coerceIn(0, last))
            current =
                if (wanted.backward) {
                    val start = spreadStartBefore(cutOf(anchor), pageHeight, PAGES) { block(it).measure }
                    SpreadAnchor(start.block, block(start.block).offsetAt(start.top))
                } else {
                    anchor
                }
        }
        if (current.block > last) current = SpreadAnchor(last, 0)
        var pages = fill(current)

        val asked = focus
        if (asked != null && asked.token != handledFocus) {
            handledFocus = asked.token
            val focused = asked.block.coerceIn(0, last)
            if (!shows(pages, focused, asked.range, block)) {
                // A block without lines of text (a table) cannot say where the characters are: it is shown from its top. Its
                // offset counts pixels, so the character offset must not be taken for one.
                val hasLines = block(focused).bounds(asked.range) != null
                val to = SpreadAnchor(focused, if (hasLines) asked.range.min.coerceAtLeast(0) else 0)
                // Going forward (the voice reads on) is a page turn like another: the way back is kept.
                if (to > current) keep(current) else if (to < current) history.clear()
                current = to
                pages = fill(current)
            }
        }

        publish(pages, blockCount, block)
        return pages
    }

    private fun shows(pages: List<PageFill>, block: Int, range: TextRange, measured: (Int) -> MeasuredBlock): Boolean {
        var top = Int.MAX_VALUE
        var bottom = Int.MIN_VALUE
        for (page in pages) {
            for (fragment in page.fragments) {
                if (fragment.block != block) continue
                top = minOf(top, fragment.top)
                bottom = maxOf(bottom, fragment.bottom)
            }
        }
        if (top > bottom) return false
        val lines = measured(block).bounds(range) ?: return true
        return lines.first >= top && lines.last <= bottom
    }

    private fun publish(pages: List<PageFill>, blockCount: Int, measured: (Int) -> MeasuredBlock) {
        val fragments = ArrayList<SpreadFragment>()
        pages.forEachIndexed { page, fill ->
            for (fragment in fill.fragments) {
                val block = measured(fragment.block)
                fragments.add(SpreadFragment(page, fragment.block, fragment.top, fragment.bottom, block.offsetAt(fragment.top), block.offsetAt(fragment.bottom)))
            }
        }
        val first = fragments.firstOrNull()
        val next = pages.lastOrNull()?.next
        val start = if (first != null) SpreadAnchor(first.block, first.startOffset) else current
        var end = next?.let { SpreadAnchor(it.block, measured(it.block).offsetAt(it.top)) }
        // Turning forward must move forward, whatever a block answers about its lines: at worst the next spread starts with the
        // block after this one.
        if (end != null && end <= start) end = if (start.block + 1 < blockCount) SpreadAnchor(start.block + 1) else null
        val shown =
            SpreadResult(
                start = start,
                end = end,
                firstBlock = first?.block ?: current.block,
                lastBlock = fragments.lastOrNull()?.block ?: current.block,
                fragments = fragments,
            )
        // Compared with the plain copy: reading [result] here would make the layout depend on what it writes.
        if (shown != latest) {
            latest = shown
            result = shown
        }
    }

    private companion object {
        const val PAGES = 2
        const val MAX_HISTORY = 200
    }
}

// ---- what a block tells the layout about its lines -------------------------------------------------------------------------

/**
 * The lines of one text of a block, for the layout that cuts the block between two of them. The position of the text inside the
 * block is not known while measuring, so the text marks its top with an alignment line of its own, which the layout reads from the
 * measured block (as a row reads the baseline of a text).
 */
@Stable
internal class TextLines(private val owner: BlockLines) : RememberObserver {
    val top = HorizontalAlignmentLine(::minOf)
    var layout: TextLayoutResult? = null

    override fun onRemembered() {
        owner.texts.add(this)
    }

    override fun onForgotten() {
        owner.texts.remove(this)
    }

    override fun onAbandoned() = Unit
}

/** What one copy of a block on a spread shares with the layout: its texts, and how much of it is hidden above the part shown. */
@Stable
internal class BlockLines {
    val texts = ArrayList<TextLines>()

    /** Pixels of the block above the band the page shows. What must stay in view (the mark of a question) moves down by as much. */
    var bandTop by mutableIntStateOf(0)
}

/** Set around each block of a spread; null in the scrolling list, where blocks are never cut. */
internal val LocalBlockLines = staticCompositionLocalOf<BlockLines?> { null }

/** The tallest a block that cannot be cut (a picture) may be: the height of a page on a spread, no limit in the list. */
internal val LocalBlockMaxHeight = compositionLocalOf { Dp.Infinity }

/**
 * On a spread, tells the layout where the lines of this text are, so that a page can end between two of them. [textLayout] is
 * the state the text writes its layout to. Put it after the padding of the text. Does nothing in the scrolling list.
 */
@Composable
internal fun Modifier.reportsLines(textLayout: State<TextLayoutResult?>): Modifier {
    val lines = LocalBlockLines.current ?: return this
    val entry = remember(lines) { TextLines(lines) }
    val report =
        remember(entry, textLayout) {
            Modifier.layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                // The text has just been measured: its layout is the one of this pass. Read without subscribing, since the text
                // itself asks for a new measure whenever its layout changes.
                entry.layout = Snapshot.withoutReadObservation { textLayout.value }
                layout(placeable.width, placeable.height, mapOf(entry.top to 0)) { placeable.place(0, 0) }
            }
        }
    return this.then(report)
}

/** On a spread, keeps what it is applied to at the top of the part of the block that the page shows. */
@Composable
internal fun Modifier.followsBand(): Modifier {
    val lines = LocalBlockLines.current ?: return this
    return this.offset { IntOffset(0, lines.bandTop) }
}

// ---- the layout ------------------------------------------------------------------------------------------------------------

/** The pieces of blocks on the spread, exposed for tests and tools: reading order, the first page then the second. */
internal val SpreadFragmentsKey = SemanticsPropertyKey<List<SpreadFragment>>("SpreadFragments")

private data class SpreadSlot(val block: Int, val copy: Int)

/** Shows only the pixels `[top, bottom)` of what it clips, for drawing and for touches. */
private data class BandShape(val top: Float, val bottom: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rectangle(Rect(0f, top, size.width, bottom))
}

private class SpreadPiece(val placeable: Placeable, val x: Int, val y: Int, val band: BandShape?)

/** A block measured at the width of a page, with the lines its texts reported. */
private class MeasuredSlot(val placeable: Placeable, val lines: BlockLines, unbreakable: Boolean, keepWithNext: Boolean, pageHeight: Int) : MeasuredBlock {
    private val height = placeable.height

    /** The first text of the block from the top: the one character offsets refer to. */
    private val text: TextLayoutResult?
    private val textTop: Int
    override val measure: BlockMeasure

    init {
        var firstText: TextLayoutResult? = null
        var firstTop = Int.MAX_VALUE
        val cuts = ArrayList<Int>()
        // What is kept in one piece (a heading) is still cut between its lines when it is taller than a page: better than
        // through the middle of a line.
        val cuttable = !unbreakable || height > pageHeight
        for (entry in lines.texts) {
            val layout = entry.layout ?: continue
            val top = placeable[entry.top]
            if (top == AlignmentLine.Unspecified) continue
            if (top < firstTop) {
                firstTop = top
                firstText = layout
            }
            if (cuttable) {
                // Between two lines only: what is above the first line (padding, a marker) and below the last one stays with it.
                for (line in 0 until layout.lineCount - 1) {
                    val cut = top + layout.getLineBottom(line).roundToInt()
                    if (cut in 1 until height) cuts.add(cut)
                }
            }
        }
        text = firstText
        textTop = if (firstText != null) firstTop else 0
        measure = BlockMeasure(height, cuts.distinct().sorted().toIntArray(), keepWithNext)
    }

    private fun lineTop(layout: TextLayoutResult, line: Int): Int = if (line <= 0) 0 else textTop + layout.getLineBottom(line - 1).roundToInt()

    override fun topOf(offset: Int): Int {
        val limit = (height - 1).coerceAtLeast(0)
        val layout = text ?: return offset.coerceIn(0, limit)
        val line = layout.getLineForOffset(offset.coerceIn(0, layout.layoutInput.text.length))
        return lineTop(layout, line).coerceIn(0, limit)
    }

    override fun offsetAt(top: Int): Int {
        val layout = text ?: return top.coerceAtLeast(0)
        if (top <= 0) return 0
        for (line in 1 until layout.lineCount) {
            if (lineTop(layout, line) >= top) return layout.getLineStart(line)
        }
        return layout.layoutInput.text.length
    }

    override fun bounds(range: TextRange): IntRange? {
        val layout = text ?: return null
        val length = layout.layoutInput.text.length
        val start = range.min.coerceIn(0, length)
        val end = range.max.coerceIn(start, length)
        val first = layout.getLineForOffset(start)
        val last = layout.getLineForOffset(maxOf(start, end - 1))
        return (textTop + layout.getLineTop(first).roundToInt())..(textTop + layout.getLineBottom(last).roundToInt())
    }
}

@Composable
private fun SpreadSlotContent(lines: BlockLines, continuation: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalBlockLines provides lines) {
        // The second copy of a block that runs over both pages is the same text again: screen readers get it once, from the first.
        Box(if (continuation) Modifier.clearAndSetSemantics { } else Modifier) { content() }
    }
}

/**
 * The two pages. [block] draws block `index` (`0 until blockCount`) and [end] the card that closes the document, when [hasEnd].
 *
 * @param geometry where the two pages lie across this layout, and how wide they are.
 * @param frameTop pixels kept clear above the pages (status bar, the strip that never hides), [frameBottom] below them.
 * @param minPageHeight what a page is given at least, when the keyboard and the bars leave less: the top of the pages then stays
 *   readable and the rest runs under them.
 * @param layoutKey changes when the blocks are laid out differently (see [SpreadState.layout]).
 * @param heading true for the blocks that are never cut and never left at the bottom of a page.
 * @param onTurn turns to the next (1) or the previous (-1) spread; called by the accessibility actions.
 */
@Composable
internal fun SpreadView(
    state: SpreadState,
    blockCount: Int,
    hasEnd: Boolean,
    geometry: SpreadGeometry,
    frameTop: Int,
    frameBottom: Int,
    minPageHeight: Int,
    layoutKey: Any?,
    heading: (Int) -> Boolean,
    onTurn: (Int) -> Boolean,
    modifier: Modifier = Modifier,
    end: @Composable () -> Unit = {},
    block: @Composable (Int) -> Unit,
) {
    val slots = remember { HashMap<SpreadSlot, BlockLines>() }
    val shown = state.result
    val hasPrevious = shown != null && shown.start > SpreadAnchor(0, 0)
    val hasNext = shown?.end != null
    val nextLabel = stringResource(R.string.reader_page_next)
    val previousLabel = stringResource(R.string.reader_page_previous)
    SubcomposeLayout(
        modifier
            .testTag("reader_spread")
            .semantics {
                this[FirstVisibleBlockKey] = shown?.firstBlock ?: 0
                this[SpreadFragmentsKey] = shown?.fragments.orEmpty()
                // To a screen reader the spread is a list that scrolls a page at a time: its gesture for scrolling, and reaching
                // the last thing on screen, turn the page. The two named actions say the same in words.
                verticalScrollAxisRange =
                    ScrollAxisRange(value = { if (hasPrevious) 1f else 0f }, maxValue = { (if (hasPrevious) 1f else 0f) + (if (hasNext) 1f else 0f) })
                scrollBy { x, y -> onTurn(if (x + y >= 0f) 1 else -1) }
                customActions =
                    listOf(
                        CustomAccessibilityAction(nextLabel) { onTurn(1) },
                        CustomAccessibilityAction(previousLabel) { onTurn(-1) },
                    )
            },
    ) { constraints ->
        val total = blockCount + if (hasEnd) 1 else 0
        if (total <= 0 || geometry.pageWidth <= 0 || !constraints.hasBoundedWidth || !constraints.hasBoundedHeight) {
            return@SubcomposeLayout layout(constraints.minWidth, constraints.minHeight) {}
        }
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val pageHeight = (height - frameTop - frameBottom).coerceAtLeast(minPageHeight)
        val pageConstraints = Constraints.fixedWidth(geometry.pageWidth)
        val used = HashSet<SpreadSlot>()
        val measured = HashMap<Int, MeasuredSlot>()

        fun compose(index: Int, copy: Int): Pair<Placeable, BlockLines> {
            val slot = SpreadSlot(index, copy)
            used.add(slot)
            val lines = slots.getOrPut(slot) { BlockLines() }
            val measurable =
                subcompose(slot) {
                    SpreadSlotContent(lines, continuation = copy > 0) { if (index < blockCount) block(index) else end() }
                }.first()
            return measurable.measure(pageConstraints) to lines
        }

        fun measuredBlock(index: Int): MeasuredSlot {
            measured[index]?.let { return it }
            val (placeable, lines) = compose(index, 0)
            val isHeading = index < blockCount && heading(index)
            // The end card is a block like another, in one piece.
            return MeasuredSlot(placeable, lines, unbreakable = isHeading || index >= blockCount, keepWithNext = isHeading, pageHeight = pageHeight)
                .also { measured[index] = it }
        }

        val pages = state.layout(pageHeight, total, layoutKey) { measuredBlock(it) }

        val pieces = ArrayList<SpreadPiece>()
        val placedBlocks = HashSet<Int>()
        pages.forEachIndexed { page, fill ->
            val x = if (page == 0) geometry.firstPageX else geometry.secondPageX
            for (fragment in fill.fragments) {
                val slot = measuredBlock(fragment.block)
                val placeable: Placeable
                val lines: BlockLines
                if (placedBlocks.add(fragment.block)) {
                    placeable = slot.placeable
                    lines = slot.lines
                } else {
                    // The same block on the other page: a second copy, laid out the same since it gets the same width.
                    val copy = compose(fragment.block, 1)
                    placeable = copy.first
                    lines = copy.second
                }
                lines.bandTop = fragment.top
                val whole = fragment.top <= 0 && fragment.bottom >= placeable.height
                val band = if (whole) null else BandShape(fragment.top.toFloat(), fragment.bottom.toFloat())
                pieces.add(SpreadPiece(placeable, x, frameTop + fragment.y - fragment.top, band))
            }
        }
        slots.keys.retainAll(used)

        layout(width, height) {
            for (piece in pieces) {
                val band = piece.band
                if (band == null) {
                    piece.placeable.place(piece.x, piece.y)
                } else {
                    piece.placeable.placeWithLayer(piece.x, piece.y) {
                        clip = true
                        shape = band
                    }
                }
            }
        }
    }
}
