package io.github.benidrissa.lectio.feature.practice

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.Coach
import io.github.benidrissa.lectio.model.Dictation
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.Evidence
import io.github.benidrissa.lectio.model.LlmClient
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.RecallResult
import io.github.benidrissa.lectio.model.RecallService
import io.github.benidrissa.lectio.model.SessionRepository
import io.github.benidrissa.lectio.model.Technique
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal enum class RecallPhase { LOADING, INPUT, COMPARING, FAILED, RESULT }

internal data class RecallUi(
    val phase: RecallPhase = RecallPhase.LOADING,
    val hasPart: Boolean = false,
    val partTitle: String? = null,
    val result: RecallResult? = null,
    /** True when the comparison would go through the cloud: the text of the document is then sent. */
    val cloud: Boolean = false,
    val dictation: DictationUi = DictationUi.Idle,
    val dictationAvailable: Boolean = true,
    val evidence: Evidence? = null,
) {
    val found: Int get() = result?.ideas?.count { it.found } ?: 0
    val total: Int get() = result?.ideas?.size ?: 0
}

/** The key of the one draft of this screen in [AnswerDrafts]. */
internal const val RecallDraftKey: Long = 0L

/**
 * Module C. The text stays hidden; the person writes or dictates what they remember; the comparison with the main ideas is made by
 * [RecallService] over the part the session covers, and its figures are stored in the session.
 */
internal class RecallViewModel(
    private val documentId: String,
    private val sessionId: Long?,
    private val recall: RecallService,
    private val sessions: SessionRepository,
    private val documents: DocumentRepository,
    dictation: Dictation,
    private val ai: LlmClient,
    coach: Coach,
) : ViewModel() {
    private data class Core(
        val phase: RecallPhase = RecallPhase.LOADING,
        val hasPart: Boolean = false,
        val partTitle: String? = null,
        val result: RecallResult? = null,
        val cloud: Boolean = false,
    )

    private val core = MutableStateFlow(Core())
    private val dictationSession = DictationSession(viewModelScope, dictation)
    private val evidence: Evidence? = attempt { coach.evidence(Technique.RECALL) }.getOrNull()
    private val planLoaded = CompletableDeferred<Unit>()
    private var plan: ReadingPlan = ReadingPlan()
    private var language: String = "fr"

    /** What the person has written or dictated. */
    val drafts = AnswerDrafts()

    val state: StateFlow<RecallUi> =
        combine(core, dictationSession.state) { now, dictationUi ->
            RecallUi(
                phase = now.phase,
                hasPart = now.hasPart,
                partTitle = now.partTitle,
                result = now.result,
                cloud = now.cloud,
                dictation = dictationUi,
                dictationAvailable = dictationSession.available,
                evidence = evidence,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RecallUi(evidence = evidence))

    init {
        viewModelScope.launch { open() }
    }

    private suspend fun open() {
        val session = sessionId?.let { id -> attempt { sessions.get(id) }.getOrNull() }
        plan = session?.plan ?: ReadingPlan()
        language = dictationLanguage(attempt { documents.get(documentId) }.getOrNull()?.language)
        val partTitle = if (plan.hasPart) attempt { partTitleOf(documents.content(documentId), plan) }.getOrNull() else null
        val cloud = attempt { ai.ready() }.getOrNull() == AiEngineKind.CLOUD
        planLoaded.complete(Unit)
        // The person comes back to this step of the same session: the comparison already made is shown again.
        val previous =
            sessionId?.let { id -> attempt { recall.observe(documentId).first() }.getOrDefault(emptyList()).lastOrNull { it.sessionId == id } }
        core.update {
            it.copy(
                phase = if (previous != null) RecallPhase.RESULT else RecallPhase.INPUT,
                hasPart = plan.hasPart,
                partTitle = partTitle,
                result = previous,
                cloud = cloud,
            )
        }
    }

    fun onTextChange(text: String) = drafts.type(RecallDraftKey, text)

    /** « Comparer ». The figures go to the session so that the progress screen can show them. */
    fun compare() {
        val draft = drafts[RecallDraftKey]
        val text = draft.text.trim()
        val phase = core.value.phase
        if (text.isEmpty() || phase == RecallPhase.COMPARING || phase == RecallPhase.RESULT || phase == RecallPhase.LOADING) return
        dictationSession.cancel()
        core.update { it.copy(phase = RecallPhase.COMPARING) }
        viewModelScope.launch {
            planLoaded.await()
            attempt { recall.compare(documentId, sessionId, text, draft.mode, plan) }
                .onSuccess { result ->
                    val found = result.ideas.count { it.found }
                    if (sessionId != null && result.ideas.isNotEmpty()) attempt { sessions.setRecall(sessionId, found, result.ideas.size) }
                    core.update { it.copy(phase = RecallPhase.RESULT, result = result) }
                }
                .onFailure { core.update { it.copy(phase = RecallPhase.FAILED) } }
        }
    }

    fun startDictation() {
        val phase = core.value.phase
        if (phase != RecallPhase.INPUT && phase != RecallPhase.FAILED) return
        dictationSession.start(language) { text -> drafts.appendDictated(RecallDraftKey, text) }
    }

    fun stopDictation() = dictationSession.stop()
}
