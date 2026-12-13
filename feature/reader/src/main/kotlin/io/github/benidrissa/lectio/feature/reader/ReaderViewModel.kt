package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.text.TextRange
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.benidrissa.lectio.model.AiManager
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.AudioAvailability
import io.github.benidrissa.lectio.model.AudioController
import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.AudioRequest
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.CloudModel
import io.github.benidrissa.lectio.model.Coach
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.KeySentenceStore
import io.github.benidrissa.lectio.model.MemoryKeySentenceStore
import io.github.benidrissa.lectio.model.PronunciationRepository
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.QuestionService
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.SessionRepository
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.SkimLevel
import io.github.benidrissa.lectio.model.Technique
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.model.Translator
import io.github.benidrissa.lectio.model.UnavailableTranslator
import io.github.benidrissa.lectio.model.VoiceReadiness
import io.github.benidrissa.lectio.model.VoiceRepository
import io.github.benidrissa.lectio.model.isKnownLanguage
import io.github.benidrissa.lectio.model.isProse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/** How long the voice that a plan starts by itself waits to know the display chosen for the document (a file read once). */
private const val STORED_DISPLAY_WAIT_MILLIS = 1_000L

/**
 * Everything the reader does besides drawing: loading, the position, the blocks seen, the skim mode, the voice, search, the display
 * settings and the session clock. The screen only shows [state] and calls the methods below.
 *
 * Writes that must survive leaving the screen (position, blocks seen, seconds, settings) run in a scope that the view model's own
 * clearing does not cancel.
 */
internal class ReaderViewModel(
    private val documentId: String,
    private val sessionId: Long?,
    private val startBlock: Int?,
    private val documents: DocumentRepository,
    private val coach: Coach,
    private val sessions: SessionRepository,
    private val questions: QuestionService,
    private val audio: AudioController,
    private val voices: VoiceRepository,
    private val pronunciation: PronunciationRepository,
    private val settingsRepository: SettingsRepository,
    private val translator: Translator = UnavailableTranslator,
    ai: AiManager? = null,
    keyStore: KeySentenceStore = MemoryKeySentenceStore(),
    scopeOverride: CoroutineScope? = null,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
    private val tickMillis: Long = 1000,
    private val positionDelayMillis: Long = 1500,
    private val seenDelayMillis: Long = 1500,
    private val coverageDelayMillis: Long = 250,
    private val searchDelayMillis: Long = 250,
    private val zoomHintDelayMillis: Long = 4000,
) : ViewModel() {
    private val scope: CoroutineScope = scopeOverride ?: viewModelScope
    private val finalScope: CoroutineScope = scopeOverride ?: CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow(ReaderState())
    val state: StateFlow<ReaderState> = _state.asStateFlow()

    private val _skimElapsed = MutableStateFlow(0)

    /** Seconds spent in skim mode with the screen in front, for the time budget. */
    val skimElapsed: StateFlow<Int> = _skimElapsed.asStateFlow()

    private var tracker: CoverageTracker? = null

    /** Every block seen so far in this document, whatever the session covers: it is what the library's coverage counts. */
    private val seenAll = HashSet<Int>()
    private val pendingSeen = LinkedHashSet<Int>()
    private var pendingPosition: Int? = null

    @Volatile
    private var lastSavedPosition: Int? = null
    private var viewportFirst = 0
    private var viewportLast = 0
    private var inFront = false
    private var audioPlaying = false
    private var markHintShown = false
    private var skimWarningShown = false
    private var lastAudioError: AudioError? = null

    /** The direction of the last request this view model started for the voice: null when it read the original. */
    private var startedDirection: TranslationDirection? = null

    /** What the skim puts forward, as the voice of the last request this view model started reads it; null when it follows no choice. */
    private var skimPicks: SkimPicks? = null

    /** The sentence the voice said last, and where it stopped because the translation could not go on: the place to take up from. */
    private var lastSpoken: Spoken? = null
    private var stoppedAt: Spoken? = null
    private var sessionMinutes = 0
    private var tokenCounter = 0L
    private val activeTime = ActiveTimeTracker()
    private val settingsWrites = AtomicInteger(0)
    private val settingsMutex = Mutex()

    /** Display, session, first use and long press of the translation. */
    private val translation =
        TranslationController(
            documentId = documentId,
            translator = translator,
            ai = ai,
            settings = settingsRepository,
            scope = scope,
            state = { _state.value },
            update = { change -> _state.update(change) },
            viewport = { viewportFirst..viewportLast },
        )

    /** The sentences an AI chooses for the skim mode, asked for by the person or as the reading advances (see [KeySentenceController]). */
    private val keySentences =
        KeySentenceController(
            documentId = documentId,
            llm = ai,
            store = keyStore,
            settings = settingsRepository,
            scope = scope,
            lasting = finalScope,
            state = { _state.value },
            update = { change -> _state.update(change) },
            viewport = { viewportFirst..viewportLast },
            compute = compute,
        )

    private var ticker: Job? = null
    private var positionJob: Job? = null
    private var seenJob: Job? = null
    private var coverageJob: Job? = null
    private var searchJob: Job? = null
    private var skimJob: Job? = null

    init {
        scope.launch { load() }
    }

    private inline fun <T> safe(block: () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    private fun nextToken(): Long = ++tokenCounter

    private suspend fun load() {
        val info = safe { documents.get(documentId) }
        val content: DocumentContent? =
            if (info == null) {
                null
            } else {
                try {
                    documents.content(documentId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                } catch (e: OutOfMemoryError) {
                    null
                }
            }
        if (info == null || content == null || content.blocks.isEmpty()) {
            _state.update { it.copy(phase = ReaderPhase.UNAVAILABLE) }
            return
        }
        val session = sessionId?.let { id -> safe { sessions.get(id) } }
        val appSettings = safe { settingsRepository.current() } ?: AppSettings()
        val seen = safe { documents.seenBlocks(documentId) } ?: emptySet()
        val lastIndex = content.blocks.lastIndex
        // A session on a part of a long document: sanitise the bounds once, then every rule below uses the same range.
        val plan = session?.plan?.let { if (it.hasPart) it.withPartWithin(lastIndex) else it } ?: ReadingPlan()
        val part = if (plan.hasPart) (plan.firstBlock ?: 0)..(plan.lastBlock ?: lastIndex) else null
        seenAll.addAll(seen)
        val coverageTracker = withContext(compute) { CoverageTracker(content, seen, part?.first ?: 0, part?.last ?: lastIndex) }
        tracker = coverageTracker
        sessionMinutes = session?.minutes ?: 0
        val wantsSkim = plan.reading == ReadingMode.SKIM || plan.reading == ReadingMode.SKIM_THEN_TARGETED
        val skeleton = if (wantsSkim) withContext(compute) { safe { coach.skeleton(content) } } else null
        val skim = wantsSkim && skeleton != null
        val budget =
            if (skeleton != null && sessionMinutes > 0) {
                withContext(compute) { safe { coach.timeBudget(content, skeleton, sessionMinutes, plan) } }
            } else {
                null
            }
        val evidence = safe { coach.evidence(Technique.SKIM) }
        val listeningEvidence = safe { coach.evidence(Technique.LISTENING) }
        val initial =
            when {
                startBlock != null -> startBlock
                part != null -> if (info.lastBlock in part) info.lastBlock else part.first
                else -> info.lastBlock
            }.coerceIn(0, lastIndex)
        viewportFirst = initial
        viewportLast = initial
        skimWarningShown = skim
        // What an AI already chose in this document is drawn from the first frame: it is read before the text is shown.
        keySentences.restore(content)
        _state.update {
            it.copy(
                phase = ReaderPhase.READY,
                document = info,
                content = content,
                plan = plan,
                skeleton = skeleton,
                initialBlock = initial,
                settings = appSettings,
                skim = skim,
                coverage = coverageTracker.snapshot(),
                budget = budget,
                skimEvidence = evidence,
                listeningEvidence = listeningEvidence,
                skimWarning = skim,
                keysOffered = keySentences.offered,
            )
        }
        // What the voice is doing is known before anything is proposed: a voice already reading this document is left alone.
        applyAudio(audio.state.value)
        startObservers()
        translation.start()
        keySentences.follow()
        scheduleZoomHint()
        if (plan.listen && !_state.value.audioActive) {
            awaitStoredDisplay()
            offerVoice()
        }
    }

    /**
     * The display chosen for this document, read before the voice is offered by itself: it decides which text the voice reads, and
     * the voice must not start on the original only to start again on the translation a moment later.
     */
    private suspend fun awaitStoredDisplay() {
        val stored = safe { withTimeoutOrNull(STORED_DISPLAY_WAIT_MILLIS) { translator.document(documentId).first() } } ?: return
        _state.update { it.copy(translation = it.translation.copy(doc = stored)) }
    }

    private fun startObservers() {
        scope.launch {
            settingsRepository.settings.catch { }.collect { settings ->
                if (settingsWrites.get() == 0) _state.update { it.copy(settings = settings) }
            }
        }
        scope.launch { questions.observe(documentId).catch { emit(emptyList()) }.collect { applyQuestions(it) } }
        scope.launch { audio.state.collect { applyAudio(it) } }
        // The first value is the default display, before the stored one has been read: it says nothing about what the person chose.
        scope.launch { _state.map { it.voiceDirection }.distinctUntilChanged().drop(1).collect { followDisplay(it) } }
        // The first value is what was restored with the document: the voice, if it is on, was started with it or before this screen.
        scope.launch { _state.map { it.keys.drawn to it.keys.choosing }.distinctUntilChanged().drop(1).collect { followPicks(it.first, it.second) } }
    }

    /** Absolute path of a picture of the document, named by a block. */
    fun imagePath(relative: String): String = documents.imagePath(documentId, relative)

    // ---- position, blocks seen, session clock -------------------------------------------------------------------------------

    // ---- zoom: the hint and the picture viewer ------------------------------------------------------------------------------

    private var zoomHintHandled = false

    /**
     * The hint about pinching shows once, a few seconds after the text opens. While another line or a sheet, the player, the original
     * pages or the picture viewer is on screen, it waits (it would be unseen) and looks again after the same delay. It is stored as seen
     * only once it has stayed up for its time ([clearNotice]) or after a pinch: a hint that another line replaced comes back next time.
     */
    private fun scheduleZoomHint() {
        if (AppSettings.HINT_READER_ZOOM in _state.value.settings.hintsSeen) {
            zoomHintHandled = true
            return
        }
        scope.launch {
            delay(zoomHintDelayMillis)
            while (!zoomHintHandled && _state.value.hintIsHidden()) delay(zoomHintDelayMillis)
            if (zoomHintHandled) return@launch
            zoomHintHandled = true
            showNotice(ReaderNotice.ZOOM_HINT)
        }
    }

    private fun ReaderState.hintIsHidden(): Boolean = notice != null || sheet != null || showOriginal || showPlayer || viewer != null

    /** The person's screen reader makes two-finger gestures its own: the hint about pinching would tell what they may not be able to do. */
    fun onTouchExploration(enabled: Boolean) {
        if (enabled) zoomHintHandled = true
    }

    /** The first pinch teaches what the hint would: the hint is not shown afterwards, and goes away if it is on screen. */
    fun onPinched() {
        zoomHintHandled = true
        if (AppSettings.HINT_READER_ZOOM !in _state.value.settings.hintsSeen) markZoomHintSeen()
        _state.update { if (it.notice == ReaderNotice.ZOOM_HINT) it.copy(notice = null) else it }
    }

    private fun markZoomHintSeen() {
        _state.update { it.copy(settings = it.settings.copy(hintsSeen = it.settings.hintsSeen + AppSettings.HINT_READER_ZOOM)) }
        finalScope.launch { safe { settingsRepository.update { it.copy(hintsSeen = it.hintsSeen + AppSettings.HINT_READER_ZOOM) } } }
    }

    /** The button over a picture: it opens in the viewer, over the text. */
    fun openViewer(block: Int) {
        _state.update { it.copy(viewer = block) }
    }

    fun closeViewer() {
        _state.update { if (it.viewer == null) it else it.copy(viewer = null) }
    }

    /** The range of blocks on screen, reported by the list whenever it changes. */
    fun onViewport(first: Int, last: Int) {
        viewportFirst = first
        viewportLast = last
        translation.follow()
        keySentences.follow()
        if (first == lastSavedPosition) return
        pendingPosition = first
        positionJob?.cancel()
        positionJob =
            scope.launch {
                delay(positionDelayMillis)
                flushPosition()
            }
    }

    private suspend fun flushPosition() {
        val block = pendingPosition ?: return
        pendingPosition = null
        if (block == lastSavedPosition) return
        lastSavedPosition = block
        // leave() cancels the job that runs this: the write must still finish, or the position would be marked saved and lost.
        withContext(NonCancellable) { safe { documents.setPosition(documentId, block) } }
    }

    /** A block has stayed on screen long enough to count as seen. */
    fun onBlockDwell(block: Int) {
        val coverageTracker = tracker ?: return
        if (seenAll.add(block)) {
            pendingSeen.add(block)
            scheduleSeenFlush()
        }
        if (coverageTracker.mark(listOf(block))) scheduleCoverage()
        if (!markHintShown && _state.value.marks.containsKey(block)) {
            markHintShown = true
            showNotice(ReaderNotice.MARK_HINT)
        }
    }

    private fun scheduleCoverage() {
        if (coverageJob?.isActive == true) return
        coverageJob =
            scope.launch {
                delay(coverageDelayMillis)
                val coverageTracker = tracker ?: return@launch
                _state.update { it.copy(coverage = coverageTracker.snapshot()) }
            }
    }

    private fun scheduleSeenFlush() {
        if (seenJob?.isActive == true) return
        seenJob =
            scope.launch {
                delay(seenDelayMillis)
                if (pendingSeen.isEmpty()) return@launch
                val batch = pendingSeen.toList()
                pendingSeen.clear()
                withContext(NonCancellable) { safe { documents.markSeen(documentId, batch) } }
            }
    }

    /** The screen is in front (started) or not. The session clock runs only while it is, or while the voice reads this document. */
    fun setInFront(front: Boolean) {
        inFront = front
        if (front) {
            startTicker()
            translation.resumeScreen()
        } else {
            flushSeconds()
        }
    }

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker =
            scope.launch {
                while (isActive) {
                    delay(tickMillis)
                    onSecond()
                }
            }
    }

    private suspend fun onSecond() {
        if (!inFront && !audioPlaying) return
        val snapshot = _state.value
        if (snapshot.skim && snapshot.budget != null) _skimElapsed.update { it + 1 }
        val batch = activeTime.tick()
        if (batch > 0) writeSeconds(batch)
    }

    private suspend fun writeSeconds(seconds: Int) {
        val id = sessionId ?: return
        safe { sessions.addActiveSeconds(id, seconds) }
    }

    private fun flushSeconds() {
        val seconds = activeTime.drain()
        if (seconds > 0) finalScope.launch { writeSeconds(seconds) }
    }

    /** The screen is left: saves the position, the blocks seen and the seconds not yet counted. */
    fun leave() {
        translation.leaveScreen()
        positionJob?.cancel()
        seenJob?.cancel()
        val position = if (_state.value.phase == ReaderPhase.READY) viewportFirst else null
        val seen = pendingSeen.toList()
        pendingSeen.clear()
        pendingPosition = null
        val seconds = activeTime.drain()
        finalScope.launch {
            if (position != null && position != lastSavedPosition) {
                lastSavedPosition = position
                safe { documents.setPosition(documentId, position) }
            }
            if (seen.isNotEmpty()) safe { documents.markSeen(documentId, seen) }
            if (seconds > 0) writeSeconds(seconds)
        }
    }

    /** « J'ai terminé » at the end of the whole document: marks it finished, then calls [onDone]. */
    fun finishDocument(onDone: () -> Unit) {
        scope.launch {
            safe { documents.setFinished(documentId, true) }
            onDone()
        }
    }

    /**
     * « J'ai terminé » for a session on a part of the document: the session goes on, but the document is not finished, so nothing is
     * marked. The position is saved first.
     */
    fun finishPart(onDone: () -> Unit) {
        leave()
        onDone()
    }

    /** « J'ai terminé » from the menu: the document when the session covers all of it, else only the part. */
    fun finish(onDone: () -> Unit) {
        if (_state.value.plan.hasPart) finishPart(onDone) else finishDocument(onDone)
    }

    /** « Continuer la lecture » at the end of the part: the reading goes on, outside the session's coverage. */
    fun continueBeyondPart() {
        val end = _state.value.part?.last ?: return
        val token = nextToken()
        _state.update {
            it.copy(
                partContinued = true,
                scrollRequest = if (end < (it.content?.blocks?.lastIndex ?: 0)) ScrollRequest(end + 1, token, exact = true) else it.scrollRequest,
                followVoice = false,
            )
        }
    }

    // ---- skim mode ----------------------------------------------------------------------------------------------------------

    fun toggleSkim() {
        // Two quick touches while the skeleton is still being worked out must not cancel each other.
        if (skimJob?.isActive == true) return
        skimJob = scope.launch { setSkim(!_state.value.skim) }
    }

    private suspend fun setSkim(on: Boolean) {
        val current = _state.value
        val content = current.content ?: return
        var skeleton = current.skeleton
        if (on && skeleton == null) {
            skeleton = withContext(compute) { safe { coach.skeleton(content) } }
            if (skeleton == null) return
        }
        var budget = current.budget
        if (on && budget == null && skeleton != null && sessionMinutes > 0) {
            budget = withContext(compute) { safe { coach.timeBudget(content, skeleton, sessionMinutes, current.plan) } }
        }
        val warn = on && !skimWarningShown
        if (on) skimWarningShown = true
        _state.update { it.copy(skim = on, skeleton = skeleton, budget = budget, skimWarning = if (on) it.skimWarning || warn else false) }
        if (_state.value.audioActive) startAudio(_state.value.spoken?.block ?: viewportFirst)
        keySentences.follow()
    }

    /** A touch on a skim paragraph: opens it, or dims it again. */
    fun toggleReveal(block: Int) {
        _state.update { it.copy(revealed = if (block in it.revealed) it.revealed - block else it.revealed + block) }
    }

    fun setSkimWarning(visible: Boolean) {
        _state.update { it.copy(skimWarning = visible) }
    }

    fun toggleTimer() {
        _state.update { it.copy(timerHidden = !it.timerHidden) }
    }

    // ---- the sentences an AI chooses for the skim mode -----------------------------------------------------------------------

    /** « Repères IA »: the sheet of the automatic mode and of what would be sent for the page on screen. Nothing is sent by opening it. */
    fun openKeySentences() = keySentences.openSheet()

    /** The automatic mode: in skim mode, the reader asks by itself for the screen and a little ahead. The choice is kept for every document. */
    fun setKeyAuto(on: Boolean) = keySentences.setAuto(on)

    /** « Continuer » after a pause on spending, « Reprendre » after a failure. */
    fun resumeKeySentences() = keySentences.resume()

    /** Forgets the choices kept for this document, not what they cost. */
    fun clearKeySentences() = keySentences.clear()

    /** « Demander à l'IA »: one request, for the paragraphs on screen that were not sent yet. */
    fun askKeySentences() = keySentences.ask()

    fun setKeyModel(model: CloudModel) = keySentences.setModel(model)

    /** Shows the sentences the AI chose, or the first sentences again, to compare them on the same page. */
    fun showKeySentences(shown: Boolean) = keySentences.setShown(shown)

    // ---- marks of the pre-questions ----------------------------------------------------------------------------------------

    private fun applyQuestions(list: List<Question>) {
        val content = _state.value.content ?: return
        val marks =
            list.asSequence()
                .filter { !it.flagged }
                .mapNotNull { question ->
                    val block = content.blocks.getOrNull(question.passage.block) ?: return@mapNotNull null
                    val start = question.passage.start.coerceIn(0, block.text.length)
                    val end = question.passage.end.coerceIn(start, block.text.length)
                    if (end <= start) null else AnswerMark(question.id, block.index, TextRange(start, end), question.text)
                }
                .groupBy { it.block }
        _state.update { it.copy(marks = marks) }
        if (!markHintShown && marks.keys.any { it in viewportFirst..viewportLast && it in seenAll }) {
            markHintShown = true
            showNotice(ReaderNotice.MARK_HINT)
        }
    }

    fun showMarks(marks: List<AnswerMark>) {
        _state.update { it.copy(sheet = ReaderSheet.Questions(marks)) }
    }

    private fun showNotice(notice: ReaderNotice) {
        val token = nextToken()
        _state.update { it.copy(notice = notice, noticeToken = token) }
    }

    fun clearNotice(token: Long) {
        val state = _state.value
        if (state.noticeToken == token && state.notice == ReaderNotice.ZOOM_HINT) markZoomHintSeen()
        _state.update { if (it.noticeToken == token) it.copy(notice = null) else it }
    }

    // ---- the voice ----------------------------------------------------------------------------------------------------------

    /** The "Audio" button: the player when the voice is on, else the voice if one is ready, else the explanation. */
    fun onAudioClicked() {
        scope.launch {
            if (_state.value.audioActive) {
                _state.update { it.copy(showPlayer = true) }
            } else {
                offerVoice()
            }
        }
    }

    private suspend fun offerVoice() {
        val language = voiceLanguage(_state.value) ?: return
        val readiness = readinessFor(language)
        if (readiness.availability == AudioAvailability.READY) {
            // After a stop for the translation, the voice takes up at the sentence it had reached, unless the person moved since.
            val again = stoppedAt
            if (again != null) startAudio(again.block, again.sentence) else startAudio(viewportFirst)
        } else {
            _state.update { it.copy(sheet = ReaderSheet.NoVoice(readiness)) }
        }
    }

    /** The language the voice is asked for: the one of the translation when it is displayed, else the document's own. */
    private fun voiceLanguage(state: ReaderState): String? = state.voiceDirection?.target ?: state.document?.language

    /**
     * The voice follows the language of the text on screen while it is on. It is compared with what the player does, not with the
     * previous value: a reader reopened while the voice already reads the translation sees the stored display arrive a moment after
     * the default, and must not restart a voice that is already right.
     */
    private suspend fun followDisplay(wanted: TranslationDirection?) {
        val audioState = audio.state.value
        if (!audioState.isActive || audioState.documentId != documentId) return
        val differs = audioState.translated != (wanted != null) || (startedDirection != null && startedDirection != wanted)
        if (!differs) return
        val paused = audioState.status == AudioStatus.PAUSED
        val spoken = _state.value.spoken
        startAudio(spoken?.block ?: viewportFirst, spoken?.sentence ?: 0)
        // A voice the person had paused changes language and stays silent.
        if (paused) safe { audio.pause() }
    }

    /**
     * The voice of the skim follows what the screen puts forward while it is on: the sentences an AI chose arrive as the reading
     * advances, or change when the person compares them with the first sentences. What is prepared but not said yet is made
     * again; the sentence being spoken is left alone. A voice that was started without any choice to follow starts again.
     */
    private suspend fun followPicks(drawn: Map<Int, List<Int>>, choosing: Boolean) {
        val audioState = audio.state.value
        if (!audioState.isActive || audioState.documentId != documentId || !audioState.skim || !_state.value.skim) return
        val holder = skimPicks
        if (holder != null && !audioState.preparable) {
            if (holder.drawn == drawn) return
            holder.drawn = drawn
            safe { audio.refreshAhead() }
        } else if (choosing) {
            val paused = audioState.status == AudioStatus.PAUSED
            val spoken = _state.value.spoken
            startAudio(spoken?.block ?: viewportFirst, spoken?.sentence ?: 0)
            if (paused) safe { audio.pause() }
        }
    }

    private suspend fun readinessFor(language: String): VoiceReadiness =
        try {
            voices.readiness(language)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            VoiceReadiness(AudioAvailability.NEEDS_DOWNLOAD, if (isKnownLanguage(language)) language else "")
        }

    /**
     * The language the voice is asked for: the document's own as it is stored or, when the import could not tell it, the language
     * of the only chosen voice. Asked each time the audio starts, so that nothing is kept that the voices could contradict later.
     */
    private suspend fun spokenLanguage(stored: String): String =
        if (isKnownLanguage(stored)) stored else readinessFor(stored).language.ifEmpty { stored }

    /**
     * The person says which language the document is written in, when the import could not tell: it is kept with the document,
     * and the voice is offered again at once. A language the import did recognise is never overwritten here. When the write fails
     * nothing changes on the screen: the person can choose again.
     */
    fun setUnknownDocumentLanguage(language: String) {
        val stored = _state.value.document?.language ?: return
        if (isKnownLanguage(stored) || !isKnownLanguage(language)) return
        scope.launch {
            withContext(NonCancellable) { safe { documents.setLanguage(documentId, language) } } ?: return@launch
            _state.update { it.copy(document = it.document?.copy(language = language), sheet = null) }
            offerVoice()
        }
    }

    /** Builds what the voice says from [fromBlock] and starts it. Also used to restart it when the skim mode changes. */
    private suspend fun startAudio(fromBlock: Int, fromSentence: Int = 0) {
        val snapshot = _state.value
        val document = snapshot.document ?: return
        val content = snapshot.content ?: return
        val part = snapshot.part
        // With the translation displayed the voice reads it, in the language of the translation.
        val direction = snapshot.voiceDirection
        val language = direction?.target ?: spokenLanguage(document.language)
        // The voice reads the part chosen for the session: from its start at the earliest, and no further than its end.
        val start = if (part != null && fromBlock < part.first) part.first else fromBlock
        val dictionary = safe { pronunciation.all() } ?: emptyList()
        val skim = snapshot.skim
        val spoken = withContext(compute) { safe { coach.speech(content, language, skim, dictionary, start) } } ?: emptyList()
        val items = if (part != null && start <= part.last) spoken.filter { it.block <= part.last } else spoken
        if (items.isEmpty()) {
            showNotice(ReaderNotice.NOTHING_TO_READ)
            return
        }
        // Where to take up in the first block. In skim mode a paragraph is one item, whichever of its sentences is said: a
        // sentence further on in it is that item, not the next paragraph.
        val startIndex =
            if (fromSentence > 0) {
                val there = items.indexOfFirst { it.block == start && maxOf(it.sentence, 0) >= fromSentence }
                if (there >= 0) there else items.indexOfLast { it.block == start }.coerceAtLeast(0)
            } else {
                0
            }
        // In skim mode the voice says what the screen puts forward: where an AI chooses the sentence of a paragraph, that one and
        // not the first. The choices come as the reading advances, so they are read when each paragraph is prepared.
        val skeleton = snapshot.skeleton
        val picks = if (skim && skeleton != null && snapshot.keys.choosing) SkimPicks(skeleton).also { it.drawn = snapshot.keys.drawn } else null
        val source =
            when {
                direction != null ->
                    TranslatedSpeech(documentId, direction, content, items, dictionary, translator, coach, settingsRepository, compute, picks = picks)
                picks != null -> SkimSpeech(content, language, dictionary, coach, picks, compute)
                else -> null
            }
        // A request that fails like the one before it is told about again; the place of an earlier stop has served, and what
        // an earlier request said last is not where this one will have got to.
        lastAudioError = null
        stoppedAt = null
        lastSpoken = null
        val started =
            try {
                audio.start(
                    AudioRequest(
                        documentId = documentId,
                        title = document.title,
                        language = language,
                        items = items,
                        startIndex = startIndex,
                        skim = skim,
                        source = source,
                    ),
                )
                startedDirection = direction
                skimPicks = picks
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
        if (!started) {
            showNotice(ReaderNotice.AUDIO_FAILED)
            return
        }
        val token = nextToken()
        _state.update { it.copy(followVoice = true, followToken = token) }
    }

    private fun applyAudio(audioState: AudioState) {
        val mine = audioState.isActive && audioState.documentId == documentId
        audioPlaying = mine && audioState.status == AudioStatus.PLAYING
        val spoken = if (mine) audioState.block?.let { Spoken(it, audioState.sentence ?: -1) } else null
        if (spoken != null) lastSpoken = spoken
        _state.update { current ->
            current.copy(
                audioActive = mine,
                spoken = spoken,
                followVoice = if (mine && !current.audioActive) true else current.followVoice,
            )
        }
        val error = audioState.error
        if (error == null) {
            lastAudioError = null
        } else if (audioState.documentId == documentId && error != lastAudioError) {
            lastAudioError = error
            if (error == AudioError.NO_VOICE) {
                // The player only knows that no voice was found: ask again, to say which language is missing a voice.
                val language = voiceLanguage(_state.value)
                scope.launch {
                    val readiness = readinessFor(language ?: "")
                    // Asking the voices can take a moment: a sheet the person opened meanwhile is not replaced.
                    val sheet = _state.value.sheet
                    val free = sheet == null || sheet is ReaderSheet.NoVoice
                    if (readiness.availability == AudioAvailability.READY || !free) {
                        showNotice(ReaderNotice.AUDIO_FAILED)
                    } else {
                        _state.update { it.copy(sheet = ReaderSheet.NoVoice(readiness)) }
                    }
                }
            } else if (error == AudioError.TRANSLATION_STOPPED) {
                stoppedAt = lastSpoken
                showNotice(ReaderNotice.VOICE_WAITS_TRANSLATION)
            } else {
                showNotice(ReaderNotice.AUDIO_FAILED)
            }
        }
    }

    /** A touch on a sentence while the voice is on: the voice jumps there, and the list follows it again. */
    fun onSentenceTap(block: Int, sentence: Int) {
        // In skim mode a paragraph of which one sentence is put forward is one thing the voice says, whichever sentence it is.
        val state = _state.value
        val oneItem = state.skim && state.skeleton?.level(block) == SkimLevel.FIRST_SENTENCE && state.content?.blocks?.getOrNull(block)?.isProse == true
        if (safe { audio.seekToBlock(block, if (oneItem) 0 else sentence.coerceAtLeast(0)) } == null) showNotice(ReaderNotice.AUDIO_FAILED)
        followVoiceAgain()
    }

    /** "Suivre la voix". */
    fun followVoiceAgain() {
        val token = nextToken()
        _state.update { it.copy(followVoice = true, followToken = token) }
    }

    /** The person scrolled by hand: the list stops following the voice. */
    fun onUserScrolled() {
        // The person has gone elsewhere: a voice that had stopped starts from what they look at, not from where it stopped.
        stoppedAt = null
        if (_state.value.followVoice) _state.update { it.copy(followVoice = false) }
    }

    fun showPlayer(visible: Boolean) {
        _state.update { it.copy(showPlayer = visible) }
        // Covered, the text stops being read ahead; uncovered, the session is told what is on screen again.
        translation.follow()
    }

    // ---- bars, sheets, jumps ------------------------------------------------------------------------------------------------

    fun setBarsVisible(visible: Boolean) {
        if (_state.value.barsVisible != visible) _state.update { it.copy(barsVisible = visible) }
    }

    fun toggleBars() {
        _state.update { it.copy(barsVisible = !it.barsVisible) }
    }

    fun openDisplaySheet() {
        _state.update { it.copy(sheet = ReaderSheet.Display) }
    }

    fun openToc() {
        _state.update { it.copy(sheet = ReaderSheet.Toc) }
    }

    fun openSkimInfo() {
        _state.update { it.copy(sheet = ReaderSheet.SkimInfo) }
    }

    /** Where the list opens: the block at the top when the screen was last left, or the starting block the first time. */
    fun currentPosition(): Int = viewportFirst

    /** The first and the last block on screen now: the passage the tutor is opened on. */
    fun viewport(): IntRange = viewportFirst..viewportLast

    fun closeSheet() {
        _state.update { it.copy(sheet = null) }
        translation.onSheetClosed()
    }

    fun showOriginal(visible: Boolean) {
        _state.update { it.copy(showOriginal = visible, sheet = null) }
        translation.onSheetClosed()
        if (!visible) translation.follow()
    }

    /** Table of contents: puts [block] at the top of the screen. */
    fun jumpTo(block: Int) {
        stoppedAt = null
        val token = nextToken()
        _state.update { it.copy(scrollRequest = ScrollRequest(block, token, exact = true), sheet = null, followVoice = false) }
        // The table is closed: its titles are no longer asked for.
        translation.showTitles(emptyList())
    }

    /** The table of contents says which titles it shows ([headings], their heading blocks): with a translation displayed, they are translated. */
    fun showTocTitles(headings: List<Int>) = translation.showTitles(headings)

    fun consumeScrollRequest(token: Long) {
        _state.update { if (it.scrollRequest?.token == token) it.copy(scrollRequest = null) else it }
    }

    // ---- search -------------------------------------------------------------------------------------------------------------

    fun openSearch() {
        _state.update { it.copy(search = it.search ?: SearchState(), sheet = null, barsVisible = true) }
        translation.follow()
    }

    fun closeSearch() {
        searchJob?.cancel()
        _state.update { it.copy(search = null) }
        translation.follow()
    }

    fun setQuery(query: String) {
        searchJob?.cancel()
        if (query.trim().length < DocumentSearch.MIN_QUERY_LENGTH) {
            _state.update { it.copy(search = SearchState(query = query)) }
            return
        }
        _state.update { it.copy(search = SearchState(query = query, searching = true)) }
        searchJob =
            scope.launch {
                delay(searchDelayMillis)
                runSearch(query)
            }
    }

    private suspend fun runSearch(query: String) {
        val content = _state.value.content ?: return
        val result =
            withContext(compute) {
                val job = currentCoroutineContext()[Job]
                DocumentSearch.find(content, query) { job?.isActive == false }
            }
        val first =
            result.matches.indexOfFirst { it.block >= viewportFirst }.let { found ->
                if (found >= 0) found else if (result.matches.isEmpty()) -1 else 0
            }
        val token = nextToken()
        val target = result.matches.getOrNull(first)
        _state.update {
            it.copy(
                search = SearchState(query, result.matches, first, result.truncated, searching = false, focusToken = token),
                scrollRequest = if (target != null) ScrollRequest(target.block, token, exact = false) else it.scrollRequest,
                followVoice = if (target != null) false else it.followVoice,
            )
        }
    }

    /** Next ([step] = 1) or previous (-1) match, going round at the ends. */
    fun moveMatch(step: Int) {
        val search = _state.value.search ?: return
        if (search.matches.isEmpty()) return
        val next = Math.floorMod(search.current + step, search.matches.size)
        val token = nextToken()
        val target = search.matches[next]
        _state.update {
            it.copy(
                search = search.copy(current = next, focusToken = token),
                scrollRequest = ScrollRequest(target.block, token, exact = false),
                followVoice = false,
            )
        }
    }

    // ---- translation --------------------------------------------------------------------------------------------------------

    fun openTranslationSheet() = translation.openSheet()

    fun setTranslationDisplay(display: TranslationDisplay) = translation.setDisplay(display)

    fun setDocumentLanguage(language: String?) {
        translation.setLanguage(language)
        // The import could not tell this document's language: what the person says for the translation is kept with the document
        // too, so that the voice finds its language without asking again. A language the import recognised is never overwritten.
        val stored = _state.value.document?.language ?: return
        if (language == null || isKnownLanguage(stored) || !isKnownLanguage(language)) return
        scope.launch {
            withContext(NonCancellable) { safe { documents.setLanguage(documentId, language) } } ?: return@launch
            _state.update { it.copy(document = it.document?.copy(language = language)) }
        }
    }

    /** The strip under the top bar: the original, or the translation last shown. */
    fun toggleTranslationStrip() = translation.toggleStrip()

    fun saveCloudForTranslation(key: String, consent: Boolean, then: AfterSetup) = translation.saveCloud(key, consent, then)

    fun usePhoneForTranslation(then: AfterSetup) = translation.usePhone(then)

    /** « Configurer » and « Corriger la clé » on the problem card. */
    fun openTranslationSetup() = translation.openSetup()

    /** A touch on a button of the problem card that showed [shown]; it does nothing if the session's problem is another one by now. */
    fun onTranslationProblemAction(action: ProblemAction, shown: TranslationProblem) = translation.onProblemAction(action, shown)

    fun confirmTranslationCloud(then: AfterSetup) = translation.confirmCloud(then)

    /** « Réessayer » on a passage that failed: the only way a failed passage is asked for again. */
    fun retranslate(block: Int) = translation.retranslate(block)

    /** « Continuer » on the peek when the word waits for the spending step to be accepted. */
    fun continuePeek() = translation.continuePeek()

    /** A long press on text: the sentence, its translation and the word, in a small sheet. */
    fun onLongPress(block: Int, offset: Int, translated: Boolean) = translation.openPeek(PeekTarget(block, offset, translated))

    fun translateFromHere() = translation.translateFromHere()

    override fun onCleared() {
        translation.leaveScreen()
    }

    // ---- display settings ---------------------------------------------------------------------------------------------------

    /** Changes the reader's settings at once on screen. With [persist] false the change is only shown (a slider being dragged). */
    fun updateReader(persist: Boolean = true, transform: (ReaderSettings) -> ReaderSettings) {
        _state.update { it.copy(settings = it.settings.copy(reader = transform(it.settings.reader))) }
        if (persist) persistSettings()
    }

    fun updateTheme(theme: ThemeMode) {
        _state.update { it.copy(settings = it.settings.copy(theme = theme)) }
        persistSettings()
    }

    /** Writes the reader settings and the theme as they are now. Writes go one after the other and each takes the latest values. */
    fun persistSettings() {
        settingsWrites.incrementAndGet()
        finalScope.launch {
            try {
                settingsMutex.withLock {
                    val latest = _state.value.settings
                    safe { settingsRepository.update { it.copy(reader = latest.reader, theme = latest.theme) } }
                }
            } finally {
                settingsWrites.decrementAndGet()
            }
        }
    }
}

/** The same plan with its part clamped to the blocks that exist; a part that makes no sense becomes the whole document. */
internal fun ReadingPlan.withPartWithin(lastBlockIndex: Int): ReadingPlan {
    val first = (firstBlock ?: return this).coerceIn(0, lastBlockIndex)
    val last = (lastBlock ?: return this).coerceIn(0, lastBlockIndex)
    return if (first <= last) copy(firstBlock = first, lastBlock = last) else copy(firstBlock = null, lastBlock = null)
}
