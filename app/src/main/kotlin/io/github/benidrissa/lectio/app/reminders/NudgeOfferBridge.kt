package io.github.benidrissa.lectio.app.reminders

import io.github.benidrissa.lectio.feature.feed.FluxReminders
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.NudgeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * What the Flux screen is given of [NudgeOffers]: a new [FluxReminders] for each state, whose functions only report the answer.
 *
 * An answer is carried out in [scope], the application's, and not in a scope that dies with the screen: an answer given just
 * before leaving still counts. The one exception is the question of Android's own permission, which [NudgeOffers.accept] puts
 * through the gate, and the gate wants the main thread: the tap is already there. What follows (planning again, reading the state
 * again) runs in [scope].
 */
internal class NudgeOfferBridge(private val offers: NudgeOffers, private val scope: CoroutineScope) {
    /** What to ask now. The screen reads [remindersFor] of each new value. */
    val state: StateFlow<NudgeOfferState> get() = offers.state

    /** The instance for [state]: a new one each time, since the screen reads `offer` and `askFewer` at each recomposition. */
    fun remindersFor(state: NudgeOfferState): FluxReminders =
        FluxReminders(
            offer = state.offer,
            onAccept = { offers.accept { afterwards -> later { afterwards() } } },
            onLater = { later { offers.later() } },
            askFewer = state.askFewer,
            onFewer = { later { offers.fewer() } },
            onKeep = { later { offers.keep() } },
        )

    /** Reads again what to ask: when the app comes to the front. */
    fun refresh() = later { offers.refresh() }

    private fun later(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The next opening reads the state again.
            }
        }
    }
}

/** What the notification permission question says the reminders will send, from what the reader chose. */
internal enum class ReminderPromise {
    /** The review reminder (Flux off, absent or unreadable): one a day at most, for the cards to review. */
    REVIEWS,

    /** Flux on, mode none: nothing is sent, so nothing is asked. */
    NOTHING,

    /** Flux on, "one a day". */
    ONCE_A_DAY,

    /** Flux on, "one a day and the run of days". */
    TWICE_A_DAY,
}

/** The promise of the reminders as the real preferences read, or [ReminderPromise.REVIEWS] when Flux is off, absent or unreadable. */
internal suspend fun reminderPromise(service: FeedService?): ReminderPromise =
    try {
        val prefs = service?.prefs()
        when {
            prefs == null || !prefs.enabled -> ReminderPromise.REVIEWS
            prefs.nudges == NudgeMode.NONE -> ReminderPromise.NOTHING
            prefs.nudges == NudgeMode.DAILY -> ReminderPromise.ONCE_A_DAY
            else -> ReminderPromise.TWICE_A_DAY
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        ReminderPromise.REVIEWS
    }
