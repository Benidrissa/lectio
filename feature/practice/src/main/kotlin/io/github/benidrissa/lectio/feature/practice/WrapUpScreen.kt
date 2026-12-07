package io.github.benidrissa.lectio.feature.practice

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.EventRepeat
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Quiz
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.SessionRating
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.LectioTopBar
import io.github.benidrissa.lectio.ui.LocalGraph

internal const val FinishTag = "practice-finish"
internal const val UsefulTag = "practice-useful"
internal const val NotUsefulTag = "practice-not-useful"
internal const val MiniQuizTag = "practice-mini-quiz"
internal const val EnableReviewsTag = "practice-enable-reviews"
internal const val ReviewsTag = "practice-reviews"
internal const val RoutineNoteTag = "practice-routine-note"
internal const val TallyTag = "practice-tally"

internal fun rightTag(id: Long) = "practice-right-$id"

internal fun wrongTag(id: Long) = "practice-wrong-$id"

internal fun passageTag(id: Long) = "practice-passage-$id"

internal fun wrapFlagTag(id: Long) = "practice-wrap-flag-$id"

internal fun answerCardTag(id: Long) = "practice-card-$id"

/** What the end-of-session screen can ask of its view model. */
internal class WrapActions(
    val onJudge: (Long, Boolean) -> Unit,
    val onFlag: (Long) -> Unit,
    val onStartMiniQuiz: () -> Unit,
    val onMiniTextChange: (String) -> Unit,
    val onMiniSave: () -> Unit,
    val onMiniThink: () -> Unit,
    val onMiniSkip: () -> Unit,
    val onMiniFlag: () -> Unit,
    val onStartDictation: () -> Unit,
    val onStopDictation: () -> Unit,
    val onEnableReviews: () -> Unit,
    val onRate: (SessionRating) -> Unit,
    val onFinish: () -> Unit,
)

/** End of session: answers beside guesses, "useful or not", optional mini-quiz, reviews planned. */
@Composable
fun WrapUpScreen(
    documentId: String,
    sessionId: Long?,
    onFinished: () -> Unit,
    onOpenPassage: (block: Int) -> Unit,
    onOpenSources: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val graph = LocalGraph.current
    val viewModel: WrapUpViewModel =
        viewModel(
            key = "practice-wrap:$documentId:$sessionId",
            factory =
                viewModelFactory {
                    initializer {
                        WrapUpViewModel(
                            documentId = documentId,
                            sessionId = sessionId,
                            questions = graph.questions,
                            reviews = graph.reviews,
                            sessions = graph.sessions,
                            documents = graph.documents,
                            dictation = graph.dictation,
                            coach = graph.coach,
                        )
                    }
                },
        )
    val state by viewModel.state.collectAsStateWithLifecycle()
    WrapUpContent(
        ui = state,
        drafts = viewModel.drafts,
        actions =
            WrapActions(
                onJudge = viewModel::judge,
                onFlag = viewModel::flag,
                onStartMiniQuiz = viewModel::startMiniQuiz,
                onMiniTextChange = viewModel::onMiniTextChange,
                onMiniSave = viewModel::saveMini,
                onMiniThink = viewModel::thinkMini,
                onMiniSkip = viewModel::skipMini,
                onMiniFlag = viewModel::flagMini,
                onStartDictation = viewModel::startMiniDictation,
                onStopDictation = viewModel::stopMiniDictation,
                onEnableReviews = viewModel::enableReviews,
                onRate = viewModel::rate,
                onFinish = { viewModel.finish(onFinished) },
            ),
        onOpenPassage = onOpenPassage,
        onOpenSources = onOpenSources,
        modifier = modifier,
    )
}

@Composable
internal fun WrapUpContent(
    ui: WrapUpUi,
    drafts: AnswerDrafts,
    actions: WrapActions,
    onOpenPassage: (Int) -> Unit,
    onOpenSources: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    // The mini-quiz sits at the top: each new question, and the answers once it is done, are looked at from there.
    LaunchedEffect(ui.miniQuiz) { scroll.scrollTo(0) }
    Scaffold(
        modifier = modifier.imePadding(),
        topBar = { LectioTopBar(title = stringResource(R.string.practice_wrap_title), onBack = null) },
        bottomBar = {
            PracticeBottomBar {
                Button(
                    onClick = actions.onFinish,
                    enabled = !ui.finishing,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(FinishTag),
                ) {
                    Text(stringResource(R.string.practice_wrap_finish))
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier.padding(padding).fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.practice_wrap_done),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            PartLine(ui.hasPart, ui.partTitle)
            ui.notice?.let { notice ->
                InfoNote(
                    text = stringResource(if (notice == WrapNotice.FLAGGED) R.string.practice_flag_done else R.string.practice_save_failed),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (!ui.loaded) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(32.dp))
                    Text(stringResource(R.string.practice_loading), style = MaterialTheme.typography.bodyLarge)
                }
            } else {
                MiniQuizSection(ui, drafts, actions)
                AnswersSection(ui, actions, onOpenPassage)
                ReviewsSection(ui, actions, onOpenSources)
                if (ui.hasSession) RatingSection(ui, actions)
                if (ui.plan.isFullRoutine) RoutineNote(ui, onOpenSources)
            }
        }
    }
}

// ---- the optional mini-quiz ----

@Composable
private fun MiniQuizSection(ui: WrapUpUi, drafts: AnswerDrafts, actions: WrapActions) {
    when (val quiz = ui.miniQuiz) {
        MiniQuiz.Hidden -> Unit
        MiniQuiz.Offer -> MiniQuizOffer(cloud = ui.miniCloud, onStart = actions.onStartMiniQuiz)
        is MiniQuiz.Generating -> {
            SectionHeading(stringResource(R.string.practice_wrap_mini_title))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(32.dp))
                Text(
                    stringResource(R.string.practice_wrap_mini_generating),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        is MiniQuiz.Failed -> {
            SectionHeading(stringResource(R.string.practice_wrap_mini_title))
            InfoNote(text = stringResource(R.string.practice_wrap_mini_failed))
            quiz.reason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            OutlinedButton(onClick = actions.onStartMiniQuiz, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.practice_wrap_mini_retry))
            }
        }
        MiniQuiz.NoneWritten -> {
            SectionHeading(stringResource(R.string.practice_wrap_mini_title))
            InfoNote(text = stringResource(R.string.practice_wrap_mini_none))
        }
        is MiniQuiz.Answering -> {
            SectionHeading(stringResource(R.string.practice_wrap_mini_title))
            val question = ui.miniQuestion
            if (question != null) {
                QuestionPanel(
                    question = question,
                    position = ui.miniPosition,
                    total = ui.miniTotal,
                    why = stringResource(R.string.practice_wrap_mini_why),
                    answerLater = stringResource(R.string.practice_wrap_mini_later),
                    draft = drafts[question.id],
                    onTextChange = actions.onMiniTextChange,
                    dictation = ui.dictation,
                    dictationAvailable = ui.dictationAvailable,
                    onStartDictation = actions.onStartDictation,
                    onStopDictation = actions.onStopDictation,
                    onSave = actions.onMiniSave,
                    onThink = actions.onMiniThink,
                    onSkip = actions.onMiniSkip,
                    onFlag = actions.onMiniFlag,
                    notice = null,
                )
            }
        }
        MiniQuiz.Done -> InfoNote(text = stringResource(R.string.practice_wrap_mini_done), icon = Icons.Outlined.Quiz)
    }
}

@Composable
private fun MiniQuizOffer(cloud: Boolean, onStart: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                stringResource(R.string.practice_wrap_mini_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (cloud) InfoNote(text = stringResource(R.string.practice_wrap_mini_cloud), icon = Icons.Outlined.Cloud)
            OutlinedButton(onClick = onStart, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(MiniQuizTag)) {
                Icon(Icons.Outlined.Quiz, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.practice_wrap_mini_button))
            }
        }
    }
}

// ---- answers beside guesses ----

@Composable
private fun AnswersSection(ui: WrapUpUi, actions: WrapActions, onOpenPassage: (Int) -> Unit) {
    if (ui.revealed.isEmpty()) {
        if (ui.miniQuiz == MiniQuiz.Hidden) InfoNote(text = stringResource(R.string.practice_wrap_no_questions))
        return
    }
    SectionHeading(stringResource(R.string.practice_wrap_answers_title))
    if (ui.tally.total > 0) {
        Text(
            text = pluralStringResource(R.plurals.practice_wrap_tally, ui.tally.correct, ui.tally.correct, ui.tally.total),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.testTag(TallyTag),
        )
    }
    ui.revealed.forEach { question ->
        AnswerCard(
            question = question,
            onJudge = { right -> actions.onJudge(question.id, right) },
            onFlag = { actions.onFlag(question.id) },
            onOpenPassage = { onOpenPassage(question.passage.block) },
        )
    }
}

@Composable
private fun AnswerCard(question: Question, onJudge: (Boolean) -> Unit, onFlag: () -> Unit, onOpenPassage: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag(answerCardTag(question.id)),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val kind = question.kind.shortLabel()
            val kindDescription = stringResource(R.string.practice_kind_description, kind)
            Text(
                text = kind,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { contentDescription = kindDescription },
            )
            Text(question.text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            GuessAndAnswer(question)
            Quote(question.quote)
            TextButton(onClick = onOpenPassage, modifier = Modifier.heightIn(min = 48.dp).testTag(passageTag(question.id))) {
                Icon(Icons.AutoMirrored.Outlined.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.practice_show_passage))
            }
            if (question.answered) {
                Text(
                    stringResource(R.string.practice_wrap_judge_prompt),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    JudgeButton(
                        label = stringResource(R.string.practice_wrap_judge_right),
                        chosen = question.guessWasRight == true,
                        onClick = { onJudge(true) },
                        modifier = Modifier.weight(1f).testTag(rightTag(question.id)),
                    )
                    JudgeButton(
                        label = stringResource(R.string.practice_wrap_judge_wrong),
                        chosen = question.guessWasRight == false,
                        onClick = { onJudge(false) },
                        modifier = Modifier.weight(1f).testTag(wrongTag(question.id)),
                    )
                }
            }
            TextButton(onClick = onFlag, modifier = Modifier.heightIn(min = 48.dp).testTag(wrapFlagTag(question.id))) {
                Icon(Icons.Outlined.Flag, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.practice_flag))
            }
        }
    }
}

/** The person's guess and the right answer, next to each other when the screen is wide enough, one above the other on a phone. */
@Composable
private fun GuessAndAnswer(question: Question) {
    val guessText =
        when {
            question.guessMode == AnswerMode.MENTAL -> stringResource(R.string.practice_wrap_thought)
            question.guess.isNullOrBlank() -> stringResource(R.string.practice_wrap_unanswered)
            else -> question.guess.orEmpty()
        }
    val guessIsPlaceholder = question.guess.isNullOrBlank()
    val guessBlock: @Composable (Modifier) -> Unit = { blockModifier ->
        LabelledBlock(
            label = stringResource(R.string.practice_wrap_your_answer),
            text = guessText,
            container = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            content = MaterialTheme.colorScheme.onSurfaceVariant,
            italic = guessIsPlaceholder,
            modifier = blockModifier,
        )
    }
    val answerBlock: @Composable (Modifier) -> Unit = { blockModifier ->
        LabelledBlock(
            label = stringResource(R.string.practice_wrap_right_answer),
            text = question.answer,
            container = MaterialTheme.colorScheme.primaryContainer,
            content = MaterialTheme.colorScheme.onPrimaryContainer,
            italic = false,
            modifier = blockModifier,
        )
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= SideBySideWidth) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                guessBlock(Modifier.weight(1f).fillMaxHeight())
                answerBlock(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                guessBlock(Modifier.fillMaxWidth())
                answerBlock(Modifier.fillMaxWidth())
            }
        }
    }
}

private val SideBySideWidth = 480.dp

@Composable
private fun LabelledBlock(label: String, text: String, container: Color, content: Color, italic: Boolean, modifier: Modifier = Modifier) {
    Surface(modifier = modifier, shape = RoundedCornerShape(10.dp), color = container, contentColor = content) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(text, style = MaterialTheme.typography.bodyLarge, fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal)
        }
    }
}

/** The words of the passage that holds the answer, set apart by a bar. */
@Composable
private fun Quote(quote: String) {
    if (quote.isBlank()) return
    val description = stringResource(R.string.practice_wrap_passage)
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).semantics { contentDescription = "$description : $quote" }) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outline))
        Text(
            text = quote,
            style = MaterialTheme.typography.bodyMedium,
            fontStyle = FontStyle.Italic,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 10.dp),
        )
    }
}

@Composable
private fun JudgeButton(label: String, chosen: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val chosenDescription = stringResource(R.string.practice_wrap_chosen)
    val semanticsModifier = Modifier.semantics { selected = chosen; if (chosen) stateDescription = chosenDescription }
    val shape = RoundedCornerShape(24.dp)
    if (chosen) {
        Button(onClick = onClick, shape = shape, modifier = modifier.heightIn(min = 48.dp).then(semanticsModifier)) {
            Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(label)
        }
    } else {
        OutlinedButton(onClick = onClick, shape = shape, modifier = modifier.heightIn(min = 48.dp).then(semanticsModifier)) { Text(label) }
    }
}

// ---- reviews, rating, note ----

@Composable
private fun ReviewsSection(ui: WrapUpUi, actions: WrapActions, onOpenSources: () -> Unit) {
    if (!ui.reviewsOn && !ui.reviewsPossible) return
    Surface(
        modifier = Modifier.fillMaxWidth().testTag(ReviewsTag),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Outlined.EventRepeat, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                SectionHeading(stringResource(R.string.practice_wrap_reviews_title), Modifier.weight(1f))
            }
            EvidenceBadgeButton(ui.spacedEvidence, onOpenSources, showScope = true)
            if (ui.reviewsOn) {
                if (ui.cards > 0) {
                    // What will happen, said plainly: the cards, and the days at which they come back.
                    Text(
                        text =
                            pluralStringResource(R.plurals.practice_wrap_cards_created, ui.cards, ui.cards) +
                                " " + stringResource(R.string.practice_wrap_cards_schedule),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.practice_wrap_cards_none),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Text(
                    text = stringResource(R.string.practice_wrap_reviews_offer),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                OutlinedButton(
                    onClick = actions.onEnableReviews,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(EnableReviewsTag),
                ) {
                    Text(stringResource(R.string.practice_wrap_reviews_enable))
                }
            }
        }
    }
}

@Composable
private fun RatingSection(ui: WrapUpUi, actions: WrapActions) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeading(stringResource(R.string.practice_wrap_rating_title))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            JudgeButton(
                label = stringResource(R.string.practice_wrap_useful),
                chosen = ui.rating == SessionRating.USEFUL,
                onClick = { actions.onRate(SessionRating.USEFUL) },
                modifier = Modifier.weight(1f).testTag(UsefulTag),
            )
            JudgeButton(
                label = stringResource(R.string.practice_wrap_not_useful),
                chosen = ui.rating == SessionRating.NOT_USEFUL,
                onClick = { actions.onRate(SessionRating.NOT_USEFUL) },
                modifier = Modifier.weight(1f).testTag(NotUsefulTag),
            )
        }
        Text(
            text = stringResource(R.string.practice_wrap_rating_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RoutineNote(ui: WrapUpUi, onOpenSources: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        InfoNote(text = stringResource(R.string.practice_wrap_routine_note), modifier = Modifier.testTag(RoutineNoteTag))
        EvidenceBadgeButton(ui.routineEvidence, onOpenSources)
    }
}
