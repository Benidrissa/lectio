package io.github.benidrissa.lectio.speech.system

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.speech.audio.SynthesisException
import io.github.benidrissa.lectio.speech.audio.Synthesiser
import io.github.benidrissa.lectio.speech.audio.TextChunker
import io.github.benidrissa.lectio.speech.audio.Wav
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal data class EngineSummary(val packageName: String, val label: String)

/**
 * What a look at the phone found. [incomplete] says that the speech service or one of its engines did not answer, or failed to
 * list its voices: voices that are on the phone may be absent from [candidates], and the look is worth making again.
 * [silentEngines] are the packages of the listed engines that did not answer, or failed to list their voices, in this look.
 */
internal data class ScanResult(
    val engines: List<EngineSummary>,
    val candidates: List<SystemVoiceCandidate>,
    val incomplete: Boolean = false,
    val silentEngines: Set<String> = emptySet(),
)

/**
 * This look, completed with what the [previous] one knew, so that an engine that is slow this time does not lose its voices.
 * A complete look, or a first one, stands as it is. A look that got no list of engines at all keeps the previous result whole,
 * marked incomplete. Otherwise the voices of the engines in [ScanResult.silentEngines] are taken from the previous look; an
 * engine that answered, or that is no longer listed, shows only what this look found.
 */
internal fun ScanResult.over(previous: ScanResult?): ScanResult {
    if (!incomplete || previous == null) return this
    if (engines.isEmpty()) return previous.copy(incomplete = true)
    val known = candidates.mapTo(HashSet()) { it.enginePackage to it.name }
    val kept = previous.candidates.filter { it.enginePackage in silentEngines && (it.enginePackage to it.name) !in known }
    return copy(candidates = candidates + kept)
}

/** Looks at the speech engines installed on the phone and the voices of each. */
internal interface SystemVoiceScanner {
    suspend fun scan(): ScanResult
}

/** Binds a speech engine (the default one when [enginePackage] is null) and waits until it is ready. Null when it never is. */
internal suspend fun openTts(context: Context, enginePackage: String?, timeoutMs: Long = 8_000L): TextToSpeech? =
    withContext(Dispatchers.Main) {
        val ready = CompletableDeferred<Boolean>()
        val listener = TextToSpeech.OnInitListener { status -> ready.complete(status == TextToSpeech.SUCCESS) }
        val tts =
            try {
                if (enginePackage == null) TextToSpeech(context, listener) else TextToSpeech(context, listener, enginePackage)
            } catch (_: RuntimeException) {
                return@withContext null
            }
        val ok =
            try {
                withTimeoutOrNull(timeoutMs) { ready.await() } ?: false
            } catch (e: CancellationException) {
                // The caller gave up while the engine was starting: the connection must not stay open.
                runCatching { tts.shutdown() }
                throw e
            }
        if (ok) {
            tts
        } else {
            runCatching { tts.shutdown() }
            null
        }
    }

internal class AndroidSystemVoiceScanner(private val context: Context) : SystemVoiceScanner {
    override suspend fun scan(): ScanResult {
        // No answer from the speech service of the phone: nothing is known of its voices.
        val probe = openTts(context, null) ?: return ScanResult(emptyList(), emptyList(), incomplete = true)
        var incomplete = false
        val silent = HashSet<String>()
        val engines =
            try {
                withContext(Dispatchers.IO) { probe.engines.map { EngineSummary(it.name, it.label ?: it.name) } }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                incomplete = true
                emptyList()
            } finally {
                runCatching { probe.shutdown() }
            }
        val candidates = ArrayList<SystemVoiceCandidate>()
        for (engine in engines) {
            // A robotic engine is refused whatever it declares: there is no point in binding it to list its voices.
            if (SystemVoicePolicy.isRoboticEngine(engine.packageName)) continue
            val tts = openTts(context, engine.packageName)
            if (tts == null) {
                // The engine did not answer (it may still be starting): its voices are missing from this look.
                incomplete = true
                silent.add(engine.packageName)
                continue
            }
            try {
                val voices = withContext(Dispatchers.IO) { tts.voices?.toList().orEmpty() }
                for (v in voices) candidates.add(candidateOf(engine, v))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // An engine that fails to list its voices is absent from the list, and the look is to be made again.
                incomplete = true
                silent.add(engine.packageName)
            } finally {
                runCatching { tts.shutdown() }
            }
        }
        return ScanResult(engines, candidates, incomplete, silent)
    }

    private fun candidateOf(engine: EngineSummary, v: Voice) =
        SystemVoiceCandidate(
            enginePackage = engine.packageName,
            engineLabel = engine.label,
            name = v.name,
            localeTag = v.locale?.toLanguageTag() ?: "und",
            quality = v.quality,
            requiresNetwork = v.isNetworkConnectionRequired,
            notInstalled = v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) == true,
        )
}

/**
 * Speaks with a voice of the phone's own engine, one sentence at a time, into a WAV file (`synthesizeToFile`): the voice is set
 * explicitly and the rate is left at 1.0 (the player changes the speed, pitch kept).
 *
 * The engine stays bound between two sentences and is released after 90 s of silence.
 */
internal class SystemSynthesiser(
    private val context: Context,
    private val scope: CoroutineScope,
    private val workDir: File,
) : Synthesiser {
    private val mutex = Mutex()
    private var tts: TextToSpeech? = null
    private var ttsEngine: String? = null
    private var voicesByName: Map<String, Voice>? = null
    private var idleJob: Job? = null
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    private val listener =
        object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?) {
                utteranceId?.let { pending.remove(it)?.complete(Unit) }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                utteranceId?.let { pending.remove(it)?.completeExceptionally(SynthesisException(AudioError.VOICE_FAILED, "engine error")) }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                utteranceId?.let {
                    pending.remove(it)?.completeExceptionally(SynthesisException(AudioError.VOICE_FAILED, "engine error $errorCode"))
                }
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                utteranceId?.let { pending.remove(it)?.completeExceptionally(SynthesisException(AudioError.VOICE_FAILED, "engine stopped")) }
            }
        }

    override suspend fun synthesise(voice: VoiceInfo, text: String, target: File) {
        val (enginePackage, voiceName) =
            SystemVoiceNaming.parseId(voice.id) ?: throw SynthesisException(AudioError.VOICE_FAILED, "not a voice of the phone: ${voice.id}")
        mutex.withLock {
            idleJob?.cancel()
            try {
                val engine = engineFor(enginePackage)
                // The engine lists hundreds of voices, over IPC: it is asked once per bound engine, not once per sentence.
                val known =
                    voicesByName
                        ?: withContext(Dispatchers.IO) { engine.voices?.associateBy { it.name }.orEmpty() }.also { voicesByName = it }
                val androidVoice = known[voiceName] ?: throw SynthesisException(AudioError.VOICE_FAILED, "voice $voiceName is gone")
                withContext(Dispatchers.IO) {
                    if (engine.voice?.name != voiceName && engine.setVoice(androidVoice) == TextToSpeech.ERROR) {
                        throw SynthesisException(AudioError.VOICE_FAILED, "the engine refused voice $voiceName")
                    }
                    engine.setSpeechRate(1.0f)
                    engine.setPitch(1.0f)
                }
                val maxLength = (TextToSpeech.getMaxSpeechInputLength() - 100).coerceIn(200, 3_900)
                val chunks = TextChunker.split(text, maxLength)
                if (chunks.isEmpty()) throw SynthesisException(AudioError.VOICE_FAILED, "nothing to say")
                if (chunks.size == 1) {
                    speakToFile(engine, chunks[0], target)
                } else {
                    val parts = chunks.mapIndexed { i, chunk -> File(workDir, "${target.name}.part$i").also { speakToFile(engine, chunk, it) } }
                    try {
                        if (!Wav.concatenate(parts, target)) throw SynthesisException(AudioError.VOICE_FAILED, "pieces of different formats")
                    } finally {
                        parts.forEach { it.delete() }
                    }
                }
            } catch (e: CancellationException) {
                if (e !is TimeoutCancellationException) throw e
                throw SynthesisException(AudioError.VOICE_FAILED, "the engine did not answer in time", e)
            } catch (e: SynthesisException) {
                throw e
            } catch (e: Exception) {
                throw SynthesisException(AudioError.VOICE_FAILED, e.message ?: "the engine failed", e)
            }
            scheduleIdleRelease()
        }
    }

    private suspend fun speakToFile(engine: TextToSpeech, text: String, file: File) {
        file.parentFile?.mkdirs()
        file.delete()
        val id = UUID.randomUUID().toString()
        val done = CompletableDeferred<Unit>()
        pending[id] = done
        val rc = withContext(Dispatchers.IO) { engine.synthesizeToFile(text, Bundle(), file, id) }
        if (rc != TextToSpeech.SUCCESS) {
            pending.remove(id)
            throw SynthesisException(AudioError.VOICE_FAILED, "the engine refused the sentence")
        }
        try {
            withTimeout(20_000L + 60L * text.length) { done.await() }
        } catch (e: CancellationException) {
            // Timed out, or the player moved elsewhere: the engine must stop writing this file and forget it.
            pending.remove(id)
            runCatching { engine.stop() }
            file.delete()
            throw e
        }
        if (!file.isFile || file.length() <= 44) throw SynthesisException(AudioError.VOICE_FAILED, "the engine wrote no sound")
    }

    private suspend fun engineFor(enginePackage: String): TextToSpeech {
        val current = tts
        if (current != null && ttsEngine == enginePackage) return current
        shutdownNow()
        val opened = openTts(context, enginePackage) ?: throw SynthesisException(AudioError.VOICE_FAILED, "engine $enginePackage did not start")
        opened.setOnUtteranceProgressListener(listener)
        tts = opened
        ttsEngine = enginePackage
        voicesByName = null
        return opened
    }

    private fun shutdownNow() {
        val engine = tts
        tts = null
        ttsEngine = null
        voicesByName = null
        if (engine != null) runCatching { engine.shutdown() }
    }

    private fun scheduleIdleRelease() {
        idleJob?.cancel()
        idleJob =
            scope.launch {
                delay(90_000L)
                mutex.withLock { shutdownNow() }
            }
    }

    override fun release() {
        scope.launch { mutex.withLock { shutdownNow() } }
    }
}
