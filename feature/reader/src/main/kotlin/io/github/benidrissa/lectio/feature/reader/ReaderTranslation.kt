package io.github.benidrissa.lectio.feature.reader

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AiManager
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.LookupRequest
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.model.TranslationSession
import io.github.benidrissa.lectio.model.Translator
import io.github.benidrissa.lectio.model.sentence
import io.github.benidrissa.lectio.model.sentenceAt
import io.github.benidrissa.lectio.model.asBlock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import io.github.benidrissa.lectio.model.TranslationException
import io.github.benidrissa.lectio.model.WordMeaning
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The stops that the first-use sheet cures: no engine, a refused key, a withdrawn agreement. */
private val CURED_BY_SETUP = setOf(TranslationProblem.NO_ENGINE, TranslationProblem.KEY_REFUSED, TranslationProblem.CONSENT_WITHDRAWN)

/** What a request for a translation (or a lookup) meets: the way is clear, the cloud needs the person's word first, or nothing is set up. */
private enum class Route { GO, CONFIRM, SETUP }

/** What a peek asked for, to ask again when the screen comes back. */
private class PeekWork(
    val target: PeekTarget,
    val block: Int,
    val sourceSentence: Int,
    val word: String?,
    val wordSentence: String,
    val wordDirection: TranslationDirection,
    val section: String?,
)

/** A word in its sentence, in one direction: what a lookup is asked for, and what is remembered of its answer while the screen lives. */
private data class LookupKey(val direction: TranslationDirection, val word: String, val sentence: String)

/** How many meanings are kept while the screen lives. */
private const val MEANINGS_KEPT = 32

/** How long the button of a spending pause waits for the translator to take the person's word before it asks again. */
private const val ACCEPT_WAIT_MILLIS = 2_000L

/**
 * The translation side of the reader: the display chosen for the document, the one session that does the work, what it is told is on
 * screen, the first-use flow and the long press. It writes into the reader's own state through [update], so that a rotation loses
 * nothing, and it is called by the view model, which owns it.
 *
 * The rules, from the owner: nothing is sent while the original is shown (but for what the person asks with a long press), the
 * session is told what is on screen only while a translation is shown and the text is visible, nothing goes to the cloud for
 * translation before the person has said yes once in the reader (whatever way the cloud became ready), and nothing here ever calls
 * [TranslationSession.resume] on its own: only a button the person touched does. The table of contents reads in the language shown:
 * the session is told which of its titles are on screen while it is open, and only those.
 */
internal class TranslationController(
    private val documentId: String,
    private val translator: Translator,
    private val ai: AiManager?,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
    private val state: () -> ReaderState,
    private val update: ((ReaderState) -> ReaderState) -> Unit,
    private val viewport: () -> IntRange,
) {
    private var session: TranslationSession? = null
    private var sessionDirection: TranslationDirection? = null
    private var sessionJob: Job? = null

    /** What the open peek asked for, kept so that it can be asked again when the screen comes back (see [resumeScreen]). */
    private var peekWork: PeekWork? = null

    /** The meanings obtained while the screen lives, the most recent last: a word is not asked again (rotation, leaving and coming back). */
    private val meanings =
        object : LinkedHashMap<LookupKey, WordMeaning>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LookupKey, WordMeaning>) = size > MEANINGS_KEPT
        }

    /** The lookups on their way. One is never cancelled (the service may have answered and billed it): its answer is kept. */
    private val asking = HashSet<LookupKey>()

    /** The session was told what is on screen and has not been told since that the text is covered. */
    private var following = false

    /** The heading blocks of the titles the table of contents shows (see [showTitles]); empty when it is closed. */
    private var tocTitles: List<Int> = emptyList()

    /** The session was given titles to translate and has not been told since that the table is gone. */
    private var followingTitles = false

    /**
     * The way was looked at for the session that is about to open: the first-use note was seen, or the cloud is not what translates
     * (no key or agreement, so the phone's model does, or nothing is set up). It holds for that opening only and goes with the session:
     * a key and an agreement that come later are met by the next look. While the note is not seen, a session is not opened without it.
     */
    private var openCleared = false
    private var gatePending = false

    /** The screen was left: no session is kept while nobody looks. [reconcile] opens one again when the screen is back. */
    private var suspended = false

    private inline fun <T> safe(block: () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    fun start() {
        scope.launch {
            translator.document(documentId).catch { }.collect { doc ->
                update {
                    val shown = doc.display != TranslationDisplay.ORIGINAL
                    it.copy(
                        translation =
                            it.translation.copy(
                                doc = doc,
                                // A translation shown on opening counts as used: the strip stays to bring the original back and forth.
                                usedHere = it.translation.usedHere || shown,
                                lastShown = if (shown) doc.display else it.translation.lastShown,
                            ),
                    )
                }
                // A translation stored as shown means that it was turned on once: the long press is part of the reader from then on.
                if (doc.display != TranslationDisplay.ORIGINAL) markTranslationUsed()
                reconcile()
            }
        }
        watchCloud()
    }

    /**
     * The cloud can become ready while a session is open (a key and the agreement given elsewhere). The engine then moves to it by
     * itself, so the reader looks: if the person has not said yes yet, the session rests and the question is asked.
     */
    private fun watchCloud() {
        val manager = ai ?: return
        scope.launch {
            manager.status.map { it.cloudKeySet to it.cloudConsent }.distinctUntilChanged().drop(1).collect {
                refreshAvailability()
                guardOpenSession()
            }
        }
    }

    /** The cloud would translate and the person has not said yes to it: nothing is to be sent. */
    private fun cloudAwaitsYes(): Boolean = !noteSeen() && state().translation.availability?.cloudReady == true

    /**
     * A session that is open while the cloud has become ready and was not confirmed: it stops asking for more, what it has translated
     * stays on screen, and the person is asked. The sheet that already holds the confirmation (the first-use sheet) is left alone.
     */
    private fun guardOpenSession() {
        val open = session ?: return
        if (!cloudAwaitsYes()) return
        following = false
        followingTitles = false
        safe { open.rest() }
        val s = state()
        if (s.sheet is ReaderSheet.TranslationSetup) return
        val target = peekWork?.takeIf { s.sheet == ReaderSheet.Peek }?.target
        askFirstUse(if (target != null) AfterSetup(peek = target) else AfterSetup(display = s.display.takeIf { it != TranslationDisplay.ORIGINAL }))
    }

    private fun askFirstUse(then: AfterSetup) {
        update { it.copy(sheet = confirmSheet(then)) }
    }

    // ---- the session --------------------------------------------------------------------------------------------------------

    /** Opens, reopens (the direction changed) or closes the session so that it matches what is shown. Cheap when nothing changed. */
    fun reconcile() {
        val s = state()
        if (s.phase != ReaderPhase.READY) return
        val direction = s.direction
        val wanted = !suspended && direction != null && (s.display != TranslationDisplay.ORIGINAL || s.sheet is ReaderSheet.Peek)
        if (!wanted || direction == null) {
            if (!suspended) closeSession(forget = true)
            return
        }
        if (session == null || sessionDirection != direction) {
            if (!openCleared && !noteSeen()) {
                // A key and an agreement given before translation existed (or elsewhere, since) do not cover it: before anything is sent,
                // the person is asked.
                gateCloud(s.display)
                return
            }
            closeSession(forget = true)
            val opened = safe { translator.open(documentId, direction) } ?: return
            session = opened
            sessionDirection = direction
            sessionJob =
                scope.launch {
                    var last: TranslationProblem? = null
                    opened.state.collect { engine ->
                        update { it.copy(translation = it.translation.copy(engine = engine)) }
                        if (engine.problem != last) {
                            last = engine.problem
                            if (last != null) refreshAvailability()
                        }
                    }
                }
            scope.launch { refreshAvailability() }
        }
        follow()
        followTitles()
    }

    private fun noteSeen() = AppSettings.HINT_TRANSLATION_NOTE in state().settings.hintsSeen

    /** A translation is stored as shown but the cloud was never confirmed for it: the original comes back and the person is asked. */
    private fun gateCloud(display: TranslationDisplay) {
        if (gatePending) return
        gatePending = true
        scope.launch {
            try {
                when (route()) {
                    Route.CONFIRM -> {
                        val peeking = state().sheet == ReaderSheet.Peek
                        if (!peeking) safe { translator.setDisplay(documentId, TranslationDisplay.ORIGINAL) }
                        askFirstUse(if (peeking) AfterSetup(peek = peekWork?.target) else AfterSetup(display = display))
                    }
                    else -> openCleared = true
                }
            } finally {
                gatePending = false
            }
            reconcile()
        }
    }

    private fun closeSession(forget: Boolean) {
        openCleared = false
        sessionJob?.cancel()
        sessionJob = null
        val open = session
        session = null
        sessionDirection = null
        following = false
        followingTitles = false
        if (open != null) safe { open.close() }
        if (forget && state().translation.engine != null) update { it.copy(translation = it.translation.copy(engine = null)) }
    }

    /** The screen is left (or the view model goes): the session closes, the stored translations stay. */
    fun leaveScreen() {
        suspended = true
        // Nobody looks: whatever is not sent yet is dropped before the session closes.
        session?.let { open -> safe { open.rest() } }
        closeSession(forget = false)
    }

    fun resumeScreen() {
        if (!suspended) return
        suspended = false
        // Read before the new session replaces what the screen knows: a passage that failed is not asked for again by coming back.
        val peekBlockFailed = state().peek?.let { state().translation.engine?.view?.failure(it.block) != null } == true
        reconcile()
        // The one-block translation of an open peek went with the old session: ask for it again. A lookup is not cancelled when the screen
        // is left, so it is not asked again: its answer, or the meaning already obtained, is on the peek.
        val peek = state().peek
        val work = peekWork
        if (state().sheet == ReaderSheet.Peek && peek != null && work != null && work.block == peek.block) runPeek(peek, work, again = true, blockFailed = peekBlockFailed)
    }

    /**
     * What is on screen, from the list's viewport callback. Only while a translation is shown and the text is visible: the original
     * costs nothing, the search works on the original, and the original pages or the player cover the text (then the session is told
     * to [TranslationSession.rest]: it must not go on reading ahead of text nobody sees).
     */
    fun follow() {
        val s = state()
        val open = session ?: return
        if (s.display == TranslationDisplay.ORIGINAL) return
        if (s.search != null || s.showOriginal || s.showPlayer || cloudAwaitsYes()) {
            // The text is covered, or the cloud is ready and not yet confirmed: the session stops reading ahead (once, not at each scroll)
            // until it is told again what is on screen.
            if (following) {
                following = false
                safe { open.rest() }
                // The rest drops the titles of the table of contents too: if it is still open, it asks for them again.
                followingTitles = false
                followTitles()
            }
            return
        }
        following = true
        val range = viewport()
        open.follow(range.first, range.last)
    }

    /**
     * The table of contents says which titles it shows, as their heading blocks; an empty list when it goes. With a translation
     * displayed they are translated, these and no others: the table reads in the language of the text.
     */
    fun showTitles(headings: List<Int>) {
        tocTitles = headings
        followTitles()
    }

    /**
     * Tells the session which titles are wanted: those the table of contents shows, while it is open over a translation, and none
     * otherwise (the original is shown, the table is closed, or the cloud waits for the person's yes). Said once when there is none.
     */
    private fun followTitles() {
        val s = state()
        // The titles of a table that is gone are forgotten, whoever closed it.
        if (s.sheet != ReaderSheet.Toc) tocTitles = emptyList()
        val open = session ?: return
        val wanted = if (s.shownDisplay != TranslationDisplay.ORIGINAL && !cloudAwaitsYes()) tocTitles else emptyList()
        if (wanted.isEmpty() && !followingTitles) return
        followingTitles = wanted.isNotEmpty()
        safe { open.followTitles(wanted) }
    }

    // ---- display and language -----------------------------------------------------------------------------------------------

    /** The person chose how to read: the original needs nothing; a translation needs a direction and an engine, asked for in the reader. */
    fun setDisplay(display: TranslationDisplay) {
        if (display != TranslationDisplay.ORIGINAL) markTranslationUsed()
        scope.launch {
            if (display == TranslationDisplay.ORIGINAL) {
                apply(display)
                return@launch
            }
            val s = state()
            when {
                s.direction == null -> update { it.copy(sheet = ReaderSheet.Translation) }
                else -> proceedOrAsk(AfterSetup(display = display)) { apply(display) }
            }
        }
    }

    private suspend fun apply(display: TranslationDisplay) {
        update {
            val closing = it.sheet is ReaderSheet.Translation || it.sheet is ReaderSheet.TranslationSetup || it.sheet is ReaderSheet.Peek
            it.copy(
                sheet = if (closing) null else it.sheet,
                peek = if (closing) null else it.peek,
                translation =
                    it.translation.copy(
                        usedHere = it.translation.usedHere || display != TranslationDisplay.ORIGINAL,
                        lastShown = if (display == TranslationDisplay.ORIGINAL) it.translation.lastShown else display,
                    ),
            )
        }
        safe { translator.setDisplay(documentId, display) }
        reconcile()
    }

    /** The strip: from a translation back to the original, from the original to the translation last shown. */
    fun toggleStrip() {
        val ui = state().translation
        setDisplay(if (ui.doc.display == TranslationDisplay.ORIGINAL) ui.lastShown else TranslationDisplay.ORIGINAL)
    }

    /** The person's word on the language of the document ("fr" or "en"). A new direction opens a new session. */
    fun setLanguage(language: String?) {
        scope.launch {
            safe { translator.setSourceLanguage(documentId, language) }
            reconcile()
        }
    }

    fun openSheet() {
        update { it.copy(sheet = ReaderSheet.Translation) }
        scope.launch { refreshAvailability() }
    }

    /** Who would translate, and whether a model is installed (the card offers the phone only then). Cheap. */
    private suspend fun refreshAvailability() {
        val availability = safe { translator.availability() } ?: return
        update { it.copy(translation = it.translation.copy(availability = availability)) }
    }

    fun openSetup() {
        update { it.copy(sheet = setupSheet(AfterSetup())) }
    }

    /**
     * The first-use sheet. When a key is already stored and the agreement is what is missing (withdrawn in the settings), it asks for
     * the agreement only; a refused key is asked for again, even if the agreement is still given.
     */
    private fun setupSheet(then: AfterSetup): ReaderSheet.TranslationSetup {
        val status = ai?.status?.value
        return ReaderSheet.TranslationSetup(then, agreementOnly = status != null && status.cloudKeySet && !status.cloudConsent)
    }

    /**
     * Who translates decides what the person meets first. The cloud, set up: its first use must be confirmed once (a consent given for
     * the questions does not cover the translation), and nothing is sent before. No key or agreement but a model on the phone: the
     * phone translates at once, nothing leaves it. Neither: the first-use sheet offers both ways.
     */
    private suspend fun route(): Route {
        val availability = safe { translator.availability() } ?: return Route.SETUP
        update { it.copy(translation = it.translation.copy(availability = availability)) }
        return when {
            availability.cloudReady -> if (noteSeen()) Route.GO else Route.CONFIRM
            availability.engine == AiEngineKind.LOCAL_MODEL -> Route.GO.also { openCleared = true }
            else -> Route.SETUP
        }
    }

    private suspend fun proceedOrAsk(then: AfterSetup, go: suspend () -> Unit) {
        when (route()) {
            Route.GO -> go()
            Route.CONFIRM -> update { it.copy(sheet = confirmSheet(then)) }
            Route.SETUP -> update { it.copy(sheet = setupSheet(then)) }
        }
    }

    /** The cloud is set up and the person has not yet said yes to translation: what is sent and to whom, the cost, and a yes. */
    private fun confirmSheet(then: AfterSetup) = ReaderSheet.TranslationSetup(then, confirm = true)

    private suspend fun markNoteSeen() {
        update { it.copy(settings = it.settings.copy(hintsSeen = it.settings.hintsSeen + AppSettings.HINT_TRANSLATION_NOTE)) }
        safe { settings.update { it.copy(hintsSeen = it.hintsSeen + AppSettings.HINT_TRANSLATION_NOTE) } }
        // Saying yes to the cloud is turning the translation on.
        markTranslationUsed()
        openCleared = true
    }

    /** The translation was turned on on this phone: from now on the long press on the text opens the peek (see [AppSettings.HINT_TRANSLATION_USED]). */
    private fun markTranslationUsed() {
        if (AppSettings.HINT_TRANSLATION_USED in state().settings.hintsSeen) return
        update { it.copy(settings = it.settings.copy(hintsSeen = it.settings.hintsSeen + AppSettings.HINT_TRANSLATION_USED)) }
        scope.launch { safe { settings.update { it.copy(hintsSeen = it.hintsSeen + AppSettings.HINT_TRANSLATION_USED) } } }
    }

    /** « Oui, traduire »: the person has read what is sent and to whom, and says yes. Only now may the cloud be used. */
    fun confirmCloud(then: AfterSetup) {
        scope.launch {
            markNoteSeen()
            afterSetup(then)
        }
    }

    // ---- first use ----------------------------------------------------------------------------------------------------------

    /**
     * « Enregistrer et traduire »: the key and the consent, then what the person had asked for. The key is not kept anywhere here.
     * When a key is already stored and only the agreement is missing, the key may be left blank. The consent is recorded only once the
     * key is stored; when something does not work, the sheet stays open and says so.
     */
    fun saveCloud(key: String, consent: Boolean, then: AfterSetup) {
        if (!consent) return
        scope.launch {
            val manager = ai
            val status = manager?.status?.value
            val agreementOnly = key.isBlank() && status != null && status.cloudKeySet && !status.cloudConsent
            if (key.isBlank() && !agreementOnly) return@launch
            val saved =
                manager != null &&
                    (agreementOnly || (safe { manager.setCloudKey(key.trim()) } != null && manager.status.value.let { it.cloudKeySet && it.lastError == null })) &&
                    safe { manager.setCloudConsent(true) } != null &&
                    manager.status.value.cloudConsent
            if (!saved) {
                update { if (it.sheet is ReaderSheet.TranslationSetup) it.copy(sheet = it.sheet.copy(saveFailed = true)) else it }
                return@launch
            }
            safe { settings.update { it.copy(translation = it.translation.copy(phoneOnly = false)) } }
            update { it.copy(settings = it.settings.copy(translation = it.settings.translation.copy(phoneOnly = false))) }
            // Entering the key here, with the agreement, is the same act as the confirmation of the first use.
            markNoteSeen()
            afterSetup(then)
        }
    }

    /** « Utiliser le modèle du téléphone »: nothing is sent, and the quality is lower; said on the sheet. */
    fun usePhone(then: AfterSetup) {
        scope.launch {
            safe { settings.update { it.copy(translation = it.translation.copy(phoneOnly = true)) } }
            update { it.copy(settings = it.settings.copy(translation = it.settings.translation.copy(phoneOnly = true))) }
            // Who translates has just changed: what was known of the engines is out of date (the cloud no longer waits for a yes).
            refreshAvailability()
            afterSetup(then)
        }
    }

    private suspend fun afterSetup(then: AfterSetup) {
        update { it.copy(sheet = null) }
        // The key, the agreement or the engine was what stopped the work: the person fixed it and asked, so the session carries on.
        // A spending pause is not cured by this: only its own button accepts the amount.
        session?.takeIf { state().translation.engine?.problem in CURED_BY_SETUP }?.resume()
        when {
            then.display != null -> apply(then.display)
            then.peek != null -> startPeek(then.peek)
            else -> reconcile()
        }
    }

    // ---- the problem card ---------------------------------------------------------------------------------------------------

    /**
     * A touch on a button of the problem card. [shown] is the problem the card showed when it was touched: if the session's problem
     * is another one by now (a spending pause that came after a network problem, say), nothing is done and the card redraws, so
     * that the person never accepts a pause they have not seen.
     */
    fun onProblemAction(action: ProblemAction, shown: TranslationProblem) {
        val open = session ?: return
        if (open.state.value.problem != shown) return
        when (action) {
            ProblemAction.CONFIGURE, ProblemAction.FIX_KEY -> openSetup()
            ProblemAction.RETRY, ProblemAction.CONTINUE -> resume()
            ProblemAction.PHONE -> continueOnPhone()
            ProblemAction.ORIGINAL -> setDisplay(TranslationDisplay.ORIGINAL)
            ProblemAction.CHANGE_LANGUAGE -> openSheet()
        }
    }

    /** « Réessayer », « Continuer »: only a touch on a button gets here (through [onProblemAction]). */
    private fun resume() {
        session?.resume()
        follow()
    }

    private fun continueOnPhone() {
        session?.continueOnPhone()
        follow()
    }

    fun retranslate(block: Int) {
        session?.retranslate(block)
    }

    // ---- long press ---------------------------------------------------------------------------------------------------------

    fun openPeek(target: PeekTarget) {
        scope.launch {
            when {
                state().direction == null -> update { it.copy(sheet = ReaderSheet.Translation) }
                else -> proceedOrAsk(AfterSetup(peek = target)) { startPeek(target) }
            }
        }
    }

    private fun startPeek(target: PeekTarget) {
        val s = state()
        val direction = s.direction ?: return
        val content = s.content ?: return
        val block = content.blocks.getOrNull(target.block) ?: return
        val written = if (target.translated) s.translation.engine?.view?.get(block.index)?.takeIf { it.isWritten } else null
        // The sentence is numbered in the source, whichever text the finger was on.
        val sourceSentence =
            if (written != null) sourceSentenceAt(written.asBlock(block), written, target.offset) else block.sentenceAt(target.offset).coerceAtLeast(0)
        val word: String?
        val wordSentence: String
        val wordDirection: TranslationDirection
        if (written != null) {
            word = wordAt(written.text, target.offset)
            val shown = written.asBlock(block)
            val translatedSentence = shown.sentenceAt(target.offset).coerceAtLeast(0)
            wordSentence = if (shown.sentenceStarts.isEmpty()) written.text else shown.sentence(translatedSentence)
            // A word of the translation is looked up the other way: its meaning in the language of the document.
            wordDirection = TranslationDirection.from(direction.target) ?: direction
        } else {
            word = wordAt(block.text, target.offset)
            wordSentence = if (block.sentenceStarts.isEmpty()) block.text else block.sentence(block.sentenceAt(target.offset).coerceAtLeast(0))
            wordDirection = direction
        }
        val peek = Peek(block.index, sourceSentence, word, if (word != null) MeaningState.Loading else MeaningState.None, wordTarget = wordDirection.target)
        update { it.copy(sheet = ReaderSheet.Peek, peek = peek) }
        reconcile()
        val section = content.sections.getOrNull(block.section)?.title?.ifBlank { null }
        val work = PeekWork(target, block.index, sourceSentence, word, wordSentence, wordDirection, section)
        peekWork = work
        runPeek(peek, work)
    }

    /**
     * What a peek needs from the engine: the one block, if it is not known, and the meaning of the word, if it is not there yet. Nothing
     * is sent before the person has said yes to the cloud, and a block that failed is not asked again here: its button (retranslate) does.
     */
    private fun runPeek(peek: Peek, work: PeekWork, again: Boolean = false, blockFailed: Boolean = false) {
        if (cloudAwaitsYes()) {
            askFirstUse(AfterSetup(peek = work.target))
            return
        }
        // One block, no reading ahead; a block already translated is not paid for again. A new session has not reported yet what it
        // holds (the view in the state is the old one): it is asked, and it answers from what is stored.
        val view = state().translation.engine?.view
        if (!blockFailed && view?.failure(work.block) == null && (again || view?.get(work.block) == null)) session?.translateBlock(work.block)
        val word = work.word ?: return
        if (peek.meaning != MeaningState.Loading) return
        lookup(work, word)
    }

    /** The meaning of the word: from what was obtained already, else from one request. A request is not cancelled, and a failed one is not repeated by itself. */
    private fun lookup(work: PeekWork, word: String) {
        val key = LookupKey(work.wordDirection, word, work.wordSentence)
        meanings[key]?.let { known ->
            settle(work, MeaningState.Done(known))
            return
        }
        // Already on its way (the screen was left and came back, or turned): the answer lands on the peek when it comes.
        if (!asking.add(key)) return
        scope.launch {
            try {
                // A key and an agreement may have been given elsewhere since the peek opened: the lookup goes to the cloud as well.
                refreshAvailability()
                if (cloudAwaitsYes()) {
                    askFirstUse(AfterSetup(peek = work.target))
                    return@launch
                }
                val result = safe { translator.lookup(LookupRequest(work.wordDirection, word, work.wordSentence, work.section, documentId)) }
                val meaning = result?.getOrNull()
                if (meaning != null) meanings[key] = meaning
                val outcome =
                    when {
                        meaning != null -> MeaningState.Done(meaning)
                        (result?.exceptionOrNull() as? TranslationException)?.problem == TranslationProblem.SPENDING_PAUSE -> MeaningState.Paused
                        else -> MeaningState.Failed
                    }
                settle(work, outcome)
            } finally {
                asking.remove(key)
            }
        }
    }

    /** Puts an answer on the open peek, if it is still the one that asked. */
    private fun settle(work: PeekWork, outcome: MeaningState) {
        update { current ->
            val open = current.peek
            val asked = open != null && open.block == work.block && open.sourceSentence == work.sourceSentence && open.word == work.word
            if (asked && open?.meaning == MeaningState.Loading) current.copy(peek = open.copy(meaning = outcome)) else current
        }
    }

    /**
     * « Continuer » on the peek, when the document's spending stands at a step the person has not accepted yet: the same acceptance as
     * the card's, then the word is asked once more. Only this button does it.
     */
    fun continuePeek() {
        val peek = state().peek ?: return
        val work = peekWork ?: return
        val open = session ?: return
        val lookupWaits = peek.meaning == MeaningState.Paused
        if (!lookupWaits && state().translation.engine?.problem != TranslationProblem.SPENDING_PAUSE) return
        scope.launch {
            val before = open.state.value.pauseAtUsd
            open.resume()
            if (!lookupWaits) return@launch
            // The translator takes the person's word a moment later: the next stop is above the old one once it has.
            withTimeoutOrNull(ACCEPT_WAIT_MILLIS) { open.state.first { it.pauseAtUsd > before } }
            val word = work.word ?: return@launch
            val again = peek.copy(meaning = MeaningState.Loading)
            update { current -> if (current.peek == peek) current.copy(peek = again) else current }
            lookup(work, word)
        }
    }

    /** « Traduire à partir d'ici »: the translation replaces the text, from what is on screen on. */
    fun translateFromHere() {
        setDisplay(TranslationDisplay.TRANSLATION)
    }

    /** A sheet closed: a peek ends with its sheet, and the session closes with it when the original is what is shown. */
    fun onSheetClosed() {
        update { if (it.peek != null && it.sheet !is ReaderSheet.Peek) it.copy(peek = null) else it }
        reconcile()
    }
}
