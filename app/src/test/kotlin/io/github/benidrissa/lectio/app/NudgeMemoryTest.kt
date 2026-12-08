package io.github.benidrissa.lectio.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.app.reminders.NudgeMemory
import io.github.benidrissa.lectio.feed.NudgeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NudgeMemoryTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("nudge_memory_test", Context.MODE_PRIVATE)
    private val memory = NudgeMemory(prefs.also { it.edit().clear().commit() })
    private val now = DAY0 + 12 * HOUR_MS
    private val month = NudgeMemory.MONTH_MS

    @Test
    fun `what was recorded is read back`() {
        memory.recordShown(NudgeKind.APPOINTMENT, now - HOUR_MS)
        memory.recordOpen(now - 2 * HOUR_MS)
        memory.recordAttempt(NudgeKind.STREAK_IN_DANGER, 20_000, now - HOUR_MS)
        memory.skippedDay = 20_000
        memory.markCounted(listOf(now - HOUR_MS), now)
        val history = memory.history(now)
        assertEquals(listOf(NudgeKind.APPOINTMENT), history.shown.map { it.kind })
        assertEquals(now - 2 * HOUR_MS, history.lastOpenAt)
        assertEquals(20_000L, history.skippedDay)
        assertEquals(setOf(NudgeKind.STREAK_IN_DANGER to 20_000L), memory.attempted(now))
        assertEquals(setOf(now - HOUR_MS), memory.counted(now))
    }

    @Test
    fun `what is older than a month is forgotten`() {
        memory.recordShown(NudgeKind.APPOINTMENT, now - month - HOUR_MS)
        memory.recordShown(NudgeKind.FADING, now - HOUR_MS)
        memory.recordOpen(now - month - HOUR_MS)
        memory.recordAttempt(NudgeKind.APPOINTMENT, 1, now - month - HOUR_MS)
        assertEquals(listOf(NudgeKind.FADING), memory.shown(now).map { it.kind })
        assertTrue(memory.opens(now).isEmpty())
        assertNull(memory.history(now).lastOpenAt)
        assertTrue(memory.attempted(now).isEmpty())
    }

    @Test
    fun `a damaged value reads as empty and never throws`() {
        prefs.edit().putString("shown", "garbage;APPOINTMENT,x;NOPE,1;APPOINTMENT,${now - HOUR_MS}").commit()
        prefs.edit().putString("opens", "a;b;;${now - HOUR_MS}").commit()
        prefs.edit().putString("skipped_day", "tomorrow").commit()
        prefs.edit().putInt("attempted", 7).commit()
        prefs.edit().putBoolean("counted", true).commit()
        assertEquals(listOf(NudgeKind.APPOINTMENT), memory.shown(now).map { it.kind })
        assertEquals(listOf(now - HOUR_MS), memory.opens(now))
        assertNull(memory.skippedDay)
        assertTrue(memory.attempted(now).isEmpty())
        assertTrue(memory.counted(now).isEmpty())
        // And it can be written over.
        memory.recordAttempt(NudgeKind.RETURN, 5, now)
        assertEquals(setOf(NudgeKind.RETURN to 5L), memory.attempted(now))
    }
}
