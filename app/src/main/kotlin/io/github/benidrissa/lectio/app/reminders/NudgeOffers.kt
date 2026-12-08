package io.github.benidrissa.lectio.app.reminders

import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.NudgeMode
import io.github.benidrissa.lectio.model.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/** What the Flux screen is told: whether to offer a reminder, and whether to ask if there should be fewer. */
internal data class NudgeOfferState(val offer: Boolean = false, val askFewer: Boolean = false)

/** The notification permission, as the offer needs it. The real one is the app's `NotificationGate`; tests bring their own. */
internal interface NudgePermission {
    /** True when the permission exists on this Android, is not granted, and the person was never asked. */
    fun undecided(): Boolean

    /** Puts Android's own question, then runs [then] whatever the answer. Called on the main thread. */
    fun request(then: () -> Unit)
}

/**
 * The two questions the Flux screen puts to the reader about reminders. The screen only shows them and reports the answer: whether
 * to ask, and what an answer does, is decided here.
 *
 * The offer ("Un rappel demain à votre heure ?") is made only while a reminder could not be shown for want of the notification
 * permission and that permission was never asked: reminders on in the settings, a Flux mode other than none. "Oui" puts Android's
 * own question; refused there, nothing is offered again. "Pas maintenant" puts the offer off for [OFFER_AGAIN_AFTER_MS].
 *
 * The other question ("Moins de rappels ?") is asked once after three reminders in a row were ignored, and only in the mode that
 * has something to take away, the one with the reminder of the run of days: "Moins de rappels" then leaves one reminder a day,
 * "Garder" changes nothing. Fewer never means none: with one reminder a day the question is not asked (the planner already
 * spaces the reminders of a reader who ignores them), and stopping them all is the business of "Plus de rappels" and of the
 * settings, which say so.
 *
 * What is asked is read again whenever it can have changed: when the app comes to the front, after each answer, when the
 * notification permission has been answered elsewhere, and when the reminders are changed in the settings.
 */
internal class NudgeOffers(
    private val service: FeedService?,
    private val settings: SettingsRepository,
    private val memory: NudgeMemory,
    private val permission: NudgePermission,
    /** Plans the reminders again; called after an answer that changes what can be shown. */
    private val replan: suspend () -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val mutableState = MutableStateFlow(NudgeOfferState())
    val state: StateFlow<NudgeOfferState> = mutableState

    /** Reads again what to ask. Call it when the app comes to the front and after each answer. Never throws. */
    suspend fun refresh() {
        mutableState.value = withContext(dispatcher) { compute() }
    }

    /**
     * "Oui" to the offer: Android's own question, then the plan again (now that a reminder can be shown, or cannot). Main thread.
     * When the permission has been answered meanwhile (the question of the launch, the settings of the phone), nothing is asked:
     * the card was showing an offer that no longer holds, and it goes.
     */
    fun accept(afterwards: (suspend () -> Unit) -> Unit) {
        mutableState.value = mutableState.value.copy(offer = false)
        if (!permission.undecided()) {
            afterwards {
                replanSoftly()
                refresh()
            }
            return
        }
        permission.request {
            afterwards {
                replanSoftly()
                refresh()
            }
        }
    }

    /** "Pas maintenant": the offer comes back in a week at the earliest. */
    suspend fun later() {
        withContext(dispatcher) { memory.offerLaterAt = clock() }
        refresh()
    }

    /** "Moins de rappels": one reminder a day is left, never none, and the question is not asked again. */
    suspend fun fewer() {
        withContext(dispatcher) {
            memory.fewerPending = false
            try {
                service?.updatePrefs { it.copy(nudges = lower(it.nudges)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The mode stays what it was; the question was asked and is not asked again.
            }
        }
        replanSoftly()
        refresh()
    }

    /** "Garder": nothing changes, and the question is not asked again. */
    suspend fun keep() {
        withContext(dispatcher) { memory.fewerPending = false }
        refresh()
    }

    private suspend fun compute(): NudgeOfferState {
        val service = service ?: return NudgeOfferState()
        return try {
            val prefs = service.prefs()
            val app = settings.current()
            val on = app.remindersEnabled && prefs.enabled && prefs.nudges != NudgeMode.NONE
            val now = clock()
            val putOff = memory.offerLaterAt
            // A moment in the future (the clock was set back) does not hold the offer off for ever.
            val waited = putOff == null || now - putOff >= OFFER_AGAIN_AFTER_MS || putOff > now
            // "Fewer" is asked only where one reminder a day would be left.
            val canBeFewer = prefs.nudges == NudgeMode.DAILY_AND_STREAK
            NudgeOfferState(offer = on && waited && permission.undecided(), askFewer = on && canBeFewer && memory.fewerPending)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            NudgeOfferState()
        }
    }

    private suspend fun replanSoftly() {
        try {
            replan()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The next opening or the daily job plans again.
        }
    }

    companion object {
        /** How long "Pas maintenant" holds the offer off. */
        const val OFFER_AGAIN_AFTER_MS: Long = 7L * 24 * 60 * 60 * 1000

        /** Fewer reminders: the one of the run of days goes, the one of the day stays. Never none. */
        fun lower(mode: NudgeMode): NudgeMode = if (mode == NudgeMode.DAILY_AND_STREAK) NudgeMode.DAILY else mode
    }
}

/** The app's notification gate, as the offer of a reminder uses it. */
internal class GateNudgePermission(private val gate: io.github.benidrissa.lectio.app.notifications.NotificationGate) : NudgePermission {
    override fun undecided(): Boolean = gate.isUndecided()

    override fun request(then: () -> Unit) = gate.ask(io.github.benidrissa.lectio.app.notifications.NotificationReason.FLUX, then)
}
