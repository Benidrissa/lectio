package io.github.benidrissa.lectio.feature.document

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Style
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.readingMinutes
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.LectioTopBar
import io.github.benidrissa.lectio.ui.LocalGraph
import io.github.benidrissa.lectio.ui.VisualDropdown
import io.github.benidrissa.lectio.ui.label
import io.github.benidrissa.lectio.ui.message
import io.github.benidrissa.lectio.ui.minutesLabel
import io.github.benidrissa.lectio.ui.wordsLabel
import kotlin.math.roundToInt

internal const val StartButtonTag = "start-button"
internal const val SocraticEntryTag = "socratic-entry"
internal const val ResumeButtonTag = "resume-button"
internal const val RestartButtonTag = "restart-button"
internal const val ModifyButtonTag = "modify-button"
internal const val TimeSliderTag = "time-slider"

/**
 * The document sheet. It opens with everything already chosen (the goal and time used last) and the suggestion already computed,
 * so that « Commencer » is one touch away. [onStart] receives the id of the session that was just started (or resumed).
 *
 * @param onOpenSocratic opens the Socratic tutor on this document, another way to work it than reading; null hides the entry.
 */
@Composable
fun DocumentScreen(
    documentId: String,
    onStart: (sessionId: Long) -> Unit,
    onOpenSources: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenSocratic: (() -> Unit)? = null,
) {
    val graph = LocalGraph.current
    val viewModel: DocumentViewModel =
        viewModel(
            key = "document:$documentId",
            factory =
                viewModelFactory {
                    initializer { DocumentViewModel(documentId, graph.documents, graph.coach, graph.sessions, graph.settings, graph.reviews) }
                },
        )
    val state by viewModel.state.collectAsStateWithLifecycle()
    var modifyOpen by rememberSaveable { mutableStateOf(false) }
    var partsOpen by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }

    val startFailed = (state as? DocumentUiState.Ready)?.startFailed == true
    val failureText = stringResource(R.string.document_start_failed)
    LaunchedEffect(startFailed) {
        if (startFailed) {
            snackbar.showSnackbar(failureText)
            viewModel.startFailureShown()
        }
    }

    DocumentContent(
        state = state,
        actions =
            DocumentActions(
                onGoal = viewModel::setGoal,
                onMinutes = viewModel::setMinutes,
                onType = viewModel::setDocType,
                onPrequestions = viewModel::setPrequestions,
                onReading = viewModel::setReading,
                onRecall = viewModel::setRecall,
                onSpacedReviews = viewModel::setSpacedReviews,
                onListen = viewModel::setListen,
                onRevert = viewModel::revertToSuggestion,
                onPart = viewModel::choosePart,
                onFollowProposedPart = viewModel::followProposedPart,
                onStart = { viewModel.start(onStart) },
                onResume = { viewModel.resume(onStart) },
                onOpenSources = onOpenSources,
                onBack = onBack,
                onOpenSocratic = onOpenSocratic,
            ),
        modifyOpen = modifyOpen,
        onModifyOpenChange = { modifyOpen = it },
        snackbarHostState = snackbar,
        modifier = modifier,
        partsOpen = partsOpen,
        onPartsOpenChange = { partsOpen = it },
    )
}

internal class DocumentActions(
    val onGoal: (Goal) -> Unit = {},
    val onMinutes: (Int) -> Unit = {},
    val onType: (DocType) -> Unit = {},
    val onPrequestions: (Boolean) -> Unit = {},
    val onReading: (ReadingMode) -> Unit = {},
    val onRecall: (Boolean) -> Unit = {},
    val onSpacedReviews: (Boolean) -> Unit = {},
    val onListen: (Boolean) -> Unit = {},
    val onRevert: () -> Unit = {},
    /** The person picked a section to work on, or the whole document with null. */
    val onPart: (section: Int?) -> Unit = {},
    val onFollowProposedPart: () -> Unit = {},
    val onStart: () -> Unit = {},
    val onResume: () -> Unit = {},
    val onOpenSources: () -> Unit = {},
    val onBack: () -> Unit = {},
    /** Opens the Socratic tutor on this document; null when the sheet is shown without it. */
    val onOpenSocratic: (() -> Unit)? = null,
)

/** The sheet for a given state, apart from the view model so that it can be shown and tested on its own. */
@Composable
internal fun DocumentContent(
    state: DocumentUiState,
    actions: DocumentActions,
    modifyOpen: Boolean,
    onModifyOpenChange: (Boolean) -> Unit,
    snackbarHostState: SnackbarHostState,
    modifier: Modifier = Modifier,
    partsOpen: Boolean = false,
    onPartsOpenChange: (Boolean) -> Unit = {},
) {
    // The choice of the part is a page of its own over the sheet: a long list does not belong in the middle of it.
    if (partsOpen && state is DocumentUiState.Ready && state.outline != null) {
        PartPicker(
            state = state,
            onChoose = {
                actions.onPart(it)
                onPartsOpenChange(false)
            },
            onClose = { onPartsOpenChange(false) },
            modifier = modifier,
        )
        return
    }
    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = { LectioTopBar(title = stringResource(R.string.document_title), onBack = actions.onBack) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = { if (state is DocumentUiState.Ready) StartBar(state, actions) },
    ) { padding ->
        when (state) {
            DocumentUiState.Loading -> {
                val description = stringResource(R.string.document_loading)
                Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.semantics { contentDescription = description })
                }
            }
            DocumentUiState.Missing ->
                Box(Modifier.padding(padding).fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.document_missing),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
            is DocumentUiState.Ready ->
                Body(
                    state = state,
                    actions = actions,
                    modifyOpen = modifyOpen,
                    onModifyOpenChange = onModifyOpenChange,
                    onOpenParts = { onPartsOpenChange(true) },
                    modifier = Modifier.padding(padding).fillMaxSize(),
                )
        }
    }
}

@Composable
private fun Body(
    state: DocumentUiState.Ready,
    actions: DocumentActions,
    modifyOpen: Boolean,
    onModifyOpenChange: (Boolean) -> Unit,
    onOpenParts: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Header(state)
        Detected(state, actions)
        actions.onOpenSocratic?.let { SocraticEntry(it) }
        GoalSection(state, actions)
        TimeSection(state.minutes, actions.onMinutes)
        PartSection(state, onChange = onOpenParts, onFollowProposal = actions.onFollowProposedPart)
        SuggestionCard(
            state = state,
            onOpenSources = actions.onOpenSources,
            onRevert = actions.onRevert,
            routineNoteElsewhere = modifyOpen,
        )
        ModifySection(state, actions, modifyOpen, onModifyOpenChange)
    }
}

@Composable
private fun Header(state: DocumentUiState.Ready) {
    val document = state.document
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
        DocumentCover(document, Modifier.width(84.dp).height(116.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = document.title,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            document.author?.takeIf { it.isNotBlank() }?.let {
                Text(text = it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Another way to work the document than reading it: the Socratic tutor, which has its own screen. */
@Composable
private fun SocraticEntry(onOpen: () -> Unit) {
    Surface(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag(SocraticEntryTag),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.School, contentDescription = null)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.document_socratic_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.document_socratic_text), style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null)
        }
    }
}

/** What was detected: the type (which can be corrected), the length, the format and source, the warnings, the review cards. */
@Composable
private fun Detected(state: DocumentUiState.Ready, actions: DocumentActions) {
    val document = state.document
    val corrected = document.docType != document.detectedType
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        VisualDropdown(
            label = stringResource(if (corrected) R.string.document_type_chosen else R.string.document_type_detected),
            options = typeOptions(),
            selected = document.docType,
            onSelect = actions.onType,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = stringResource(R.string.document_type_wrong),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Facts(state)
        document.warnings.sortedBy { it.ordinal }.forEach { warning ->
            InfoNote(text = warning.message(), icon = Icons.Outlined.Warning)
        }
    }
}

@Composable
private fun Facts(state: DocumentUiState.Ready) {
    val document = state.document
    val words = document.stats.wordCount
    val minutes = readingMinutes(words, state.wordsPerMinute)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Fact(
            icon = Icons.Outlined.Description,
            text =
                if (words > 0) {
                    stringResource(R.string.document_facts_length, wordsLabel(words).replace(' ', '\u00a0'), minutesLabel(minutes).replace(' ', '\u00a0'))
                } else {
                    stringResource(R.string.document_facts_length_unknown)
                },
        )
        val pages = document.pageCount?.let { pluralStringResource(R.plurals.document_pages, it, it) }
        Fact(icon = Icons.Outlined.Folder, text = listOfNotNull(document.format.label(), pages).joinToString(" · "))
        val label = document.sourceLabel?.takeIf { it.isNotBlank() }
        Fact(
            icon = document.source.icon(),
            text =
                if (label != null) {
                    stringResource(R.string.document_facts_source_label, document.source.label(), label)
                } else {
                    stringResource(R.string.document_facts_source, document.source.label())
                },
        )
        if (state.cardCount > 0) {
            Fact(icon = Icons.Outlined.Style, text = pluralStringResource(R.plurals.document_cards, state.cardCount, state.cardCount))
        }
    }
}

@Composable
private fun Fact(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SectionHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.semantics { heading() },
    )
}

@Composable
private fun GoalSection(state: DocumentUiState.Ready, actions: DocumentActions) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeading(stringResource(R.string.document_goal_heading))
        VisualDropdown(
            label = stringResource(R.string.document_goal_label),
            options = goalOptions(),
            selected = state.goal,
            onSelect = actions.onGoal,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun timeLabel(minutes: Int): String =
    if (minutes >= TimeStops.last()) stringResource(R.string.document_time_hour_or_more) else minutesLabel(minutes)

/** A slider with four stops: 5 min, 15 min, 30 min, 1 h or more. A screen reader hears the time, not a percentage. */
@Composable
private fun TimeSection(minutes: Int, onChange: (Int) -> Unit) {
    val index = TimeStops.indexOf(minutes).coerceAtLeast(0)
    val heading = stringResource(R.string.document_time_heading)
    val current = timeLabel(minutes)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionHeading(heading)
        Text(text = current, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
        Slider(
            value = index.toFloat(),
            onValueChange = { raw ->
                val stop = TimeStops[raw.roundToInt().coerceIn(0, TimeStops.lastIndex)]
                if (stop != minutes) onChange(stop)
            },
            valueRange = 0f..TimeStops.lastIndex.toFloat(),
            steps = TimeStops.size - 2,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(TimeSliderTag)
                    .semantics {
                        contentDescription = heading
                        stateDescription = current
                    },
        )
        // The stops are drawn for the eye; the slider already says its value.
        Row(Modifier.fillMaxWidth().clearAndSetSemantics { }, horizontalArrangement = Arrangement.SpaceBetween) {
            TimeStops.forEach { stop ->
                Text(
                    text = timeLabel(stop),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(
            text = stringResource(R.string.document_time_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun ModifySection(
    state: DocumentUiState.Ready,
    actions: DocumentActions,
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
) {
    val stateText = stringResource(if (open) R.string.document_modify_open else R.string.document_modify_closed)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(
            onClick = { onOpenChange(!open) },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .testTag(ModifyButtonTag)
                    .semantics { stateDescription = stateText },
        ) {
            Icon(Icons.Outlined.Tune, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(text = stringResource(R.string.document_modify), style = MaterialTheme.typography.titleMedium)
                Text(text = stringResource(R.string.document_modify_hint), style = MaterialTheme.typography.bodySmall)
            }
            Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
        }
        AnimatedVisibility(visible = open) { PlanEditor(state, actions) }
    }
}

/** The bar that is always visible: « Commencer », or « Reprendre » beside « Recommencer » when a session was left unfinished. */
@Composable
private fun StartBar(state: DocumentUiState.Ready, actions: DocumentActions) {
    Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 8.dp, tonalElevation = 0.dp) {
        Column(
            modifier = Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.unfinished != null) {
                Text(
                    text = stringResource(if (state.part != null) R.string.document_session_in_progress_part else R.string.document_session_in_progress),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        onClick = actions.onStart,
                        enabled = !state.starting,
                        modifier = Modifier.weight(1f).heightIn(min = 56.dp).testTag(RestartButtonTag),
                    ) {
                        Text(stringResource(R.string.document_restart))
                    }
                    Button(
                        onClick = actions.onResume,
                        enabled = !state.starting,
                        modifier = Modifier.weight(1f).heightIn(min = 56.dp).testTag(ResumeButtonTag),
                    ) {
                        Text(stringResource(R.string.document_resume))
                    }
                }
            } else {
                Button(
                    onClick = actions.onStart,
                    enabled = !state.starting,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(StartButtonTag),
                ) {
                    Text(stringResource(R.string.document_start), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

