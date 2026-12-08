package io.github.benidrissa.lectio.feature.feed

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.ui.LectioTopBar

/** « Comment ça marche »: what pays, what earns nothing, the day's count, the levels and the caveats. A page of its own with a back arrow. */
@Composable
internal fun HowItWorks(state: FluxState, onBack: () -> Unit, modifier: Modifier = Modifier) {
    BackHandler(onBack = onBack)
    Column(modifier.fillMaxSize().testTag(HowTag)) {
        LectioTopBar(title = stringResource(R.string.flux_how_title), onBack = onBack)
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Section(R.string.flux_how_pays_title) { Body(stringResource(R.string.flux_how_pays)); Body(stringResource(R.string.flux_how_gold)) }
            Section(R.string.flux_how_nothing_title) { Body(stringResource(R.string.flux_how_nothing)) }
            val today = state.answersToday
            val left = state.answersLeftAtFullPay
            if (today != null && left != null) {
                Section(R.string.flux_how_today_title) {
                    val line =
                        if (left > 0) {
                            pluralStringResource(R.plurals.flux_how_today_left, today, today, left)
                        } else {
                            pluralStringResource(R.plurals.flux_how_today_reduced, today, today)
                        }
                    Body(line)
                }
            }
            Section(R.string.flux_how_levels_title) { Body(stringResource(R.string.flux_how_levels)); Body(stringResource(R.string.flux_how_cloze_level)) }
            Section(R.string.flux_how_caveats_title) {
                Body(stringResource(R.string.flux_how_caveat_measure))
                Body(stringResource(R.string.flux_how_caveat_thresholds))
                Body(stringResource(R.string.flux_how_caveat_backup))
            }
            Section(R.string.flux_how_quests_title) { Body(stringResource(R.string.flux_how_quests)); Body(stringResource(R.string.flux_how_quests_pay)) }
            val tutor = LocalFluxTutor.current != null
            Section(R.string.flux_how_pace_title) {
                Body(stringResource(R.string.flux_how_pace))
                // Said only in an app that has a tutor to open.
                if (tutor) Body(stringResource(R.string.flux_how_pace_tutor))
                Body(stringResource(R.string.flux_how_pace_habits))
            }
        }
    }
}

@Composable
private fun Section(title: Int, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        content()
    }
}

@Composable
private fun Body(text: String) = Text(text, style = MaterialTheme.typography.bodyLarge)
