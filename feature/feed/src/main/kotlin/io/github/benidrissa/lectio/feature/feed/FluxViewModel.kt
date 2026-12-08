package io.github.benidrissa.lectio.feature.feed

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.benidrissa.lectio.feed.AntiCopy
import io.github.benidrissa.lectio.feed.AttemptGate
import io.github.benidrissa.lectio.feed.Contest
import io.github.benidrissa.lectio.feed.Thresholds
import io.github.benidrissa.lectio.feed.service.FeedSupply
import io.github.benidrissa.lectio.feed.service.FeedSupplySource
import io.github.benidrissa.lectio.feed.service.PaceSource
import io.github.benidrissa.lectio.feed.service.QuestSource
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.Dictation
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FeedAttempt
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.FeedOutcome
import io.github.benidrissa.lectio.model.FeedRun
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.JudgeMode
import io.github.benidrissa.lectio.model.Scoreboard
import io.github.benidrissa.lectio.model.Verdict
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZoneId

/** The second chance of a miss is asked at least this many places after it: three other cards come between. */
private const val SECOND_CHANCE_GAP = 4

/**
 * The logic of the Flux screen, without any drawing. Every action is safe to call twice, and an exception of a service ends in the
 * unavailable state (the first load) or in a quiet [FluxNotice]: nothing here crashes the screen. Cancellation is rethrown.
 *
 * The service is called on [workDispatcher], never on the main thread. [dictation] is a provider because Flux is the first screen
 * of the app and must not build the speech stack: it is called only when the person touches the microphone.
 *
 * Money comes from the service only: a point is paid for a judged attempt, so nothing here (opening, reading, skipping, moving on)
 * ever asks for one.
 */
internal class FluxViewModel(
    private val feed: FeedService,
    private val supply: FeedSupplySource?,
    private val documents: DocumentRepository,
    dictation: () -> Dictation,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val workDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** The quests of the day; null (the default) leaves them out. */
    private val quests: QuestSource? = null,
    /** How to adapt a run to the person; null (the default) leaves every run as the planner made it. */
    private val pace: PaceSource? = null,
    /**
     * Whether the tutor could answer now (it only answers with the cloud model, the person's key and agreement). Asked each time
     * a talk is about to be proposed: proposing, at the moment a person is about to leave, a talk that opens on a page of
     * settings would be the opposite of a way back. A failure reads as "not ready".
     */
    private val tutorReady: suspend () -> Boolean = { true },
) : ViewModel() {
    private val mutable = MutableStateFlow(FluxState())
    val state: StateFlow<FluxState> = mutable.asStateFlow()

    private val speech = FluxDictation(viewModelScope, workDispatcher, dictation)

    private var started = false
    private var boardJob: Job? = null
    private var loadJob: Job? = null

    /** The run after this one, asked for while the last two cards are on screen so that « Encore cinq » is instant. */
    private var preload: Deferred<FeedRun?>? = null
    private var runExhausted = false
    private var payableInRun = 0
    private var goalShownDay: Long? = null

    /**
     * The second chance of a miss that could not be placed three cards later in its own run: it opens the next run (« Encore
     * cinq ») at the fourth place or later, and is dropped when the person stops.
     */
    private var carried: FeedItem? = null

    /** Serialises the readings of the quests of the day. */
    private val questsLock = Mutex()

    init {
        viewModelScope.launch { speech.state.collect { ui -> mutable.update { it.copy(dictation = ui) } } }
    }

    // ---- Start and recovery -------------------------------------------------------------------------------------------

    /** Loads the first run and starts following the board. Calling it again does nothing. */
    fun start() {
        if (started) return
        started = true
        observeBoard()
        readLastDocument()
        load()
    }

    /** After « Flux est indisponible »: tries again. */
    fun retry() {
        if (mutable.value.screen != FluxScreenKind.UNAVAILABLE) return
        if (boardJob?.isActive != true) observeBoard()
        readLastDocument()
        load()
    }

    /** « Réactiver Flux »: prefs.enabled = true, then a run. */
    fun enable() {
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true) }
        viewModelScope.launch {
            if (call { feed.updatePrefs { it.copy(enabled = true) } } == null) {
                mutable.update { it.copy(busy = false, notice = FluxNotice.SETTINGS_FAILED) }
            } else {
                load()
            }
        }
    }

    /**
     * « Désactiver Flux »: prefs.enabled = false and the disabled face. [onDone] runs on the main thread once it is written (the
     * screen then opens the library); on failure a notice is raised and [onDone] is not called.
     */
    fun disable(onDone: () -> Unit = {}) {
        viewModelScope.launch {
            if (call { feed.updatePrefs { it.copy(enabled = false) } } == null) {
                mutable.update { it.copy(notice = FluxNotice.SETTINGS_FAILED) }
                return@launch
            }
            speech.cancel()
            preload?.cancel()
            preload = null
            carried = null
            mutable.update { it.copy(screen = FluxScreenKind.DISABLED, prefs = it.prefs.copy(enabled = false)) }
            onDone()
        }
    }

    /**
     * « Créer des défis sur ce que j'ai lu » made new ideas: asks for a new run at once and shows its first card. The face that
     * was on screen (the end state, usually) is replaced.
     */
    fun fed() {
        if (!started || mutable.value.screen == FluxScreenKind.LOADING) return
        load()
    }

    /** Reads the preferences again (the person may have changed them in the settings): call it when the screen comes back. */
    fun refresh() {
        if (!started) return
        viewModelScope.launch {
            val prefs = call { feed.prefs() } ?: return@launch
            val before = mutable.value.screen
            mutable.update { it.copy(prefs = prefs) }
            if (!prefs.enabled && before != FluxScreenKind.DISABLED) {
                mutable.update { it.copy(screen = FluxScreenKind.DISABLED) }
            } else if (prefs.enabled && before == FluxScreenKind.DISABLED) {
                load()
            }
        }
    }

    fun dismissNotice() = mutable.update { it.copy(notice = null) }

    // ---- The card ------------------------------------------------------------------------------------------------------

    /** The answer field changed to [text]. A jump of more than a few characters at once that is not dictation marks a paste. */
    fun type(text: String) {
        val s = mutable.value
        val card = s.current ?: return
        if (card.phase != CardPhase.ASKING || card.submitting || text == card.text) return
        // The rule of InsertWatch: one change that brings in more than PASTE_CHARS characters.
        val pasted = card.pasted || AntiCopy.insertedChars(card.text, text) > Thresholds.PASTE_CHARS
        updateCard(s.index, card.item.key) {
            it.copy(
                text = text,
                dictated = false,
                // An emptied field starts over: a paste that was rejected can be rephrased from nothing.
                pasted = pasted && text.isNotBlank(),
                rejected = false,
                rejectedMessage = null,
            )
        }
    }

    /** « Indice »: first letter and length of the expected answer, half the points. Once per card. */
    fun useHint() {
        val s = mutable.value
        val card = s.current ?: return
        if (card.phase != CardPhase.ASKING || card.hintShown) return
        updateCard(s.index, card.item.key) { it.copy(hintShown = true) }
    }

    /**
     * « Sûr » or « Pas sûr ». Ignored under the minimum of words. A long answer, or self-evaluation mode (never for a blank, which the rules judge), goes to GRADING first;
     * otherwise the attempt is submitted.
     */
    fun answer(confidence: Confidence) {
        val s = mutable.value
        val card = s.current ?: return
        if (!s.canAnswer) return
        if (card.item.longAnswer || (s.prefs.judgeMode == JudgeMode.SELF && card.item.kind != io.github.benidrissa.lectio.model.ItemKind.CLOZE)) {
            speech.cancel()
            reveal(s.index, card, confidence, s.runId)
        } else {
            submit(s.index, card, attemptOf(card, confidence))
        }
    }

    /**
     * The gate of the service runs BEFORE the answer and the source are shown: a refusal after the reveal would let the person
     * retype what they have just read and be paid. A reason keeps the card asking, with nothing shown. When the log cannot be
     * read the card goes on to grading: [applyOutcome] closes the card without points if the service still refuses.
     */
    private fun reveal(index: Int, card: FluxCard, confidence: Confidence, runId: Long) {
        if (card.submitting) return
        updateCard(index, card.item.key) { it.copy(submitting = true) }
        val attempt = attemptOf(card, confidence)
        viewModelScope.launch {
            val reason = call { AttemptGate.check(card.item, attempt, AttemptGate.recentHashes(feed.events(), card.item.fact.id)) }
            val still = mutable.value
            if (still.runId != runId || still.cards.getOrNull(index)?.item?.key != card.item.key) return@launch
            updateCard(index, card.item.key) {
                if (reason == null) {
                    it.copy(phase = CardPhase.GRADING, submitting = false, confidence = confidence, rejected = false, rejectedMessage = null)
                } else {
                    it.copy(submitting = false, rejected = true, rejectedMessage = reason)
                }
            }
        }
    }

    /** « Juste », « Presque » or « Raté » in GRADING: only now is the attempt submitted, with the self-grade. */
    fun grade(verdict: Verdict) {
        if (verdict != Verdict.RIGHT && verdict != Verdict.PARTIAL && verdict != Verdict.WRONG) return
        val s = mutable.value
        val card = s.current ?: return
        if (card.phase != CardPhase.GRADING || card.submitting) return
        submit(s.index, card, attemptOf(card, card.confidence, selfGrade = verdict))
    }

    /** « Je ne sais pas »: a declined attempt, no points, the answer is shown. */
    fun decline() {
        val s = mutable.value
        val card = s.current ?: return
        if (card.phase != CardPhase.ASKING || card.submitting) return
        submit(s.index, card, attemptOf(card, confidence = null, declined = true))
    }

    /** « Passer »: tells the service and moves on to the next card at once. */
    fun skip() {
        val s = mutable.value
        val card = s.current ?: return
        if (card.phase != CardPhase.ASKING || card.submitting) return
        speech.cancel()
        val index = s.index
        updateCard(index, card.item.key) { it.copy(phase = CardPhase.SKIPPED) }
        viewModelScope.launch {
            call { feed.skip(card.item) }
            // A card passed is a signal the log does not hold: the rest of the run is adapted before the next card shows.
            applyPace(index, s.runId)
            // Not if the person already moved on, or the run was replaced, while the service answered.
            val now = mutable.value
            if (now.screen == FluxScreenKind.CARDS && now.index == index && now.cards.getOrNull(index)?.item?.key == card.item.key) advance()
        }
    }

    /** « Suivant »: the next card, or the recap after the last. */
    fun next() {
        val s = mutable.value
        val card = s.current ?: return
        if (card.phase != CardPhase.ANSWERED && card.phase != CardPhase.SKIPPED) return
        advance()
    }

    /** « Ma réponse était juste ». */
    fun contest() {
        val s = mutable.value
        val card = s.current ?: return
        val eventId = card.outcome?.event?.id ?: return
        if (!card.canContest) return
        val index = s.index
        val key = card.item.key
        updateCard(index, key) { it.copy(contested = true) }
        dropSecondChance(index, card.item.fact.id)
        viewModelScope.launch {
            if (call { feed.contest(eventId) } == null) {
                updateCard(index, key) { it.copy(contested = false) }
                mutable.update { it.copy(notice = FluxNotice.MARK_FAILED) }
            } else {
                // The recap counts the correcting row the contest wrote, read from the log.
                val extra = call { feed.events().filter { Contest.originalId(it) == eventId }.sumOf { it.points } } ?: 0
                updateCard(index, key) { it.copy(correctionPoints = extra) }
                // A contested answer counts as right for the quests: it may complete one.
                readQuests(index, key)
            }
        }
    }

    /** The person opened the tutor from the card [key]: the recap does not propose that talk again. */
    fun tutorOpened(key: String) {
        mutable.update { s -> s.copy(cards = s.cards.map { if (it.item.key == key && it.tutorOffer) it.copy(tutorOpened = true) else it }) }
    }

    /** « Cette carte est inutile ». */
    fun flagUseless() {
        val s = mutable.value
        val card = s.current ?: return
        if (card.phase != CardPhase.ANSWERED || card.flaggedUseless) return
        val index = s.index
        val key = card.item.key
        updateCard(index, key) { it.copy(flaggedUseless = true) }
        dropSecondChance(index, card.item.fact.id)
        viewModelScope.launch {
            if (call { feed.flagUseless(card.item) } == null) {
                updateCard(index, key) { it.copy(flaggedUseless = false) }
                mutable.update { it.copy(notice = FluxNotice.MARK_FAILED) }
            }
        }
    }

    // ---- Dictation -----------------------------------------------------------------------------------------------------

    /**
     * The mic button. The screen asks for the RECORD_AUDIO permission first. What is heard is written into the answer field and
     * stays editable; nothing is submitted until « Sûr » or « Pas sûr ».
     */
    fun startDictation() {
        val s = mutable.value
        val card = s.current ?: return
        if (card.phase != CardPhase.ASKING || card.submitting || !s.dictationAvailable) return
        val index = s.index
        val key = card.item.key
        speech.start(card.item.fact.language) { heard -> writeDictated(index, key, heard) }
    }

    fun stopDictation() = speech.stop()

    /** Closes the note of a failed dictation. */
    fun dismissDictationNote() {
        if (mutable.value.dictation is DictationUi.Failed) speech.cancel()
    }

    // ---- The end of a run ----------------------------------------------------------------------------------------------

    /** « Encore cinq »: the next run, from the one asked for in advance when there is one. */
    fun anotherRun() {
        val s = mutable.value
        if ((s.screen != FluxScreenKind.RECAP && s.screen != FluxScreenKind.END) || s.busy) return
        mutable.update { it.copy(busy = true) }
        val known = s.cards.mapTo(HashSet()) { it.item.fact.id }
        val waiting = preload
        preload = null
        viewModelScope.launch {
            // The run planned in advance did not know the last cards were still unanswered: it may hold their facts again.
            val ahead =
                try {
                    waiting?.await()
                } catch (e: CancellationException) {
                    // Only the asked-for run was cancelled (a reload): ask again. If this very job was cancelled, stop.
                    currentCoroutineContext().ensureActive()
                    null
                }
            var run = ahead?.copy(items = ahead.items.filter { it.fact.id !in known })
            if (run == null || run.items.isEmpty()) run = call { feed.nextRun(clock()) }
            if (run == null) {
                mutable.update { it.copy(busy = false, notice = FluxNotice.NEXT_RUN_FAILED) }
            } else {
                showRun(run)
            }
        }
    }

    /** « Terminer »: the end state, with the supply and the next appointment. */
    fun finish() {
        if (mutable.value.screen != FluxScreenKind.RECAP) return
        showEnd(run = null)
    }

    /** One of the four choices of « Quand voulez-vous revoir ? ». */
    fun setAppointment(choice: AppointmentChoice) {
        val at = FluxFormat.appointmentAt(choice, clock(), zone())
        viewModelScope.launch {
            if (call { feed.updatePrefs { it.copy(appointmentAt = at) } } == null) {
                mutable.update { it.copy(notice = FluxNotice.SETTINGS_FAILED) }
            } else {
                // The count of ideas belonged to the moment the run proposed: it is not stated for the one that was chosen.
                mutable.update { it.copy(appointmentAt = at, appointmentCount = 0, appointmentChoice = choice, prefs = it.prefs.copy(appointmentAt = at)) }
            }
        }
    }

    /** Closes the « Objectif du jour atteint » moment. */
    fun dismissGoalReached() = mutable.update { it.copy(showGoalReached = false, restGained = false) }

    // ---- Loading -------------------------------------------------------------------------------------------------------

    private fun load() {
        loadJob?.cancel()
        preload?.cancel()
        preload = null
        carried = null
        mutable.update { it.copy(screen = FluxScreenKind.LOADING, busy = false, notice = null) }
        loadJob =
            viewModelScope.launch {
                val prefs = call { feed.prefs() }
                if (prefs == null) {
                    unavailable()
                    return@launch
                }
                mutable.update { it.copy(prefs = prefs) }
                if (!prefs.enabled) {
                    mutable.update { it.copy(screen = FluxScreenKind.DISABLED) }
                    return@launch
                }
                val run = call { feed.nextRun(clock()) }
                if (run == null) unavailable() else showRun(run)
            }
    }

    private fun unavailable() = mutable.update { it.copy(screen = FluxScreenKind.UNAVAILABLE, busy = false) }

    private fun showRun(run: FeedRun) {
        runExhausted = run.exhausted
        payableInRun = run.payableCount
        speech.cancel()
        if (run.items.isEmpty()) {
            showEnd(run)
            return
        }
        val now = clock()
        val waiting = carried
        carried = null
        val items = if (waiting == null) run.items else withSecondChance(run.items.filter { it.fact.id != waiting.fact.id }, waiting)
        val cards = items.mapIndexed { i, item -> FluxCard(item = item, shownAt = if (i == 0) now else 0) }
        mutable.update {
            it.copy(
                screen = FluxScreenKind.CARDS,
                runId = run.id,
                cards = cards,
                index = 0,
                recap = null,
                busy = false,
                neverAny = false,
                neutralDay = isNeutral(it.board),
                reprise = run.reprise,
                appointmentAt = run.nextAppointmentAt,
                appointmentCount = run.nextAppointmentCount,
                paceNote = null,
            )
        }
        prefetchIfNeeded()
        viewModelScope.launch { applyPace(index = 0, runId = run.id, atRunStart = true) }
        viewModelScope.launch { readQuests() }
    }

    /** The missed item opens the run at the fourth place (the last place of a run shorter than that), never before three cards. */
    private fun withSecondChance(items: List<FeedItem>, again: FeedItem): List<FeedItem> =
        items.toMutableList().also { it.add(minOf(SECOND_CHANCE_GAP - 1, it.size), again) }

    /** The end face. [run] is the empty run that led here, or null when the person chose « Terminer ». */
    private fun showEnd(run: FeedRun?) {
        speech.cancel()
        carried = null
        mutable.update {
            it.copy(
                screen = FluxScreenKind.END,
                busy = false,
                supply = null,
                neverAny = run != null && neverAny(null, run, it.board),
                neutralDay = isNeutral(it.board),
                reprise = if (run != null) run.reprise else it.reprise,
                appointmentAt = if (run != null) run.nextAppointmentAt else it.appointmentAt,
                appointmentCount = if (run != null) run.nextAppointmentCount else it.appointmentCount,
            )
        }
        readLastDocument()
        viewModelScope.launch { readQuests() }
        val source = supply ?: return
        viewModelScope.launch {
            val counts = call { source.supply(clock()) } ?: return@launch
            mutable.update { it.copy(supply = counts, neverAny = run != null && neverAny(counts, run, it.board), neutralDay = isNeutral(it.board)) }
        }
    }

    private fun neverAny(counts: FeedSupply?, run: FeedRun, board: Scoreboard?): Boolean =
        if (counts != null) {
            counts.total == 0
        } else {
            run.nextAppointmentAt == null && run.nextAppointmentCount == 0 && (board?.totalPoints ?: 0L) == 0L
        }

    /** A streak to keep, fewer than 3 payable ideas in the run and no valid attempt yet today. Not known, so false, until the board has arrived. */
    private fun isNeutral(board: Scoreboard?): Boolean =
        board != null && board.streakDays > 0 && payableInRun < Thresholds.NEUTRAL_SUPPLY_UNDER && board.validAttemptsToday == 0

    private fun observeBoard() {
        boardJob?.cancel()
        boardJob =
            viewModelScope.launch(workDispatcher) {
                try {
                    feed.board.collect { board ->
                        // The neutral-day line depends on the board: it is worked out again when the board arrives.
                        mutable.update {
                            val settled = it.screen == FluxScreenKind.END || it.screen == FluxScreenKind.CARDS
                            it.copy(board = board, neutralDay = if (settled) isNeutral(board) else it.neutralDay)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // The header keeps the last board it had; the outcomes of the answers refresh it.
                }
            }
    }

    private fun readLastDocument() {
        viewModelScope.launch {
            val id = call { documents.observeAll().first().firstOrNull { it.lastOpenedAt != null }?.id }
            mutable.update { it.copy(lastDocumentId = id) }
        }
    }

    /** Asks for the next run while the last two cards are on screen. */
    private fun prefetchIfNeeded() {
        val s = mutable.value
        if (preload != null || s.screen != FluxScreenKind.CARDS || s.index < s.cards.size - 2) return
        preload = viewModelScope.async { call { feed.nextRun(clock()) } }
    }

    // ---- Submitting ----------------------------------------------------------------------------------------------------

    private fun attemptOf(card: FluxCard, confidence: Confidence?, declined: Boolean = false, selfGrade: Verdict? = null): FeedAttempt =
        FeedAttempt(
            text = card.text.trim(),
            mode = if (card.dictated) AnswerMode.DICTATED else AnswerMode.TYPED,
            confidence = confidence,
            declined = declined,
            hintUsed = card.hintShown,
            // A dictation is not a paste: the engine's InsertWatch is combined with the mode.
            pasted = card.pasted && !card.dictated,
            sourceVisible = false,
            elapsedMs = (clock() - card.shownAt).coerceAtLeast(0),
            selfGrade = selfGrade,
        )

    private fun submit(index: Int, card: FluxCard, attempt: FeedAttempt) {
        if (card.submitting) return
        speech.cancel()
        val before = mutable.value
        updateCard(index, card.item.key) { it.copy(submitting = true) }
        viewModelScope.launch {
            val outcome = call { feed.submit(card.item, attempt, before.runId, clock()) }
            if (outcome == null) {
                updateCard(index, card.item.key) { it.copy(submitting = false) }
                mutable.update { it.copy(notice = FluxNotice.SUBMIT_FAILED) }
            } else {
                applyOutcome(index, card, attempt, outcome, before.runId, before.board)
                // A refused answer wrote nothing that a quest counts, and says nothing of how the run goes.
                if (outcome.judgement.verdict != Verdict.REJECTED) {
                    applyPace(index, before.runId)
                    readQuests(index, card.item.key)
                }
            }
        }
    }

    /**
     * Adapts the cards of the run after the one at [index] to how the session goes: the source reads the log and says whether a
     * card comes next (« Pour reprendre pied ») and how many cards stay. Only cards not shown yet are moved or left out; those
     * left out are not lost, they are still due and come back with « Encore cinq » or another day, and the second chance of a
     * miss among them opens the next run. Nothing is changed when the person moved on, or the run changed, while the log was
     * read, and a source that fails leaves the run as it is.
     */
    private suspend fun applyPace(index: Int, runId: Long, atRunStart: Boolean = false) {
        val source = pace ?: return
        val before = mutable.value
        if (before.screen != FluxScreenKind.CARDS || before.runId != runId || before.index != index) return
        val rest = before.cards.drop(index + 1)
        // With no card to come there is nothing to move; after an answer the source is still asked, for the talk with the tutor.
        if (rest.any { !it.untouched } || (rest.isEmpty() && atRunStart)) return
        val skips = before.cards.take(index + 1).takeLastWhile { it.phase == CardPhase.SKIPPED }.size
        val advice = call { source.advice(clock(), rest.map { it.item }, skips, atRunStart) } ?: return
        val talk = advice.talk
        val answered = before.cards.getOrNull(index)
        if (talk != null && answered != null && answered.item.fact.id == talk && call { tutorReady() } == true) {
            // Only under an answer that was missed, whatever the source says: a talk is never proposed about an idea just found.
            updateCard(index, answered.item.key) { card ->
                val verdict = card.outcome?.judgement?.verdict
                val missed = verdict == Verdict.WRONG || verdict == Verdict.DECLINED
                if (card.phase == CardPhase.ANSWERED && missed && !card.contested) card.copy(tutorOffer = true) else card
            }
        }
        if (advice.changesNothing) return
        val now = mutable.value
        // The advice is applied to the cards to come as they are now: one of them may have left while the log was read (a second
        // chance dropped by a contest), and a card named by the advice that is no longer there is simply not moved.
        if (now.screen != FluxScreenKind.CARDS || now.runId != runId || now.index != index) return
        var tail = now.cards.drop(index + 1)
        if (tail.any { !it.untouched }) return
        val nextAt = advice.nextKey?.let { key -> tail.indexOfFirst { it.item.key == key } } ?: -1
        if (nextAt >= 0) tail = listOf(tail[nextAt].copy(breather = true)) + tail.filterIndexed { i, _ -> i != nextAt }
        val keep = advice.keep
        val left = if (keep != null && keep < tail.size) tail.drop(keep) else emptyList()
        if (left.isNotEmpty()) {
            tail = tail.take(keep ?: tail.size)
            // There is more to ask than this run now shows, and a second chance that was waiting must not be lost.
            runExhausted = false
            if (carried == null) carried = left.firstOrNull { it.item.freshness == Freshness.RELEARN }?.item
        }
        val note = if (left.isEmpty()) now.paceNote else PaceNote.of(advice.signals, atRunStart)
        mutable.update { it.copy(cards = it.cards.take(index + 1) + tail, paceNote = note) }
        prefetchIfNeeded()
    }

    /**
     * Reads the quests of the day again. The quests this reading finds newly done are told on the card at [index], when it is
     * still the card [key]: « Quête accomplie ». Without a card (a new run, the end state) the board is only refreshed. A reading
     * that fails changes nothing: the quests are a side of the screen, never a reason to stop it.
     */
    private suspend fun readQuests(index: Int? = null, key: String? = null) {
        val source = quests ?: return
        // A day that has no quest has nothing an answer could move: only a new run or the end state looks again whether the
        // day now has enough to set some (that look reads the whole library).
        if (index != null && mutable.value.quests?.quests?.isEmpty() == true) return
        // One reading at a time, in the order they were asked: a reading started at the start of a run must not land after the
        // one of the first answer, or that answer would be compared with nothing and the board would step back.
        questsLock.withLock {
            val board = call { source.board(clock()) } ?: return
            val before = mutable.value.quests
            val done =
                if (before == null || before.day != board.day) {
                    emptyList()
                } else {
                    board.quests.filter { quest -> quest.complete && before.quests.none { it.kind == quest.kind && it.complete } }.map { it.kind }
                }
            mutable.update { it.copy(quests = board) }
            if (index != null && key != null && done.isNotEmpty()) updateCard(index, key) { it.copy(questsDone = (it.questsDone + done).distinct()) }
        }
    }

    private fun applyOutcome(index: Int, card: FluxCard, attempt: FeedAttempt, outcome: FeedOutcome, runId: Long, boardBefore: Scoreboard?) {
        val current = mutable.value
        // The run was replaced while the service judged: nothing to show for it.
        if (current.runId != runId || current.cards.getOrNull(index)?.item?.key != card.item.key) return
        if (outcome.judgement.verdict == Verdict.REJECTED) {
            val revealed = current.cards[index].phase == CardPhase.GRADING
            updateCard(index, card.item.key) {
                // The answer was already shown: typing again would be paid for what was read, so the card is closed without points.
                if (revealed) {
                    it.copy(phase = CardPhase.SKIPPED, submitting = false)
                } else {
                    it.copy(phase = CardPhase.ASKING, submitting = false, confidence = null, rejected = true, rejectedMessage = outcome.rejectedReason)
                }
            }
            mutable.update { it.copy(board = outcome.board) }
            return
        }
        val today = FluxFormat.appDay(clock(), zone())
        val goalReached = outcome.board.goalReached && boardBefore?.goalReached != true && goalShownDay != today
        if (goalReached) goalShownDay = today
        // A rest earned by this answer is told with the goal moment (the rest used is not: the state keeps no earlier board).
        val restGained = goalReached && boardBefore != null && outcome.board.rests > boardBefore.rests
        mutable.update { s ->
            val cards = s.cards.toMutableList()
            cards[index] =
                cards[index].copy(
                    phase = CardPhase.ANSWERED,
                    submitting = false,
                    outcome = outcome,
                    givenText = attempt.text,
                    rejected = false,
                    rejectedMessage = null,
                )
            val again = outcome.requeue
            if (again != null && cards.drop(index + 1).none { it.item.fact.id == again.fact.id && it.phase == CardPhase.ASKING }) {
                // At least three other cards between the miss and its second chance: at the end when the run is long enough, else
                // in the next run. Asked right after its answer was shown, the same question would be paid for what was just read.
                if (cards.size - index - 1 >= SECOND_CHANCE_GAP - 1) cards.add(FluxCard(item = again)) else carried = again
            }
            s.copy(
                cards = cards,
                board = outcome.board,
                showGoalReached = s.showGoalReached || goalReached,
                restGained = s.restGained || restGained,
            )
        }
        prefetchIfNeeded()
    }

    private fun writeDictated(index: Int, key: String, heard: String) {
        val s = mutable.value
        val card = s.cards.getOrNull(index) ?: return
        if (s.screen != FluxScreenKind.CARDS || s.index != index || card.item.key != key || card.phase != CardPhase.ASKING) return
        val joined = if (card.text.isBlank()) heard else card.text.trimEnd() + " " + heard
        updateCard(index, key) { it.copy(text = joined, dictated = true, rejected = false, rejectedMessage = null) }
    }

    private fun advance() {
        speech.cancel()
        val s = mutable.value
        val nextIndex = s.index + 1
        if (nextIndex >= s.cards.size) {
            mutable.update { it.copy(screen = FluxScreenKind.RECAP, recap = recapOf(it)) }
            return
        }
        mutable.update { st ->
            st.copy(index = nextIndex, cards = st.cards.mapIndexed { i, c -> if (i == nextIndex) c.copy(shownAt = clock()) else c })
        }
        prefetchIfNeeded()
    }

    private fun recapOf(s: FluxState): FluxRecap {
        val outcomes = s.cards.mapNotNull { card -> card.outcome?.let { card to it } }
        // A fact asked twice in the run shows one change, from where it started to where it ended.
        val changes = LinkedHashMap<FactId, FluxLevelChange>()
        for ((card, outcome) in outcomes) {
            val fact = card.item.fact
            val from = changes[fact.id]?.from ?: outcome.levelFrom
            changes[fact.id] = FluxLevelChange(fact.sentence, fact.documentTitle, from, outcome.levelTo)
        }
        val now = clock()
        return FluxRecap(
            points = outcomes.sumOf { (card, outcome) -> outcome.event.points + card.correctionPoints },
            answered = outcomes.size,
            levelChanges = changes.values.filter { it.from != it.to },
            surprise = outcomes.lastOrNull { it.second.surprise != null }?.second?.surprise,
            late = FluxFormat.isLate(now, zone(), s.prefs),
            canContinue = !runExhausted,
            choices = FluxFormat.choices(now, zone()),
        )
    }

    /** A fact flagged useless or contested loses its pending second chance: the untouched cards after [index], and the carried one. */
    private fun dropSecondChance(index: Int, factId: FactId) {
        if (carried?.fact?.id == factId) carried = null
        mutable.update { s ->
            val kept = s.cards.filterIndexed { i, c -> i <= index || c.item.fact.id != factId || c.phase != CardPhase.ASKING || c.text.isNotEmpty() }
            if (kept.size == s.cards.size) s else s.copy(cards = kept)
        }
    }

    // ---- Helpers -------------------------------------------------------------------------------------------------------

    /** Changes the card at [index] when it is still the one with [key]. */
    private fun updateCard(index: Int, key: String, transform: (FluxCard) -> FluxCard) {
        mutable.update { s ->
            val card = s.cards.getOrNull(index)
            if (card == null || card.item.key != key) {
                s
            } else {
                s.copy(cards = s.cards.toMutableList().also { it[index] = transform(card) })
            }
        }
    }

    /** Runs a service call off the main thread; null when it threw, an Error included. Cancellation is rethrown. */
    private suspend fun <T> call(block: suspend () -> T): T? =
        try {
            withContext(workDispatcher) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // An Error of the engine (a missing class, a stack overflow...) ends in the unavailable state like any failure.
            null
        }
}
