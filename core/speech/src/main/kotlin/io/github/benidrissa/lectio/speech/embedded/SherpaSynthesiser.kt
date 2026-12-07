package io.github.benidrissa.lectio.speech.embedded

import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.speech.audio.SynthesisException
import io.github.benidrissa.lectio.speech.audio.Synthesiser
import io.github.benidrissa.lectio.speech.audio.Wav
import io.github.benidrissa.lectio.speech.catalog.CatalogueVoice
import io.github.benidrissa.lectio.speech.catalog.EngineFamily
import io.github.benidrissa.lectio.speech.catalog.ModelPackage
import io.github.benidrissa.lectio.speech.catalog.VoiceCatalogue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** A model loaded in memory. A seam over sherpa-onnx's `OfflineTts`, so that the rest can be tested without the native library. */
internal interface LoadedTts {
    val sampleRate: Int

    fun generate(text: String, speakerId: Int): FloatArray

    fun release()
}

internal fun interface TtsLoader {
    /** Loads the model of [config]. Throws when it cannot (missing file, no memory, native library absent). */
    fun load(config: OfflineTtsConfig): LoadedTts
}

/** The real thing: sherpa-onnx, loading from files (no AssetManager). */
internal object SherpaLoader : TtsLoader {
    override fun load(config: OfflineTtsConfig): LoadedTts {
        val tts = OfflineTts(null, config)
        return object : LoadedTts {
            override val sampleRate: Int = tts.sampleRate()

            override fun generate(text: String, speakerId: Int): FloatArray = tts.generate(text, speakerId, 1.0f).samples

            override fun release() = tts.release()
        }
    }
}

/** The sherpa-onnx configuration of each family, with the values that were checked in its sources and in the archives. */
internal object SherpaConfigs {
    fun configFor(pack: ModelPackage, voice: CatalogueVoice, dir: File, threads: Int): OfflineTtsConfig {
        fun path(relative: String) = File(dir, relative).path
        val model =
            when (pack.family) {
                EngineFamily.PIPER_VITS ->
                    OfflineTtsModelConfig(
                        // dataDir is what makes French (and English) phonemes: espeak-ng is inside the native library of 1.13.x.
                        vits = OfflineTtsVitsModelConfig(model = path(pack.modelFile), tokens = path(pack.tokensFile), dataDir = path(pack.dataDir)),
                        numThreads = threads,
                        debug = false,
                        provider = "cpu",
                    )

                EngineFamily.KOKORO ->
                    OfflineTtsModelConfig(
                        kokoro =
                            OfflineTtsKokoroModelConfig(
                                model = path(pack.modelFile),
                                voices = path(requireNotNull(pack.voicesFile)),
                                tokens = path(pack.tokensFile),
                                dataDir = path(pack.dataDir),
                                lexicon = pack.lexicons.joinToString(",") { path(it) },
                                lang = voice.espeakLanguage,
                            ),
                        numThreads = threads,
                        debug = false,
                        provider = "cpu",
                    )
            }
        return OfflineTtsConfig(model = model, maxNumSentences = 1, silenceScale = 0.2f)
    }
}

/**
 * Speaks with a neural model on the phone. One model is loaded at a time (a Kokoro model takes several hundred MB of memory); it
 * is freed after a minute without use, and whenever [release] is called.
 *
 * Everything that can fail in native code is caught: `LinkageError` (library missing for this CPU), `OutOfMemoryError`, and the
 * exception sherpa-onnx raises when a model file is unreadable. They all become [AudioError.VOICE_FAILED].
 */
internal class SherpaSynthesiser(
    private val voicesRoot: File,
    private val scope: CoroutineScope,
    private val threads: Int,
    private val loader: TtsLoader = SherpaLoader,
    private val idleMs: Long = 60_000L,
) : Synthesiser {
    private val mutex = Mutex()
    private var loaded: LoadedTts? = null
    private var loadedKey: String? = null
    private var idleJob: Job? = null

    fun packageDir(packageId: String): File = File(voicesRoot, packageId)

    override suspend fun synthesise(voice: VoiceInfo, text: String, target: File) {
        val entry = VoiceCatalogue.voice(voice.id) ?: throw SynthesisException(AudioError.VOICE_FAILED, "unknown voice ${voice.id}")
        val pack = VoiceCatalogue.packageOf(entry) ?: throw SynthesisException(AudioError.VOICE_FAILED, "unknown model of ${voice.id}")
        mutex.withLock {
            idleJob?.cancel()
            val (samples, rate) =
                try {
                    val engine = loadFor(pack, entry)
                    val generated = withContext(Dispatchers.Default) { engine.generate(text, entry.speakerId) }
                    generated to engine.sampleRate
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SynthesisException) {
                    throw e
                } catch (e: LinkageError) {
                    dropLoaded()
                    throw SynthesisException(AudioError.VOICE_FAILED, "native library: ${e.message}", e)
                } catch (e: OutOfMemoryError) {
                    dropLoaded()
                    throw SynthesisException(AudioError.VOICE_FAILED, "out of memory", e)
                } catch (e: Exception) {
                    dropLoaded()
                    throw SynthesisException(AudioError.VOICE_FAILED, e.message ?: "the model failed", e)
                }
            if (samples.isEmpty() || rate <= 0) throw SynthesisException(AudioError.VOICE_FAILED, "the model produced no sound")
            try {
                withContext(Dispatchers.IO) { Wav.writePcm16(target, samples, rate) }
            } catch (e: IOException) {
                throw SynthesisException(AudioError.STORAGE_FULL, e.message ?: "cannot write the sentence", e)
            }
            scheduleIdleRelease()
        }
    }

    private suspend fun loadFor(pack: ModelPackage, entry: CatalogueVoice): LoadedTts {
        // A Kokoro model serves all its voices but needs its espeak language to be the one of the voice: that is part of the key.
        val key = pack.id + "|" + entry.espeakLanguage
        loaded?.let { if (loadedKey == key) return it }
        dropLoaded()
        val dir = packageDir(pack.id)
        for (relative in pack.requiredFiles) {
            if (!File(dir, relative).exists()) throw SynthesisException(AudioError.VOICE_FAILED, "missing $relative")
        }
        // Done on the calling thread of the mutex's owner, but off the main thread: loading reads up to 200 MB.
        val engine = withContext(Dispatchers.Default) { loader.load(SherpaConfigs.configFor(pack, entry, dir, threads)) }
        loaded = engine
        loadedKey = key
        return engine
    }

    private fun dropLoaded() {
        val engine = loaded
        loaded = null
        loadedKey = null
        if (engine != null) runCatching { engine.release() }
    }

    private fun scheduleIdleRelease() {
        idleJob?.cancel()
        idleJob =
            scope.launch {
                delay(idleMs)
                mutex.withLock { dropLoaded() }
            }
    }

    /** Frees the model now (the player stopped, or the memory is short). Waits for a sentence in progress. */
    fun releaseAsync() {
        scope.launch { mutex.withLock { dropLoaded() } }
    }

    override fun release() = releaseAsync()
}
