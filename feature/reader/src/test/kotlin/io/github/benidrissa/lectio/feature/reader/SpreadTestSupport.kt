package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.TwoPages

/*
 * Helpers for the tests of the two-page layout. A spread says what it shows through the semantics of its node (tag
 * "reader_spread"): the pieces of blocks on each page, with the characters each piece holds. Tests read that rather than pixels.
 */

/** A tablet held in landscape: wide enough for two pages by itself. */
internal const val TABLET = "w1280dp-h800dp-land-mdpi"

/** The same tablet held upright: one page. */
internal const val TABLET_PORTRAIT = "w800dp-h1280dp-port-mdpi"

/** A large phone held in landscape: two pages only when the person asked for them in landscape too. */
internal const val PHONE_LANDSCAPE = "w832dp-h384dp-land-xhdpi"

/** Settings with the "Pages" layout, which two pages need. */
internal fun pagedSettings(twoPages: TwoPages = TwoPages.AUTO, reader: ReaderSettings = ReaderSettings()): AppSettings =
    AppSettings(reader = reader.copy(paged = true, twoPages = twoPages))

internal fun ComposeContentTestRule.spreadExists(): Boolean = onAllNodesWithTag("reader_spread").fetchSemanticsNodes().isNotEmpty()

/** The pieces of blocks the spread shows, in reading order: the first page, then the second. */
internal fun ComposeContentTestRule.fragments(): List<SpreadFragment> = onNodeWithTag("reader_spread").fetchSemanticsNode().config[SpreadFragmentsKey]

/** The first block of the spread. */
internal fun ComposeContentTestRule.spreadFirstBlock(): Int = onNodeWithTag("reader_spread").fetchSemanticsNode().config[FirstVisibleBlockKey]

/** Waits until the two pages are on screen and laid out. */
internal fun ComposeContentTestRule.waitForSpread() {
    await { spreadExists() && fragments().isNotEmpty() }
    waitForIdle()
}

/**
 * Turns the page with a touch in the outer margin of the right page (forward) or of the left page (back), where no block can
 * take the touch, and lets the screen settle. Returns whether the spread changed.
 */
internal fun ComposeContentTestRule.turnPage(forward: Boolean = true): Boolean {
    val before = fragments()
    onNodeWithTag("reader_spread").performTouchInput { click(Offset(if (forward) width - 4f else 4f, height * 0.5f)) }
    advance(300)
    return fragments() != before
}

/**
 * A spread that lands while the bars are shown (when the document opens) keeps clear of them, so it holds a little less than
 * the same spread does once the bars are hidden. This turns one page forward and back, which hides the bars: from then on a
 * spread holds the same text each time it is shown. Does nothing for a document of a single spread.
 */
internal fun ComposeContentTestRule.settlePages() {
    if (turnPage(forward = true)) turnPage(forward = false)
}

/** Swipes across the pages, from [fromX] to [toX] as fractions of the width, at mid height. */
internal fun ComposeContentTestRule.swipePages(fromX: Float, toX: Float) {
    onNodeWithTag("reader_spread").performTouchInput { swipe(Offset(width * fromX, height * 0.5f), Offset(width * toX, height * 0.5f), durationMillis = 200) }
    advance(300)
}

/** A touch in the middle of the spread, between the two pages: shows or hides the bars. */
internal fun ComposeContentTestRule.touchMiddle() {
    onNodeWithTag("reader_spread").performTouchInput { click(Offset(width * 0.5f, height * 0.5f)) }
    advance(800)
}

/**
 * Checks that [next] starts exactly where [previous] stopped: in the same block at the character where it was cut, or at the
 * start of the block after it. Throws with a message otherwise.
 */
internal fun assertFollows(previous: List<SpreadFragment>, next: List<SpreadFragment>) {
    val last = previous.last()
    val first = next.first()
    val continues = first.block == last.block && first.startOffset == last.endOffset && first.top == last.bottom
    val startsNextBlock = first.block > last.block && first.top == 0
    check(continues || startsNextBlock) { "the next spread starts at $first, after $last" }
}

/** Checks that the pieces of one spread follow each other without a gap or a line shown twice. */
internal fun assertContiguous(fragments: List<SpreadFragment>) {
    for (i in 1 until fragments.size) {
        val a = fragments[i - 1]
        val b = fragments[i]
        check(b.page >= a.page) { "pages out of order: $a then $b" }
        val sameBlock = b.block == a.block && b.top == a.bottom && b.startOffset == a.endOffset && b.page == a.page + 1
        val nextBlock = b.block > a.block && b.top == 0
        check(sameBlock || nextBlock) { "$b does not follow $a" }
    }
}
