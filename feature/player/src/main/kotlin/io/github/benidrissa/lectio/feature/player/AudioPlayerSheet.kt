package io.github.benidrissa.lectio.feature.player

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.Technique
import io.github.benidrissa.lectio.ui.LocalGraph
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** How often the time left on the sleep timer is looked at. It is shown in whole minutes, so a few seconds are enough. */
private const val TICK_MILLIS = 5_000L

/**
 * The full audio player, as a modal bottom sheet over the reader: the sentence being spoken, the transport buttons, the speed, the
 * sleep timer, the voice, the preparation of the whole audio and the note "Lire ou écouter ?". It follows `LocalGraph.current.audio`
 * and takes the text of the sentence from the document (`graph.documents.content`), which it keeps while the sheet is open.
 *
 * @param onDismiss called when the sheet is closed, by the person or because the voice stopped.
 * @param onOpenVoices opens the screen where the voice is chosen ("Changer de voix").
 * @param onOpenSources opens the sources of the evidence note.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioPlayerSheet(
    onDismiss: () -> Unit,
    onOpenVoices: () -> Unit,
    onOpenSources: () -> Unit,
) {
    val graph = LocalGraph.current
    val audio = graph.audio
    val state by audio.state.collectAsStateWithLifecycle()
    val settings by graph.settings.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
    val voices by graph.voices.voices.collectAsStateWithLifecycle()
    val evidence = remember(graph.coach) { graph.coach.evidence(Technique.LISTENING) }

    // The text is read once for the document and kept while the sheet is open: the sentence is looked up at every step of the voice.
    val cache = remember(graph.documents) { ContentCache(graph.documents) }
    val content by produceState<DocumentContent?>(null, cache, state.documentId) {
        value = null
        value = cache.get(state.documentId)
    }
    val sentence = rememberShownSentence(state, spokenText(content, state.block, state.sentence))
    val now = rememberTickingNow(state.sleepTimerEndsAt)

    // The voice's own factor, when the state does not carry it: the list of voices holds the measure made on this phone.
    val voiceFactor =
        state.voice?.let { voice -> voice.realTimeFactor ?: voices.firstOrNull { it.id == voice.id }?.realTimeFactor }

    // When the voice stops from outside (the notification, the end of the sleep timer, another screen), the sheet has nothing left to show.
    val dismiss by rememberUpdatedState(onDismiss)
    var wasActive by remember { mutableStateOf(false) }
    LaunchedEffect(state.status) {
        if (state.status != AudioStatus.IDLE) wasActive = true else if (wasActive) dismiss()
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        AudioPlayerContent(
            state = state,
            controller = audio,
            sentence = sentence,
            reader = settings.reader,
            voiceFactor = voiceFactor,
            evidence = evidence,
            now = { now.value },
            onDismiss = onDismiss,
            onOpenVoices = onOpenVoices,
            onOpenSources = onOpenSources,
        )
    }
}

/**
 * The sentence to show: the one being spoken, or, for the short moment between two items (a signal between sections), the last one,
 * so that the text does not blink. Nothing is kept once the voice has ended or stopped.
 */
@Composable
private fun rememberShownSentence(state: AudioState, spoken: String?): String? {
    var last by remember(state.documentId) { mutableStateOf<String?>(null) }
    LaunchedEffect(spoken) {
        if (spoken != null) last = spoken
    }
    val keeps = state.status == AudioStatus.PLAYING || state.status == AudioStatus.PAUSED || state.status == AudioStatus.BUFFERING
    return spoken ?: if (keeps) last else null
}

/**
 * The time of the phone, renewed every few seconds while a sleep timer runs, so that the time left can be shown. Without a timer
 * nothing runs; when the timer's time is up the loop ends.
 */
@Composable
private fun rememberTickingNow(endsAt: Long?): State<Long> {
    val now = remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(endsAt) {
        if (endsAt == null) return@LaunchedEffect
        while (isActive) {
            now.longValue = System.currentTimeMillis()
            if (now.longValue >= endsAt) break
            delay(TICK_MILLIS)
        }
    }
    return now
}
