package io.github.benidrissa.lectio.feature.settings

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal const val AboutVersionTag = "about-version"
internal const val AboutSourceTag = "about-source"
internal const val AboutComponentsTag = "about-components"

/** The version name of the installed app, read from the package manager; null when it cannot be read. */
internal fun appVersionName(context: Context): String? =
    try {
        val packages = context.packageManager
        val info =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packages.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                legacyPackageInfo(packages, context.packageName)
            }
        info.versionName?.takeIf { it.isNotBlank() }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: RuntimeException) {
        null
    }

@Suppress("DEPRECATION")
private fun legacyPackageInfo(packages: PackageManager, packageName: String) = packages.getPackageInfo(packageName, 0)

@Composable
internal fun AboutPage(onBack: (() -> Unit)?) {
    val context = LocalContext.current
    val version = remember(context) { appVersionName(context) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val noBrowser = stringResource(R.string.settings_sources_no_browser)
    val sourceUrl = stringResource(R.string.settings_source_url)
    val names = stringArrayResource(R.array.settings_about_component_names)
    val licences = stringArrayResource(R.array.settings_about_component_licences)

    PageScaffold(SettingsPage.ABOUT, stringResource(R.string.settings_about_title), onBack, snackbarHost = snackbar) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.settings_about_name),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                if (version != null) stringResource(R.string.settings_about_version, version) else stringResource(R.string.settings_about_version_unknown),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(AboutVersionTag),
            )
        }
        Paragraph(stringResource(R.string.settings_about_provisional))
        Paragraph(stringResource(R.string.settings_about_free_software))
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(onClickLabel = stringResource(R.string.settings_sources_open_link), role = Role.Button) {
                        if (!openLink(context, sourceUrl)) scope.launch { snackbar.showSnackbar(noBrowser) }
                    }
                    .testTag(AboutSourceTag),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_about_source), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
                Text(
                    sourceUrl,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    textDecoration = TextDecoration.Underline,
                )
            }
            Spacer(Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        }

        SectionHeading(stringResource(R.string.settings_about_components_title))
        Paragraph(stringResource(R.string.settings_about_components_intro), muted = true)
        SettingsCard(Modifier.testTag(AboutComponentsTag)) {
            names.forEachIndexed { index, name ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Text(name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        licences.getOrElse(index) { "" },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Paragraph(stringResource(R.string.settings_about_ai_voices), muted = true)
    }
}
