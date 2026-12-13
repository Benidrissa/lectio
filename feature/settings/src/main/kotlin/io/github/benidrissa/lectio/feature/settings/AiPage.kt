package io.github.benidrissa.lectio.feature.settings

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AiModelInfo
import io.github.benidrissa.lectio.model.AiPreference
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.LocalGraph
import io.github.benidrissa.lectio.ui.VisualDropdown
import io.github.benidrissa.lectio.ui.VisualOption
import io.github.benidrissa.lectio.ui.label

internal const val AiPreferenceTag = "ai-preference"
internal const val AiActiveTag = "ai-active"
internal const val AiConsentTag = "ai-consent"
internal const val AiKeyFieldTag = "ai-key-field"
internal const val AiKeySavedTag = "ai-key-saved"
internal const val AiKeySaveTag = "ai-key-save"
internal const val AiKeyClearTag = "ai-key-clear"
internal const val AiImportTag = "ai-import"
internal const val AiCancelTag = "ai-cancel"
internal const val AiInstalledTag = "ai-installed"
internal const val AiModelChoiceTag = "ai-model-choice"
internal const val AiDeleteConfirmTag = "ai-delete-confirm"
internal const val AiMeteredConfirmTag = "ai-metered-confirm"
internal const val AiErrorTag = "ai-error"

internal fun aiDownloadTag(id: String): String = "ai-download:$id"

internal fun aiDeleteTag(id: String): String = "ai-delete:$id"

internal fun aiUseTag(id: String): String = "ai-use:$id"

internal fun aiTestTag(target: TestTarget): String = "ai-test:${target.name}"

internal fun aiTestResultTag(target: TestTarget): String = "ai-test-result:${target.name}"

internal class AiActions(
    val onPreference: (AiPreference) -> Unit = {},
    val onDownload: (AiModelInfo) -> Unit = {},
    val onConfirmMetered: () -> Unit = {},
    val onDismissMetered: () -> Unit = {},
    val onCancelDownload: () -> Unit = {},
    val onImport: () -> Unit = {},
    val onSelectModel: (String) -> Unit = {},
    val onAskDelete: (String) -> Unit = {},
    val onConfirmDelete: () -> Unit = {},
    val onDismissDelete: () -> Unit = {},
    val onTest: (TestTarget) -> Unit = {},
    val onConsent: (Boolean) -> Unit = {},
    val onSaveKey: (String) -> Unit = {},
    val onClearKey: () -> Unit = {},
)

@Composable
internal fun AiPage(onBack: (() -> Unit)?) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    val viewModel: AiViewModel =
        viewModel(factory = viewModelFactory { initializer { AiViewModel(graph.ai, graph.settings, graph.voices::isUnmetered) } })
    val state by viewModel.state.collectAsStateWithLifecycle()

    // A model file has no registered type, so the picker shows every file: the importer checks what it gets.
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                try {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {
                    // Not every provider offers a lasting permission, and the copy only needs the one just granted.
                }
                viewModel.importModel(uri.toString())
            }
        }

    AiContent(
        state = state,
        actions =
            AiActions(
                onPreference = viewModel::setPreference,
                onDownload = viewModel::download,
                onConfirmMetered = viewModel::confirmMetered,
                onDismissMetered = viewModel::dismissMetered,
                onCancelDownload = viewModel::cancelDownload,
                onImport = { picker.launch(arrayOf("*/*")) },
                onSelectModel = viewModel::selectModel,
                onAskDelete = viewModel::askDelete,
                onConfirmDelete = viewModel::confirmDelete,
                onDismissDelete = viewModel::dismissDelete,
                onTest = viewModel::test,
                onConsent = viewModel::setConsent,
                onSaveKey = viewModel::saveKey,
                onClearKey = viewModel::clearKey,
            ),
        onBack = onBack,
    )
}

@Composable
internal fun AiContent(state: AiUiState, actions: AiActions, onBack: (() -> Unit)?) {
    val status = state.status
    PageScaffold(SettingsPage.AI, stringResource(R.string.settings_ai_title), onBack) {
        PageHeading(stringResource(R.string.settings_ai_heading))
        Paragraph(stringResource(R.string.settings_ai_intro), muted = true)

        VisualDropdown(
            label = stringResource(R.string.settings_ai_who),
            options = preferenceOptions(),
            selected = status.preference,
            onSelect = actions.onPreference,
            modifier = Modifier.testTag(AiPreferenceTag),
        )
        ActiveEngine(status)
        status.lastError?.let { ProblemNote(it, Modifier.testTag(AiErrorTag)) }

        SectionHeading(stringResource(R.string.settings_ai_local_title))
        LocalSection(state, actions)

        SectionHeading(stringResource(R.string.settings_ai_cloud_title))
        CloudSection(state, actions)

        SectionHeading(stringResource(R.string.settings_ai_guard_title))
        SettingsCard {
            GuardRail(R.string.settings_ai_guard_cite)
            GuardRail(R.string.settings_ai_guard_reject)
            GuardRail(R.string.settings_ai_guard_consent)
        }
    }

    if (state.askMeteredFor != null) {
        AlertDialog(
            onDismissRequest = actions.onDismissMetered,
            title = { Text(stringResource(R.string.settings_voices_metered_title)) },
            text = { Text(stringResource(R.string.settings_voices_metered_text)) },
            confirmButton = {
                TextButton(onClick = actions.onConfirmMetered, modifier = Modifier.testTag(AiMeteredConfirmTag)) {
                    Text(stringResource(R.string.settings_download))
                }
            },
            dismissButton = { TextButton(onClick = actions.onDismissMetered) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
    if (state.askDeleteFor != null) {
        AlertDialog(
            onDismissRequest = actions.onDismissDelete,
            title = { Text(stringResource(R.string.settings_ai_delete_title)) },
            text = { Text(stringResource(R.string.settings_ai_delete_text)) },
            confirmButton = {
                TextButton(onClick = actions.onConfirmDelete, modifier = Modifier.testTag(AiDeleteConfirmTag)) {
                    Text(stringResource(R.string.settings_delete))
                }
            },
            dismissButton = { TextButton(onClick = actions.onDismissDelete) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

@Composable
private fun preferenceOptions(): List<VisualOption<AiPreference>> =
    listOf(
        VisualOption(
            AiPreference.AUTO,
            Icons.Outlined.AutoAwesome,
            stringResource(R.string.settings_ai_pref_auto),
            stringResource(R.string.settings_ai_pref_auto_description),
        ),
        VisualOption(
            AiPreference.RULES_ONLY,
            Icons.AutoMirrored.Outlined.Rule,
            stringResource(R.string.settings_ai_pref_rules),
            stringResource(R.string.settings_ai_pref_rules_description),
        ),
        VisualOption(
            AiPreference.LOCAL_ONLY,
            Icons.Outlined.PhoneAndroid,
            stringResource(R.string.settings_ai_pref_local),
            stringResource(R.string.settings_ai_pref_local_description),
        ),
        VisualOption(
            AiPreference.CLOUD,
            Icons.Outlined.Cloud,
            stringResource(R.string.settings_ai_pref_cloud),
            stringResource(R.string.settings_ai_pref_cloud_description),
        ),
    )

/** Says which engine writes the questions right now, and why when it is not the one that was asked for. */
@Composable
private fun ActiveEngine(status: AiStatus) {
    val engine = activeEngine(status)
    val active =
        stringResource(
            when (engine) {
                AiEngineKind.RULES -> R.string.settings_ai_active_rules
                AiEngineKind.LOCAL_MODEL -> R.string.settings_ai_active_local
                AiEngineKind.CLOUD -> R.string.settings_ai_active_cloud
            },
        )
    val reason =
        when (fallbackOf(status)) {
            Fallback.NONE -> null
            Fallback.NO_LOCAL_MODEL -> stringResource(R.string.settings_ai_fallback_local)
            Fallback.NO_CLOUD -> stringResource(R.string.settings_ai_fallback_cloud)
        }
    Text(
        text = if (reason == null) active else "$reason $active",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.testTag(AiActiveTag),
    )
}

@Composable
private fun GuardRail(textRes: Int) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(stringResource(textRes), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

// ---- on the phone ---------------------------------------------------------------------------------------------------------------------

@Composable
private fun LocalSection(state: AiUiState, actions: AiActions) {
    val status = state.status
    if (!status.localSupported) {
        InfoNote(stringResource(R.string.settings_ai_local_unsupported), Modifier.testTag("ai-unsupported"))
        return
    }
    val active = status.installedModel
    // A status that names the model that answers without listing it still has that one model.
    val installed = status.installedModels.ifEmpty { listOfNotNull(active) }
    if (active != null) {
        SettingsCard(Modifier.testTag(AiInstalledTag)) {
            if (installed.size > 1) {
                VisualDropdown(
                    label = stringResource(R.string.settings_ai_active_label),
                    options = installed.map { VisualOption(it.id, Icons.Outlined.PhoneAndroid, it.name, modelFacts(it)) },
                    selected = active.id,
                    onSelect = actions.onSelectModel,
                    modifier = Modifier.testTag(AiModelChoiceTag),
                )
            } else {
                Text(
                    stringResource(R.string.settings_ai_installed, active.name),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                stringResource(if (installed.size > 1) R.string.settings_ai_active_explained else R.string.settings_ai_active_single),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = { actions.onTest(TestTarget.LOCAL) },
                enabled = state.tests[TestTarget.LOCAL] != TestOutcome.Running,
                modifier = Modifier.heightIn(min = 48.dp).testTag(aiTestTag(TestTarget.LOCAL)),
            ) { Text(stringResource(R.string.settings_ai_test)) }
            state.tests[TestTarget.LOCAL]?.let { TestResult(TestTarget.LOCAL, it) }
        }
    }

    val transferring = status.downloadProgress != null
    if (transferring && status.downloadingModelId == null) {
        // A file chosen by the person is being copied.
        SettingsCard {
            Text(stringResource(R.string.settings_ai_copying), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            DownloadProgress(status.downloadProgress)
            OutlinedButton(onClick = actions.onCancelDownload, modifier = Modifier.heightIn(min = 48.dp).testTag(AiCancelTag)) {
                Text(stringResource(R.string.settings_cancel))
            }
        }
    }
    Paragraph(stringResource(R.string.settings_ai_catalog_intro), muted = true)
    // The models of the catalogue, then a file picked by the person, which is in no catalogue.
    val listed = state.catalog + installed.filter { model -> state.catalog.none { it.id == model.id } }
    listed.forEach { model ->
        val downloading = transferring && status.downloadingModelId == model.id
        val isInstalled = installed.any { it.id == model.id }
        val answers = active?.id == model.id
        SettingsCard(Modifier.testTag("ai-model:${model.id}")) {
            Text(model.name, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            ModelFacts(model)
            when {
                downloading -> {
                    DownloadProgress(status.downloadProgress)
                    OutlinedButton(onClick = actions.onCancelDownload, modifier = Modifier.heightIn(min = 48.dp).testTag(AiCancelTag)) {
                        Text(stringResource(R.string.settings_cancel))
                    }
                }
                isInstalled -> {
                    Text(
                        stringResource(if (answers) R.string.settings_ai_model_answers else R.string.settings_ai_model_installed),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!answers) {
                            Button(
                                onClick = { actions.onSelectModel(model.id) },
                                modifier = Modifier.heightIn(min = 48.dp).testTag(aiUseTag(model.id)),
                            ) { Text(stringResource(R.string.settings_ai_use)) }
                        }
                        OutlinedButton(
                            onClick = { actions.onAskDelete(model.id) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag(aiDeleteTag(model.id)),
                        ) { Text(stringResource(R.string.settings_delete)) }
                    }
                }
                else ->
                    Button(
                        onClick = { actions.onDownload(model) },
                        enabled = !transferring,
                        modifier = Modifier.heightIn(min = 48.dp).testTag(aiDownloadTag(model.id)),
                    ) { Text(stringResource(R.string.settings_download)) }
            }
        }
    }
    OutlinedButton(
        onClick = actions.onImport,
        enabled = !transferring,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(AiImportTag),
    ) { Text(stringResource(R.string.settings_ai_import)) }
}

/** Size and advised memory on one line, as a card and a choice of the drop-down both show them. */
@Composable
private fun modelFacts(model: AiModelInfo): String =
    listOf(
        stringResource(R.string.settings_ai_model_size, sizeLabel(model.sizeBytes)),
        stringResource(R.string.settings_ai_model_memory, model.minRamGb),
    ).joinToString(" · ")

@Composable
private fun ModelFacts(model: AiModelInfo) {
    Text(modelFacts(model), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(
        stringResource(R.string.settings_voices_license, model.license),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (model.note.isNotBlank()) {
        Text(model.note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun TestResult(target: TestTarget, outcome: TestOutcome) {
    val modifier = Modifier.testTag(aiTestResultTag(target))
    when (outcome) {
        TestOutcome.Running ->
            Row(modifier, verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.settings_ai_testing), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            }
        is TestOutcome.Answer ->
            Text(
                stringResource(R.string.settings_ai_test_answer, outcome.engine.label(), outcome.model, outcome.text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = modifier,
            )
        is TestOutcome.Failed -> {
            val text = outcome.message ?: stringResource((outcome.failure ?: LlmFailure.OTHER).fallbackMessageRes())
            ProblemNote(stringResource(R.string.settings_ai_test_failed, text), modifier)
        }
    }
}

// ---- cloud ----------------------------------------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CloudSection(state: AiUiState, actions: AiActions) {
    val status = state.status
    var keyInput by remember { mutableStateOf("") }

    InfoNote(stringResource(R.string.settings_ai_cloud_explanation), Modifier.testTag("ai-cloud-explanation"))
    SettingsCard {
        SwitchRow(
            title = stringResource(R.string.settings_ai_consent),
            checked = status.cloudConsent,
            onCheckedChange = actions.onConsent,
            modifier = Modifier.testTag(AiConsentTag),
        )
        if (status.cloudKeySet) {
            Row(Modifier.testTag(AiKeySavedTag), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.settings_ai_key_saved), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
        }
        // The stored key is never read back: the field only ever holds what is being typed.
        OutlinedTextField(
            value = keyInput,
            onValueChange = { keyInput = it },
            label = { Text(stringResource(if (status.cloudKeySet) R.string.settings_ai_key_replace else R.string.settings_ai_key_label)) },
            supportingText = { Text(stringResource(R.string.settings_ai_key_help)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth().testTag(AiKeyFieldTag),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    actions.onSaveKey(keyInput)
                    keyInput = ""
                },
                enabled = keyInput.isNotBlank(),
                modifier = Modifier.heightIn(min = 48.dp).testTag(AiKeySaveTag),
            ) { Text(stringResource(R.string.settings_save)) }
            OutlinedButton(
                onClick = {
                    keyInput = ""
                    actions.onClearKey()
                },
                enabled = status.cloudKeySet,
                modifier = Modifier.heightIn(min = 48.dp).testTag(AiKeyClearTag),
            ) { Text(stringResource(R.string.settings_ai_key_clear)) }
        }
        if (status.cloudModel.isNotBlank()) {
            Text(
                stringResource(R.string.settings_ai_cloud_model, status.cloudModel),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val ready = status.cloudConsent && status.cloudKeySet
        Button(
            onClick = { actions.onTest(TestTarget.CLOUD) },
            enabled = ready && state.tests[TestTarget.CLOUD] != TestOutcome.Running,
            modifier = Modifier.heightIn(min = 48.dp).testTag(aiTestTag(TestTarget.CLOUD)),
        ) { Text(stringResource(R.string.settings_ai_test)) }
        Text(
            stringResource(if (ready) R.string.settings_ai_test_which else R.string.settings_ai_cloud_test_help),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        state.tests[TestTarget.CLOUD]?.let { TestResult(TestTarget.CLOUD, it) }
    }
}
