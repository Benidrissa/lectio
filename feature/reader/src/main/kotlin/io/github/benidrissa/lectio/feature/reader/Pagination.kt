package io.github.benidrissa.lectio.feature.reader

/*
 * The two-page layout cuts the text into pages on the fly. These are its rules, kept free of Compose so that each is tested on its
 * own: the screen measures the blocks and says where each may be cut, and the functions here decide what a page holds.
 *
 * Pages are not numbered: a page is whatever fits from a starting place, and the place where it stops is where the next one starts.
 * Turning pages forward therefore never shows a line twice and never leaves one out.
 */

/** A place in the text, in the pixels of the current layout: [top] pixels down from the top of [block]. */
internal data class PageCut(val block: Int, val top: Int = 0) : Comparable<PageCut> {
    override fun compareTo(other: PageCut): Int = if (block != other.block) block.compareTo(other.block) else top.compareTo(other.top)
}

/** What the layout knows of a block once it is measured at the width of a page. */
internal class BlockMeasure(
    val height: Int,
    /** Where the block may be cut: distances from its top, ascending, each strictly between 0 and [height] (between two lines of text). */
    val breaks: IntArray = NO_BREAKS,
    /** A heading: it is not left as the last thing of a page, away from the text it announces. */
    val keepWithNext: Boolean = false,
) {
    /** The cut furthest down the block that lies after [after] and at or before [upTo], or -1 when there is none. */
    fun lastBreakIn(after: Int, upTo: Int): Int {
        var low = 0
        var high = breaks.size - 1
        var found = -1
        while (low <= high) {
            val middle = (low + high) ushr 1
            if (breaks[middle] <= upTo) {
                found = middle
                low = middle + 1
            } else {
                high = middle - 1
            }
        }
        return if (found >= 0 && breaks[found] > after) breaks[found] else -1
    }

    /** The cut nearest to the top of the block that lies at or after [from] and before [before], or -1 when there is none. */
    fun firstBreakIn(from: Int, before: Int): Int {
        var low = 0
        var high = breaks.size - 1
        var found = -1
        while (low <= high) {
            val middle = (low + high) ushr 1
            if (breaks[middle] >= from) {
                found = middle
                high = middle - 1
            } else {
                low = middle + 1
            }
        }
        return if (found >= 0 && breaks[found] < before) breaks[found] else -1
    }

    companion object {
        val NO_BREAKS = IntArray(0)
    }
}

/** The band `[top, bottom)` of [block], drawn [y] pixels down the page. */
internal data class PageFragment(val block: Int, val top: Int, val bottom: Int, val y: Int) {
    val height: Int get() = bottom - top
}

/** A page: its fragments from top to bottom, and where the page after it starts ([next] is null after the last block). */
internal class PageFill(val fragments: List<PageFragment>, val next: PageCut?) {
    /** Pixels used, from the top of the page to the bottom of its last fragment. */
    val usedHeight: Int get() = fragments.lastOrNull()?.let { it.y + it.height } ?: 0
}

/**
 * Fills one page from [start], going forward through blocks `0 until blockCount`.
 *
 * - Blocks are stacked whole while they fit.
 * - A block that does not fit is cut at the lowest of its [BlockMeasure.breaks] that still fits; the rest goes to the next page.
 * - A block that cannot be cut where it would fit moves whole to the next page. On a page that is still empty it is cut at the
 *   bottom of the page instead, wherever that falls: a picture or a table taller than a page then shows over several pages.
 * - A block marked [BlockMeasure.keepWithNext] that would end the page moves to the next page, unless it would leave the page empty.
 */
internal fun fillPage(start: PageCut, pageHeight: Int, blockCount: Int, measure: (Int) -> BlockMeasure): PageFill {
    val fragments = ArrayList<PageFragment>()
    var y = 0
    var block = start.block.coerceAtLeast(0)
    var top = start.top.coerceAtLeast(0)
    var next: PageCut? = null
    while (block < blockCount) {
        val measured = measure(block)
        if (top >= measured.height) {
            // Nothing of this block is left to show (or it is empty).
            block++
            top = 0
            continue
        }
        // An empty page always has room for something, however small it is: turning pages must move forward.
        val room = if (fragments.isEmpty()) (pageHeight - y).coerceAtLeast(1) else pageHeight - y
        val rest = measured.height - top
        if (rest <= room) {
            fragments.add(PageFragment(block, top, measured.height, y))
            y += rest
            block++
            top = 0
            continue
        }
        val cut = measured.lastBreakIn(after = top, upTo = top + room)
        next =
            when {
                cut >= 0 -> {
                    fragments.add(PageFragment(block, top, cut, y))
                    PageCut(block, cut)
                }
                fragments.isEmpty() -> {
                    val forced = top + room
                    fragments.add(PageFragment(block, top, forced, y))
                    PageCut(block, forced)
                }
                else -> PageCut(block, top)
            }
        break
    }
    if (next != null) {
        while (fragments.size > 1) {
            val last = fragments.last()
            val measured = measure(last.block)
            if (!measured.keepWithNext || last.bottom < measured.height) break
            fragments.removeAt(fragments.lastIndex)
            next = PageCut(last.block, last.top)
        }
    }
    return PageFill(fragments, next)
}

/**
 * Where a page must start to end just before [end] and hold as much as fits: the same rules as [fillPage], going backward. Used to
 * turn back to a page that was never laid out (after a jump, or when the document opens in its middle).
 */
internal fun pageStartBefore(end: PageCut, pageHeight: Int, measure: (Int) -> BlockMeasure): PageCut {
    var room = pageHeight
    var start = end
    var block = end.block
    var bottom = end.top
    var empty = true
    while (true) {
        if (bottom <= 0) {
            if (block <= 0) return PageCut(0, 0)
            block--
            bottom = Int.MAX_VALUE
        }
        val measured = measure(block)
        bottom = bottom.coerceAtMost(measured.height)
        if (bottom <= room) {
            room -= bottom
            start = PageCut(block, 0)
            if (bottom > 0) empty = false
            bottom = 0
            continue
        }
        val cut = measured.firstBreakIn(from = bottom - room, before = bottom)
        return when {
            cut >= 0 -> PageCut(block, cut)
            empty -> PageCut(block, bottom - room.coerceAtLeast(1))
            else -> start
        }
    }
}

/** The pages of a spread laid out forward from [start]: one or two, the second only when something is left after the first. */
internal fun fillSpread(start: PageCut, pageHeight: Int, blockCount: Int, pages: Int, measure: (Int) -> BlockMeasure): List<PageFill> {
    val result = ArrayList<PageFill>(pages)
    var from: PageCut? = start
    while (result.size < pages && from != null) {
        val page = fillPage(from, pageHeight, blockCount, measure)
        result.add(page)
        from = page.next
    }
    return result
}

/** Where the spread before the one starting at [start] begins, when it was never laid out: [pages] pages back. */
internal fun spreadStartBefore(start: PageCut, pageHeight: Int, pages: Int, measure: (Int) -> BlockMeasure): PageCut {
    var cut = start
    repeat(pages) { cut = pageStartBefore(cut, pageHeight, measure) }
    return cut
}
