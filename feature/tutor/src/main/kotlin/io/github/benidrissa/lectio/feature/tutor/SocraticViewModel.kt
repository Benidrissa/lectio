package io.github.benidrissa.lectio.feature.tutor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.benidrissa.lectio.model.AiManager
import io.github.benidrissa.lectio.model.AiPreference
import io.github.benidrissa.lectio.model.ChapterPages
import io.github.benidrissa.lectio.model.CloudFiles
import io.github.benidrissa.lectio.model.CloudModels
import io.github.benidrissa.lectio.model.CloudPricing
import io.github.benidrissa.lectio.model.DictationEvent
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.DocumentSocratic
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.NoChapterPages
import io.github.benidrissa.lectio.model.SocraticChapter
import io.github.benidrissa.lectio.model.SocraticPages
import io.github.benidrissa.lectio.model.SocraticSpeaker
import io.github.benidrissa.lectio.model.SocraticStore
import io.github.benidrissa.lectio.model.SocraticTurn
import io.github.benidrissa.lectio.model.isKnownLanguage
import io.github.benidrissa.lectio.tutor.Socratic
import io.github.benidrissa.lectio.tutor.SocraticCut
import io.github.benidrissa.lectio.tutor.SocraticNote
import io.github.benidrissa.lectio.tutor.SocraticSession
import io.github.benidrissa.lectio.tutor.SocraticSessions
import io.github.benidrissa.lectio.tutor.SocraticTutor
import io.github.benidrissa.lectio.tutor.SocraticUnit
import io.github.benidrissa.lectio.tutor.SocraticUnits
import io.github.benidrissa.lectio.tutor.TutorMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal enum class SocraticPhase {
    LOADING,

    /** The document is gone from the library. */
    MISSING,

    /** The document holds no text to work on. */
    NO_TEXT,

    /** The cloud model cannot answer: no key, or no agreement to send text. */
    NEEDS_CLOUD,

    /** The person chose, in the settings, that only the model on the phone may answer: this tutor cannot run, and nothing is sent. */
    PHONE_ONLY,
    READY,
}

internal enum class ChapterStatus { NEW, STARTED, DONE }

/** A chapter in the list: what it is, and how far the work on it went. */
internal data class ChapterUi(
    val unit: SocraticUnit,
    val status: ChapterStatus = ChapterStatus.NEW,
    /** The idea being worked and how many there are; both 0 until the tutor said so. */
    val idea: Int = 0,
    val ideas: Int = 0,
)

/**
 * The pages of the original that a chapter not yet started can be given with, and whether they will be: [first] to [last] as the
 * file counts them, and about how many bytes they weigh (0 when that cannot be told).
 */
internal data class PagesOffer(val first: Int, val last: Int, val bytes: Long = 0, val chosen: Boolean = false) {
    val count: Int get() = last - first + 1
}

/** The chapter that is open: its conversation as the screen shows it, and where the work stands. */
internal data class OpenChapter(
    val unit: SocraticUnit,
    val status: ChapterStatus = ChapterStatus.NEW,
    val messages: List<TutorMessage> = emptyList(),
    val idea: Int = 0,
    val ideas: Int = 0,
    /** True while the tutor is writing its answer. */
    val waiting: Boolean = false,
    val error: TutorError? = null,
    /** The chapter that follows in the document and is not closed yet, if any. */
    val next: String? = null,
    /** For a chapter not yet started, in a document that kept its original pages: the pages it can be given with. */
    val pages: PagesOffer? = null,
    /** True while the pages of the chapter are on their way to the service, before the tutor is asked anything. */
    val depositing: Boolean = false,
)

internal data class SocraticUi(
    val phase: SocraticPhase = SocraticPhase.LOADING,
    val title: String = "",
    val chapters: List<ChapterUi> = emptyList(),
    val open: OpenChapter? = null,
    /** US dollars this document has cost with the Socratic tutor so far, as an estimate. */
    val spentUsd: Double = 0.0,
    /** The chapter the tutor is answering on right now, if any: nothing else is sent until that answer has come. */
    val pending: String? = null,
    /** The voice: the message being read aloud, the words being dictated. */
    val voice: VoiceUi = VoiceUi(),
) {
    val done: Int get() = chapters.count { it.status == ChapterStatus.DONE }

    /** The chapter to propose: the first one that is not closed. */
    val proposed: ChapterUi? get() = chapters.firstOrNull { it.status != ChapterStatus.DONE }

    /** True when the open chapter must wait for an answer that is on its way for another chapter. */
    val busyElsewhere: Boolean get() = pending != null && pending != open?.unit?.key
}

/**
 * The Socratic tutor on one document: the list of its chapters with how far each went, and the conversation of the chapter that is
 * open. Every answer of the tutor is kept at once ([SocraticStore]), so that a chapter is taken up where it was left: on leaving
 * the screen, after the app was closed, on another phone.
 *
 * Nothing is sent before the person starts a chapter. A message that gets no answer is taken back out of the conversation and put
 * back in the field, so that it can be sent again, or changed.
 *
 * A chapter of a PDF can be started with its original pages ([PagesOffer]): they are cut out of the book, deposited once at the
 * service, and the conversation names that deposit from then on, from this phone or another. The person chooses on the page that
 * starts the chapter; the choice is the conversation's to its end.
 */
internal class SocraticViewModel(
    private val documentId: String,
    private val documents: DocumentRepository,
    private val ai: AiManager,
    private val store: SocraticStore,
    private val tutor: SocraticTutor = SocraticTutor(ai, phoneOnly = { ai.status.value.preference == AiPreference.LOCAL_ONLY }),
    private val now: () -> Long = System::currentTimeMillis,
    /** How the document is cut into chapters; the tests cut a short sample finely. */
    private val cut: SocraticCut = SocraticCut(),
    /** Reads the tutor's messages aloud and takes the reader's answer by dictation; null for a screen without voice. */
    private val voice: SocraticVoice? = null,
    scopeOverride: CoroutineScope? = null,
    /** Cuts the pages of a chapter out of the original PDF. */
    private val chapterPages: ChapterPages = NoChapterPages,
    /** Where those pages are deposited: the cloud service, with the person's key. */
    private val files: CloudFiles = ai,
    /** The size of the original, to say about how much a chapter's pages weigh; the tests have no file. */
    private val sizeOf: (String) -> Long = { path -> File(path).length() },
) : ViewModel() {
    private val scope: CoroutineScope = scopeOverride ?: viewModelScope

    private val _state = MutableStateFlow(SocraticUi(voice = VoiceUi(available = voice != null, dictationAvailable = voice?.dictation?.available == true)))
    val state: StateFlow<SocraticUi> = _state.asStateFlow()

    /** What the person is writing. Compose state, so that the field never lags behind the keyboard. */
    var draft by mutableStateOf("")
        private set

    val maxMessageChars: Int get() = tutor.limits.maxMessageChars

    private var bookTitle = ""

    /** The language of the document as the library knows it, when it does: what the voice falls back on. */
    private var bookLanguage = DEFAULT_LANGUAGE
    private var author: String? = null
    private var content: DocumentContent? = null
    private var units: List<SocraticUnit> = emptyList()
    private var kept = DocumentSocratic()

    /** The original PDF of the document, when it was kept: where the pages of a chapter are cut from. */
    private var originalPath: String? = null
    private var originalBytes = 0L
    private var pageCount = 0

    /** What the person chose on the page that starts a chapter, by chapter: the pages, or the text alone. */
    private val pagesChoice = HashMap<String, Boolean>()

    /** The deposits the service was seen to hold during this visit: they are not asked about again. */
    private val verified = HashSet<String>()

    /** The chapter whose pages are on their way to the service right now, if any, and the deposit that is the one under way. */
    private var depositingKey: String? = null
    private var depositing: Any? = null

    /** The sessions already built, by chapter: a chapter's Markdown is made once per visit. */
    private val sessions = HashMap<String, SocraticSession>()
    private var answering: Job? = null

    /** The chapter a request is on its way for, with the conversation as it was sent: one request at a time, whatever the screen shows. */
    private var pendingKey: String? = null
    private var pendingTurns: List<SocraticTurn> = emptyList()

    private var speaking: Job? = null
    private var listening: Job? = null

    /** False while the screen is not in front of the person: nothing is then read aloud by itself. */
    private var onScreen = true

    /** The words the recogniser has given so far in the dictation that is running. */
    private var heard = ""

    init {
        scope.launch { load() }
    }

    private suspend fun load() {
        val loaded =
            try {
                val info = documents.get(documentId)
                if (info == null) {
                    null
                } else {
                    if (isKnownLanguage(info.language)) bookLanguage = info.language
                    originalPath = info.originalPath
                    pageCount = info.pageCount ?: 0
                    originalBytes = info.originalPath?.let { path -> runCatching { sizeOf(path) }.getOrDefault(0L) } ?: 0L
                    Triple(info.title, info.author, documents.content(documentId))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The document is gone, or its text cannot be read: either way there is nothing to work on.
                null
            }
        if (loaded == null) {
            _state.update { it.copy(phase = SocraticPhase.MISSING) }
            return
        }
        bookTitle = loaded.first
        author = loaded.second
        content = loaded.third
        units = SocraticUnits.of(loaded.third, cut)
        if (units.isEmpty()) {
            _state.update { it.copy(phase = SocraticPhase.NO_TEXT, title = bookTitle) }
            return
        }
        kept = store.read(documentId)
        val readAloud =
            try {
                voice?.settings?.current()?.socraticReadAloud == true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        _state.update { it.copy(title = bookTitle, chapters = chapters(), spentUsd = kept.spentUsd, voice = it.voice.copy(readAloud = readAloud)) }
        // The key or the agreement can come while the screen is open (the person went to the settings and came back), or go.
        ai.status.collect {
            val phase =
                when {
                    tutor.phoneOnlyChosen() -> SocraticPhase.PHONE_ONLY
                    tutor.ready() -> SocraticPhase.READY
                    else -> SocraticPhase.NEEDS_CLOUD
                }
            // The microphone has no stop button once the conversation is no longer on screen: it is closed with it.
            if (phase != SocraticPhase.READY) quiet()
            _state.update { it.copy(phase = phase) }
        }
    }

    /** The conversation kept for [unit], when it was held on the text the unit has today; nothing otherwise. */
    private fun chapterOf(unit: SocraticUnit): SocraticChapter? {
        val chapter = kept.chapters[unit.key] ?: return null
        if (chapter.turns.isEmpty()) return null
        return chapter.takeIf { it.text == session(unit).textMark }
    }

    private fun session(unit: SocraticUnit): SocraticSession =
        sessions.getOrPut(unit.key) { SocraticSessions.of(bookTitle, author, requireNotNull(content), unit, unit.spokenTitle(), tutor.limits.maxChapterChars) }

    private fun chapters(): List<ChapterUi> =
        units.map { unit ->
            // The same check as when the chapter is opened: a conversation held on another text is not shown as this chapter's.
            // (The text of a chapter is built only where something is kept for it.)
            val chapter = chapterOf(unit)
            when {
                chapter != null -> {
                    val progress = Socratic.progress(chapter.turns)
                    ChapterUi(unit, if (chapter.done) ChapterStatus.DONE else ChapterStatus.STARTED, progress.idea, progress.ideas)
                }
                // Its first answer is on its way.
                unit.key == pendingKey -> ChapterUi(unit, ChapterStatus.STARTED)
                else -> ChapterUi(unit)
            }
        }

    private fun opened(unit: SocraticUnit, error: TutorError? = null): OpenChapter {
        val chapter = chapterOf(unit)
        val waiting = pendingKey == unit.key
        // While an answer is on its way the conversation is shown as it was sent: with the message that has no answer yet.
        val turns = if (waiting) pendingTurns else chapter?.turns.orEmpty()
        val progress = Socratic.progress(turns)
        val after = units.dropWhile { it.key != unit.key }.drop(1).firstOrNull { chapterOf(it)?.done != true }
        return OpenChapter(
            unit = unit,
            status =
                when {
                    waiting -> ChapterStatus.STARTED
                    chapter == null -> ChapterStatus.NEW
                    chapter.done -> ChapterStatus.DONE
                    else -> ChapterStatus.STARTED
                },
            messages = shown(turns),
            idea = progress.idea,
            ideas = progress.ideas,
            waiting = waiting,
            error = error,
            next = after?.key,
            pages = if (chapter == null && !waiting) offer(unit) else null,
            depositing = depositingKey == unit.key,
        )
    }

    /**
     * The pages [unit] can be given with: those its blocks stand on, when the document kept its original and they are few enough
     * to be sent. They are proposed by default where the text alone would leave the tutor blind (a figure, a formula, a piece of
     * the page shown in place of words); the person's own choice comes first.
     */
    private fun offer(unit: SocraticUnit): PagesOffer? {
        if (originalPath == null) return null
        val text = content ?: return null
        val range = SocraticUnits.pages(text, unit) ?: return null
        val count = range.last - range.first + 1
        if (count > cut.maxPages) return null
        val bytes = if (pageCount > 0 && originalBytes > 0) originalBytes * count / pageCount else 0L
        return PagesOffer(range.first, range.last, bytes, chosen = pagesChoice[unit.key] ?: SocraticUnits.needsPages(text, unit))
    }

    /** The conversation as the person sees it: what they wrote and what the tutor said, without the app's own messages, the plan or the marks. */
    private fun shown(turns: List<SocraticTurn>): List<TutorMessage> =
        turns.mapNotNull { turn ->
            when (turn.speaker) {
                SocraticSpeaker.APP -> null
                SocraticSpeaker.READER -> TutorMessage(fromTutor = false, text = turn.text)
                SocraticSpeaker.TUTOR -> TutorMessage(fromTutor = true, text = Socratic.read(turn.text).shown)
            }
        }

    /** Opens the chapter [key]: its conversation when there is one, else the page that offers to start it. Nothing is sent. */
    fun open(key: String) {
        val unit = units.firstOrNull { it.key == key } ?: return
        if (_state.value.open?.unit?.key != key) {
            draft = ""
            quiet()
        }
        _state.update { it.copy(open = opened(unit)) }
    }

    /**
     * Back to the list of chapters. An answer on its way is still kept when it comes, as long as this screen lives: leaving the
     * tutor altogether while it is writing gives that answer up.
     */
    fun close() {
        quiet()
        _state.update { it.copy(open = null, chapters = chapters()) }
    }

    fun onDraft(text: String) {
        draft = text.take(tutor.limits.maxMessageChars)
    }

    /** The person chooses, before a chapter starts, whether its original pages go with it. */
    fun choosePages(on: Boolean) {
        val open = _state.value.open ?: return
        if (open.status != ChapterStatus.NEW || open.pages == null) return
        pagesChoice[open.unit.key] = on
        _state.update { ui -> ui.copy(open = ui.open?.let { opened(it.unit, it.error) }) }
    }

    /** Starts the open chapter: the tutor plans it and speaks first. Its pages are deposited before, when the person chose them. */
    fun start() {
        val open = sendable() ?: return
        if (open.status != ChapterStatus.NEW) return
        quiet()
        val pages = open.pages?.takeIf { it.chosen }?.let { SocraticPages(it.first, it.last) }
        ask(open.unit, emptyList(), tutor.opening(earlier(open.unit)), restore = null, pages = pages)
    }

    /** Sends what is in the field. */
    fun send() {
        val open = sendable() ?: return
        val message = draft.trim().take(tutor.limits.maxMessageChars)
        if (message.isEmpty() || open.status != ChapterStatus.STARTED) return
        val chapter = chapterOf(open.unit) ?: return
        val turns = chapter.turns
        if (tutor.remaining(turns) == 0) return
        quiet()
        draft = ""
        val turn = tutor.readerTurn(message, turns)
        // The last message a chapter allows asks the tutor to conclude: its answer closes the chapter, with or without the mark.
        ask(open.unit, turns, turn, restore = message, closing = tutor.remaining(turns + turn) == 0, pages = chapter.pages)
    }

    /** Asks the tutor to close the open chapter now, before its plan is through. */
    fun finish() {
        val open = sendable() ?: return
        if (open.status != ChapterStatus.STARTED) return
        val chapter = chapterOf(open.unit) ?: return
        quiet()
        ask(open.unit, chapter.turns, tutor.closing(), restore = null, closing = true, pages = chapter.pages)
    }

    /** Forgets the conversation of the open chapter, here and on the person's other devices, and offers to start it again. */
    fun restart() {
        val open = _state.value.open ?: return
        // An answer on its way for another chapter is none of this one's business.
        if (pendingKey != null && pendingKey != open.unit.key) return
        quiet()
        answering?.cancel()
        settle()
        scope.launch {
            // Kept as an empty conversation with its date, so that the talk that was erased does not come back from another
            // device; what the chapter has cost so far stays counted, and the deposit of its pages can serve again.
            save { all ->
                val previous = all.chapters[open.unit.key]
                val emptied = SocraticChapter(updatedAt = now(), spentUsd = previous?.spentUsd ?: 0.0, requests = previous?.requests ?: 0, pages = previous?.pages)
                all.copy(chapters = all.chapters + (open.unit.key to emptied))
            }
            draft = ""
            _state.update { it.copy(open = opened(open.unit), chapters = chapters(), pending = pendingKey) }
        }
    }

    fun dismissError() = _state.update { ui -> ui.copy(open = ui.open?.copy(error = null)) }

    /** The open chapter when a message may leave now: the cloud is ready, and no answer is on its way, for this chapter or another. */
    private fun sendable(): OpenChapter? {
        val ui = _state.value
        val open = ui.open ?: return null
        return open.takeIf { ui.phase == SocraticPhase.READY && pendingKey == null && answering?.isActive != true }
    }

    /** No request is on its way any more. */
    private fun settle() {
        pendingKey = null
        pendingTurns = emptyList()
    }

    /** What the tutor concluded on the chapters already closed, the last one worked first. */
    private fun earlier(unit: SocraticUnit): List<SocraticNote> =
        units
            .filter { it.key != unit.key }
            .mapNotNull { other -> chapterOf(other)?.takeIf { it.done }?.let { other to it } }
            .sortedByDescending { it.second.updatedAt }
            .map { (other, chapter) -> SocraticNote(other.spokenTitle(), Socratic.conclusion(chapter.turns)) }
            .filter { it.text.isNotBlank() }

    /**
     * [wanted] with the name of their deposit at the service. A deposit already known and still held there is named again, and
     * nothing is sent. Otherwise the pages are cut out of the book and deposited, and the name is kept at once: an answer that
     * fails afterwards does not cost the sending a second time.
     */
    private suspend fun deposited(unit: SocraticUnit, wanted: SocraticPages): SocraticPages {
        // Never the cloud when the person chose the phone alone, for a file no more than for a message.
        if (tutor.phoneOnlyChosen()) throw LlmException(LlmFailure.NOT_READY)
        // Only the chapter's own pages are ever named or sent, whatever a conversation come from another device says of them.
        val own = content?.let { SocraticUnits.pages(it, unit) }
        if (own == null || own.first != wanted.first || own.last != wanted.last || wanted.count > cut.maxPages) throw PagesGone()
        val known = wanted.fileId.ifBlank { kept.chapters[unit.key]?.pages?.takeIf { it.first == wanted.first && it.last == wanted.last }?.fileId.orEmpty() }
        if (known.isNotBlank() && (known in verified || files.holds(known))) {
            verified.add(known)
            return wanted.copy(fileId = known)
        }
        val path = originalPath ?: throw PagesGone()
        // What says that this deposit is the one under way: an earlier one, given up, may still be finishing its cut.
        val mine = Any()
        depositing = mine
        depositingKey = unit.key
        refresh()
        try {
            // The cut is not given up half-way: its file always comes back here, to be deleted here.
            val file = withContext(NonCancellable) { chapterPages.cut(path, wanted.first, wanted.last) }
            val id =
                try {
                    // The person may have left or started the chapter again meanwhile: then nothing is sent, and nothing is said.
                    currentCoroutineContext().ensureActive()
                    if (file == null) throw PagesGone()
                    files.deposit(file, "pages-${wanted.first}-${wanted.last}.pdf", KEEP_DAYS)
                } finally {
                    file?.delete()
                }
            val given = wanted.copy(fileId = id)
            verified.add(id)
            withContext(NonCancellable) {
                save { all ->
                    val previous = all.chapters[unit.key]
                    // A conversation that goes on with a new deposit is the later one: the other devices take its name.
                    val chapter = previous?.copy(pages = given, updatedAt = if (previous.turns.isEmpty()) previous.updatedAt else now()) ?: SocraticChapter(pages = given)
                    all.copy(chapters = all.chapters + (unit.key to chapter))
                }
            }
            return given
        } finally {
            if (depositing === mine) {
                depositing = null
                depositingKey = null
                refresh()
            }
        }
    }

    /** Draws the open chapter again, whichever it is, with what it was showing: the person may be looking at another one. */
    private fun refresh() = _state.update { ui -> ui.copy(open = ui.open?.let { opened(it.unit, it.error) }) }

    private fun ask(unit: SocraticUnit, before: List<SocraticTurn>, turn: SocraticTurn, restore: String?, closing: Boolean = false, pages: SocraticPages? = null) {
        val session = session(unit)
        val sent = before + turn
        pendingKey = unit.key
        pendingTurns = sent
        _state.update { ui -> ui.copy(open = if (ui.open?.unit?.key == unit.key) opened(unit) else ui.open, pending = unit.key) }
        answering =
            scope.launch {
                var given: SocraticPages? = null
                try {
                    // The pages first, when the conversation is held with them.
                    given = pages?.let { deposited(unit, it) }
                    val reply = tutor.reply(session, sent, given)
                    val cost = reply.usage?.let { CloudPricing.usd(it, reply.model) } ?: 0.0
                    // Once the answer is here it is kept, even if the screen is being left at this very moment.
                    withContext(NonCancellable) {
                        save { all ->
                            val previous = all.chapters[unit.key]
                            val chapter =
                                SocraticChapter(
                                    turns = sent + reply.turn,
                                    done = closing || reply.done,
                                    text = session.textMark,
                                    updatedAt = now(),
                                    spentUsd = (previous?.spentUsd ?: 0.0) + cost,
                                    requests = (previous?.requests ?: 0) + 1,
                                    pages = given,
                                )
                            all.copy(chapters = all.chapters + (unit.key to chapter))
                        }
                    }
                    settle()
                    _state.update { ui ->
                        // The answer is kept whatever the screen shows now; it is drawn only if its chapter is still the open one.
                        ui.copy(open = ui.open?.let { opened(it.unit) }, chapters = chapters(), spentUsd = kept.spentUsd, pending = null)
                    }
                    // Read aloud as it comes, when the person asked for that and is still looking at this chapter: an answer
                    // that arrives after the screen was left (the phone locked, another app) waits there in silence.
                    val now = _state.value
                    if (now.voice.readAloud && onScreen && now.open?.unit?.key == unit.key) speak(now.open.messages.lastIndex)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: PagesGone) {
                    // The chapter can be worked on the text alone, now or once started again: the choice is turned off for the
                    // person to see, and stays theirs to turn back on.
                    pagesChoice[unit.key] = false
                    val trouble = if (before.isEmpty()) PagesTrouble.NOT_CUT else PagesTrouble.LOST
                    failed(unit, restore, TutorError(null, needsSettings = false, kept = restore != null, pages = trouble))
                } catch (e: LlmException) {
                    // The service may have refused the deposit it was named (erased since, another key): it is asked about again.
                    given?.let { verified.remove(it.fileId) }
                    // The service answered and billed, even when what it said could not be used: it is counted for the chapter.
                    e.usage?.let { usage ->
                        val cost = CloudPricing.usd(usage, CLOUD_MODEL_NAME)
                        withContext(NonCancellable) {
                            save { all ->
                                val previous = all.chapters[unit.key] ?: SocraticChapter(updatedAt = now())
                                all.copy(chapters = all.chapters + (unit.key to previous.copy(spentUsd = previous.spentUsd + cost, requests = previous.requests + 1)))
                            }
                        }
                    }
                    failed(unit, restore, TutorError(e.message, e.failure == LlmFailure.NOT_READY || e.failure == LlmFailure.UNAUTHORIZED, kept = restore != null))
                } catch (_: Exception) {
                    given?.let { verified.remove(it.fileId) }
                    failed(unit, restore, TutorError(null, needsSettings = false, kept = restore != null))
                }
            }
    }

    /** Reads aloud the message of the tutor at [index] among the messages on screen. Another message being read stops. */
    fun speak(index: Int) {
        val voice = voice ?: return
        val messages = _state.value.open?.messages ?: return
        val message = messages.getOrNull(index)?.takeIf { it.fromTutor } ?: return
        val language = voice.languageOf(messages.take(index + 1).filter { it.fromTutor }.map { it.text }, bookLanguage)
        // The microphone and the voice do not run together: the phone would hear itself.
        stopDictation()
        speaking?.cancel()
        voice.stop()
        _state.update { it.copy(voice = it.voice.copy(speaking = index, speechProblem = null)) }
        speaking =
            scope.launch {
                val outcome =
                    try {
                        voice.say(message.text, language)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        Spoken.FAILED
                    }
                val problem =
                    when (outcome) {
                        Spoken.NO_VOICE -> SpeechProblem.NO_VOICE
                        Spoken.FAILED -> SpeechProblem.FAILED
                        Spoken.DONE, Spoken.INTERRUPTED -> null
                    }
                _state.update { it.copy(voice = it.voice.copy(speaking = null, speechProblem = problem)) }
            }
    }

    fun stopSpeaking() {
        speaking?.cancel()
        speaking = null
        voice?.stop()
        _state.update { it.copy(voice = it.voice.copy(speaking = null)) }
    }

    /** Turns on or off the reading aloud of each answer as it comes. The choice is kept. */
    fun toggleReadAloud() {
        val voice = voice ?: return
        val next = !_state.value.voice.readAloud
        _state.update { it.copy(voice = it.voice.copy(readAloud = next, speechProblem = null)) }
        if (!next) stopSpeaking()
        scope.launch {
            try {
                voice.settings.update { it.copy(socraticReadAloud = next) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The choice holds for this visit.
            }
        }
    }

    /**
     * Opens the microphone (the screen has asked for the permission): what is heard is written into the field, where it stays to
     * be read again and corrected. Nothing is sent by the dictation itself.
     */
    fun dictate() {
        val voice = voice ?: return
        val open = _state.value.open ?: return
        if (!voice.dictation.available || open.status != ChapterStatus.STARTED) return
        stopSpeaking()
        listening?.cancel()
        heard = ""
        _state.update { it.copy(voice = it.voice.copy(listening = true, partial = "", dictationProblem = null)) }
        // The reader answers in the language they are spoken to.
        val language = voice.languageOf(open.messages.filter { it.fromTutor }.map { it.text }, bookLanguage)
        listening =
            scope.launch {
                try {
                    var ended = false
                    voice.dictation.listen(language).collect { event ->
                        if (ended) return@collect
                        when (event) {
                            is DictationEvent.Partial -> {
                                heard = event.text
                                _state.update { it.copy(voice = it.voice.copy(partial = event.text)) }
                            }
                            is DictationEvent.Final -> {
                                ended = true
                                val text = event.text.trim()
                                if (text.isNotEmpty()) addToDraft(text)
                                _state.update {
                                    it.copy(voice = it.voice.copy(listening = false, partial = "", dictationProblem = if (text.isEmpty()) DictationProblem.NOTHING_HEARD else null))
                                }
                            }
                            is DictationEvent.Failed -> {
                                ended = true
                                _state.update { it.copy(voice = it.voice.copy(listening = false, partial = "", dictationProblem = voice.problemOf(event))) }
                            }
                        }
                    }
                    // The recogniser stopped without a verdict: what it had heard is kept rather than lost.
                    if (_state.value.voice.listening) {
                        if (heard.isNotBlank()) addToDraft(heard.trim())
                        _state.update { it.copy(voice = it.voice.copy(listening = false, partial = "")) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // No permission, no recogniser service: the person is told, and can type.
                    _state.update { it.copy(voice = it.voice.copy(listening = false, partial = "", dictationProblem = DictationProblem.OTHER)) }
                }
            }
    }

    /** The person pressed stop: what was heard so far goes into the field. */
    fun stopDictation() {
        val wasListening = _state.value.voice.listening
        listening?.cancel()
        listening = null
        if (wasListening && heard.isNotBlank()) addToDraft(heard.trim())
        heard = ""
        if (wasListening) _state.update { it.copy(voice = it.voice.copy(listening = false, partial = "")) }
    }

    fun dismissVoiceNotice() = _state.update { it.copy(voice = it.voice.copy(speechProblem = null, dictationProblem = null)) }

    /** The screen is left (the reader, the settings, another app, the phone locked): the voice and the microphone stop. */
    fun onScreenLeft() {
        onScreen = false
        quiet()
    }

    /** The screen is in front of the person again. */
    fun onScreenShown() {
        onScreen = true
    }

    override fun onCleared() {
        voice?.stop()
        super.onCleared()
    }

    /** Silences the voice and closes the microphone; what was being dictated is not kept. */
    private fun quiet() {
        if (voice == null) return
        listening?.cancel()
        listening = null
        heard = ""
        speaking?.cancel()
        speaking = null
        voice.stop()
        // What went wrong with the voice a moment ago is not news any more, here or in another chapter.
        _state.update { it.copy(voice = it.voice.copy(speaking = null, listening = false, partial = "", speechProblem = null, dictationProblem = null)) }
    }

    private fun addToDraft(text: String) {
        draft = (if (draft.isBlank()) text else draft.trimEnd() + " " + text).take(tutor.limits.maxMessageChars)
    }

    private suspend fun save(change: (DocumentSocratic) -> DocumentSocratic) {
        kept = store.update(documentId, change)
    }

    private fun failed(unit: SocraticUnit, restore: String?, error: TutorError) {
        settle()
        _state.update { ui ->
            val open = ui.open?.let { if (it.unit.key == unit.key) opened(unit, error = error) else opened(it.unit) }
            ui.copy(open = open, chapters = chapters(), spentUsd = kept.spentUsd, pending = null)
        }
        if (restore != null && draft.isBlank() && _state.value.open?.unit?.key == unit.key) draft = restore
    }

    private companion object {
        /** The model a request of this tutor names: what a failure that was billed is priced as. */
        const val CLOUD_MODEL_NAME = CloudModels.MAIN

        /** The language of the app: what the voice reads in when nothing says otherwise. */
        const val DEFAULT_LANGUAGE = "fr"

        /** How long the service keeps the pages of a chapter before it erases them by itself. */
        const val KEEP_DAYS = 30
    }
}

/** The original pages of a chapter cannot be given: the book's file is not on this phone, it cannot be cut, or the pages asked for are not the chapter's. */
private class PagesGone : Exception()

/** The name of a unit as the tutor is told it, and as a conclusion is filed under: its heading, or the headings it runs between. */
internal fun SocraticUnit.spokenTitle(): String =
    when {
        from.isNotBlank() && to.isNotBlank() -> "$from – $to"
        parts > 1 && title.isNotBlank() -> "$title ($part/$parts)"
        title.isNotBlank() -> title
        parent.isNotBlank() -> parent
        else -> ""
    }
