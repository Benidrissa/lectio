package io.github.benidrissa.lectio.feature.tutor

import io.github.benidrissa.lectio.model.AudioAvailability
import io.github.benidrissa.lectio.model.AudioController
import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.AudioRequest
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.Dictation
import io.github.benidrissa.lectio.model.DictationEvent
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.SpeechItem
import io.github.benidrissa.lectio.model.SpeechKind
import io.github.benidrissa.lectio.model.VoiceRepository
import io.github.benidrissa.lectio.text.Lang
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Why a message of the tutor could not be read aloud. */
internal enum class SpeechProblem {
    /** No natural voice is ready for the language of the message: one is chosen in the settings of the voices. */
    NO_VOICE,
    FAILED,
}

/** Why a dictation ended without text. */
internal enum class DictationProblem {
    /** The phone has no offline speech pack for the language, and no network. */
    OFFLINE_PACK_MISSING,

    /** The recogniser ran but heard nothing. */
    NOTHING_HEARD,
    OTHER,
}

/** What the voice did with a message. */
internal enum class Spoken { DONE, NO_VOICE, FAILED, INTERRUPTED }

/** What the screen shows of the voice: the message being read, the words being heard, and what went wrong. */
internal data class VoiceUi(
    /** False when the screen was built without the voice (a test, a preview): no speaker, no microphone. */
    val available: Boolean = false,
    /** True: each new answer of the tutor is read aloud as it comes. */
    val readAloud: Boolean = false,
    /** The message being read, as its place among the messages on screen; null when the voice is silent. */
    val speaking: Int? = null,
    val speechProblem: SpeechProblem? = null,
    /** False when the phone has no speech recogniser at all: the microphone is then not shown. */
    val dictationAvailable: Boolean = false,
    val listening: Boolean = false,
    /** The words recognised so far, shown live while the person speaks. */
    val partial: String = "",
    val dictationProblem: DictationProblem? = null,
)

/**
 * The voice of the Socratic tutor's screen: the tutor's messages read aloud by the voices of the app, and the reader's answer
 * dictated. It adds no voice of its own: reading goes through the app's audio player, as a short request under [title] (that is
 * how this screen knows its own request from the reading of a book), and dictation through the phone's recogniser.
 */
internal class SocraticVoice(
    private val audio: AudioController,
    private val voices: VoiceRepository,
    val dictation: Dictation,
    val settings: SettingsRepository,
    private val documentId: String,
    /** « Tuteur socratique »: what the player shows while it reads, and how this screen recognises its own request. */
    private val title: String,
) {
    private var owns = false

    /**
     * Reads [text] aloud, in [language], and waits until it has been said.
     */
    suspend fun say(text: String, language: String): Spoken {
        val sentences = sentences(text)
        if (sentences.isEmpty()) return Spoken.DONE
        val readiness =
            try {
                voices.readiness(language)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        if (readiness == null || readiness.availability != AudioAvailability.READY || readiness.language.isEmpty()) return Spoken.NO_VOICE
        val request =
            AudioRequest(
                documentId = documentId,
                title = title,
                language = readiness.language,
                // One sentence an item: the voice starts on the first one without waiting for the whole message to be made.
                items = sentences.mapIndexed { index, sentence -> SpeechItem(block = -1, sentence = index, text = sentence, kind = SpeechKind.NOTICE) },
            )
        val before = audio.state.value
        owns = true
        audio.start(request)
        var sawOurs = false
        var last = before
        var first = true
        while (true) {
            // The state as it is right after the request, then each change. A message has no fixed length, so what is watched
            // is silence: a player that says nothing new for a long while, and is not paused, is taken for stuck.
            val state =
                if (first) {
                    audio.state.value
                } else {
                    withTimeoutOrNull(STALL_TIMEOUT_MS) { audio.state.first { it != last } }
                }
            first = false
            if (state == null) {
                if (last.status == AudioStatus.PAUSED) continue
                stop()
                return Spoken.FAILED
            }
            last = state
            val ours = state.documentId == documentId && state.title == title
            // A state equal to the one before the request may be a leftover of an earlier request.
            val fresh = state != before || sawOurs
            if (ours && state.isActive && state != before) sawOurs = true
            when {
                state.error == AudioError.NO_VOICE && fresh -> return Spoken.NO_VOICE
                (state.status == AudioStatus.ERROR || state.error != null) && fresh -> return Spoken.FAILED
                ours && state.status == AudioStatus.ENDED && fresh -> return Spoken.DONE
                sawOurs && (!ours || state.status == AudioStatus.IDLE) -> return Spoken.INTERRUPTED
            }
        }
    }

    /** Stops the voice when it is ours: the player may have been taken by the reader since. */
    fun stop() {
        if (!owns) return
        owns = false
        val state = audio.state.value
        val foreign = state.documentId != null && (state.documentId != documentId || state.title != title)
        if (!foreign) audio.stop()
    }

    /**
     * The language the tutor is speaking in, told from what it has said so far ([said], oldest first): the tutor follows the
     * reader into theirs, so this is the language to read its messages in, and to listen for the answer in. A message of three
     * words says nothing of its language: the conversation as a whole does, and failing that [fallback].
     */
    fun languageOf(said: List<String>, fallback: String): String {
        // The latest messages count first: the tutor may have changed language on the way.
        for (size in listOf(1, 3, said.size)) {
            val detected = Lang.detect(said.takeLast(size).joinToString(" ").takeLast(SAMPLE_CHARS))
            if (detected != UNKNOWN) return detected
        }
        return fallback
    }

    /** What a dictation event means for the screen; null while the person is still speaking. */
    fun problemOf(event: DictationEvent.Failed): DictationProblem = if (event.offlineMissing) DictationProblem.OFFLINE_PACK_MISSING else DictationProblem.OTHER

    private fun sentences(text: String): List<String> = text.split(SentenceEnd).map { it.trim() }.filter { it.isNotEmpty() }

    private companion object {
        /** Longer than any one sentence takes to be made and said, short enough not to leave the button on « stop » for ever. */
        const val STALL_TIMEOUT_MS = 90_000L
        const val SAMPLE_CHARS = 2_000
        const val UNKNOWN = "und"
        val SentenceEnd = Regex("(?<=[.!?…])\\s+")
    }
}
