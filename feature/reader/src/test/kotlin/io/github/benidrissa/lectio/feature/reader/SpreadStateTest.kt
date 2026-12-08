package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.text.TextRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A block as the layout knows it, with the size of what it holds ([extent]: characters of a text, pixels of a block without lines). */
private abstract class SpreadStateTestBlock : MeasuredBlock {
    abstract val extent: Int
}

/**
 * A paragraph: [padTop] pixels, then [lineCount] lines of [lineHeight] pixels holding [perLine] characters each (the last may hold
 * fewer, so [length] characters in all), then [padBottom] pixels. Consistent with MeasuredSlot of Spread.kt: the first line starts
 * at the top of the block, line n at padTop + n * lineHeight, a cut falls between two lines.
 */
private class SpreadStateTestText(
    val length: Int,
    val perLine: Int,
    heading: Boolean = false,
    val lineHeight: Int = 20,
    val padTop: Int = 6,
    padBottom: Int = 10,
) : SpreadStateTestBlock() {
    val lineCount = if (length <= 0) 0 else (length + perLine - 1) / perLine
    val height = padTop + lineCount * lineHeight + padBottom
    override val extent get() = length
    override val measure = BlockMeasure(height, IntArray((lineCount - 1).coerceAtLeast(0)) { padTop + (it + 1) * lineHeight }, heading)

    private fun lineTop(line: Int) = if (line <= 0) 0 else padTop + line * lineHeight

    private fun lineOf(offset: Int) = (offset.coerceIn(0, length) / perLine).coerceAtMost(lineCount - 1)

    override fun topOf(offset: Int): Int = lineTop(lineOf(offset)).coerceIn(0, (height - 1).coerceAtLeast(0))

    override fun offsetAt(top: Int): Int {
        if (top <= 0) return 0
        for (line in 1 until lineCount) {
            if (lineTop(line) >= top) return line * perLine
        }
        return length
    }

    override fun bounds(range: TextRange): IntRange? {
        val start = range.min.coerceIn(0, length)
        val end = range.max.coerceIn(start, length)
        val first = lineOf(start)
        val last = lineOf(maxOf(start, end - 1))
        return (padTop + first * lineHeight)..(padTop + (last + 1) * lineHeight)
    }
}

/** A block without lines (a picture, the end card, an empty block of height 0): offsets are pixels. */
private class SpreadStateTestPixels(val height: Int) : SpreadStateTestBlock() {
    override val extent get() = height
    override val measure = BlockMeasure(height)

    override fun topOf(offset: Int): Int = offset.coerceIn(0, (height - 1).coerceAtLeast(0))

    override fun offsetAt(top: Int): Int = top.coerceAtLeast(0)

    override fun bounds(range: TextRange): IntRange? = null
}

class SpreadStateTest {
    private val pageHeight = 300

    private fun textLength(index: Int) = 60 + (index * 53) % 240

    /** Paragraphs of 60 to 299 characters, a heading every seventh block (no heading when [headings] is false). */
    private fun textDocument(count: Int = 40, perLine: Int = 30, headings: Boolean = true): List<SpreadStateTestBlock> =
        List(count) { i -> if (headings && i % 7 == 0) SpreadStateTestText(20, perLine, heading = true) else SpreadStateTestText(textLength(i), perLine) }

    /** Paragraphs, headings, pictures (some taller than a page) and empty blocks. */
    private fun mixedDocument(count: Int = 40): List<SpreadStateTestBlock> =
        List(count) { i ->
            when {
                i % 11 == 5 -> SpreadStateTestPixels(0)
                i % 5 == 3 -> SpreadStateTestPixels(100 + (i * 61) % 260)
                i % 7 == 0 -> SpreadStateTestText(20, 30, heading = true)
                else -> SpreadStateTestText(textLength(i), 30)
            }
        }

    private fun show(
        state: SpreadState,
        blocks: List<SpreadStateTestBlock>,
        height: Int = pageHeight,
        key: Any? = "layout",
        blockCount: Int = blocks.size,
    ): SpreadResult {
        state.layout(height, blockCount, key) { blocks[it] }
        return checkNotNull(state.result)
    }

    /** Every spread from the one on screen to the end of the document, turning forward. */
    private fun walk(state: SpreadState, blocks: List<SpreadStateTestBlock>, height: Int = pageHeight): List<SpreadResult> {
        val spreads = ArrayList<SpreadResult>()
        spreads.add(show(state, blocks, height))
        while (state.next()) {
            spreads.add(show(state, blocks, height))
            assertTrue("the walk does not end", spreads.size < 2000)
        }
        return spreads
    }

    @Test
    fun the_first_layout_starts_at_the_initial_anchor() {
        val blocks = textDocument()
        assertEquals(SpreadAnchor(0, 0), show(SpreadState(SpreadAnchor(0, 0)), blocks).start)

        // An anchor inside a line starts at the line that holds the character (block 9 has ten lines of 30 characters).
        val inside = show(SpreadState(SpreadAnchor(9, 95)), blocks)
        assertEquals(SpreadAnchor(9, 90), inside.start)
        assertEquals(9, inside.firstBlock)
        assertEquals(9, inside.fragments.first().block)
        assertEquals(0, inside.fragments.first().page)

        // An anchor past the last block starts at the last block.
        val clamped = SpreadState(SpreadAnchor(0, 0))
        show(clamped, blocks)
        clamped.jumpTo(SpreadAnchor(999, 0))
        assertEquals(SpreadAnchor(blocks.size - 1, 0), show(clamped, blocks).start)
    }

    @Test
    fun every_spread_starts_where_the_previous_one_ended_down_to_the_end_of_the_document() {
        val blocks = mixedDocument()
        val state = SpreadState(SpreadAnchor(0, 0))
        val spreads = walk(state, blocks)
        assertTrue(spreads.size > 3)
        for (i in 1 until spreads.size) {
            assertEquals("spread $i", spreads[i - 1].end, spreads[i].start)
            assertNotNull(spreads[i - 1].end)
        }
        assertNull(spreads.last().end)
        assertFalse(state.next())
        // Nothing moved by the refused turn.
        assertEquals(spreads.last(), show(state, blocks))
        assertNull(state.result!!.end)
    }

    @Test
    fun walking_forward_shows_every_character_of_every_block_exactly_once() {
        // One pseudo-block more than the document: the end card.
        val blocks = mixedDocument() + SpreadStateTestPixels(100)
        val state = SpreadState(SpreadAnchor(0, 0))
        val spreads = walk(state, blocks)
        val seen = HashMap<Int, ArrayList<SpreadFragment>>()
        for (spread in spreads) {
            for (fragment in spread.fragments) seen.getOrPut(fragment.block) { ArrayList() }.add(fragment)
            // Reading order: the first page, then the second.
            assertEquals(spread.fragments.map { it.page }, spread.fragments.map { it.page }.sorted())
        }
        for ((index, block) in blocks.withIndex()) {
            val fragments = seen[index].orEmpty()
            if (block.extent == 0) {
                assertTrue("block $index is empty", fragments.isEmpty())
                continue
            }
            assertEquals("block $index starts at its beginning", 0, fragments.first().startOffset)
            for (i in 1 until fragments.size) {
                assertEquals("block $index piece $i continues where the last stopped", fragments[i - 1].endOffset, fragments[i].startOffset)
            }
            assertEquals("block $index ends at its end", block.extent, fragments.last().endOffset)
            for (fragment in fragments) assertTrue("block $index has no empty piece", fragment.endOffset > fragment.startOffset)
        }
        // The end card is on the last spread, whole.
        val card = blocks.size - 1
        assertTrue(spreads.last().fragments.any { it.block == card })
        assertEquals(card, spreads.last().lastBlock)
        assertNull(spreads.last().end)
    }

    @Test
    fun turning_back_shows_exactly_the_same_spreads_again() {
        val blocks = textDocument()
        val state = SpreadState(SpreadAnchor(0, 0))
        val forward = walk(state, blocks)
        assertTrue(forward.size > 3)
        for (i in forward.size - 2 downTo 0) {
            assertTrue(state.previous())
            assertEquals("spread $i", forward[i], show(state, blocks))
        }
        // At the start of the document there is nowhere to go.
        assertFalse(state.previous())
        assertEquals(forward[0], show(state, blocks))
        assertEquals(SpreadAnchor(0, 0), state.result!!.start)
    }

    @Test
    fun turning_back_after_a_jump_fills_two_pages_backward() {
        val blocks = textDocument(headings = false)
        val forward = walk(SpreadState(SpreadAnchor(0, 0)), blocks)
        val old = forward[3].start

        val state = SpreadState(SpreadAnchor(0, 0))
        show(state, blocks)
        state.jumpTo(old)
        assertEquals(old, show(state, blocks).start)

        assertTrue(state.previous())
        val before = show(state, blocks)
        assertTrue("starts before ${old}: ${before.start}", before.start < old)
        assertNotNull(before.end)
        assertTrue("reaches up to $old: ${before.end}", before.end!! >= old)
        // It is the layout of a spread like another one: its end is where the next spread starts.
        assertTrue(state.next())
        assertEquals(before.end, show(state, blocks).start)
    }

    @Test
    fun a_range_already_on_the_spread_changes_nothing() {
        val blocks = textDocument()
        val state = SpreadState(SpreadAnchor(0, 0))
        val shown = show(state, blocks)

        state.ensureVisible(0, TextRange(0, 5))
        assertEquals(shown, show(state, blocks))

        // The first line of the last piece of the spread, which may be on the second page.
        val last = shown.fragments.last()
        state.ensureVisible(last.block, TextRange(last.startOffset, last.startOffset + 1))
        assertEquals(shown, show(state, blocks))
        assertFalse(state.previous())
    }

    @Test
    fun a_range_further_on_starts_the_spread_at_its_line_and_the_way_back_is_kept() {
        val blocks = textDocument(headings = false)
        val state = SpreadState(SpreadAnchor(0, 0))
        val left = show(state, blocks)
        val target = (15 until blocks.size).first { (blocks[it] as SpreadStateTestText).lineCount >= 5 }
        assertTrue(target > left.lastBlock)

        // Characters 92 and 93 are on the fourth line (90 to 119).
        state.ensureVisible(target, TextRange(92, 94))
        val moved = show(state, blocks)
        assertEquals(SpreadAnchor(target, 90), moved.start)
        assertEquals(target, moved.fragments.first().block)
        assertEquals(90, moved.fragments.first().startOffset)

        assertTrue(state.previous())
        assertEquals(left, show(state, blocks))
    }

    @Test
    fun a_range_before_the_spread_starts_the_spread_at_its_line() {
        val blocks = textDocument(headings = false)
        val state = SpreadState(SpreadAnchor(0, 0))
        show(state, blocks)
        val far = (15 until blocks.size).first { (blocks[it] as SpreadStateTestText).lineCount >= 5 }
        state.jumpTo(SpreadAnchor(far, 0))
        assertEquals(SpreadAnchor(far, 0), show(state, blocks).start)

        // Block 2 has six lines: characters 61 to 64 are on its third line (60 to 89).
        state.ensureVisible(2, TextRange(61, 65))
        val moved = show(state, blocks)
        assertEquals(SpreadAnchor(2, 60), moved.start)

        // No history was kept going backward: turning back fills backward from here.
        assertTrue(state.previous())
        val before = show(state, blocks)
        assertTrue(before.start < moved.start)
        assertTrue(before.end!! >= moved.start)
    }

    @Test
    fun a_range_in_a_block_without_lines_shows_the_block_from_its_top() {
        // Block 20 is a table 260 pixels tall: a search match at its character 180 says nothing about pixels.
        val blocks = textDocument(headings = false).toMutableList<SpreadStateTestBlock>()
        blocks[20] = SpreadStateTestPixels(260)
        val state = SpreadState(SpreadAnchor(0, 0))
        val first = show(state, blocks)
        assertTrue(first.lastBlock < 20)

        state.ensureVisible(20, TextRange(180, 185))
        val moved = show(state, blocks)
        assertEquals("the table starts the spread, whole", SpreadAnchor(20, 0), moved.start)
        assertEquals(SpreadFragment(0, 20, 0, 260, 0, 260), moved.fragments.first())

        // Once the table is on the spread, another match in it moves nothing.
        state.ensureVisible(20, TextRange(40, 45))
        assertEquals(moved, show(state, blocks))
    }

    @Test
    fun a_change_of_the_layout_key_drops_the_history() {
        val blocks = textDocument(headings = false)
        val state = SpreadState(SpreadAnchor(0, 0))
        val first = show(state, blocks)
        assertTrue(state.next())
        val second = show(state, blocks)
        assertTrue(state.next())
        val third = show(state, blocks)
        assertTrue(first.start < second.start && second.start < third.start)

        // Pages half as high: the starts of the spreads left behind are no longer pages of this layout.
        val narrow = show(state, blocks, height = pageHeight / 2, key = "narrow")
        assertEquals(third.start, narrow.start)
        assertTrue(state.previous())
        val back = show(state, blocks, height = pageHeight / 2, key = "narrow")

        val fresh = SpreadState(SpreadAnchor(0, 0))
        show(fresh, blocks, height = pageHeight / 2, key = "narrow")
        fresh.jumpTo(narrow.start)
        show(fresh, blocks, height = pageHeight / 2, key = "narrow")
        assertTrue(fresh.previous())
        val expected = show(fresh, blocks, height = pageHeight / 2, key = "narrow")

        assertEquals(expected, back)
        assertTrue("not the old spread: ${back.start}", back.start > second.start)
    }

    @Test
    fun the_same_anchor_starts_at_its_line_when_the_lines_have_another_length() {
        val portrait = textDocument(perLine = 30)
        val landscape = textDocument(perLine = 12)
        // Block 9 has 297 characters.
        val anchor = SpreadAnchor(9, 95)

        val before = show(SpreadState(anchor), portrait)
        assertEquals(SpreadAnchor(9, 90), before.start)

        // The place is saved as the start the layout reported, then restored with lines of 12 characters.
        val after = show(SpreadState(before.start), landscape)
        assertEquals(SpreadAnchor(9, 84), after.start)
        assertTrue(after.start.offset <= before.start.offset && before.start.offset < after.start.offset + 12)

        // The original character is on the first line, whatever the line length.
        val direct = show(SpreadState(anchor), landscape)
        assertEquals(SpreadAnchor(9, 84), direct.start)
        assertTrue(direct.start.offset <= 95 && 95 < direct.start.offset + 12)
    }

    @Test
    fun a_document_shorter_than_one_page_fills_one_page() {
        val blocks = listOf(SpreadStateTestText(60, 30), SpreadStateTestText(60, 30))
        val state = SpreadState(SpreadAnchor(0, 0))
        val shown = show(state, blocks)
        assertEquals(2, shown.fragments.size)
        assertTrue(shown.fragments.all { it.page == 0 })
        assertEquals(listOf(0 to 60, 0 to 60), shown.fragments.map { it.startOffset to it.endOffset })
        assertNull(shown.end)
        assertEquals(0, shown.firstBlock)
        assertEquals(1, shown.lastBlock)
        assertFalse(state.next())
        assertFalse(state.previous())
        assertEquals(shown, show(state, blocks))
        assertTrue(state.isOnScreen(0) && state.isOnScreen(1) && !state.isOnScreen(2))
    }

    @Test
    fun blocks_of_height_zero_are_never_shown() {
        val blocks =
            listOf(
                SpreadStateTestPixels(0),
                SpreadStateTestPixels(0),
                SpreadStateTestText(100, 30),
                SpreadStateTestPixels(0),
                SpreadStateTestText(100, 30),
                SpreadStateTestPixels(0),
            )
        val state = SpreadState(SpreadAnchor(0, 0))
        val shown = show(state, blocks)
        assertEquals(SpreadAnchor(2, 0), shown.start)
        assertEquals(2, shown.firstBlock)
        assertEquals(4, shown.lastBlock)
        assertEquals(listOf(2, 4), shown.fragments.map { it.block })
        assertNull(shown.end)

        // Many empty blocks between two paragraphs, on small pages: turning forward still reaches the end.
        val gaps = ArrayList<SpreadStateTestBlock>()
        repeat(10) {
            gaps.add(SpreadStateTestText(150, 30))
            repeat(5) { gaps.add(SpreadStateTestPixels(0)) }
        }
        val spreads = walk(SpreadState(SpreadAnchor(0, 0)), gaps, height = 100)
        assertNull(spreads.last().end)
        assertEquals(gaps.indices.filter { gaps[it].extent > 0 }.toSet(), spreads.flatMap { s -> s.fragments.map { it.block } }.toSet())
    }
}
