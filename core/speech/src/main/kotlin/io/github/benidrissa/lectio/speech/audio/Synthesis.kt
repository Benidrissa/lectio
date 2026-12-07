package io.github.benidrissa.lectio.speech.audio

import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.SpeechItem
import io.github.benidrissa.lectio.model.SpeechKind
import io.github.benidrissa.lectio.model.VoiceEngine
import io.github.benidrissa.lectio.model.VoiceInfo
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Why a sentence could not be turned into sound. [error] is what the player reports. */
internal class SynthesisException(val error: AudioError, message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Turns the text of one item into a WAV file with a given voice: the system's engine for a voice of the phone, sherpa-onnx for an
 * embedded model. Implementations never throw anything but [SynthesisException] (and cancellation).
 */
internal interface Synthesiser {
    /** Writes [text] spoken by [voice] to [target] (16-bit PCM WAV). */
    suspend fun synthesise(voice: VoiceInfo, text: String, target: File)

    /** Frees what is kept loaded between two sentences (a model in memory, a bound engine). */
    fun release()
}

/** Sends each voice to the engine that speaks it: the phone's own engine, or sherpa-onnx for a downloaded model. */
internal class RoutingSynthesiser(private val system: Synthesiser, private val embedded: Synthesiser) : Synthesiser {
    override suspend fun synthesise(voice: VoiceInfo, text: String, target: File) =
        if (voice.engine == VoiceEngine.EMBEDDED) embedded.synthesise(voice, text, target) else system.synthesise(voice, text, target)

    override fun release() {
        system.release()
        embedded.release()
    }
}

/** A generated sentence: its file and how long it lasts, padding included. */
internal data class Clip(val file: File, val durationMs: Long)

/**
 * Gives the clip of an item: from the cache when it is there, else generated. One sentence at a time (one model is loaded at a time),
 * and two callers asking for the same sentence get it generated once.
 */
internal class ClipProvider(
    private val cache: AudioCache,
    private val synthesiser: Synthesiser,
    private val freeBytes: (File) -> Long = { dir -> generateSequence(dir) { it.parentFile }.firstOrNull { it.exists() }?.usableSpace ?: Long.MAX_VALUE },
    /** Files are read and written here, never on the main thread. */
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutex = Mutex()

    suspend fun clip(documentId: String, voice: VoiceInfo, item: SpeechItem): Clip {
        val file =
            if (item.kind == SpeechKind.SECTION_CUE) cache.cueFile(documentId) else cache.fileFor(documentId, voice.id, item.kind, item.text)
        return mutex.withLock {
            withContext(io) { existing(file) ?: generate(file, voice, item) }
        }
    }

    private fun existing(file: File): Clip? {
        if (!cache.valid(file)) return null
        val duration = Wav.durationMs(file) ?: return null
        cache.touch(file)
        return Clip(file, duration)
    }

    private suspend fun generate(file: File, voice: VoiceInfo, item: SpeechItem): Clip {
        val dir = file.parentFile ?: throw SynthesisException(AudioError.OTHER, "no directory for ${file.path}")
        if (!dir.exists() && !dir.mkdirs()) throw SynthesisException(AudioError.STORAGE_FULL, "cannot create ${dir.path}")
        if (freeBytes(dir) < MIN_FREE_BYTES) throw SynthesisException(AudioError.STORAGE_FULL, "less than 20 MB free")
        val temp = cache.tempFor(file)
        try {
            when {
                item.kind == SpeechKind.SECTION_CUE -> CueSound.write(temp)
                // Nothing a voice could say ("—", "* * *", "(…)"): a model would return no sound and fail the whole request.
                item.text.none { it.isLetterOrDigit() } -> Wav.writePcm16(temp, ShortArray(0), SILENCE_RATE, SILENCE_MS)
                else -> {
                    synthesiser.synthesise(voice, item.text.trim(), temp)
                    val pause = SpeechTiming.pauseAfterMs(item.kind, voice.engine == VoiceEngine.EMBEDDED)
                    // A file that cannot be padded (an odd format from an engine) is still played, only without the pause.
                    if (pause > 0) Wav.appendSilence(temp, pause)
                }
            }
            if (!cache.valid(temp)) throw SynthesisException(AudioError.VOICE_FAILED, "the voice produced no usable sound")
            if (!cache.commit(temp, file)) throw SynthesisException(AudioError.OTHER, "cannot move the sentence into the cache")
        } catch (e: IOException) {
            val full = freeBytes(dir) < MIN_FREE_BYTES
            throw SynthesisException(if (full) AudioError.STORAGE_FULL else AudioError.OTHER, e.message ?: "I/O error", e)
        } finally {
            if (temp.exists()) temp.delete()
        }
        return Clip(file, Wav.durationMs(file) ?: 0L)
    }

    private companion object {
        const val MIN_FREE_BYTES = 20L * 1024 * 1024
        const val SILENCE_RATE = 22_050
        const val SILENCE_MS = 250
    }
}

/** Cuts a long text into pieces that an engine accepts, at the end of a sentence if it can, else at a space. */
internal object TextChunker {
    fun split(text: String, maxLength: Int): List<String> {
        require(maxLength >= 50) { "maxLength too small" }
        val clean = text.trim()
        if (clean.length <= maxLength) return if (clean.isEmpty()) emptyList() else listOf(clean)
        val pieces = ArrayList<String>()
        var rest = clean
        while (rest.length > maxLength) {
            val window = rest.substring(0, maxLength)
            var cut = window.lastIndexOfAny(charArrayOf('.', '!', '?', '…', ';')).let { if (it >= maxLength / 2) it + 1 else -1 }
            if (cut < 0) cut = window.lastIndexOf(' ').let { if (it >= maxLength / 2) it else -1 }
            if (cut < 0) cut = maxLength
            val piece = rest.substring(0, cut).trim()
            if (piece.isNotEmpty()) pieces.add(piece)
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) pieces.add(rest)
        return pieces
    }
}
