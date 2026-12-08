package io.github.benidrissa.lectio.app.notifications

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.benidrissa.lectio.app.R
import io.github.benidrissa.lectio.app.reminders.ReminderPromise
import io.github.benidrissa.lectio.model.ReviewRepository
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Shows the explanation of [gate]'s pending question, then the system's own question. Place it once, inside the theme.
 * [promise] says what the reminders will send, from the mode the reader chose: the sentence is the one that tells the truth about it.
 */
@Composable
internal fun NotificationPermissionHost(gate: NotificationGate, promise: () -> ReminderPromise = { ReminderPromise.REVIEWS }) {
    val ask by gate.pending.collectAsStateWithLifecycle()
    DisposableEffect(gate) {
        gate.attachInterface()
        onDispose { gate.detachInterface() }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { gate.answered() }
    val current = ask ?: return
    if (current.reason == NotificationReason.FLUX) {
        // The offer of the Flux screen was the explanation: no second one, Android's question at once.
        LaunchedEffect(current) { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        return
    }
    AlertDialog(
        onDismissRequest = { gate.answered() },
        title = { Text(stringResource(R.string.app_permission_notifications_title)) },
        text = {
            Text(
                text =
                    stringResource(
                        when (current.reason) {
                            NotificationReason.REVIEWS, NotificationReason.FLUX -> promiseText(promise())
                            NotificationReason.VOICE -> R.string.app_permission_notifications_voice
                        },
                    ),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TextButton(onClick = { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                Text(stringResource(R.string.app_permission_notifications_allow))
            }
        },
        dismissButton = {
            TextButton(onClick = { gate.answered() }) { Text(stringResource(R.string.app_permission_notifications_later)) }
        },
    )
}

/** The explanation that says what [promise] will send. With nothing to send, nothing is asked, so the old sentence is never seen. */
internal fun promiseText(promise: ReminderPromise): Int =
    when (promise) {
        ReminderPromise.ONCE_A_DAY -> R.string.app_nudge_permission_text_daily
        ReminderPromise.TWICE_A_DAY -> R.string.app_nudge_permission_text
        ReminderPromise.REVIEWS, ReminderPromise.NOTHING -> R.string.app_permission_notifications_reviews
    }

/**
 * Asks for the permission once review cards exist (design: the reminders only make sense then), unless the person switched the
 * reminders off, or chose Flux with no reminder at all: then nothing would be sent. Nothing happens at first launch, when there are
 * no cards. [promise] reads the mode the reader chose, and keeps it for the sentence of the question.
 */
@Composable
internal fun ReviewReminderPrompt(
    gate: NotificationGate,
    reviews: ReviewRepository,
    remindersEnabled: Boolean,
    promise: suspend () -> ReminderPromise = { ReminderPromise.REVIEWS },
) {
    val hasCardsFlow = remember(reviews) { reviews.observeAll().map { it.isNotEmpty() }.distinctUntilChanged() }
    val hasCards by hasCardsFlow.collectAsStateWithLifecycle(initialValue = false)
    LaunchedEffect(hasCards, remindersEnabled) {
        if (hasCards && remindersEnabled && promise() != ReminderPromise.NOTHING) gate.ask(NotificationReason.REVIEWS)
    }
}
