package io.github.benidrissa.lectio.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.Serializable

/** The two ways the app translates. Other languages are not offered. */
@Serializable
enum class TranslationDirection(val source: String, val target: String) {
    FR_TO_EN("fr", "en"),
    EN_TO_FR("en", "fr"),
    ;

    companion object {
        /** The direction that takes text written in [language] (ISO 639-1) to the other language, or null for any other language. */
        fun from(language: String): TranslationDirection? = entries.firstOrNull { it.source == language }
    }
}

/** How the reader shows a translated document. */
@Serializable
enum class TranslationDisplay {
    /** The document as it was written. */
    ORIGINAL,

    /** The translation in place of the original text. */
    TRANSLATION,

    /** The original text, with its translation under each paragraph. */
    BOTH,
}

/** What the app remembers about the translation of one document. Kept with the document's translations, and deleted with them. */
@Serializable
data class DocumentTranslation(
    val display: TranslationDisplay = TranslationDisplay.ORIGINAL,
    /**
     * The person's correction of the language the document is written in ("fr" or "en"). Null trusts [DocumentInfo.language].
     * It only steers the translation: the document itself keeps the language found at import.
     */
    val sourceLanguage: String? = null,
    /**
     * What translating this document through the cloud has cost so far, in US dollars, added up from the tokens the service
     * reported. An estimate: only the service's own invoice is exact.
     */
    val spentUsd: Double = 0.0,
)

/**
 * The direction in which a document written in [documentLanguage] is translated, [correction] being the person's own word on its
 * language ([DocumentTranslation.sourceLanguage]). Null when neither says French or English: the person has to be asked.
 */
fun translationDirection(documentLanguage: String, correction: String? = null): TranslationDirection? =
    TranslationDirection.from(correction ?: documentLanguage)

/** Where a translated block comes from. */
@Serializable
enum class TranslatedOrigin {
    /** A model wrote it. */
    MODEL,

    /** Left as it is on purpose: code, a formula, a reference, a number, text already in the target language. */
    KEPT,
}

@Serializable
enum class TranslationFlag {
    /** The model could not be matched sentence by sentence: the whole block is one translated sentence. */
    BLOCK_LEVEL,

    /** The sentences were matched by counting them in a text the model did not mark (the small model). Probably right, not certain. */
    ALIGNMENT_GUESSED,

    /** Some sentences are left in the source language: the model declined them, or every attempt came back wrong. */
    PARTIAL,

    /** A check still failed after a second attempt (digits that differ from the source, say) and the text was kept: to be read with care. */
    UNVERIFIED,
}

/**
 * The translation of one block, written like a block so that the reader, the skim mode and the voice can use it as they use the
 * source: [text] and [sentenceStarts] replace the source's.
 *
 * A natural translation sometimes merges two source sentences into one or splits one into two. So the translation is cut into
 * sentences **of the translation**, and [sentenceMap] says, for each source sentence, which of them carries it. When two source
 * sentences were merged, they map to the same one; a source sentence that became two sentences stays inside one entry of
 * [sentenceStarts]. Nothing is ever empty, and nothing is invented to make the counts match.
 */
@Serializable
data class TranslatedBlock(
    /** Index of the block in the source document. */
    val block: Int,
    val text: String,
    /** Offsets in [text] where each translated sentence starts, in order. The first is 0. */
    val sentenceStarts: List<Int>,
    /** For each source sentence, the index in [sentenceStarts] of the translated sentence that carries it. Never decreases. */
    val sentenceMap: List<Int>,
    val origin: TranslatedOrigin = TranslatedOrigin.MODEL,
    val flags: Set<TranslationFlag> = emptySet(),
    /** Who wrote it: [AiEngineKind.CLOUD] or [AiEngineKind.LOCAL_MODEL]. Blocks kept as they are carry the engine that was chosen. */
    val engine: AiEngineKind = AiEngineKind.CLOUD,
    /** The model that answered, as the service reported it. Empty for kept blocks. */
    val model: String = "",
    /** Epoch milliseconds. */
    val translatedAt: Long = 0,
)

/** The index of the translated sentence that carries source sentence [sourceSentence]. */
fun TranslatedBlock.targetSentence(sourceSentence: Int): Int =
    sentenceMap.getOrElse(sourceSentence.coerceAtLeast(0)) { sentenceMap.lastOrNull() ?: 0 }.coerceIn(0, maxOf(0, sentenceStarts.lastIndex))

/** The first source sentence that translated sentence [targetSentence] carries. */
fun TranslatedBlock.firstSourceSentence(targetSentence: Int): Int = sentenceMap.indexOfFirst { it >= targetSentence }.coerceAtLeast(0)

/** The character range of translated sentence [i] in [TranslatedBlock.text], end exclusive. */
fun TranslatedBlock.sentenceBounds(i: Int): Pair<Int, Int> {
    val start = sentenceStarts[i]
    val end = if (i + 1 < sentenceStarts.size) sentenceStarts[i + 1] else text.length
    return start to end
}

/** The block as every other part of the app reads it: same index, kind, level, section, page and picture, with the translated text. */
fun TranslatedBlock.asBlock(source: Block): Block = source.copy(text = text, sentenceStarts = sentenceStarts, spans = clipSpansIn(text, source))

/**
 * The pieces of the original page of [source] placed in its translation: a translator keeps the sign of each ([CLIP_MARK]) where
 * the formula belongs in the new sentence. When the signs kept are not as many as the pieces, none is placed and the signs stay
 * signs: a formula shown at the wrong place would be worse than one not shown.
 */
private fun clipSpansIn(translated: String, source: Block): List<TextSpan> {
    val clips = source.clips
    if (clips.isEmpty()) return emptyList()
    val spans = ArrayList<TextSpan>(clips.size)
    var from = translated.indexOf(CLIP_MARK)
    while (from >= 0) {
        val clip = clips.getOrNull(spans.size) ?: return emptyList()
        spans.add(TextSpan(from, from + CLIP_MARK.length, SpanKind.CLIP, clip = clip.clip))
        from = translated.indexOf(CLIP_MARK, from + CLIP_MARK.length)
    }
    return if (spans.size == clips.size) spans else emptyList()
}

/**
 * The document with each translated block put in place of its source block, and the titles of sections taken from their translated
 * headings. Blocks that are not translated yet stay as they are. The result has the same shape as [this] (same block and section
 * indices), so [Coach.skeleton], [Coach.speech] and the reader work on it unchanged. Give the voice the target language.
 */
fun DocumentContent.withTranslation(translated: (Int) -> TranslatedBlock?): DocumentContent {
    val blocks2 = blocks.map { block -> translated(block.index)?.asBlock(block) ?: block }
    val sections2 =
        sections.map { section ->
            val heading = blocks.getOrNull(section.firstBlock)
            val title = if (heading != null && heading.kind == BlockKind.HEADING) translated(heading.index)?.text else null
            if (title.isNullOrBlank()) section else section.copy(title = title)
        }
    return DocumentContent(blocks2, sections2)
}

/** What stops the translation, and what the person can do about it. The words shown come from `:core:ui`. */
enum class TranslationProblem {
    /** No cloud key and agreement, and no model on the phone. */
    NO_ENGINE,

    /** The service refused the key. */
    KEY_REFUSED,

    /** The account has a billing problem. */
    BILLING,

    /**
     * No network. What is already translated stays readable, and the work resumes by itself when the network is back. The model on
     * the phone never takes over silently: see [TranslationSession.continueOnPhone].
     */
    OFFLINE,

    /** The service asks for fewer requests. The work resumes by itself, slowly. */
    RATE_LIMITED,

    /** The service is overloaded or failing. The work resumes by itself. See also [TranslationSession.continueOnPhone]. */
    SERVICE_BUSY,

    /** The model on the phone ran out of memory. */
    OUT_OF_MEMORY,

    /**
     * The cloud translations of this document have cost one more step ([TranslationSettings.spendingStepUsd]): the work waits for the
     * person's word. [TranslationSession.resume] carries on until the next step. Until then [Translator.lookup] also fails with this
     * problem for a word that is not remembered: nothing is spent past a step the person has not accepted.
     */
    SPENDING_PAUSE,

    /**
     * Most of what was to be translated is already written in the target language: the language of the document is probably wrong.
     * Nothing more is sent until the person corrects it ([Translator.setSourceLanguage]) or says to carry on
     * ([TranslationSession.resume]).
     */
    SAME_LANGUAGE,

    /** Too many answers failed the checks in a row: something is wrong with this text or this direction, and the work stopped before spending more. */
    QUALITY,

    /** The cloud agreement was withdrawn while the work was running. */
    CONSENT_WITHDRAWN,
}

/** Why one block has no translation. */
enum class TranslationFailure {
    /** The model declined to translate the passage. */
    REFUSED,

    /** Every attempt came back wrong (wrong language, text missing, text copied): the source is shown. */
    CHECKS_FAILED,
}

/** Which translated blocks exist right now. Cheap to read: a lookup by block, no copy. */
interface TranslationView {
    /** Grows with every change. The reader recomposes the blocks on screen when it changes. */
    val revision: Long

    operator fun get(block: Int): TranslatedBlock?

    /** Why [block] has no translation after every attempt, or null. */
    fun failure(block: Int): TranslationFailure?
}

enum class TranslationPhase {
    /** Nothing to do: everything asked for is translated. */
    IDLE,

    /** Requests are on their way. */
    WORKING,

    /** Waiting before trying again (network, rate limit, busy service). */
    WAITING,

    /** Stopped. [TranslationState.problem] says why and what to do. */
    STOPPED,
}

data class TranslationState(
    val view: TranslationView,
    val phase: TranslationPhase = TranslationPhase.IDLE,
    /** Who is translating now, or the last one that did. */
    val engine: AiEngineKind? = null,
    val problem: TranslationProblem? = null,
    /** Blocks waiting for an answer, in flight included. */
    val pendingBlocks: Int = 0,
    /** What the cloud translations of this document have cost so far, in US dollars ([DocumentTranslation.spentUsd]). An estimate. */
    val spentUsd: Double = 0.0,
    /** The spending at which the work will next pause and ask ([TranslationProblem.SPENDING_PAUSE]), in US dollars. */
    val pauseAtUsd: Double = 0.0,
)

/** Translation of one document in one direction, for as long as its screen is open. */
interface TranslationSession : AutoCloseable {
    val state: StateFlow<TranslationState>

    /**
     * Tells which blocks are on screen while a translation is shown. The translation follows the reading and never runs ahead of
     * it by more than a few pages, so that no text is paid for and then left unread:
     * - nothing is sent while the screen is moving: the blocks on screen are asked for once they have stayed there for about half
     *   a second, so a reader who scrolls through pays nothing;
     * - then, when [TranslationSettings.readAhead] is on, the text just after the screen is translated ahead of the reader, about
     *   1 200 words (three or four pages) and no more;
     * - work still queued for places the reader has left is dropped; a request already sent is not cancelled (it is small, paid
     *   for, and its answer is kept); nothing behind the reader is translated;
     * - each time the document's cloud spending passes a step ([TranslationSettings.spendingStepUsd]) the work pauses with
     *   [TranslationProblem.SPENDING_PAUSE].
     *
     * There is no translation of a whole document or chapter, on purpose. Call this only while the person looks at a translation
     * ([TranslationDisplay.TRANSLATION] or [TranslationDisplay.BOTH]): showing the original costs nothing.
     */
    fun follow(firstVisible: Int, lastVisible: Int)

    /**
     * Translates [block] alone, now, without reading ahead: the person asked to see this one passage in the other language while the
     * original is shown. Its translation appears in [TranslationState.view].
     */
    fun translateBlock(block: Int)

    /**
     * Tells which titles the table of contents shows, while it is open and a translation is shown: [headings] are the heading blocks
     * of the lines on screen (and of the few that follow them), in the order of the list. As for [follow], nothing is asked for while
     * the list is moving, and only these titles are translated, together when they fit one request: those the person scrolled past
     * and that are not sent yet are dropped, and the table of a whole book is never translated for having been opened. An empty list
     * says that the table is closed. Blocks that are not headings are ignored.
     *
     * A title translated here is the translation of its heading in the text, and the other way round ([TranslationState.view]):
     * neither is paid for twice.
     */
    fun followTitles(headings: List<Int>) {}

    /**
     * The text is no longer in front of the person: the search, another view covers it, or the app left the screen. Work that is not
     * sent yet is dropped, the titles of [followTitles] included, and nothing more is asked for until the next [follow] or
     * [followTitles]; a request already sent finishes and is kept. Unlike [pause] it needs no [resume], and it accepts nothing on the
     * person's behalf.
     */
    fun rest() {}

    /** Stops the work: nothing more is sent until [resume]. Answers already received are kept. */
    fun pause()

    /**
     * Carries on after [pause] or after a stop that the person has dealt with: a new key, a spending pause they accepted, a
     * language they confirmed.
     */
    fun resume()

    /**
     * From now on and until this session is closed, the model on the phone translates instead of the cloud. The cloud never gives way
     * to it silently: the screen offers it when the network or the service fails ([TranslationProblem.OFFLINE],
     * [TranslationProblem.SERVICE_BUSY]) and a model is installed ([TranslationAvailability.localReady]), and the person chooses.
     */
    fun continueOnPhone()

    /** Translates [block] again, ignoring what is stored (the person found it wrong). Costs one request. */
    fun retranslate(block: Int)

    /**
     * Ends the session: nothing more is sent. A request already sent to the cloud is allowed to finish, its answer is stored and its
     * cost counted, so that what has been paid for is not lost; a request to the phone's model is simply dropped.
     */
    override fun close()
}

/** Who would translate now, and what is missing when it is not the best model. */
data class TranslationAvailability(
    /**
     * The cloud model when the key and the agreement are there. When nothing is provided for the cloud (no key, or no agreement),
     * or when the person chose it ([TranslationSettings.phoneOnly]), the model on the phone if one is installed. Else null. The
     * phone's model never replaces a cloud that is set up and fails: the screen offers it ([TranslationSession.continueOnPhone]).
     */
    val engine: AiEngineKind?,
    val cloudReady: Boolean,
    val localReady: Boolean,
    val hint: TranslationHint,
)

enum class TranslationHint {
    NONE,

    /** The cloud would translate better: a key is missing. */
    ADD_CLOUD_KEY,

    /** The cloud would translate better: the person has not agreed to send text. */
    GIVE_CONSENT,

    /** No engine at all: a model on the phone could be installed. */
    INSTALL_LOCAL_MODEL,
}

/** A word or a short selection, with its sentence. */
data class LookupRequest(
    val direction: TranslationDirection,
    /** The word or the few words the person touched, as written in the document. */
    val selection: String,
    /** The sentence that holds it, in the source language. */
    val sentence: String,
    /** Title of the section, for context. Optional. */
    val section: String? = null,
    /** The document the selection was touched in: what the lookup costs is added to that document's spending. Null: not counted. */
    val documentId: String? = null,
)

data class OtherMeaning(val translation: String, /** A few words that tell this meaning apart. */ val gloss: String?)

data class WordMeaning(
    /** What the selection means in this sentence, in the target language. */
    val translation: String,
    /** A few words in French on the sense used here, or null when it is obvious. */
    val sense: String?,
    /** At most two other common meanings. */
    val others: List<OtherMeaning>,
    val engine: AiEngineKind,
    val model: String,
)

class TranslationException(val problem: TranslationProblem, message: String? = null, cause: Throwable? = null) : Exception(message, cause)

/**
 * Translation between French and English with a language model: the cloud model first (the person's own key and agreement), the
 * model on the phone only when the person chose it. Implemented in `:core:translate`.
 */
interface Translator {
    /** Who would translate now. Cheap. */
    suspend fun availability(): TranslationAvailability

    /** What is remembered for [documentId]: how its translation is shown, its corrected language, what it has cost. */
    fun document(documentId: String): Flow<DocumentTranslation>

    /** Remembers how the person reads [documentId]. Reopening the document shows it the same way. */
    suspend fun setDisplay(documentId: String, display: TranslationDisplay)

    /** The person corrects the language [documentId] is written in ("fr" or "en"); null goes back to the language found at import. */
    suspend fun setSourceLanguage(documentId: String, language: String?)

    /** Opens the translation of a document. Cheap: nothing is sent until the session is told what is on screen. Close it when the screen goes. */
    fun open(documentId: String, direction: TranslationDirection): TranslationSession

    /** The meaning of a word in its sentence. One short request; fails with [TranslationException]. */
    suspend fun lookup(request: LookupRequest): Result<WordMeaning>

    /** Bytes that stored translations take on the phone. */
    suspend fun storedBytes(): Long

    /** Forgets the stored translations of one document, or of all of them. The translations of a deleted document go with it. */
    suspend fun clear(documentId: String? = null)
}

/** What the graph answers until `:core:translate` is wired: nobody can translate. */
object UnavailableTranslator : Translator {
    private val none = TranslationAvailability(null, cloudReady = false, localReady = false, hint = TranslationHint.INSTALL_LOCAL_MODEL)

    override suspend fun availability() = none

    override fun document(documentId: String): Flow<DocumentTranslation> = flowOf(DocumentTranslation())

    override suspend fun setDisplay(documentId: String, display: TranslationDisplay) = Unit

    override suspend fun setSourceLanguage(documentId: String, language: String?) = Unit

    override fun open(documentId: String, direction: TranslationDirection): TranslationSession =
        object : TranslationSession {
            private val empty =
                object : TranslationView {
                    override val revision = 0L

                    override fun get(block: Int): TranslatedBlock? = null

                    override fun failure(block: Int): TranslationFailure? = null
                }
            override val state: StateFlow<TranslationState> = MutableStateFlow(TranslationState(empty, TranslationPhase.STOPPED, null, TranslationProblem.NO_ENGINE))

            override fun follow(firstVisible: Int, lastVisible: Int) = Unit

            override fun translateBlock(block: Int) = Unit

            override fun pause() = Unit

            override fun resume() = Unit

            override fun continueOnPhone() = Unit

            override fun retranslate(block: Int) = Unit

            override fun close() = Unit
        }

    override suspend fun lookup(request: LookupRequest): Result<WordMeaning> = Result.failure(TranslationException(TranslationProblem.NO_ENGINE))

    override suspend fun storedBytes(): Long = 0

    override suspend fun clear(documentId: String?) = Unit
}

@Serializable
enum class EnglishVariant { BRITISH, AMERICAN }

/** The few choices the person has about translation. Everything else (effort, context, checks) is not a setting on purpose. */
@Serializable
data class TranslationSettings(
    /** True: the text never goes to the cloud for translation, the model on the phone does it (slower, weaker). */
    val phoneOnly: Boolean = false,
    /**
     * Translate a few pages after the screen while the person reads, so that the translation is there when they arrive. Off: only
     * what is on screen is translated, which spends the least and makes each new screen wait. See [TranslationSession.follow].
     */
    val readAhead: Boolean = true,
    /** Spelling of the English that a translation from French produces. */
    val english: EnglishVariant = EnglishVariant.BRITISH,
    /**
     * The cloud translation of a document pauses and asks each time it has cost this many US dollars more
     * ([TranslationProblem.SPENDING_PAUSE]). One of [SPENDING_STEPS].
     */
    val spendingStepUsd: Int = 2,
) {
    companion object {
        val SPENDING_STEPS: List<Int> = listOf(1, 2, 5, 20)
    }
}
