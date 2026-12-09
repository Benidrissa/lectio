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
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import io.github.benidrissa.lectio.highlight.KeySentences
import io.github.benidrissa.lectio.model.CloudModel
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.VisualDropdown
import io.github.benidrissa.lectio.ui.VisualOption
import java.util.Locale

/**
 * The sheet of the sentences an AI chooses for the skim mode: the switch of the automatic mode, the model that chooses, what a
 * request for the page would send and its button, then the figures to judge the idea on (how many paragraphs changed, how long,
 * how much) and what the document has cost. Nothing leaves the phone before the button is touched or the automatic mode is turned
 * on, and the sheet says what leaves in each case.
 */
@Composable
internal fun KeySentencesSheet(
    keys: KeySentencesUi,
    onModel: (CloudModel) -> Unit,
    onAsk: () -> Unit,
    onShown: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onAuto: (Boolean) -> Unit = {},
    onResume: () -> Unit = {},
    onClear: () -> Unit = {},
) {
    SheetPanel(stringResource(R.string.reader_keys_title), onDismiss, modifier) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.reader_keys_what), style = MaterialTheme.typography.bodyLarge)
            val asking = keys.phase == KeyPhase.ASKING
            // While the key and the agreement are being read (an instant), nothing is offered.
            if (keys.ready == false) InfoNote(stringResource(R.string.reader_keys_not_ready), Modifier.testTag("reader_keys_not_ready"))
            if (keys.ready != null) {
                Column {
                    SwitchRow(stringResource(R.string.reader_keys_auto), keys.auto, onAuto, "reader_keys_auto")
                    Text(
                        stringResource(R.string.reader_keys_auto_hint, formatKeyStep(KeySentences.PAUSE_STEP_USD)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            when (keys.ready) {
                null, false -> Unit
                true -> {
                    // The pause only stops the requests the reader makes by itself: the button below still asks.
                    if (keys.auto && keys.paused) {
                        InfoNote(
                            stringResource(R.string.reader_keys_paused, keyUsdText(keys.spentUsd), formatKeyStep(KeySentences.PAUSE_STEP_USD)),
                            Modifier.testTag("reader_keys_paused").semantics { liveRegion = LiveRegionMode.Polite },
                            icon = Icons.Filled.PauseCircle,
                        )
                        Button(onClick = onResume, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("reader_keys_resume")) {
                            Text(stringResource(R.string.reader_keys_resume))
                        }
                    }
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
                if (keys.failedBilled) {
                    Text(
                        stringResource(R.string.reader_keys_failed_billed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("reader_keys_failed_billed"),
                    )
                }
            }
            // Stopped by a failure, not by a pause (the pause has its own button): the person says when to try again.
            if (keys.auto && keys.held && !keys.paused && keys.ready == true && !asking) {
                Text(stringResource(R.string.reader_keys_held), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = onResume, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("reader_keys_resume_held")) {
                    Text(stringResource(R.string.reader_keys_resume_held))
                }
            }
            val last = keys.last
            if (last != null) KeyFiguresCard(last)
            if (keys.requests > 0) {
                Text(
                    pluralStringResource(R.plurals.reader_keys_result_total, keys.requests, keys.requests, keyUsdText(keys.spentUsd)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("reader_keys_total"),
                )
            }
            if (keys.picks.isNotEmpty()) {
                Column {
                    SwitchRow(stringResource(R.string.reader_keys_compare), keys.shown, onShown, "reader_keys_compare")
                    Text(stringResource(R.string.reader_keys_compare_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            InfoNote(stringResource(R.string.reader_keys_note))
            Text(stringResource(R.string.reader_keys_note_kept), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (keys.asked.isNotEmpty()) KeysClear(enabled = !asking, onClear = onClear)
            Spacer(Modifier.height(8.dp))
        }
    }
}

/**
 * « Effacer les repères de ce document », in two touches: what is erased was paid for, and asking again is paid for again. It is the
 * way to have the same pages chosen by the other model.
 */
@Composable
private fun KeysClear(enabled: Boolean, onClear: () -> Unit) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    if (!confirming) {
        TextButton(onClick = { confirming = true }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp).testTag("reader_keys_clear")) {
            Text(stringResource(R.string.reader_keys_clear))
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.reader_keys_clear_confirm),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("reader_keys_clear_text").semantics { liveRegion = LiveRegionMode.Polite },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        confirming = false
                        onClear()
                    },
                    enabled = enabled,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("reader_keys_clear_yes"),
                ) {
                    Text(stringResource(R.string.reader_keys_clear_yes))
                }
                TextButton(onClick = { confirming = false }, modifier = Modifier.heightIn(min = 48.dp).testTag("reader_keys_clear_no")) {
                    Text(stringResource(R.string.reader_keys_clear_no))
                }
            }
        }
    }
}

/** What the last request gave and used. */
@Composable
private fun KeyFiguresCard(figures: KeyFigures) {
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

/** "1 $": the step of the pause on spending, a whole number of dollars. */
internal fun formatKeyStep(amount: Double): String = String.format(Locale.FRANCE, "%.0f", amount.coerceAtLeast(0.0)) + " $"

/** "3,2": seconds with one decimal and a comma. */
internal fun formatKeySeconds(millis: Long): String = String.format(Locale.FRANCE, "%.1f", millis.coerceAtLeast(0) / 1000.0)
