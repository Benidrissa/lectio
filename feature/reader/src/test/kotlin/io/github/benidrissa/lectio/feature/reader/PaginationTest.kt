package io.github.benidrissa.lectio.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class PaginationTest {
    private fun block(height: Int, vararg breaks: Int, heading: Boolean = false) = BlockMeasure(height, breaks, heading)

    /** A paragraph of [lines] lines of [lineHeight] pixels, with [padding] pixels above the first and below the last. */
    private fun paragraph(lines: Int, lineHeight: Int = 20, padding: Int = 6) =
        BlockMeasure(lines * lineHeight + 2 * padding, IntArray(lines - 1) { padding + (it + 1) * lineHeight })

    private fun fill(blocks: List<BlockMeasure>, pageHeight: Int, start: PageCut = PageCut(0)) = fillPage(start, pageHeight, blocks.size) { blocks[it] }

    /** Every page from [start] to the end of the document. */
    private fun allPages(blocks: List<BlockMeasure>, pageHeight: Int, start: PageCut = PageCut(0)): List<PageFill> {
        val pages = ArrayList<PageFill>()
        var from: PageCut? = start
        while (from != null) {
            val page = fill(blocks, pageHeight, from)
            pages.add(page)
            assertTrue("pagination does not end", pages.size <= 100_000)
            from = page.next
        }
        return pages
    }

    // ---- one page ----------------------------------------------------------------------------------------------------------

    @Test
    fun wholeBlocksAreStackedWhileTheyFit() {
        val page = fill(listOf(block(100), block(150), block(200)), pageHeight = 300)
        assertEquals(listOf(PageFragment(0, 0, 100, 0), PageFragment(1, 0, 150, 100)), page.fragments)
        assertEquals(PageCut(2, 0), page.next)
        assertEquals(250, page.usedHeight)
    }

    @Test
    fun aPageThatIsExactlyFullEndsBeforeTheNextBlock() {
        val page = fill(listOf(block(100), block(200), block(50)), pageHeight = 300)
        assertEquals(2, page.fragments.size)
        assertEquals(PageCut(2, 0), page.next)
    }

    @Test
    fun aBlockIsCutAtTheLastBreakThatFits() {
        // 10 lines of 20 px with 6 px of padding: the breaks are at 26, 46, ... 186.
        val page = fill(listOf(block(100), paragraph(10)), pageHeight = 200)
        assertEquals(PageFragment(1, 0, 86, 100), page.fragments[1])
        assertEquals("four lines fit under the first block", PageCut(1, 86), page.next)
    }

    @Test
    fun theNextPageContinuesFromTheCutAndTheBlockEndsThere() {
        val blocks = listOf(block(100), paragraph(10), block(40))
        val second = fill(blocks, pageHeight = 200, start = PageCut(1, 86))
        assertEquals(PageFragment(1, 86, 212, 0), second.fragments[0])
        assertEquals(PageFragment(2, 0, 40, 126), second.fragments[1])
        assertNull(second.next)
    }

    @Test
    fun aBlockThatCannotBeCutWhereItWouldFitMovesToTheNextPage() {
        val picture = block(250)
        val page = fill(listOf(block(100), picture), pageHeight = 300)
        assertEquals(listOf(PageFragment(0, 0, 100, 0)), page.fragments)
        assertEquals(PageCut(1, 0), page.next)
        // Its first break is too far down to fit under the first block: same thing.
        val late = fill(listOf(block(100), block(400, 250, 300)), pageHeight = 300)
        assertEquals(PageCut(1, 0), late.next)
    }

    @Test
    fun aBlockTallerThanAPageIsCutAtThePageHeightWhenThePageIsEmpty() {
        val tall = block(700)
        val pages = allPages(listOf(tall, block(50)), pageHeight = 300)
        assertEquals(listOf(PageFragment(0, 0, 300, 0)), pages[0].fragments)
        assertEquals(listOf(PageFragment(0, 300, 600, 0)), pages[1].fragments)
        assertEquals(listOf(PageFragment(0, 600, 700, 0), PageFragment(1, 0, 50, 100)), pages[2].fragments)
        assertEquals(3, pages.size)
    }

    @Test
    fun aTallBlockPrefersItsOwnBreaksToThePageHeight() {
        val page = fill(listOf(block(700, 280, 560)), pageHeight = 300)
        assertEquals(PageCut(0, 280), page.next)
    }

    @Test
    fun aHeadingIsNotLeftAtTheBottomOfAPage() {
        val heading = block(60, heading = true)
        val blocks = listOf(block(200), heading, block(400))
        val page = fill(blocks, pageHeight = 300)
        assertEquals("the heading goes with its text", listOf(PageFragment(0, 0, 200, 0)), page.fragments)
        assertEquals(PageCut(1, 0), page.next)
        // With one line of the text under it, it stays.
        val withText = fill(listOf(block(200), heading, paragraph(10)), pageHeight = 300)
        assertEquals(3, withText.fragments.size)
        assertEquals(1, withText.next?.block?.minus(1))
    }

    @Test
    fun headingsThatFollowEachOtherMoveTogetherButNeverLeaveAPageEmpty() {
        val heading = block(60, heading = true)
        val two = fill(listOf(block(100), heading, heading, block(400)), pageHeight = 300)
        assertEquals(listOf(PageFragment(0, 0, 100, 0)), two.fragments)
        assertEquals(PageCut(1, 0), two.next)
        val only = fill(listOf(heading, heading, block(400)), pageHeight = 300)
        assertEquals("a page of headings keeps the first one", listOf(PageFragment(0, 0, 60, 0)), only.fragments)
        assertEquals(PageCut(1, 0), only.next)
    }

    @Test
    fun aHeadingAtTheVeryEndOfTheDocumentStays() {
        val page = fill(listOf(block(100), block(60, heading = true)), pageHeight = 300)
        assertEquals(2, page.fragments.size)
        assertNull(page.next)
    }

    @Test
    fun aStartBeyondTheEndOfItsBlockGoesOnWithTheNextBlock() {
        val page = fill(listOf(block(100), block(80)), pageHeight = 300, start = PageCut(0, 500))
        assertEquals(listOf(PageFragment(1, 0, 80, 0)), page.fragments)
    }

    @Test
    fun emptyBlocksTakeNoRoom() {
        val page = fill(listOf(block(0), block(100), block(0), block(100)), pageHeight = 300)
        assertEquals(listOf(PageFragment(1, 0, 100, 0), PageFragment(3, 0, 100, 100)), page.fragments)
        assertNull(page.next)
    }

    @Test
    fun aPageWithoutRoomStillMovesForward() {
        for (height in listOf(0, -40, 1)) {
            val pages = allPages(listOf(paragraph(3), block(30)), pageHeight = height)
            assertTrue(pages.isNotEmpty())
            assertTrue(pages.all { it.fragments.isNotEmpty() })
        }
    }

    // ---- turning pages -----------------------------------------------------------------------------------------------------

    private fun randomDocument(random: Random, size: Int, headings: Boolean): List<BlockMeasure> =
        List(size) {
            when (random.nextInt(10)) {
                0 -> block(random.nextInt(900) + 1)
                1 -> block(0)
                2 -> if (headings) block(40 + random.nextInt(60), heading = true) else paragraph(1 + random.nextInt(4))
                else -> paragraph(1 + random.nextInt(40), lineHeight = 14 + random.nextInt(30), padding = random.nextInt(12))
            }
        }

    @Test
    fun turningForwardShowsEveryPixelOfEveryBlockExactlyOnce() {
        val random = Random(20261207)
        repeat(300) {
            val blocks = randomDocument(random, 1 + random.nextInt(60), headings = true)
            val pageHeight = 120 + random.nextInt(900)
            val pages = allPages(blocks, pageHeight)
            var block = 0
            var top = 0
            for (page in pages) {
                var y = 0
                for (fragment in page.fragments) {
                    while (block < blocks.size && top >= blocks[block].height) {
                        block++
                        top = 0
                    }
                    assertEquals("block order", block, fragment.block)
                    assertEquals("no line twice, none left out", top, fragment.top)
                    assertEquals("fragments are stacked", y, fragment.y)
                    assertTrue(fragment.bottom > fragment.top && fragment.bottom <= blocks[block].height)
                    y += fragment.height
                    top = fragment.bottom
                }
                val forced = page.fragments.size == 1 && page.fragments[0].bottom < blocks[page.fragments[0].block].height &&
                    page.fragments[0].bottom !in blocks[page.fragments[0].block].breaks.toList()
                assertTrue("a page holds what fits", y <= pageHeight || page.fragments.size == 1)
                for (fragment in page.fragments) {
                    val measured = blocks[fragment.block]
                    val cutBelow = fragment.bottom < measured.height
                    if (cutBelow && !forced) assertTrue("cut between lines", fragment.bottom in measured.breaks.toList())
                }
            }
            while (block < blocks.size && top >= blocks[block].height) {
                block++
                top = 0
            }
            assertEquals("the whole document was shown", blocks.size, block)
        }
    }

    @Test
    fun aPageFoundBackwardEndsWhereTheNextOneStarts() {
        val random = Random(42)
        repeat(300) {
            val blocks = randomDocument(random, 2 + random.nextInt(60), headings = false)
            val pageHeight = 120 + random.nextInt(900)
            val starts = allPages(blocks, pageHeight).mapNotNull { it.next }
            for (start in starts) {
                val before = pageStartBefore(start, pageHeight) { blocks[it] }
                assertTrue("going back moves back", before < start)
                val page = fill(blocks, pageHeight, before)
                val next = page.next
                assertTrue("the page found backward reaches the place it was asked to end at", next == null || next >= start)
            }
        }
    }

    @Test
    fun goingBackFromTheStartOfTheDocumentStaysThere() {
        val blocks = listOf(paragraph(5), paragraph(5))
        assertEquals(PageCut(0, 0), pageStartBefore(PageCut(0, 0), 300) { blocks[it] })
        assertEquals(PageCut(0, 0), spreadStartBefore(PageCut(0, 46), 300, 2) { blocks[it] })
    }

    @Test
    fun goingBackCutsBetweenLinesAndFillsThePage() {
        // 30 lines of 20 px, 6 px of padding: breaks at 26, 46, ... 586. A page of 200 px ending at the end of the block (612) can
        // start at 426 at the earliest: the last 9 lines and the padding under them (186 px).
        val blocks = listOf(paragraph(30))
        assertEquals(PageCut(0, 426), pageStartBefore(PageCut(1, 0), 200) { blocks[it] })
        // Ending in the middle of the block, at the break 306: ten lines fit exactly.
        assertEquals(PageCut(0, 106), pageStartBefore(PageCut(0, 306), 200) { blocks[it] })
    }

    @Test
    fun goingBackOverABlockThatCannotBeCutStartsAfterItOrCutsItWhenAlone() {
        val blocks = listOf(block(250), block(100), block(700))
        assertEquals("the picture does not fit above: the page starts after it", PageCut(1, 0), pageStartBefore(PageCut(2, 0), 300) { blocks[it] })
        assertEquals("alone, a tall block is cut at the page height", PageCut(2, 400), pageStartBefore(PageCut(3, 0), 300) { blocks[it] })
    }

    @Test
    fun aSpreadIsTwoPagesOrOneAtTheEnd() {
        val blocks = listOf(paragraph(30), block(50))
        val spread = fillSpread(PageCut(0), 300, blocks.size, 2) { blocks[it] }
        assertEquals(2, spread.size)
        assertEquals(spread[0].next, PageCut(spread[1].fragments[0].block, spread[1].fragments[0].top))
        val last = fillSpread(PageCut(1), 300, blocks.size, 2) { blocks[it] }
        assertEquals(1, last.size)
        assertNull(last[0].next)
    }

    @Test
    fun turningBackASpreadThenForwardNeverSkipsText() {
        val random = Random(7)
        repeat(200) {
            val blocks = randomDocument(random, 2 + random.nextInt(60), headings = true)
            val pageHeight = 120 + random.nextInt(900)
            val pages = allPages(blocks, pageHeight)
            val start = pages[random.nextInt(pages.size)].fragments.first().let { PageCut(it.block, it.top) }
            val before = spreadStartBefore(start, pageHeight, 2) { blocks[it] }
            assertTrue(before <= start)
            if (start > PageCut(0, 0)) assertTrue("going back moves back", before < start)
            // Whatever the spread found backward shows, turning forward from it goes on from where it stops.
            val spread = fillSpread(before, pageHeight, blocks.size, 2) { blocks[it] }
            val first = spread.first().fragments.first()
            assertEquals(before.block.let { b -> generateSequence(b) { it + 1 }.first { blocks[it].height > 0 } }, first.block)
        }
    }
}
