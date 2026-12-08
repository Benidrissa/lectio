package io.github.benidrissa.lectio.feature.feed

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.ui.LocalGraph

internal const val FeedButtonTag: String = "flux-feed-button"
internal const val FeedConfirmTag: String = "flux-feed-confirm"
internal const val FeedCancelTag: String = "flux-feed-cancel"

/**
 * « Créer des défis sur ce que j'ai lu »: turns the part of a document already read into questions, on the person's demand
 * only. Draws nothing when no document has been read. [onFed] is called once when questions were created.
 */
@Composable
internal fun FeedTheFlux(onFed: () -> Unit, modifier: Modifier = Modifier, onOffer: (Boolean?) -> Unit = {}) {
    val graph = LocalGraph.current
    // The question service builds the AI stack: it is asked for through a lambda, never at composition.
    val feeder = remember { FluxFeeder(documents = graph.documents, questions = { graph.questions }) }
    DisposableEffect(feeder) {
        feeder.refresh()
        onDispose { feeder.close() }
    }
    FeedTheFluxContent(feeder, onFed, modifier, onOffer)
}

/**
 * Whether something that was read can still be turned into questions: null while the feeder checks, false when nothing was read
 * or when the last document read gave nothing and no other is left (no button is left), true otherwise.
 */
internal fun offerOf(state: FeederState): Boolean? =
    when (state) {
        FeederState.Checking -> null
        FeederState.NothingToOffer -> false
        is FeederState.Unusable -> state.nextTitle != null
        is FeederState.NothingNew -> state.nextTitle != null
        else -> true
    }

@Composable
internal fun FeedTheFluxContent(feeder: FluxFeeder, onFed: () -> Unit, modifier: Modifier = Modifier, onOffer: (Boolean?) -> Unit = {}) {
    val state by feeder.state.collectAsState()
    val fed by rememberUpdatedState(onFed)
    val current = state
    // Says whether something was read that can be turned into questions (null until the feeder has answered): the empty state
    // words itself after it. The reason line of an unusable document stays, with no invitation beside it.
    val offered = offerOf(current)
    val offer by rememberUpdatedState(onOffer)
    LaunchedEffect(offered) { offer(offered) }
    if (current is FeederState.Done) {
        LaunchedEffect(current) { fed() }
    }
    when (current) {
        FeederState.Checking, FeederState.NothingToOffer -> Unit
        is FeederState.Ready ->
            Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (current.confirming) {
                    Text(stringResource(R.string.flux_feeder_engine_cloud), style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = feeder::confirm, modifier = Modifier.heightIn(min = 48.dp).testTag(FeedConfirmTag)) {
                            Text(stringResource(R.string.flux_feeder_cloud_confirm))
                        }
                        OutlinedButton(onClick = feeder::cancel, modifier = Modifier.heightIn(min = 48.dp).testTag(FeedCancelTag)) {
                            Text(stringResource(R.string.flux_feeder_cancel))
                        }
                    }
                } else {
                    FeedButton(current.title, current.engine, feeder::press)
                }
            }
        is FeederState.Working ->
            Column(
                modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (current.sectionsTotal > 0) {
                    LinearProgressIndicator(progress = { current.sectionsDone.toFloat() / current.sectionsTotal }, modifier = Modifier.fillMaxWidth())
                } else {
                    CircularProgressIndicator()
                }
                Text(stringResource(R.string.flux_feeder_working), style = MaterialTheme.typography.bodyMedium)
            }
        is FeederState.Done ->
            Text(
                pluralStringResource(R.plurals.flux_feeder_done, current.created, current.created),
                modifier = modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium,
            )
        is FeederState.NothingNew ->
            Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.flux_feeder_nothing_new),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium,
                )
                current.nextTitle?.let { FeedButton(it, current.engine, feeder::press) }
            }
        is FeederState.Unusable ->
            Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(if (current.why == FeederState.Why.NO_TEXT) R.string.flux_feeder_no_text else R.string.flux_feeder_missing),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                current.nextTitle?.let { FeedButton(it, current.engine, feeder::press) }
            }
        is FeederState.Failed ->
            Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.flux_feeder_failed),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FeedButton(current.title, current.engine, feeder::press)
            }
    }
}

/** The button, the document it will use and who will write, all visible before the press. */
@Composable
private fun FeedButton(title: String, engine: AiEngineKind?, onPress: () -> Unit) {
    Button(onClick = onPress, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(FeedButtonTag)) {
        Text(stringResource(R.string.flux_feeder_button))
    }
    Text(
        stringResource(R.string.flux_feeder_source, title),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val line =
        when (engine) {
            AiEngineKind.RULES -> R.string.flux_feeder_engine_rules
            AiEngineKind.LOCAL_MODEL -> R.string.flux_feeder_engine_local
            AiEngineKind.CLOUD -> R.string.flux_feeder_engine_cloud
            null -> null
        }
    if (line != null) {
        Text(stringResource(line), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
