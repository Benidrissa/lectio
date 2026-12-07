package io.github.benidrissa.lectio.feature.practice

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.LectioTopBar
import io.github.benidrissa.lectio.ui.LocalGraph
import io.github.benidrissa.lectio.ui.label

internal const val StartReadingTag = "practice-start-reading"
internal const val RetryTag = "practice-retry"
internal const val CloudGoTag = "practice-cloud-go"
internal const val PreWarningTag = "practice-pre-warning"
internal const val ReportTag = "practice-pre-report"

/** What the screen can ask of its view model. */
internal class PreActions(
    val onTextChange: (String) -> Unit,
    val onSave: () -> Unit,
    val onThink: () -> Unit,
    val onSkip: () -> Unit,
    val onFlag: () -> Unit,
    val onOpen: (Int) -> Unit,
    val onStartDictation: () -> Unit,
    val onStopDictation: () -> Unit,
    val onConfirmCloud: () -> Unit,
    val onRetry: () -> Unit,
)

/** Module B: provided questions, and a guess for each, before reading. */
@Composable
fun PreQuestionsScreen(
    documentId: String,
    sessionId: Long?,
    onDone: () -> Unit,
    onOpenSources: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val graph = LocalGraph.current
    val viewModel: PreQuestionsViewModel =
        viewModel(
            key = "practice-pre:$documentId:$sessionId",
            factory =
                viewModelFactory {
                    initializer {
                        PreQuestionsViewModel(
                            documentId = documentId,
                            sessionId = sessionId,
                            questions = graph.questions,
                            sessions = graph.sessions,
                            documents = graph.documents,
                            dictation = graph.dictation,
                            coach = graph.coach,
                        )
                    }
                },
        )
    val state by viewModel.state.collectAsStateWithLifecycle()
    PreQuestionsContent(
        ui = state,
        drafts = viewModel.drafts,
        actions =
            PreActions(
                onTextChange = viewModel::onTextChange,
                onSave = viewModel::saveAnswer,
                onThink = viewModel::thinkInstead,
                onSkip = viewModel::skip,
                onFlag = viewModel::flag,
                onOpen = viewModel::open,
                onStartDictation = viewModel::startDictation,
                onStopDictation = viewModel::stopDictation,
                onConfirmCloud = viewModel::confirmCloud,
                onRetry = viewModel::retry,
            ),
        onDone = onDone,
        onOpenSources = onOpenSources,
        onBack = onBack,
        modifier = modifier,
    )
}

@Composable
internal fun PreQuestionsContent(
    ui: PreQuestionsUi,
    drafts: AnswerDrafts,
    actions: PreActions,
    onDone: () -> Unit,
    onOpenSources: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    // The next question opens at its top, not where the previous one was scrolled to.
    LaunchedEffect(ui.phase, ui.index, ui.notice) { scroll.scrollTo(0) }
    Scaffold(
        modifier = modifier.imePadding(),
        topBar = { LectioTopBar(title = stringResource(R.string.practice_pre_title), onBack = onBack) },
        bottomBar = { PreBottomBar(ui = ui, onDone = onDone, onOpenSources = onOpenSources) },
    ) { padding ->
        Column(
            modifier = Modifier.padding(padding).fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PartLine(ui.hasPart, ui.partTitle)
            ui.notice?.let { notice ->
                InfoNote(
                    text =
                        stringResource(
                            when (notice) {
                                PreNotice.FLAGGED -> R.string.practice_flag_done
                                PreNotice.SAVE_FAILED -> R.string.practice_save_failed
                            },
                        ),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            when (ui.phase) {
                PrePhase.LOADING -> Loading()
                PrePhase.CONFIRM_CLOUD -> CloudNotice(ui, actions.onConfirmCloud)
                PrePhase.GENERATING -> Generating(ui)
                PrePhase.FAILED -> Failed(ui, actions.onRetry)
                PrePhase.EMPTY -> InfoNote(text = stringResource(R.string.practice_pre_empty))
                PrePhase.QUESTION -> Questioning(ui, drafts, actions)
                PrePhase.OVERVIEW -> Overview(ui, actions)
            }
        }
    }
}

@Composable
private fun PreBottomBar(ui: PreQuestionsUi, onDone: () -> Unit, onOpenSources: () -> Unit) {
    val reading = ui.phase == PrePhase.QUESTION || ui.phase == PrePhase.OVERVIEW
    PracticeBottomBar {
        // The honest warning is always on screen, with the badge that opens the sources.
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(R.string.practice_pre_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f).testTag(PreWarningTag),
            )
            EvidenceBadgeButton(ui.evidence, onOpenSources)
        }
        if (!isKeyboardVisible()) {
            val label = stringResource(if (reading) R.string.practice_pre_start else R.string.practice_pre_read_without)
            val modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(StartReadingTag)
            if (ui.phase == PrePhase.OVERVIEW || ui.phase == PrePhase.EMPTY) {
                Button(onClick = onDone, modifier = modifier) { Text(label) }
            } else {
                OutlinedButton(onClick = onDone, modifier = modifier) { Text(label) }
            }
        }
    }
}

@Composable
private fun Loading() {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator()
        Text(
            text = stringResource(R.string.practice_loading),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(start = 16.dp),
        )
    }
}

/** The cloud would write the questions: the person is told that the text is sent, before anything starts. */
@Composable
private fun CloudNotice(ui: PreQuestionsUi, onConfirm: () -> Unit) {
    SectionHeading(stringResource(R.string.practice_pre_cloud_title))
    InfoNote(
        text = stringResource(if (ui.hasPart) R.string.practice_pre_cloud_part else R.string.practice_pre_cloud_document),
        icon = Icons.Outlined.Cloud,
    )
    EngineBlock(AiEngineKind.CLOUD)
    Button(onClick = onConfirm, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(CloudGoTag)) {
        Text(stringResource(R.string.practice_pre_cloud_go))
    }
}

/** Progress in plain words, and who is writing. */
@Composable
private fun Generating(ui: PreQuestionsUi) {
    SectionHeading(stringResource(R.string.practice_pre_generating_title), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    ui.engine?.let { EngineBlock(it) }
    if (ui.sectionsTotal > 0) {
        LinearProgressIndicator(
            progress = { ui.sectionsDone.toFloat() / ui.sectionsTotal },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = stringResource(R.string.practice_pre_generating_sections, ui.sectionsDone, ui.sectionsTotal),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
    if (ui.engine == AiEngineKind.LOCAL_MODEL) {
        Text(
            text = stringResource(R.string.practice_pre_generating_local),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Text(
        text = stringResource(R.string.practice_pre_generating_leave),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Failed(ui: PreQuestionsUi, onRetry: () -> Unit) {
    SectionHeading(stringResource(R.string.practice_pre_failed_title))
    ui.failure?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    Text(
        text = stringResource(R.string.practice_pre_failed_hint),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Button(onClick = onRetry, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(RetryTag)) {
        Text(stringResource(R.string.practice_pre_retry))
    }
}

/** What generation produced: how many questions were kept, who wrote them, how many the source check threw away. */
@Composable
private fun Report(report: GenerationReport) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag(ReportTag),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = pluralStringResource(R.plurals.practice_pre_kept, report.kept, report.kept),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(stringResource(R.string.practice_engine_by, report.engine.label()), style = MaterialTheme.typography.bodySmall)
            if (report.rejected > 0) {
                Text(
                    text = pluralStringResource(R.plurals.practice_pre_rejected, report.rejected, report.rejected),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun Questioning(ui: PreQuestionsUi, drafts: AnswerDrafts, actions: PreActions) {
    val question = ui.current ?: return
    if (ui.report != null && ui.index == 0) Report(ui.report)
    QuestionPanel(
        question = question,
        position = ui.index + 1,
        total = ui.questions.size,
        why = stringResource(R.string.practice_pre_why),
        answerLater = stringResource(R.string.practice_pre_answer_later),
        draft = drafts[question.id],
        onTextChange = actions.onTextChange,
        dictation = ui.dictation,
        dictationAvailable = ui.dictationAvailable,
        onStartDictation = actions.onStartDictation,
        onStopDictation = actions.onStopDictation,
        onSave = actions.onSave,
        onThink = actions.onThink,
        onSkip = actions.onSkip,
        onFlag = actions.onFlag,
        notice = null,
    )
}

/** The list with what remains to answer. The answers themselves are not shown: they come after the reading. */
@Composable
private fun Overview(ui: PreQuestionsUi, actions: PreActions) {
    SectionHeading(stringResource(R.string.practice_pre_overview_title))
    Text(
        text = pluralStringResource(R.plurals.practice_pre_overview_summary, ui.answeredCount, ui.answeredCount, ui.questions.size),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
    )
    ui.report?.let { Report(it) } ?: ui.engine?.let { EngineBlock(it) }
    ui.questions.forEachIndexed { index, question ->
        OverviewRow(question = question, position = index + 1, onOpen = { actions.onOpen(index) })
    }
    Text(
        text = stringResource(R.string.practice_pre_overview_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun OverviewRow(question: Question, position: Int, onOpen: () -> Unit) {
    val status =
        when (question.guessMode) {
            null -> stringResource(R.string.practice_pre_status_todo)
            AnswerMode.MENTAL -> stringResource(R.string.practice_pre_status_thought)
            AnswerMode.TYPED, AnswerMode.DICTATED -> stringResource(R.string.practice_pre_status_answered)
        }
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("practice-row-$position"),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(modifier = Modifier.padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.practice_pre_row_number, position),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(question.text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                Text(status, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                question.guess?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
            }
            TextButton(onClick = onOpen, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(if (question.answered) R.string.practice_pre_row_edit else R.string.practice_pre_row_answer))
            }
        }
    }
}
