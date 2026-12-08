package io.github.benidrissa.lectio.feature.feed

import androidx.compose.runtime.compositionLocalOf

/**
 * What the app tells the Flux screen about reminders, and what the screen reports back. The screen keeps nothing: the app
 * knows whether a question may be asked, and hands a new instance whenever that changes.
 */
class FluxReminders(
    /** True while a reminder makes sense and the person has not answered yet. */
    val offer: Boolean,
    /** « Oui »: the app asks the system for the notification permission and plans the reminders. */
    val onAccept: () -> Unit,
    /** « Pas maintenant »: the app remembers the date and does not offer again for some days. */
    val onLater: () -> Unit,
    /** True once, after three reminders in a row were left unopened. */
    val askFewer: Boolean = false,
    /** « Moins de rappels »: the app lowers the reminders by one notch. */
    val onFewer: () -> Unit = {},
    /** « Garder »: the app remembers that the question was asked. */
    val onKeep: () -> Unit = {},
)

/** The reminders of the app, provided by [FluxRoute]; null means nothing is ever offered. */
internal val LocalFluxReminders = compositionLocalOf<FluxReminders?> { null }
