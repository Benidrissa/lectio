package io.github.benidrissa.lectio.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.model.VoiceEngine
import io.github.benidrissa.lectio.model.VoiceGender
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.model.VoiceStatus
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.LocalGraph
import java.util.Locale

internal fun voiceTag(kind: String, id: String): String = "voice-$kind:$id"

internal fun voiceGroupTag(language: String): String = "voices-group:$language"

internal const val MeteredDialogTag = "voices-metered-dialog"
internal const val MeteredConfirmTag = "voices-metered-confirm"
internal const val MeteredDismissTag = "voices-metered-dismiss"
internal const val DeleteVoiceConfirmTag = "voices-delete-confirm"

internal class VoicesActions(
    val onPreview: (String) -> Unit = {},
    val onStopPreview: () -> Unit = {},
    val onUse: (VoiceInfo) -> Unit = {},
    val onDownload: (VoiceInfo) -> Unit = {},
    val onConfirmMetered: () -> Unit = {},
    val onDismissMetered: () -> Unit = {},
    val onCancelDownload: (String) -> Unit = {},
    val onAskDelete: (String) -> Unit = {},
    val onConfirmDelete: () -> Unit = {},
    val onDismissDelete: () -> Unit = {},
    val onOpenSystemSettings: () -> Unit = {},
)

@Composable
internal fun VoicesPage(onBack: (() -> Unit)?) {
    val graph = LocalGraph.current
    val viewModel: VoicesViewModel =
        viewModel(factory = viewModelFactory { initializer { VoicesViewModel(graph.voices, graph.settings) } })
    val state by viewModel.state.collectAsStateWithLifecycle()

    // Also fires when the page opens: a lifecycle observer is brought up to date as soon as it is added.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    // A sample must not keep playing once the person has left the page.
    DisposableEffect(viewModel) { onDispose { viewModel.stopPreview() } }

    VoicesContent(
        state = state,
        actions =
            VoicesActions(
                onPreview = viewModel::preview,
                onStopPreview = viewModel::stopPreview,
                onUse = viewModel::use,
                onDownload = viewModel::download,
                onConfirmMetered = viewModel::confirmMetered,
                onDismissMetered = viewModel::dismissMetered,
                onCancelDownload = viewModel::cancelDownload,
                onAskDelete = viewModel::askDelete,
                onConfirmDelete = viewModel::confirmDelete,
                onDismissDelete = viewModel::dismissDelete,
                onOpenSystemSettings = viewModel::openSystemVoiceSettings,
            ),
        onBack = onBack,
    )
}

@Composable
internal fun VoicesContent(state: VoicesUiState, actions: VoicesActions, onBack: (() -> Unit)?) {
    PageScaffold(SettingsPage.VOICES, stringResource(R.string.settings_voices_title), onBack) {
        InfoNote(stringResource(R.string.settings_voices_rule))
        Paragraph(stringResource(R.string.settings_voices_ai_generated), muted = true)

        state.groups.forEach { group ->
            val name = languageName(group.language)
            // In the middle of a sentence a language is written without a capital: "en français".
            val inSentence = name.lowercase(Locale.FRENCH)
            SectionHeading(name, Modifier.testTag(voiceGroupTag(group.language)))
            when {
                group.voices.isEmpty() ->
                    InfoNote(stringResource(R.string.settings_voices_none_available, inSentence), Modifier.testTag("voices-none:${group.language}"))
                !group.hasReadyVoice && group.canGetVoice ->
                    InfoNote(stringResource(R.string.settings_voices_none_ready, inSentence), Modifier.testTag("voices-none:${group.language}"))
                !group.hasReadyVoice ->
                    InfoNote(stringResource(R.string.settings_voices_none_available, inSentence), Modifier.testTag("voices-none:${group.language}"))
            }
            group.voices.forEach { voice -> VoiceCard(voice, state, actions) }
        }
        Paragraph(stringResource(R.string.settings_voices_credits_note), muted = true)
    }

    val askMetered = state.voice(state.askMeteredFor)
    if (askMetered != null) {
        AlertDialog(
            modifier = Modifier.testTag(MeteredDialogTag),
            onDismissRequest = actions.onDismissMetered,
            title = { Text(stringResource(R.string.settings_voices_metered_title)) },
            text = { Text(stringResource(R.string.settings_voices_metered_text)) },
            confirmButton = {
                TextButton(onClick = actions.onConfirmMetered, modifier = Modifier.testTag(MeteredConfirmTag)) {
                    Text(stringResource(R.string.settings_download))
                }
            },
            dismissButton = {
                TextButton(onClick = actions.onDismissMetered, modifier = Modifier.testTag(MeteredDismissTag)) {
                    Text(stringResource(R.string.settings_cancel))
                }
            },
        )
    }
    val askDelete = state.voice(state.askDeleteFor)
    if (askDelete != null) {
        AlertDialog(
            onDismissRequest = actions.onDismissDelete,
            title = { Text(stringResource(R.string.settings_voices_delete_title)) },
            text = { Text(stringResource(R.string.settings_voices_delete_text, askDelete.name)) },
            confirmButton = {
                TextButton(onClick = actions.onConfirmDelete, modifier = Modifier.testTag(DeleteVoiceConfirmTag)) {
                    Text(stringResource(R.string.settings_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = actions.onDismissDelete) { Text(stringResource(R.string.settings_cancel)) }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceCard(voice: VoiceInfo, state: VoicesUiState, actions: VoicesActions) {
    val chosen = voice.id in state.chosen
    var showCredits by rememberSaveable(voice.id) { mutableStateOf(false) }
    val speed = state.speedOf(voice)

    SettingsCard(Modifier.testTag(voiceTag("card", voice.id))) {
        Row(verticalAlignment = Alignment.Top) {
            Text(voice.name, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
            if (voice.recommended) {
                Spacer(Modifier.width(8.dp))
                Pill(stringResource(R.string.settings_voices_recommended))
            }
        }
        Text(
            text = voiceDetails(voice),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (chosen) {
            Row(Modifier.testTag(voiceTag("chosen", voice.id)), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.settings_voices_chosen), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
        }
        if (!voice.note.isNullOrBlank()) {
            Text(voice.note.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        }
        if (voice.status == VoiceStatus.NOT_INSTALLED) {
            Text(
                stringResource(R.string.settings_voices_not_installed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        val downloadBytes = voice.sizeBytes
        if (downloadBytes != null && voice.status != VoiceStatus.READY && voice.engine == VoiceEngine.EMBEDDED) {
            Text(
                stringResource(R.string.settings_voices_size, sizeLabel(downloadBytes)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!voice.license.isNullOrBlank()) {
            Text(
                stringResource(R.string.settings_voices_license, voice.license.orEmpty()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!voice.credits.isNullOrBlank()) {
            TextButton(onClick = { showCredits = !showCredits }, modifier = Modifier.testTag(voiceTag("credits", voice.id))) {
                Text(stringResource(if (showCredits) R.string.settings_voices_credits_hide else R.string.settings_voices_credits_show))
            }
            if (showCredits) {
                Text(voice.credits.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            }
        }
        SpeedLine(voice, speed, measuring = state.benchmarking == voice.id, failed = voice.id in state.measureFailed)

        when (voice.status) {
            VoiceStatus.READY ->
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.previewing == voice.id) {
                        OutlinedButton(
                            onClick = actions.onStopPreview,
                            modifier = actionModifier(voice, R.string.settings_voices_stop_preview, "preview"),
                        ) { Text(stringResource(R.string.settings_voices_stop_preview)) }
                    } else {
                        OutlinedButton(
                            onClick = { actions.onPreview(voice.id) },
                            modifier = actionModifier(voice, R.string.settings_voices_preview, "preview"),
                        ) { Text(stringResource(R.string.settings_voices_preview)) }
                    }
                    if (!chosen) {
                        Button(
                            onClick = { actions.onUse(voice) },
                            modifier = actionModifier(voice, R.string.settings_voices_use, "use"),
                        ) { Text(stringResource(R.string.settings_voices_use)) }
                    }
                    if (voice.engine == VoiceEngine.EMBEDDED) {
                        TextButton(
                            onClick = { actions.onAskDelete(voice.id) },
                            modifier = actionModifier(voice, R.string.settings_voices_delete, "delete"),
                        ) { Text(stringResource(R.string.settings_voices_delete)) }
                    }
                }
            VoiceStatus.NOT_DOWNLOADED ->
                Button(onClick = { actions.onDownload(voice) }, modifier = actionModifier(voice, R.string.settings_download, "download")) {
                    Text(
                        if (downloadBytes != null) {
                            stringResource(R.string.settings_voices_download_size, sizeLabel(downloadBytes))
                        } else {
                            stringResource(R.string.settings_download)
                        },
                    )
                }
            VoiceStatus.DOWNLOADING -> {
                DownloadProgress(voice.downloadProgress)
                OutlinedButton(onClick = { actions.onCancelDownload(voice.id) }, modifier = actionModifier(voice, R.string.settings_cancel, "cancel")) {
                    Text(stringResource(R.string.settings_cancel))
                }
            }
            VoiceStatus.NOT_INSTALLED ->
                Button(onClick = actions.onOpenSystemSettings, modifier = actionModifier(voice, R.string.settings_voices_install, "install")) {
                    Text(stringResource(R.string.settings_voices_install))
                }
        }
    }
}

/** A button of a voice card: tall enough to touch, tagged, and named after its voice for TalkBack (several cards share the same labels). */
@Composable
private fun actionModifier(voice: VoiceInfo, labelRes: Int, kind: String): Modifier {
    val label = stringResource(labelRes)
    return Modifier
        .heightIn(min = 48.dp)
        .testTag(voiceTag(kind, voice.id))
        .semantics { contentDescription = "$label, ${voice.name}" }
}

@Composable
private fun voiceDetails(voice: VoiceInfo): String {
    val where =
        stringResource(if (voice.engine == VoiceEngine.SYSTEM) R.string.settings_voices_where_system else R.string.settings_voices_where_embedded)
    val gender =
        when (voice.gender) {
            VoiceGender.FEMALE -> stringResource(R.string.settings_voices_female)
            VoiceGender.MALE -> stringResource(R.string.settings_voices_male)
            VoiceGender.UNKNOWN -> null
        }
    return listOfNotNull(where, gender).joinToString(" · ")
}

@Composable
private fun SpeedLine(voice: VoiceInfo, speed: Float?, measuring: Boolean, failed: Boolean) {
    when {
        measuring ->
            Row(Modifier.testTag(voiceTag("speed", voice.id)), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.settings_voices_measuring), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            }
        speedVerdict(speed) == SpeedVerdict.FASTER ->
            Row(Modifier.testTag(voiceTag("speed", voice.id)), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.settings_voices_faster), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            }
        speedVerdict(speed) == SpeedVerdict.SLOWER ->
            Row(Modifier.testTag(voiceTag("speed", voice.id)), verticalAlignment = Alignment.Top) {
                Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.settings_voices_slower), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            }
        failed ->
            Text(
                stringResource(R.string.settings_voices_measure_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(voiceTag("speed", voice.id)),
            )
    }
}

@Composable
internal fun DownloadProgress(progress: Float?, modifier: Modifier = Modifier) {
    val percent = progress?.let { Math.round(it.coerceIn(0f, 1f) * 100) }
    val description = if (percent != null) stringResource(R.string.settings_download_progress, percent) else stringResource(R.string.settings_download_waiting)
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (progress != null) {
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier.weight(1f).semantics { stateDescription = description },
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.weight(1f).semantics { stateDescription = description })
        }
        Spacer(Modifier.width(12.dp))
        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
internal fun Pill(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
    }
}
