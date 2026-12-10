package io.github.benidrissa.lectio.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

enum class SpeechKind {
    TEXT,
    HEADING,
    CAPTION,

    /** A short sound between sections (audio skim). [SpeechItem.text] is empty. */
    SECTION_CUE,

    /** A spoken notice such as "formule, voir l'écran". */
    NOTICE,
}

/** One thing the voice says: usually one sentence. [sentence] is -1 when the item is not one sentence of the block. */
data class SpeechItem(val block: Int, val sentence: Int, val text: String, val kind: SpeechKind = SpeechKind.TEXT)

/** What a [SpeechSource] answers for one item of a request. */
sealed interface SpeechAnswer {
    /**
     * Say [spoken]. [shown] is the same text as it is written, for the screen that shows what the voice says. [sentence] is the
     * sentence of the item's block that is being said, when it is not the one the item names (the skim, where an AI chose another
     * sentence than the first): the highlight goes there.
     */
    data class Say(val spoken: String, val shown: String = spoken, val sentence: Int? = null) : SpeechAnswer

    /** Say the item as the request holds it: the source has nothing else to give for it. */
    data object AsIs : SpeechAnswer

    /** Nothing to say for this item: its text went with an earlier one (two sentences that a translation made into one). */
    data object Skip : SpeechAnswer

    /**
     * The text cannot be had without the person (a translation that waits for them). The voice says what it already holds, then
     * the request ends with [AudioError.TRANSLATION_STOPPED]; playing again asks for this item once more.
     */
    data object Stop : SpeechAnswer
}

/**
 * Gives the text of the items of a request one at a time, shortly before each is said, when it is not known at the start: a
 * translation that is made as the listening advances, or the sentences that the skim puts forward, which an AI may still be
 * choosing. The items keep the block and sentence numbers of the document, so the highlight, a touch on a sentence and the
 * position work as they do without it; only what is said changes.
 *
 * The player asks for one item at a time, in order from where it plays, and no more than about a minute ahead of the listener. It
 * never asks for the whole request ([AudioController.prepareAll] does nothing then). When what the source would give has changed
 * for sentences that are made but not said yet, [AudioController.refreshAhead] has them asked for again.
 */
interface SpeechSource {
    /** True when what it gives is a translation of the document: the screen then shows [AudioState.text], never the document's own sentence. */
    val translates: Boolean get() = true

    /**
     * The text of item [index] of the request, [item] being that item. May take as long as the text takes to exist: the player
     * shows [AudioStatus.BUFFERING] if the listener gets there first. Must end by itself, with [SpeechAnswer.Stop] when the text
     * will not come.
     */
    suspend fun textFor(index: Int, item: SpeechItem): SpeechAnswer

    /** The request is over (ended, stopped, failed or replaced): what was held for it is let go. It may be asked again afterwards. */
    fun release() {}
}

data class AudioRequest(
    val documentId: String,
    val title: String,
    /** ISO 639-1 language of what is said, to choose the voice: the language of [items], or of what [source] gives. */
    val language: String,
    val items: List<SpeechItem>,
    val startIndex: Int = 0,
    /** True for the audio skim: only the skeleton is in [items]. */
    val skim: Boolean = false,
    /** When set, the text of each item is asked from it instead of being taken from [items] (see [SpeechSource]). */
    val source: SpeechSource? = null,
)

enum class AudioStatus { IDLE, PREPARING, PLAYING, PAUSED, BUFFERING, ENDED, ERROR }

enum class AudioError {
    /** No natural voice is ready for the language. Audio stays off: the app never falls back to a robotic voice. */
    NO_VOICE,
    VOICE_FAILED,
    STORAGE_FULL,

    /**
     * The voice reads a translation and the rest could not be translated without the person (a spending pause, a key, no
     * network for too long). It stopped after the last translated sentence; the reader says what the translation waits for.
     */
    TRANSLATION_STOPPED,
    OTHER,
}

data class AudioState(
    val status: AudioStatus = AudioStatus.IDLE,
    val documentId: String? = null,
    val title: String = "",
    /** Index of the item being spoken in the request's list, and the size of that list. */
    val index: Int = 0,
    val total: Int = 0,
    /** The block and sentence being spoken, for the synchronised highlight. Null between items or when idle. */
    val block: Int? = null,
    val sentence: Int? = null,
    val speed: Float = 1f,
    /** Wall-clock time at which the sleep timer stops the voice, or null. */
    val sleepTimerEndsAt: Long? = null,
    val voice: VoiceInfo? = null,
    val error: AudioError? = null,
    /** How many items from the start are already generated and cached. */
    val preparedItems: Int = 0,
    val skim: Boolean = false,
    /**
     * True when the voice reads a translation made as the listening advances ([SpeechSource.translates]): what it says is in
     * [text], not in the document.
     */
    val translated: Boolean = false,
    /**
     * What is being spoken as it is written, when the request's source gave it: always with [translated] (null between items),
     * and for the sentences an AI chose in the skim. Null when the item is said as the document writes it.
     */
    val text: String? = null,
    /** False when the text is given as the listening advances ([AudioRequest.source]): the whole request cannot be made ahead. */
    val preparable: Boolean = true,
) {
    val isActive: Boolean get() = status != AudioStatus.IDLE && status != AudioStatus.ENDED && status != AudioStatus.ERROR
}

/**
 * The audio player. Implemented in `:core:speech`: it keeps playing in the background, with controls on the lock screen.
 * Calls return at once; follow [state] for what happens.
 */
interface AudioController {
    val state: StateFlow<AudioState>

    /** Starts speaking [request]. Without a ready natural voice for the language, [state] gets [AudioError.NO_VOICE]. */
    fun start(request: AudioRequest)

    fun play()

    fun pause()

    fun stop()

    /** Jumps to item [index] of the current request. */
    fun seekTo(index: Int)

    /** Jumps to the first item at or after this block and sentence. */
    fun seekToBlock(block: Int, sentence: Int = 0)

    /** Goes back by about [seconds] of audio (10 or 30), to the start of a sentence. */
    fun rewind(seconds: Int)

    fun forward(seconds: Int)

    fun repeatSentence()

    /** From 0.8 to 2.0. Above 1.5 the interface warns that understanding drops. */
    fun setSpeed(speed: Float)

    /** Stops the voice after [minutes], or cancels the timer with null. */
    fun setSleepTimer(minutes: Int?)

    /** Generates the whole request ahead and caches it, for phones that cannot speak faster than real time. */
    fun prepareAll()

    /**
     * What the request's source would give has changed: the sentences that are made but not said yet are asked for again. The
     * sentence being spoken is not touched. Nothing happens for a request without a source.
     */
    fun refreshAhead() {}
}

enum class VoiceEngine {
    /** A voice of the phone's own engine, accepted only when it is a natural (neural) one. */
    SYSTEM,

    /** A neural model run on the phone by sherpa-onnx, downloaded once. */
    EMBEDDED,
}

enum class VoiceGender { FEMALE, MALE, UNKNOWN }

enum class VoiceStatus {
    READY,

    /** An embedded model that is not on the phone yet. */
    NOT_DOWNLOADED,
    DOWNLOADING,

    /** A voice of the phone that must first be installed in the system settings. */
    NOT_INSTALLED,
}

/** A voice the person can choose. Robotic system voices never appear in the list. */
data class VoiceInfo(
    val id: String,
    val engine: VoiceEngine,
    /** Display name, e.g. "Siwis (Piper)". */
    val name: String,
    /** ISO 639-1 language, e.g. "fr". */
    val language: String,
    /** Full locale tag, e.g. "fr-FR". */
    val locale: String,
    val gender: VoiceGender = VoiceGender.UNKNOWN,
    val status: VoiceStatus,
    /** True when the voice is on the app's list of voices that were listened to and accepted. */
    val recommended: Boolean = false,
    /** True once the person has listened to a sample and accepted the voice. */
    val validated: Boolean = false,
    /** Download size for an embedded model. */
    val sizeBytes: Long? = null,
    /** 0..1 while downloading. */
    val downloadProgress: Float? = null,
    val license: String? = null,
    /** Who made the voice, shown in the credits. */
    val credits: String? = null,
    /** What to know before choosing it, e.g. "Rapide mais moins naturel". In French. */
    val note: String? = null,
    /** Seconds of computing for one second of sound on this phone, when measured. Below 1 is faster than real time. */
    val realTimeFactor: Float? = null,
)

enum class AudioAvailability {
    /** A validated natural voice is ready. */
    READY,

    /** Good voices are on the phone, but none has been listened to and accepted yet. */
    NEEDS_VALIDATION,

    /** No natural voice on the phone: one must be downloaded. */
    NEEDS_DOWNLOAD,

    /** The language of the text is not known and voices are chosen for several languages: the person must say which one reads it. */
    NEEDS_LANGUAGE,
}

/** True for a code that names a language: not blank and not "und" (undetermined), which an import stores when it cannot tell. */
fun isKnownLanguage(language: String): Boolean = language.isNotBlank() && !language.trim().equals("und", ignoreCase = true)

/**
 * Whether a text can be read aloud, and what the person needs to know when it cannot. A voice is chosen per language: the voice
 * chosen for French does not read a text in English.
 */
data class VoiceReadiness(
    val availability: AudioAvailability,
    /**
     * The language the voice is looked up for, as a two-letter code: the language of the text or, when that one is unknown, the
     * only language that has a chosen voice. Empty when the language is unknown and no single voice settles it.
     */
    val language: String,
    /** The languages that have a chosen and accepted voice (whether or not that voice can speak right now). */
    val chosenLanguages: List<String> = emptyList(),
    /** A voice was chosen for [language] but cannot speak now: it left the phone, its data was removed, or its engine did not answer. */
    val chosenVoiceMissing: Boolean = false,
)

/**
 * The voices and the cascade of section 2.6: a natural system voice if there is one, else an embedded model, else no audio.
 * Implemented in `:core:speech`.
 */
interface VoiceRepository {
    /** Every acceptable voice, on the phone or downloadable, for all languages. */
    val voices: StateFlow<List<VoiceInfo>>

    /** Looks again at what the phone offers. */
    suspend fun refresh()

    /** The voice chosen for [language], if it is validated and ready. */
    fun selected(language: String): Flow<VoiceInfo?>

    suspend fun availability(language: String): AudioAvailability

    /** The same answer as [availability], with what a message needs to name the language that has no voice. */
    suspend fun readiness(language: String): VoiceReadiness

    /** Plays a short sample of the voice, so that the person can judge it by ear before accepting it. */
    suspend fun preview(voiceId: String)

    fun stopPreview()

    /** Accepts the voice and makes it the one used for its language. */
    suspend fun select(voiceId: String)

    /** Downloads an embedded model. On mobile data it only starts when [allowMetered] is true. Progress shows in [voices]. */
    fun download(voiceId: String, allowMetered: Boolean = false)

    fun cancelDownload(voiceId: String)

    suspend fun delete(voiceId: String)

    /** Measures whether this phone speaks faster than real time with the voice. Returns the real-time factor, or null if it failed. */
    suspend fun benchmark(voiceId: String): Float?

    /** True on Wi-Fi or another unmetered connection. */
    fun isUnmetered(): Boolean

    /** Opens the system screen where the phone's voices are installed. */
    fun openSystemVoiceSettings()
}

sealed interface DictationEvent {
    data class Partial(val text: String) : DictationEvent

    data class Final(val text: String) : DictationEvent

    /** [offlineMissing] is true when the phone has no offline speech pack for the language. */
    data class Failed(val offlineMissing: Boolean = false) : DictationEvent
}

/** Speech to text for the recall and the guesses, on the device when the phone allows it. Implemented in `:core:speech`. */
interface Dictation {
    /** True when the phone has a speech recogniser at all. */
    val available: Boolean

    /**
     * Listens until the person stops talking, then ends with [DictationEvent.Final] or [DictationEvent.Failed].
     * Needs the RECORD_AUDIO permission, which the screen asks for first. Cancel the collection to stop listening.
     */
    fun listen(language: String): Flow<DictationEvent>
}
