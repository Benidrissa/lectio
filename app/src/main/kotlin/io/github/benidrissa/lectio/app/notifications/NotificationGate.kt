package io.github.benidrissa.lectio.app.notifications

import android.content.Context
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import io.github.benidrissa.lectio.model.AudioController
import io.github.benidrissa.lectio.model.AudioRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Why the app asks for the notification permission: the explanation shown first depends on it. [FLUX] has none: the Flux screen
 * has just offered a reminder and the person said yes, so Android's own question comes at once.
 */
internal enum class NotificationReason { REVIEWS, VOICE, FLUX }

/** One question to the person, with what to do once they have answered (whatever the answer). */
internal class NotificationAsk(val reason: NotificationReason, val onAnswered: () -> Unit)

/**
 * The one place that decides when to ask for the notification permission (Android 13 and later).
 *
 * It is asked at a moment that makes sense and with one line of explanation, never at first launch: when the first review cards
 * exist, and before the first playback of the voice, whose media notification needs it. Each is asked once; refusing never blocks
 * anything (the voice plays anyway, the reminders simply do not show). Android does not tell "not asked yet" from "refused", so the
 * answer is remembered here.
 */
internal class NotificationGate(context: Context) {
    private val app = context.applicationContext
    private val prefs by lazy { app.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private val pendingState = MutableStateFlow<NotificationAsk?>(null)

    @Volatile
    private var interfaceAttached = false

    /** The question waiting for an answer, shown by `NotificationPermissionHost`. */
    val pending: StateFlow<NotificationAsk?> get() = pendingState

    /** True when the permission exists on this Android version, is not granted, and the person was never asked. */
    fun isUndecided(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !prefs.getBoolean(KEY_ASKED, false) &&
            !NotificationManagerCompat.from(app).areNotificationsEnabled()

    /** The screen that can show the question is there (the activity is composed) or gone. */
    fun attachInterface() {
        interfaceAttached = true
    }

    fun detachInterface() {
        interfaceAttached = false
        // Nobody is left to answer: carry on as if they had declined, without remembering it as a refusal.
        takePending()?.onAnswered?.invoke()
    }

    /**
     * Asks if it is still undecided, then runs [then]. When there is nothing to ask (older Android, already answered, no screen to
     * ask on), [then] runs at once. Call it on the main thread.
     */
    fun ask(reason: NotificationReason, then: () -> Unit = {}) {
        if (!interfaceAttached || !isUndecided()) {
            then()
            return
        }
        val waiting = pendingState.value
        pendingState.value =
            if (waiting == null) {
                NotificationAsk(reason, then)
            } else {
                // A second request while the first is open: keep the first explanation and run both afterwards.
                NotificationAsk(waiting.reason) {
                    waiting.onAnswered()
                    then()
                }
            }
    }

    private fun takePending(): NotificationAsk? {
        val taken = pendingState.value
        pendingState.value = null
        return taken
    }

    /**
     * Called each time the person has answered the question, whatever asked it: what depends on the permission being undecided
     * (the offer of a reminder on the Flux screen) is read again.
     */
    @Volatile
    var onAnswered: (() -> Unit)? = null

    /** The person answered the question (or dismissed it). It is not asked again. */
    fun answered() {
        prefs.edit().putBoolean(KEY_ASKED, true).apply()
        takePending()?.onAnswered?.invoke()
        onAnswered?.invoke()
    }

    private companion object {
        const val PREFS = "lectio_notifications"
        const val KEY_ASKED = "permission_asked"
    }
}

/**
 * The player of `:core:speech`, with the permission question in front of the first playback. The voice plays whatever the answer.
 * Everything else goes straight to the real player.
 */
internal class GatedAudio(private val inner: AudioController, private val gate: NotificationGate) : AudioController by inner {
    override fun start(request: AudioRequest) {
        gate.ask(NotificationReason.VOICE) { inner.start(request) }
    }
}
