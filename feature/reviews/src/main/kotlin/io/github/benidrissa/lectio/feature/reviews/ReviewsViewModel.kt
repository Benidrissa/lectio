package io.github.benidrissa.lectio.feature.reviews

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.benidrissa.lectio.model.AudioAvailability
import io.github.benidrissa.lectio.model.AudioController
import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.AudioRequest
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.Dictation
import io.github.benidrissa.lectio.model.DictationEvent
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.QuestionService
import io.github.benidrissa.lectio.model.ReviewCard
import io.github.benidrissa.lectio.model.ReviewGrade
import io.github.benidrissa.lectio.model.ReviewRepository
import io.github.benidrissa.lectio.model.SpeechItem
import io.github.benidrissa.lectio.model.SpeechKind
import io.github.benidrissa.lectio.model.VoiceReadiness
import io.github.benidrissa.lectio.model.VoiceRepository
import io.github.benidrissa.lectio.model.isKnownLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId

/** What the screen can ask of the review. Implemented by [ReviewsViewModel]; tests and previews can stand in for it. */
internal interface ReviewsActions {
    fun start()

    fun setVoiceMode(on: Boolean)

    fun reveal()

    fun setAnswer(text: String)

    fun grade(grade: ReviewGrade)

    fun requestRemove()

    fun cancelRemove()

    fun confirmRemove()

    /** Leaves the session: what was graded is saved already. Shows the summary when something was reviewed. */
    fun finish()

    fun closeSummary()

    /** The dictation button: the person dictates the answer into the text field. */
    fun dictate()

    fun stopDictation()

    /** In voice mode, stops waiting for the question to be read and opens the microphone at once. */
    fun answerNow()

    /** Stops the voice that reads the answer. */
    fun stopVoice()
}

/** What the voice said, as seen from the audio state. */
private enum class Spoken { DONE, NO_VOICE, FAILED, INTERRUPTED }

/** The "Révisions du jour" tab: the deck, a review session, and the audio recall. */
internal class ReviewsViewModel(
    private val reviews: ReviewRepository,
    private val documents: DocumentRepository,
    private val questions: QuestionService,
    private val audio: AudioController,
    private val voices: VoiceRepository,
    private val dictation: Dictation,
    /** The title given to the voice requests of this screen, « Révision »: it is how we recognise our own request. */
    private val audioTitle: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) : ViewModel(), ReviewsActions {
    private val _state = MutableStateFlow(ReviewsUiState(dictationAvailable = dictation.available))
    val state: StateFlow<ReviewsUiState> = _state.asStateFlow()

    private var cards: List<ReviewCard> = emptyList()
    private var micGranted = false
    private var voiceJob: Job? = null
    private var micAnswer: CompletableDeferred<Boolean>? = null
    private var ownsAudio = false
    private var ownedDocumentId: String? = null

    /** True when the screen was left while the voice was working on the question: coming back says it again. */
    private var leftWhileVoicing = false

    init {
        viewModelScope.launch {
            reviews.observeAll().catch { emit(emptyList()) }.collectLatest { list ->
                cards = list
                refreshDeck()
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------------- deck

    /** Reads the deck again: the clock moves, so a card may have fallen due since the last change of the deck. */
    fun refresh() {
        viewModelScope.launch { refreshDeck() }
    }

    private suspend fun refreshDeck() {
        val now = clock()
        val due = attempt { reviews.due(now) } ?: cards.filter { it.dueAt <= now }.sortedBy { it.dueAt }
        val next =
            if (due.isEmpty() && cards.isNotEmpty()) {
                val at = attempt { reviews.nextDueAt() } ?: cards.minOfOrNull { it.dueAt }
                at?.let { whenLabelForInstant(it, now, zone()) }
            } else {
                null
            }
        val byDocument =
            due.groupBy { it.documentId }.map { (id, group) -> DocumentDue(id, group.first().documentTitle, group.size) }
        _state.update {
            it.copy(
                loaded = true,
                cardsTotal = cards.size,
                dueCount = due.size,
                dueByDocument = byDocument,
                estimatedMinutes = estimatedMinutes(due.size),
                next = next,
            )
        }
    }

    // ------------------------------------------------------------------------------------------------------------ session

    override fun start() {
        if (_state.value.session != null) return
        viewModelScope.launch {
            if (_state.value.session != null) return@launch
            val queue = attempt { reviews.due(clock()) }.orEmpty()
            if (queue.isEmpty()) return@launch
            _state.update { it.copy(summary = null, problem = false, session = ReviewSession(queue = queue)) }
            beginCard()
        }
    }

    override fun reveal() {
        val session = _state.value.session ?: return
        if (session.revealed) return
        cancelVoice()
        updateSession { it.copy(revealed = true) }
        if (_state.value.voiceMode && session.voiceOk) {
            // The new request replaces the question that may still be playing: no stop() first, which would race with start().
            voiceJob = viewModelScope.launch { readAnswer(session.card) }
        } else {
            stopOwnAudio()
        }
    }

    override fun setAnswer(text: String) = updateSession { it.copy(answer = text) }

    override fun grade(grade: ReviewGrade) {
        val session = _state.value.session ?: return
        if (session.busy || !session.revealed) return
        updateSession { it.copy(busy = true) }
        cancelVoice()
        stopVoiceUnlessContinuing()
        viewModelScope.launch {
            val saved = attempt { reviews.review(session.card.id, grade, clock()) } != null
            if (!saved) {
                updateSession { it.copy(busy = false) }
                _state.update { it.copy(problem = true) }
                return@launch
            }
            _state.update { it.copy(problem = false) }
            moveOn {
                when (grade) {
                    ReviewGrade.FORGOT -> it.copy(forgot = it.forgot + 1)
                    ReviewGrade.GOOD -> it.copy(good = it.good + 1)
                    ReviewGrade.EASY -> it.copy(easy = it.easy + 1)
                }
            }
        }
    }

    override fun requestRemove() = updateSession { it.copy(confirmRemove = true) }

    override fun cancelRemove() = updateSession { it.copy(confirmRemove = false) }

    override fun confirmRemove() {
        val session = _state.value.session ?: return
        if (session.busy) return
        updateSession { it.copy(busy = true, confirmRemove = false) }
        cancelVoice()
        stopVoiceUnlessContinuing()
        viewModelScope.launch {
            val card = session.card
            attempt { reviews.remove(card.id) }
            // Flagging the question keeps the deck from making the card again the next time a document gets its cards.
            attempt { questions.flag(card.questionId) }
            _state.update { it.copy(problem = false) }
            moveOn { it.copy(removed = it.removed + 1) }
        }
    }

    override fun finish() {
        if (_state.value.session == null) return
        viewModelScope.launch { endSession() }
    }

    override fun closeSummary() = _state.update { it.copy(summary = null) }

    /** Goes on to the next card, or ends the session after the last one. [count] adds the card just handled to the tallies. */
    private suspend fun moveOn(count: (ReviewSession) -> ReviewSession) {
        val session = _state.value.session ?: return
        val counted = count(session)
        val next = counted.position + 1
        if (next >= counted.queue.size) {
            _state.update { it.copy(session = counted) }
            endSession()
            return
        }
        _state.update {
            it.copy(
                session =
                    counted.copy(
                        position = next,
                        revealed = false,
                        answer = "",
                        voice = VoiceStep.NONE,
                        voiceOk = false,
                        partial = "",
                        dictating = false,
                        dictation = null,
                        confirmRemove = false,
                        busy = false,
                    ),
            )
        }
        beginCard()
    }

    private suspend fun endSession() {
        cancelVoice()
        stopOwnAudio()
        val session = _state.value.session ?: return
        if (session.reviewed == 0) {
            _state.update { it.copy(session = null) }
            return
        }
        val now = clock()
        val remaining = attempt { reviews.dueCount(now) } ?: 0
        val next =
            if (remaining == 0) {
                attempt { reviews.nextDueAt() }?.let { whenLabelForInstant(it, now, zone()) }
            } else {
                null
            }
        _state.update {
            it.copy(
                session = null,
                summary = SessionSummary(session.reviewed, session.good + session.easy, session.removed, remaining, next),
            )
        }
    }

    // ------------------------------------------------------------------------------------------------------ voice recall

    override fun setVoiceMode(on: Boolean) {
        if (_state.value.voiceMode == on) return
        _state.update { it.copy(voiceMode = on, voiceNotice = null) }
        val session = _state.value.session
        if (!on) {
            cancelVoice()
            stopOwnAudio()
            updateSession { it.copy(voiceOk = false, dictation = null) }
            return
        }
        if (session != null && !session.revealed) {
            beginCard()
        } else {
            val documentId = session?.card?.documentId ?: _state.value.dueByDocument.firstOrNull()?.documentId
            viewModelScope.launch { checkVoice(languageOf(documentId)) }
        }
    }

    /** The screen came back (from the voice choice, for instance): looks again at what the phone offers. */
    fun voicesMayHaveChanged() {
        val state = _state.value
        if (leftWhileVoicing) {
            leftWhileVoicing = false
            val waiting = state.session
            if (state.voiceMode && waiting != null && !waiting.revealed) return beginCard()
        }
        if (!state.voiceMode || state.voiceNotice == null) return
        val session = state.session
        if (session != null && !session.revealed && session.voice == VoiceStep.NONE && !session.dictating) {
            beginCard()
        } else if (session == null) {
            viewModelScope.launch { checkVoice(languageOf(state.dueByDocument.firstOrNull()?.documentId)) }
        }
    }

    /** The screen's answer to the microphone permission: what it already holds, then what the person decided. */
    fun setMicGranted(granted: Boolean) {
        micGranted = granted
    }

    fun onMicPermission(granted: Boolean) {
        micGranted = granted
        _state.update { it.copy(micRequest = false) }
        micAnswer?.complete(granted)
    }

    override fun dictate() {
        val session = _state.value.session ?: return
        if (session.revealed || session.dictating) return
        cancelVoice()
        stopOwnAudio()
        val card = session.card
        voiceJob = viewModelScope.launch { listen(card, autoReveal = false) }
    }

    override fun stopDictation() {
        cancelVoice()
    }

    override fun answerNow() {
        val session = _state.value.session ?: return
        if (session.voice != VoiceStep.SPEAKING_QUESTION) return
        cancelVoice()
        stopOwnAudio()
        val card = session.card
        voiceJob = viewModelScope.launch { listen(card, autoReveal = true) }
    }

    override fun stopVoice() {
        cancelVoice()
        stopOwnAudio()
    }

    /** The screen is left (another tab, the reader, the end of the app): the voice and the microphone stop. */
    fun onScreenLeft() {
        val session = _state.value.session
        if (_state.value.voiceMode && session != null && !session.revealed && voiceJob?.isActive == true) leftWhileVoicing = true
        cancelVoice()
        stopOwnAudio()
    }

    override fun onCleared() {
        stopOwnAudio()
        super.onCleared()
    }

    /** Starts what voice mode does for the card on screen: say the question, listen, show the answer and say it. */
    private fun beginCard() {
        cancelVoice()
        val session = _state.value.session ?: return
        if (!_state.value.voiceMode || session.revealed) return
        val card = session.card
        voiceJob = viewModelScope.launch { runVoiceCard(card) }
    }

    /**
     * Leaving a card in voice mode: the next card's question replaces what is playing, and a stop() sent just before a start() could
     * be answered after it. So the voice is stopped here only when nothing new will be said.
     */
    private fun stopVoiceUnlessContinuing() {
        if (!_state.value.voiceMode) stopOwnAudio()
    }

    private suspend fun runVoiceCard(card: ReviewCard) {
        val language = checkVoice(languageOf(card.documentId))
        if (language == null) {
            updateSession { it.copy(voiceOk = false) }
            stopOwnAudio()
            return
        }
        updateSession { it.copy(voiceOk = true, voice = VoiceStep.SPEAKING_QUESTION, dictation = null) }
        when (speak(card.question, card.documentId, language)) {
            Spoken.DONE -> Unit
            Spoken.NO_VOICE -> return voiceFailed(VoiceNotice.NO_NATURAL_VOICE, language)
            Spoken.FAILED -> return voiceFailed(VoiceNotice.VOICE_FAILED)
            Spoken.INTERRUPTED -> return updateSession { it.copy(voice = VoiceStep.NONE) }
        }
        listen(card, autoReveal = true)
    }

    private fun voiceFailed(notice: VoiceNotice, language: String = "") {
        _state.update { it.copy(voiceNotice = notice, voiceNoticeLanguage = language) }
        updateSession { it.copy(voice = VoiceStep.NONE, voiceOk = false) }
    }

    /**
     * The language the voice reads in when a natural voice is ready for a document stored as [stored] (as the document says it, "und"
     * included); otherwise null, with the notice that offers to choose one. The voices decide, as in the reader: a known language is
     * itself, an unknown one is the only language that has a chosen voice.
     */
    private suspend fun checkVoice(stored: String): String? {
        val readiness = readinessOf(stored)
        val language = readiness.language
        val notice =
            when (readiness.availability) {
                AudioAvailability.READY -> null
                AudioAvailability.NEEDS_VALIDATION -> VoiceNotice.NEEDS_VALIDATION
                AudioAvailability.NEEDS_LANGUAGE -> VoiceNotice.LANGUAGE_UNKNOWN
                // With no voice at all, a voice is what is missing, whatever is known of the language.
                AudioAvailability.NEEDS_DOWNLOAD -> VoiceNotice.NO_NATURAL_VOICE
            }
        _state.update { it.copy(voiceNotice = notice, voiceNoticeLanguage = if (notice == VoiceNotice.NO_NATURAL_VOICE) language else "") }
        return language.takeIf { notice == null && it.isNotEmpty() }
    }

    /** What the voices say about [stored]. When they cannot answer, no voice is ready, for the language alone if it is known. */
    private suspend fun readinessOf(stored: String): VoiceReadiness =
        attempt { voices.readiness(stored) }
            ?: VoiceReadiness(AudioAvailability.NEEDS_DOWNLOAD, stored.trim().takeIf { isKnownLanguage(it) }.orEmpty())

    /**
     * Opens the microphone for [card]. With [autoReveal] (voice mode) the spoken answer is shown as text, then the right answer is
     * shown and read; without it (the dictation button) the words go into the text field and the person goes on by touch.
     */
    private suspend fun listen(card: ReviewCard, autoReveal: Boolean) {
        if (!dictation.available) return dictationFailed(DictationNotice.UNAVAILABLE)
        if (!micGranted) {
            val granted = askForMicrophone()
            if (!granted) return dictationFailed(DictationNotice.PERMISSION_DENIED)
        }
        updateSession {
            it.copy(voice = if (autoReveal) VoiceStep.LISTENING else VoiceStep.NONE, dictating = true, partial = "", dictation = null)
        }
        var heard: String? = null
        var failure: DictationNotice? = null
        try {
            dictation.listen(dictationLanguageOf(card.documentId)).collect { event ->
                when (event) {
                    is DictationEvent.Partial -> updateSession { it.copy(partial = event.text) }
                    is DictationEvent.Final -> heard = event.text.trim()
                    is DictationEvent.Failed ->
                        failure = if (event.offlineMissing) DictationNotice.OFFLINE_PACK_MISSING else DictationNotice.NOTHING_HEARD
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = DictationNotice.NOTHING_HEARD
        }
        val text = heard
        if (text.isNullOrBlank()) return dictationFailed(failure ?: DictationNotice.NOTHING_HEARD)
        if (!autoReveal) {
            updateSession {
                val joined = if (it.answer.isBlank()) text else it.answer.trimEnd() + " " + text
                it.copy(answer = joined, dictating = false, partial = "", voice = VoiceStep.NONE)
            }
            return
        }
        updateSession { it.copy(answer = text, dictating = false, partial = "", voice = VoiceStep.NONE, revealed = true) }
        readAnswer(card)
    }

    private fun dictationFailed(notice: DictationNotice) =
        updateSession { it.copy(dictation = notice, dictating = false, partial = "", voice = VoiceStep.NONE) }

    /** Asks the screen for the permission and waits for the person's answer. */
    private suspend fun askForMicrophone(): Boolean {
        val answer = CompletableDeferred<Boolean>()
        micAnswer = answer
        _state.update { it.copy(micRequest = true) }
        return try {
            answer.await()
        } finally {
            micAnswer = null
            _state.update { it.copy(micRequest = false) }
        }
    }

    private suspend fun readAnswer(card: ReviewCard) {
        updateSession { it.copy(voice = VoiceStep.SPEAKING_ANSWER) }
        val language = readinessOf(languageOf(card.documentId)).language
        when (speak(card.answer, card.documentId, language)) {
            Spoken.DONE, Spoken.INTERRUPTED -> updateSession { it.copy(voice = VoiceStep.NONE) }
            Spoken.NO_VOICE -> voiceFailed(VoiceNotice.NO_NATURAL_VOICE, language)
            Spoken.FAILED -> voiceFailed(VoiceNotice.VOICE_FAILED)
        }
    }

    /**
     * Says [text] through the audio player, as a one-item request, and waits until it ends. The wait ends early when the voice fails,
     * when someone else takes the player, or after [SPEECH_TIMEOUT_MS] in case the player never answers.
     */
    private suspend fun speak(text: String, documentId: String, language: String): Spoken {
        val request =
            AudioRequest(
                documentId = documentId,
                title = audioTitle,
                language = language,
                items = listOf(SpeechItem(block = -1, sentence = -1, text = text, kind = SpeechKind.NOTICE)),
            )
        val before = audio.state.value
        ownsAudio = true
        ownedDocumentId = documentId
        audio.start(request)
        var sawOurs = false
        var result = Spoken.FAILED
        withTimeoutOrNull(SPEECH_TIMEOUT_MS) {
            audio.state.first { s ->
                val ours = s.documentId == documentId && s.title == audioTitle
                // A state equal to the one before the request may be a leftover of an earlier request.
                val fresh = s != before || sawOurs
                if (ours && s.isActive && s != before) sawOurs = true
                when {
                    s.error == AudioError.NO_VOICE && fresh -> {
                        result = Spoken.NO_VOICE
                        true
                    }
                    (s.status == AudioStatus.ERROR || s.error != null) && fresh -> {
                        result = Spoken.FAILED
                        true
                    }
                    ours && s.status == AudioStatus.ENDED && fresh -> {
                        result = Spoken.DONE
                        true
                    }
                    sawOurs && (!ours || s.status == AudioStatus.IDLE) -> {
                        result = Spoken.INTERRUPTED
                        true
                    }
                    else -> false
                }
            }
        }
        return result
    }

    /** Stops the voice when it is ours: the player may have been taken over by another screen since. */
    private fun stopOwnAudio() {
        if (!ownsAudio) return
        ownsAudio = false
        val state = audio.state.value
        val foreign = state.documentId != null && (state.documentId != ownedDocumentId || state.title != audioTitle)
        if (!foreign) audio.stop()
    }

    /** Stops what is running for the card (voice, microphone, a pending permission) and puts the card back to its quiet state. */
    private fun cancelVoice() {
        voiceJob?.cancel()
        voiceJob = null
        micAnswer?.cancel()
        micAnswer = null
        _state.update { state ->
            state.copy(
                micRequest = false,
                session = state.session?.copy(voice = VoiceStep.NONE, dictating = false, partial = ""),
            )
        }
    }

    /**
     * The language the document is stored with, as it is ("und" or blank when unknown): the voices decide what it means. A card
     * that belongs to no document, or whose document cannot be loaded, has nothing to say its language with: it is taken as
     * French, as before.
     */
    private suspend fun languageOf(documentId: String?): String {
        if (documentId == null) return DEFAULT_LANGUAGE
        val document = attempt { documents.get(documentId) } ?: return DEFAULT_LANGUAGE
        return document.language
    }

    /** The speech recogniser needs some language, so an unknown one is taken as French here; the voice never does this. */
    private suspend fun dictationLanguageOf(documentId: String?): String =
        languageOf(documentId).takeIf { isKnownLanguage(it) } ?: DEFAULT_LANGUAGE

    private fun updateSession(transform: (ReviewSession) -> ReviewSession) {
        _state.update { state -> state.session?.let { state.copy(session = transform(it)) } ?: state }
    }

    /** Runs [block], giving null when it fails, except when the coroutine itself is cancelled. */
    private suspend fun <T> attempt(block: suspend () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    private companion object {
        const val DEFAULT_LANGUAGE = "fr"
        const val SPEECH_TIMEOUT_MS = 180_000L
    }
}
