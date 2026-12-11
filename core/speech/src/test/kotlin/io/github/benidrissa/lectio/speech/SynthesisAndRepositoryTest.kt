package io.github.benidrissa.lectio.speech

import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.AudioAvailability
import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.VoiceEngine
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.model.VoiceStatus
import io.github.benidrissa.lectio.speech.audio.AudioCache
import io.github.benidrissa.lectio.speech.audio.SynthesisException
import io.github.benidrissa.lectio.speech.audio.Wav
import io.github.benidrissa.lectio.speech.catalog.ModelPackage
import io.github.benidrissa.lectio.speech.catalog.VoiceCatalogue
import io.github.benidrissa.lectio.speech.dictation.DictationErrors
import io.github.benidrissa.lectio.speech.embedded.DownloadFailure
import io.github.benidrissa.lectio.speech.embedded.DownloadResult
import io.github.benidrissa.lectio.speech.embedded.LoadedTts
import io.github.benidrissa.lectio.speech.embedded.ModelStore
import io.github.benidrissa.lectio.speech.embedded.NetworkMonitor
import io.github.benidrissa.lectio.speech.embedded.PackageDownloader
import io.github.benidrissa.lectio.speech.embedded.SherpaSynthesiser
import io.github.benidrissa.lectio.speech.embedded.TtsLoader
import io.github.benidrissa.lectio.speech.system.EngineSummary
import io.github.benidrissa.lectio.speech.system.ScanResult
import io.github.benidrissa.lectio.speech.system.SystemVoiceCandidate
import io.github.benidrissa.lectio.speech.system.SystemVoicePolicy
import io.github.benidrissa.lectio.speech.system.SystemVoiceScanner
import io.github.benidrissa.lectio.speech.voices.BenchmarkStore
import io.github.benidrissa.lectio.speech.voices.SampleTexts
import io.github.benidrissa.lectio.speech.voices.SamplePlayer
import io.github.benidrissa.lectio.speech.voices.SystemSettingsOpener
import io.github.benidrissa.lectio.speech.voices.VoiceRepositoryImpl
import io.github.benidrissa.lectio.model.DictationEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class SherpaSynthesiserTest {
    @get:Rule
    val temp = TemporaryFolder()

    private class FakeModel(val rate: Int = 24_000, val frames: Int = 12_000, val failure: Throwable? = null) : LoadedTts {
        override val sampleRate: Int = rate
        val calls = mutableListOf<Pair<String, Int>>()
        val clips = mutableListOf<File?>()
        var released = false

        override fun generate(text: String, speakerId: Int, referenceClip: File?): FloatArray {
            failure?.let { throw it }
            calls += text to speakerId
            clips += referenceClip
            return FloatArray(frames) { 0.1f }
        }

        override fun release() {
            released = true
        }
    }

    private class FakeLoader(val make: () -> LoadedTts) : TtsLoader {
        val configs = mutableListOf<OfflineTtsConfig>()
        val models = mutableListOf<LoadedTts>()

        override fun load(config: OfflineTtsConfig): LoadedTts {
            configs += config
            return make().also { models += it }
        }
    }

    private fun install(packageId: String): File {
        val pack = VoiceCatalogue.pack(packageId)!!
        val dir = File(temp.root, "voices/$packageId")
        for (f in pack.requiredFiles) File(dir, f).also { it.parentFile?.mkdirs() }.writeBytes(byteArrayOf(1))
        return dir
    }

    private fun voice(id: String) = testVoice(id = id, engine = VoiceEngine.EMBEDDED, language = VoiceCatalogue.voice(id)?.language ?: "fr")

    private fun TestScope.synth(loader: TtsLoader) = SherpaSynthesiser(File(temp.root, "voices"), CoroutineScope(StandardTestDispatcher(testScheduler)), threads = 3, loader = loader, idleMs = 60_000)

    @Test
    fun `a sentence becomes a wave file at the model's rate, spoken by the speaker of the voice`() =
        runTest {
            install("kokoro-multi-lang-v1_0-int8")
            val loader = FakeLoader { FakeModel(rate = 24_000, frames = 12_000) }
            val out = File(temp.root, "out.wav")
            synth(loader).synthesise(voice("kokoro-fr-ff_siwis"), "Bonjour le monde.", out)
            val info = Wav.parse(out)
            assertNotNull(info)
            assertEquals(24_000, info?.sampleRate)
            assertEquals(500L, info?.durationMs)
            val model = loader.models.single() as FakeModel
            assertEquals(listOf("Bonjour le monde." to 30), model.calls)
            val config = loader.configs.single()
            assertEquals("fr", config.model.kokoro.lang)
            assertEquals(3, config.model.numThreads)
        }

    @Test
    fun `the model stays loaded between sentences of the same voice and is reloaded for another language`() =
        runTest {
            install("kokoro-multi-lang-v1_0-int8")
            val loader = FakeLoader { FakeModel() }
            val s = synth(loader)
            val out = File(temp.root, "o.wav")
            s.synthesise(voice("kokoro-fr-ff_siwis"), "Un.", out)
            s.synthesise(voice("kokoro-fr-ff_siwis"), "Deux.", out)
            assertEquals(1, loader.models.size)
            s.synthesise(voice("kokoro-en-af_heart"), "Three.", out)
            assertEquals(2, loader.models.size)
            assertTrue((loader.models[0] as FakeModel).released)
            assertEquals("en-us", loader.configs[1].model.kokoro.lang)
            assertEquals(listOf("Three." to 3), (loader.models[1] as FakeModel).calls)
        }

    @Test
    fun `two speakers of one Piper model share it`() =
        runTest {
            install("piper-fr_FR-upmc-medium")
            val loader = FakeLoader { FakeModel(rate = 22_050) }
            val s = synth(loader)
            val out = File(temp.root, "o.wav")
            s.synthesise(voice("piper-fr_FR-upmc-jessica"), "Un.", out)
            s.synthesise(voice("piper-fr_FR-upmc-pierre"), "Deux.", out)
            assertEquals(1, loader.models.size)
            assertEquals(listOf("Un." to 0, "Deux." to 1), (loader.models[0] as FakeModel).calls)
        }

    @Test
    fun `a Pocket voice speaks like its recording, from cleaned text, and both voices share the model`() =
        runTest {
            val dir = install("pocket-fr-int8")
            val loader = FakeLoader { FakeModel(rate = 24_000) }
            val s = synth(loader)
            val out = File(temp.root, "o.wav")
            s.synthesise(voice("pocket-fr-estelle"), "« Bonjour » (dit-elle) : on commence", out)
            s.synthesise(voice("pocket-fr-fabien"), "deux.", out)
            assertEquals(1, loader.models.size)
            val model = loader.models.single() as FakeModel
            assertEquals(listOf("Bonjour dit-elle , on commence." to 0, "Deux." to 0), model.calls)
            assertEquals(listOf(File(dir, "voices/estelle.wav"), File(dir, "voices/fabien.wav")), model.clips)
            val pocket = loader.configs.single().model.pocket
            assertEquals(File(dir, "lm_main.int8.onnx").path, pocket.lmMain)
            assertEquals(File(dir, "token_scores.json").path, pocket.tokenScoresJson)
        }

    @Test
    fun `a Pocket sentence with nothing to say is a short silence, without loading the model`() =
        runTest {
            install("pocket-fr-int8")
            val loader = FakeLoader { FakeModel() }
            val out = File(temp.root, "o.wav")
            synth(loader).synthesise(voice("pocket-fr-estelle"), " « – » ", out)
            assertTrue(loader.models.isEmpty())
            assertEquals(100L, Wav.parse(out)?.durationMs)
        }

    @Test
    fun `the other families are given no recording`() =
        runTest {
            install("piper-fr_FR-siwis-medium")
            val loader = FakeLoader { FakeModel() }
            synth(loader).synthesise(voice("piper-fr_FR-siwis-medium"), "« Un » : deux", File(temp.root, "o.wav"))
            val model = loader.models.single() as FakeModel
            assertEquals(listOf(null), model.clips)
            assertEquals(listOf("« Un » : deux" to 0), model.calls)
        }

    @Test
    fun `the model is freed after a minute without use`() =
        runTest {
            install("piper-fr_FR-siwis-medium")
            val loader = FakeLoader { FakeModel() }
            val s = synth(loader)
            s.synthesise(voice("piper-fr_FR-siwis-medium"), "Un.", File(temp.root, "o.wav"))
            val model = loader.models.single() as FakeModel
            advanceTimeBy(30_000)
            assertFalse(model.released)
            advanceTimeBy(31_000)
            assertTrue(model.released)
        }

    @Test
    fun `a missing native library is VOICE_FAILED, not a crash`() =
        runTest {
            install("piper-fr_FR-siwis-medium")
            val loader = FakeLoader { throw UnsatisfiedLinkError("no libsherpa-onnx-jni.so for this CPU") }
            try {
                synth(loader).synthesise(voice("piper-fr_FR-siwis-medium"), "Un.", File(temp.root, "o.wav"))
                fail("should have failed")
            } catch (e: SynthesisException) {
                assertEquals(AudioError.VOICE_FAILED, e.error)
            }
        }

    @Test
    fun `running out of memory is VOICE_FAILED, and the next sentence loads the model again`() =
        runTest {
            install("piper-fr_FR-siwis-medium")
            var calls = 0
            val loader = FakeLoader { FakeModel(failure = if (calls++ == 0) OutOfMemoryError("model") else null) }
            val s = synth(loader)
            val out = File(temp.root, "o.wav")
            try {
                s.synthesise(voice("piper-fr_FR-siwis-medium"), "Un.", out)
                fail("should have failed")
            } catch (e: SynthesisException) {
                assertEquals(AudioError.VOICE_FAILED, e.error)
            }
            s.synthesise(voice("piper-fr_FR-siwis-medium"), "Deux.", out)
            assertTrue(Wav.parse(out) != null)
            assertEquals(2, loader.models.size)
        }

    @Test
    fun `an exception of the library is VOICE_FAILED`() =
        runTest {
            install("piper-fr_FR-siwis-medium")
            val loader = FakeLoader { throw IllegalArgumentException("Invalid OfflineTtsConfig: failed to create native OfflineTts") }
            try {
                synth(loader).synthesise(voice("piper-fr_FR-siwis-medium"), "Un.", File(temp.root, "o.wav"))
                fail("should have failed")
            } catch (e: SynthesisException) {
                assertEquals(AudioError.VOICE_FAILED, e.error)
            }
        }

    @Test
    fun `a model with a missing file is VOICE_FAILED and is not even loaded`() =
        runTest {
            val dir = install("piper-fr_FR-siwis-medium")
            File(dir, "tokens.txt").delete()
            val loader = FakeLoader { FakeModel() }
            try {
                synth(loader).synthesise(voice("piper-fr_FR-siwis-medium"), "Un.", File(temp.root, "o.wav"))
                fail("should have failed")
            } catch (e: SynthesisException) {
                assertEquals(AudioError.VOICE_FAILED, e.error)
            }
            assertTrue(loader.models.isEmpty())
        }

    @Test
    fun `an unknown voice and a silent model are VOICE_FAILED`() =
        runTest {
            install("piper-fr_FR-siwis-medium")
            val s = synth(FakeLoader { FakeModel(frames = 0) })
            for (v in listOf(voice("piper-fr_FR-siwis-medium"), testVoice(id = "nothing", engine = VoiceEngine.EMBEDDED))) {
                try {
                    s.synthesise(v, "Un.", File(temp.root, "o.wav"))
                    fail("should have failed")
                } catch (e: SynthesisException) {
                    assertEquals(AudioError.VOICE_FAILED, e.error)
                }
            }
        }
}

class DictationErrorsTest {
    private fun event(code: Int, online: Boolean = true, partial: String = "") = DictationErrors.eventFor(code, online, partial)

    @Test
    fun `a missing language pack is reported as offlineMissing`() {
        assertEquals(DictationEvent.Failed(offlineMissing = true), event(DictationErrors.LANGUAGE_UNAVAILABLE))
        assertEquals(DictationEvent.Failed(offlineMissing = true), event(DictationErrors.LANGUAGE_NOT_SUPPORTED))
    }

    @Test
    fun `network errors mean a missing offline pack only when the phone is offline`() {
        for (code in listOf(DictationErrors.NETWORK, DictationErrors.NETWORK_TIMEOUT, DictationErrors.SERVER)) {
            assertEquals(DictationEvent.Failed(offlineMissing = true), event(code, online = false))
            assertEquals(DictationEvent.Failed(offlineMissing = false), event(code, online = true))
        }
    }

    @Test
    fun `silence is a plain failure, unless something was heard`() {
        assertEquals(DictationEvent.Failed(offlineMissing = false), event(DictationErrors.NO_MATCH))
        assertEquals(DictationEvent.Failed(offlineMissing = false), event(DictationErrors.SPEECH_TIMEOUT))
        assertEquals(DictationEvent.Final("le survol aide"), event(DictationErrors.SPEECH_TIMEOUT, partial = "le survol aide"))
        assertEquals(DictationEvent.Final("le survol aide"), event(DictationErrors.NO_MATCH, partial = "le survol aide"))
    }

    @Test
    fun `other errors, like a missing permission, are plain failures`() {
        for (code in listOf(3, 5, 8, 9, 10, 11)) assertEquals(DictationEvent.Failed(offlineMissing = false), event(code, online = false, partial = "x"))
    }

    @Test
    fun `languages become locale tags`() {
        assertEquals("fr-FR", DictationErrors.languageTag("fr"))
        assertEquals("en-US", DictationErrors.languageTag("en"))
        assertEquals("ja", DictationErrors.languageTag("ja"))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceRepositoryTest {
    @get:Rule
    val temp = TemporaryFolder()

    private class FakeScanner(var result: ScanResult = ScanResult(emptyList(), emptyList())) : SystemVoiceScanner {
        var scans = 0

        override suspend fun scan(): ScanResult {
            scans++
            return result
        }
    }

    private class FakeSamples : SamplePlayer {
        val played = mutableListOf<File>()
        var gate: CompletableDeferred<Unit>? = null
        var stopped = 0

        override suspend fun play(file: File) {
            played += file
            gate?.await()
        }

        override fun stop() {
            stopped++
        }
    }

    private class FakeBenchmarks : BenchmarkStore {
        val values = mutableMapOf<String, Float>()

        override fun all() = values.toMap()

        override fun put(voiceId: String, realTimeFactor: Float) {
            values[voiceId] = realTimeFactor
        }

        override fun remove(voiceId: String) {
            values.remove(voiceId)
        }
    }

    private class FakeOpener : SystemSettingsOpener {
        val opened = mutableListOf<String?>()

        override fun openVoiceSettings(enginePackage: String?) {
            opened += enginePackage
        }
    }

    private class FakeNetwork(var unmetered: Boolean = true) : NetworkMonitor {
        override fun isUnmetered() = unmetered

        override fun isOnline() = true
    }

    private class FakeDownloader(val store: ModelStore) : PackageDownloader {
        var result: DownloadResult = DownloadResult.Success
        var gate: CompletableDeferred<Unit>? = null
        val calls = mutableListOf<Pair<String, Boolean>>()
        var cancelled = 0
        var crash: Exception? = null

        override suspend fun download(pack: ModelPackage, allowMetered: Boolean, onProgress: (Float) -> Unit): DownloadResult {
            calls += pack.id to allowMetered
            onProgress(0.5f)
            crash?.let { throw it }
            try {
                gate?.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancelled++
                throw e
            }
            if (result == DownloadResult.Success) install(pack)
            return result
        }

        fun install(pack: ModelPackage) {
            val dir = store.dir(pack.id)
            File(dir, "data.bin").also { it.parentFile?.mkdirs() }.writeBytes(byteArrayOf(1, 2, 3))
            File(dir, ModelStore.READY_MARKER).writeText("ready")
        }
    }

    private inner class Harness(scope: TestScope, val settings: FakeSettings = FakeSettings()) {
        val store = ModelStore(File(temp.root, "voices"))
        val scanner = FakeScanner()
        val downloader = FakeDownloader(store)
        val synth = FakeSynthesiser()
        val cache = AudioCache(File(temp.root, "cache"))
        val benchmarks = FakeBenchmarks()
        val samples = FakeSamples()
        val network = FakeNetwork()
        val opener = FakeOpener()
        val deleted = mutableListOf<String>()
        var previews = 0
        val ticks = ArrayDeque(listOf(0L, 500_000_000L, 1_000_000_000L, 1_500_000_000L))
        val latest = MutableStateFlow<List<VoiceInfo>>(emptyList())
        private val engineScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scope.testScheduler))
        val repo =
            VoiceRepositoryImpl(
                scope = engineScope,
                texts = FakeTexts,
                settings = settings,
                scanner = scanner,
                store = store,
                downloader = downloader,
                synthesiser = synth,
                cache = cache,
                benchmarks = benchmarks,
                samples = samples,
                network = network,
                settingsOpener = opener,
                workDir = File(temp.root, "work"),
                onVoiceDeleted = { deleted += it },
                onPreviewStarting = { previews++ },
                io = StandardTestDispatcher(scope.testScheduler),
                nanoTime = { ticks.removeFirstOrNull() ?: 0L },
            )

        init {
            engineScope.launch { repo.voices.collect { latest.value = it } }
        }

        fun voice(id: String) = latest.value.firstOrNull { it.id == id }

        fun markInstalled(packageId: String) = downloader.install(VoiceCatalogue.pack(packageId)!!)
    }

    private val google = SystemVoicePolicy.GOOGLE_ENGINE

    private fun googleVoice(name: String, locale: String = "fr-FR", notInstalled: Boolean = false) =
        SystemVoiceCandidate(google, "Services vocaux Google", name, locale, 400, false, notInstalled)

    private val vlf = "sys:$google:fr-fr-x-vlf-local"

    @Test
    fun `looking at the voices scans the phone once and lists the catalogue too`() =
        runTest {
            val h = Harness(this)
            h.scanner.result = ScanResult(emptyList(), listOf(googleVoice("fr-fr-x-vlf-local")))
            advanceUntilIdle()
            assertEquals(1, h.scanner.scans)
            assertEquals(VoiceStatus.READY, h.voice(vlf)?.status)
            assertEquals(VoiceStatus.NOT_DOWNLOADED, h.voice("kokoro-fr-ff_siwis")?.status)
            h.repo.refresh()
            assertEquals(2, h.scanner.scans)
        }

    @Test
    fun `refresh sees a voice that was installed in the meantime`() =
        runTest {
            val h = Harness(this)
            h.scanner.result = ScanResult(emptyList(), listOf(googleVoice("fr-fr-x-frd-local", notInstalled = true)))
            advanceUntilIdle()
            assertEquals(VoiceStatus.NOT_INSTALLED, h.voice("sys:$google:fr-fr-x-frd-local")?.status)
            h.scanner.result = ScanResult(emptyList(), listOf(googleVoice("fr-fr-x-frd-local")))
            h.repo.refresh()
            advanceUntilIdle()
            assertEquals(VoiceStatus.READY, h.voice("sys:$google:fr-fr-x-frd-local")?.status)
        }

    @Test
    fun `select accepts the voice and makes it the one of its language`() =
        runTest {
            val h = Harness(this)
            h.scanner.result = ScanResult(emptyList(), listOf(googleVoice("fr-fr-x-vlf-local")))
            assertEquals(AudioAvailability.NEEDS_VALIDATION, h.repo.availability("fr"))
            h.repo.select(vlf)
            advanceUntilIdle()
            val s = h.settings.current()
            assertEquals(mapOf("fr" to vlf), s.selectedVoices)
            assertEquals(setOf(vlf), s.validatedVoices)
            assertEquals(AudioAvailability.READY, h.repo.availability("fr"))
            assertTrue(h.voice(vlf)?.validated == true)
            assertEquals(vlf, h.repo.selected("fr").first()?.id)
            assertEquals(vlf, h.repo.voiceForPlayback("fr")?.id)
            assertNull(h.repo.voiceForPlayback("en"))
            // A voice of the phone is not measured.
            assertTrue(h.benchmarks.values.isEmpty())
        }

    @Test
    fun `select ignores a voice that is not ready`() =
        runTest {
            val h = Harness(this)
            h.scanner.result = ScanResult(emptyList(), listOf(googleVoice("fr-fr-x-frd-local", notInstalled = true)))
            h.repo.select("kokoro-fr-ff_siwis")
            h.repo.select("sys:$google:fr-fr-x-frd-local")
            h.repo.select("no-such-voice")
            advanceUntilIdle()
            assertEquals(AppSettings(), h.settings.current())
            assertEquals(AudioAvailability.NEEDS_DOWNLOAD, h.repo.availability("fr"))
        }

    @Test
    fun `selecting a downloaded model measures its speed once`() =
        runTest {
            val h = Harness(this)
            h.markInstalled("kokoro-multi-lang-v1_0-int8")
            h.repo.refresh()
            h.repo.select("kokoro-fr-ff_siwis")
            advanceUntilIdle()
            val seconds = 0.5
            val audioSeconds = SampleTexts.benchmark("fr").length * 0.019
            val expected = (seconds / audioSeconds).toFloat()
            assertEquals(expected, h.benchmarks.values.getValue("kokoro-fr-ff_siwis"), 0.001f)
            assertEquals(expected, h.voice("kokoro-fr-ff_siwis")?.realTimeFactor ?: -1f, 0.001f)
            // The warm-up sentence, then the measured one.
            assertEquals(listOf(SampleTexts.warmUp("fr"), SampleTexts.benchmark("fr")), h.synth.texts)
            h.repo.select("kokoro-fr-ff_siwis")
            advanceUntilIdle()
            assertEquals(2, h.synth.texts.size)
        }

    @Test
    fun `the speed of a voice that is not ready is not measured`() =
        runTest {
            val h = Harness(this)
            assertNull(h.repo.benchmark("kokoro-fr-ff_siwis"))
            assertTrue(h.synth.texts.isEmpty())
        }

    @Test
    fun `a failing voice gives no speed`() =
        runTest {
            val h = Harness(this)
            h.markInstalled("kokoro-multi-lang-v1_0-int8")
            h.repo.refresh()
            h.synth.failWith = SynthesisException(AudioError.VOICE_FAILED, "boom")
            assertNull(h.repo.benchmark("kokoro-fr-ff_siwis"))
            assertTrue(h.benchmarks.values.isEmpty())
        }

    @Test
    fun `a sample is spoken in the language of the voice, kept, and played`() =
        runTest {
            val h = Harness(this)
            h.scanner.result = ScanResult(emptyList(), listOf(googleVoice("fr-fr-x-vlf-local")))
            h.repo.preview(vlf)
            assertEquals(listOf(SampleTexts.sample("fr")), h.synth.texts)
            assertEquals(1, h.samples.played.size)
            assertTrue(Wav.parse(h.samples.played.single()) != null)
            assertEquals(1, h.previews)
            h.repo.preview(vlf)
            assertEquals(1, h.synth.texts.size) // the sample is already there
            assertEquals(2, h.samples.played.size)
        }

    @Test
    fun `a sample of a voice that is not ready is not played`() =
        runTest {
            val h = Harness(this)
            h.repo.preview("kokoro-fr-ff_siwis")
            assertTrue(h.samples.played.isEmpty())
            assertTrue(h.synth.texts.isEmpty())
        }

    @Test
    fun `stopping the preview stops the sound and ends the call`() =
        runTest {
            val h = Harness(this)
            h.scanner.result = ScanResult(emptyList(), listOf(googleVoice("fr-fr-x-vlf-local")))
            h.samples.gate = CompletableDeferred()
            val call = launch { h.repo.preview(vlf) }
            advanceUntilIdle()
            assertEquals(1, h.samples.played.size)
            assertTrue(call.isActive)
            h.repo.stopPreview()
            advanceUntilIdle()
            assertTrue(h.samples.stopped >= 1)
            assertFalse(call.isActive)
        }

    @Test
    fun `a download shows its progress, then the voice is ready, for every voice of the model`() =
        runTest {
            val h = Harness(this)
            h.downloader.gate = CompletableDeferred()
            h.repo.download("kokoro-fr-ff_siwis")
            advanceUntilIdle()
            val v = h.voice("kokoro-fr-ff_siwis")
            assertEquals(VoiceStatus.DOWNLOADING, v?.status)
            assertEquals(0.5f, v?.downloadProgress)
            assertEquals(VoiceStatus.DOWNLOADING, h.voice("kokoro-en-af_heart")?.status)
            h.downloader.gate?.complete(Unit)
            advanceUntilIdle()
            assertEquals(VoiceStatus.READY, h.voice("kokoro-fr-ff_siwis")?.status)
            assertEquals(VoiceStatus.READY, h.voice("kokoro-en-af_heart")?.status)
            assertNull(h.voice("kokoro-fr-ff_siwis")?.downloadProgress)
            // Asking again for a model that is there does nothing.
            h.repo.download("kokoro-fr-ff_siwis")
            advanceUntilIdle()
            assertEquals(1, h.downloader.calls.size)
        }

    @Test
    fun `mobile data is allowed only if the call or the person's setting says so`() =
        runTest {
            val h = Harness(this)
            h.repo.download("piper-fr_FR-tom-medium")
            advanceUntilIdle()
            h.repo.download("piper-fr_FR-siwis-medium", allowMetered = true)
            advanceUntilIdle()
            h.settings.update { it.copy(wifiOnlyDownloads = false) }
            h.repo.download("piper-en_US-john-medium")
            advanceUntilIdle()
            assertEquals(
                listOf("piper-fr_FR-tom-medium" to false, "piper-fr_FR-siwis-medium" to true, "piper-en_US-john-medium" to true),
                h.downloader.calls,
            )
        }

    @Test
    fun `why a download failed is put in front of the note of the voice, and goes at the next try`() =
        runTest {
            val h = Harness(this)
            h.downloader.result = DownloadResult.Failed(DownloadFailure.METERED)
            h.repo.download("piper-fr_FR-tom-medium")
            advanceUntilIdle()
            val tom = h.voice("piper-fr_FR-tom-medium")
            assertEquals(VoiceStatus.NOT_DOWNLOADED, tom?.status)
            assertNull(tom?.downloadProgress)
            assertTrue(tom?.note.orEmpty().startsWith(FakeTexts.get(R.string.speech_failure_metered)))
            h.downloader.result = DownloadResult.Failed(DownloadFailure.NO_SPACE, bytes = 120_500_000L)
            h.repo.download("piper-fr_FR-tom-medium")
            advanceUntilIdle()
            val expected = FakeTexts.get(R.string.speech_failure_no_space, FakeTexts.get(R.string.speech_size_mb, 121))
            assertTrue(h.voice("piper-fr_FR-tom-medium")?.note.orEmpty().startsWith(expected))
            h.downloader.result = DownloadResult.Success
            h.repo.download("piper-fr_FR-tom-medium")
            advanceUntilIdle()
            assertEquals(VoiceStatus.READY, h.voice("piper-fr_FR-tom-medium")?.status)
            assertEquals(FakeTexts.get(R.string.speech_note_piper_fr_tom), h.voice("piper-fr_FR-tom-medium")?.note)
        }

    @Test
    fun `an unexpected exception in the download is a sentence for the person, not a crash`() =
        runTest {
            val h = Harness(this)
            h.downloader.crash = IllegalStateException("the file system said no")
            h.repo.download("piper-fr_FR-tom-medium")
            advanceUntilIdle()
            val tom = h.voice("piper-fr_FR-tom-medium")
            assertEquals(VoiceStatus.NOT_DOWNLOADED, tom?.status)
            assertNull(tom?.downloadProgress)
            assertTrue(tom?.note.orEmpty().startsWith(FakeTexts.get(R.string.speech_failure_other)))
            // The next try is possible.
            h.downloader.crash = null
            h.repo.download("piper-fr_FR-tom-medium")
            advanceUntilIdle()
            assertEquals(VoiceStatus.READY, h.voice("piper-fr_FR-tom-medium")?.status)
        }

    @Test
    fun `cancelling a download stops it and forgets it`() =
        runTest {
            val h = Harness(this)
            h.downloader.gate = CompletableDeferred()
            h.repo.download("piper-fr_FR-tom-medium")
            advanceUntilIdle()
            assertEquals(VoiceStatus.DOWNLOADING, h.voice("piper-fr_FR-tom-medium")?.status)
            val partial = h.store.partialFile(VoiceCatalogue.pack("piper-fr_FR-tom-medium")!!)
            partial.parentFile?.mkdirs()
            partial.writeBytes(ByteArray(10))
            h.repo.cancelDownload("piper-fr_FR-tom-medium")
            advanceUntilIdle()
            assertEquals(1, h.downloader.cancelled)
            assertEquals(VoiceStatus.NOT_DOWNLOADED, h.voice("piper-fr_FR-tom-medium")?.status)
            assertFalse(partial.exists())
        }

    @Test
    fun `deleting a model frees its files and its cached sentences, and tells the player`() =
        runTest {
            val h = Harness(this)
            h.markInstalled("kokoro-multi-lang-v1_0-int8")
            h.repo.refresh()
            advanceUntilIdle()
            assertEquals(VoiceStatus.READY, h.voice("kokoro-fr-ff_siwis")?.status)
            val cached = h.cache.fileFor("doc", "kokoro-fr-ff_siwis", io.github.benidrissa.lectio.model.SpeechKind.TEXT, "Bonjour.")
            cached.parentFile?.mkdirs()
            cached.writeBytes(ByteArray(10))
            val other = h.cache.fileFor("doc", "piper-fr_FR-tom-medium", io.github.benidrissa.lectio.model.SpeechKind.TEXT, "Bonjour.")
            other.writeBytes(ByteArray(10))
            h.benchmarks.put("kokoro-fr-ff_siwis", 0.4f)
            h.repo.delete("kokoro-fr-ff_siwis")
            advanceUntilIdle()
            assertFalse(h.store.dir("kokoro-multi-lang-v1_0-int8").exists())
            assertFalse(cached.exists())
            assertTrue(other.exists())
            assertTrue(h.benchmarks.values.isEmpty())
            assertEquals(VoiceStatus.NOT_DOWNLOADED, h.voice("kokoro-fr-ff_siwis")?.status)
            assertEquals(VoiceStatus.NOT_DOWNLOADED, h.voice("kokoro-en-af_heart")?.status)
            assertEquals(VoiceCatalogue.voicesOf("kokoro-multi-lang-v1_0-int8").map { it.id }.toSet(), h.deleted.toSet())
        }

    @Test
    fun `a voice of the phone cannot be deleted`() =
        runTest {
            val h = Harness(this)
            h.scanner.result = ScanResult(emptyList(), listOf(googleVoice("fr-fr-x-vlf-local")))
            h.repo.refresh()
            h.repo.delete(vlf)
            advanceUntilIdle()
            assertTrue(h.deleted.isEmpty())
            assertEquals(VoiceStatus.READY, h.voice(vlf)?.status)
        }

    @Test
    fun `a deleted model that was chosen is no longer used for playback`() =
        runTest {
            val h = Harness(this)
            h.markInstalled("piper-fr_FR-tom-medium")
            h.repo.refresh()
            h.repo.select("piper-fr_FR-tom-medium")
            advanceUntilIdle()
            assertEquals("piper-fr_FR-tom-medium", h.repo.voiceForPlayback("fr")?.id)
            h.repo.delete("piper-fr_FR-tom-medium")
            advanceUntilIdle()
            assertNull(h.repo.voiceForPlayback("fr"))
            assertEquals(AudioAvailability.NEEDS_DOWNLOAD, h.repo.availability("fr"))
        }

    @Test
    fun `the system settings open on the engine that has a voice waiting to be installed`() =
        runTest {
            val h = Harness(this)
            h.scanner.result = ScanResult(emptyList(), listOf(googleVoice("fr-fr-x-vlf-local"), googleVoice("fr-fr-x-frd-local", notInstalled = true)))
            h.repo.refresh()
            h.repo.openSystemVoiceSettings()
            assertEquals(listOf<String?>(google), h.opener.opened)
        }

    @Test
    fun `without any voice of the phone the system settings still open`() =
        runTest {
            val h = Harness(this)
            h.repo.openSystemVoiceSettings()
            assertEquals(listOf<String?>(null), h.opener.opened)
        }

    @Test
    fun `a change on the phone is picked up after a short wait, once, and only for packages that can be engines`() =
        runTest {
            val h = Harness(this)
            h.repo.onSystemVoicesMayHaveChanged(null) // nobody has looked at the voices yet: nothing to read again
            advanceUntilIdle()
            assertEquals(1, h.scanner.scans) // the first look, by the list
            h.scanner.result = ScanResult(listOf(EngineSummary("com.vendor.engine", "Vendeur")), emptyList())
            h.repo.refresh()
            assertEquals(2, h.scanner.scans)
            repeat(3) { h.repo.onSystemVoicesMayHaveChanged(null) }
            advanceTimeBy(2_000)
            assertEquals(2, h.scanner.scans) // not before the wait is over
            advanceUntilIdle()
            assertEquals(3, h.scanner.scans) // three announcements, one reading
            h.repo.onSystemVoicesMayHaveChanged("com.example.game")
            advanceUntilIdle()
            assertEquals(3, h.scanner.scans)
            h.repo.onSystemVoicesMayHaveChanged("com.google.android.tts")
            advanceUntilIdle()
            assertEquals(4, h.scanner.scans)
            h.repo.onSystemVoicesMayHaveChanged("com.vendor.engine") // a known engine counts whatever its name
            advanceUntilIdle()
            assertEquals(5, h.scanner.scans)
        }

    @Test
    fun `the connection is asked of the monitor`() =
        runTest {
            val h = Harness(this)
            assertTrue(h.repo.isUnmetered())
            h.network.unmetered = false
            assertFalse(h.repo.isUnmetered())
        }
}
