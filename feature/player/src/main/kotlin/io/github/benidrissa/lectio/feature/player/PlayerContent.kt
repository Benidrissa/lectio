package io.github.benidrissa.lectio.feature.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Replay30
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.TimerOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.benidrissa.lectio.model.AudioController
import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.Evidence
import io.github.benidrissa.lectio.model.ReaderFont
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.ui.EvidenceBadge
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.LocalLectioColors
import io.github.benidrissa.lectio.ui.VisualDropdown
import io.github.benidrissa.lectio.ui.VisualOption
import io.github.benidrissa.lectio.ui.formatThousands
import io.github.benidrissa.lectio.ui.minutesLabel
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val SHEET_TAG = "player_sheet"
internal const val SENTENCE_TAG = "player_sentence"
internal const val PLAY_TAG = "player_play"
internal const val BACK30_TAG = "player_back30"
internal const val BACK10_TAG = "player_back10"
internal const val FORWARD10_TAG = "player_forward10"
internal const val FORWARD30_TAG = "player_forward30"
internal const val REPEAT_TAG = "player_repeat"
internal const val STOP_TAG = "player_stop"
internal const val POSITION_TAG = "player_position"
internal const val SPEED_VALUE_TAG = "player_speed_value"
internal const val SPEED_SLIDER_TAG = "player_speed_slider"
internal const val SPEED_REMINDER_TAG = "player_speed_reminder"
internal const val SLEEP_LEFT_TAG = "player_sleep_left"
internal const val SLEEP_CANCEL_TAG = "player_sleep_cancel"
internal const val VOICE_NAME_TAG = "player_voice_name"
internal const val VOICE_CHANGE_TAG = "player_voice_change"
internal const val PREPARE_TAG = "player_prepare"
internal const val PREPARE_SUGGESTION_TAG = "player_prepare_suggestion"
internal const val PREPARE_PROGRESS_TAG = "player_prepare_progress"
internal const val SKIM_NOTE_TAG = "player_skim_note"
internal const val EVIDENCE_TAG = "player_evidence"
internal const val ERROR_TAG = "player_error"

/**
 * Everything the sheet shows, as a column that scrolls. It is separate from the sheet itself so that tests and screenshots can
 * place it anywhere: the sheet adds only the window around it.
 *
 * @param sentence the text of the sentence being spoken, already looked up in the document, or null when there is none.
 * @param now the time of the phone, read only by the sleep timer's line so that only that line changes as time passes.
 */
@Composable
internal fun AudioPlayerContent(
    state: AudioState,
    controller: AudioController,
    sentence: String?,
    reader: ReaderSettings,
    voiceFactor: Float?,
    evidence: Evidence,
    now: () -> Long,
    onDismiss: () -> Unit,
    onOpenVoices: () -> Unit,
    onOpenSources: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                // The last control stays clear of the gesture bar.
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp)
                .testTag(SHEET_TAG),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Header(state.title)
        if (state.status == AudioStatus.IDLE) {
            Text(stringResource(R.string.player_idle), style = MaterialTheme.typography.bodyLarge)
            OutlinedButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.player_close))
            }
        } else {
            state.shownError()?.let { ErrorBanner(it, onOpenVoices) }
            if (state.skim) {
                InfoNote(text = stringResource(R.string.player_skim_note), modifier = Modifier.testTag(SKIM_NOTE_TAG))
            }
            // After a failure there is nothing to show in the card: the banner above says what happened.
            if (sentence != null || !state.hasFailed()) SentenceCard(state, sentence, reader)
            // After a failure the jump and repeat buttons would do nothing: only the retry (when it can help) and stop remain.
            if (!state.hasFailed()) PositionControl(state, controller)
            TransportRow(state, controller)
            ExtraButtons(controller, onDismiss, showRepeat = !state.hasFailed())
            SpeedCard(state, controller)
            SleepCard(state, controller, now)
            VoiceCard(state, onOpenVoices)
            // What is said is given as the listening advances (a translation, never made for a whole document; the sentences an AI
            // chooses for the skim): there is nothing to prepare ahead.
            if (state.preparable) PrepareCard(state, controller, voiceFactor)
        }
        EvidenceCard(evidence, onOpenSources)
    }
}

@Composable
private fun Header(title: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.player_sheet_title),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        if (title.isNotBlank()) {
            Text(text = title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ErrorBanner(error: AudioError, onOpenVoices: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag(ERROR_TAG),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Filled.ErrorOutline, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    text = error.message(),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (error.isAboutVoice()) {
                TextButton(
                    onClick = onOpenVoices,
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer),
                ) {
                    Text(stringResource(R.string.player_voice_choose))
                }
            }
        }
    }
}

// ---- the spoken sentence ---------------------------------------------------------------------------------------------------

/**
 * The sentence being spoken, large, on the same colour as the highlight in the reader. Its height does not depend on the sentence,
 * so that the buttons below do not move from one sentence to the next.
 */
@Composable
private fun SentenceCard(state: AudioState, sentence: String?, reader: ReaderSettings) {
    val scale = reader.fontScale.coerceIn(0.8f, 2f)
    val size = (20f * scale).sp
    val shown = sentence != null
    val text =
        sentence
            ?: stringResource(
                when (state.status) {
                    AudioStatus.PREPARING -> R.string.player_status_preparing
                    AudioStatus.ENDED -> R.string.player_sentence_ended
                    else -> R.string.player_sentence_hint
                },
            )
    Surface(
        modifier = Modifier.fillMaxWidth().height(if (scale > 1.25f) 280.dp else 200.dp).testTag(SENTENCE_TAG),
        shape = RoundedCornerShape(16.dp),
        color = LocalLectioColors.current.spoken,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        // A long sentence scrolls inside its card; a new sentence starts from its top.
        val scroll = remember(text) { ScrollState(0) }
        Box(modifier = Modifier.fillMaxWidth().verticalScroll(scroll).padding(18.dp), contentAlignment = Alignment.CenterStart) {
            Text(
                text = text,
                modifier = Modifier.fillMaxWidth(),
                style =
                    MaterialTheme.typography.bodyLarge.copy(
                        fontSize = size,
                        lineHeight = size * reader.lineSpacing.coerceIn(1.2f, 2f),
                        fontFamily = if (reader.font == ReaderFont.SERIF) FontFamily.Serif else FontFamily.SansSerif,
                    ),
                color = if (shown) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Start,
            )
        }
    }
}

/** "Passage 12 sur 120" and a slider to move there. The voice only jumps when the finger is lifted. */
@Composable
private fun PositionControl(state: AudioState, controller: AudioController) {
    if (state.total <= 1) return
    var dragging by remember { mutableFloatStateOf(-1f) }
    val last = state.total - 1
    val value = if (dragging >= 0f) dragging else state.index.coerceIn(0, last).toFloat()
    val shownPosition = value.roundToInt().coerceIn(0, last) + 1
    val label = stringResource(R.string.player_position_label)
    val progress = stringResource(R.string.player_progress_state, formatThousands(shownPosition), formatThousands(state.total))
    Column {
        Text(text = progress, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(
            value = value,
            onValueChange = { dragging = it },
            onValueChangeFinished = {
                if (dragging >= 0f) controller.seekTo(dragging.roundToInt().coerceIn(0, last))
                dragging = -1f
            },
            valueRange = 0f..last.toFloat(),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(POSITION_TAG)
                    .semantics {
                        contentDescription = label
                        stateDescription = progress
                    },
        )
    }
}

// ---- the transport buttons -------------------------------------------------------------------------------------------------

@Composable
private fun TransportRow(state: AudioState, controller: AudioController) {
    val pausing = state.wantsToPlay()
    val playDescription =
        stringResource(
            when {
                state.hasFailed() -> R.string.player_retry
                pausing -> R.string.player_pause
                else -> R.string.player_play
            },
        )
    val failed = state.hasFailed()
    if (failed && !state.canRetry()) return
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (failed) Arrangement.Center else Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!failed) SkipButton(Icons.Filled.Replay30, stringResource(R.string.player_back30_label), stringResource(R.string.player_back30), BACK30_TAG) {
            controller.rewind(30)
        }
        if (!failed) SkipButton(Icons.Filled.Replay10, stringResource(R.string.player_back10_label), stringResource(R.string.player_back10), BACK10_TAG) {
            controller.rewind(10)
        }
        FilledIconButton(
            onClick = { if (pausing) controller.pause() else controller.play() },
            modifier = Modifier.size(72.dp).testTag(PLAY_TAG),
            colors =
                IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
        ) {
            Icon(
                imageVector = if (pausing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = playDescription,
                modifier = Modifier.size(44.dp),
            )
        }
        if (!failed) SkipButton(Icons.Filled.Forward10, stringResource(R.string.player_forward10_label), stringResource(R.string.player_forward10), FORWARD10_TAG) {
            controller.forward(10)
        }
        if (!failed) SkipButton(Icons.Filled.Forward30, stringResource(R.string.player_forward30_label), stringResource(R.string.player_forward30), FORWARD30_TAG) {
            controller.forward(30)
        }
    }
}

/** A button that jumps in time: an icon with its label under it ("−10 s"), which a screen reader says in full. */
@Composable
private fun SkipButton(icon: ImageVector, label: String, description: String, tag: String, onClick: () -> Unit) {
    Column(
        modifier =
            Modifier
                .defaultMinSize(minWidth = 56.dp, minHeight = 56.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .semantics(mergeDescendants = true) { contentDescription = description }
                .testTag(tag)
                .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.clearAndSetSemantics {})
    }
}

@Composable
private fun ExtraButtons(controller: AudioController, onDismiss: () -> Unit, showRepeat: Boolean) {
    // Both buttons are as tall as the taller one, whether or not "Répéter la phrase" wraps on a narrow phone.
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        if (showRepeat) {
            OutlinedButton(
                onClick = controller::repeatSentence,
                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp).testTag(REPEAT_TAG),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Icon(Icons.Filled.RepeatOne, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.player_repeat), textAlign = TextAlign.Center)
            }
        }
        val stopDescription = stringResource(R.string.player_stop_description)
        OutlinedButton(
            onClick = {
                controller.stop()
                onDismiss()
            },
            modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp).testTag(STOP_TAG).semantics { contentDescription = stopDescription },
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.player_stop), textAlign = TextAlign.Center)
        }
    }
}

// ---- the cards -------------------------------------------------------------------------------------------------------------

@Composable
private fun SectionCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text = text, style = MaterialTheme.typography.titleMedium, modifier = modifier.semantics { heading() })
}

/** The speed from 0,8× to 2× in steps of a tenth, a few quick values, and the reminder above 1,5×. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeedCard(state: AudioState, controller: AudioController) {
    // The finger's value shows at once; the controller's answer follows.
    var dragging by remember { mutableFloatStateOf(0f) }
    val shown = if (dragging > 0f) dragging else state.speed
    val sliderLabel = stringResource(R.string.player_speed_slider)
    val spoken = spokenSpeed(shown)
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle(stringResource(R.string.player_section_speed), Modifier.weight(1f))
            Text(
                text = formatSpeed(shown),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.testTag(SPEED_VALUE_TAG).semantics { contentDescription = spoken },
            )
        }
        Slider(
            value = shown.coerceIn(MIN_SPEED, MAX_SPEED),
            onValueChange = { raw ->
                val snapped = snapSpeed(raw)
                dragging = snapped
                // Only a new tenth is sent, not every pixel of the drag.
                if (snapped != shown) controller.setSpeed(snapped)
            },
            onValueChangeFinished = { dragging = 0f },
            valueRange = MIN_SPEED..MAX_SPEED,
            steps = SPEED_SLIDER_STEPS,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(SPEED_SLIDER_TAG)
                    .semantics {
                        contentDescription = sliderLabel
                        stateDescription = spoken
                    },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            QUICK_SPEEDS.forEach { speed ->
                val description = spokenSpeed(speed)
                FilterChip(
                    selected = abs(shown - speed) < 0.05f,
                    onClick = {
                        dragging = 0f
                        controller.setSpeed(speed)
                    },
                    label = { Text(formatSpeed(speed)) },
                    modifier = Modifier.semantics { contentDescription = description },
                )
            }
        }
        if (isAboveWarningSpeed(shown)) {
            InfoNote(text = stringResource(R.string.player_speed_reminder), modifier = Modifier.testTag(SPEED_REMINDER_TAG))
        }
    }
}

/** The sleep timer: off, 5, 15, 30 or 60 minutes, and the time left once it is set. */
@Composable
private fun SleepCard(state: AudioState, controller: AudioController, now: () -> Long) {
    val endsAt = state.sleepTimerEndsAt
    // The option the person picked, kept so that it does not slide to the next one as the minutes go by.
    var chosen by rememberSaveable { mutableStateOf(0) }
    // Reading the clock here, and only here, is what lets the countdown change without redrawing the whole sheet.
    val minutesLeft = endsAt?.let { sleepMinutesLeft(it, now()) }
    val selected =
        when {
            endsAt == null -> 0
            chosen > 0 && (minutesLeft ?: 0) <= chosen -> chosen
            else -> nearestSleepOption(minutesLeft ?: 0)
        }
    val options =
        SLEEP_OPTIONS.map { minutes ->
            VisualOption(
                value = minutes,
                icon = if (minutes == 0) Icons.Outlined.TimerOff else Icons.Outlined.Timer,
                title = stringResource(sleepTitleRes(minutes)),
                description = stringResource(sleepDescriptionRes(minutes)),
            )
        }
    SectionCard {
        VisualDropdown(
            label = stringResource(R.string.player_section_sleep),
            options = options,
            selected = selected,
            onSelect = { minutes ->
                chosen = minutes
                controller.setSleepTimer(minutes.takeIf { it > 0 })
            },
        )
        if (endsAt != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text =
                        if ((minutesLeft ?: 0) == 0) {
                            stringResource(R.string.player_sleep_left_soon)
                        } else {
                            stringResource(R.string.player_sleep_left, minutesLabel(minutesLeft ?: 0))
                        },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f).testTag(SLEEP_LEFT_TAG),
                )
                TextButton(
                    onClick = {
                        chosen = 0
                        controller.setSleepTimer(null)
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag(SLEEP_CANCEL_TAG),
                ) {
                    Text(stringResource(R.string.player_sleep_cancel))
                }
            }
        }
    }
}

/** The voice in use, how it is made, the line that says it is generated by an AI, and the way to change it. */
@Composable
private fun VoiceCard(state: AudioState, onOpenVoices: () -> Unit) {
    val voice = state.voice
    SectionCard {
        SectionTitle(stringResource(R.string.player_section_voice))
        if (voice != null) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(voice.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag(VOICE_NAME_TAG))
                Text(
                    text = stringResource(voice.engine.labelRes()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(stringResource(R.string.player_ai_voice), style = MaterialTheme.typography.bodyMedium)
        } else {
            Text(stringResource(R.string.player_voice_none_for_language), style = MaterialTheme.typography.bodyMedium)
        }
        OutlinedButton(
            onClick = onOpenVoices,
            modifier = Modifier.heightIn(min = 48.dp).testTag(VOICE_CHANGE_TAG),
        ) {
            Icon(Icons.Filled.RecordVoiceOver, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(if (voice != null) R.string.player_voice_change else R.string.player_voice_choose))
        }
    }
}

/** "Préparer tout l'audio": makes the whole voice ahead and keeps it, for a slow phone or an uninterrupted listen. */
@Composable
private fun PrepareCard(state: AudioState, controller: AudioController, voiceFactor: Float?) {
    var requested by rememberSaveable { mutableStateOf(false) }
    val complete = state.isFullyPrepared()
    val running = requested && !complete && state.error != AudioError.STORAGE_FULL
    SectionCard {
        SectionTitle(stringResource(R.string.player_section_prepare))
        Text(stringResource(R.string.player_prepare_why), style = MaterialTheme.typography.bodyMedium)
        if (shouldSuggestPreparing(voiceFactor)) {
            InfoNote(
                text = stringResource(R.string.player_prepare_suggest),
                icon = Icons.Outlined.Lightbulb,
                modifier = Modifier.testTag(PREPARE_SUGGESTION_TAG),
            )
        }
        if (state.total > 0 && state.preparedItems > 0) {
            val text =
                stringResource(
                    R.string.player_prepare_progress,
                    formatThousands(state.preparedItems.coerceAtMost(state.total)),
                    formatThousands(state.total),
                )
            LinearProgressIndicator(
                progress = { preparedFraction(state.preparedItems, state.total) },
                modifier = Modifier.fillMaxWidth().testTag(PREPARE_PROGRESS_TAG).semantics { stateDescription = text },
            )
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (complete) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.player_prepare_done), style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            Button(
                onClick = {
                    requested = true
                    controller.prepareAll()
                },
                enabled = !running,
                modifier = Modifier.heightIn(min = 48.dp).testTag(PREPARE_TAG),
            ) {
                Icon(Icons.Filled.Bolt, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(if (running) R.string.player_prepare_running else R.string.player_prepare_button))
            }
        }
    }
}

/** "Lire ou écouter ?": what research says about listening, with its evidence badge. Touching the badge opens the sources. */
@Composable
private fun EvidenceCard(evidence: Evidence, onOpenSources: () -> Unit) {
    SectionCard(modifier = Modifier.testTag(EVIDENCE_TAG)) {
        SectionTitle(stringResource(R.string.player_section_evidence))
        // The badge is small: the box around it gives it a full-size target.
        Box(
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .clickable(role = Role.Button, onClick = onOpenSources),
            contentAlignment = Alignment.CenterStart,
        ) {
            EvidenceBadge(level = evidence.level, scope = evidence.scope.takeIf { it.isNotBlank() }, onClick = onOpenSources)
        }
        Text(evidence.summary, style = MaterialTheme.typography.bodyMedium)
        if (evidence.caveat.isNotBlank()) {
            Text(evidence.caveat, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onOpenSources, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.player_sources))
        }
    }
}
