package io.github.benidrissa.lectio.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.Eco
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.NightsStay
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationImportant
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WbTwilight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.DailyGoal
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.JudgeMode
import io.github.benidrissa.lectio.model.NudgeMode
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.VisualDropdown
import io.github.benidrissa.lectio.ui.VisualOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The engagement service, for the Flux section of the reminders page. The app provides it; without one the section draws nothing
 * and the page is what it was before Flux.
 */
val LocalFeedSettings = staticCompositionLocalOf<FeedService?> { null }

internal const val FluxSectionTag = "flux-section"
internal const val FluxUnreadableTag = "flux-unreadable"
internal const val FluxNotSavedTag = "flux-not-saved"
internal const val FluxEnabledTag = "flux-enabled"
internal const val FluxOffNoteTag = "flux-off-note"
internal const val FluxNudgesTag = "flux-nudges"
internal const val FluxNudgesBlockedTag = "flux-nudges-blocked"
internal const val FluxQuietTag = "flux-quiet"
internal const val FluxQuietStartTag = "flux-quiet-start"
internal const val FluxQuietEndTag = "flux-quiet-end"
internal const val FluxGoalTag = "flux-goal"
internal const val FluxExercisesTag = "flux-exercises"
internal const val FluxJudgeTag = "flux-judge"
internal const val FluxHapticsTag = "flux-haptics"
internal const val FluxSoberTag = "flux-sober"
internal const val FluxPauseTag = "flux-pause"
internal const val FluxPauseRunningTag = "flux-pause-running"
internal const val FluxPauseEndTag = "flux-pause-end"
internal const val FluxResetTag = "flux-reset"
internal const val FluxResetDoneTag = "flux-reset-done"
internal const val FluxResetConfirmTag = "flux-reset-confirm"
internal const val FluxResetCancelTag = "flux-reset-cancel"

/** The length of the pause the button starts. */
internal const val PAUSE_DAYS = 7L
private const val DAY_MS = 24L * 60 * 60 * 1000

/** Flux counts its days from 04:00 (an answer after midnight still belongs to the evening); a pause covers its last day whole. */
private const val DAY_ROLLOVER_MS = 4L * 60 * 60 * 1000

// ---- the hours of the quiet window, as the reminder planner reads them ----

/** The night every reader has: nothing is shown from 22:00 to 08:00. The person may only widen it. */
internal const val DEFAULT_QUIET_START = 22
internal const val DEFAULT_QUIET_END = 8

/** How many hours the planner lets the window grow on each side; a start or an end beyond that is read as the default. */
private const val MAX_QUIET_EXTENSION = 12

/** The start the planner uses for a stored [hour]: 22 or earlier, down to 10; anything else (later than 22) is read as 22. */
internal fun effectiveQuietStart(hour: Int): Int {
    val h = hour.coerceIn(0, 23)
    return if (Math.floorMod(DEFAULT_QUIET_START - h, 24) <= MAX_QUIET_EXTENSION) h else DEFAULT_QUIET_START
}

/** The end the planner uses for a stored [hour]: 8 or later, up to 20; anything else (earlier than 8) is read as 8. */
internal fun effectiveQuietEnd(hour: Int): Int {
    val h = hour.coerceIn(0, 23)
    return if (Math.floorMod(h - DEFAULT_QUIET_END, 24) <= MAX_QUIET_EXTENSION) h else DEFAULT_QUIET_END
}

/** The hours the drop-downs of the custom window offer: from 18:00 to 22:00 for the start, from 08:00 to 12:00 for the end. */
internal val QuietStartChoices: List<Int> = (18..22).toList()
internal val QuietEndChoices: List<Int> = (8..12).toList()

private enum class QuietChoice { NIGHT, LONG, CUSTOM }

// ---- the state, and the view model that keeps it ----

internal sealed interface FeedRemindersState {
    /** Nothing is shown until the first read: the defaults are not the person's choices. */
    data object Loading : FeedRemindersState

    /** The engagement database does not open: one calm line, no control. */
    data object Failed : FeedRemindersState

    /** [prefs] is what the service stores, read back after every write. [writeFailed]: the last change did not go through. */
    data class Ready(val prefs: EngagementPrefs, val writeFailed: Boolean = false) : FeedRemindersState
}

/**
 * Reads the preferences of Flux, and writes them. Every change is a transform of the stored value (never a copy of what the screen
 * shows), applied one after the other; after each, what is shown is what the service says it stored.
 */
internal class FeedRemindersViewModel(private val service: FeedService) : ViewModel() {
    private val mutableState = MutableStateFlow<FeedRemindersState>(FeedRemindersState.Loading)
    val state: StateFlow<FeedRemindersState> = mutableState

    private val turn = Mutex()

    /**
     * Writes run in a scope that is not cancelled when the page goes away: a choice made just before leaving still reaches the
     * service, and each write is short.
     */
    private val writes = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        viewModelScope.launch { turn.withLock { mutableState.value = read(writeFailed = false) } }
    }

    /**
     * Reads again: the preferences also change outside this page (« Plus de rappels » on a notification, the menu of Flux), and
     * what is shown when the person comes back must be what is stored.
     */
    fun refresh() {
        viewModelScope.launch { turn.withLock { mutableState.value = read(writeFailed = false) } }
    }

    fun update(transform: (EngagementPrefs) -> EngagementPrefs) {
        writes.launch {
            turn.withLock {
                val written = softly { service.updatePrefs(transform) } != null
                mutableState.value = read(writeFailed = !written)
            }
        }
    }

    private suspend fun read(writeFailed: Boolean): FeedRemindersState =
        softly { service.prefs() }?.let { FeedRemindersState.Ready(it, writeFailed) } ?: FeedRemindersState.Failed
}

@Composable
internal fun feedRemindersViewModel(): FeedRemindersViewModel? {
    val service = LocalFeedSettings.current ?: return null
    return viewModel(factory = viewModelFactory { initializer { FeedRemindersViewModel(service) } })
}

/** What the pages need to know of Flux's reminders to say what is true. */
internal sealed interface FluxNudges {
    /** No Flux, Flux switched off, or settings that cannot be read: the reminders are those of before Flux. */
    data object Absent : FluxNudges

    /** Flux is there and its settings are being read: the sentences that depend on them wait, they are not guessed. */
    data object Loading : FluxNudges

    /** Flux is on, with this reminder mode. */
    data class On(val mode: NudgeMode) : FluxNudges
}

/**
 * What Flux's reminders are, for the sentences of the reminders page and the line of the main page of the settings. Each time the
 * page comes back to the front the preferences are read again.
 */
@Composable
internal fun activeFluxNudges(): FluxNudges {
    val viewModel = feedRemindersViewModel() ?: return FluxNudges.Absent
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    val state by viewModel.state.collectAsStateWithLifecycle()
    return when (val current = state) {
        FeedRemindersState.Loading -> FluxNudges.Loading
        FeedRemindersState.Failed -> FluxNudges.Absent
        is FeedRemindersState.Ready -> if (current.prefs.enabled) FluxNudges.On(current.prefs.nudges) else FluxNudges.Absent
    }
}

// ---- the section ----

/**
 * The Flux part of Réglages > Rappels. Nothing without [LocalFeedSettings]. [settings] is read, never written: the master switch of
 * the page keeps its meaning and its hour is that of Flux's daily reminder. [onNotificationsNeeded] is called when a mode that sends
 * notifications is chosen while they are not allowed, so that the page asks for the permission as it does for its own switch.
 */
@Composable
internal fun FeedRemindersSection(
    settings: AppSettings,
    notificationsAllowed: Boolean,
    onNotificationsNeeded: () -> Unit,
    modifier: Modifier = Modifier,
    clock: () -> Long = System::currentTimeMillis,
    zone: ZoneId = ZoneId.systemDefault(),
) {
    val viewModel = feedRemindersViewModel() ?: return
    val state by viewModel.state.collectAsStateWithLifecycle()
    when (val current = state) {
        FeedRemindersState.Loading -> Unit
        FeedRemindersState.Failed ->
            Paragraph(stringResource(R.string.settings_flux_unreadable), modifier.testTag(FluxUnreadableTag), muted = true)
        is FeedRemindersState.Ready ->
            Column(modifier.fillMaxWidth().testTag(FluxSectionTag), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                FluxControls(
                    prefs = current.prefs,
                    writeFailed = current.writeFailed,
                    remindersEnabled = settings.remindersEnabled,
                    notificationsAllowed = notificationsAllowed,
                    onNotificationsNeeded = onNotificationsNeeded,
                    onChange = viewModel::update,
                    clock = clock,
                    zone = zone,
                )
            }
    }
}

@Composable
private fun FluxControls(
    prefs: EngagementPrefs,
    writeFailed: Boolean,
    remindersEnabled: Boolean,
    notificationsAllowed: Boolean,
    onNotificationsNeeded: () -> Unit,
    onChange: ((EngagementPrefs) -> EngagementPrefs) -> Unit,
    clock: () -> Long,
    zone: ZoneId,
) {
    SectionHeading(stringResource(R.string.settings_flux_title))
    if (writeFailed) ProblemNote(stringResource(R.string.settings_flux_not_saved), Modifier.testTag(FluxNotSavedTag), soft = true)
    SettingsCard {
        SwitchRow(
            title = stringResource(R.string.settings_flux_switch),
            supporting = stringResource(if (prefs.enabled) R.string.settings_flux_switch_on else R.string.settings_flux_switch_off),
            checked = prefs.enabled,
            onCheckedChange = { on -> onChange { it.copy(enabled = on) } },
            modifier = Modifier.testTag(FluxEnabledTag),
        )
    }
    if (!prefs.enabled) {
        InfoNote(stringResource(R.string.settings_flux_off_note), Modifier.testTag(FluxOffNoteTag))
    } else {
        NudgesControl(prefs.nudges, remindersEnabled, notificationsAllowed, onNotificationsNeeded, onChange)
        QuietHoursControl(prefs, onChange)
        VisualDropdown(
            label = stringResource(R.string.settings_flux_goal),
            options = goalOptions(),
            selected = prefs.goal,
            onSelect = { goal -> onChange { it.copy(goal = goal) } },
            modifier = Modifier.testTag(FluxGoalTag),
        )
        InfoNote(stringResource(R.string.settings_flux_goal_note))
        VisualDropdown(
            label = stringResource(R.string.settings_flux_exercises),
            options = exerciseOptions(),
            selected = prefs.dictationEnabled,
            onSelect = { dictation -> onChange { it.copy(dictationEnabled = dictation) } },
            modifier = Modifier.testTag(FluxExercisesTag),
        )
        VisualDropdown(
            label = stringResource(R.string.settings_flux_judge),
            options = judgeOptions(),
            selected = prefs.judgeMode,
            onSelect = { mode -> onChange { it.copy(judgeMode = mode) } },
            modifier = Modifier.testTag(FluxJudgeTag),
        )
        InfoNote(stringResource(R.string.settings_flux_judge_note))
        SettingsCard {
            SwitchRow(
                title = stringResource(R.string.settings_flux_haptics),
                supporting = stringResource(R.string.settings_flux_haptics_help),
                checked = prefs.haptics,
                onCheckedChange = { on -> onChange { it.copy(haptics = on) } },
                modifier = Modifier.testTag(FluxHapticsTag),
            )
            SwitchRow(
                title = stringResource(R.string.settings_flux_sober),
                supporting = stringResource(R.string.settings_flux_sober_help),
                checked = prefs.sober,
                onCheckedChange = { on -> onChange { it.copy(sober = on) } },
                modifier = Modifier.testTag(FluxSoberTag),
            )
        }
        PauseControl(prefs, onChange, clock, zone)
        ResetControl(prefs, onChange, clock, zone)
    }
    InfoNote(stringResource(R.string.settings_flux_backup_note))
    InfoNote(stringResource(R.string.settings_flux_samsung_note))
}

@Composable
private fun NudgesControl(
    mode: NudgeMode,
    remindersEnabled: Boolean,
    notificationsAllowed: Boolean,
    onNotificationsNeeded: () -> Unit,
    onChange: ((EngagementPrefs) -> EngagementPrefs) -> Unit,
) {
    VisualDropdown(
        label = stringResource(R.string.settings_flux_nudges),
        options = nudgeOptions(),
        selected = mode,
        onSelect = { chosen ->
            onChange { it.copy(nudges = chosen) }
            // Android 13 and later: the permission is asked at the moment it matters, when the person asks for notifications.
            if (chosen != NudgeMode.NONE && !notificationsAllowed) onNotificationsNeeded()
        },
        enabled = remindersEnabled,
        modifier = Modifier.testTag(FluxNudgesTag),
    )
    if (!remindersEnabled) {
        Paragraph(stringResource(R.string.settings_flux_nudges_blocked), Modifier.testTag(FluxNudgesBlockedTag), muted = true)
    }
    InfoNote(stringResource(R.string.settings_flux_nudges_note))
}

@Composable
private fun QuietHoursControl(prefs: EngagementPrefs, onChange: ((EngagementPrefs) -> EngagementPrefs) -> Unit) {
    val start = effectiveQuietStart(prefs.quietStartHour)
    val end = effectiveQuietEnd(prefs.quietEndHour)
    // "Personnalisées" is a way of looking at the same two hours: it stays chosen while the person sets them.
    var custom by rememberSaveable { mutableStateOf(false) }
    val shown =
        when {
            custom -> QuietChoice.CUSTOM
            start == 22 && end == 8 -> QuietChoice.NIGHT
            start == 21 && end == 9 -> QuietChoice.LONG
            else -> QuietChoice.CUSTOM
        }
    VisualDropdown(
        label = stringResource(R.string.settings_flux_quiet),
        options = quietOptions(),
        selected = shown,
        onSelect = { choice ->
            custom = choice == QuietChoice.CUSTOM
            when (choice) {
                QuietChoice.NIGHT -> onChange { it.copy(quietStartHour = 22, quietEndHour = 8) }
                QuietChoice.LONG -> onChange { it.copy(quietStartHour = 21, quietEndHour = 9) }
                QuietChoice.CUSTOM -> Unit
            }
        },
        modifier = Modifier.testTag(FluxQuietTag),
    )
    if (shown == QuietChoice.CUSTOM) {
        VisualDropdown(
            label = stringResource(R.string.settings_flux_quiet_start),
            options = hourChoices(QuietStartChoices, start, Icons.Outlined.NightsStay, R.string.settings_flux_quiet_start_description),
            selected = start,
            onSelect = { hour -> onChange { it.copy(quietStartHour = hour) } },
            modifier = Modifier.testTag(FluxQuietStartTag),
        )
        VisualDropdown(
            label = stringResource(R.string.settings_flux_quiet_end),
            options = hourChoices(QuietEndChoices, end, Icons.Outlined.WbTwilight, R.string.settings_flux_quiet_end_description),
            selected = end,
            onSelect = { hour -> onChange { it.copy(quietEndHour = hour) } },
            modifier = Modifier.testTag(FluxQuietEndTag),
        )
    }
    InfoNote(stringResource(R.string.settings_flux_quiet_note))
}

@Composable
private fun PauseControl(
    prefs: EngagementPrefs,
    onChange: ((EngagementPrefs) -> EngagementPrefs) -> Unit,
    clock: () -> Long,
    zone: ZoneId,
) {
    SettingsCard {
        Text(stringResource(R.string.settings_flux_pause_title), style = MaterialTheme.typography.titleMedium)
        if (prefs.pausedUntil > clock()) {
            val lastDay = Instant.ofEpochMilli(prefs.pausedUntil - DAY_ROLLOVER_MS).atZone(zone).toLocalDate()
            Paragraph(
                stringResource(R.string.settings_flux_pause_running, lastDay.format(dayFormat)),
                Modifier.testTag(FluxPauseRunningTag),
            )
            OutlinedButton(
                onClick = { onChange { it.copy(pausedUntil = 0) } },
                modifier = Modifier.heightIn(min = 48.dp).testTag(FluxPauseEndTag),
            ) { Text(stringResource(R.string.settings_flux_pause_end)) }
        } else {
            Paragraph(stringResource(R.string.settings_flux_pause_help), muted = true)
            OutlinedButton(
                onClick = {
                    // The service dates the start of the pause itself; the end is a week from the moment of the tap.
                    val until = clock() + PAUSE_DAYS * DAY_MS
                    onChange { it.copy(pausedUntil = until) }
                },
                modifier = Modifier.heightIn(min = 48.dp).testTag(FluxPauseTag),
            ) { Text(stringResource(R.string.settings_flux_pause_button)) }
        }
    }
}

@Composable
private fun ResetControl(
    prefs: EngagementPrefs,
    onChange: ((EngagementPrefs) -> EngagementPrefs) -> Unit,
    clock: () -> Long,
    zone: ZoneId,
) {
    var asking by rememberSaveable { mutableStateOf(false) }
    SettingsCard {
        Text(stringResource(R.string.settings_flux_reset_title), style = MaterialTheme.typography.titleMedium)
        Paragraph(stringResource(R.string.settings_flux_reset_help), muted = true)
        if (prefs.resetAt > 0) {
            val day = Instant.ofEpochMilli(prefs.resetAt).atZone(zone).toLocalDate()
            Paragraph(stringResource(R.string.settings_flux_reset_done, day.format(fullDayFormat)), Modifier.testTag(FluxResetDoneTag), muted = true)
        }
        OutlinedButton(
            onClick = { asking = true },
            modifier = Modifier.heightIn(min = 48.dp).testTag(FluxResetTag),
        ) { Text(stringResource(R.string.settings_flux_reset_button)) }
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(R.string.settings_flux_reset_dialog_title)) },
            text = { Text(stringResource(R.string.settings_flux_reset_dialog_text)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        asking = false
                        val now = clock()
                        onChange { it.copy(resetAt = now) }
                    },
                    modifier = Modifier.testTag(FluxResetConfirmTag),
                ) { Text(stringResource(R.string.settings_flux_reset_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { asking = false }, modifier = Modifier.testTag(FluxResetCancelTag)) {
                    Text(stringResource(R.string.settings_cancel))
                }
            },
        )
    }
}

private val dayFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.FRENCH)
private val fullDayFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.FRENCH)

// ---- the options ----

@Composable
private fun nudgeOptions(): List<VisualOption<NudgeMode>> =
    listOf(
        VisualOption(NudgeMode.NONE, Icons.Outlined.NotificationsOff, stringResource(R.string.settings_flux_nudges_none), stringResource(R.string.settings_flux_nudges_none_description)),
        VisualOption(NudgeMode.DAILY, Icons.Outlined.Notifications, stringResource(R.string.settings_flux_nudges_daily), stringResource(R.string.settings_flux_nudges_daily_description)),
        VisualOption(NudgeMode.DAILY_AND_STREAK, Icons.Outlined.NotificationImportant, stringResource(R.string.settings_flux_nudges_streak), stringResource(R.string.settings_flux_nudges_streak_description)),
    )

@Composable
private fun quietOptions(): List<VisualOption<QuietChoice>> =
    listOf(
        VisualOption(QuietChoice.NIGHT, Icons.Outlined.Bedtime, stringResource(R.string.settings_flux_quiet_night), stringResource(R.string.settings_flux_quiet_night_description)),
        VisualOption(QuietChoice.LONG, Icons.Outlined.NightsStay, stringResource(R.string.settings_flux_quiet_long), stringResource(R.string.settings_flux_quiet_long_description)),
        VisualOption(QuietChoice.CUSTOM, Icons.Outlined.Tune, stringResource(R.string.settings_flux_quiet_custom), stringResource(R.string.settings_flux_quiet_custom_description)),
    )

/** [hours], and [current] too when the stored hour is one the drop-down does not offer: the list always shows what the planner uses. */
@Composable
private fun hourChoices(hours: List<Int>, current: Int, icon: ImageVector, description: Int): List<VisualOption<Int>> {
    val text = stringResource(description)
    return (if (current in hours) hours else (hours + current).sorted()).map { VisualOption(it, icon, hourLabel(it), text) }
}

@Composable
private fun goalOptions(): List<VisualOption<DailyGoal>> =
    listOf(
        VisualOption(DailyGoal.SOFT, Icons.Outlined.Eco, stringResource(R.string.settings_flux_goal_soft), stringResource(R.string.settings_flux_goal_soft_description)),
        VisualOption(DailyGoal.NORMAL, Icons.Outlined.Flag, stringResource(R.string.settings_flux_goal_normal), stringResource(R.string.settings_flux_goal_normal_description)),
        VisualOption(DailyGoal.STEADY, Icons.Outlined.LocalFireDepartment, stringResource(R.string.settings_flux_goal_steady), stringResource(R.string.settings_flux_goal_steady_description)),
    )

@Composable
private fun exerciseOptions(): List<VisualOption<Boolean>> =
    listOf(
        VisualOption(true, Icons.Outlined.Mic, stringResource(R.string.settings_flux_exercises_all), stringResource(R.string.settings_flux_exercises_all_description)),
        VisualOption(false, Icons.Outlined.MicOff, stringResource(R.string.settings_flux_exercises_no_dictation), stringResource(R.string.settings_flux_exercises_no_dictation_description)),
    )

@Composable
private fun judgeOptions(): List<VisualOption<JudgeMode>> =
    listOf(
        VisualOption(JudgeMode.RULES, Icons.AutoMirrored.Outlined.Rule, stringResource(R.string.settings_flux_judge_rules), stringResource(R.string.settings_flux_judge_rules_description)),
        VisualOption(JudgeMode.SELF, Icons.Outlined.EditNote, stringResource(R.string.settings_flux_judge_self), stringResource(R.string.settings_flux_judge_self_description)),
    )
