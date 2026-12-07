package io.github.benidrissa.lectio.feature.practice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.ui.InfoNote

internal const val SaveAnswerTag = "practice-save-answer"
internal const val ThinkTag = "practice-think"
internal const val SkipTag = "practice-skip"
internal const val FlagTag = "practice-flag"

/**
 * One question to answer before seeing the answer: the three ways (type, dictate, think in one's head), skipping, and reporting a
 * bad question. Used before reading and in the optional mini-quiz at the end. The answer is never on this panel.
 */
@Composable
internal fun QuestionPanel(
    question: Question,
    position: Int,
    total: Int,
    why: String,
    answerLater: String,
    draft: AnswerDraft,
    onTextChange: (String) -> Unit,
    dictation: DictationUi,
    dictationAvailable: Boolean,
    onStartDictation: () -> Unit,
    onStopDictation: () -> Unit,
    onSave: () -> Unit,
    onThink: () -> Unit,
    onSkip: () -> Unit,
    onFlag: () -> Unit,
    notice: String?,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.practice_pre_progress, position, total),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            val kind = question.kind.shortLabel()
            val kindDescription = stringResource(R.string.practice_kind_description, kind)
            Text(
                text = kind,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { contentDescription = kindDescription },
            )
        }
        LinearProgressIndicator(
            progress = { position.toFloat() / total.coerceAtLeast(1) },
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics { },
        )
        if (notice != null) {
            InfoNote(text = notice, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        Text(
            text = question.text,
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, lineHeight = 26.sp),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(
                Icons.Outlined.Lightbulb,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Text(why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AnswerField(
            value = draft.text,
            onValueChange = onTextChange,
            dictation = dictation,
            dictationAvailable = dictationAvailable,
            onStartDictation = onStartDictation,
            onStopDictation = onStopDictation,
            label = stringResource(R.string.practice_answer_label),
            minLines = 2,
            extra = {
                Button(
                    onClick = onSave,
                    enabled = draft.text.isNotBlank(),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(SaveAnswerTag),
                ) {
                    Text(stringResource(R.string.practice_pre_save))
                }
            },
        )
        OutlinedButton(
            onClick = onThink,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(ThinkTag),
        ) {
            Icon(Icons.Outlined.Psychology, contentDescription = null, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.practice_pre_think), style = MaterialTheme.typography.labelLarge)
                Text(stringResource(R.string.practice_pre_think_note), style = MaterialTheme.typography.bodySmall)
            }
        }
        Text(
            text = answerLater,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onSkip, modifier = Modifier.heightIn(min = 48.dp).testTag(SkipTag)) {
                Text(stringResource(R.string.practice_pre_skip))
            }
            TextButton(onClick = onFlag, modifier = Modifier.heightIn(min = 48.dp).testTag(FlagTag)) {
                Icon(Icons.Outlined.Flag, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.practice_flag))
            }
        }
    }
}
