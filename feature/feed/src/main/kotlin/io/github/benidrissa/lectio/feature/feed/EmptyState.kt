package io.github.benidrissa.lectio.feature.feed

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** The end of the feed for today, or the first launch with nothing to ask yet. Always says the true supply when it is known. */
@Composable
internal fun EmptyState(state: FluxState, vm: FluxViewModel, onOpenLibrary: () -> Unit, onOpenDocument: (String) -> Unit, modifier: Modifier = Modifier) {
    val appointment = if (state.neverAny) null else nextAppointmentText(state.appointmentAt, state.appointmentCount)
    val supply = state.supply
    // True when a document was read: the button « Créer des défis » is then offered, and it is the way forward when nothing exists.
    // Null until the feeder has answered: no sentence and no button are drawn before, so that nothing changes under the thumb.
    var offered by remember { mutableStateOf<Boolean?>(null) }
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag(EmptyTag),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (state.neverAny) {
            offered?.let { Text(stringResource(if (it) R.string.flux_end_never_read else R.string.flux_end_never), style = MaterialTheme.typography.titleLarge) }
        } else {
            Text(stringResource(R.string.flux_end_title), style = MaterialTheme.typography.titleLarge)
            if (appointment != null) Text(stringResource(R.string.flux_with_period, appointment), style = MaterialTheme.typography.bodyLarge)
        }
        if (state.neutralDay) Text(stringResource(R.string.flux_neutral_day), style = MaterialTheme.typography.bodyLarge)
        val quests = state.quests
        if (quests != null && !state.prefs.sober && !state.neverAny) QuestsBlock(quests, startOpen = true)
        if (supply != null) {
            Text(
                stringResource(R.string.flux_supply, supply.total, supply.cards, supply.questions, supply.recallIdeas),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // Draws nothing when no document has been read; when it feeds the flux, a new run loads at once.
        FeedTheFlux(onFed = vm::fed, onOffer = { offered = it })
        val lastDocument = state.lastDocumentId
        if (lastDocument != null) {
            val resume = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(ResumeTag)
            // Only one filled button: with nothing in the flux the way forward is to create challenges.
            if (state.neverAny && offered == true) {
                OutlinedButton(onClick = { onOpenDocument(lastDocument) }, modifier = resume) { Text(stringResource(R.string.flux_resume)) }
            } else {
                Button(onClick = { onOpenDocument(lastDocument) }, modifier = resume) { Text(stringResource(R.string.flux_resume)) }
            }
        }
        OutlinedButton(onClick = onOpenLibrary, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(LibraryTag)) {
            Text(stringResource(R.string.flux_open_library))
        }
        // The feed never locks: after « Terminer » the person can still ask for more.
        if (!state.neverAny) {
            TextButton(onClick = vm::anotherRun, enabled = !state.busy, modifier = Modifier.heightIn(min = 48.dp).testTag(MoreTag)) {
                Text(stringResource(R.string.flux_more), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** « Flux est désactivé » and the way back. */
@Composable
internal fun DisabledBody(busy: Boolean, onEnable: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp).testTag(DisabledTag),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.flux_disabled), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Button(onClick = onEnable, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp).testTag(EnableTag)) {
            Text(stringResource(R.string.flux_enable))
        }
    }
}

/** « Flux est indisponible » and the library; [onRetry] adds « Réessayer » when the screen can try again. */
@Composable
internal fun UnavailableBody(onOpenLibrary: () -> Unit, onRetry: (() -> Unit)?, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp).testTag(FluxUnavailableTag),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.flux_unavailable), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Button(onClick = onOpenLibrary, modifier = Modifier.heightIn(min = 48.dp).testTag(LibraryTag)) {
            Text(stringResource(R.string.flux_open_library))
        }
        if (onRetry != null) {
            OutlinedButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp).testTag(RetryTag)) {
                Text(stringResource(R.string.flux_retry))
            }
        }
    }
}

@Composable
internal fun LoadingBody(modifier: Modifier = Modifier) {
    val description = stringResource(R.string.flux_loading)
    Column(
        modifier = modifier.fillMaxSize().testTag(LoadingTag),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(modifier = Modifier.semantics { contentDescription = description })
    }
}
