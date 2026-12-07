package io.github.benidrissa.lectio.feature.practice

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.RecallIdea
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.LectioTopBar
import io.github.benidrissa.lectio.ui.LocalGraph
import io.github.benidrissa.lectio.ui.LocalLectioColors
import io.github.benidrissa.lectio.ui.label

internal const val RecallFieldTag = "practice-recall-field"
internal const val CompareTag = "practice-compare"
internal const val SkipRecallTag = "practice-skip-recall"
internal const val ContinueTag = "practice-continue"
internal const val RecallSummaryTag = "practice-recall-summary"
internal const val RecallQuestionTag = "practice-recall-question"

/** Module C: free recall with the text hidden, then the comparison. */
@Composable
fun RecallScreen(
    documentId: String,
    sessionId: Long?,
    onDone: () -> Unit,
    onOpenPassage: (block: Int) -> Unit,
    onOpenSources: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val graph = LocalGraph.current
    val viewModel: RecallViewModel =
        viewModel(
            key = "practice-recall:$documentId:$sessionId",
            factory =
                viewModelFactory {
                    initializer {
                        RecallViewModel(
                            documentId = documentId,
                            sessionId = sessionId,
                            recall = graph.recall,
                            sessions = graph.sessions,
                            documents = graph.documents,
                            dictation = graph.dictation,
                            ai = graph.ai,
                            coach = graph.coach,
                        )
                    }
                },
        )
    val state by viewModel.state.collectAsStateWithLifecycle()
    RecallContent(
        ui = state,
        drafts = viewModel.drafts,
        onTextChange = viewModel::onTextChange,
        onCompare = viewModel::compare,
        onStartDictation = viewModel::startDictation,
        onStopDictation = viewModel::stopDictation,
        onDone = onDone,
        onOpenPassage = onOpenPassage,
        onOpenSources = onOpenSources,
        onBack = onBack,
        modifier = modifier,
    )
}

@Composable
internal fun RecallContent(
    ui: RecallUi,
    drafts: AnswerDrafts,
    onTextChange: (String) -> Unit,
    onCompare: () -> Unit,
    onStartDictation: () -> Unit,
    onStopDictation: () -> Unit,
    onDone: () -> Unit,
    onOpenPassage: (Int) -> Unit,
    onOpenSources: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.imePadding(),
        topBar = { LectioTopBar(title = stringResource(R.string.practice_recall_title), onBack = onBack) },
        bottomBar = {
            if (ui.phase == RecallPhase.RESULT) {
                PracticeBottomBar {
                    Button(onClick = onDone, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(ContinueTag)) {
                        Text(stringResource(R.string.practice_recall_continue))
                    }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            PartLine(ui.hasPart, ui.partTitle)
            when (ui.phase) {
                RecallPhase.LOADING -> Waiting(stringResource(R.string.practice_loading))
                RecallPhase.INPUT, RecallPhase.COMPARING, RecallPhase.FAILED ->
                    RecallInput(
                        ui = ui,
                        text = drafts[RecallDraftKey].text,
                        onTextChange = onTextChange,
                        onCompare = onCompare,
                        onStartDictation = onStartDictation,
                        onStopDictation = onStopDictation,
                        onSkip = onDone,
                        onOpenSources = onOpenSources,
                    )
                RecallPhase.RESULT -> RecallResultView(ui = ui, onOpenPassage = onOpenPassage)
            }
        }
    }
}

@Composable
private fun Waiting(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        CircularProgressIndicator(modifier = Modifier.size(32.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

@Composable
private fun RecallInput(
    ui: RecallUi,
    text: String,
    onTextChange: (String) -> Unit,
    onCompare: () -> Unit,
    onStartDictation: () -> Unit,
    onStopDictation: () -> Unit,
    onSkip: () -> Unit,
    onOpenSources: () -> Unit,
) {
    val comparing = ui.phase == RecallPhase.COMPARING
    val question = stringResource(if (ui.hasPart) R.string.practice_recall_question_part else R.string.practice_recall_question)
    val instruction = stringResource(R.string.practice_recall_instruction)
    // One piece of text, so that a screen reader says the whole request at once; the question itself is in bold.
    Text(
        text =
            buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(question) }
                append(" ")
                append(instruction)
            },
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.semantics { heading() }.testTag(RecallQuestionTag),
    )
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(
            Icons.Outlined.VisibilityOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Text(
            stringResource(R.string.practice_recall_hidden),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.practice_recall_why),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        EvidenceBadgeButton(ui.evidence, onOpenSources)
    }
    AnswerField(
        value = text,
        onValueChange = onTextChange,
        dictation = ui.dictation,
        dictationAvailable = ui.dictationAvailable,
        onStartDictation = onStartDictation,
        onStopDictation = onStopDictation,
        label = stringResource(R.string.practice_recall_field),
        minLines = 8,
        enabled = !comparing,
        fieldTag = RecallFieldTag,
        extra = {
            Button(
                onClick = onCompare,
                enabled = text.isNotBlank() && !comparing,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(CompareTag),
            ) {
                Text(stringResource(if (ui.phase == RecallPhase.FAILED) R.string.practice_recall_retry else R.string.practice_recall_compare))
            }
        },
    )
    if (ui.cloud) InfoNote(text = stringResource(R.string.practice_recall_cloud), icon = Icons.Outlined.Cloud)
    if (ui.phase == RecallPhase.FAILED) InfoNote(text = stringResource(R.string.practice_recall_failed), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    if (comparing) {
        Waiting(stringResource(R.string.practice_recall_comparing))
        Text(
            stringResource(R.string.practice_recall_comparing_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    OutlinedButton(onClick = onSkip, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(SkipRecallTag)) {
        Text(stringResource(R.string.practice_recall_skip))
    }
}

@Composable
private fun RecallResultView(ui: RecallUi, onOpenPassage: (Int) -> Unit) {
    val result = ui.result ?: return
    val summary =
        if (ui.total == 0) {
            stringResource(R.string.practice_recall_none)
        } else {
            pluralStringResource(R.plurals.practice_recall_summary, ui.found, ui.found, ui.total)
        }
    // A sober summary: a plain sentence, no score and no applause.
    Text(
        text = summary,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.semantics { heading() }.testTag(RecallSummaryTag),
    )
    Text(
        text = stringResource(R.string.practice_recall_by, result.engine.label()),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (result.engine == AiEngineKind.RULES) {
        InfoNote(text = stringResource(R.string.practice_recall_approx), icon = Icons.Outlined.Lightbulb)
    }
    result.ideas.forEachIndexed { index, idea ->
        IdeaCard(idea = idea, position = index, onOpenPassage = { onOpenPassage(idea.passage.block) })
    }
}

/**
 * One main idea of the text. Green and orange are never the only signal: the icon and the word « Retrouvée » or « Oubliée » say the
 * same thing for anyone who does not see the colours.
 */
@Composable
private fun IdeaCard(idea: RecallIdea, position: Int, onOpenPassage: () -> Unit) {
    val colors = LocalLectioColors.current
    val background = if (idea.found) colors.found else colors.missed
    val foreground = if (idea.found) colors.onFound else colors.onMissed
    val word = stringResource(if (idea.found) R.string.practice_recall_found else R.string.practice_recall_missed)
    val passageDescription = stringResource(R.string.practice_show_passage_of, idea.text)
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("practice-idea-$position"),
        shape = RoundedCornerShape(12.dp),
        color = background,
        contentColor = foreground,
    ) {
        Row(modifier = Modifier.padding(start = 14.dp, top = 12.dp, end = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.Top) {
            Icon(
                imageVector = if (idea.found) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(word, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                Text(idea.text, style = MaterialTheme.typography.bodyMedium)
                TextButton(
                    onClick = onOpenPassage,
                    colors = ButtonDefaults.textButtonColors(contentColor = foreground),
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = passageDescription },
                ) {
                    Icon(Icons.AutoMirrored.Outlined.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.practice_show_passage))
                }
            }
        }
    }
}
