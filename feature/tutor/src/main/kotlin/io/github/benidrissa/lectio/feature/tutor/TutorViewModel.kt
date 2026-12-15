package io.github.benidrissa.lectio.feature.tutor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.benidrissa.lectio.model.AiPreference
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AiManager
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.tutor.Tutor
import io.github.benidrissa.lectio.tutor.TutorMessage
import io.github.benidrissa.lectio.tutor.TutorPassage
import io.github.benidrissa.lectio.tutor.TutorPassages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal enum class TutorPhase {
    LOADING,

    /** The document is gone from the library. */
    MISSING,

    /** The screen the tutor was opened on held no text. */
    NO_TEXT,

    /** No model can answer: no key with the agreement for the cloud model, and no model installed on the phone. */
    NEEDS_AI,
    READY,
}

/**
 * Where the talk starts when the tutor is opened on a question that was missed elsewhere in the app (Flux): the [question], and
 * what the person [given] as an answer, null when they said they did not know. The right answer is never handed over: the tutor
 * has the passage, and the person is the one who must find it.
 */
internal data class TutorOpening(val question: String, val given: String?) {
    companion object {
        /** Null when there is no question. Both texts are trimmed and kept short: they travel in a route, then in a message. */
        fun of(question: String?, given: String?): TutorOpening? {
            val asked = question?.trim()?.take(MAX_CHARS).orEmpty()
            if (asked.isEmpty()) return null
            return TutorOpening(asked, given?.trim()?.take(MAX_CHARS)?.takeIf { it.isNotEmpty() })
        }

        const val MAX_CHARS = 500
    }
}

/**
 * Why the last message got no answer. [message] is for the person to read; null means the app's general sentence. [kept] is true
 * when a message of the person was put back in the field: the screen then says so.
 */
internal data class TutorError(
    val message: String?,
    val needsSettings: Boolean,
    val kept: Boolean = true,
    /** For the Socratic tutor: the original pages of the chapter could not be given, and why. */
    val pages: PagesTrouble? = null,
)

/** Why the original pages of a chapter could not be given to the Socratic tutor. */
internal enum class PagesTrouble {
    /** A chapter that was starting: its pages could not be cut out of the book. It can start on the text alone. */
    NOT_CUT,

    /** A conversation held with pages that the service no longer keeps, on a phone that cannot send them again: the book's file is not there, or cannot be cut. */
    LOST,
}

internal data class TutorUi(
    val phase: TutorPhase = TutorPhase.LOADING,
    val passage: TutorPassage? = null,
    /** The missed question the tutor was opened on, if any: it is what the screen offers to start from. */
    val opening: TutorOpening? = null,
    val messages: List<TutorMessage> = emptyList(),
    /** Who answers while the phase is READY: the cloud model, or the model on the phone. The screen says which. */
    val engine: AiEngineKind? = null,
    /** True while the tutor is writing its answer. */
    val waiting: Boolean = false,
    val error: TutorError? = null,
    /** How many messages the reader may send in a conversation, and how many are left in this one. */
    val limit: Int = 0,
    val remaining: Int = 0,
) {
    val sent: Int get() = limit - remaining
    val over: Boolean get() = phase == TutorPhase.READY && remaining == 0 && !waiting
}

/**
 * A conversation with the tutor about the passage that was on screen ([firstBlock] to [lastBlock]). The conversation lives as long
 * as the screen: leaving it ends it, and nothing is stored.
 *
 * A message that gets no answer is taken back out of the conversation and put back in the field, so that the two sides always
 * take turns and the person can send it again, or change it.
 */
internal class TutorViewModel(
    private val documentId: String,
    private val firstBlock: Int,
    private val lastBlock: Int,
    private val documents: DocumentRepository,
    private val ai: AiManager,
    // The general choice « IA sur le téléphone uniquement » holds for the tutor too: nothing leaves the phone then.
    private val tutor: Tutor = Tutor(ai, phoneOnly = { ai.status.value.preference == AiPreference.LOCAL_ONLY }),
    opening: TutorOpening? = null,
    scopeOverride: CoroutineScope? = null,
) : ViewModel() {
    private val scope: CoroutineScope = scopeOverride ?: viewModelScope

    private val _state = MutableStateFlow(TutorUi(opening = opening, limit = tutor.limits.maxReaderMessages, remaining = tutor.limits.maxReaderMessages))
    val state: StateFlow<TutorUi> = _state.asStateFlow()

    /** What the person is writing. Compose state, so that the field never lags behind the keyboard. */
    var draft by mutableStateOf("")
        private set

    private var answering: Job? = null

    init {
        scope.launch { load() }
    }

    private suspend fun load() {
        val passage =
            try {
                val info = documents.get(documentId)
                if (info == null) null else TutorPassages.of(info.title, documents.content(documentId), firstBlock, lastBlock, tutor.limits.maxPassageChars)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The document is gone, or its text cannot be read: either way there is nothing to talk about.
                null
            }
        if (passage == null || passage.isBlank) {
            _state.update { it.copy(phase = if (passage == null) TutorPhase.MISSING else TutorPhase.NO_TEXT) }
            return
        }
        _state.update { it.copy(passage = passage) }
        // The key, the agreement or a model can come while the screen is open (the person went to the settings and came back), or go.
        ai.status.collect {
            val engine = tutor.engine()
            _state.update { it.copy(phase = if (engine != null) TutorPhase.READY else TutorPhase.NEEDS_AI, engine = engine) }
        }
    }

    fun onDraft(text: String) {
        draft = text.take(tutor.limits.maxMessageChars)
    }

    /** Sends what is in the field. */
    fun send() = send(draft)

    /** Sends [text] as the reader's message: what they wrote, or one of the two ways to start. */
    fun send(text: String) {
        val message = text.trim().take(tutor.limits.maxMessageChars)
        val now = _state.value
        val passage = now.passage
        if (message.isEmpty() || passage == null || now.phase != TutorPhase.READY || now.waiting || now.remaining == 0) return
        val messages = now.messages + TutorMessage(fromTutor = false, text = message)
        _state.update { it.copy(messages = messages, waiting = true, error = null, remaining = tutor.remaining(messages)) }
        draft = ""
        answering =
            scope.launch {
                try {
                    val reply = tutor.reply(passage, messages)
                    _state.update { it.copy(messages = messages + TutorMessage(fromTutor = true, text = reply.text), waiting = false) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: LlmException) {
                    failed(now.messages, message, TutorError(e.message, e.failure == LlmFailure.NOT_READY || e.failure == LlmFailure.UNAUTHORIZED))
                } catch (_: Exception) {
                    failed(now.messages, message, TutorError(null, needsSettings = false))
                }
            }
    }

    private fun failed(before: List<TutorMessage>, message: String, error: TutorError) {
        _state.update { it.copy(messages = before, waiting = false, error = error, remaining = tutor.remaining(before)) }
        if (draft.isBlank()) draft = message
    }

    /** Starts again on the same passage, with nothing said yet. */
    fun restart() {
        answering?.cancel()
        _state.update { it.copy(messages = emptyList(), waiting = false, error = null, remaining = it.limit) }
    }

    fun dismissError() = _state.update { it.copy(error = null) }
}
