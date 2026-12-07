package io.github.benidrissa.lectio.feature.document

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.Technique
import io.github.benidrissa.lectio.ui.EvidenceBadge
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.VisualDropdown
import io.github.benidrissa.lectio.ui.label

internal const val PrequestionsSwitchTag = "plan-prequestions"
internal const val RecallSwitchTag = "plan-recall"
internal const val SpacedSwitchTag = "plan-spaced"
internal const val ListenSwitchTag = "plan-listen"
internal const val PlanEditorTag = "plan-editor"

/**
 * "Modifier": the choices of the plan. The app suggests, the person decides. Each technique carries its evidence badge, and the
 * reviews follow the pre-questions, since cards come from verified questions.
 */
@Composable
internal fun PlanEditor(
    state: DocumentUiState.Ready,
    actions: DocumentActions,
    modifier: Modifier = Modifier,
) {
    val plan = state.plan
    Surface(
        modifier = modifier.fillMaxWidth().testTag(PlanEditorTag),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.document_modify_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            PlanSwitch(
                title = stringResource(R.string.document_prequestions),
                description = stringResource(R.string.document_prequestions_description),
                checked = plan.prequestions,
                onChange = actions.onPrequestions,
                technique = Technique.PREQUESTIONS,
                state = state,
                onOpenSources = actions.onOpenSources,
                tag = PrequestionsSwitchTag,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                VisualDropdown(
                    label = stringResource(R.string.document_reading_label),
                    options = readingModeOptions(),
                    selected = plan.reading,
                    onSelect = actions.onReading,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (plan.reading != ReadingMode.FULL) EvidenceRow(Technique.SKIM, state, actions.onOpenSources)
            }
            PlanSwitch(
                title = stringResource(R.string.document_recall),
                description = stringResource(R.string.document_recall_description),
                checked = plan.recall,
                onChange = actions.onRecall,
                technique = Technique.RECALL,
                state = state,
                onOpenSources = actions.onOpenSources,
                tag = RecallSwitchTag,
            )
            PlanSwitch(
                title = stringResource(R.string.document_spaced),
                description =
                    stringResource(
                        if (plan.prequestions) R.string.document_spaced_description else R.string.document_spaced_needs_prequestions,
                    ),
                checked = plan.spacedReviews,
                enabled = plan.prequestions,
                onChange = actions.onSpacedReviews,
                technique = Technique.SPACED_REVIEW,
                state = state,
                onOpenSources = actions.onOpenSources,
                tag = SpacedSwitchTag,
            )
            PlanSwitch(
                title = stringResource(R.string.document_listen),
                description = stringResource(R.string.document_listen_description),
                checked = plan.listen,
                onChange = actions.onListen,
                technique = Technique.LISTENING,
                state = state,
                onOpenSources = actions.onOpenSources,
                tag = ListenSwitchTag,
            )
            if (plan.isFullRoutine) {
                EvidenceRow(Technique.FULL_ROUTINE, state, actions.onOpenSources, showName = true)
                // A routine the person has just put together gets the note here; a suggested one carries it in the suggestion above.
                if (state.modified) InfoNote(routineNote(state))
            }
        }
    }
}

@Composable
private fun PlanSwitch(
    title: String,
    description: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    technique: Technique,
    state: DocumentUiState.Ready,
    onOpenSources: () -> Unit,
    tag: String,
    enabled: Boolean = true,
) {
    Column(Modifier.fillMaxWidth()) {
        // The whole row is the switch, so that the touch target is large and a screen reader announces one control.
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
                    .padding(vertical = 4.dp)
                    .testTag(tag),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = checked, onCheckedChange = null, enabled = enabled)
        }
        EvidenceRow(technique, state, onOpenSources)
    }
}

@Composable
private fun EvidenceRow(technique: Technique, state: DocumentUiState.Ready, onOpenSources: () -> Unit, showName: Boolean = false) {
    val evidence = state.evidence[technique] ?: return
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showName) {
            Text(text = technique.label(), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f, fill = false))
        }
        EvidenceBadge(
            level = evidence.level,
            scope = evidence.scope.takeIf { it.isNotBlank() },
            onClick = onOpenSources,
        )
    }
}
