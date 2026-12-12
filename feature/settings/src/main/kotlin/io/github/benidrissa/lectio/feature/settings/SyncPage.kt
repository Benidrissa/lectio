package io.github.benidrissa.lectio.feature.settings

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.model.SyncLinking
import io.github.benidrissa.lectio.model.SyncProgress
import io.github.benidrissa.lectio.model.SyncReport
import io.github.benidrissa.lectio.model.SyncService
import io.github.benidrissa.lectio.model.SyncState
import io.github.benidrissa.lectio.model.SyncStep
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.LocalGraph
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal const val SyncClientIdTag = "sync-client-id"
internal const val SyncClientSecretTag = "sync-client-secret"
internal const val SyncHowTag = "sync-how"
internal const val SyncStepsTag = "sync-steps"
internal const val SyncEmailTag = "sync-email"
internal const val SyncConnectTag = "sync-connect"
internal const val SyncWaitingTag = "sync-waiting"
internal const val SyncOpenGoogleTag = "sync-open-google"
internal const val SyncCancelTag = "sync-cancel"
internal const val SyncAccountTag = "sync-account"
internal const val SyncStatusTag = "sync-status"
internal const val SyncNowTag = "sync-now"
internal const val SyncWorkingTag = "sync-working"
internal const val SyncAutoTag = "sync-auto"
internal const val SyncWifiTag = "sync-wifi"
internal const val SyncDisconnectTag = "sync-disconnect"
internal const val SyncProblemTag = "sync-problem"

private const val CLOUD_CONSOLE = "https://console.cloud.google.com/apis/credentials"

/**
 * What the person typed (their Google address; the Google client, when the app has none of its own), kept here and not in the
 * screen so that a rotation, or the trip to Google's page and back, does not lose it. Everything else is the service's own
 * state: the page only shows it.
 */
internal class SyncViewModel(private val sync: SyncService) : ViewModel() {
    val state: StateFlow<SyncState> = sync.state

    var email by mutableStateOf("")
    var clientId by mutableStateOf("")
    var clientSecret by mutableStateOf("")

    /**
     * Starts linking with what was typed, or with what the device already knows when the fields of the client were left empty.
     * What was typed stays in the fields: when Google refuses the identifiers, the person corrects them instead of typing both
     * again.
     */
    fun connect() {
        sync.connect(email.trim().ifEmpty { null }, clientId.trim().ifEmpty { null }, clientSecret.trim().ifEmpty { null })
    }

    fun cancel() = sync.cancelConnect()

    fun syncNow() = sync.syncNow()

    /** The service carries it to its end by itself, whether or not the page is still there. */
    fun disconnect() {
        viewModelScope.launch { sync.disconnect() }
    }

    fun setAuto(on: Boolean) {
        viewModelScope.launch { sync.setAuto(on) }
    }

    fun setWifiOnly(on: Boolean) {
        viewModelScope.launch { sync.setWifiOnly(on) }
    }
}

@Composable
internal fun SyncPage(onBack: (() -> Unit)?) {
    val graph = LocalGraph.current
    val viewModel: SyncViewModel = viewModel(factory = viewModelFactory { initializer { SyncViewModel(graph.sync) } })
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var noBrowser by rememberSaveable { mutableStateOf(false) }
    // Google's page opens by itself once, right after the touch on "connect"; not again each time this page is shown anew.
    var openWhenReady by rememberSaveable { mutableStateOf(false) }
    val signInUrl = state.linking?.url
    LaunchedEffect(signInUrl) {
        if (signInUrl != null && openWhenReady) {
            openWhenReady = false
            if (!openSignIn(context, signInUrl)) {
                // Nothing on this phone can show Google's page: waiting for an answer would be waiting for nothing.
                noBrowser = true
                viewModel.cancel()
            }
        }
    }

    SyncContent(
        state = state,
        email = viewModel.email,
        onEmail = { viewModel.email = it },
        clientId = viewModel.clientId,
        onClientId = { viewModel.clientId = it },
        clientSecret = viewModel.clientSecret,
        onClientSecret = { viewModel.clientSecret = it },
        noBrowser = noBrowser,
        onOpenConsole = { noBrowser = !openLink(context, CLOUD_CONSOLE) },
        onConnect = {
            noBrowser = false
            openWhenReady = true
            viewModel.connect()
        },
        onOpenGoogle = { signInUrl?.let { noBrowser = !openSignIn(context, it) } },
        onCancel = viewModel::cancel,
        onSyncNow = viewModel::syncNow,
        onAuto = viewModel::setAuto,
        onWifiOnly = viewModel::setWifiOnly,
        onDisconnect = viewModel::disconnect,
        onBack = onBack,
    )
}

/**
 * Google's page, in a tab of the phone's browser laid over the app (a "custom tab"): the address bar shows that it is Google's,
 * and closing the tab shows Lectio again. A phone whose browser has no such tab opens the page in the browser itself. False when
 * nothing on the phone can open a web page.
 */
internal fun openSignIn(context: Context, url: String): Boolean {
    val tab = CustomTabsIntent.Builder().setShowTitle(true).build()
    val activity = activityOf(context)
    if (activity == null) tab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        tab.launchUrl(activity ?: context, Uri.parse(url))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

private fun activityOf(context: Context): Activity? {
    var current: Context? = context
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

@Composable
internal fun SyncContent(
    state: SyncState,
    email: String,
    onEmail: (String) -> Unit,
    clientId: String,
    onClientId: (String) -> Unit,
    clientSecret: String,
    onClientSecret: (String) -> Unit,
    noBrowser: Boolean,
    onOpenConsole: () -> Unit,
    onConnect: () -> Unit,
    onOpenGoogle: () -> Unit,
    onCancel: () -> Unit,
    onSyncNow: () -> Unit,
    onAuto: (Boolean) -> Unit,
    onWifiOnly: (Boolean) -> Unit,
    onDisconnect: () -> Unit,
    onBack: (() -> Unit)?,
    zone: ZoneId = ZoneId.systemDefault(),
) {
    PageScaffold(SettingsPage.SYNC, stringResource(R.string.settings_sync_title), onBack) {
        PageHeading(stringResource(R.string.settings_sync_heading))
        Paragraph(stringResource(R.string.settings_sync_intro))
        InfoNote(stringResource(R.string.settings_sync_only_folder))

        // Nothing is drawn of the account until what the device saved has been read: a linked account must not flash as "not linked".
        if (state.loaded) {
            val linking = state.linking
            val account = state.account
            when {
                account != null -> Linked(state, zone, onSyncNow, onAuto, onWifiOnly, onDisconnect)
                linking != null -> Waiting(linking, state.builtInClient, noBrowser, onOpenGoogle, onCancel)
                else -> Connect(state, email, onEmail, clientId, onClientId, clientSecret, onClientSecret, noBrowser, onOpenConsole, onConnect)
            }
            state.failure?.let { failure ->
                // Announced by TalkBack as soon as it appears.
                ProblemNote(failure.message, Modifier.testTag(SyncProblemTag).semantics { liveRegion = LiveRegionMode.Polite })
            }
        }

        SectionHeading(stringResource(R.string.settings_sync_what_title))
        SettingsCard {
            for (line in listOf(R.string.settings_sync_what_books, R.string.settings_sync_what_reading, R.string.settings_sync_what_settings, R.string.settings_sync_what_history, R.string.settings_sync_what_ai, R.string.settings_sync_what_key)) {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(line), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        Paragraph(stringResource(R.string.settings_sync_what_not), muted = true)
        InfoNote(stringResource(R.string.settings_sync_deletion), icon = Icons.Outlined.DeleteOutline)
        InfoNote(stringResource(R.string.settings_sync_plain), icon = Icons.Outlined.LockOpen)
    }
}

// ---- Not linked yet ------------------------------------------------------------------------------------------------------------

@Composable
private fun Connect(
    state: SyncState,
    email: String,
    onEmail: (String) -> Unit,
    clientId: String,
    onClientId: (String) -> Unit,
    clientSecret: String,
    onClientSecret: (String) -> Unit,
    noBrowser: Boolean,
    onOpenConsole: () -> Unit,
    onConnect: () -> Unit,
) {
    var showSteps by rememberSaveable { mutableStateOf(false) }
    // With identifiers of its own, the app asks for none. Otherwise both fields, or neither when the device already knows a pair.
    val typed = clientId.isNotBlank() && clientSecret.isNotBlank()
    val reuse = state.hasClient && clientId.isBlank() && clientSecret.isBlank()
    val ready = state.builtInClient || typed || reuse

    SectionHeading(stringResource(R.string.settings_sync_connect_title))
    SettingsCard {
        if (!state.builtInClient) {
            Text(stringResource(R.string.settings_sync_client_help), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                value = clientId,
                onValueChange = onClientId,
                label = { Text(stringResource(R.string.settings_sync_client_id)) },
                singleLine = true,
                enabled = !state.starting,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth().testTag(SyncClientIdTag),
            )
            OutlinedTextField(
                value = clientSecret,
                onValueChange = onClientSecret,
                label = { Text(stringResource(R.string.settings_sync_client_secret)) },
                singleLine = true,
                enabled = !state.starting,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth().testTag(SyncClientSecretTag),
            )
            if (state.hasClient) {
                Text(stringResource(R.string.settings_sync_client_known), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { showSteps = !showSteps }, modifier = Modifier.heightIn(min = 48.dp).testTag(SyncHowTag)) {
                Text(stringResource(if (showSteps) R.string.settings_sync_how_hide else R.string.settings_sync_how))
            }
            if (showSteps) {
                Column(Modifier.testTag(SyncStepsTag), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (step in HowSteps) {
                        Text(stringResource(step), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                    }
                    OutlinedButton(onClick = onOpenConsole, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.settings_sync_open_console)) }
                    Text(stringResource(R.string.settings_sync_client_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Text(stringResource(R.string.settings_sync_connect_help), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = email,
            onValueChange = onEmail,
            label = { Text(stringResource(R.string.settings_sync_email)) },
            supportingText = { Text(stringResource(R.string.settings_sync_email_help)) },
            singleLine = true,
            enabled = !state.starting,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { if (ready && !state.starting) onConnect() }),
            modifier = Modifier.fillMaxWidth().testTag(SyncEmailTag),
        )
        Button(
            onClick = onConnect,
            enabled = ready && !state.starting,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(SyncConnectTag),
        ) { Text(stringResource(R.string.settings_sync_connect)) }
        if (state.starting) Working(stringResource(R.string.settings_sync_starting))
        if (noBrowser) ProblemNote(stringResource(R.string.settings_sync_no_browser), soft = true)
    }
}

private val HowSteps: List<Int> =
    listOf(
        R.string.settings_sync_how_1,
        R.string.settings_sync_how_2,
        R.string.settings_sync_how_3,
        R.string.settings_sync_how_4,
        R.string.settings_sync_how_5,
    )

// ---- Google's page is open in the browser, waiting for the person's answer ---------------------------------------------------------

@Composable
private fun Waiting(linking: SyncLinking, builtInClient: Boolean, noBrowser: Boolean, onOpenGoogle: () -> Unit, onCancel: () -> Unit) {
    SectionHeading(stringResource(R.string.settings_sync_wait_title))
    SettingsCard {
        if (linking.answered) {
            // The browser came back with Google's answer: what is left takes a second or two, and needs nothing from the person.
            Working(stringResource(R.string.settings_sync_wait_finishing), Modifier.testTag(SyncWaitingTag))
        } else {
            Text(stringResource(R.string.settings_sync_wait_help), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = onOpenGoogle, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(SyncOpenGoogleTag)) {
                Text(stringResource(R.string.settings_sync_wait_open))
            }
            if (noBrowser) ProblemNote(stringResource(R.string.settings_sync_no_browser), soft = true)
            Working(stringResource(R.string.settings_sync_wait_waiting), Modifier.testTag(SyncWaitingTag))
            // Identifiers typed by hand can be of the wrong kind, and Google then says so on its own page, not to the app.
            if (!builtInClient) {
                Text(stringResource(R.string.settings_sync_wait_wrong_client), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp).testTag(SyncCancelTag)) { Text(stringResource(R.string.settings_cancel)) }
    }
}

// ---- Linked ---------------------------------------------------------------------------------------------------------------------

@Composable
private fun Linked(
    state: SyncState,
    zone: ZoneId,
    onSyncNow: () -> Unit,
    onAuto: (Boolean) -> Unit,
    onWifiOnly: (Boolean) -> Unit,
    onDisconnect: () -> Unit,
) {
    val account = state.account ?: return
    val progress = state.progress
    SectionHeading(stringResource(R.string.settings_sync_account_title))
    SettingsCard {
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                if (account.email.isBlank()) stringResource(R.string.settings_sync_account_unnamed) else stringResource(R.string.settings_sync_account, account.email),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag(SyncAccountTag),
            )
        }
        if (progress != null) {
            Working(progressText(progress), Modifier.testTag(SyncWorkingTag))
        } else {
            Text(
                reportText(state.lastReport, zone),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(SyncStatusTag).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        Button(onClick = onSyncNow, enabled = progress == null, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(SyncNowTag)) {
            Text(stringResource(R.string.settings_sync_now))
        }
    }

    SectionHeading(stringResource(R.string.settings_sync_options_title))
    SettingsCard {
        SwitchRow(
            title = stringResource(R.string.settings_sync_auto),
            supporting = stringResource(R.string.settings_sync_auto_help),
            checked = state.auto,
            onCheckedChange = onAuto,
            modifier = Modifier.testTag(SyncAutoTag),
        )
        SwitchRow(
            title = stringResource(R.string.settings_sync_wifi),
            supporting = stringResource(R.string.settings_sync_wifi_help),
            checked = state.wifiOnly,
            onCheckedChange = onWifiOnly,
            modifier = Modifier.testTag(SyncWifiTag),
        )
    }
    SettingsCard {
        Text(stringResource(R.string.settings_sync_disconnect_help), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = onDisconnect, modifier = Modifier.heightIn(min = 48.dp).testTag(SyncDisconnectTag)) {
            Text(stringResource(R.string.settings_sync_disconnect))
        }
    }
}

@Composable
private fun Working(text: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun progressText(progress: SyncProgress): String =
    when (progress.step) {
        SyncStep.PREPARING -> stringResource(R.string.settings_sync_step_preparing)
        SyncStep.SETTINGS -> stringResource(R.string.settings_sync_step_settings)
        SyncStep.DOCUMENTS -> stringResource(R.string.settings_sync_step_documents)
        // "2 sur 5": the book in hand is counted, so the first one is 1 and not 0.
        SyncStep.RECEIVING -> stringResource(R.string.settings_sync_step_receiving, progress.title.orEmpty(), progress.done + 1, progress.total)
        SyncStep.AI_WORK -> stringResource(R.string.settings_sync_step_ai)
        SyncStep.HISTORY -> stringResource(R.string.settings_sync_step_history)
        SyncStep.SENDING -> stringResource(R.string.settings_sync_step_sending, progress.title.orEmpty(), progress.done + 1, progress.total)
    }

/** « Dernière synchronisation : 11 décembre à 14:32. 12 livres dans la bibliothèque · 2 envoyés. » and what is still waiting. */
@Composable
private fun reportText(report: SyncReport?, zone: ZoneId): String {
    if (report == null) return stringResource(R.string.settings_sync_never)
    val moved =
        listOfNotNull(
            pluralStringResource(R.plurals.settings_sync_library, report.documents, report.documents),
            if (report.sent > 0) pluralStringResource(R.plurals.settings_sync_sent, report.sent, report.sent) else null,
            if (report.received > 0) pluralStringResource(R.plurals.settings_sync_received, report.received, report.received) else null,
            if (report.removed > 0) pluralStringResource(R.plurals.settings_sync_removed, report.removed, report.removed) else null,
            if (report.aiSent > 0) pluralStringResource(R.plurals.settings_sync_ai_sent, report.aiSent, report.aiSent) else null,
            if (report.aiReceived > 0) pluralStringResource(R.plurals.settings_sync_ai_received, report.aiReceived, report.aiReceived) else null,
            if (report.historySent > 0) pluralStringResource(R.plurals.settings_sync_history_sent, report.historySent, report.historySent) else null,
            if (report.historyReceived > 0) pluralStringResource(R.plurals.settings_sync_history_received, report.historyReceived, report.historyReceived) else null,
            if (report.gameSent + report.gameReceived > 0) stringResource(R.string.settings_sync_game) else null,
        )
    // "All is up to date" is only said when nothing moved, nothing waits, nothing failed and nothing was left alone.
    val quiet = report.sent + report.received + report.removed + report.aiSent + report.aiReceived + report.historySent + report.historyReceived + report.gameSent + report.gameReceived + report.waitingForWifi + report.failed == 0 && !report.newerVersionSeen
    val sentences =
        listOfNotNull(
            stringResource(R.string.settings_sync_last, syncTimeText(report.at, zone)),
            moved.joinToString(" · ") + ".",
            if (quiet) stringResource(R.string.settings_sync_up_to_date) else null,
            if (report.waitingForWifi > 0) pluralStringResource(R.plurals.settings_sync_waiting, report.waitingForWifi, report.waitingForWifi) else null,
            if (report.failed > 0) pluralStringResource(R.plurals.settings_sync_failed, report.failed, report.failed) else null,
            if (report.newerVersionSeen) stringResource(R.string.settings_sync_newer) else null,
        )
    return sentences.joinToString(" ")
}

private val SyncTime: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM 'à' HH:mm", Locale.FRENCH)

/** « 11 décembre à 14:32 », in the time zone of the device. */
internal fun syncTimeText(at: Long, zone: ZoneId): String = SyncTime.format(Instant.ofEpochMilli(at).atZone(zone))
