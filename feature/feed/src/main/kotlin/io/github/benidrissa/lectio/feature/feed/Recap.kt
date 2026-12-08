package io.github.benidrissa.lectio.feature.feed

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.NightsStay
import androidx.compose.material.icons.outlined.WbTwilight
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.ui.VisualDropdown
import io.github.benidrissa.lectio.ui.VisualOption

/**
 * The page after the last card of a run: what the run was worth, the ideas that changed level, the next appointment and the way
 * on. Late in the day « Terminer » comes first and « Encore cinq » stays as small text: the feed is never locked.
 */
@Composable
internal fun RecapPage(state: FluxState, recap: FluxRecap, vm: FluxViewModel, modifier: Modifier = Modifier) {
    val sober = state.prefs.sober
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 16.dp).testTag(RecapTag),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = if (sober || recap.points <= 0) stringResource(R.string.flux_recap_title_sober) else pluralStringResource(R.plurals.flux_recap_title, recap.points, recap.points),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        state.paceNote?.let { PaceLine(it) }
        if (!sober && recap.levelChanges.isNotEmpty()) LevelChanges(recap.levelChanges)
        val surprise = recap.surprise
        if (surprise != null && !sober) Text(surprise.text, style = MaterialTheme.typography.bodyMedium)
        state.tutorCard?.let { TutorOffer(it, vm, withQuestion = true) }
        val quests = state.quests
        if (quests != null && !sober) QuestsBlock(quests)
        nextAppointmentText(state.appointmentAt, state.appointmentCount)?.let {
            Text(it, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag(AppointmentTag))
        }
        if (recap.choices.isNotEmpty()) {
            val options = recap.choices.map { it.option() }
            VisualDropdown(
                label = stringResource(R.string.flux_when_question),
                options = options,
                selected = state.appointmentChoice ?: AppointmentChoice.TOMORROW_MORNING,
                onSelect = vm::setAppointment,
            )
        }
        ReminderCard()
        if (recap.late) {
            Text(stringResource(R.string.flux_late), style = MaterialTheme.typography.bodyMedium)
            FinishButton(vm, Modifier.fillMaxWidth())
            if (recap.canContinue) {
                TextButton(onClick = vm::anotherRun, enabled = !state.busy, modifier = Modifier.heightIn(min = 48.dp).testTag(MoreTag)) {
                    Text(stringResource(R.string.flux_more), style = MaterialTheme.typography.bodySmall)
                }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                if (recap.canContinue) {
                    Button(onClick = vm::anotherRun, enabled = !state.busy, modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(MoreTag)) {
                        Text(stringResource(R.string.flux_more))
                    }
                }
                OutlinedButton(onClick = vm::finish, enabled = !state.busy, modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(FinishTag)) {
                    Text(stringResource(R.string.flux_finish))
                }
            }
        }
    }
}

/**
 * The question about reminders, under the appointment: « Un rappel demain à votre heure ? », or, once, « Moins de rappels ? ». The
 * app owns the truth: the card is hidden at once by a local flag when a button is tapped, and the flag is cleared when the app says
 * the question is not open any more, so that a later question shows again. Nothing here depends on sober mode or the hour.
 */
@Composable
private fun ReminderCard() {
    val reminders = LocalFluxReminders.current ?: return
    var offerAnswered by remember { mutableStateOf(false) }
    var fewerAnswered by remember { mutableStateOf(false) }
    val offer = reminders.offer
    val fewer = reminders.askFewer
    LaunchedEffect(offer) { if (!offer) offerAnswered = false }
    LaunchedEffect(fewer) { if (!fewer) fewerAnswered = false }
    if (offer) {
        if (!offerAnswered) {
            ReminderQuestion(
                question = stringResource(R.string.flux_reminder_offer),
                yes = stringResource(R.string.flux_reminder_yes),
                yesTag = ReminderYesTag,
                onYes = {
                    offerAnswered = true
                    reminders.onAccept()
                },
                no = stringResource(R.string.flux_reminder_later),
                noTag = ReminderLaterTag,
                onNo = {
                    offerAnswered = true
                    reminders.onLater()
                },
            )
        }
    } else if (fewer && !fewerAnswered) {
        ReminderQuestion(
            question = stringResource(R.string.flux_reminder_fewer_question),
            yes = stringResource(R.string.flux_reminder_fewer),
            yesTag = ReminderFewerTag,
            onYes = {
                fewerAnswered = true
                reminders.onFewer()
            },
            no = stringResource(R.string.flux_reminder_keep),
            noTag = ReminderKeepTag,
            onNo = {
                fewerAnswered = true
                reminders.onKeep()
            },
        )
    }
}

/** A question and two buttons of the same weight. */
@Composable
private fun ReminderQuestion(question: String, yes: String, yesTag: String, onYes: () -> Unit, no: String, noTag: String, onNo: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().testTag(ReminderOfferTag),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(question, style = MaterialTheme.typography.bodyLarge)
            // The default outline is too faint on this card.
            val outline = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onYes, border = outline, modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(yesTag)) { Text(yes) }
                OutlinedButton(onClick = onNo, border = outline, modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(noTag)) { Text(no) }
            }
        }
    }
}

@Composable
private fun FinishButton(vm: FluxViewModel, modifier: Modifier) {
    Button(onClick = vm::finish, modifier = modifier.heightIn(min = 48.dp).testTag(FinishTag)) { Text(stringResource(R.string.flux_finish)) }
}

/** « Idées qui ont changé de niveau »: an arrow up or down (the shape) and the names of the two levels. */
@Composable
private fun LevelChanges(changes: List<FluxLevelChange>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.flux_recap_levels), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        for (change in changes) {
            val rose = change.to.ordinal > change.from.ordinal
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = if (rose) Icons.AutoMirrored.Filled.TrendingUp else Icons.AutoMirrored.Filled.TrendingDown,
                    contentDescription = stringResource(if (rose) R.string.flux_level_up else R.string.flux_level_down),
                    tint = if (rose) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        stringResource(R.string.flux_level_change, stringResource(FluxFormat.levelName(change.from)), stringResource(FluxFormat.levelName(change.to))),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(change.factSentence, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** A choice of « Quand voulez-vous revoir ? » with its picture and one line. */
@Composable
private fun AppointmentChoice.option(): VisualOption<AppointmentChoice> =
    when (this) {
        AppointmentChoice.TONIGHT ->
            VisualOption(this, Icons.Outlined.WbTwilight, stringResource(R.string.flux_choice_tonight), stringResource(R.string.flux_choice_tonight_line))
        AppointmentChoice.TOMORROW_MORNING ->
            VisualOption(this, Icons.Outlined.LightMode, stringResource(R.string.flux_choice_tomorrow_morning), stringResource(R.string.flux_choice_tomorrow_morning_line))
        AppointmentChoice.TOMORROW_EVENING ->
            VisualOption(this, Icons.Outlined.NightsStay, stringResource(R.string.flux_choice_tomorrow_evening), stringResource(R.string.flux_choice_tomorrow_evening_line))
        AppointmentChoice.IN_THREE_DAYS ->
            VisualOption(this, Icons.Outlined.CalendarMonth, stringResource(R.string.flux_choice_in_three_days), stringResource(R.string.flux_choice_in_three_days_line))
    }
