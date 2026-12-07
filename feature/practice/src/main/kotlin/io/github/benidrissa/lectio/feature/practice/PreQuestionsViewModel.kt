package io.github.benidrissa.lectio.feature.practice

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.Coach
import io.github.benidrissa.lectio.model.Dictation
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.Evidence
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.QuestionService
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.SessionRepository
import io.github.benidrissa.lectio.model.Technique
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the pre-questions screen shows. */
internal enum class PrePhase {
    LOADING,

    /** The cloud would write the questions: the person is told that the text will be sent, and chooses. */
    CONFIRM_CLOUD,
    GENERATING,
    FAILED,

    /** No question to ask (none could be written, or the person reported them all). */
    EMPTY,
    QUESTION,

    /** The list of questions with what remains to answer. */
    OVERVIEW,
}

/** A one-line message that stays on screen until the person's next action. */
internal enum class PreNotice { FLAGGED, SAVE_FAILED }

/** What generation produced, said once: how many questions were kept, who wrote them, how many were thrown away. */
internal data class GenerationReport(val kept: Int, val rejected: Int, val engine: AiEngineKind)

internal data class PreQuestionsUi(
    val phase: PrePhase = PrePhase.LOADING,
    val partTitle: String? = null,
    val hasPart: Boolean = false,
    /** Who writes the questions (or wrote them), when known. */
    val engine: AiEngineKind? = null,
    val sectionsDone: Int = 0,
    val sectionsTotal: Int = 0,
    val failure: String? = null,
    val report: GenerationReport? = null,
    /** The questions to show: reported ones are gone, and only those of the part the session works on remain. */
    val questions: List<Question> = emptyList(),
    val index: Int = 0,
    val notice: PreNotice? = null,
    val dictation: DictationUi = DictationUi.Idle,
    val dictationAvailable: Boolean = true,
    val evidence: Evidence? = null,
) {
    val current: Question? get() = if (phase == PrePhase.QUESTION) questions.getOrNull(index) else null
    val answeredCount: Int get() = questions.count { it.answered }
}

/**
 * Module B. Opens by looking at what is stored; writes the questions when there are none for what the session covers, in this view
 * model's scope (a model on the phone can take a while, and the screen stays usable); then asks them one at a time.
 */
internal class PreQuestionsViewModel(
    private val documentId: String,
    private val sessionId: Long?,
    private val questions: QuestionService,
    private val sessions: SessionRepository,
    private val documents: DocumentRepository,
    dictation: Dictation,
    coach: Coach,
    private val maxQuestions: Int = DEFAULT_MAX_QUESTIONS,
) : ViewModel() {
    private enum class Stage { LOADING, CONFIRM_CLOUD, GENERATING, FAILED, READY }

    private data class Core(
        val stage: Stage = Stage.LOADING,
        val partTitle: String? = null,
        val hasPart: Boolean = false,
        val engine: AiEngineKind? = null,
        val sectionsDone: Int = 0,
        val sectionsTotal: Int = 0,
        val failure: String? = null,
        val report: GenerationReport? = null,
        val overview: Boolean = false,
        /** True when the question was opened from the list: after it, the list is shown again. */
        val fromOverview: Boolean = false,
        val index: Int = 0,
        val notice: PreNotice? = null,
    )

    private val core = MutableStateFlow(Core())
    private val visible = MutableStateFlow<List<Question>>(emptyList())
    private val dictationSession = DictationSession(viewModelScope, dictation)
    private val evidence: Evidence? = attempt { coach.evidence(Technique.PREQUESTIONS) }.getOrNull()

    /** The answers being written, one draft for each question. */
    val drafts = AnswerDrafts()

    private var plan: ReadingPlan = ReadingPlan()
    private var language: String = "fr"
    private val planLoaded = CompletableDeferred<Unit>()
    private var generation: Job? = null

    val state: StateFlow<PreQuestionsUi> =
        combine(core, visible, dictationSession.state) { now, list, dictationUi ->
            val phase =
                when (now.stage) {
                    Stage.LOADING -> PrePhase.LOADING
                    Stage.CONFIRM_CLOUD -> PrePhase.CONFIRM_CLOUD
                    Stage.GENERATING -> PrePhase.GENERATING
                    Stage.FAILED -> PrePhase.FAILED
                    Stage.READY ->
                        when {
                            list.isEmpty() -> PrePhase.EMPTY
                            now.overview || now.index >= list.size -> PrePhase.OVERVIEW
                            else -> PrePhase.QUESTION
                        }
                }
            PreQuestionsUi(
                phase = phase,
                partTitle = now.partTitle,
                hasPart = now.hasPart,
                engine = now.engine ?: list.firstOrNull()?.origin,
                sectionsDone = now.sectionsDone,
                sectionsTotal = now.sectionsTotal,
                failure = now.failure,
                report = now.report,
                questions = list,
                index = now.index.coerceIn(0, (list.size - 1).coerceAtLeast(0)),
                notice = now.notice,
                dictation = dictationUi,
                dictationAvailable = dictationSession.available,
                evidence = evidence,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PreQuestionsUi(evidence = evidence))

    /** The question being asked, read from the sources of the state rather than from the (shared, slightly later) state itself. */
    private fun current(): Question? {
        val now = core.value
        if (now.stage != Stage.READY || now.overview) return null
        return visible.value.getOrNull(now.index)
    }

    init {
        viewModelScope.launch { open() }
    }

    private suspend fun open() {
        val session = sessionId?.let { id -> attempt { sessions.get(id) }.getOrNull() }
        plan = session?.plan ?: ReadingPlan()
        val document = attempt { documents.get(documentId) }.getOrNull()
        language = dictationLanguage(document?.language)
        val partTitle =
            if (plan.hasPart) attempt { partTitleOf(documents.content(documentId), plan) }.getOrNull() else null
        core.update { it.copy(partTitle = partTitle, hasPart = plan.hasPart) }
        planLoaded.complete(Unit)

        // The list follows the store from now on: a guess saved, a question reported or written shows at once.
        viewModelScope.launch {
            questions
                .observe(documentId)
                .map { visibleQuestions(it, plan) }
                .catch { emit(emptyList()) }
                .collect { visible.value = it }
        }

        val stored = attempt { visibleQuestions(questions.observe(documentId).first(), plan) }.getOrDefault(emptyList())
        if (stored.isNotEmpty()) {
            // The person comes back: the list shows what remains to answer. Otherwise the first question comes first.
            stored.forEach { seedDraft(it) }
            core.update { it.copy(stage = Stage.READY, overview = stored.any { q -> q.answered }, index = 0) }
            return
        }
        val engine = attempt { questions.engine() }.getOrNull()
        if (engine == AiEngineKind.CLOUD) {
            core.update { it.copy(stage = Stage.CONFIRM_CLOUD, engine = engine) }
        } else {
            core.update { it.copy(engine = engine) }
            generate()
        }
    }

    private fun seedDraft(question: Question) {
        val guess = question.guess ?: return
        drafts.seed(question.id, guess, question.guessMode == AnswerMode.DICTATED)
    }

    /** The person agreed, on the notice, that the cloud writes the questions. */
    fun confirmCloud() = generate()

    /** « Réessayer » after a failure. */
    fun retry() = generate()

    private fun generate() {
        generation?.cancel()
        generation =
            viewModelScope.launch {
                planLoaded.await()
                core.update { it.copy(stage = Stage.GENERATING, failure = null, sectionsDone = 0, sectionsTotal = 0, report = null) }
                var verdict: GenerationProgress? = null
                try {
                    // The first verdict ends the collection: a flow that lingers after it must not keep the screen waiting.
                    questions.generate(documentId, plan, maxQuestions).untilVerdict().collect { event ->
                        when (event) {
                            is GenerationProgress.Working ->
                                core.update {
                                    it.copy(sectionsDone = event.sectionsDone, sectionsTotal = event.sectionsTotal, engine = event.engine)
                                }
                            is GenerationProgress.Done, is GenerationProgress.Failed -> verdict = event
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    verdict = GenerationProgress.Failed(e.message.orEmpty())
                }
                when (val result = verdict) {
                    is GenerationProgress.Failed -> core.update { it.copy(stage = Stage.FAILED, failure = result.reason.ifBlank { null }) }
                    else -> finishGeneration(result as? GenerationProgress.Done)
                }
            }
    }

    private suspend fun finishGeneration(done: GenerationProgress.Done?) {
        val stored = attempt { visibleQuestions(questions.observe(documentId).first(), plan) }.getOrDefault(emptyList())
        visible.value = stored
        core.update {
            it.copy(
                stage = Stage.READY,
                overview = false,
                fromOverview = false,
                index = 0,
                engine = done?.engine ?: it.engine,
                report = if (stored.isEmpty()) null else GenerationReport(stored.size, done?.rejected ?: 0, done?.engine ?: it.engine ?: AiEngineKind.RULES),
            )
        }
    }

    // ---- answering ----

    fun onTextChange(text: String) {
        val id = current()?.id ?: return
        drafts.type(id, text)
    }

    /** « Valider ma réponse »: the typed or dictated guess is saved, and the next question comes. */
    fun saveAnswer() {
        val current = current() ?: return
        val draft = drafts[current.id]
        val text = draft.text.trim()
        if (text.isEmpty()) return
        dictationSession.cancel()
        viewModelScope.launch {
            attempt { questions.saveGuess(current.id, text, draft.mode) }
                .onSuccess { advance() }
                .onFailure { core.update { it.copy(notice = PreNotice.SAVE_FAILED) } }
        }
    }

    /** « Je réfléchis dans ma tête »: no text, the variant still being researched. */
    fun thinkInstead() {
        val current = current() ?: return
        dictationSession.cancel()
        viewModelScope.launch {
            attempt { questions.saveGuess(current.id, null, AnswerMode.MENTAL) }
                .onSuccess {
                    drafts.clear(current.id)
                    advance()
                }
                .onFailure { core.update { it.copy(notice = PreNotice.SAVE_FAILED) } }
        }
    }

    /** « Passer »: no guess is recorded. */
    fun skip() {
        if (current() == null) return
        dictationSession.cancel()
        advance()
    }

    /** « Question incorrecte »: the question is reported and disappears. */
    fun flag() {
        val current = current() ?: return
        dictationSession.cancel()
        viewModelScope.launch {
            attempt { questions.flag(current.id) }
                .onSuccess {
                    drafts.clear(current.id)
                    core.update { it.copy(notice = PreNotice.FLAGGED) }
                    // The list shrinks as the store reports it; leaving the stage as it is shows the next question.
                    visible.update { list -> list.filterNot { q -> q.id == current.id } }
                    if (core.value.fromOverview) core.update { it.copy(overview = true, fromOverview = false) }
                }
                .onFailure { core.update { it.copy(notice = PreNotice.SAVE_FAILED) } }
        }
    }

    private fun advance() {
        val size = visible.value.size
        core.update {
            val next = it.index + 1
            if (it.fromOverview || next >= size) {
                it.copy(overview = true, fromOverview = false, index = 0, notice = null)
            } else {
                it.copy(index = next, notice = null)
            }
        }
    }

    /** A row of the list: opens that question, with the answer already given if there is one. */
    fun open(index: Int) {
        val list = visible.value
        val question = list.getOrNull(index) ?: return
        dictationSession.cancel()
        seedDraft(question)
        core.update { it.copy(overview = false, fromOverview = true, index = index, notice = null) }
    }

    // ---- dictation ----

    fun startDictation() {
        val id = current()?.id ?: return
        dictationSession.start(language) { text -> drafts.appendDictated(id, text) }
    }

    fun stopDictation() = dictationSession.stop()

    companion object {
        /** The brief asks for eight questions by default: enough to cover the sections, few enough to answer. */
        const val DEFAULT_MAX_QUESTIONS: Int = 8
    }
}
