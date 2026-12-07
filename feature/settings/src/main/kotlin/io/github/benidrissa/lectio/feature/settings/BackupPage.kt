package io.github.benidrissa.lectio.feature.settings

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.model.BackupReport
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.LocalGraph

internal const val ExportPasswordTag = "backup-password"
internal const val ExportConfirmTag = "backup-confirmation"
internal const val ExportButtonTag = "backup-export"
internal const val ImportButtonTag = "backup-import"
internal const val ImportPasswordTag = "backup-import-password"
internal const val ImportConfirmTag = "backup-import-confirm"
internal const val ImportCancelTag = "backup-import-cancel"
internal const val ImportChosenTag = "backup-import-chosen"
internal const val BackupOutcomeTag = "backup-outcome"
internal const val BackupWorkingTag = "backup-working"

@Composable
internal fun BackupPage(onBack: (() -> Unit)?) {
    val graph = LocalGraph.current
    val viewModel: BackupViewModel = viewModel(factory = viewModelFactory { initializer { BackupViewModel(graph.backup) } })
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // The system picker gives the place to write: the file is created by the person's own choice, never by the app alone.
    val exportPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            if (uri != null) viewModel.export(uri.toString())
        }
    val importPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) viewModel.pickImport(uri.toString())
        }
    DisposableEffect(viewModel) { onDispose { viewModel.wipe() } }

    BackupContent(
        state = state,
        password = viewModel.password,
        onPassword = { viewModel.password = it },
        confirmation = viewModel.confirmation,
        onConfirmation = { viewModel.confirmation = it },
        problem = viewModel.exportProblem(),
        importFileName = viewModel.importUri?.let { displayNameOf(context, it) },
        importPassword = viewModel.importPassword,
        onImportPassword = { viewModel.importPassword = it },
        onExport = { exportPicker.launch(viewModel.suggestedName()) },
        onPickImport = { importPicker.launch(arrayOf("*/*")) },
        onImport = viewModel::import,
        onCancelImport = viewModel::cancelImport,
        onBack = onBack,
    )
}

@Composable
internal fun BackupContent(
    state: BackupUiState,
    password: String,
    onPassword: (String) -> Unit,
    confirmation: String,
    onConfirmation: (String) -> Unit,
    problem: PasswordProblem?,
    importFileName: String?,
    importPassword: String,
    onImportPassword: (String) -> Unit,
    onExport: () -> Unit,
    onPickImport: () -> Unit,
    onImport: () -> Unit,
    onCancelImport: () -> Unit,
    onBack: (() -> Unit)?,
) {
    val busy = state.working != null
    PageScaffold(SettingsPage.BACKUP, stringResource(R.string.settings_backup_title), onBack) {
        PageHeading(stringResource(R.string.settings_backup_heading))
        Paragraph(stringResource(R.string.settings_backup_intro))
        InfoNote(stringResource(R.string.settings_backup_replaces_sync))

        SectionHeading(stringResource(R.string.settings_backup_export_title))
        SettingsCard {
            Text(stringResource(R.string.settings_backup_export_help), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                value = password,
                onValueChange = onPassword,
                label = { Text(stringResource(R.string.settings_backup_password)) },
                isError = password.isNotEmpty() && problem == PasswordProblem.TOO_SHORT,
                supportingText = {
                    Text(
                        stringResource(
                            if (password.isNotEmpty() && problem == PasswordProblem.TOO_SHORT) {
                                R.string.settings_backup_too_short
                            } else {
                                R.string.settings_backup_password_help
                            },
                            MIN_BACKUP_PASSWORD,
                        ),
                    )
                },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth().testTag(ExportPasswordTag),
            )
            OutlinedTextField(
                value = confirmation,
                onValueChange = onConfirmation,
                label = { Text(stringResource(R.string.settings_backup_confirmation)) },
                isError = confirmation.isNotEmpty() && problem == PasswordProblem.MISMATCH,
                supportingText = {
                    if (confirmation.isNotEmpty() && problem == PasswordProblem.MISMATCH) {
                        Text(stringResource(R.string.settings_backup_mismatch))
                    }
                },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth().testTag(ExportConfirmTag),
            )
            InfoNote(stringResource(R.string.settings_backup_lost_password), icon = Icons.Filled.Warning)
            Button(
                onClick = onExport,
                enabled = problem == null && !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(ExportButtonTag),
            ) { Text(stringResource(R.string.settings_backup_export)) }
        }

        SectionHeading(stringResource(R.string.settings_backup_import_title))
        SettingsCard {
            Text(stringResource(R.string.settings_backup_import_help), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (importFileName != null) {
                // The file is chosen: its own password is asked here, on the page, not in a window of its own.
                Text(
                    stringResource(R.string.settings_backup_import_chosen, importFileName),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag(ImportChosenTag),
                )
                OutlinedTextField(
                    value = importPassword,
                    onValueChange = onImportPassword,
                    label = { Text(stringResource(R.string.settings_backup_import_password)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().testTag(ImportPasswordTag),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onImport,
                        enabled = importPassword.isNotEmpty() && !busy,
                        modifier = Modifier.heightIn(min = 48.dp).testTag(ImportConfirmTag),
                    ) { Text(stringResource(R.string.settings_backup_import_confirm)) }
                    OutlinedButton(onClick = onCancelImport, modifier = Modifier.heightIn(min = 48.dp).testTag(ImportCancelTag)) {
                        Text(stringResource(R.string.settings_cancel))
                    }
                }
            } else {
                OutlinedButton(
                    onClick = onPickImport,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(ImportButtonTag),
                ) { Text(stringResource(R.string.settings_backup_import)) }
            }
        }

        if (state.working != null) {
            Row(Modifier.testTag(BackupWorkingTag), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
                Spacer(Modifier.width(12.dp))
                Text(
                    stringResource(if (state.working == BackupWork.EXPORTING) R.string.settings_backup_exporting else R.string.settings_backup_importing),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
        }
        state.outcome?.let { Outcome(it) }
    }
}

@Composable
private fun Outcome(outcome: BackupOutcome) {
    // Announced by TalkBack as soon as it appears: the person cannot see the screen change.
    val modifier = Modifier.testTag(BackupOutcomeTag).semantics { liveRegion = LiveRegionMode.Polite }
    when (outcome) {
        is BackupOutcome.Exported -> Success(stringResource(R.string.settings_backup_exported, reportText(outcome.report)), modifier)
        is BackupOutcome.Imported -> Success(stringResource(R.string.settings_backup_imported, reportText(outcome.report)), modifier)
        is BackupOutcome.Failed ->
            ProblemNote(
                outcome.message
                    ?: stringResource(if (outcome.work == BackupWork.EXPORTING) R.string.settings_backup_export_failed else R.string.settings_backup_import_failed),
                modifier,
            )
    }
}

@Composable
private fun Success(text: String, modifier: Modifier) {
    SettingsCard(modifier) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

/** « 12 documents, 87 fiches » */
@Composable
private fun reportText(report: BackupReport): String =
    stringResource(
        R.string.settings_backup_report,
        pluralStringResource(R.plurals.settings_backup_documents, report.documents, report.documents),
        pluralStringResource(R.plurals.settings_backup_cards, report.cards, report.cards),
    )

/** The name of the file behind a `content://` address, for the person to recognise it; a generic word when the provider will not say. */
@Composable
private fun displayNameOf(context: Context, uri: String): String {
    val generic = stringResource(R.string.settings_backup_import_unnamed)
    return remember(uri) {
        try {
            context.contentResolver.query(Uri.parse(uri), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        } catch (_: Exception) {
            null
        } ?: generic
    }
}
