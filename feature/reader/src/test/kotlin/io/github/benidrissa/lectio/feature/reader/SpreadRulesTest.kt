package io.github.benidrissa.lectio.feature.reader

import io.github.benidrissa.lectio.model.TwoPages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpreadRulesTest {
    private fun shows(
        mode: TwoPages,
        width: Float,
        height: Float = 600f,
        landscape: Boolean = true,
        paged: Boolean = true,
        textSize: Float = 16f,
        lineHeight: Float = 24f,
    ) = showsTwoPages(mode, paged, width, height, landscape, textSize, lineHeight)

    @Test
    fun never_shows_one_page_whatever_the_size() {
        assertFalse(shows(TwoPages.NEVER, 1600f, height = 1000f))
    }

    @Test
    fun auto_starts_at_840_dp() {
        assertFalse(shows(TwoPages.AUTO, 839f))
        assertTrue(shows(TwoPages.AUTO, 840f))
        // The orientation does not matter to AUTO: the width decides.
        assertTrue(shows(TwoPages.AUTO, 900f, landscape = false))
        assertFalse(shows(TwoPages.AUTO, 700f, landscape = true))
    }

    @Test
    fun landscape_mode_adds_a_wide_window_in_landscape_from_600_dp() {
        assertTrue(shows(TwoPages.LANDSCAPE, 700f, height = 400f, landscape = true))
        assertFalse(shows(TwoPages.LANDSCAPE, 700f, height = 400f, landscape = false))
        assertTrue(shows(TwoPages.LANDSCAPE, 600f, height = 400f, landscape = true))
        assertFalse(shows(TwoPages.LANDSCAPE, 599f, height = 400f, landscape = true))
        // Wide enough for AUTO: shown in portrait too.
        assertTrue(shows(TwoPages.LANDSCAPE, 840f, landscape = false))
    }

    @Test
    fun free_scrolling_keeps_one_column() {
        assertFalse(shows(TwoPages.AUTO, 1200f, paged = false))
        assertFalse(shows(TwoPages.LANDSCAPE, 1200f, paged = false))
    }

    @Test
    fun a_text_so_large_that_a_page_holds_short_lines_keeps_one_column() {
        // At 840 dp a line is 368 dp wide: 15 times 16 dp (240) fits, 15 times 26 dp (390) does not.
        assertTrue(shows(TwoPages.AUTO, 840f, textSize = 16f))
        assertFalse(shows(TwoPages.AUTO, 840f, textSize = 26f, lineHeight = 36f))
        // The same large text on a much wider reader is fine again.
        assertTrue(shows(TwoPages.AUTO, 1400f, textSize = 26f, lineHeight = 36f))
    }

    @Test
    fun a_window_too_low_for_six_lines_keeps_one_column() {
        // 80 dp stay on screen above and below the pages; six lines of 24 dp need 144 dp more.
        assertTrue(shows(TwoPages.AUTO, 900f, height = 224f))
        assertFalse(shows(TwoPages.AUTO, 900f, height = 223f))
        assertFalse(shows(TwoPages.AUTO, 900f, height = 100f))
    }

    @Test
    fun wide_enough_for_two_pages_looks_at_the_width_only() {
        assertFalse(wideEnoughForTwoPages(TwoPages.NEVER, 5000f, landscape = true))
        assertFalse(wideEnoughForTwoPages(TwoPages.AUTO, 839f, landscape = true))
        assertTrue(wideEnoughForTwoPages(TwoPages.AUTO, 840f, landscape = false))
        assertFalse(wideEnoughForTwoPages(TwoPages.LANDSCAPE, 599f, landscape = true))
        assertTrue(wideEnoughForTwoPages(TwoPages.LANDSCAPE, 600f, landscape = true))
        assertFalse(wideEnoughForTwoPages(TwoPages.LANDSCAPE, 600f, landscape = false))
        assertFalse(wideEnoughForTwoPages(TwoPages.LANDSCAPE, 839f, landscape = false))
        assertTrue(wideEnoughForTwoPages(TwoPages.LANDSCAPE, 840f, landscape = false))
    }

    private fun geometry(
        width: Int,
        insetLeft: Int = 0,
        insetRight: Int = 0,
        outer: Int = 8,
        gutter: Int = 24,
        max: Int = 100_000,
        rightToLeft: Boolean = false,
    ) = spreadGeometry(width, insetLeft, insetRight, outer, gutter, max, rightToLeft)

    @Test
    fun geometry_gives_two_equal_pages_that_fill_the_reader() {
        val g = geometry(1000)
        assertEquals(480, g.pageWidth)
        assertEquals(8, g.firstPageX)
        assertEquals(g.firstPageX + g.pageWidth + 24, g.secondPageX)
        // Same margin on both sides.
        assertEquals(1000 - (g.secondPageX + g.pageWidth), g.firstPageX)
    }

    @Test
    fun geometry_is_capped_by_the_maximum_and_centred() {
        val g = geometry(1000, max = 300)
        assertEquals(300, g.pageWidth)
        assertEquals(g.secondPageX - g.firstPageX, g.pageWidth + 24)
        assertEquals(g.firstPageX, 1000 - (g.secondPageX + g.pageWidth))
    }

    @Test
    fun geometry_stays_within_the_insets() {
        val g = geometry(1000, insetLeft = 50, insetRight = 30)
        assertTrue(g.firstPageX >= 50 + 8)
        assertTrue(g.secondPageX + g.pageWidth <= 1000 - 30 - 8)
        val capped = geometry(1000, insetLeft = 50, insetRight = 30, max = 200)
        assertEquals(200, capped.pageWidth)
        assertTrue(capped.firstPageX >= 58)
        assertTrue(capped.secondPageX + capped.pageWidth <= 962)
    }

    @Test
    fun geometry_puts_the_first_page_on_the_right_for_right_to_left() {
        val ltr = geometry(1000, max = 300)
        val rtl = geometry(1000, max = 300, rightToLeft = true)
        assertEquals(ltr.pageWidth, rtl.pageWidth)
        assertEquals(ltr.secondPageX, rtl.firstPageX)
        assertEquals(ltr.firstPageX, rtl.secondPageX)
        assertTrue(rtl.firstPageX > rtl.secondPageX)
    }

    @Test
    fun geometry_is_never_negative_on_a_tiny_width() {
        for (width in intArrayOf(0, 1, 10, 40, 60)) {
            for (rtl in listOf(false, true)) {
                val g = geometry(width, insetLeft = 5, insetRight = 5, rightToLeft = rtl)
                assertTrue("width $width", g.pageWidth >= 1)
                assertTrue("width $width", g.firstPageX >= 0)
                assertTrue("width $width", g.secondPageX >= 0)
            }
        }
    }

    @Test
    fun tap_zones_are_two_fifths_one_fifth_two_fifths() {
        assertEquals(SpreadTap.PREVIOUS, spreadTap(0f, 1000f, rightToLeft = false))
        assertEquals(SpreadTap.PREVIOUS, spreadTap(399f, 1000f, rightToLeft = false))
        assertEquals(SpreadTap.BARS, spreadTap(401f, 1000f, rightToLeft = false))
        assertEquals(SpreadTap.BARS, spreadTap(500f, 1000f, rightToLeft = false))
        assertEquals(SpreadTap.BARS, spreadTap(599f, 1000f, rightToLeft = false))
        assertEquals(SpreadTap.NEXT, spreadTap(601f, 1000f, rightToLeft = false))
        assertEquals(SpreadTap.NEXT, spreadTap(1000f, 1000f, rightToLeft = false))
    }

    @Test
    fun tap_zones_are_mirrored_for_right_to_left() {
        assertEquals(SpreadTap.NEXT, spreadTap(100f, 1000f, rightToLeft = true))
        assertEquals(SpreadTap.NEXT, spreadTap(399f, 1000f, rightToLeft = true))
        assertEquals(SpreadTap.BARS, spreadTap(500f, 1000f, rightToLeft = true))
        assertEquals(SpreadTap.PREVIOUS, spreadTap(601f, 1000f, rightToLeft = true))
        assertEquals(SpreadTap.PREVIOUS, spreadTap(900f, 1000f, rightToLeft = true))
    }

    @Test
    fun tap_on_a_reader_without_width_shows_the_bars() {
        assertEquals(SpreadTap.BARS, spreadTap(10f, 0f, rightToLeft = false))
        assertEquals(SpreadTap.BARS, spreadTap(10f, -5f, rightToLeft = true))
    }

    @Test
    fun swipe_sideways_follows_the_finger() {
        assertEquals(1, spreadSwipe(-60f, 10f, 50f, rightToLeft = false))
        assertEquals(-1, spreadSwipe(60f, -10f, 50f, rightToLeft = false))
    }

    @Test
    fun swipe_up_is_forward_and_down_is_back() {
        assertEquals(1, spreadSwipe(5f, -60f, 50f, rightToLeft = false))
        assertEquals(-1, spreadSwipe(-5f, 60f, 50f, rightToLeft = false))
    }

    @Test
    fun swipe_needs_the_threshold_along_the_dominant_axis() {
        assertEquals(0, spreadSwipe(-49f, 0f, 50f, rightToLeft = false))
        assertEquals(1, spreadSwipe(-50f, 0f, 50f, rightToLeft = false))
        assertEquals(0, spreadSwipe(0f, 49f, 50f, rightToLeft = false))
        assertEquals(0, spreadSwipe(30f, 40f, 50f, rightToLeft = false))
        assertEquals(0, spreadSwipe(0f, 0f, 50f, rightToLeft = false))
    }

    @Test
    fun swipe_goes_along_the_axis_the_finger_travelled_most() {
        // More vertical than horizontal: the vertical travel decides, even if the horizontal one passes the threshold.
        assertEquals(-1, spreadSwipe(-60f, 100f, 50f, rightToLeft = false))
        assertEquals(1, spreadSwipe(40f, -60f, 50f, rightToLeft = false))
        // More horizontal: a long sideways travel with a little vertical one.
        assertEquals(1, spreadSwipe(-100f, 60f, 50f, rightToLeft = false))
        // A tie goes to the horizontal axis.
        assertEquals(1, spreadSwipe(-60f, 60f, 50f, rightToLeft = false))
    }

    @Test
    fun swipe_is_mirrored_sideways_only_for_right_to_left() {
        assertEquals(1, spreadSwipe(60f, 0f, 50f, rightToLeft = true))
        assertEquals(-1, spreadSwipe(-60f, 0f, 50f, rightToLeft = true))
        assertEquals(1, spreadSwipe(0f, -60f, 50f, rightToLeft = true))
        assertEquals(-1, spreadSwipe(0f, 60f, 50f, rightToLeft = true))
        assertEquals(0, spreadSwipe(20f, 20f, 50f, rightToLeft = true))
    }

    @Test
    fun right_to_left_languages() {
        assertTrue(isRightToLeftLanguage("ar"))
        assertTrue(isRightToLeftLanguage("he-IL"))
        assertTrue(isRightToLeftLanguage("iw"))
        assertTrue(isRightToLeftLanguage("fa"))
        assertTrue(isRightToLeftLanguage("AR"))
        assertTrue(isRightToLeftLanguage("ar_EG"))
        assertTrue(isRightToLeftLanguage(" ar "))
        assertFalse(isRightToLeftLanguage("fr"))
        assertFalse(isRightToLeftLanguage("en-US"))
        assertFalse(isRightToLeftLanguage(""))
    }

    @Test
    fun page_range_shows_the_last_page_only_when_it_differs() {
        assertNull(pageRange(null, null))
        assertEquals(3 to null, pageRange(3, null))
        assertEquals(5 to null, pageRange(null, 5))
        assertEquals(3 to null, pageRange(3, 3))
        assertEquals(3 to 4, pageRange(3, 4))
        assertEquals(4 to null, pageRange(4, 3))
    }

    @Test
    fun char_offset_estimate_follows_the_scroll_and_stays_in_bounds() {
        assertEquals(200, estimateCharOffset(scrollOffset = 400, itemSize = 1000, textLength = 500, slack = 0))
        assertEquals(150, estimateCharOffset(scrollOffset = 400, itemSize = 1000, textLength = 500, slack = 100))
        assertEquals(0, estimateCharOffset(scrollOffset = 50, itemSize = 1000, textLength = 500, slack = 100))
        assertEquals(0, estimateCharOffset(scrollOffset = -30, itemSize = 1000, textLength = 500, slack = 0))
        assertEquals(500, estimateCharOffset(scrollOffset = 5000, itemSize = 1000, textLength = 500, slack = 0))
    }

    @Test
    fun char_offset_estimate_with_zero_sizes_is_zero() {
        assertEquals(0, estimateCharOffset(400, 0, 500, 0))
        assertEquals(0, estimateCharOffset(400, -10, 500, 0))
        assertEquals(0, estimateCharOffset(400, 1000, 0, 0))
    }

    @Test
    fun scroll_offset_estimate_follows_the_character_and_stays_in_bounds() {
        assertEquals(400, estimateScrollOffset(charOffset = 200, itemSize = 1000, textLength = 500, slack = 0))
        assertEquals(300, estimateScrollOffset(charOffset = 200, itemSize = 1000, textLength = 500, slack = 100))
        assertEquals(0, estimateScrollOffset(charOffset = 0, itemSize = 1000, textLength = 500, slack = 100))
        assertEquals(0, estimateScrollOffset(charOffset = 20, itemSize = 1000, textLength = 500, slack = 100))
        assertEquals(1000, estimateScrollOffset(charOffset = 900, itemSize = 1000, textLength = 500, slack = 0))
    }

    @Test
    fun scroll_offset_estimate_with_zero_sizes_is_zero() {
        assertEquals(0, estimateScrollOffset(200, 0, 500, 0))
        assertEquals(0, estimateScrollOffset(200, 1000, 0, 0))
        assertEquals(0, estimateScrollOffset(-5, 1000, 500, 0))
    }

    @Test
    fun a_round_trip_lands_at_or_a_little_before_the_start() {
        for ((itemSize, textLength) in listOf(1000 to 500, 1000 to 3000, 777 to 1234)) {
            for (slack in intArrayOf(0, 40)) {
                var char = 0
                while (char <= textLength) {
                    val scroll = estimateScrollOffset(char, itemSize, textLength, slack)
                    // The reverse takes the slack off again, so it lands before by that much more.
                    val back = estimateCharOffset(scroll, itemSize, textLength, slack)
                    assertTrue("char $char of $textLength in $itemSize slack $slack gave $back", back <= char)
                    if (slack == 0) {
                        val resolution = textLength / itemSize + 2
                        assertTrue("char $char of $textLength in $itemSize gave $back", char - back <= resolution)
                    }
                    char += 37
                }
            }
        }
    }

    @Test
    fun page_rows_count_and_locate_pages() {
        assertEquals(0, pageRowCount(0, 2))
        assertEquals(0, pageRowCount(-3, 2))
        assertEquals(1, pageRowCount(1, 2))
        assertEquals(1, pageRowCount(2, 2))
        assertEquals(3, pageRowCount(5, 2))
        assertEquals(3, pageRowCount(6, 2))
        assertEquals(5, pageRowCount(5, 1))

        assertEquals(0, rowOfPage(0, 2))
        assertEquals(0, rowOfPage(1, 2))
        assertEquals(1, rowOfPage(2, 2))
        assertEquals(2, rowOfPage(5, 2))
        assertEquals(0, rowOfPage(-3, 2))
        assertEquals(4, rowOfPage(4, 1))
        // A row of nothing does not divide by zero.
        assertEquals(3, rowOfPage(3, 0))
    }

    @Test
    fun the_pages_of_a_row_stop_with_the_document() {
        assertEquals(0..1, pagesOfRow(0, 2, 5))
        assertEquals(2..3, pagesOfRow(1, 2, 5))
        assertEquals(4..4, pagesOfRow(2, 2, 5))
        assertEquals(0..0, pagesOfRow(0, 1, 5))
        // Every page belongs to the row that lists it.
        for (page in 0 until 7) {
            assertTrue(page in pagesOfRow(rowOfPage(page, 2), 2, 7))
        }
    }
}
