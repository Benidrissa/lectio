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
import io.github.benidrissa.lectio.model.DocumentPictures
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.DocumentSocratic
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.NoChapterPages
import io.github.benidrissa.lectio.model.NoSocraticPictures
import io.github.benidrissa.lectio.model.SocraticChapter
import io.github.benidrissa.lectio.model.SocraticPages
import io.github.benidrissa.lectio.model.SocraticPictureStore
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
    /** The picture that will go with the next message, as a file to show; null when none is waiting. */
    val draftPicture: String? = null,
    /** How many pictures the reader may still join to their answers in this chapter. */
    val picturesLeft: Int = 0,
    /** True when what the person chose could not be read as a picture, or could not be kept. */
    val pictureProblem: Boolean = false,
    /** True while a picture of the reader is on its way to the service. */
    val sendingPicture: Boolean = false,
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
    /** Where the pictures the reader joins to an answer are kept. */
    private val pictures: SocraticPictureStore = NoSocraticPictures,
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

    /** What is known of the pictures joined to the answers of this document: above all, the name of each one's deposit. */
    private var known = DocumentPictures()

    /** The picture waiting to go with the next message, by chapter. */
    private val draftPictures = HashMap<String, DraftPicture>()

    /** The chapter where a chosen picture could not be read, and the one whose picture is on its way to the service. */
    private var pictureProblemKey: String? = null
    private var sendingPictureKey: String? = null

    /** The picture of the message that is leaving, while it has no reference yet: what its bubble shows meanwhile. */
    private var leavingPicture: String? = null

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
        // A picture kept for a message that never left (the screen was closed, the app stopped) is let go of here, a day later.
        try {
            pictures.prune(documentId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The pictures stay as they are for this visit.
        }
        known = picturesKnown()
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
            draftPicture = draftPictures[unit.key]?.file?.path,
            picturesLeft = if (chapter != null && !chapter.done) tutor.remainingPictures(turns) else 0,
            pictureProblem = pictureProblemKey == unit.key,
            sendingPicture = sendingPictureKey == unit.key,
        )
    }

    /** What the store knows of the pictures; nothing when it cannot be read. */
    private suspend fun picturesKnown(): DocumentPictures =
        try {
            pictures.read(documentId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            DocumentPictures()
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
        turns.mapIndexedNotNull { index, turn ->
            when (turn.speaker) {
                SocraticSpeaker.APP -> null
                SocraticSpeaker.READER -> {
                    // The picture is the file kept under the reference the app wrote under the message; on a device it has not reached yet, the message says so.
                    val file = turn.picture?.let { pictures.file(documentId, it) }
                    // The message that is leaving shows its picture from the first moment, before it has a reference.
                    val leaving = leavingPicture?.takeIf { file == null && index == turns.lastIndex }
                    TutorMessage(fromTutor = false, text = turn.text, picture = file?.takeIf { it.isFile }?.path ?: leaving, pictureMissing = file != null && !file.isFile)
                }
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

    /**
     * The person chose a picture to join to their next message: a photo just taken, a picture of the phone, a drawing just made.
     * [source] is its address; [temporary] is the file behind it when the screen wrote it itself, deleted once it has been read.
     * Nothing is sent: the picture waits beside the field, and replaces the one that was waiting there.
     */
    fun attach(source: String, temporary: File? = null) {
        val open = _state.value.open
        if (open == null || open.status != ChapterStatus.STARTED || open.picturesLeft <= 0 || open.waiting) {
            temporary?.delete()
            return
        }
        val key = open.unit.key
        scope.launch {
            val prepared =
                try {
                    pictures.prepare(source)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } finally {
                    temporary?.delete()
                }
            if (prepared == null) {
                pictureProblemKey = key
            } else {
                pictureProblemKey = null
                discard(draftPictures.put(key, DraftPicture.Prepared(prepared)))
            }
            refresh()
        }
    }

    /** The person takes back the picture that was waiting beside the field. */
    fun detach() {
        val key = _state.value.open?.unit?.key ?: return
        val waiting = draftPictures.remove(key) ?: return
        refresh()
        scope.launch { discard(waiting) }
    }

    fun dismissPictureNotice() {
        pictureProblemKey = null
        refresh()
    }

    /** Lets go of a picture that will not be sent: its file, and what was kept of it. */
    private suspend fun discard(waiting: DraftPicture?) {
        when (waiting) {
            null -> Unit
            is DraftPicture.Prepared -> waiting.file.delete()
            is DraftPicture.Kept -> withContext(NonCancellable) { pictures.remove(documentId, listOf(waiting.reference)) }
        }
    }

    /** Sends what is in the field, with the picture waiting beside it when there is one: a picture alone is a message too. */
    fun send() {
        val open = sendable() ?: return
        val message = draft.trim().take(tutor.limits.maxMessageChars)
        val picture = draftPictures[open.unit.key]
        if ((message.isEmpty() && picture == null) || open.status != ChapterStatus.STARTED) return
        val chapter = chapterOf(open.unit) ?: return
        val turns = chapter.turns
        if (tutor.remaining(turns) == 0) return
        quiet()
        draft = ""
        draftPictures.remove(open.unit.key)
        pictureProblemKey = null
        // A picture that is only prepared has no reference yet: it gets one when it is kept, just before the message leaves.
        val turn = tutor.readerTurn(message, turns, (picture as? DraftPicture.Kept)?.reference)
        // The last message a chapter allows asks the tutor to conclude: its answer closes the chapter, with or without the mark.
        ask(open.unit, turns, turn, restore = message, closing = tutor.remaining(turns + turn) == 0, pages = chapter.pages, picture = picture)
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
            var joined = emptyList<String>()
            save { all ->
                val previous = all.chapters[open.unit.key]
                joined = Socratic.pictures(previous?.turns.orEmpty())
                val emptied = SocraticChapter(updatedAt = now(), spentUsd = previous?.spentUsd ?: 0.0, requests = previous?.requests ?: 0, pages = previous?.pages)
                all.copy(chapters = all.chapters + (open.unit.key to emptied))
            }
            // The pictures joined to the answers go with the conversation, and the one that was waiting too.
            discard(draftPictures.remove(open.unit.key))
            pictureProblemKey = null
            if (joined.isNotEmpty()) {
                withContext(NonCancellable) { pictures.remove(documentId, joined) }
                known = picturesKnown()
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

    /**
     * The deposits of the pictures joined in [turns], by reference: what the tutor is shown with each message. A picture already
     * deposited and still held is named again; one the service no longer holds is deposited again from its file; one that is
     * not on this device is left out, and its message still says that a picture was joined.
     */
    private suspend fun picturesOf(unit: SocraticUnit, turns: List<SocraticTurn>): Map<String, String> {
        val references = Socratic.pictures(turns)
        if (references.isEmpty()) return emptyMap()
        // Never the cloud when the person chose the phone alone, for a picture no more than for a message.
        if (tutor.phoneOnlyChosen()) throw LlmException(LlmFailure.NOT_READY)
        known = picturesKnown()
        val deposits = LinkedHashMap<String, String>()
        for (reference in references) {
            val named = known.pictures[reference]?.fileId.orEmpty()
            if (named.isNotBlank() && (named in verified || files.holds(named))) {
                verified.add(named)
                deposits[reference] = named
                continue
            }
            val file = pictures.file(documentId, reference)
            if (!file.isFile) continue
            sendingPictureKey = unit.key
            refresh()
            try {
                val id = files.deposit(file, PICTURE_NAME, KEEP_DAYS, CloudFiles.JPEG)
                verified.add(id)
                withContext(NonCancellable) {
                    pictures.deposited(documentId, reference, id)
                    known = picturesKnown()
                }
                deposits[reference] = id
            } finally {
                sendingPictureKey = null
                refresh()
            }
        }
        return deposits
    }

    private fun ask(
        unit: SocraticUnit,
        before: List<SocraticTurn>,
        turn: SocraticTurn,
        restore: String?,
        closing: Boolean = false,
        pages: SocraticPages? = null,
        picture: DraftPicture? = null,
    ) {
        val session = session(unit)
        var sent = before + turn
        pendingKey = unit.key
        pendingTurns = sent
        leavingPicture = (picture as? DraftPicture.Prepared)?.file?.path
        _state.update { ui -> ui.copy(open = if (ui.open?.unit?.key == unit.key) opened(unit) else ui.open, pending = unit.key) }
        answering =
            scope.launch {
                var given: SocraticPages? = null
                // The reference of the picture that goes with this message, once it is kept with the document.
                var joined: String? = (picture as? DraftPicture.Kept)?.reference
                try {
                    if (picture is DraftPicture.Kept) {
                        // It has waited beside the field since a try that failed: it must still be there, and is in use again.
                        if (!picture.file.isFile) throw PictureLost()
                        pictures.touch(documentId, picture.reference)
                    }
                    if (picture is DraftPicture.Prepared) {
                        // Kept with the document before anything leaves: the message that carries it names it.
                        joined = withContext(NonCancellable) { pictures.keep(documentId, picture.file) }
                        if (leavingPicture == (picture as? DraftPicture.Prepared)?.file?.path) leavingPicture = null
                        if (joined == null) throw PictureLost()
                        sent = before + tutor.readerTurn(turn.text, before, joined)
                        pendingTurns = sent
                        refresh()
                    }
                    // The pages first, when the conversation is held with them; then the pictures of the reader's answers.
                    given = pages?.let { deposited(unit, it) }
                    val seen = picturesOf(unit, sent)
                    val reply = tutor.reply(session, sent, given, seen)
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
                    // The message was never part of the conversation (the chapter was started again, the screen closed): the picture
                    // kept for it is not left behind, whether it was kept just now or for an earlier try.
                    if (leavingPicture == (picture as? DraftPicture.Prepared)?.file?.path) leavingPicture = null
                    joined?.let { withContext(NonCancellable) { pictures.remove(documentId, listOf(it)) } }
                    throw e
                } catch (_: PictureLost) {
                    if (leavingPicture == (picture as? DraftPicture.Prepared)?.file?.path) leavingPicture = null
                    pictureProblemKey = unit.key
                    failed(unit, restore, TutorError(null, needsSettings = false, kept = restore != null))
                } catch (_: PagesGone) {
                    // The chapter can be worked on the text alone, now or once started again: the choice is turned off for the
                    // person to see, and stays theirs to turn back on.
                    pagesChoice[unit.key] = false
                    // The picture of the message goes back beside the field with it.
                    joined?.let { draftPictures[unit.key] = DraftPicture.Kept(it, pictures.file(documentId, it)) }
                    val trouble = if (before.isEmpty()) PagesTrouble.NOT_CUT else PagesTrouble.LOST
                    failed(unit, restore, TutorError(null, needsSettings = false, kept = restore != null, pages = trouble))
                } catch (e: LlmException) {
                    // The service may have refused a deposit it was named (erased since, another key): each is asked about again.
                    verified.clear()
                    // The picture goes back beside the field with the message, to be sent again or taken back.
                    joined?.let { draftPictures[unit.key] = DraftPicture.Kept(it, pictures.file(documentId, it)) }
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
                    verified.clear()
                    joined?.let { draftPictures[unit.key] = DraftPicture.Kept(it, pictures.file(documentId, it)) }
                    failed(unit, restore, TutorError(null, needsSettings = false, kept = restore != null))
                } finally {
                    // Only this message's: a chapter started again may already have another message leaving.
                    if (leavingPicture == (picture as? DraftPicture.Prepared)?.file?.path) leavingPicture = null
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
        // A picture that was waiting beside the field does not stay in the cache; one already kept with the document for a
        // message that got no answer is let go of by the next visit, since no message refers to it.
        for (waiting in draftPictures.values) if (waiting is DraftPicture.Prepared) waiting.file.delete()
        draftPictures.clear()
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

        /** How long the service keeps the pages of a chapter, and a picture of the reader, before it erases them by itself. */
        const val KEEP_DAYS = 30

        /** What a picture of the reader is called at the service: nothing of the book, nothing of the person. */
        const val PICTURE_NAME = "reponse.jpg"
    }
}

/** A picture that waits beside the field to go with the next message. */
internal sealed interface DraftPicture {
    val file: File

    /** Just chosen: reduced and waiting in a temporary file. */
    class Prepared(override val file: File) : DraftPicture

    /** Already kept with the document, under [reference], for a message that got no answer. */
    class Kept(val reference: String, override val file: File) : DraftPicture
}

/** The picture of a message could not be kept with the document: the message does not leave. */
private class PictureLost : Exception()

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
