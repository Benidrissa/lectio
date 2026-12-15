package io.github.benidrissa.lectio.feature.tutor

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.School
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.tutor.TutorMessage
import io.github.benidrissa.lectio.tutor.TutorPassage
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.LectioTopBar
import io.github.benidrissa.lectio.ui.LocalGraph

internal const val TutorFieldTag = "tutor_field"
internal const val TutorSendTag = "tutor_send"
internal const val TutorStartHelpTag = "tutor_start_help"
internal const val TutorStartCheckTag = "tutor_start_check"
internal const val TutorOpeningTag = "tutor_opening"
internal const val TutorStartOpeningTag = "tutor_start_opening"
internal const val TutorPassageTag = "tutor_passage"
internal const val TutorPassageTextTag = "tutor_passage_text"
internal const val TutorMessagesTag = "tutor_messages"
internal const val TutorWaitingTag = "tutor_waiting"
internal const val TutorErrorTag = "tutor_error"
internal const val TutorSettingsTag = "tutor_open_settings"
internal const val TutorRestartTag = "tutor_restart"
internal const val TutorOverTag = "tutor_over"
internal const val TutorNeedsAiTag = "tutor_needs_ai"
internal const val TutorLocalNoticeTag = "tutor_local_notice"
internal const val TutorCountTag = "tutor_count"

internal fun tutorMessageTag(index: Int) = "tutor_message_$index"

private val Whitespace = Regex("\\s+")

/**
 * The Socratic tutor, opened from the reader on the passage that was on screen (blocks [firstBlock] to [lastBlock]): a short
 * conversation in which the model questions the reader before it explains.
 *
 * @param onOpenAiSettings opens the AI page of the settings, where the key and the agreement for the cloud model are given.
 * @param question a question the person missed elsewhere in the app (Flux), when the tutor is opened to come back to it: the talk
 * is then offered on that question. Null for the tutor opened from the reader.
 * @param given what the person answered to [question]; null when they said they did not know.
 */
@Composable
fun TutorScreen(
    documentId: String,
    firstBlock: Int,
    lastBlock: Int,
    onOpenAiSettings: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    question: String? = null,
    given: String? = null,
) {
    val graph = LocalGraph.current
    val opening = TutorOpening.of(question, given)
    val viewModel: TutorViewModel =
        viewModel(
            key = "tutor:$documentId:$firstBlock:$lastBlock:${opening?.hashCode()}",
            factory =
                viewModelFactory {
                    initializer {
                        TutorViewModel(
                            documentId = documentId,
                            firstBlock = firstBlock,
                            lastBlock = lastBlock,
                            documents = graph.documents,
                            ai = graph.ai,
                            opening = opening,
                        )
                    }
                },
        )
    val state by viewModel.state.collectAsStateWithLifecycle()
    TutorContent(
        ui = state,
        draft = viewModel.draft,
        onDraft = viewModel::onDraft,
        onSend = viewModel::send,
        onStart = viewModel::send,
        onRestart = viewModel::restart,
        onDismissError = viewModel::dismissError,
        onOpenAiSettings = onOpenAiSettings,
        onBack = onBack,
        modifier = modifier,
    )
}

@Composable
internal fun TutorContent(
    ui: TutorUi,
    draft: String,
    onDraft: (String) -> Unit,
    onSend: () -> Unit,
    onStart: (String) -> Unit,
    onRestart: () -> Unit,
    onDismissError: () -> Unit,
    onOpenAiSettings: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val talking = ui.phase == TutorPhase.READY
    Scaffold(
        modifier = modifier.imePadding(),
        topBar = {
            LectioTopBar(
                title = stringResource(R.string.tutor_title),
                onBack = onBack,
                actions = {
                    if (talking && ui.messages.isNotEmpty()) {
                        IconButton(onClick = onRestart, modifier = Modifier.size(48.dp).testTag(TutorRestartTag)) {
                            Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.tutor_restart))
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (talking && !ui.over) {
                MessageField(draft = draft, enabled = !ui.waiting, onDraft = onDraft, onSend = onSend)
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (ui.phase) {
                TutorPhase.LOADING -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                TutorPhase.MISSING -> Notice(stringResource(R.string.tutor_missing))
                TutorPhase.NO_TEXT -> Notice(stringResource(R.string.tutor_no_text))
                TutorPhase.NEEDS_AI -> NeedsAi(onOpenAiSettings)
                TutorPhase.READY -> ui.passage?.let { Conversation(ui, it, onStart, onRestart, onDismissError, onOpenAiSettings) }
            }
        }
    }
}

@Composable
private fun Conversation(
    ui: TutorUi,
    passage: TutorPassage,
    onStart: (String) -> Unit,
    onRestart: () -> Unit,
    onDismissError: () -> Unit,
    onOpenAiSettings: () -> Unit,
) {
    val list = rememberLazyListState()
    // The newest thing said is what the person came for: the list follows it.
    val items = ui.messages.size + (if (ui.waiting) 1 else 0) + (if (ui.error != null) 1 else 0) + (if (ui.over) 1 else 0)
    LaunchedEffect(items) {
        if (ui.messages.isNotEmpty()) list.animateScrollToItem(list.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1)
    }
    Column(Modifier.fillMaxSize()) {
        PassageCard(passage, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        LazyColumn(
            state = list,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag(TutorMessagesTag),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (ui.messages.isEmpty() && !ui.waiting) {
                item(key = "intro") { Intro(ui.opening, ui.engine, onStart) }
            }
            itemsIndexed(ui.messages) { index, message -> Bubble(message, Modifier.testTag(tutorMessageTag(index))) }
            if (ui.waiting) {
                item(key = "waiting") { Waiting() }
            }
            ui.error?.let { error ->
                item(key = "error") { ErrorCard(error, onDismissError, onOpenAiSettings) }
            }
            if (ui.over) {
                item(key = "over") { Over(onRestart) }
            }
            if (ui.messages.isNotEmpty() && !ui.over) {
                item(key = "count") {
                    Text(
                        stringResource(R.string.tutor_count, ui.sent, ui.limit),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().testTag(TutorCountTag),
                    )
                }
            }
        }
    }
}

/** The passage the conversation is about: one line when folded, the whole text when the person wants to read it again. */
@Composable
private fun PassageCard(passage: TutorPassage, modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    val action = stringResource(if (open) R.string.tutor_passage_hide else R.string.tutor_passage_show)
    Surface(
        modifier = modifier.fillMaxWidth().animateContentSize().testTag(TutorPassageTag),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(onClickLabel = action, role = Role.Button) { open = !open }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.AutoMirrored.Outlined.MenuBook, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        passage.heading.ifBlank { stringResource(R.string.tutor_passage_label) },
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!open) {
                        Text(
                            passage.text.replace(Whitespace, " "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (open) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(12.dp)) {
                    Text(passage.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.testTag(TutorPassageTextTag))
                    if (passage.cut) {
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.tutor_passage_cut), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** Before anything is said: what the tutor does, two ways to start, and what leaves the phone. Nothing is sent until the person acts. */
@Composable
private fun Intro(opening: TutorOpening?, engine: AiEngineKind?, onStart: (String) -> Unit) {
    val help = stringResource(R.string.tutor_start_help_message)
    val check = stringResource(R.string.tutor_start_check_message)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.School, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Text(
                stringResource(if (opening != null) R.string.tutor_opening_title else R.string.tutor_intro_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
        }
        Text(stringResource(R.string.tutor_intro_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (opening != null) {
            // The person came for this question: it is the one way in that is offered, beside the field.
            OpeningCard(opening, onStart)
        } else {
            Starter(Icons.AutoMirrored.Outlined.HelpOutline, R.string.tutor_start_help_title, R.string.tutor_start_help_text, TutorStartHelpTag) { onStart(help) }
            Starter(Icons.AutoMirrored.Outlined.FactCheck, R.string.tutor_start_check_title, R.string.tutor_start_check_text, TutorStartCheckTag) { onStart(check) }
        }
        Text(stringResource(R.string.tutor_start_or), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // Who answers, what leaves the phone, and what to expect of the answers: said before the first message.
        if (engine == AiEngineKind.LOCAL_MODEL) {
            InfoNote(stringResource(R.string.tutor_local_notice), icon = Icons.Outlined.PhoneAndroid, modifier = Modifier.testTag(TutorLocalNoticeTag))
        } else {
            InfoNote(stringResource(R.string.tutor_sent_notice), icon = Icons.Outlined.Cloud)
        }
    }
}

/** The question that was missed and what was answered, with the one button that starts the talk on it. */
@Composable
private fun OpeningCard(opening: TutorOpening, onStart: (String) -> Unit) {
    val message =
        if (opening.given != null) {
            stringResource(R.string.tutor_opening_message_given, opening.question, opening.given)
        } else {
            stringResource(R.string.tutor_opening_message_unknown, opening.question)
        }
    Surface(
        modifier = Modifier.fillMaxWidth().testTag(TutorOpeningTag),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.tutor_opening_label), style = MaterialTheme.typography.labelLarge)
            Text(opening.question, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                opening.given?.let { stringResource(R.string.tutor_opening_given, it) } ?: stringResource(R.string.tutor_opening_unknown),
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(onClick = { onStart(message) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(TutorStartOpeningTag)) {
                Text(stringResource(R.string.tutor_opening_start))
            }
        }
    }
}

@Composable
private fun Starter(icon: ImageVector, title: Int, text: Int, tag: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag(tag),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null)
            Spacer(Modifier.width(14.dp))
            Column {
                Text(stringResource(title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(stringResource(text), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** The tutor speaks from the left, the reader from the right, and a screen reader hears who said what. */
@Composable
internal fun Bubble(message: TutorMessage, modifier: Modifier = Modifier, pictureTag: String? = null, onOpenPicture: (String) -> Unit = {}) {
    val joined = message.picture != null || message.pictureMissing
    val spoken =
        when {
            message.fromTutor -> stringResource(R.string.tutor_message_tutor, message.text)
            joined && message.text.isBlank() -> stringResource(R.string.socratic_message_picture_only)
            joined -> stringResource(R.string.socratic_message_picture, message.text)
            else -> stringResource(R.string.tutor_message_reader, message.text)
        }
    Box(modifier.fillMaxWidth(), contentAlignment = if (message.fromTutor) Alignment.CenterStart else Alignment.CenterEnd) {
        Surface(
            // One thing to hear for one bubble: who speaks, then what is said.
            modifier = Modifier.widthIn(max = 320.dp).semantics(mergeDescendants = true) { contentDescription = spoken },
            shape =
                if (message.fromTutor) {
                    RoundedCornerShape(topStart = 4.dp, topEnd = 16.dp, bottomEnd = 16.dp, bottomStart = 16.dp)
                } else {
                    RoundedCornerShape(topStart = 16.dp, topEnd = 4.dp, bottomEnd = 16.dp, bottomStart = 16.dp)
                },
            color = if (message.fromTutor) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.primaryContainer,
            contentColor = if (message.fromTutor) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onPrimaryContainer,
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // The picture joined to the answer comes first, as it does for the tutor; a touch shows it large.
                message.picture?.let { path -> AnswerPicture(path, onOpen = { onOpenPicture(path) }, modifier = if (pictureTag != null) Modifier.testTag(pictureTag) else Modifier) }
                if (message.pictureMissing) {
                    Text(stringResource(R.string.socratic_picture_missing), style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic)
                }
                if (message.text.isNotBlank() || !joined) Text(message.text, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
internal fun Waiting(text: String = stringResource(R.string.tutor_waiting)) {
    Row(
        Modifier.testTag(TutorWaitingTag).semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun ErrorCard(error: TutorError, onDismiss: () -> Unit, onOpenAiSettings: () -> Unit) {
    // Only a message that was really put back in the field is said to be there.
    val text =
        when {
            error.pages == PagesTrouble.NOT_CUT -> stringResource(R.string.socratic_pages_not_cut)
            error.pages == PagesTrouble.LOST && error.kept -> stringResource(R.string.socratic_pages_lost) + " " + stringResource(R.string.tutor_error_kept)
            error.pages == PagesTrouble.LOST -> stringResource(R.string.socratic_pages_lost)
            error.message != null && error.kept -> error.message + " " + stringResource(R.string.tutor_error_kept)
            error.message != null -> error.message
            error.kept -> stringResource(R.string.tutor_error_general)
            else -> stringResource(R.string.socratic_error_general)
        }
    Surface(
        modifier = Modifier.fillMaxWidth().testTag(TutorErrorTag).semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 4.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = 8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (error.needsSettings) {
                    TextButton(onClick = onOpenAiSettings, modifier = Modifier.heightIn(min = 48.dp).testTag(TutorSettingsTag)) {
                        Text(stringResource(R.string.tutor_open_settings), color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.tutor_error_dismiss), color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }
    }
}

@Composable
private fun Over(onRestart: () -> Unit) {
    Column(Modifier.fillMaxWidth().testTag(TutorOverTag), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.tutor_over), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = onRestart, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.tutor_restart))
        }
    }
}

@Composable
internal fun MessageField(draft: String, enabled: Boolean, onDraft: (String) -> Unit, onSend: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = onDraft,
                modifier = Modifier.weight(1f).testTag(TutorFieldTag),
                placeholder = { Text(stringResource(R.string.tutor_field_hint)) },
                enabled = enabled,
                maxLines = 5,
                shape = RoundedCornerShape(24.dp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            Spacer(Modifier.width(8.dp))
            FilledIconButton(
                onClick = onSend,
                enabled = enabled && draft.isNotBlank(),
                modifier = Modifier.padding(bottom = 4.dp).size(48.dp).testTag(TutorSendTag),
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.tutor_send))
            }
        }
    }
}

@Composable
private fun NeedsAi(onOpenAiSettings: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).testTag(TutorNeedsAiTag),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.Cloud, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
        Text(stringResource(R.string.tutor_needs_ai_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        Text(stringResource(R.string.tutor_needs_ai_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = onOpenAiSettings, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(TutorSettingsTag)) {
            Text(stringResource(R.string.tutor_open_settings))
        }
    }
}

@Composable
internal fun Notice(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
