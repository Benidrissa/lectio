package io.github.benidrissa.lectio.feature.practice

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.benidrissa.lectio.ui.InfoNote

internal const val AnswerFieldTag = "practice-answer-field"
internal const val MicButtonTag = "practice-mic"
internal const val PartialWordsTag = "practice-partial-words"

/**
 * A text field and its microphone. The person types, or presses « Dicter »: the microphone permission is asked first, the words
 * heard show live, and what was recognised is added to the text, which stays editable. When dictation cannot work (no permission,
 * no recogniser, no offline language pack), the screen says so in a line and the typed way stays as it was.
 */
@Composable
internal fun AnswerField(
    value: String,
    onValueChange: (String) -> Unit,
    dictation: DictationUi,
    dictationAvailable: Boolean,
    onStartDictation: () -> Unit,
    onStopDictation: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    minLines: Int = 3,
    enabled: Boolean = true,
    fieldTag: String = AnswerFieldTag,
    extra: @Composable RowScope.() -> Unit = {},
) {
    val context = LocalContext.current
    var denied by rememberSaveable { mutableStateOf(false) }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            denied = !granted
            if (granted) onStartDictation()
        }
    val startOrAsk = {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            denied = false
            onStartDictation()
        } else {
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    val listening = dictation is DictationUi.Listening

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth().testTag(fieldTag),
            label = { Text(label) },
            minLines = minLines,
            enabled = enabled,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )
        // The microphone and the main action of the screen share a row: both stay in reach without scrolling.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (dictationAvailable) {
                if (listening) {
                    val stopDescription = stringResource(R.string.practice_dictate_stop_description)
                    Button(
                        onClick = onStopDictation,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(MicButtonTag)
                                .semantics { contentDescription = stopDescription },
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.practice_dictate_stop))
                    }
                } else {
                    val dictateDescription = stringResource(R.string.practice_dictate_description)
                    OutlinedButton(
                        onClick = startOrAsk,
                        enabled = enabled,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(MicButtonTag)
                                .semantics { contentDescription = dictateDescription },
                    ) {
                        Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.practice_dictate))
                    }
                }
            }
            extra()
        }
        if (!dictationAvailable) {
            Text(
                stringResource(R.string.practice_dictation_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when (dictation) {
            is DictationUi.Listening -> ListeningWords(dictation.partial)
            is DictationUi.Failed -> InfoNote(text = dictation.problem.message(), icon = Icons.Outlined.MicOff)
            DictationUi.Idle -> Unit
        }
        if (denied && !listening) {
            InfoNote(text = stringResource(R.string.practice_dictation_denied), icon = Icons.Outlined.MicOff)
        }
    }
}

@Composable
private fun DictationProblem.message(): String =
    stringResource(
        when (this) {
            DictationProblem.OFFLINE_PACK_MISSING -> R.string.practice_dictation_offline
            DictationProblem.NOTHING_HEARD -> R.string.practice_dictation_silent
            DictationProblem.OTHER -> R.string.practice_dictation_failed
        },
    )

/** The words heard so far, shown while the person is still speaking. */
@Composable
private fun ListeningWords(partial: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.practice_listening),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Text(
                text = partial.ifBlank { stringResource(R.string.practice_listening_wait) },
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag(PartialWordsTag),
            )
        }
    }
}
