package io.github.benidrissa.lectio.feature.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.CloudModel
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.VisualDropdown
import io.github.benidrissa.lectio.ui.VisualOption
import java.util.Locale

/**
 * The sheet of the sentences an AI chooses for the skim mode: what a request would send, the model that chooses, the button, and
 * after it the figures to judge the idea on (how many paragraphs changed, how long, how much). Nothing leaves the phone before the
 * button is touched, and the sheet says each time what will leave.
 */
@Composable
internal fun KeySentencesSheet(
    keys: KeySentencesUi,
    onModel: (CloudModel) -> Unit,
    onAsk: () -> Unit,
    onShown: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SheetPanel(stringResource(R.string.reader_keys_title), onDismiss, modifier) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.reader_keys_what), style = MaterialTheme.typography.bodyLarge)
            val asking = keys.phase == KeyPhase.ASKING
            when (keys.ready) {
                // Being read: it takes an instant, and nothing is offered before it is known.
                null -> Unit
                false -> InfoNote(stringResource(R.string.reader_keys_not_ready), Modifier.testTag("reader_keys_not_ready"))
                true -> {
                    VisualDropdown(
                        label = stringResource(R.string.reader_keys_model),
                        options =
                            listOf(
                                VisualOption(CloudModel.MAIN, Icons.Filled.AutoAwesome, stringResource(R.string.reader_keys_model_main), stringResource(R.string.reader_keys_model_main_note)),
                                VisualOption(CloudModel.SMALL, Icons.Filled.Bolt, stringResource(R.string.reader_keys_model_small), stringResource(R.string.reader_keys_model_small_note)),
                            ),
                        selected = keys.model,
                        onSelect = onModel,
                        modifier = Modifier.testTag("reader_keys_model"),
                        enabled = !asking,
                    )
                    when {
                        asking ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("reader_keys_asking"), verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                                Spacer(Modifier.width(12.dp))
                                Text(stringResource(R.string.reader_keys_asking), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                            }
                        keys.offerBlocks > 0 -> {
                            Text(
                                pluralStringResource(R.plurals.reader_keys_offer, keys.offerBlocks, keys.offerBlocks, keys.offerWords),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("reader_keys_offer"),
                            )
                            if (keys.offerCut) {
                                Text(stringResource(R.string.reader_keys_offer_cut), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Button(onClick = onAsk, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("reader_keys_ask")) {
                                Text(stringResource(R.string.reader_keys_ask))
                            }
                        }
                        else ->
                            Text(
                                stringResource(R.string.reader_keys_nothing),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("reader_keys_nothing"),
                            )
                    }
                }
            }
            if (keys.phase == KeyPhase.FAILED) {
                val why = keys.error.orEmpty()
                InfoNote(
                    if (why.isBlank()) stringResource(R.string.reader_keys_failed) else stringResource(R.string.reader_keys_failed_why, why),
                    Modifier.testTag("reader_keys_failed").semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            val last = keys.last
            if (last != null) KeyFiguresCard(last, keys.spentUsd, keys.requests)
            if (keys.picks.isNotEmpty()) {
                Column {
                    SwitchRow(stringResource(R.string.reader_keys_compare), keys.shown, onShown, "reader_keys_compare")
                    Text(stringResource(R.string.reader_keys_compare_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            InfoNote(stringResource(R.string.reader_keys_note))
            if (keys.picks.isNotEmpty()) {
                Text(stringResource(R.string.reader_keys_note_kept), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** What the last request gave and used, and what the visit has cost so far. */
@Composable
private fun KeyFiguresCard(figures: KeyFigures, spentUsd: Double, requests: Int) {
    Surface(
        Modifier.fillMaxWidth().testTag("reader_keys_figures"),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.reader_keys_result_title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                pluralStringResource(R.plurals.reader_keys_result_asked, figures.asked, figures.asked, figures.answered),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                if (figures.moved == 0) {
                    stringResource(R.string.reader_keys_result_moved_none)
                } else {
                    pluralStringResource(R.plurals.reader_keys_result_moved, figures.moved, figures.moved)
                },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("reader_keys_moved").semantics { liveRegion = LiveRegionMode.Polite },
            )
            Text(
                stringResource(R.string.reader_keys_result_time, formatKeySeconds(figures.millis)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("reader_keys_time"),
            )
            Text(
                figures.costUsd?.let { stringResource(R.string.reader_keys_result_cost, keyUsdText(it)) } ?: stringResource(R.string.reader_keys_result_cost_unknown),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("reader_keys_cost"),
            )
            Text(stringResource(R.string.reader_keys_result_model, figures.model), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (figures.inputTokens != null && figures.outputTokens != null) {
                Text(
                    stringResource(R.string.reader_keys_result_tokens, figures.inputTokens, figures.outputTokens, figures.thinkingTokens ?: 0),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (requests > 0 && spentUsd > 0.0) {
                Text(
                    pluralStringResource(R.plurals.reader_keys_result_total, requests, requests, keyUsdText(spentUsd)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("reader_keys_total"),
                )
            }
        }
    }
}

@Composable
private fun keyUsdText(amount: Double): String = formatKeyUsd(amount) ?: stringResource(R.string.reader_keys_result_cost_below)

/**
 * "0,0041 $" with a non-breaking space: one request for a page costs a fraction of a cent, which two decimals would show as nothing.
 * Null for an amount that four decimals would still show as nothing.
 */
internal fun formatKeyUsd(amount: Double): String? =
    if (amount > 0.0 && amount < 0.00005) null else String.format(Locale.FRANCE, "%.4f", amount.coerceAtLeast(0.0)) + " $"

/** "3,2": seconds with one decimal and a comma. */
internal fun formatKeySeconds(millis: Long): String = String.format(Locale.FRANCE, "%.1f", millis.coerceAtLeast(0) / 1000.0)
