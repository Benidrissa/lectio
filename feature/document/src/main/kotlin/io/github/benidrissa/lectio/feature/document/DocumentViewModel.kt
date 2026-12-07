package io.github.benidrissa.lectio.feature.document

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.Coach
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentPart
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.Evidence
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.ReviewRepository
import io.github.benidrissa.lectio.model.SessionRecord
import io.github.benidrissa.lectio.model.SessionRepository
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.Suggestion
import io.github.benidrissa.lectio.model.Technique
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

internal sealed interface DocumentUiState {
    /** The defaults (last goal and time) are being read. */
    data object Loading : DocumentUiState

    /** The document is gone, for example deleted from the library meanwhile. */
    data object Missing : DocumentUiState

    data class Ready(
        val document: DocumentInfo,
        val goal: Goal,
        /** One of [TimeStops]. */
        val minutes: Int,
        /** What the coach proposes for this goal and time. */
        val suggestion: Suggestion,
        /** The plan that "Commencer" will use: the suggestion's, or the person's own after "Modifier". */
        val plan: ReadingPlan,
        /** True when [plan] is not the suggestion's. */
        val modified: Boolean,
        /** Indicative minutes of [plan]. */
        val estimatedMinutes: Int,
        /** The reading speed behind the time estimates (never shown). */
        val wordsPerMinute: Int,
        /** The evidence of every technique, for the badges. */
        val evidence: Map<Technique, Evidence>,
        /**
         * The session of this document that was left unfinished on the same part as the one chosen, if any. A session on another
         * chapter is not offered for resuming.
         */
        val unfinished: SessionRecord?,
        /** The part to work on (a chapter of a long book), or null for the whole document. */
        val part: DocumentPart? = null,
        /** True once the person chose the part themselves (or the whole document): the proposal no longer follows the time. */
        val partPicked: Boolean = false,
        /** The table of contents to choose a part from, when the document is long and has headings. */
        val outline: DocumentOutline? = null,
        /** The structure of a long document is still being read; « Commencer » waits for it so that the part is not missed. */
        val partsLoading: Boolean = false,
        val cardCount: Int,
        /** True while the session is being created, so that a double touch starts only one. */
        val starting: Boolean = false,
        /** The last attempt to start failed: the screen says so once. */
        val startFailed: Boolean = false,
    ) : DocumentUiState {
        /** The `ruleId` of the session: the suggestion's rule, or none when the person changed the plan (the statistics of a rule must not mix). */
        val ruleId: String? get() = if (modified) null else suggestion.ruleId
    }
}

internal class DocumentViewModel(
    private val documentId: String,
    private val documents: DocumentRepository,
    private val coach: Coach,
    private val sessions: SessionRepository,
    private val settings: SettingsRepository,
    reviews: ReviewRepository,
    /** Where the structure of a long document is worked out (a walk over every block). Tests pass an immediate one. */
    private val computeContext: CoroutineContext = Dispatchers.Default,
) : ViewModel() {
    /** The person's choices. [custom] is the plan they edited, or null while they follow the suggestion. */
    private data class Choice(val goal: Goal, val minutes: Int, val custom: ReadingPlan? = null, val part: PartPick = PartPick.Auto)

    /** The structure of the document: not read yet, nothing to divide (short or without headings), or its outline. */
    private sealed interface OutlineState {
        data object Loading : OutlineState

        data object Unavailable : OutlineState

        data class Available(val outline: DocumentOutline) : OutlineState
    }

    private data class Inputs(val choice: Choice?, val outline: OutlineState, val transient: Transient)

    private data class Around(val unfinished: SessionRecord?, val history: List<SessionRecord>, val cardCount: Int)

    private data class Transient(val starting: Boolean = false, val failed: Boolean = false)

    private val choice = MutableStateFlow<Choice?>(null)
    private val transient = MutableStateFlow(Transient())
    private val outline = MutableStateFlow<OutlineState>(OutlineState.Loading)
    private val evidence: Map<Technique, Evidence> = Technique.entries.associateWith { coach.evidence(it) }

    init {
        viewModelScope.launch {
            val defaults =
                try {
                    settings.current()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppSettings()
                }
            choice.value = Choice(defaults.lastGoal, nearestTimeStop(defaults.lastMinutes))
        }
        viewModelScope.launch { outline.value = loadOutline() }
    }

    /** Reads the structure of the document, but only when it is long: a short one is always taken whole. Never throws. */
    private suspend fun loadOutline(): OutlineState {
        try {
            val document = documents.get(documentId) ?: return OutlineState.Unavailable
            val wpm = try { settings.current().wordsPerMinute } catch (e: CancellationException) { throw e } catch (e: Exception) { AppSettings().wordsPerMinute }
            if (!isLongDocument(document.stats.wordCount, wpm)) return OutlineState.Unavailable
            val content = documents.content(documentId)
            val built = withContext(computeContext) { buildOutline(content) }
            return if (built == null) OutlineState.Unavailable else OutlineState.Available(built)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return OutlineState.Unavailable
        } catch (e: OutOfMemoryError) {
            return OutlineState.Unavailable
        }
    }

    private val around: Flow<Around> =
        combine(sessions.observeAll().catch { emit(emptyList()) }, reviews.observeAll().catch { emit(emptyList()) }) { history, cards ->
            Around(
                unfinished = try { sessions.unfinished(documentId) } catch (e: CancellationException) { throw e } catch (e: Exception) { null },
                history = history,
                cardCount = cards.count { it.documentId == documentId },
            )
        }

    private val wordsPerMinute: Flow<Int> =
        settings.settings.map { it.wordsPerMinute }.catch { emit(AppSettings().wordsPerMinute) }.distinctUntilChanged()

    private val inputs: Flow<Inputs> = combine(choice, outline, transient) { c, o, t -> Inputs(c, o, t) }

    val state: StateFlow<DocumentUiState> =
        combine(documents.observe(documentId).catch { emit(null) }, inputs, around, wordsPerMinute) { document, inputs, around, wpm ->
            val choice = inputs.choice
            when {
                document == null && choice == null -> DocumentUiState.Loading
                document == null -> DocumentUiState.Missing
                choice == null -> DocumentUiState.Loading
                else -> buildReady(document, choice, inputs, around, wpm)
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DocumentUiState.Loading)

    private fun buildReady(document: DocumentInfo, choice: Choice, inputs: Inputs, around: Around, wpm: Int): DocumentUiState.Ready {
        val outline = (inputs.outline as? OutlineState.Available)?.outline
        val part = resolvePart(choice.part, outline, document, choice.minutes, wpm)
        val raw = coach.suggest(document, part, choice.goal, choice.minutes, around.history, wpm)
        // The plan must cover the part whatever the coach did with it: « Commencer » starts a session on exactly that.
        val suggestion = if (raw.plan.isAbout(part)) raw else raw.copy(plan = raw.plan.over(part))
        val base = suggestion.plan.consistent()
        val plan = choice.custom?.over(part)?.consistent() ?: base
        val modified = plan != base
        val measured = if (part != null) document.copy(stats = document.stats.copy(wordCount = part.wordCount)) else document
        val unfinished =
            (around.history.filter { it.documentId == documentId && it.endedAt == null } + listOfNotNull(around.unfinished))
                .filter { it.plan.isAbout(part) }
                .maxByOrNull { it.startedAt }
        return DocumentUiState.Ready(
            document = document,
            goal = choice.goal,
            minutes = choice.minutes,
            suggestion = suggestion,
            plan = plan,
            modified = modified,
            estimatedMinutes = if (modified) coach.estimateMinutes(measured, plan, wpm) else suggestion.estimatedMinutes,
            wordsPerMinute = wpm,
            evidence = evidence,
            unfinished = unfinished,
            part = part,
            partPicked = choice.part != PartPick.Auto,
            outline = outline,
            partsLoading = inputs.outline is OutlineState.Loading && isLongDocument(document.stats.wordCount, wpm),
            cardCount = around.cardCount,
            starting = inputs.transient.starting,
            startFailed = inputs.transient.failed,
        )
    }

    private fun ready(): DocumentUiState.Ready? = state.value as? DocumentUiState.Ready

    // A new goal, time or type means a new suggestion: edits made to the previous plan no longer apply.
    fun setGoal(goal: Goal) = choice.update { it?.copy(goal = goal, custom = null) }

    fun setMinutes(minutes: Int) = choice.update { it?.copy(minutes = nearestTimeStop(minutes), custom = null) }

    /** The person picks the section (with its sub-sections) to work on, or the whole document with null. */
    fun choosePart(section: Int?) =
        choice.update { it?.copy(part = if (section == null) PartPick.Whole else PartPick.Section(section), custom = null) }

    /** Back to the part the app proposes for the time chosen. */
    fun followProposedPart() = choice.update { it?.copy(part = PartPick.Auto, custom = null) }

    fun setDocType(type: DocType) {
        val current = ready()?.document ?: return
        if (type == current.docType) return
        choice.update { it?.copy(custom = null) }
        viewModelScope.launch {
            try {
                // Choosing the detected type again goes back to the detection rather than recording a correction.
                documents.setDocType(documentId, if (type == current.detectedType) null else type)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type stays as it was; the drop-down still shows the stored one.
            }
        }
    }

    private fun edit(change: (ReadingPlan) -> ReadingPlan) {
        val current = ready() ?: return
        val edited = change(current.plan).consistent()
        // Putting the plan back to the suggestion's own means following the suggestion again.
        choice.update { it?.copy(custom = if (edited == current.suggestion.plan.consistent()) null else edited) }
    }

    fun setPrequestions(on: Boolean) = edit { it.withPrequestions(on) }

    fun setReading(mode: ReadingMode) = edit { it.withReading(mode) }

    fun setRecall(on: Boolean) = edit { it.withRecall(on) }

    fun setSpacedReviews(on: Boolean) = edit { it.withSpacedReviews(on) }

    fun setListen(on: Boolean) = edit { it.withListen(on) }

    fun revertToSuggestion() = choice.update { it?.copy(custom = null) }

    /**
     * "Commencer" (or "Recommencer" when a session was left unfinished, which is then closed): keeps the goal and time as the new
     * defaults, starts the session with the chosen plan and reports its id.
     */
    fun start(onStarted: (sessionId: Long) -> Unit) {
        val shown = ready() ?: return
        if (transient.value.starting) return
        transient.value = Transient(starting = true)
        viewModelScope.launch {
            try {
                // A long book whose structure is still being read: wait for it, or the session would cover the whole book.
                var ready = shown
                if (shown.partsLoading) {
                    outline.first { it !is OutlineState.Loading }
                    ready = (state.first { it !is DocumentUiState.Ready || !it.partsLoading } as? DocumentUiState.Ready) ?: shown
                }
                settings.update { it.copy(lastGoal = ready.goal, lastMinutes = ready.minutes) }
                ready.unfinished?.let { sessions.finish(it.id) }
                val session =
                    sessions.start(documentId, ready.document.docType, ready.goal, ready.minutes, ready.plan, ready.ruleId)
                transient.value = Transient()
                onStarted(session.id)
            } catch (e: CancellationException) {
                transient.value = Transient()
                throw e
            } catch (e: Exception) {
                transient.value = Transient(failed = true)
            }
        }
    }

    /** "Reprendre": goes back into the unfinished session as it was. */
    fun resume(onStarted: (sessionId: Long) -> Unit) {
        val session = ready()?.unfinished ?: return
        onStarted(session.id)
    }

    fun startFailureShown() = transient.update { it.copy(failed = false) }
}
