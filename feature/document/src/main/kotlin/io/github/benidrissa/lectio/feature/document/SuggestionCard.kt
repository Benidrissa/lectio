package io.github.benidrissa.lectio.feature.document

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.Technique
import io.github.benidrissa.lectio.ui.EvidenceBadge
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.label
import io.github.benidrissa.lectio.ui.minutesLabel

internal const val SuggestionTag = "suggestion-card"
internal const val SuggestionTitleTag = "suggestion-title"
internal const val RevertTag = "suggestion-revert"

/** The note that the combined routine was never tested as such: the coach's own words, or ours when the coach has none. */
@Composable
internal fun routineNote(state: DocumentUiState.Ready): String =
    state.evidence[Technique.FULL_ROUTINE]?.caveat?.takeIf { it.isNotBlank() } ?: stringResource(R.string.document_routine_note)

/**
 * The suggested method: the title, the explanation (what, why, what the studies show), one evidence badge for each technique of the
 * plan, the honest notes and the indicative duration. It follows the plan: when the person changed it, the badges are theirs.
 */
@Composable
internal fun SuggestionCard(
    state: DocumentUiState.Ready,
    onOpenSources: () -> Unit,
    onRevert: () -> Unit,
    routineNoteElsewhere: Boolean,
    modifier: Modifier = Modifier,
) {
    val suggestion = state.suggestion
    val techniques = state.plan.badgeTechniques()
    Surface(
        modifier = modifier.fillMaxWidth().testTag(SuggestionTag),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Lightbulb, contentDescription = null, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.document_suggestion_heading),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.semantics { heading() },
                )
            }
            Text(
                text = suggestion.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag(SuggestionTitleTag),
            )
            Text(text = suggestion.explanation, style = MaterialTheme.typography.bodyLarge)
            if (suggestion.personalized) {
                Text(
                    text = stringResource(R.string.document_suggestion_personalized),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (state.modified) {
                Text(text = stringResource(R.string.document_suggestion_modified), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = onRevert, modifier = Modifier.heightIn(min = 48.dp).testTag(RevertTag)) {
                    Text(stringResource(R.string.document_suggestion_revert))
                }
            }
            if (techniques.isEmpty()) {
                Text(
                    text = stringResource(R.string.document_suggestion_none),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                if (state.document.docType == DocType.NARRATIVE) {
                    Text(text = stringResource(R.string.document_suggestion_none_narrative), style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                techniques.forEach { technique -> TechniqueRow(technique, state, onOpenSources) }
            }
            if (state.plan.focus == PlanFocus.KEY_SECTIONS) {
                Text(text = stringResource(R.string.document_suggestion_key_sections), style = MaterialTheme.typography.bodyMedium)
            }
            if (!state.modified) {
                suggestion.notes.forEach { InfoNote(it) }
            } else if (state.plan.isFullRoutine && !routineNoteElsewhere) {
                InfoNote(routineNote(state))
            }
            if (suggestion.planTheRest) {
                InfoNote(stringResource(R.string.document_suggestion_plan_the_rest))
            }
            if (state.estimatedMinutes > 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.document_suggestion_duration, minutesLabel(state.estimatedMinutes).replace(' ', '\u00a0')),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun TechniqueRow(technique: Technique, state: DocumentUiState.Ready, onOpenSources: () -> Unit) {
    val evidence = state.evidence[technique]
    // The name above its badge: side by side, a long badge squeezed the name into broken words on a narrow screen.
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = technique.label(),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
        )
        if (evidence != null) {
            Box(Modifier.fillMaxWidth().heightIn(min = 44.dp), contentAlignment = Alignment.CenterStart) {
                EvidenceBadge(
                    level = evidence.level,
                    scope = evidence.scope.takeIf { it.isNotBlank() },
                    onClick = onOpenSources,
                )
            }
        }
    }
}
