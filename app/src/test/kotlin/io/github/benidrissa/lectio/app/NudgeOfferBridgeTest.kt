package io.github.benidrissa.lectio.app

import android.app.NotificationManager
import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.app.notifications.NotificationGate
import io.github.benidrissa.lectio.app.notifications.NotificationReason
import io.github.benidrissa.lectio.app.notifications.ReviewReminderPrompt
import io.github.benidrissa.lectio.app.notifications.promiseText
import io.github.benidrissa.lectio.app.reminders.NudgeMemory
import io.github.benidrissa.lectio.app.reminders.NudgeOfferBridge
import io.github.benidrissa.lectio.app.reminders.NudgeOfferState
import io.github.benidrissa.lectio.app.reminders.NudgeOffers
import io.github.benidrissa.lectio.app.reminders.NudgePermission
import io.github.benidrissa.lectio.app.reminders.ReminderPromise
import io.github.benidrissa.lectio.app.reminders.reminderPromise
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.NudgeMode
import io.github.benidrissa.lectio.testing.FakeFeedService
import io.github.benidrissa.lectio.testing.FakeReviews
import io.github.benidrissa.lectio.testing.FakeSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException

/** What the Flux screen is given, and what the question about notifications says and when it is asked. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NudgeOfferBridgeTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val memory = NudgeMemory(context.getSharedPreferences("nudge_bridge_test", Context.MODE_PRIVATE).also { it.edit().clear().commit() })
    private val service = FakeFeedService()
    private val settings = FakeSettings()
    private var now = DAY0 + 10 * HOUR_MS
    private var replans = 0
    private var requests = 0
    private var requestThread: Thread? = null
    private var pending: (() -> Unit)? = null
    private var writes = 0

    private val permission = object : NudgePermission {
        override fun undecided() = true

        override fun request(then: () -> Unit) {
            requests++
            requestThread = Thread.currentThread()
            pending = then
        }
    }

    private val counting = object : FeedService by service {
        override suspend fun updatePrefs(transform: (EngagementPrefs) -> EngagementPrefs) {
            writes++
            service.updatePrefs(transform)
        }
    }

    private val offers = NudgeOffers(counting, settings, memory, permission, replan = { replans++ }, clock = { now }, dispatcher = Dispatchers.Unconfined)
    private val bridge = NudgeOfferBridge(offers, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))

    @Test
    fun `each state gives a new instance whose two questions follow the state`() {
        val none = bridge.remindersFor(NudgeOfferState())
        val offer = bridge.remindersFor(NudgeOfferState(offer = true))
        val fewer = bridge.remindersFor(NudgeOfferState(askFewer = true))
        assertFalse(none.offer)
        assertFalse(none.askFewer)
        assertTrue(offer.offer)
        assertFalse(offer.askFewer)
        assertFalse(fewer.offer)
        assertTrue(fewer.askFewer)
        assertNotSame(bridge.remindersFor(NudgeOfferState()), bridge.remindersFor(NudgeOfferState()))
    }

    @Test
    fun `reading the state again at the front shows the offer, and the answer hides it`() = runTest {
        assertEquals(NudgeOfferState(), bridge.state.value)
        bridge.refresh()
        assertTrue(bridge.state.value.offer)
        bridge.remindersFor(bridge.state.value).onLater()
        assertFalse(bridge.state.value.offer)
        assertEquals(now, memory.offerLaterAt)
    }

    @Test
    fun `yes puts Android's question once, on the thread of the tap, then plans again and reads the state again`() = runTest {
        bridge.refresh()
        val reminders = bridge.remindersFor(bridge.state.value)
        reminders.onAccept()
        assertEquals(1, requests)
        assertEquals(Thread.currentThread(), requestThread)
        assertFalse(bridge.state.value.offer)
        assertEquals(0, replans)
        // Android has answered, whatever the answer.
        pending!!.invoke()
        assertEquals(1, replans)
        assertEquals(1, requests)
    }

    @Test
    fun `not now, fewer and keep each reach the offers once`() = runTest {
        bridge.refresh()
        bridge.remindersFor(bridge.state.value).onLater()
        assertEquals(now, memory.offerLaterAt)

        memory.fewerPending = true
        bridge.refresh()
        assertTrue(bridge.state.value.askFewer)
        bridge.remindersFor(bridge.state.value).onFewer()
        assertEquals(1, writes)
        assertEquals(NudgeMode.DAILY, service.preferences.nudges)
        assertFalse(bridge.state.value.askFewer)
        assertEquals(1, replans)

        memory.fewerPending = true
        bridge.refresh()
        bridge.remindersFor(bridge.state.value).onKeep()
        assertEquals(1, writes)
        assertEquals(NudgeMode.DAILY, service.preferences.nudges)
        assertFalse(memory.fewerPending)
        assertFalse(bridge.state.value.askFewer)
    }

    @Test
    fun `an answer that fails to be carried out does not crash the application`() = runTest {
        memory.fewerPending = true
        bridge.refresh()
        val failing = NudgeOffers(
            object : FeedService by service {
                override suspend fun prefs(): EngagementPrefs = throw IOException("unreadable")
            },
            settings, memory, permission, replan = { throw IOException("cannot plan") }, clock = { now }, dispatcher = Dispatchers.Unconfined,
        )
        val other = NudgeOfferBridge(failing, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        other.remindersFor(NudgeOfferState(offer = true, askFewer = true)).apply { onFewer(); onKeep(); onLater() }
        other.refresh()
        assertEquals(NudgeOfferState(), failing.state.value)
    }

    // ---- what the permission question says ----

    @Test
    fun `the promise is read from the real mode, and the old one stays when Flux is off, absent or unreadable`() = runTest {
        assertEquals(ReminderPromise.TWICE_A_DAY, reminderPromise(service))
        service.preferences = EngagementPrefs(nudges = NudgeMode.DAILY)
        assertEquals(ReminderPromise.ONCE_A_DAY, reminderPromise(service))
        service.preferences = EngagementPrefs(nudges = NudgeMode.NONE)
        assertEquals(ReminderPromise.NOTHING, reminderPromise(service))
        service.preferences = EngagementPrefs(enabled = false, nudges = NudgeMode.NONE)
        assertEquals(ReminderPromise.REVIEWS, reminderPromise(service))
        assertEquals(ReminderPromise.REVIEWS, reminderPromise(null))
        assertEquals(ReminderPromise.REVIEWS, reminderPromise(object : FeedService by service {
            override suspend fun prefs(): EngagementPrefs = throw IOException("unreadable")
        }))
    }

    @Test
    fun `the sentence says once a day, twice a day, or the cards to review`() {
        val daily = context.getString(promiseText(ReminderPromise.ONCE_A_DAY))
        val both = context.getString(promiseText(ReminderPromise.TWICE_A_DAY))
        val reviews = context.getString(promiseText(ReminderPromise.REVIEWS))
        assertTrue(daily, "une fois par jour au plus" in daily && "idées" in daily)
        assertTrue(both, "deux fois par jour au plus" in both)
        assertTrue(reviews, "fiches" in reviews)
        assertFalse(daily.contains("!"))
        assertEquals(3, setOf(daily, both, reviews).size)
    }

    private fun gate(): NotificationGate {
        // Android 13 or later, notifications not allowed, never asked: the question would be put.
        shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        context.getSharedPreferences("lectio_notifications", Context.MODE_PRIVATE).edit().clear().commit()
        return NotificationGate(context).also { it.attachInterface() }
    }

    @Test
    fun `with Flux on and no reminder chosen the review prompt does not ask at all`() {
        val gate = gate()
        val reviews = FakeReviews().also { it.seed() }
        compose.setContent { ReviewReminderPrompt(gate, reviews, remindersEnabled = true, promise = { ReminderPromise.NOTHING }) }
        compose.waitForIdle()
        assertNull(gate.pending.value)
    }

    private fun promptAsks(promise: ReminderPromise) {
        val gate = gate()
        val reviews = FakeReviews().also { it.seed() }
        var read = 0
        compose.setContent { ReviewReminderPrompt(gate, reviews, remindersEnabled = true, promise = { read++; promise }) }
        compose.waitForIdle()
        assertEquals(promise.name, NotificationReason.REVIEWS, gate.pending.value?.reason)
        assertEquals(1, read)
    }

    @Test
    fun `with one a day the review prompt asks`() = promptAsks(ReminderPromise.ONCE_A_DAY)

    @Test
    fun `with two a day the review prompt asks`() = promptAsks(ReminderPromise.TWICE_A_DAY)

    @Test
    fun `with Flux off or unreadable the review prompt asks as it always did`() = promptAsks(ReminderPromise.REVIEWS)
}
