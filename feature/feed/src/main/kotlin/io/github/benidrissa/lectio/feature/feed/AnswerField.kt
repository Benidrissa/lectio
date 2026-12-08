package io.github.benidrissa.lectio.feature.feed

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.benidrissa.lectio.ui.InfoNote

/**
 * The answer field and its microphone. RECORD_AUDIO is asked at the first touch of the microphone; what is heard is written into
 * the field by the view model and stays editable. A dictation that fails leaves a note and the typed way open.
 */
@Composable
internal fun AnswerField(
    value: String,
    onValueChange: (String) -> Unit,
    minWords: Int,
    dictationAvailable: Boolean,
    dictation: DictationUi,
    onStartDictation: () -> Unit,
    onStopDictation: () -> Unit,
    onDismissNote: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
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
    val label = stringResource(if (dictationAvailable) R.string.flux_answer_label else R.string.flux_answer_label_typed)
    val support = if (minWords > 1) pluralStringResource(R.plurals.flux_min_words, minWords, minWords) else null

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth().testTag(AnswerFieldTag),
            label = { Text(label) },
            supportingText = if (support == null) null else ({ Text(support) }),
            minLines = 3,
            enabled = enabled,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )
        if (dictationAvailable) {
            if (listening) {
                val stopDescription = stringResource(R.string.flux_dictate_stop_description)
                Button(
                    onClick = onStopDictation,
                    modifier = Modifier.heightIn(min = 48.dp).testTag(MicTag).semantics { contentDescription = stopDescription },
                ) {
                    Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.flux_dictate_stop))
                }
            } else {
                val dictateDescription = stringResource(R.string.flux_dictate_description)
                OutlinedButton(
                    onClick = startOrAsk,
                    enabled = enabled,
                    modifier = Modifier.heightIn(min = 48.dp).testTag(MicTag).semantics { contentDescription = dictateDescription },
                ) {
                    Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.flux_dictate))
                }
            }
        }
        when (dictation) {
            is DictationUi.Listening -> ListeningWords(dictation.partial)
            is DictationUi.Failed -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    InfoNote(text = stringResource(dictation.problem.message), icon = Icons.Outlined.MicOff, modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismissNote, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.flux_close)) }
                }
            }
            DictationUi.Idle -> Unit
        }
        if (denied && !listening) {
            InfoNote(text = stringResource(R.string.flux_dictation_denied), icon = Icons.Outlined.MicOff)
        }
    }
}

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
            Text(
                stringResource(R.string.flux_listening),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Text(text = partial.ifBlank { stringResource(R.string.flux_listening_wait) }, style = MaterialTheme.typography.bodyLarge)
        }
    }
}
