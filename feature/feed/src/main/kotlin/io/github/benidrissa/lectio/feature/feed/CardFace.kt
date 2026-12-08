package io.github.benidrissa.lectio.feature.feed

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.Verdict

/**
 * One page of the feed: the source chip and the question, then what the phase of the card shows. It scrolls, so that the keyboard
 * and a large font never hide a button.
 */
@Composable
internal fun CardPage(card: FluxCard, state: FluxState, vm: FluxViewModel, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SourceChip(card.item)
        if (card.breather) BreatherLabel()
        Text(card.item.prompt, style = MaterialTheme.typography.titleLarge)
        when (card.phase) {
            CardPhase.ASKING -> faceOf(card.item.kind).Ask(card, state, vm)
            CardPhase.GRADING -> GradingBody(card, vm)
            CardPhase.ANSWERED -> Feedback(card, state, vm)
            CardPhase.SKIPPED -> SkippedBody(vm)
        }
    }
}

/** « Chimie organique · §3 »: where the idea comes from. */
@Composable
private fun SourceChip(item: FeedItem) {
    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
        Text(
            text = stringResource(R.string.flux_source_chip, item.fact.documentTitle, item.fact.section),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

/** The asking face of a plain card: field, bet buttons and the small text buttons. */
@Composable
internal fun AskingBody(card: FluxCard, state: FluxState, vm: FluxViewModel) {
    AnswerField(
        value = card.text,
        onValueChange = vm::type,
        minWords = card.item.minWords,
        dictationAvailable = state.dictationAvailable,
        dictation = state.dictation,
        onStartDictation = vm::startDictation,
        onStopDictation = vm::stopDictation,
        onDismissNote = vm::dismissDictationNote,
        enabled = !card.submitting,
    )
    if (card.rejected) {
        Text(
            text = card.rejectedMessage ?: stringResource(R.string.flux_rejected),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag(RejectedTag).semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    val hint = card.hint
    if (hint != null) {
        val letters = pluralStringResource(R.plurals.flux_hint_letters, hint.letters, hint.letters)
        Text(
            text = stringResource(R.string.flux_hint_shown, hint.text(letters)),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.testTag(HintTextTag),
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = { vm.answer(Confidence.UNSURE) },
            enabled = state.canAnswer,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(UnsureTag),
        ) { Text(stringResource(R.string.flux_unsure)) }
        Button(
            onClick = { vm.answer(Confidence.SURE) },
            enabled = state.canAnswer,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(SureTag),
        ) { Text(stringResource(R.string.flux_sure)) }
    }
    Column {
        if (card.hintAvailable) {
            TextButton(onClick = vm::useHint, enabled = !card.submitting, modifier = Modifier.heightIn(min = 48.dp).testTag(HintTag)) {
                Text(stringResource(R.string.flux_hint_button))
            }
        }
        Row {
            TextButton(onClick = vm::decline, enabled = !card.submitting, modifier = Modifier.heightIn(min = 48.dp).testTag(DeclineTag)) {
                Text(stringResource(R.string.flux_decline))
            }
            TextButton(onClick = vm::skip, enabled = !card.submitting, modifier = Modifier.heightIn(min = 48.dp).testTag(SkipTag)) {
                Text(stringResource(R.string.flux_skip))
            }
        }
    }
}

/** A long answer, or self-evaluation: the answer and the source are shown and the person judges themselves. Nothing is recorded yet. */
@Composable
private fun GradingBody(card: FluxCard, vm: FluxViewModel) {
    Text(stringResource(R.string.flux_grade_prompt), style = MaterialTheme.typography.bodyMedium)
    AnswerPair(given = card.text, expected = card.item.expected)
    LabeledText(stringResource(R.string.flux_source), card.item.fact.sentence)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        GradeButton(R.string.flux_grade_right, GradeRightTag, !card.submitting, Modifier.weight(1f)) { vm.grade(Verdict.RIGHT) }
        GradeButton(R.string.flux_grade_partial, GradePartialTag, !card.submitting, Modifier.weight(1f)) { vm.grade(Verdict.PARTIAL) }
        GradeButton(R.string.flux_grade_wrong, GradeWrongTag, !card.submitting, Modifier.weight(1f)) { vm.grade(Verdict.WRONG) }
    }
}

@Composable
private fun GradeButton(label: Int, tag: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 48.dp).testTag(tag)) {
        Text(stringResource(label))
    }
}

/** The card was passed: the view model moves on at once; this only shows while it does. */
@Composable
private fun SkippedBody(vm: FluxViewModel) {
    Text(stringResource(R.string.flux_skipped), style = MaterialTheme.typography.bodyMedium)
    Button(onClick = vm::next, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(NextTag)) {
        Text(stringResource(R.string.flux_next))
    }
}

/** « Votre réponse » beside « Réponse ». */
@Composable
internal fun AnswerPair(given: String?, expected: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        if (given != null) LabeledText(stringResource(R.string.flux_your_answer), given, Modifier.weight(1f))
        LabeledText(stringResource(R.string.flux_expected), expected, Modifier.weight(1f))
    }
}

@Composable
internal fun LabeledText(label: String, text: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}
