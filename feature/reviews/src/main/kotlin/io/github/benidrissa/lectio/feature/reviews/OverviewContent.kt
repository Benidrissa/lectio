package io.github.benidrissa.lectio.feature.reviews

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.Evidence
import io.github.benidrissa.lectio.ui.EvidenceBadge
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.minutesLabel

internal const val StartTag = "reviews-start"
internal const val VoiceSwitchTag = "reviews-voice-switch"
internal const val EvidenceTag = "reviews-evidence"
internal const val ChooseVoiceTag = "reviews-choose-voice"

/** What the tab shows before a session: how many cards are due and for how long, or when the next one is. */
@Composable
internal fun OverviewContent(
    state: ReviewsUiState,
    evidence: Evidence?,
    actions: ReviewsActions,
    onOpenSources: () -> Unit,
    onOpenVoices: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when {
                !state.loaded -> Loading()
                state.cardsTotal == 0 -> NoCards()
                state.dueCount == 0 -> NothingDue(state)
                else -> DueHero(state)
            }
            // The voice switch sits under the count, so that the note it may bring (no voice ready) shows at once, not below the fold.
            if (state.loaded && state.cardsTotal > 0) {
                VoiceModeRow(on = state.voiceMode, onChange = actions::setVoiceMode)
                state.voiceNotice?.let { VoiceNoticeBlock(it, onOpenVoices, language = state.voiceNoticeLanguage) }
            }
            if (state.loaded && state.dueCount > 0) DueByDocument(state.dueByDocument)
            if (state.loaded) SpacedReviewEvidence(evidence, onOpenSources)
        }
        if (state.loaded && state.dueCount > 0) {
            BottomBar {
                Button(
                    onClick = actions::start,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(StartTag),
                ) {
                    Text(stringResource(R.string.reviews_start), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
private fun Loading() {
    val description = stringResource(R.string.reviews_loading)
    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.semantics { contentDescription = description })
    }
}

@Composable
private fun DueHero(state: ReviewsUiState) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = pluralStringResource(R.plurals.reviews_due_count, state.dueCount, state.dueCount),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.reviews_estimate, minutesLabel(state.estimatedMinutes)),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}

@Composable
private fun DueByDocument(documents: List<DocumentDue>) {
    if (documents.isEmpty()) return
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(
                text = stringResource(R.string.reviews_by_document),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() }.padding(bottom = 4.dp),
            )
            documents.forEach { document ->
                Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = document.title,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = pluralStringResource(R.plurals.reviews_document_cards, document.count, document.count),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Nothing is due: said calmly, with the day the next card comes back. */
@Composable
private fun NothingDue(state: ReviewsUiState) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.reviews_nothing_due),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            state.next?.let { Text(text = it.nextReviewText(), style = MaterialTheme.typography.bodyLarge) }
            Text(
                text = stringResource(R.string.reviews_nothing_due_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** No card at all: says where the cards come from. */
@Composable
private fun NoCards() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.reviews_no_cards_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            Text(text = stringResource(R.string.reviews_no_cards_body), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** The evidence badge of spaced review, which opens the sources, and one line on where the cards and the intervals come from. */
@Composable
private fun SpacedReviewEvidence(evidence: Evidence?, onOpenSources: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (evidence != null) {
            val action = stringResource(R.string.reviews_evidence_open)
            // The badge is 28 dp high: the row around it gives the finger a 48 dp target.
            Box(
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(EvidenceTag)
                        .clickable(role = Role.Button, onClickLabel = action, onClick = onOpenSources),
                contentAlignment = Alignment.CenterStart,
            ) {
                EvidenceBadge(level = evidence.level, scope = evidence.scope.takeIf { it.isNotBlank() })
            }
        }
        Text(
            text = stringResource(R.string.reviews_evidence_line),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The switch « Révision à voix haute ». */
@Composable
internal fun VoiceModeRow(on: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, compact: Boolean = false) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier =
                Modifier
                    .heightIn(min = 56.dp)
                    .toggleable(value = on, role = Role.Switch, onValueChange = onChange)
                    .testTag(VoiceSwitchTag)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.RecordVoiceOver, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.reviews_voice_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (!compact) {
                    Text(
                        text = stringResource(R.string.reviews_voice_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Switch(checked = on, onCheckedChange = null)
        }
    }
}

/** Why the voice stays off, and the way to choose or download a natural voice. Never a robotic voice instead. */
@Composable
internal fun VoiceNoticeBlock(notice: VoiceNotice, onOpenVoices: () -> Unit, language: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        InfoNote(text = notice.text(language))
        // An unknown language is settled in the document (Audio), not on the voices page: nothing is missing there.
        if (notice != VoiceNotice.LANGUAGE_UNKNOWN) {
            OutlinedButton(
                onClick = onOpenVoices,
                modifier = Modifier.heightIn(min = 48.dp).testTag(ChooseVoiceTag),
            ) {
                Text(stringResource(R.string.reviews_choose_voice))
            }
        }
    }
}

/** A bar fixed at the bottom of the screen for the main action, where the thumb is. */
@Composable
internal fun BottomBar(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
        shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) { content() }
    }
}
