package io.github.benidrissa.lectio.feature.settings

import io.github.benidrissa.lectio.feed.NudgeThresholds
import io.github.benidrissa.lectio.feed.QuietHours
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The settings show the quiet hours as the reminder planner reads them. This module does not depend on the planner, so the rule is
 * written twice: this test holds the two together.
 */
class FeedQuietHoursTest {
    @Test
    fun `the screen reads a stored quiet window exactly as the reminder planner does`() {
        for (start in 0..23) {
            for (end in 0..23) {
                val planner = QuietHours.clamped(start, end)
                // A window of a whole day has no start and no end to compare; the drop-downs cannot produce one.
                if (planner.allDay) continue
                assertEquals("start $start with end $end", planner.startHour, effectiveQuietStart(start))
                assertEquals("end $end with start $start", planner.endHour, effectiveQuietEnd(end))
            }
        }
    }

    @Test
    fun `the night every reader has is the one of the planner, and the drop-downs can only widen it`() {
        assertEquals(NudgeThresholds.DEFAULT_QUIET_START_HOUR, DEFAULT_QUIET_START)
        assertEquals(NudgeThresholds.DEFAULT_QUIET_END_HOUR, DEFAULT_QUIET_END)
        for (start in QuietStartChoices) {
            for (end in QuietEndChoices) {
                val window = QuietHours.clamped(start, end)
                assertEquals(start, window.startHour)
                assertEquals(end, window.endHour)
            }
        }
        assertEquals(DEFAULT_QUIET_START, QuietStartChoices.max())
        assertEquals(DEFAULT_QUIET_END, QuietEndChoices.min())
    }
}
