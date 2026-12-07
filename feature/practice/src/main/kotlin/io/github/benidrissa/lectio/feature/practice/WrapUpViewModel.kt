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
import io.github.benidrissa.lectio.model.ReviewCard
import io.github.benidrissa.lectio.model.ReviewRepository
import io.github.benidrissa.lectio.model.SessionRating
import io.github.benidrissa.lectio.model.SessionRepository
import io.github.benidrissa.lectio.model.Technique
import kotlinx.coroutines.CancellationException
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

/** The optional mini-quiz of a session that had no pre-questions. */
internal sealed interface MiniQuiz {
    /** Not offered: the session had its pre-questions. */
    data object Hidden : MiniQuiz

    /** Offered, not started. */
    data object Offer : MiniQuiz

    data class Generating(val sectionsDone: Int, val sectionsTotal: Int) : MiniQuiz

    data class Failed(val reason: String?) : MiniQuiz

    /** Generation ended without a usable question. */
    data object NoneWritten : MiniQuiz

    /** [ids] are the questions of the quiz, [index] the one being answered. */
    data class Answering(val ids: List<Long>, val index: Int) : MiniQuiz

    /** All answered or skipped: the answers are shown with the others. */
    data object Done : MiniQuiz
}

internal enum class WrapNotice { FLAGGED, SAVE_FAILED }

internal data class WrapUpUi(
    val loaded: Boolean = false,
    val hasPart: Boolean = false,
    val partTitle: String? = null,
    val plan: ReadingPlan = ReadingPlan(),
    val hasSession: Boolean = false,
    /** The questions whose answer is shown, in reading order: guess and answer side by side. */
    val revealed: List<Question> = emptyList(),
    val tally: QuizTally = QuizTally(0, 0),
    val miniQuiz: MiniQuiz = MiniQuiz.Hidden,
    /** The mini-quiz question being answered, with its place in the quiz. */
    val miniQuestion: Question? = null,
    val miniPosition: Int = 0,
    val miniTotal: Int = 0,
    /** True when the mini-quiz would be written by the cloud: the text is then sent. */
    val miniCloud: Boolean = false,
    val reviewsOn: Boolean = false,
    /** Cards that exist for the questions of this session. */
    val cards: Int = 0,
    /** True when there is something reviews could be made from, or a mini-quiz that will write it. */
    val reviewsPossible: Boolean = false,
    val rating: SessionRating? = null,
    val finishing: Boolean = false,
    val notice: WrapNotice? = null,
    val dictation: DictationUi = DictationUi.Idle,
    val dictationAvailable: Boolean = true,
    val spacedEvidence: Evidence? = null,
    val routineEvidence: Evidence? = null,
)

/**
 * The end of a session. Shows the guesses beside the right answers, lets the person say whether they were right (and keeps the
 * figures in the session), offers the optional mini-quiz, plans the reviews, and records whether the session was useful.
 */
internal class WrapUpViewModel(
    private val documentId: String,
    private val sessionId: Long?,
    private val questions: QuestionService,
    private val reviews: ReviewRepository,
    private val sessions: SessionRepository,
    private val documents: DocumentRepository,
    dictation: Dictation,
    coach: Coach,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private data class Core(
        val loaded: Boolean = false,
        val hasPart: Boolean = false,
        val partTitle: String? = null,
        val plan: ReadingPlan = ReadingPlan(),
        val engine: AiEngineKind? = null,
        val miniQuiz: MiniQuiz = MiniQuiz.Hidden,
        val reviewsOn: Boolean = false,
        val rating: SessionRating? = null,
        val finishing: Boolean = false,
        val notice: WrapNotice? = null,
    )

    private val core = MutableStateFlow(Core())
    private val visible = MutableStateFlow<List<Question>>(emptyList())
    private val cards = MutableStateFlow<List<ReviewCard>>(emptyList())
    private val dictationSession = DictationSession(viewModelScope, dictation)
    private val spacedEvidence: Evidence? = attempt { coach.evidence(Technique.SPACED_REVIEW) }.getOrNull()
    private val routineEvidence: Evidence? = attempt { coach.evidence(Technique.FULL_ROUTINE) }.getOrNull()
    private var plan: ReadingPlan = ReadingPlan()
    private var language: String = "fr"
    private var lastRecorded: QuizTally? = null
    private var miniJob: Job? = null

    /** The answers being written in the mini-quiz. */
    val drafts = AnswerDrafts()

    val state: StateFlow<WrapUpUi> =
        combine(core, visible, cards, dictationSession.state) { now, list, deck, dictationUi ->
            val ids = list.mapTo(HashSet()) { it.id }
            val quiz = now.miniQuiz
            val answering = quiz as? MiniQuiz.Answering
            val revealed = list.filter { it.revealed }
            WrapUpUi(
                loaded = now.loaded,
                hasPart = now.hasPart,
                partTitle = now.partTitle,
                plan = now.plan,
                hasSession = sessionId != null,
                revealed = revealed,
                tally = quizTally(revealed),
                miniQuiz = quiz,
                miniQuestion = answering?.let { a -> a.ids.getOrNull(a.index)?.let { id -> list.firstOrNull { it.id == id } } },
                miniPosition = (answering?.index ?: 0) + 1,
                miniTotal = answering?.ids?.size ?: 0,
                miniCloud = now.engine == AiEngineKind.CLOUD,
                reviewsOn = now.reviewsOn,
                cards = deck.count { it.documentId == documentId && it.questionId in ids },
                reviewsPossible = list.isNotEmpty() || quiz != MiniQuiz.Hidden,
                rating = now.rating,
                finishing = now.finishing,
                notice = now.notice,
                dictation = dictationUi,
                dictationAvailable = dictationSession.available,
                spacedEvidence = spacedEvidence,
                routineEvidence = routineEvidence,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), WrapUpUi(spacedEvidence = spacedEvidence, routineEvidence = routineEvidence))

    init {
        viewModelScope.launch { open() }
    }

    private suspend fun open() {
        val session = sessionId?.let { id -> attempt { sessions.get(id) }.getOrNull() }
        plan = session?.plan ?: ReadingPlan()
        language = dictationLanguage(attempt { documents.get(documentId) }.getOrNull()?.language)
        val partTitle = if (plan.hasPart) attempt { partTitleOf(documents.content(documentId), plan) }.getOrNull() else null
        val engine = attempt { questions.engine() }.getOrNull()

        viewModelScope.launch {
            questions.observe(documentId).map { visibleQuestions(it, plan) }.catch { emit(emptyList()) }.collect { visible.value = it }
        }
        viewModelScope.launch {
            reviews.observeAll().catch { emit(emptyList()) }.collect { cards.value = it }
        }

        val stored = attempt { visibleQuestions(questions.observe(documentId).first(), plan) }.getOrDefault(emptyList())
        visible.value = stored
        // The answers are shown now, after the reading, when the session had its questions. In a session without any, the questions
        // that a mini-quiz writes keep their answer hidden until they have been answered.
        if (plan.prequestions || stored.any { it.answered }) attempt { questions.revealAll(documentId) }
        val offerMiniQuiz = !plan.prequestions || stored.isEmpty()
        core.update {
            it.copy(
                loaded = true,
                hasPart = plan.hasPart,
                partTitle = partTitle,
                plan = plan,
                engine = engine,
                miniQuiz = if (offerMiniQuiz) MiniQuiz.Offer else MiniQuiz.Hidden,
                reviewsOn = plan.spacedReviews,
                rating = session?.rating,
            )
        }
        if (plan.spacedReviews) createCards()
    }

    // ---- answers beside guesses ----

    /** « J'avais bon » / « Je m'étais trompé »: kept in the question, and counted in the figures of the session. */
    fun judge(questionId: Long, wasRight: Boolean) {
        viewModelScope.launch {
            attempt { questions.judgeGuess(questionId, wasRight) }
                .onSuccess { recordQuiz() }
                .onFailure { core.update { it.copy(notice = WrapNotice.SAVE_FAILED) } }
        }
    }

    /** « Question incorrecte »: the question and its review card go, and the figures follow. */
    fun flag(questionId: Long) {
        viewModelScope.launch {
            attempt { questions.flag(questionId) }
                .onSuccess {
                    visible.update { list -> list.filterNot { it.id == questionId } }
                    drafts.clear(questionId)
                    core.update { it.copy(notice = WrapNotice.FLAGGED) }
                    recordQuiz()
                    if (miniIdsContain(questionId)) advanceMini(questionId)
                }
                .onFailure { core.update { it.copy(notice = WrapNotice.SAVE_FAILED) } }
        }
    }

    /** Stores how many guesses were right out of those the person judged. Nothing is stored before the first judgement. */
    private suspend fun recordQuiz() {
        val id = sessionId ?: return
        val fresh = attempt { visibleQuestions(questions.observe(documentId).first(), plan) }.getOrNull() ?: return
        val tally = quizTally(fresh.filter { it.revealed })
        if (tally.total == 0 && lastRecorded == null) return
        if (tally == lastRecorded) return
        attempt { sessions.setQuiz(id, tally.correct, tally.total) }.onSuccess { lastRecorded = tally }
    }

    // ---- the optional mini-quiz ----

    /** « Vérifier ce que j'ai retenu (facultatif) »: three questions are written, then asked one at a time. */
    fun startMiniQuiz() {
        val quiz = core.value.miniQuiz
        if (quiz != MiniQuiz.Offer && quiz !is MiniQuiz.Failed && quiz != MiniQuiz.NoneWritten) return
        miniJob?.cancel()
        miniJob =
            viewModelScope.launch {
                core.update { it.copy(miniQuiz = MiniQuiz.Generating(0, 0), notice = null) }
                var failure: String? = null
                var failed = false
                try {
                    questions.generate(documentId, plan, MINI_QUIZ_SIZE).untilVerdict().collect { event ->
                        when (event) {
                            is GenerationProgress.Working ->
                                core.update { it.copy(miniQuiz = MiniQuiz.Generating(event.sectionsDone, event.sectionsTotal)) }
                            is GenerationProgress.Failed -> {
                                failed = true
                                failure = event.reason.ifBlank { null }
                            }
                            is GenerationProgress.Done -> Unit
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                }
                if (failed) {
                    core.update { it.copy(miniQuiz = MiniQuiz.Failed(failure)) }
                    return@launch
                }
                val fresh = attempt { visibleQuestions(questions.observe(documentId).first(), plan) }.getOrDefault(emptyList())
                visible.value = fresh
                val candidates = fresh.filter { !it.answered && !it.revealed }.take(MINI_QUIZ_SIZE)
                core.update {
                    it.copy(miniQuiz = if (candidates.isEmpty()) MiniQuiz.NoneWritten else MiniQuiz.Answering(candidates.map { q -> q.id }, 0))
                }
            }
    }

    private fun currentMini(): Question? {
        val quiz = core.value.miniQuiz as? MiniQuiz.Answering ?: return null
        val id = quiz.ids.getOrNull(quiz.index) ?: return null
        return visible.value.firstOrNull { it.id == id }
    }

    private fun miniIdsContain(id: Long): Boolean = (core.value.miniQuiz as? MiniQuiz.Answering)?.ids?.contains(id) == true

    fun onMiniTextChange(text: String) {
        val id = currentMini()?.id ?: return
        drafts.type(id, text)
    }

    fun saveMini() {
        val question = currentMini() ?: return
        val draft = drafts[question.id]
        val text = draft.text.trim()
        if (text.isEmpty()) return
        dictationSession.cancel()
        viewModelScope.launch {
            attempt { questions.saveGuess(question.id, text, draft.mode) }
                .onSuccess { advanceMini(question.id) }
                .onFailure { core.update { it.copy(notice = WrapNotice.SAVE_FAILED) } }
        }
    }

    fun thinkMini() {
        val question = currentMini() ?: return
        dictationSession.cancel()
        viewModelScope.launch {
            attempt { questions.saveGuess(question.id, null, AnswerMode.MENTAL) }
                .onSuccess {
                    drafts.clear(question.id)
                    advanceMini(question.id)
                }
                .onFailure { core.update { it.copy(notice = WrapNotice.SAVE_FAILED) } }
        }
    }

    fun skipMini() {
        val question = currentMini() ?: return
        dictationSession.cancel()
        viewModelScope.launch { advanceMini(question.id) }
    }

    fun flagMini() {
        val question = currentMini() ?: return
        dictationSession.cancel()
        flag(question.id)
    }

    /** Moves on after the question [answeredId], unless the quiz has moved on already. */
    private suspend fun advanceMini(answeredId: Long) {
        val quiz = core.value.miniQuiz as? MiniQuiz.Answering ?: return
        if (quiz.ids.getOrNull(quiz.index) != answeredId) return
        val next = quiz.index + 1
        if (next < quiz.ids.size) {
            core.update { it.copy(miniQuiz = quiz.copy(index = next), notice = null) }
        } else {
            // The last one is answered: the answers come out, next to the guesses.
            attempt { questions.revealAll(documentId) }
            if (core.value.reviewsOn) createCards()
            core.update { it.copy(miniQuiz = MiniQuiz.Done, notice = null) }
        }
    }

    fun startMiniDictation() {
        val id = currentMini()?.id ?: return
        dictationSession.start(language) { text -> drafts.appendDictated(id, text) }
    }

    fun stopMiniDictation() = dictationSession.stop()

    // ---- reviews ----

    /** « Programmer des révisions »: the person switches the reviews on here. */
    fun enableReviews() {
        if (core.value.reviewsOn) return
        core.update { it.copy(reviewsOn = true) }
        viewModelScope.launch { createCards() }
    }

    private suspend fun createCards() {
        attempt { reviews.createForDocument(documentId, clock()) }
    }

    // ---- rating and end ----

    /** « Utile » / « Pas utile ». */
    fun rate(rating: SessionRating) {
        val id = sessionId ?: return
        viewModelScope.launch {
            attempt { sessions.rate(id, rating) }
                .onSuccess { core.update { it.copy(rating = rating) } }
                .onFailure { core.update { it.copy(notice = WrapNotice.SAVE_FAILED) } }
        }
    }

    /** « Terminer »: the session is closed, then the screen leaves. A session that cannot be closed does not trap the person here. */
    fun finish(onFinished: () -> Unit) {
        if (core.value.finishing) return
        core.update { it.copy(finishing = true) }
        dictationSession.cancel()
        viewModelScope.launch {
            if (sessionId != null) attempt { sessions.finish(sessionId) }
            onFinished()
        }
    }

    companion object {
        /** The brief asks for three questions: a check, not an exam. */
        const val MINI_QUIZ_SIZE: Int = 3
    }
}
