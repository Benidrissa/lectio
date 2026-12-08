package io.github.benidrissa.lectio.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Paid
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.compose.foundation.layout.heightIn
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.EnglishVariant
import io.github.benidrissa.lectio.model.TranslationSettings
import io.github.benidrissa.lectio.ui.LocalGraph
import io.github.benidrissa.lectio.ui.VisualDropdown
import io.github.benidrissa.lectio.ui.VisualOption

internal const val TranslationEngineTag = "translation-engine"
internal const val TranslationEngineStateTag = "translation-engine-state"
internal const val TranslationEngineMeanwhileTag = "translation-engine-meanwhile"
internal const val TranslationOpenAiTag = "translation-open-ai"
internal const val TranslationAheadTag = "translation-ahead"
internal const val TranslationEnglishTag = "translation-english"
internal const val TranslationSpendingTag = "translation-spending"
internal const val TranslationStoredTag = "translation-stored"
internal const val TranslationClearTag = "translation-clear"
internal const val TranslationClearConfirmTag = "translation-clear-confirm"

/** The settings the page changes. */
internal data class TranslationActions(
    val onChange: ((AppSettings) -> AppSettings) -> Unit,
    val onOpenAi: () -> Unit,
    val onAskClear: () -> Unit,
    val onDismissClear: () -> Unit,
    val onConfirmClear: () -> Unit,
)

@Composable
internal fun TranslationPage(onBack: (() -> Unit)?, onOpen: (SettingsPage) -> Unit = {}) {
    val graph = LocalGraph.current
    val viewModel: TranslationViewModel =
        viewModel(factory = viewModelFactory { initializer { TranslationViewModel(graph.settings, graph.ai, graph.translator) } })
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions =
        TranslationActions(
            onChange = viewModel::update,
            onOpenAi = { onOpen(SettingsPage.AI) },
            onAskClear = viewModel::askClear,
            onDismissClear = viewModel::dismissClear,
            onConfirmClear = viewModel::confirmClear,
        )
    TranslationContent(state, actions, onBack)
}

@Composable
internal fun TranslationContent(state: TranslationPageState, actions: TranslationActions, onBack: (() -> Unit)?) {
    PageScaffold(SettingsPage.TRANSLATION, stringResource(R.string.settings_translation_title), onBack) {
        val settings = state.settings ?: return@PageScaffold
        val translation = settings.translation
        val edit: (TranslationSettings.() -> TranslationSettings) -> Unit = { change -> actions.onChange { it.copy(translation = it.translation.change()) } }

        SettingsCard {
            Text(stringResource(R.string.settings_translation_note), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(stringResource(R.string.settings_translation_cost), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.settings_translation_only_read), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        VisualDropdown(
            label = stringResource(R.string.settings_translation_engine),
            options = engineOptions(),
            selected = translation.phoneOnly,
            onSelect = { phoneOnly -> edit { copy(phoneOnly = phoneOnly) } },
            modifier = Modifier.testTag(TranslationEngineTag),
        )
        EngineState(state, translation.phoneOnly, actions.onOpenAi)

        SettingsCard {
            SwitchRow(
                title = stringResource(R.string.settings_translation_ahead),
                supporting = stringResource(R.string.settings_translation_ahead_help),
                checked = translation.readAhead,
                onCheckedChange = { on -> edit { copy(readAhead = on) } },
                modifier = Modifier.testTag(TranslationAheadTag),
            )
        }

        VisualDropdown(
            label = stringResource(R.string.settings_translation_english),
            options = englishOptions(),
            selected = translation.english,
            onSelect = { variant -> edit { copy(english = variant) } },
            modifier = Modifier.testTag(TranslationEnglishTag),
        )

        VisualDropdown(
            label = stringResource(R.string.settings_translation_spending),
            options = spendingOptions(),
            selected = translation.spendingStepUsd,
            onSelect = { step -> edit { copy(spendingStepUsd = step) } },
            modifier = Modifier.testTag(TranslationSpendingTag),
        )
        Text(
            stringResource(R.string.settings_translation_spending_help),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        SectionHeading(stringResource(R.string.settings_translation_stored))
        SettingsCard {
            val bytes = state.storedBytes
            if (bytes != null) {
                Text(
                    if (bytes <= 0L) {
                        stringResource(R.string.settings_translation_stored_none)
                    } else {
                        stringResource(R.string.settings_translation_stored_size, sizeLabel(bytes))
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag(TranslationStoredTag),
                )
            }
            Text(
                stringResource(R.string.settings_translation_stored_help),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = actions.onAskClear,
                enabled = (bytes ?: 0L) > 0L,
                modifier = Modifier.heightIn(min = 48.dp).testTag(TranslationClearTag),
            ) {
                Text(stringResource(R.string.settings_translation_clear))
            }
        }
    }

    if (state.askClear) {
        AlertDialog(
            onDismissRequest = actions.onDismissClear,
            title = { Text(stringResource(R.string.settings_translation_clear_title)) },
            text = { Text(stringResource(R.string.settings_translation_clear_text)) },
            confirmButton = {
                TextButton(onClick = actions.onConfirmClear, modifier = Modifier.testTag(TranslationClearConfirmTag)) {
                    Text(stringResource(R.string.settings_translation_clear_confirm))
                }
            },
            dismissButton = { TextButton(onClick = actions.onDismissClear) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

/** One line on whether the chosen engine can work now, with a way to the AI page when something is missing. */
@Composable
private fun EngineState(state: TranslationPageState, phoneOnly: Boolean, onOpenAi: () -> Unit) {
    val ai = state.ai
    val phoneInstalled = ai.installedModel != null
    val cloudReady = ai.cloudKeySet && ai.cloudConsent
    val line =
        if (phoneOnly) {
            if (phoneInstalled) R.string.settings_translation_state_ready_phone else R.string.settings_translation_state_no_model
        } else {
            when {
                cloudReady -> R.string.settings_translation_state_ready_cloud
                !ai.cloudKeySet -> R.string.settings_translation_state_no_key
                else -> R.string.settings_translation_state_no_consent
            }
        }
    // Nothing provided for the cloud: the phone's model translates meanwhile when one is installed, else nothing can.
    val meanwhile = if (!phoneOnly && !cloudReady) (if (phoneInstalled) R.string.settings_translation_state_phone_meanwhile else R.string.settings_translation_state_nothing) else null
    val ready = line == R.string.settings_translation_state_ready_phone || line == R.string.settings_translation_state_ready_cloud
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(line),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(TranslationEngineStateTag),
        )
        if (meanwhile != null) {
            Text(
                stringResource(meanwhile),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(TranslationEngineMeanwhileTag),
            )
        }
        if (!phoneOnly && cloudReady && phoneInstalled) {
            Text(
                stringResource(R.string.settings_translation_phone_available),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!ready) {
            OutlinedButton(onClick = onOpenAi, modifier = Modifier.heightIn(min = 48.dp).testTag(TranslationOpenAiTag)) {
                Text(stringResource(R.string.settings_translation_open_ai))
            }
        }
    }
}

@Composable
private fun engineOptions(): List<VisualOption<Boolean>> =
    listOf(
        VisualOption(
            false,
            Icons.Outlined.Cloud,
            stringResource(R.string.settings_translation_engine_cloud),
            stringResource(R.string.settings_translation_engine_cloud_description),
        ),
        VisualOption(
            true,
            Icons.Outlined.PhoneAndroid,
            stringResource(R.string.settings_translation_engine_phone),
            stringResource(R.string.settings_translation_engine_phone_description),
        ),
    )

@Composable
private fun englishOptions(): List<VisualOption<EnglishVariant>> =
    listOf(
        VisualOption(
            EnglishVariant.BRITISH,
            Icons.Outlined.Language,
            stringResource(R.string.settings_translation_english_british),
            stringResource(R.string.settings_translation_english_british_description),
        ),
        VisualOption(
            EnglishVariant.AMERICAN,
            Icons.Outlined.Public,
            stringResource(R.string.settings_translation_english_american),
            stringResource(R.string.settings_translation_english_american_description),
        ),
    )

@Composable
private fun spendingOptions(): List<VisualOption<Int>> =
    TranslationSettings.SPENDING_STEPS.map { step ->
        VisualOption(
            step,
            Icons.Outlined.Paid,
            stringResource(R.string.settings_translation_spending_option, step),
            stringResource(R.string.settings_translation_spending_description),
        )
    }
