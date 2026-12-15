package io.github.benidrissa.lectio.feature.tutor

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Timelapse
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.tutor.SocraticUnit
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.LectioTopBar
import io.github.benidrissa.lectio.ui.zoom.PictureViewer
import io.github.benidrissa.lectio.ui.LocalGraph
import io.github.benidrissa.lectio.ui.wordsLabel
import java.util.Locale

internal const val SocraticListTag = "socratic_list"
internal const val SocraticProposedTag = "socratic_proposed"
internal const val SocraticStartTag = "socratic_start"
internal const val SocraticReadTag = "socratic_read"
internal const val SocraticProgressTag = "socratic_progress"
internal const val SocraticDoneTag = "socratic_done"
internal const val SocraticNextTag = "socratic_next"
internal const val SocraticMenuTag = "socratic_menu"
internal const val SocraticMenuReadTag = "socratic_menu_read"
internal const val SocraticFinishTag = "socratic_finish"
internal const val SocraticRestartTag = "socratic_restart"
internal const val SocraticConfirmTag = "socratic_confirm"
internal const val SocraticNeedsCloudTag = "socratic_needs_cloud"
internal const val SocraticSpentTag = "socratic_spent"
internal const val SocraticStatusTag = "socratic_status"
internal const val SocraticBusyTag = "socratic_busy"
internal const val SocraticPagesTag = "socratic_pages"
internal const val SocraticPagesNoticeTag = "socratic_pages_notice"
internal const val SocraticViewerTag = "socratic_viewer"
internal const val SocraticMicTag = "socratic_mic"
internal const val SocraticHeardTag = "socratic_heard"
internal const val SocraticReadAloudTag = "socratic_read_aloud"
internal const val SocraticSpeechNoticeTag = "socratic_speech_notice"
internal const val SocraticDictationNoticeTag = "socratic_dictation_notice"
internal const val SocraticVoicesTag = "socratic_open_voices"

internal fun socraticListenTag(index: Int) = "socratic_listen_$index"

internal fun socraticChapterTag(key: String) = "socratic_chapter_$key"

/**
 * The Socratic tutor on a document: a way to master it without reading it. The screen lists the chapters with how far each went,
 * and holds the conversation of the chapter that is open; the tutor has the chapter, plans its ideas and brings them in one by
 * one with questions. Only the online model answers.
 *
 * @param onOpenAiSettings opens the AI page of the settings, where the key and the agreement for the online model are given.
 * @param onOpenPassage opens the book in the reader at a block: the chapter itself stays one touch away.
 * @param onOpenVoices opens the voices page of the settings, where the voice that reads the tutor's messages is chosen.
 */
@Composable
fun SocraticScreen(
    documentId: String,
    onOpenAiSettings: () -> Unit,
    onOpenPassage: (block: Int) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenVoices: () -> Unit = {},
) {
    val graph = LocalGraph.current
    val speechTitle = stringResource(R.string.socratic_title)
    val viewModel: SocraticViewModel =
        viewModel(
            key = "socratic:$documentId",
            factory =
                viewModelFactory {
                    initializer {
                        SocraticViewModel(
                            documentId = documentId,
                            documents = graph.documents,
                            ai = graph.ai,
                            store = graph.socratic,
                            voice = SocraticVoice(graph.audio, graph.voices, graph.dictation, graph.settings, documentId, speechTitle),
                            chapterPages = graph.chapterPages,
                            pictures = graph.socraticPictures,
                        )
                    }
                },
        )
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Another screen, another app, the phone locked: the voice does not go on alone and the microphone does not stay open.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.onScreenLeft() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.onScreenShown() }
    SocraticContent(
        ui = state,
        draft = viewModel.draft,
        actions =
            SocraticActions(
                onOpen = viewModel::open,
                onClose = viewModel::close,
                onStart = viewModel::start,
                onChoosePages = viewModel::choosePages,
                onAttach = viewModel::attach,
                onDetach = viewModel::detach,
                onDismissPictureNotice = viewModel::dismissPictureNotice,
                onDraft = viewModel::onDraft,
                onSend = viewModel::send,
                onFinish = viewModel::finish,
                onRestart = viewModel::restart,
                onDismissError = viewModel::dismissError,
                onOpenAiSettings = onOpenAiSettings,
                onOpenPassage = onOpenPassage,
                onBack = onBack,
                onSpeak = viewModel::speak,
                onStopSpeaking = viewModel::stopSpeaking,
                onToggleReadAloud = viewModel::toggleReadAloud,
                onDictate = viewModel::dictate,
                onStopDictation = viewModel::stopDictation,
                onDismissVoiceNotice = viewModel::dismissVoiceNotice,
                onOpenVoices = onOpenVoices,
            ),
        modifier = modifier,
    )
}

internal class SocraticActions(
    val onOpen: (key: String) -> Unit = {},
    val onClose: () -> Unit = {},
    val onStart: () -> Unit = {},
    val onChoosePages: (Boolean) -> Unit = {},
    val onAttach: (source: String, temporary: java.io.File?) -> Unit = { _, _ -> },
    val onDetach: () -> Unit = {},
    val onDismissPictureNotice: () -> Unit = {},
    val onDraft: (String) -> Unit = {},
    val onSend: () -> Unit = {},
    val onFinish: () -> Unit = {},
    val onRestart: () -> Unit = {},
    val onDismissError: () -> Unit = {},
    val onOpenAiSettings: () -> Unit = {},
    val onOpenPassage: (block: Int) -> Unit = {},
    val onBack: () -> Unit = {},
    val onSpeak: (index: Int) -> Unit = {},
    val onStopSpeaking: () -> Unit = {},
    val onToggleReadAloud: () -> Unit = {},
    val onDictate: () -> Unit = {},
    val onStopDictation: () -> Unit = {},
    val onDismissVoiceNotice: () -> Unit = {},
    val onOpenVoices: () -> Unit = {},
)

/** The screen for a given state, apart from the view model so that it can be shown and tested on its own. */
@Composable
internal fun SocraticContent(ui: SocraticUi, draft: String, actions: SocraticActions, modifier: Modifier = Modifier) {
    val ready = ui.phase == SocraticPhase.READY
    val open = ui.open.takeIf { ready }
    var confirmFinish by rememberSaveable { mutableStateOf(false) }
    var confirmRestart by rememberSaveable { mutableStateOf(false) }
    // The picture of an answer shown large, over the conversation.
    var viewing by rememberSaveable { mutableStateOf<String?>(null) }
    // The system's back gesture leaves the chapter for the list, as the arrow of the top bar does.
    BackHandler(enabled = open != null) { actions.onClose() }

    Scaffold(
        modifier = modifier.imePadding(),
        topBar = {
            LectioTopBar(
                title = open?.unit?.label(short = true) ?: stringResource(R.string.socratic_title),
                onBack = if (open != null) actions.onClose else actions.onBack,
                actions = {
                    if (open != null) {
                        ChapterMenu(
                            open = open,
                            busy = ui.busyElsewhere,
                            voice = ui.voice,
                            onToggleReadAloud = actions.onToggleReadAloud,
                            onRead = { actions.onOpenPassage(open.unit.firstBlock) },
                            onFinish = { confirmFinish = true },
                            onRestart = { confirmRestart = true },
                        )
                    }
                },
            )
        },
        bottomBar = {
            if (open != null && open.status == ChapterStatus.STARTED) {
                // One answer at a time: while the tutor is writing, here or on another chapter, nothing more can be sent.
                AnswerBar(draft = draft, enabled = !open.waiting && !ui.busyElsewhere, voice = ui.voice, open = open, actions = actions)
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (ui.phase) {
                SocraticPhase.LOADING -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                SocraticPhase.MISSING -> Notice(stringResource(R.string.tutor_missing))
                SocraticPhase.NO_TEXT -> Notice(stringResource(R.string.socratic_no_text))
                SocraticPhase.NEEDS_CLOUD ->
                    NeedsCloud(Icons.Outlined.Cloud, R.string.socratic_needs_cloud_title, R.string.socratic_needs_cloud_text, actions.onOpenAiSettings)
                SocraticPhase.PHONE_ONLY ->
                    NeedsCloud(Icons.Outlined.PhoneAndroid, R.string.socratic_phone_only_title, R.string.socratic_phone_only_text, actions.onOpenAiSettings)
                SocraticPhase.READY -> if (open != null) Chapter(open, ui.busyElsewhere, ui.voice, actions, onOpenPicture = { viewing = it }) else ChapterList(ui, actions)
            }
        }
    }

    // Over everything, and closed by the system's back before the chapter is: the viewer handles it itself.
    viewing?.let { path ->
        Surface(Modifier.fillMaxSize().testTag(SocraticViewerTag)) {
            PictureViewer(path = path, title = stringResource(R.string.socratic_picture_title), caption = null, onClose = { viewing = null })
        }
    }

    if (confirmFinish) {
        Confirm(
            title = R.string.socratic_finish_title,
            text = R.string.socratic_finish_text,
            confirm = R.string.socratic_finish_confirm,
            onConfirm = {
                confirmFinish = false
                actions.onFinish()
            },
            onDismiss = { confirmFinish = false },
        )
    }
    if (confirmRestart) {
        Confirm(
            title = R.string.socratic_restart_title,
            text = R.string.socratic_restart_text,
            confirm = R.string.socratic_restart_confirm,
            onConfirm = {
                confirmRestart = false
                actions.onRestart()
            },
            onDismiss = { confirmRestart = false },
        )
    }
}

/**
 * The name of a unit as the screen says it: its heading, the headings it runs between, or its place in a text without headings.
 * [short] is for a place of one or two lines (the top bar, a button): of two long headings, the start of each is kept, so that
 * the second is not the one that disappears.
 */
@Composable
internal fun SocraticUnit.label(short: Boolean = false): String =
    when {
        from.isNotBlank() && to.isNotBlank() -> stringResource(R.string.socratic_unit_range, if (short) from.shortened() else from, if (short) to.shortened() else to)
        parts > 1 && title.isNotBlank() -> stringResource(R.string.socratic_unit_part, title, part, parts)
        parts > 1 -> stringResource(R.string.socratic_unit_part_untitled, part, parts)
        title.isNotBlank() -> title
        else -> stringResource(R.string.socratic_unit_untitled)
    }

private fun String.shortened(max: Int = 26): String = if (length <= max) this else take(max).trimEnd().trimEnd('.', ',', ';', ':') + "…"

@Composable
private fun ChapterMenu(
    open: OpenChapter,
    busy: Boolean,
    voice: VoiceUi,
    onToggleReadAloud: () -> Unit,
    onRead: () -> Unit,
    onFinish: () -> Unit,
    onRestart: () -> Unit,
) {
    var shown by rememberSaveable { mutableStateOf(false) }
    Box {
        IconButton(onClick = { shown = true }, modifier = Modifier.size(48.dp).testTag(SocraticMenuTag)) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.socratic_menu))
        }
        DropdownMenu(expanded = shown, onDismissRequest = { shown = false }) {
            if (voice.available) {
                val stateSaid = stringResource(if (voice.readAloud) R.string.socratic_read_aloud_on else R.string.socratic_read_aloud_off)
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.socratic_read_aloud)) },
                    onClick = {
                        shown = false
                        onToggleReadAloud()
                    },
                    // The tick says that it is on; a screen reader hears it in words.
                    trailingIcon = { if (voice.readAloud) Icon(Icons.Filled.Check, contentDescription = null) },
                    modifier = Modifier.testTag(SocraticReadAloudTag).semantics { this.contentDescription = stateSaid },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.socratic_read)) },
                onClick = {
                    shown = false
                    onRead()
                },
                modifier = Modifier.testTag(SocraticMenuReadTag),
            )
            if (open.status == ChapterStatus.STARTED && !open.waiting && !busy) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.socratic_finish)) },
                    onClick = {
                        shown = false
                        onFinish()
                    },
                    modifier = Modifier.testTag(SocraticFinishTag),
                )
            }
            if (open.status != ChapterStatus.NEW && !open.waiting && !busy) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.socratic_restart)) },
                    onClick = {
                        shown = false
                        onRestart()
                    },
                    modifier = Modifier.testTag(SocraticRestartTag),
                )
            }
        }
    }
}

@Composable
private fun Confirm(title: Int, text: Int, confirm: Int, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(text)) },
        confirmButton = { TextButton(onClick = onConfirm, modifier = Modifier.testTag(SocraticConfirmTag)) { Text(stringResource(confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.socratic_cancel)) } },
    )
}

/** The chapters of the document with how far each went, and the one to take up, one touch away. Nothing is sent from this page. */
@Composable
private fun ChapterList(ui: SocraticUi, actions: SocraticActions) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag(SocraticListTag),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "intro") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.School, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.socratic_intro_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                }
                if (ui.title.isNotBlank()) {
                    Text(ui.title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Text(stringResource(R.string.socratic_intro_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    stringResource(R.string.socratic_progress, ui.done, ui.chapters.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag(SocraticStatusTag),
                )
                LinearProgressIndicator(
                    progress = { if (ui.chapters.isEmpty()) 0f else ui.done.toFloat() / ui.chapters.size },
                    modifier = Modifier.fillMaxWidth().clearAndSetSemantics { },
                )
                val proposed = ui.proposed
                if (proposed != null) {
                    val name = proposed.unit.label(short = true)
                    Button(onClick = { actions.onOpen(proposed.unit.key) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(SocraticProposedTag)) {
                        Text(
                            stringResource(if (proposed.status == ChapterStatus.STARTED) R.string.socratic_continue else R.string.socratic_begin, name),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    Text(stringResource(R.string.socratic_all_done), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item(key = "heading") {
            Text(
                stringResource(R.string.socratic_chapters_heading),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 8.dp).semantics { heading() },
            )
        }
        items(ui.chapters, key = { it.unit.key }) { chapter -> ChapterRow(chapter) { actions.onOpen(chapter.unit.key) } }
        item(key = "notice") { InfoNote(stringResource(R.string.socratic_sent_notice), icon = Icons.Outlined.Cloud, modifier = Modifier.padding(top = 8.dp)) }
        if (ui.spentUsd > 0.0) {
            item(key = "spent") {
                Text(
                    stringResource(R.string.socratic_spent, String.format(Locale.FRANCE, "%.2f", ui.spentUsd)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(SocraticSpentTag),
                )
            }
        }
    }
}

@Composable
private fun ChapterRow(chapter: ChapterUi, onClick: () -> Unit) {
    val name = chapter.unit.label()
    val status =
        when (chapter.status) {
            ChapterStatus.NEW -> stringResource(R.string.socratic_status_new_words, wordsLabel(chapter.unit.wordCount))
            ChapterStatus.STARTED ->
                if (chapter.ideas > 0 && chapter.idea > 0) {
                    stringResource(R.string.socratic_status_started_idea, chapter.idea, chapter.ideas)
                } else {
                    stringResource(R.string.socratic_status_started)
                }
            ChapterStatus.DONE -> stringResource(R.string.socratic_status_done)
        }
    // One thing to hear for one row: the chapter, then how far the work on it went.
    val spoken = stringResource(R.string.socratic_chapter_spoken, name, status)
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag(socraticChapterTag(chapter.unit.key)).semantics { contentDescription = spoken },
        shape = RoundedCornerShape(14.dp),
        color = if (chapter.status == ChapterStatus.STARTED) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        contentColor = if (chapter.status == ChapterStatus.STARTED) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp).clearAndSetSemantics { }, verticalAlignment = Alignment.CenterVertically) {
            Icon(
                when (chapter.status) {
                    ChapterStatus.NEW -> Icons.Outlined.RadioButtonUnchecked
                    ChapterStatus.STARTED -> Icons.Outlined.Timelapse
                    ChapterStatus.DONE -> Icons.Filled.CheckCircle
                },
                contentDescription = null,
                tint = if (chapter.status == ChapterStatus.DONE) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                if (chapter.unit.parent.isNotBlank()) {
                    Text(chapter.unit.parent, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (chapter.unit.from.isNotBlank() && chapter.unit.to.isNotBlank()) {
                    // Two headings, a line each: a long first heading must not push the second out of sight.
                    Text(chapter.unit.from, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        stringResource(R.string.socratic_unit_to, chapter.unit.to),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Text(status, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** The chapter that is open: the page that offers to start it, or its conversation with where the work stands above it. */
@Composable
private fun Chapter(open: OpenChapter, busyElsewhere: Boolean, voice: VoiceUi, actions: SocraticActions, onOpenPicture: (String) -> Unit = {}) {
    val list = rememberLazyListState()
    val done = open.status == ChapterStatus.DONE
    // The newest thing said is what the person came for: the list follows it.
    val items = open.messages.size + (if (open.waiting) 1 else 0) + (if (open.error != null) 1 else 0) + (if (done) 1 else 0)
    LaunchedEffect(items) {
        if (open.messages.isNotEmpty()) list.animateScrollToItem(list.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1)
    }
    Column(Modifier.fillMaxSize()) {
        if (open.ideas > 0 && open.status != ChapterStatus.NEW) {
            val idea = if (done) open.ideas else open.idea.coerceIn(1, open.ideas)
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    if (done) stringResource(R.string.socratic_done_title) else stringResource(R.string.socratic_idea, idea, open.ideas),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(SocraticProgressTag),
                )
                // What is behind the reader: the ideas already worked. The one in hand is not counted until it is left.
                LinearProgressIndicator(
                    progress = { if (done) 1f else (idea - 1).toFloat() / open.ideas },
                    modifier = Modifier.fillMaxWidth().clearAndSetSemantics { },
                )
            }
        }
        LazyColumn(
            state = list,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag(TutorMessagesTag),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (open.status == ChapterStatus.NEW && !open.waiting) {
                item(key = "start") { StartPanel(open, busyElsewhere, actions) }
            }
            itemsIndexed(open.messages) { index, message ->
                Column {
                    Bubble(message, Modifier.testTag(tutorMessageTag(index)), pictureTag = socraticPictureTag(index), onOpenPicture = onOpenPicture)
                    if (voice.available && message.fromTutor) {
                        ListenButton(speaking = voice.speaking == index, onListen = { actions.onSpeak(index) }, onStop = actions.onStopSpeaking, tag = socraticListenTag(index))
                    }
                }
            }
            voice.speechProblem?.let { problem ->
                item(key = "speech") { SpeechNotice(problem, actions) }
            }
            if (open.waiting) {
                item(key = "waiting") {
                    when {
                        open.sendingPicture -> Waiting(stringResource(R.string.socratic_sending_picture))
                        open.depositing -> Waiting(stringResource(R.string.socratic_depositing))
                        open.messages.isEmpty() -> Waiting(stringResource(R.string.socratic_preparing))
                        else -> Waiting()
                    }
                }
            }
            open.error?.let { error ->
                item(key = "error") { ErrorCard(error, actions.onDismissError, actions.onOpenAiSettings) }
            }
            if (done) {
                item(key = "done") { DoneCard(open, actions) }
            }
            if (busyElsewhere && open.status == ChapterStatus.STARTED) {
                item(key = "busy") { InfoNote(stringResource(R.string.socratic_busy_elsewhere), modifier = Modifier.testTag(SocraticBusyTag)) }
            }
        }
    }
}

/** Before a chapter starts: what will happen, what leaves the phone, and the one button that sends something. */
@Composable
private fun StartPanel(open: OpenChapter, busyElsewhere: Boolean, actions: SocraticActions) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (open.unit.parent.isNotBlank()) {
            Text(open.unit.parent, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(open.unit.label(), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(wordsLabel(open.unit.wordCount), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.socratic_start_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
        Text(stringResource(R.string.socratic_start_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.socratic_start_check), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        open.pages?.let { PagesChoice(it, actions.onChoosePages) }
        Button(onClick = actions.onStart, enabled = !busyElsewhere, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(SocraticStartTag)) {
            Text(stringResource(R.string.socratic_start))
        }
        if (busyElsewhere) {
            InfoNote(stringResource(R.string.socratic_busy_elsewhere), modifier = Modifier.testTag(SocraticBusyTag))
        }
        OutlinedButton(onClick = { actions.onOpenPassage(open.unit.firstBlock) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(SocraticReadTag)) {
            Icon(Icons.AutoMirrored.Outlined.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.socratic_read))
        }
        InfoNote(stringResource(R.string.socratic_sent_notice), icon = Icons.Outlined.Cloud)
        if (open.pages?.chosen == true) InfoNote(stringResource(R.string.socratic_pages_notice), icon = Icons.Outlined.Cloud, modifier = Modifier.testTag(SocraticPagesNoticeTag))
    }
}

/**
 * The choice to give the tutor the original pages of the chapter: what they are, what they weigh, what they bring and what they
 * cost. The whole card is the switch, so that it is one thing to touch and one thing to hear.
 */
@Composable
private fun PagesChoice(offer: PagesOffer, onChoose: (Boolean) -> Unit) {
    val which =
        if (offer.count == 1) {
            stringResource(R.string.socratic_pages_one, offer.first)
        } else {
            stringResource(R.string.socratic_pages_range, offer.first, offer.last, offer.count)
        }
    val weight = megabytes(offer.bytes)?.let { stringResource(R.string.socratic_pages_weight, it) }
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(SocraticPagesTag)
                .toggleable(value = offer.chosen, role = Role.Switch, onValueChange = onChoose),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(Modifier.padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.socratic_pages_title), style = MaterialTheme.typography.titleSmall)
                Text(if (weight == null) which else "$which $weight", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.socratic_pages_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(10.dp))
            // The card carries the touch and the words: the switch only shows the state.
            Switch(checked = offer.chosen, onCheckedChange = null, modifier = Modifier.clearAndSetSemantics { })
        }
    }
}

/** [bytes] in megabytes as the app's language writes them, one decimal under ten; null when the weight is not known. */
internal fun megabytes(bytes: Long): String? {
    if (bytes <= 0) return null
    val value = bytes / 1_000_000.0
    return when {
        value < 0.1 -> "0,1"
        // Below what would round to ten: one decimal; from there on, whole megabytes.
        value < 9.95 -> String.format(java.util.Locale.FRENCH, "%.1f", value)
        else -> Math.round(value).toString()
    }
}

@Composable
private fun DoneCard(open: OpenChapter, actions: SocraticActions) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag(SocraticDoneTag),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.CheckCircle, contentDescription = null)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.socratic_done_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
            Text(stringResource(R.string.socratic_done_text), style = MaterialTheme.typography.bodyMedium)
            val next = open.next
            if (next != null) {
                Button(onClick = { actions.onOpen(next) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(SocraticNextTag)) {
                    Text(stringResource(R.string.socratic_next))
                }
            }
            // On the card's own colour an outlined button fades in the dark theme: both are plain text in the card's text colour.
            TextButton(onClick = { actions.onOpenPassage(open.unit.firstBlock) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.socratic_read), color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            TextButton(onClick = actions.onClose, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.socratic_back_to_list), color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        }
    }
}

/** Under a message of the tutor: have it read aloud by the voice chosen in the app, or stop the reading. */
@Composable
private fun ListenButton(speaking: Boolean, onListen: () -> Unit, onStop: () -> Unit, tag: String) {
    TextButton(onClick = if (speaking) onStop else onListen, modifier = Modifier.heightIn(min = 48.dp).testTag(tag)) {
        Icon(if (speaking) Icons.Filled.Stop else Icons.AutoMirrored.Outlined.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(if (speaking) R.string.socratic_listen_stop else R.string.socratic_listen))
    }
}

@Composable
private fun SpeechNotice(problem: SpeechProblem, actions: SocraticActions) {
    Column(Modifier.fillMaxWidth().testTag(SocraticSpeechNoticeTag).semantics { liveRegion = LiveRegionMode.Polite }) {
        InfoNote(stringResource(if (problem == SpeechProblem.NO_VOICE) R.string.socratic_voice_none else R.string.socratic_voice_failed), icon = Icons.AutoMirrored.Outlined.VolumeUp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (problem == SpeechProblem.NO_VOICE) {
                TextButton(onClick = actions.onOpenVoices, modifier = Modifier.heightIn(min = 48.dp).testTag(SocraticVoicesTag)) { Text(stringResource(R.string.socratic_open_voices)) }
            }
            TextButton(onClick = actions.onDismissVoiceNotice, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.tutor_error_dismiss)) }
        }
    }
}

/**
 * The field for the reader's answer, with its microphone. RECORD_AUDIO is asked at the first touch of the microphone. What is
 * heard is written into the field and stays there to be read again and corrected: the dictation never sends by itself.
 */
@Composable
private fun AnswerBar(draft: String, enabled: Boolean, voice: VoiceUi, open: OpenChapter, actions: SocraticActions) {
    val context = LocalContext.current
    var denied by rememberSaveable { mutableStateOf(false) }
    // The phone has no app that takes a photo or shows its pictures.
    var noCamera by rememberSaveable { mutableStateOf(false) }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            denied = !granted
            if (granted) actions.onDictate()
        }
    val startOrAsk = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            denied = false
            actions.onDictate()
        } else {
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            if (voice.listening) {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp).testTag(SocraticHeardTag).semantics { liveRegion = LiveRegionMode.Polite },
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.socratic_listening), style = MaterialTheme.typography.labelLarge)
                        Text(voice.partial.ifBlank { stringResource(R.string.socratic_listening_wait) }, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            val problem =
                when {
                    voice.dictationProblem == DictationProblem.OFFLINE_PACK_MISSING -> R.string.socratic_dictation_offline
                    voice.dictationProblem == DictationProblem.NOTHING_HEARD -> R.string.socratic_dictation_nothing
                    voice.dictationProblem != null -> R.string.socratic_dictation_failed
                    denied && !voice.listening -> R.string.socratic_dictation_denied
                    else -> null
                }
            if (problem != null) {
                Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp).testTag(SocraticDictationNoticeTag), verticalAlignment = Alignment.CenterVertically) {
                    InfoNote(stringResource(problem), icon = Icons.Outlined.MicOff, modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = {
                            denied = false
                            actions.onDismissVoiceNotice()
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.tutor_error_dismiss)) }
                }
            }
            if (open.pictureProblem || noCamera) {
                Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp).testTag(SocraticPictureNoticeTag), verticalAlignment = Alignment.CenterVertically) {
                    InfoNote(stringResource(if (open.pictureProblem) R.string.socratic_picture_problem else R.string.socratic_picture_no_app), modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = {
                            noCamera = false
                            actions.onDismissPictureNotice()
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.tutor_error_dismiss)) }
                }
            }
            open.draftPicture?.let { DraftPictureRow(it, actions.onDetach, Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp)) }
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
                // A picture can be joined while the chapter still allows one; the tutor reads it before it judges.
                AttachButton(
                    enabled = enabled && open.picturesLeft > 0,
                    onAttach = { source, temporary ->
                        noCamera = false
                        actions.onAttach(source, temporary)
                    },
                    onNoCamera = { noCamera = true },
                    modifier = Modifier.padding(bottom = 4.dp),
                )
                OutlinedTextField(
                    value = draft,
                    onValueChange = actions.onDraft,
                    modifier = Modifier.weight(1f).testTag(TutorFieldTag),
                    placeholder = { Text(stringResource(R.string.tutor_field_hint)) },
                    enabled = enabled,
                    maxLines = 5,
                    shape = RoundedCornerShape(24.dp),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                )
                if (voice.available && voice.dictationAvailable) {
                    Spacer(Modifier.width(8.dp))
                    val said = stringResource(if (voice.listening) R.string.socratic_dictate_stop else R.string.socratic_dictate)
                    FilledTonalIconButton(
                        onClick = if (voice.listening) actions.onStopDictation else startOrAsk,
                        enabled = enabled,
                        modifier = Modifier.padding(bottom = 4.dp).size(48.dp).testTag(SocraticMicTag),
                    ) {
                        Icon(if (voice.listening) Icons.Filled.Stop else Icons.Filled.Mic, contentDescription = said)
                    }
                }
                Spacer(Modifier.width(8.dp))
                FilledIconButton(
                    onClick = actions.onSend,
                    // A picture alone is an answer too.
                    enabled = enabled && (draft.isNotBlank() || open.draftPicture != null),
                    modifier = Modifier.padding(bottom = 4.dp).size(48.dp).testTag(TutorSendTag),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.tutor_send))
                }
            }
        }
    }
}

@Composable
private fun NeedsCloud(icon: androidx.compose.ui.graphics.vector.ImageVector, title: Int, text: Int, onOpenAiSettings: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).testTag(SocraticNeedsCloudTag),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        Text(stringResource(text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = onOpenAiSettings, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(TutorSettingsTag)) {
            Text(stringResource(R.string.tutor_open_settings))
        }
    }
}
