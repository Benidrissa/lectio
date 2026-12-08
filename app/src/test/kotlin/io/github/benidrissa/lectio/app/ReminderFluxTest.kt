package io.github.benidrissa.lectio.app

import io.github.benidrissa.lectio.app.reminders.ReminderMemory
import io.github.benidrissa.lectio.app.reminders.ReminderNotifier
import io.github.benidrissa.lectio.app.reminders.ReminderOutcome
import io.github.benidrissa.lectio.app.reminders.ReminderRunner
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.testing.FakeReviews
import io.github.benidrissa.lectio.testing.FakeSettings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** The daily review reminder next to Flux: silent when Flux's own reminders replace it, as before otherwise. */
class ReminderFluxTest {
    private class Notifier : ReminderNotifier {
        val posted = mutableListOf<Int>()
        override fun canPost() = true
        override fun post(dueCount: Int) {
            posted += dueCount
        }
    }

    private class Memory : ReminderMemory {
        override var lastNotifiedDay: Long = Long.MIN_VALUE
    }

    private val notifier = Notifier()
    private val reviews = FakeReviews().also { it.seed(dueAt = 0) }

    private fun runner(flux: suspend () -> Boolean) =
        ReminderRunner(FakeSettings(AppSettings()), reviews, notifier, Memory(), clock = { DAY0 + 12 * HOUR_MS }, zone = { ZoneId.of("UTC") }, fluxReplaces = flux)

    @Test
    fun `it stays silent when Flux replaces it, with cards due and reminders on`() = runTest {
        assertEquals(ReminderOutcome.REPLACED_BY_FLUX, runner { true }.run())
        assertTrue(notifier.posted.isEmpty())
    }

    @Test
    fun `it behaves as before when Flux does not replace it`() = runTest {
        assertEquals(ReminderOutcome.POSTED, runner { false }.run())
        assertEquals(1, notifier.posted.size)
    }
}
