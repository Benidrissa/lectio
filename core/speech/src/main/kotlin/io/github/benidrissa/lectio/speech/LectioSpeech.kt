package io.github.benidrissa.lectio.speech

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.util.Log
import io.github.benidrissa.lectio.model.AudioController
import io.github.benidrissa.lectio.model.Dictation
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.VoiceRepository
import io.github.benidrissa.lectio.speech.audio.AudioCache
import io.github.benidrissa.lectio.speech.audio.ClipProvider
import io.github.benidrissa.lectio.speech.audio.RoutingSynthesiser
import io.github.benidrissa.lectio.speech.dictation.AndroidDictation
import io.github.benidrissa.lectio.speech.embedded.ModelDownloader
import io.github.benidrissa.lectio.speech.embedded.ModelStore
import io.github.benidrissa.lectio.speech.embedded.SherpaSynthesiser
import io.github.benidrissa.lectio.speech.playback.Media3Port
import io.github.benidrissa.lectio.speech.playback.MediaControllerLink
import io.github.benidrissa.lectio.speech.playback.PlaybackEngine
import io.github.benidrissa.lectio.speech.playback.PlayerHost
import io.github.benidrissa.lectio.speech.playback.SpeechRuntime
import io.github.benidrissa.lectio.speech.system.AndroidSystemVoiceScanner
import io.github.benidrissa.lectio.speech.system.SystemSynthesiser
import io.github.benidrissa.lectio.speech.voices.AndroidNetworkMonitor
import io.github.benidrissa.lectio.speech.voices.AndroidSystemSettingsOpener
import io.github.benidrissa.lectio.speech.voices.MediaPlayerSamplePlayer
import io.github.benidrissa.lectio.speech.voices.PreferencesBenchmarkStore
import io.github.benidrissa.lectio.speech.voices.SystemChangeWatcher
import io.github.benidrissa.lectio.speech.voices.VoiceRepositoryImpl
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Section 2.6 of the design: natural voices, the audio player and dictation.
 *
 *  - [audio]: the player. It speaks sentence by sentence, from files generated ahead, in a media session that keeps going with the
 *    screen off.
 *  - [voices]: the cascade. Voices of the phone that are good enough, else neural models downloaded once; never a robotic voice.
 *  - [dictation]: speech to text for the recall, on the device when the phone allows it.
 *
 * Create it once, as early as the app's graph (the playback service looks the player up in this process): `create` returns the same
 * instance when it is called again.
 */
class LectioSpeech private constructor(
    val audio: AudioController,
    val voices: VoiceRepository,
    val dictation: Dictation,
) {
    companion object {
        @Volatile
        private var instance: LectioSpeech? = null

        fun create(context: Context, settings: SettingsRepository): LectioSpeech =
            instance ?: synchronized(this) { instance ?: build(context.applicationContext, settings).also { instance = it } }

        private fun build(app: Context, settings: SettingsRepository): LectioSpeech {
            // Two scopes: the player works on the main thread (ExoPlayer needs it), the rest in the background. Nothing that fails
            // in them may take the app down: voices and files are fragile, and the person is reading.
            val handler = CoroutineExceptionHandler { _, error -> Log.e("LectioSpeech", "uncaught in the speech module", error) }
            val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + handler)
            val background = CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)

            val texts = ContextTexts(app)
            val store = ModelStore(File(app.filesDir, "voices"))
            val cache = AudioCache(File(app.cacheDir, "audio"))
            val work = File(app.cacheDir, "speech-work").apply { mkdirs() }
            val network = AndroidNetworkMonitor(app)
            val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
            val synthesiser =
                RoutingSynthesiser(
                    system = SystemSynthesiser(app, background, work),
                    embedded = SherpaSynthesiser(store.root, background, threads),
                )
            val client =
                OkHttpClient.Builder()
                    .connectTimeout(20, TimeUnit.SECONDS)
                    .readTimeout(30, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(true)
                    .build()
            val downloader = ModelDownloader(client, store, network)

            val host = PlayerHost(app)
            SpeechRuntime.host = host

            lateinit var repository: VoiceRepositoryImpl
            val engine =
                PlaybackEngine(
                    scope = main,
                    port = Media3Port(host),
                    clips = ClipProvider(cache, synthesiser),
                    cache = cache,
                    voiceFor = { language -> repository.voiceForPlayback(language) },
                    savedSpeed = { settings.current().audioSpeed },
                    saveSpeed = { speed -> settings.update { it.copy(audioSpeed = speed) } },
                    link = MediaControllerLink(app),
                    onIdle = { synthesiser.release() },
                )
            host.transport = engine
            repository =
                VoiceRepositoryImpl(
                    scope = background,
                    texts = texts,
                    settings = settings,
                    scanner = AndroidSystemVoiceScanner(app),
                    store = store,
                    downloader = downloader,
                    synthesiser = synthesiser,
                    cache = cache,
                    benchmarks = PreferencesBenchmarkStore(app),
                    samples = MediaPlayerSamplePlayer(),
                    network = network,
                    settingsOpener = AndroidSystemSettingsOpener(app),
                    workDir = work,
                    onVoiceDeleted = { engine.voiceRemoved(it) },
                    onPreviewStarting = { engine.pause() },
                )

            // A voice installed or removed in the system settings shows up without the person having to ask.
            SystemChangeWatcher(app).start { changed -> repository.onSystemVoicesMayHaveChanged(changed) }
            main.launch { engine.restoreSpeed(settings.current().audioSpeed) }
            // A model in memory is the biggest thing this module holds: let it go when the system asks for memory and nothing plays.
            app.registerComponentCallbacks(
                object : ComponentCallbacks2 {
                    override fun onTrimMemory(level: Int) {
                        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && !engine.state.value.isActive) synthesiser.release()
                    }

                    override fun onConfigurationChanged(newConfig: Configuration) = Unit

                    @Deprecated("Deprecated in Java")
                    override fun onLowMemory() {
                        if (!engine.state.value.isActive) synthesiser.release()
                    }
                },
            )
            return LectioSpeech(audio = engine, voices = repository, dictation = AndroidDictation(app, network))
        }
    }
}
