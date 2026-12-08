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
import io.github.benidrissa.lectio.model.ReviewRepository
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Shows the explanation of [gate]'s pending question, then the system's own question. Place it once, inside the theme.
 * [fluxReminders] says whether Flux's reminders replace the review reminder: with them there can be two a day, so the sentence of
 * "one a day at most" is not the one shown.
 */
@Composable
internal fun NotificationPermissionHost(gate: NotificationGate, fluxReminders: () -> Boolean = { false }) {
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
                            NotificationReason.REVIEWS, NotificationReason.FLUX ->
                                if (fluxReminders()) R.string.app_nudge_permission_text else R.string.app_permission_notifications_reviews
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

/**
 * Asks for the permission once review cards exist (design: the reminders only make sense then), unless the person switched the
 * reminders off. Nothing happens at first launch, when there are no cards.
 */
@Composable
internal fun ReviewReminderPrompt(gate: NotificationGate, reviews: ReviewRepository, remindersEnabled: Boolean) {
    val hasCardsFlow = remember(reviews) { reviews.observeAll().map { it.isNotEmpty() }.distinctUntilChanged() }
    val hasCards by hasCardsFlow.collectAsStateWithLifecycle(initialValue = false)
    LaunchedEffect(hasCards, remindersEnabled) {
        if (hasCards && remindersEnabled) gate.ask(NotificationReason.REVIEWS)
    }
}
