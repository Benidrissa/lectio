package io.github.benidrissa.lectio.feature.feed

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.ZoneId

/** « Objectif du jour atteint »: shown once a day over the screen, with the lit flame, the streak and tomorrow's appointment. */
@Composable
internal fun GoalReached(state: FluxState, onContinue: () -> Unit, modifier: Modifier = Modifier) {
    val streak = state.board?.streakDays ?: 0
    val at = state.appointmentAt
    val count = state.appointmentCount
    val tomorrow = at != null && at > 0 && count > 0 && isTomorrow(at)
    Surface(modifier = modifier.fillMaxSize().testTag(GoalTag), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                Icons.Filled.LocalFireDepartment,
                contentDescription = pluralStringResource(R.plurals.flux_streak_description, streak, streak),
                tint = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.size(96.dp),
            )
            Text(stringResource(R.string.flux_goal_title), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
            Text(pluralStringResource(R.plurals.flux_goal_streak, streak, streak), style = MaterialTheme.typography.titleMedium)
            if (state.restGained) Text(stringResource(R.string.flux_goal_rest_gained), style = MaterialTheme.typography.bodyLarge)
            if (tomorrow) {
                Text(pluralStringResource(R.plurals.flux_goal_tomorrow, count, count), style = MaterialTheme.typography.bodyLarge)
            } else {
                nextAppointmentText(at, count)?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            }
            Button(onClick = onContinue, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(GoalContinueTag)) {
                Text(stringResource(R.string.flux_goal_continue))
            }
        }
    }
}

/** True when the appointment is on the next calendar day, so that « Demain » is true. */
private fun isTomorrow(at: Long): Boolean =
    FluxFormat.appointmentParts(at, System.currentTimeMillis(), ZoneId.systemDefault()).day == AppointmentDay.TOMORROW
