package io.github.benidrissa.lectio.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.app.reminders.NudgeMemory
import io.github.benidrissa.lectio.app.reminders.NudgeOfferState
import io.github.benidrissa.lectio.app.reminders.NudgeOffers
import io.github.benidrissa.lectio.app.reminders.NudgePermission
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.NudgeMode
import io.github.benidrissa.lectio.testing.FakeFeedService
import io.github.benidrissa.lectio.testing.FakeSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.IOException

/** The two questions the Flux screen puts about reminders: when they are asked, and what each answer does. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NudgeOffersTest {
    private class Permission(var undecided: Boolean = true) : NudgePermission {
        var requests = 0
        var pending: (() -> Unit)? = null

        override fun undecided() = undecided

        override fun request(then: () -> Unit) {
            requests++
            pending = then
        }

        /** The person answers Android's question: asked once, never undecided again. */
        fun answer() {
            undecided = false
            pending?.invoke()
            pending = null
        }
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val memory = NudgeMemory(context.getSharedPreferences("nudge_offers_test", Context.MODE_PRIVATE).also { it.edit().clear().commit() })
    private val service = FakeFeedService()
    private val settings = FakeSettings()
    private val permission = Permission()
    private var now = DAY0 + 10 * HOUR_MS
    private var replans = 0

    private fun offers(feed: FeedService? = service) =
        NudgeOffers(feed, settings, memory, permission, replan = { replans++ }, clock = { now }, dispatcher = Dispatchers.Unconfined)

    @Test
    fun `a reminder is offered only while the permission is undecided and reminders are wanted`() = runTest {
        val offers = offers()
        assertEquals(NudgeOfferState(), offers.state.value)
        offers.refresh()
        assertTrue(offers.state.value.offer)
        // already allowed, or already refused: nothing to offer
        permission.undecided = false
        offers.refresh()
        assertFalse(offers.state.value.offer)
        permission.undecided = true
        // reminders switched off in the settings, the Flux mode at none, Flux off: nothing to offer
        settings.state.value = settings.state.value.copy(remindersEnabled = false)
        offers.refresh()
        assertFalse(offers.state.value.offer)
        settings.state.value = settings.state.value.copy(remindersEnabled = true)
        service.preferences = EngagementPrefs(nudges = NudgeMode.NONE)
        offers.refresh()
        assertFalse(offers.state.value.offer)
        service.preferences = EngagementPrefs(enabled = false)
        offers.refresh()
        assertFalse(offers.state.value.offer)
    }

    @Test
    fun `nothing is asked without Flux, nor when its preferences cannot be read`() = runTest {
        val none = offers(feed = null)
        none.refresh()
        assertEquals(NudgeOfferState(), none.state.value)
        val unreadable = offers(object : FeedService by service {
            override suspend fun prefs(): EngagementPrefs = throw IOException("unreadable")
        })
        unreadable.refresh()
        assertEquals(NudgeOfferState(), unreadable.state.value)
    }

    @Test
    fun `yes puts the question of Android once, then plans again, and the offer is gone whatever the answer`() = runTest {
        val offers = offers()
        offers.refresh()
        var after: (suspend () -> Unit)? = null
        offers.accept { block -> after = block }
        // hidden at once, before Android has answered
        assertFalse(offers.state.value.offer)
        assertEquals(1, permission.requests)
        assertEquals(0, replans)
        permission.answer()
        after!!.invoke()
        assertEquals(1, replans)
        assertFalse(offers.state.value.offer)
        // the person refused there: the app does not offer again
        offers.refresh()
        assertFalse(offers.state.value.offer)
    }

    @Test
    fun `not now holds the offer off for a week, and a clock set back does not hold it for ever`() = runTest {
        val offers = offers()
        offers.refresh()
        offers.later()
        assertFalse(offers.state.value.offer)
        assertEquals(0, permission.requests)
        now += 6 * 24 * HOUR_MS
        offers.refresh()
        assertFalse(offers.state.value.offer)
        now += 24 * HOUR_MS
        offers.refresh()
        assertTrue(offers.state.value.offer)
        // answered "not now" again, then the clock goes back a year
        offers.later()
        now -= 365 * 24 * HOUR_MS
        offers.refresh()
        assertTrue(offers.state.value.offer)
    }

    @Test
    fun `fewer reminders is asked once after three were ignored, and leaves one a day`() = runTest {
        val offers = offers()
        offers.refresh()
        assertFalse(offers.state.value.askFewer)
        memory.fewerPending = true
        offers.refresh()
        assertTrue(offers.state.value.askFewer)
        offers.fewer()
        assertEquals(NudgeMode.DAILY, service.preferences.nudges)
        assertEquals(1, replans)
        assertFalse(offers.state.value.askFewer)
        assertFalse(memory.fewerPending)
    }

    @Test
    fun `fewer never means none, with one reminder a day the question is not asked`() = runTest {
        service.preferences = EngagementPrefs(nudges = NudgeMode.DAILY)
        memory.fewerPending = true
        val offers = offers()
        offers.refresh()
        assertFalse(offers.state.value.askFewer)
        // Whatever calls it, the answer cannot switch the reminders off: that is "Plus de rappels" and the settings, which say so.
        offers.fewer()
        assertEquals(NudgeMode.DAILY, service.preferences.nudges)
        assertEquals(NudgeMode.DAILY, NudgeOffers.lower(NudgeMode.DAILY_AND_STREAK))
        assertEquals(NudgeMode.DAILY, NudgeOffers.lower(NudgeMode.DAILY))
        assertEquals(NudgeMode.NONE, NudgeOffers.lower(NudgeMode.NONE))
    }

    @Test
    fun `yes on an offer that no longer holds asks nothing, and the card goes`() = runTest {
        val offers = offers()
        offers.refresh()
        assertTrue(offers.state.value.offer)
        // The question of the launch was answered meanwhile (allowed or refused): the permission is no longer undecided.
        permission.undecided = false
        var after: (suspend () -> Unit)? = null
        offers.accept { block -> after = block }
        assertEquals(0, permission.requests)
        assertFalse(offers.state.value.offer)
        after!!.invoke()
        assertEquals(1, replans)
        assertFalse(offers.state.value.offer)
    }

    @Test
    fun `what is asked follows the settings and the permission as soon as it is read again`() = runTest {
        val offers = offers()
        offers.refresh()
        assertTrue(offers.state.value.offer)
        // The reader sets the reminders of Flux to none in the settings: read again, nothing is offered.
        service.preferences = EngagementPrefs(nudges = NudgeMode.NONE)
        offers.refresh()
        assertEquals(NudgeOfferState(), offers.state.value)
        // Back to one a day, and the permission is answered by the question of the launch: read again, nothing is offered.
        service.preferences = EngagementPrefs(nudges = NudgeMode.DAILY)
        offers.refresh()
        assertTrue(offers.state.value.offer)
        permission.undecided = false
        offers.refresh()
        assertFalse(offers.state.value.offer)
    }

    @Test
    fun `keep changes nothing and the question is not asked again`() = runTest {
        val offers = offers()
        memory.fewerPending = true
        offers.refresh()
        offers.keep()
        assertEquals(NudgeMode.DAILY_AND_STREAK, service.preferences.nudges)
        assertEquals(0, replans)
        assertFalse(offers.state.value.askFewer)
        offers.refresh()
        assertFalse(offers.state.value.askFewer)
    }

    @Test
    fun `fewer is not asked while reminders are off, and a write that fails still closes the question`() = runTest {
        memory.fewerPending = true
        service.preferences = EngagementPrefs(nudges = NudgeMode.NONE)
        val off = offers()
        off.refresh()
        assertFalse(off.state.value.askFewer)
        service.preferences = EngagementPrefs()
        val failing = offers(object : FeedService by service {
            override suspend fun updatePrefs(transform: (EngagementPrefs) -> EngagementPrefs) = throw IOException("unwritable")
        })
        failing.refresh()
        assertTrue(failing.state.value.askFewer)
        failing.fewer()
        assertFalse(failing.state.value.askFewer)
        assertNull(memory.offerLaterAt)
    }
}
