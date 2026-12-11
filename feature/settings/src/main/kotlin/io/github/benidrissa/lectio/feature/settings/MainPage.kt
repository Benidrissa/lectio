package io.github.benidrissa.lectio.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Spellcheck
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.NudgeMode
import io.github.benidrissa.lectio.model.SyncState
import io.github.benidrissa.lectio.ui.LocalGraph
import io.github.benidrissa.lectio.ui.languageNameAsTitle

internal fun mainRowTag(page: SettingsPage): String = "settings-row-${page.name}"

/** The pages the list leads to, in the order of the design (section 2.8): voices first, sources and about last. */
private val Entries: List<SettingsPage> =
    listOf(
        SettingsPage.VOICES,
        SettingsPage.AI,
        SettingsPage.TRANSLATION,
        SettingsPage.PRIVACY,
        SettingsPage.DISPLAY,
        SettingsPage.REMINDERS,
        SettingsPage.PRONUNCIATION,
        SettingsPage.SYNC,
        SettingsPage.BACKUP,
        SettingsPage.SOURCES,
        SettingsPage.ABOUT,
    )

private fun SettingsPage.icon(): ImageVector =
    when (this) {
        SettingsPage.VOICES -> Icons.Outlined.RecordVoiceOver
        SettingsPage.AI -> Icons.Outlined.AutoAwesome
        SettingsPage.TRANSLATION -> Icons.Outlined.Translate
        SettingsPage.PRIVACY -> Icons.Outlined.Lock
        SettingsPage.DISPLAY -> Icons.Outlined.Palette
        SettingsPage.REMINDERS -> Icons.Outlined.NotificationsActive
        SettingsPage.PRONUNCIATION -> Icons.Outlined.Spellcheck
        SettingsPage.SYNC -> Icons.Outlined.CloudSync
        SettingsPage.BACKUP -> Icons.Outlined.Backup
        SettingsPage.SOURCES -> Icons.Outlined.Science
        SettingsPage.ABOUT, SettingsPage.MAIN -> Icons.Outlined.Info
    }

private fun SettingsPage.titleRes(): Int =
    when (this) {
        SettingsPage.VOICES -> R.string.settings_main_voices
        SettingsPage.AI -> R.string.settings_main_ai
        SettingsPage.TRANSLATION -> R.string.settings_main_translation
        SettingsPage.PRIVACY -> R.string.settings_main_privacy
        SettingsPage.DISPLAY -> R.string.settings_main_display
        SettingsPage.REMINDERS -> R.string.settings_main_reminders
        SettingsPage.PRONUNCIATION -> R.string.settings_main_pronunciation
        SettingsPage.SYNC -> R.string.settings_main_sync
        SettingsPage.BACKUP -> R.string.settings_main_backup
        SettingsPage.SOURCES -> R.string.settings_main_sources
        SettingsPage.ABOUT, SettingsPage.MAIN -> R.string.settings_main_about
    }

@Composable
internal fun MainPage(onOpen: (SettingsPage) -> Unit, onBack: (() -> Unit)?) {
    val graph = LocalGraph.current
    val viewModel: MainViewModel =
        viewModel(
            factory = viewModelFactory { initializer { MainViewModel(graph.settings, graph.voices, graph.ai, graph.pronunciation) } },
        )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val sync by graph.sync.state.collectAsStateWithLifecycle()
    val version = rememberAppVersion()

    PageScaffold(SettingsPage.MAIN, stringResource(R.string.settings_title), onBack) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column {
                Entries.forEachIndexed { index, page ->
                    MainRow(
                        page = page,
                        stateLine = if (state.loaded) stateLine(page, state, sync, version) else "",
                        onClick = { onOpen(page) },
                    )
                    if (index != Entries.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

@Composable
private fun MainRow(page: SettingsPage, stateLine: String, onClick: () -> Unit) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 72.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag(mainRowTag(page)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(page.icon(), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(page.titleRes()), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            if (stateLine.isNotEmpty()) {
                Text(stateLine, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun stateLine(page: SettingsPage, state: MainState, sync: SyncState, version: String?): String {
    val settings = state.settings
    return when (page) {
        SettingsPage.VOICES -> voicesLine(state.chosenVoices)
        SettingsPage.AI ->
            stringResource(
                when (state.engine) {
                    AiEngineKind.RULES -> R.string.settings_main_ai_rules
                    AiEngineKind.LOCAL_MODEL -> R.string.settings_main_ai_local
                    AiEngineKind.CLOUD -> R.string.settings_main_ai_cloud
                },
            )
        SettingsPage.TRANSLATION ->
            stringResource(if (settings.translation.phoneOnly) R.string.settings_main_translation_phone else R.string.settings_main_translation_cloud)
        SettingsPage.PRIVACY ->
            stringResource(
                when {
                    // With an account linked, "your documents stay on this phone" would no longer be true.
                    sync.account != null && settings.wifiOnlyDownloads -> R.string.settings_main_privacy_synced_wifi
                    sync.account != null -> R.string.settings_main_privacy_synced_mobile
                    settings.wifiOnlyDownloads -> R.string.settings_main_privacy_wifi
                    else -> R.string.settings_main_privacy_mobile
                },
            )
        SettingsPage.DISPLAY ->
            stringResource(
                R.string.settings_main_display_state,
                themeName(settings.theme),
                Math.round(settings.reader.fontScale * 100),
            )
        SettingsPage.REMINDERS -> {
            // With Flux on, its reminders replace the review reminder: the line says which ones the person will get.
            val flux = activeFluxNudges()
            when {
                !settings.remindersEnabled -> stringResource(R.string.settings_main_reminders_off)
                flux is FluxNudges.Loading -> ""
                flux is FluxNudges.On ->
                    stringResource(
                        when (flux.mode) {
                            NudgeMode.NONE -> R.string.settings_main_reminders_flux_none
                            NudgeMode.DAILY -> R.string.settings_main_reminders_flux_daily
                            NudgeMode.DAILY_AND_STREAK -> R.string.settings_main_reminders_flux_streak
                        },
                    )
                else -> stringResource(R.string.settings_main_reminders_on, hourLabel(settings.reminderHour))
            }
        }
        SettingsPage.PRONUNCIATION ->
            if (state.dictionaryEntries == 0) {
                stringResource(R.string.settings_main_pronunciation_none)
            } else {
                pluralStringResource(R.plurals.settings_main_pronunciation_count, state.dictionaryEntries, state.dictionaryEntries)
            }
        SettingsPage.SYNC -> {
            val account = sync.account
            when {
                !sync.loaded -> ""
                account == null -> stringResource(R.string.settings_main_sync_off)
                // Google may give neither an address nor a name: the line still says that an account is linked.
                account.email.isBlank() && account.name.isNullOrBlank() -> stringResource(R.string.settings_main_sync_on_unnamed)
                else -> stringResource(R.string.settings_main_sync_on, account.email.ifBlank { account.name.orEmpty() })
            }
        }
        SettingsPage.BACKUP -> stringResource(R.string.settings_main_backup_state)
        SettingsPage.SOURCES -> stringResource(R.string.settings_main_sources_state)
        SettingsPage.ABOUT ->
            if (version != null) stringResource(R.string.settings_main_about_state, version) else stringResource(R.string.settings_main_about_state_unknown)
        SettingsPage.MAIN -> ""
    }
}

@Composable
private fun rememberAppVersion(): String? {
    val context = LocalContext.current
    return remember(context) { appVersionName(context) }
}

/** "Français : Nom", then " · Anglais : Nom" for each further language; the "none" line when no voice is chosen. */
@Composable
private fun voicesLine(chosen: List<ChosenVoice>): String =
    if (chosen.isEmpty()) {
        stringResource(R.string.settings_main_voices_none)
    } else {
        chosen.map { stringResource(R.string.settings_main_voice_of_language, languageNameAsTitle(it.language), it.name) }.joinToString(" · ")
    }
