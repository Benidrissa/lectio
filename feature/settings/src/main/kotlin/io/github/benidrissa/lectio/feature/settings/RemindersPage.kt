package io.github.benidrissa.lectio.feature.settings

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.NightsStay
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material.icons.outlined.WbTwilight
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.NudgeMode
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.VisualDropdown
import io.github.benidrissa.lectio.ui.VisualOption

internal const val RemindersSwitchTag = "reminders-switch"
internal const val ReminderHourTag = "reminders-hour"
internal const val NotificationsWarningTag = "reminders-warning"
internal const val NotificationSettingsTag = "reminders-open-settings"

@Composable
internal fun hourLabel(hour: Int): String = stringResource(R.string.settings_hour, hour.coerceIn(0, 23))

private fun areNotificationsAllowed(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

@Composable
internal fun RemindersPage(onBack: (() -> Unit)?) {
    val viewModel = settingsViewModel()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var notificationsAllowed by remember { mutableStateOf(areNotificationsAllowed(context)) }
    // The person may allow or block notifications in the phone's settings and come back.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { notificationsAllowed = areNotificationsAllowed(context) }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            notificationsAllowed = areNotificationsAllowed(context)
        }

    RemindersContent(
        settings = settings,
        notificationsAllowed = notificationsAllowed,
        onEnabled = { on ->
            viewModel.update { it.copy(remindersEnabled = on) }
            // Android 13 and later: the permission is asked at the moment it matters, when the person switches reminders on.
            if (on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationsAllowed) {
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        },
        onHour = { hour -> viewModel.update { it.copy(reminderHour = hour) } },
        onOpenNotificationSettings = { openNotificationSettings(context) },
        onBack = onBack,
        onNotificationsNeeded = {
            // Flux's reminders need the same permission as the switch above: asked when the person picks a mode that sends them.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationsAllowed) {
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        },
    )
}

/** Opens the phone's notification settings for Lectio, where a refused permission can be given back. */
private fun openNotificationSettings(context: Context) {
    val intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .apply { if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    try {
        context.startActivity(intent)
    } catch (_: Exception) {
        // A phone without that screen: the warning above already says where to look.
    }
}

@Composable
internal fun RemindersContent(
    settings: AppSettings?,
    notificationsAllowed: Boolean,
    onEnabled: (Boolean) -> Unit,
    onHour: (Int) -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onBack: (() -> Unit)?,
    onNotificationsNeeded: () -> Unit = {},
) {
    // With Flux on, its reminders replace the review reminder of before: the sentences below say what is true in each case.
    val flux = activeFluxNudges()
    PageScaffold(SettingsPage.REMINDERS, stringResource(R.string.settings_reminders_title), onBack) {
        if (settings == null) return@PageScaffold
        SettingsCard {
            SwitchRow(
                title = stringResource(R.string.settings_reminders_switch),
                supporting =
                    when (flux) {
                        FluxNudges.Absent -> stringResource(R.string.settings_reminders_switch_help)
                        // Not guessed while Flux's settings are being read: the line comes with them.
                        FluxNudges.Loading -> null
                        is FluxNudges.On ->
                            stringResource(
                                if (flux.mode == NudgeMode.NONE) R.string.settings_reminders_switch_help_flux_none else R.string.settings_reminders_switch_help_flux,
                            )
                    },
                checked = settings.remindersEnabled,
                onCheckedChange = onEnabled,
                modifier = Modifier.testTag(RemindersSwitchTag),
            )
        }
        if (settings.remindersEnabled && !notificationsAllowed) {
            ProblemNote(stringResource(R.string.settings_reminders_blocked), Modifier.testTag(NotificationsWarningTag), soft = true)
            OutlinedButton(
                onClick = onOpenNotificationSettings,
                modifier = Modifier.heightIn(min = 48.dp).testTag(NotificationSettingsTag),
            ) { Text(stringResource(R.string.settings_reminders_open_settings)) }
        }
        VisualDropdown(
            label = stringResource(R.string.settings_reminders_hour),
            options = hourOptions(),
            selected = settings.reminderHour.coerceIn(0, 23),
            onSelect = onHour,
            enabled = settings.remindersEnabled,
            modifier = Modifier.testTag(ReminderHourTag),
        )
        when (flux) {
            FluxNudges.Absent -> InfoNote(stringResource(R.string.settings_reminders_how))
            FluxNudges.Loading -> Unit
            is FluxNudges.On -> InfoNote(stringResource(R.string.settings_reminders_how_flux))
        }
        InfoNote(stringResource(R.string.settings_reminders_indicative))
        FeedRemindersSection(settings, notificationsAllowed, onNotificationsNeeded)
    }
}

@Composable
private fun hourOptions(): List<VisualOption<Int>> =
    (0..23).map { hour ->
        val period = periodOf(hour)
        VisualOption(
            value = hour,
            icon =
                when (period) {
                    DayPeriod.NIGHT -> Icons.Outlined.Bedtime
                    DayPeriod.MORNING -> Icons.Outlined.WbTwilight
                    DayPeriod.MIDDAY, DayPeriod.AFTERNOON -> Icons.Outlined.WbSunny
                    DayPeriod.EVENING -> Icons.Outlined.NightsStay
                },
            title = hourLabel(hour),
            description =
                stringResource(
                    when (period) {
                        DayPeriod.NIGHT -> R.string.settings_period_night
                        DayPeriod.MORNING -> R.string.settings_period_morning
                        DayPeriod.MIDDAY -> R.string.settings_period_midday
                        DayPeriod.AFTERNOON -> R.string.settings_period_afternoon
                        DayPeriod.EVENING -> R.string.settings_period_evening
                    },
                ),
        )
    }
