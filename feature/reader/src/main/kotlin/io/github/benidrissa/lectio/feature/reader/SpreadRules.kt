package io.github.benidrissa.lectio.feature.reader

import io.github.benidrissa.lectio.model.TwoPages

/*
 * When the reader shows two pages side by side, and where they go. Pure rules, in dp or in whatever unit the caller measures in:
 * the screen feeds them the sizes it has.
 */

/** Narrowest reader that shows two pages by itself: the "expanded" width of the Material guidelines (a tablet in landscape). */
internal const val TWO_PAGES_AUTO_MIN_WIDTH_DP = 840f

/** Narrowest reader that shows two pages when the person asked for them in landscape too (a large phone, a small unfolded screen). */
internal const val TWO_PAGES_LANDSCAPE_MIN_WIDTH_DP = 600f

/** A page narrower than this many times the text size holds about thirty characters a line: too choppy to read. */
internal const val MIN_PAGE_LINE_EMS = 15f

/** A page wider than this many times the text size holds lines too long to follow (about seventy characters). */
internal const val MAX_PAGE_LINE_EMS = 34f

/** Two pages that hold fewer lines than this each are worse than one column. */
internal const val MIN_PAGE_LINES = 6f

/** Left and right padding of the text inside a block ([BlockItem] pads its text by this much on each side). */
internal const val BLOCK_TEXT_PADDING_DP = 16f

/** Space between the outer edge of a page and the edge of the reader, besides the block's own padding. */
internal const val SPREAD_OUTER_PADDING_DP = 8f

/** Space between the two pages, besides the blocks' own padding. */
internal const val SPREAD_GUTTER_DP = 24f

/** What stays on screen above and below the pages when the bars are hidden (status bar, progress line), roughly. */
private const val CHROME_ALLOWANCE_DP = 80f

/**
 * Whether a reader [widthDp] wide is wide enough for two pages, whatever the text size. This alone decides for the original pages
 * of a PDF, which have no text size.
 */
internal fun wideEnoughForTwoPages(mode: TwoPages, widthDp: Float, landscape: Boolean): Boolean =
    when (mode) {
        TwoPages.NEVER -> false
        TwoPages.AUTO -> widthDp >= TWO_PAGES_AUTO_MIN_WIDTH_DP
        TwoPages.LANDSCAPE -> widthDp >= TWO_PAGES_AUTO_MIN_WIDTH_DP || (landscape && widthDp >= TWO_PAGES_LANDSCAPE_MIN_WIDTH_DP)
    }

/**
 * Whether the reader lays the text out as two pages. Besides the width, each page must hold lines of a readable length and enough
 * of them: with a very large text, one column reads better, however wide the screen is.
 *
 * @param paged the "Pages" layout is chosen: free scrolling always keeps one column.
 * @param widthDp width of the reader; [screenHeightDp] is the height of the window, which the keyboard does not change.
 * @param textSizeDp size of the running text and [lineHeightDp] its line height, the system font scale included.
 */
internal fun showsTwoPages(
    mode: TwoPages,
    paged: Boolean,
    widthDp: Float,
    screenHeightDp: Float,
    landscape: Boolean,
    textSizeDp: Float,
    lineHeightDp: Float,
): Boolean {
    if (!paged || !wideEnoughForTwoPages(mode, widthDp, landscape)) return false
    val pageWidth = (widthDp - 2 * SPREAD_OUTER_PADDING_DP - SPREAD_GUTTER_DP) / 2
    val lineWidth = pageWidth - 2 * BLOCK_TEXT_PADDING_DP
    if (lineWidth < MIN_PAGE_LINE_EMS * textSizeDp) return false
    return (screenHeightDp - CHROME_ALLOWANCE_DP) >= MIN_PAGE_LINES * lineHeightDp
}

/** Where the two pages of a spread lie across the reader, in pixels. [firstPageX] is the page read first. */
internal data class SpreadGeometry(val pageWidth: Int, val firstPageX: Int, val secondPageX: Int)

/**
 * Two pages of the same width, as wide as the reader allows up to [maxPageWidth], the pair centred between the insets. With
 * [rightToLeft] (a document in Arabic or Hebrew), the page read first is the one on the right.
 */
internal fun spreadGeometry(
    width: Int,
    insetLeft: Int,
    insetRight: Int,
    outerPadding: Int,
    gutter: Int,
    maxPageWidth: Int,
    rightToLeft: Boolean,
): SpreadGeometry {
    val available = (width - insetLeft - insetRight - 2 * outerPadding).coerceAtLeast(0)
    val page = ((available - gutter) / 2).coerceAtMost(maxPageWidth).coerceAtLeast(1)
    val left = insetLeft + outerPadding + ((available - 2 * page - gutter) / 2).coerceAtLeast(0)
    val right = left + page + gutter
    return if (rightToLeft) SpreadGeometry(page, right, left) else SpreadGeometry(page, left, right)
}

/** What a touch on a spread does, by where it falls across the reader. */
internal enum class SpreadTap { PREVIOUS, NEXT, BARS }

/**
 * The outer two fifths of the reader turn the page, the middle fifth shows or hides the bars. Forward is on the right, as a book
 * is held; on the left for a document read from right to left.
 */
internal fun spreadTap(x: Float, width: Float, rightToLeft: Boolean): SpreadTap {
    if (width <= 0f) return SpreadTap.BARS
    val fraction = x / width
    val towardsEnd = if (rightToLeft) fraction < 0.4f else fraction > 0.6f
    val towardsStart = if (rightToLeft) fraction > 0.6f else fraction < 0.4f
    return when {
        towardsEnd -> SpreadTap.NEXT
        towardsStart -> SpreadTap.PREVIOUS
        else -> SpreadTap.BARS
    }
}

/**
 * What a swipe on a spread does: +1 for the next spread, -1 for the previous one, 0 when the finger did not travel at least
 * [threshold] along one axis. Sideways, the page follows the finger as a sheet of paper would (mirrored for a document read from
 * right to left); upwards is forward, as when scrolling.
 */
internal fun spreadSwipe(dx: Float, dy: Float, threshold: Float, rightToLeft: Boolean): Int {
    val horizontal = kotlin.math.abs(dx) >= kotlin.math.abs(dy)
    val travel = if (horizontal) dx else dy
    if (kotlin.math.abs(travel) < threshold) return 0
    return when {
        !horizontal -> if (travel < 0) 1 else -1
        rightToLeft -> if (travel > 0) 1 else -1
        else -> if (travel < 0) 1 else -1
    }
}

private val RIGHT_TO_LEFT_LANGUAGES = setOf("ar", "he", "iw", "fa", "ur", "yi", "ji", "ps", "sd", "ug", "dv", "ckb", "syr", "arc", "nqo")

/** True for a document whose language is written from right to left: its first page of a spread is the right one. */
internal fun isRightToLeftLanguage(language: String): Boolean = language.trim().lowercase().substringBefore('-').substringBefore('_') in RIGHT_TO_LEFT_LANGUAGES

/**
 * About which character of a block is at the top of the list, from how far the block has scrolled: [scrollOffset] of its
 * [itemSize] pixels are above the top. [slack] pixels are taken off, so that the guess falls a little before rather than after.
 */
internal fun estimateCharOffset(scrollOffset: Int, itemSize: Int, textLength: Int, slack: Int): Int {
    if (itemSize <= 0 || textLength <= 0) return 0
    val above = (scrollOffset - slack).coerceIn(0, itemSize)
    return (above.toLong() * textLength / itemSize).toInt().coerceIn(0, textLength)
}

/** The reverse: how far to scroll a block of [itemSize] pixels to bring its character [charOffset] near the top of the list. */
internal fun estimateScrollOffset(charOffset: Int, itemSize: Int, textLength: Int, slack: Int): Int {
    if (itemSize <= 0 || textLength <= 0 || charOffset <= 0) return 0
    return ((charOffset.coerceAtMost(textLength).toLong() * itemSize / textLength).toInt() - slack).coerceIn(0, itemSize)
}

/** The source pages shown on screen, for the progress line: the first, and the last when it differs. */
internal fun pageRange(first: Int?, last: Int?): Pair<Int, Int?>? {
    val from = first ?: last ?: return null
    val to = last ?: from
    return if (to > from) from to to else from to null
}

/** Rows of the original pages when they are shown [perRow] at a time. */
internal fun pageRowCount(pageCount: Int, perRow: Int): Int = if (pageCount <= 0) 0 else (pageCount + perRow.coerceAtLeast(1) - 1) / perRow.coerceAtLeast(1)

/** The row (0 based) that holds page [pageIndex] (0 based). */
internal fun rowOfPage(pageIndex: Int, perRow: Int): Int = pageIndex.coerceAtLeast(0) / perRow.coerceAtLeast(1)

/** The pages (0 based) of [row]: one when the document ends in the middle of a row. */
internal fun pagesOfRow(row: Int, perRow: Int, pageCount: Int): IntRange {
    val first = row * perRow.coerceAtLeast(1)
    return first..minOf(first + perRow.coerceAtLeast(1) - 1, pageCount - 1)
}
