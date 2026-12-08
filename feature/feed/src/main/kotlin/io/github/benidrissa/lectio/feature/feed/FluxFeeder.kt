package io.github.benidrissa.lectio.feature.feed

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.QuestionService
import io.github.benidrissa.lectio.model.ReadingPlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch

/** What the "feed the flux" button shows. */
internal sealed interface FeederState {
    /** The feeder has not answered yet whether it has something to offer: nothing is drawn. */
    data object Checking : FeederState

    /** No document has a block seen: nothing is drawn. */
    data object NothingToOffer : FeederState

    /**
     * A press would use [title]. [engine] is who would write the questions (null when it could not be read).
     * [confirming] is true when the cloud would write them and the person has to agree before anything is sent.
     */
    data class Ready(val title: String, val engine: AiEngineKind?, val confirming: Boolean = false) : FeederState

    /** [sectionsTotal] is 0 while it is not known. */
    data class Working(val sectionsDone: Int = 0, val sectionsTotal: Int = 0) : FeederState

    data class Done(val created: Int, val title: String) : FeederState

    /** The engine created no question for the document; [nextTitle] is the document the next press would use, if any. */
    data class NothingNew(val title: String, val nextTitle: String?, val engine: AiEngineKind?) : FeederState

    /** A passing failure: a quiet note; the button stays, on the same document. */
    data class Failed(val title: String, val engine: AiEngineKind?) : FeederState

    /** Why a document can give nothing, for good. */
    enum class Why { NO_TEXT, MISSING }

    /** The document can give nothing and is not offered again; [nextTitle] is the document the next press would use, if any. */
    data class Unusable(val title: String, val why: Why, val nextTitle: String?, val engine: AiEngineKind?) : FeederState
}

/**
 * Turns what the person has already read into questions, on demand: one press is one document and at most [MAX_QUESTIONS]
 * questions. Nothing is generated before a press, and nothing is sent to the cloud before the person confirms.
 *
 * [questions] is a provider because getting the question service builds the AI stack: it is called only to read the engine
 * (once, off the main thread, in [refresh]) and when the person asks for something.
 */
internal class FluxFeeder(
    private val documents: DocumentRepository,
    private val questions: () -> QuestionService,
    workDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private class Candidate(val id: String, val title: String, val plan: ReadingPlan)

    private val scope = CoroutineScope(SupervisorJob() + workDispatcher)
    private val mutableState = MutableStateFlow<FeederState>(FeederState.Checking)
    val state: StateFlow<FeederState> = mutableState

    private var candidates: List<Candidate> = emptyList()
    private val used = HashSet<String>()
    private var job: Job? = null

    private val busy: Boolean get() = job?.isActive == true

    private fun next(): Candidate? = candidates.firstOrNull { it.id !in used }

    /** Looks at what has been read and who would write the questions. Calls no generation. */
    fun refresh() {
        if (busy) return
        job =
            scope.launch {
                try {
                    candidates = loadCandidates()
                    val first = next()
                    mutableState.value = if (first == null) FeederState.NothingToOffer else FeederState.Ready(first.title, readEngine())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    mutableState.value = FeederState.NothingToOffer
                }
            }
    }

    /** The main button. With the cloud, the first thing it does is ask the person to confirm. */
    fun press() = start(confirmed = false)

    /** The person agreed that the cloud writes the questions. */
    fun confirm() = start(confirmed = true)

    /** The person changed their mind: back to the button. */
    fun cancel() {
        val now = mutableState.value
        if (now is FeederState.Ready && now.confirming) mutableState.value = now.copy(confirming = false)
    }

    fun close() = scope.cancel()

    private fun start(confirmed: Boolean) {
        if (busy) return
        val candidate = next() ?: return
        job =
            scope.launch {
                var engine: AiEngineKind? = null
                try {
                    val service = questions()
                    engine = service.engine()
                    if (engine == AiEngineKind.CLOUD && !confirmed) {
                        mutableState.value = FeederState.Ready(candidate.title, engine, confirming = true)
                        return@launch
                    }
                    mutableState.value = FeederState.Working()
                    var verdict: GenerationProgress? = null
                    service.generate(candidate.id, candidate.plan, MAX_QUESTIONS).untilVerdict().collect { event ->
                        when (event) {
                            is GenerationProgress.Working ->
                                mutableState.value = FeederState.Working(event.sectionsDone, event.sectionsTotal)
                            else -> verdict = event
                        }
                    }
                    when (val result = verdict) {
                        is GenerationProgress.Done -> {
                            used.add(candidate.id)
                            mutableState.value =
                                if (result.created > 0) {
                                    FeederState.Done(result.created, candidate.title)
                                } else {
                                    FeederState.NothingNew(candidate.title, next()?.title, engine)
                                }
                        }
                        is GenerationProgress.Failed -> {
                            val why = permanentReason(result.reason)
                            if (why == null) {
                                mutableState.value = FeederState.Failed(candidate.title, engine)
                            } else {
                                used.add(candidate.id)
                                mutableState.value = FeederState.Unusable(candidate.title, why, next()?.title, engine)
                            }
                        }
                        else -> mutableState.value = FeederState.Failed(candidate.title, engine)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    mutableState.value = FeederState.Failed(candidate.title, engine)
                }
            }
    }

    private suspend fun readEngine(): AiEngineKind? =
        try {
            questions().engine()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        }

    /** The documents with at least one block seen, most recently opened first, each with the plan of the blocks seen. */
    private suspend fun loadCandidates(): List<Candidate> =
        documents.observeAll().first().mapNotNull { info ->
            val seen = documents.seenBlocks(info.id)
            if (seen.isEmpty()) null else Candidate(info.id, info.title, ReadingPlan(firstBlock = seen.min(), lastBlock = seen.max()))
        }

    /** Whether the reason of a failure is one that a second try will not change; null for a passing one. */
    private fun permanentReason(reason: String): FeederState.Why? =
        when (reason) {
            QUIZ_NO_TEXT -> FeederState.Why.NO_TEXT
            QUIZ_MISSING_DOCUMENT -> FeederState.Why.MISSING
            else -> null
        }

    companion object {
        // The two reasons that the question service reports for a document that cannot give anything (its own constants).
        const val QUIZ_NO_TEXT: String = "Ce document ne contient pas assez de texte courant pour préparer des questions."
        const val QUIZ_MISSING_DOCUMENT: String = "Ce document est introuvable dans la bibliothèque."

        /** One press, one document, at most this many questions. */
        const val MAX_QUESTIONS: Int = 12
    }
}

/** The progress of a generation up to its first verdict, which it includes. */
private fun Flow<GenerationProgress>.untilVerdict(): Flow<GenerationProgress> =
    transformWhile { event ->
        emit(event)
        event is GenerationProgress.Working
    }
