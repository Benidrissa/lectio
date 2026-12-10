package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.text.TextRange
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.AudioAvailability
import io.github.benidrissa.lectio.model.CloudModel
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.DocumentTranslation
import io.github.benidrissa.lectio.model.Evidence
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.Skeleton
import io.github.benidrissa.lectio.model.TimeBudget
import io.github.benidrissa.lectio.model.TranslationAvailability
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.TranslationState
import io.github.benidrissa.lectio.model.VoiceReadiness
import io.github.benidrissa.lectio.model.WordMeaning

internal enum class ReaderPhase { LOADING, READY, UNAVAILABLE }

/** A passage of the text that answers one of the person's questions. Only the question is kept here, never its answer. */
internal data class AnswerMark(val questionId: Long, val block: Int, val range: TextRange, val question: String)

/** The sentence the voice is on. [sentence] is -1 when the voice reads the whole block (a heading, a caption). */
internal data class Spoken(val block: Int, val sentence: Int)

internal sealed interface ReaderSheet {
    data object Display : ReaderSheet

    data object Toc : ReaderSheet

    /** What is known of the skim mode: its evidence, its warning and a way to the sources. */
    data object SkimInfo : ReaderSheet

    /**
     * No natural voice is ready for the document; [readiness] tells which language is missing a voice, which languages have one,
     * and whether voices wait for a listen-and-accept or need a download.
     */
    data class NoVoice(val readiness: VoiceReadiness) : ReaderSheet {
        val availability: AudioAvailability get() = readiness.availability
    }

    data class Questions(val marks: List<AnswerMark>) : ReaderSheet

    /** Language of the document, how it is shown, what it has cost. */
    data object Translation : ReaderSheet

    /** The first use: key, consent and what is sent, in the reader. [then] is what the person was doing, to be done once it is saved. */
    data class TranslationSetup(
        val then: AfterSetup,
        /** A key is stored and only the agreement is missing: the sheet does not ask for the key again. */
        val agreementOnly: Boolean = false,
        /** The cloud is set up (key and agreement) but never confirmed for translation: only « Oui » is asked, nothing is typed. */
        val confirm: Boolean = false,
        /** The last « Enregistrer » did not work: the sheet stays open and says so. */
        val saveFailed: Boolean = false,
    ) : ReaderSheet

    /** The small sheet of a long press: the sentence, its translation, the word. The details are in [ReaderState.peek]. */
    data object Peek : ReaderSheet

    /** The sentences an AI chooses for the skim mode: the automatic mode, what a request would send, what it cost. See [ReaderState.keys]. */
    data object KeySentences : ReaderSheet
}

/** Where the request for the sentences of the page stands. */
internal enum class KeyPhase { IDLE, ASKING, DONE, FAILED }

/** What the last request for the sentences of a page gave, and what it used: the figures the person judges the idea on. */
internal data class KeyFigures(
    /** Paragraphs sent. */
    val asked: Int,
    /** Paragraphs the model gave a usable answer for. */
    val answered: Int,
    /** Paragraphs in which it chose something else than the first sentence alone. */
    val moved: Int,
    val millis: Long,
    /** US dollars; null when the service did not say what was used. */
    val costUsd: Double?,
    /** The model that answered, as the service names it. */
    val model: String,
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val thinkingTokens: Int? = null,
)

/**
 * What the reader knows of the sentences an AI chose for the skim mode. The choices are kept with the document, so a page is paid
 * for once; a request leaves when the person presses the button, or by itself as the reading advances once they turned [auto] on.
 */
internal data class KeySentencesUi(
    /** The sentences to put forward, by block: indices in the block, the main one first, two at most. */
    val picks: Map<Int, List<Int>> = emptyMap(),
    /** The blocks already sent, in this visit or an earlier one, answered or not: they are not sent a second time. */
    val asked: Set<Int> = emptySet(),
    /** The person's setting: in skim mode, ask without being asked, for the screen and a little ahead. */
    val auto: Boolean = false,
    /** The automatic requests wait for the person: this document's choices have cost one step more since they last said to carry on. */
    val paused: Boolean = false,
    /** The automatic requests stopped on a failure, and wait for the person or, when it was the network, for a moment. */
    val held: Boolean = false,
    /** False puts the first sentences back, to compare the two on the same page. */
    val shown: Boolean = true,
    val model: CloudModel = CloudModel.MAIN,
    val phase: KeyPhase = KeyPhase.IDLE,
    /** Whether the cloud model can answer (a key and the agreement), read when the sheet opens. Null before. */
    val ready: Boolean? = null,
    /** What a request would send now: paragraphs of the screen, and their words. */
    val offerBlocks: Int = 0,
    val offerWords: Int = 0,
    /** The screen holds more than one request takes: the offer is its beginning. */
    val offerCut: Boolean = false,
    val last: KeyFigures? = null,
    /** Why the last request failed, in words for the person. */
    val error: String? = null,
    /** The request that failed was billed all the same: its paragraphs count as sent and keep their first sentence. */
    val failedBilled: Boolean = false,
    /** What this document's choices have cost since the first one, and in how many requests: kept with the document. */
    val spentUsd: Double = 0.0,
    val requests: Int = 0,
) {
    /** The automatic mode is on and something keeps it from asking. */
    val stopped: Boolean get() = auto && (paused || held)

    /** The choices as the text draws them now. */
    val drawn: Map<Int, List<Int>> get() = if (shown) picks else emptyMap()

    /** An AI chooses, or has chosen, sentences in this document: what the skim puts forward may not be the first sentences. */
    val choosing: Boolean get() = auto || picks.isNotEmpty()
}

/** What to do once the engine is ready: show a display, or open the peek that a long press asked for. Both null: just carry on. */
internal data class AfterSetup(val display: TranslationDisplay? = null, val peek: PeekTarget? = null)

/** Where a long press landed: the block, the character offset in the text shown, and whether that text is the translation. */
internal data class PeekTarget(val block: Int, val offset: Int, val translated: Boolean)

internal sealed interface MeaningState {
    data object None : MeaningState

    data object Loading : MeaningState

    data class Done(val meaning: WordMeaning) : MeaningState

    data object Failed : MeaningState

    /** The document's spending stands at a step the person has not accepted: nothing is asked until they say so (« Continuer »). */
    data object Paused : MeaningState
}

/**
 * The long press: the source sentence under the finger and the word with its meaning. The translation of the sentence is not kept
 * here: it is read from the open session's view.
 */
internal data class Peek(
    val block: Int,
    /** The source sentence (index in the block), whatever the text the finger was on. */
    val sourceSentence: Int,
    val word: String?,
    val meaning: MeaningState = MeaningState.None,
    /** The language the meaning of [word] is written in ("fr" or "en"), to tag it for a screen reader. */
    val wordTarget: String? = null,
)

/** What the reader knows of the translation of this document. Nothing here is a translation: see [TranslationState.view]. */
internal data class TranslationUi(
    /** Stored per document by the translator: display, corrected language, cost. */
    val doc: DocumentTranslation = DocumentTranslation(),
    /** The state of the open session, or null while none is open. */
    val engine: TranslationState? = null,
    /** The translation was shown during this visit: the strip stays so that the person can come back to it. */
    val usedHere: Boolean = false,
    /** What the strip brings back from the original. */
    val lastShown: TranslationDisplay = TranslationDisplay.TRANSLATION,
    /** Read when the translation sheet opens. */
    val availability: TranslationAvailability? = null,
)

/** The phone's model is the one translating (no cloud provided, or the person's choice): quality clearly lower, a key can be added. */
internal val ReaderState.phoneTranslates: Boolean
    get() = (translation.engine?.engine ?: translation.availability?.engine) == AiEngineKind.LOCAL_MODEL

/** A short line shown for a few seconds at the bottom of the text. */
internal enum class ReaderNotice { MARK_HINT, NOTHING_TO_READ, AUDIO_FAILED, ZOOM_HINT, VOICE_WAITS_TRANSLATION }

/**
 * Asks the list to show [block]. With [exact] the block goes to the top of the screen (table of contents); otherwise the list only
 * moves when the block is not on screen yet (search results, the voice).
 */
internal data class ScrollRequest(val block: Int, val token: Long, val exact: Boolean)

internal data class SearchState(
    val query: String = "",
    val matches: List<SearchMatch> = emptyList(),
    /** Index in [matches] of the match in focus, or -1. */
    val current: Int = -1,
    val truncated: Boolean = false,
    val searching: Boolean = false,
    /** Changes each time the focus moves, so that the list scrolls again even to the same match. */
    val focusToken: Long = 0,
) {
    val byBlock: Map<Int, List<SearchMatch>> = matches.groupBy { it.block }
    val currentMatch: SearchMatch? get() = matches.getOrNull(current)
}

/** The blocks of the part this session works on, or null when it covers the whole document. */
internal val ReaderState.part: IntRange?
    get() = if (plan.hasPart) (plan.firstBlock ?: 0)..(plan.lastBlock ?: 0) else null

/** Everything the reader screen shows, kept by the view model so that a rotation loses nothing. */
internal data class ReaderState(
    val phase: ReaderPhase = ReaderPhase.LOADING,
    val document: DocumentInfo? = null,
    val content: DocumentContent? = null,
    /** The plan of the running session, or a plain one when the document is simply opened. */
    val plan: ReadingPlan = ReadingPlan(),
    /** The person chose "Continuer la lecture" at the end of the part: the end marker no longer asks. */
    val partContinued: Boolean = false,
    val skeleton: Skeleton? = null,
    /** The block to open the list on. */
    val initialBlock: Int = 0,
    val settings: AppSettings = AppSettings(),
    val skim: Boolean = false,
    /** Dimmed blocks that the person touched open; they stay open while the screen lives. */
    val revealed: Set<Int> = emptySet(),
    val coverage: Coverage = Coverage.EMPTY,
    /** Passages that answer a question, by block. */
    val marks: Map<Int, List<AnswerMark>> = emptyMap(),
    val budget: TimeBudget? = null,
    val timerHidden: Boolean = false,
    val skimEvidence: Evidence? = null,
    /** What the studies say of listening, shown where the voice is offered. */
    val listeningEvidence: Evidence? = null,
    /** The line "Ce mode retient l'essentiel, pas les détails." is on screen. */
    val skimWarning: Boolean = false,
    /** The voice is active for this document. */
    val audioActive: Boolean = false,
    val spoken: Spoken? = null,
    /** The list follows the spoken sentence until the person scrolls by hand. */
    val followVoice: Boolean = true,
    val followToken: Long = 0,
    val sheet: ReaderSheet? = null,
    val barsVisible: Boolean = true,
    val search: SearchState? = null,
    val scrollRequest: ScrollRequest? = null,
    val showOriginal: Boolean = false,
    val showPlayer: Boolean = false,
    val notice: ReaderNotice? = null,
    val noticeToken: Long = 0,
    val translation: TranslationUi = TranslationUi(),
    val peek: Peek? = null,
    /** The block whose picture is open in the viewer, or null. */
    val viewer: Int? = null,
    /** The sentences an AI chose for the skim mode, and the state of the sheet that asks for them. */
    val keys: KeySentencesUi = KeySentencesUi(),
    /** False when no AI is wired (a preview, some tests): the way to the sentences of the AI is not shown. */
    val keysOffered: Boolean = false,
)

/** The direction in which this document is translated, or null when its language is neither French nor English and nobody has said. */
internal val ReaderState.direction: TranslationDirection?
    get() = io.github.benidrissa.lectio.model.translationDirection(document?.language.orEmpty().substringBefore('-').lowercase(), translation.doc.sourceLanguage)

/** What the person chose for this document. */
internal val ReaderState.display: TranslationDisplay get() = translation.doc.display

/**
 * The direction the voice reads in: set only while the translation is what the person has chosen to see ([display], not
 * [shownDisplay]: opening the search shows the original for a moment and must not switch the voice). The voice follows the language
 * of the text on screen; with [TranslationDisplay.BOTH] the original is the text of reference and the voice reads it.
 */
internal val ReaderState.voiceDirection: TranslationDirection?
    get() = if (display == TranslationDisplay.TRANSLATION) direction else null

/**
 * What the text shows now: the original while the search is open (the search works on the original text), and when the direction is
 * not known (nothing can be translated, so nothing is drawn as waiting for a translation).
 */
internal val ReaderState.shownDisplay: TranslationDisplay
    get() = if (search != null || direction == null) TranslationDisplay.ORIGINAL else translation.doc.display
