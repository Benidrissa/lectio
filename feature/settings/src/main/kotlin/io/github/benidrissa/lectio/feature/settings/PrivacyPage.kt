package io.github.benidrissa.lectio.feature.settings

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

internal const val WifiOnlyTag = "privacy-wifi-only"
internal const val CoverLookupTag = "privacy-cover-lookup"

private val Statements: List<Int> =
    listOf(
        R.string.settings_privacy_local,
        R.string.settings_privacy_no_tracking,
        R.string.settings_privacy_network,
        R.string.settings_privacy_drive,
        R.string.settings_privacy_drm,
        R.string.settings_privacy_erase,
    )

@Composable
internal fun PrivacyPage(onBack: (() -> Unit)?) {
    val viewModel = settingsViewModel()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    PrivacyContent(
        wifiOnly = settings?.wifiOnlyDownloads,
        onWifiOnly = { on -> viewModel.update { it.copy(wifiOnlyDownloads = on) } },
        onBack = onBack,
        coverLookup = settings?.coverLookup,
        onCoverLookup = { on -> viewModel.update { it.copy(coverLookup = on) } },
    )
}

@Composable
internal fun PrivacyContent(
    wifiOnly: Boolean?,
    onWifiOnly: (Boolean) -> Unit,
    onBack: (() -> Unit)?,
    coverLookup: Boolean? = null,
    onCoverLookup: (Boolean) -> Unit = {},
) {
    PageScaffold(SettingsPage.PRIVACY, stringResource(R.string.settings_privacy_title), onBack) {
        Paragraph(stringResource(R.string.settings_privacy_intro))
        SettingsCard {
            Statements.forEach { statement ->
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(statement), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        SectionHeading(stringResource(R.string.settings_privacy_downloads))
        if (wifiOnly != null) {
            SettingsCard {
                SwitchRow(
                    title = stringResource(R.string.settings_privacy_wifi_only),
                    supporting = stringResource(R.string.settings_privacy_wifi_only_help),
                    checked = wifiOnly,
                    onCheckedChange = onWifiOnly,
                    modifier = Modifier.testTag(WifiOnlyTag),
                )
            }
        }
        if (coverLookup != null) {
            SectionHeading(stringResource(R.string.settings_privacy_covers))
            SettingsCard {
                SwitchRow(
                    title = stringResource(R.string.settings_privacy_cover_lookup),
                    supporting = stringResource(R.string.settings_privacy_cover_lookup_help),
                    checked = coverLookup,
                    onCheckedChange = onCoverLookup,
                    modifier = Modifier.testTag(CoverLookupTag),
                )
            }
        }
    }
}
