package io.github.benidrissa.lectio.feature.reviews

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.ReviewCard
import io.github.benidrissa.lectio.model.ReviewGrade
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.LocalLectioColors

internal const val RevealTag = "reviews-reveal"
internal const val AnswerFieldTag = "reviews-answer-field"
internal const val DictateTag = "reviews-dictate"
internal const val StopListeningTag = "reviews-stop-listening"
internal const val AnswerNowTag = "reviews-answer-now"
internal const val RetryTag = "reviews-retry"
internal const val CorrectAnswerTag = "reviews-correct-answer"
internal const val PassageTag = "reviews-passage"
internal const val FlagTag = "reviews-flag"
internal const val ForgotTag = "reviews-grade-forgot"
internal const val GoodTag = "reviews-grade-good"
internal const val EasyTag = "reviews-grade-easy"
internal const val ProgressTag = "reviews-progress"

/** One card: its question, then (after the person has recalled) the answer and the quoted passage, then the three grades. */
@Composable
internal fun SessionContent(
    state: ReviewsUiState,
    session: ReviewSession,
    actions: ReviewsActions,
    onOpenPassage: (documentId: String, block: Int) -> Unit,
    onOpenVoices: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val card = session.card
    val focus = LocalFocusManager.current
    Column(modifier.fillMaxSize().imePadding()) {
        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ProgressHeader(session)
            QuestionCard(card)
            if (state.voiceMode || !session.revealed) {
                VoiceModeRow(on = state.voiceMode, onChange = actions::setVoiceMode, compact = true)
            }
            state.voiceNotice?.takeIf { state.voiceMode }?.let { VoiceNoticeBlock(it, onOpenVoices, language = state.voiceNoticeLanguage) }
            VoiceActivity(session, actions)
            session.dictation?.let { DictationProblem(it, actions) }
            if (!session.revealed) {
                AnswerInput(state, session, actions)
            } else {
                if (session.answer.isNotBlank()) YourAnswer(session.answer)
                AnswerCard(card.answer)
                PassageCard(card, onOpenPassage)
            }
            if (state.problem) InfoNote(text = stringResource(R.string.reviews_save_failed))
            FlagButton(onClick = actions::requestRemove)
        }
        BottomBar {
            if (!session.revealed) {
                Button(
                    onClick = {
                        focus.clearFocus()
                        actions.reveal()
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(RevealTag),
                ) {
                    Text(stringResource(R.string.reviews_show_answer), style = MaterialTheme.typography.titleMedium)
                }
            } else {
                GradeBar(session, actions)
            }
        }
    }
    if (session.confirmRemove) RemoveDialog(onConfirm = actions::confirmRemove, onCancel = actions::cancelRemove)
}

@Composable
private fun ProgressHeader(session: ReviewSession) {
    val position = session.position + 1
    val description = stringResource(R.string.reviews_progress_description, position, session.total)
    Column(Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.reviews_progress, position, session.total),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.testTag(ProgressTag).semantics { contentDescription = description },
        )
        LinearProgressIndicator(
            progress = { position.toFloat() / session.total.coerceAtLeast(1) },
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp).clearAndSetSemantics {},
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
            gapSize = 0.dp,
            drawStopIndicator = {},
        )
    }
}

@Composable
private fun QuestionCard(card: ReviewCard) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = card.documentTitle,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = card.question,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
        }
    }
}

/** The spoken-recall states: the question being read, the microphone open, the answer being read. */
@Composable
private fun VoiceActivity(session: ReviewSession, actions: ReviewsActions) {
    when {
        session.dictating -> ListeningPanel(session.partial, actions)
        session.voice == VoiceStep.SPEAKING_QUESTION ->
            ActivityPanel(
                icon = { Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(24.dp)) },
                message = stringResource(R.string.reviews_voice_speaking),
                actionLabel = stringResource(R.string.reviews_voice_answer_now),
                onAction = actions::answerNow,
                actionTag = AnswerNowTag,
            )
        session.voice == VoiceStep.SPEAKING_ANSWER ->
            ActivityPanel(
                icon = { Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(24.dp)) },
                message = stringResource(R.string.reviews_voice_reading_answer),
                actionLabel = stringResource(R.string.reviews_voice_stop),
                onAction = actions::stopVoice,
                actionTag = StopListeningTag,
            )
    }
}

@Composable
private fun ActivityPanel(
    icon: @Composable () -> Unit,
    message: String,
    actionLabel: String,
    onAction: () -> Unit,
    actionTag: String,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                icon()
                Spacer(Modifier.width(10.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            TextButton(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp).testTag(actionTag)) { Text(actionLabel) }
        }
    }
}

@Composable
private fun ListeningPanel(partial: String, actions: ReviewsActions) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.reviews_voice_listening),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Text(
                text = partial.ifBlank { stringResource(R.string.reviews_voice_listening_wait) },
                style = MaterialTheme.typography.bodyLarge,
                fontStyle = if (partial.isBlank()) FontStyle.Italic else FontStyle.Normal,
            )
            TextButton(onClick = actions::stopDictation, modifier = Modifier.heightIn(min = 48.dp).testTag(StopListeningTag)) {
                Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.reviews_voice_stop_listening))
            }
        }
    }
}

@Composable
private fun DictationProblem(notice: DictationNotice, actions: ReviewsActions) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        InfoNote(text = notice.text(), icon = Icons.Outlined.MicOff)
        if (notice == DictationNotice.NOTHING_HEARD) {
            OutlinedButton(onClick = actions::dictate, modifier = Modifier.heightIn(min = 48.dp).testTag(RetryTag)) {
                Text(stringResource(R.string.reviews_dictation_retry))
            }
        }
    }
}

/** Before the answer: the person may type or dictate it, or simply think it through, then look. */
@Composable
private fun AnswerInput(state: ReviewsUiState, session: ReviewSession, actions: ReviewsActions) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = session.answer,
            onValueChange = actions::setAnswer,
            modifier = Modifier.fillMaxWidth().testTag(AnswerFieldTag),
            label = { Text(stringResource(R.string.reviews_answer_label)) },
            supportingText = { Text(stringResource(R.string.reviews_answer_support)) },
            minLines = 3,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )
        if (!state.dictationAvailable) {
            Text(
                text = stringResource(R.string.reviews_dictation_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (!session.dictating && session.voice == VoiceStep.NONE) {
            OutlinedButton(onClick = actions::dictate, modifier = Modifier.heightIn(min = 48.dp).testTag(DictateTag)) {
                Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.reviews_dictate))
            }
        }
    }
}

@Composable
private fun YourAnswer(text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.reviews_your_answer),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(text = text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun AnswerCard(answer: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.reviews_correct_answer),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.semantics { heading() },
            )
            Text(text = answer, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag(CorrectAnswerTag))
        }
    }
}

/** The quoted passage, with the way to read it in the document. */
@Composable
private fun PassageCard(card: ReviewCard, onOpenPassage: (documentId: String, block: Int) -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = LocalLectioColors.current.answerPassage,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.reviews_passage_title),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.reviews_quote, card.quote),
                style = MaterialTheme.typography.bodyMedium,
                fontStyle = FontStyle.Italic,
            )
            TextButton(
                onClick = { onOpenPassage(card.documentId, card.passage.block) },
                modifier = Modifier.heightIn(min = 48.dp).testTag(PassageTag),
            ) {
                Text(stringResource(R.string.reviews_see_passage), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun FlagButton(onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp).testTag(FlagTag)) {
            Icon(Icons.Outlined.Flag, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.reviews_flag))
        }
    }
}

@Composable
private fun RemoveDialog(onConfirm: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.reviews_flag_title)) },
        text = { Text(stringResource(R.string.reviews_flag_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.reviews_flag_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.reviews_flag_cancel)) }
        },
    )
}

/** « Oublié », « Su », « Facile »: each says under it when the card comes back. */
@Composable
private fun GradeBar(session: ReviewSession, actions: ReviewsActions) {
    val colors = LocalLectioColors.current
    // With a large system font three buttons side by side get cramped: they stack instead.
    val stacked = LocalDensity.current.fontScale > 1.3f
    val enabled = !session.busy
    val buttons: List<GradeSpec> =
        listOf(
            GradeSpec(ReviewGrade.FORGOT, R.string.reviews_grade_forgot, colors.missed, colors.onMissed, ForgotTag),
            GradeSpec(ReviewGrade.GOOD, R.string.reviews_grade_good, colors.found, colors.onFound, GoodTag),
            GradeSpec(ReviewGrade.EASY, R.string.reviews_grade_easy, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer, EasyTag),
        )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.reviews_grade_prompt),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        if (stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                buttons.forEach { GradeButton(it, session.returnInDays(it.grade), enabled, { actions.grade(it.grade) }, Modifier.fillMaxWidth()) }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                buttons.forEach { GradeButton(it, session.returnInDays(it.grade), enabled, { actions.grade(it.grade) }, Modifier.weight(1f)) }
            }
        }
        Text(
            text = stringResource(R.string.reviews_grade_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private data class GradeSpec(val grade: ReviewGrade, val label: Int, val container: Color, val content: Color, val tag: String)

@Composable
private fun GradeButton(spec: GradeSpec, days: Int, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val label = stringResource(spec.label)
    val whenText = whenLabelForInterval(days).text()
    val description = stringResource(R.string.reviews_grade_description, label, whenText)
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        color = spec.container,
        contentColor = spec.content,
        modifier =
            modifier
                .heightIn(min = 72.dp)
                .testTag(spec.tag)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = description
                },
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(text = label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text(text = whenText, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
        }
    }
}
