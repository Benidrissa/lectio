package io.github.benidrissa.lectio.speech.voices

import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.AudioAvailability
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.VoiceEngine
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.model.VoiceReadiness
import io.github.benidrissa.lectio.model.VoiceRepository
import io.github.benidrissa.lectio.model.VoiceStatus
import io.github.benidrissa.lectio.speech.R
import io.github.benidrissa.lectio.speech.Texts
import io.github.benidrissa.lectio.speech.audio.AudioCache
import io.github.benidrissa.lectio.speech.audio.Synthesiser
import io.github.benidrissa.lectio.speech.audio.Wav
import io.github.benidrissa.lectio.speech.catalog.VoiceCatalogue
import io.github.benidrissa.lectio.speech.embedded.DownloadFailure
import io.github.benidrissa.lectio.speech.embedded.DownloadResult
import io.github.benidrissa.lectio.speech.embedded.PackageDownloader
import io.github.benidrissa.lectio.speech.embedded.ModelStore
import io.github.benidrissa.lectio.speech.embedded.NetworkMonitor
import io.github.benidrissa.lectio.speech.system.ScanResult
import io.github.benidrissa.lectio.speech.system.SystemVoiceNaming
import io.github.benidrissa.lectio.speech.system.SystemVoicePolicy
import io.github.benidrissa.lectio.speech.system.SystemVoiceScanner
import io.github.benidrissa.lectio.speech.system.SystemVoiceVerdict
import io.github.benidrissa.lectio.speech.system.over
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The voices of the cascade of design 2.6 (see `VoiceCascade`): what the phone offers if it is good enough, the downloadable
 * neural models, the person's choice, and the measurements and downloads that go with them.
 */
internal class VoiceRepositoryImpl(
    private val scope: CoroutineScope,
    private val texts: Texts,
    private val settings: SettingsRepository,
    private val scanner: SystemVoiceScanner,
    private val store: ModelStore,
    private val downloader: PackageDownloader,
    private val synthesiser: Synthesiser,
    private val cache: AudioCache,
    private val benchmarks: BenchmarkStore,
    private val samples: SamplePlayer,
    private val network: NetworkMonitor,
    private val settingsOpener: SystemSettingsOpener,
    /** Where the sample and the benchmark sentences are written. */
    private val workDir: File,
    /** Called with the id of every voice whose files were just deleted, so that the player lets go of it. */
    private val onVoiceDeleted: (String) -> Unit = {},
    /** Called before a sample is played, so that a document that is being read is paused. */
    private val onPreviewStarting: () -> Unit = {},
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val nanoTime: () -> Long = System::nanoTime,
    /** The clock that says when a failed look at the phone's engines may be tried again. Apart from [nanoTime], which times a voice. */
    private val scanClock: () -> Long = System::nanoTime,
) : VoiceRepository {
    private val scan = MutableStateFlow<ScanResult?>(null)
    private val installed = MutableStateFlow<Set<String>>(emptySet())
    private val progress = MutableStateFlow<Map<String, Float>>(emptyMap())
    private val failures = MutableStateFlow<Map<String, String>>(emptyMap())
    private val realTimeFactors = MutableStateFlow<Map<String, Float>>(emptyMap())

    private val scanLock = Mutex()
    private val benchmarkLock = Mutex()
    private val downloads = HashMap<String, Job>()
    @Volatile private var previewJob: Job? = null

    private val inputs: Flow<VoiceListInputs> =
        combine(scan, installed, progress, failures, realTimeFactors) { scanned, ready, downloading, problems, factors ->
            VoiceListInputs(scanned?.candidates.orEmpty(), ready, downloading, problems, factors)
        }

    // The engines of the phone are bound only when somebody looks at the voices: not at every launch of the app.
    override val voices: StateFlow<List<VoiceInfo>> =
        combine(inputs, settings.settings) { i, s -> VoiceListBuilder.build(i, s, texts) }
            .onStart { scope.launch { ensureScanned() } }
            .stateIn(scope, SharingStarted.WhileSubscribed(stopTimeoutMillis = 60_000L), emptyList())

    init {
        scope.launch {
            withContext(io) {
                store.root.mkdirs()
                store.cleanLeftovers()
                installed.value = store.readyPackages()
                realTimeFactors.value = benchmarks.all()
            }
        }
    }

    private var changeJob: Job? = null

    /**
     * An engine or a package changed on the phone. If the voices were looked at before, they are read again a few seconds later
     * (several broadcasts in a row make one reading). Only packages that can be speech engines count.
     */
    fun onSystemVoicesMayHaveChanged(packageName: String?) {
        if (scan.value == null) return
        if (packageName != null) {
            val known = scan.value?.engines.orEmpty().any { it.packageName == packageName }
            if (!known && !SPEECH_PACKAGE.containsMatchIn(packageName)) return
        }
        changeJob?.cancel()
        changeJob =
            scope.launch {
                delay(3_000L)
                refresh()
            }
    }

    // A look at the phone that could not see its voices (the speech service or an engine did not answer in time, or the look
    // failed) is not kept for good: it would hide the voices until the app is restarted. The next question looks again: 20
    // seconds after a first failure, then twice as long after each further one in a row, up to a little over five minutes, so
    // that a phone whose engine never answers does not make every question wait for it.
    @Volatile private var scanRetryAt: Long? = null

    // Only read and written in scanNow, under scanLock.
    private var scanFailures = 0

    private fun scanIsStale(): Boolean = scanRetryAt?.let { scanClock() - it >= 0 } ?: false

    // At most one look in the background at a time.
    private val rescanning = AtomicBoolean(false)

    // Asked from several places at once (the list, a selection, the player): the phone is looked at once. The first look is
    // waited for. A later one, because the last was incomplete and its time has come, is made in the background: the caller is
    // served at once with what is known and the next question sees the new look.
    private suspend fun ensureScanned() {
        if (scan.value == null) {
            scanLock.withLock { if (scan.value == null) scanNow() }
        } else if (scanIsStale()) {
            rescanInBackground()
        }
    }

    private fun rescanInBackground() {
        if (!rescanning.compareAndSet(false, true)) return
        scope.launch {
            try {
                // Another look may have just finished: the time is checked again under the lock.
                scanLock.withLock { if (scanIsStale()) scanNow() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Nobody waits for this look: a failure here must not reach the uncaught-exception handler. The next question tries again.
            } finally {
                rescanning.set(false)
            }
        }
    }

    override suspend fun refresh() {
        scanLock.withLock { scanNow() }
    }

    private suspend fun scanNow() {
        val result =
            try {
                scanner.scan()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ScanResult(emptyList(), emptyList(), incomplete = true)
            }
        installed.value = withContext(io) { store.readyPackages() }
        // An engine that did not answer this time keeps the voices it had; the retry follows the look as it really was.
        scan.value = result.over(scan.value)
        if (result.incomplete) {
            scanRetryAt = scanClock() + (SCAN_RETRY_NANOS shl minOf(scanFailures, SCAN_RETRY_DOUBLINGS))
            scanFailures++
        } else {
            scanRetryAt = null
            scanFailures = 0
        }
    }

    // Judging a few hundred voices of an engine takes a little time: not on the main thread.
    private suspend fun snapshot(): Pair<List<VoiceInfo>, AppSettings> {
        val s = settings.current()
        val i =
            VoiceListInputs(scan.value?.candidates.orEmpty(), installed.value, progress.value, failures.value, realTimeFactors.value)
        return withContext(io) { VoiceListBuilder.build(i, s, texts) } to s
    }

    override fun selected(language: String): Flow<VoiceInfo?> =
        combine(voices, settings.settings) { list, s -> VoiceCascade.selected(list, s, language) }.distinctUntilChanged()

    override suspend fun availability(language: String): AudioAvailability = readiness(language).availability

    override suspend fun readiness(language: String): VoiceReadiness {
        ensureScanned()
        val (list, s) = snapshot()
        return VoiceCascade.readiness(list, s, language)
    }

    /** The voice that speaks a document in [language]: chosen, accepted and ready, else null (the player then reports NO_VOICE). */
    suspend fun voiceForPlayback(language: String): VoiceInfo? {
        val chosen = settings.current().selectedVoices[SystemVoiceNaming.language(language)]
        // A voice of the catalogue needs no look at the phone's engines.
        if (chosen == null || SystemVoiceNaming.isSystemId(chosen)) ensureScanned()
        val (list, s) = snapshot()
        return VoiceCascade.selected(list, s, language)
    }

    override suspend fun preview(voiceId: String) {
        ensureScanned()
        val voice = snapshot().first.firstOrNull { it.id == voiceId && it.status == VoiceStatus.READY } ?: return
        previewJob?.cancel()
        samples.stop()
        val job =
            scope.launch {
                onPreviewStarting()
                val text = SampleTexts.sample(voice.language)
                val file = File(workDir, "preview-${AudioCache.voiceKey(voice.id)}-${voice.language}.wav")
                try {
                    if (!cache.valid(file)) {
                        val temp = File(file.path + AudioCache.TEMP_SUFFIX)
                        try {
                            synthesiser.synthesise(voice, text, temp)
                            if (Wav.parse(temp) == null) return@launch
                            file.delete()
                            if (!temp.renameTo(file)) return@launch
                        } finally {
                            temp.delete()
                        }
                    }
                    samples.play(file)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Nothing to hear: the sample could not be produced or played.
                }
            }
        previewJob = job
        job.join()
    }

    override fun stopPreview() {
        previewJob?.cancel()
        samples.stop()
    }

    override suspend fun select(voiceId: String) {
        ensureScanned()
        val voice = snapshot().first.firstOrNull { it.id == voiceId } ?: return
        if (voice.status != VoiceStatus.READY) return
        settings.update {
            it.copy(
                selectedVoices = it.selectedVoices + (voice.language to voice.id),
                validatedVoices = it.validatedVoices + voice.id,
            )
        }
        // The speed check of an embedded model, once: the screen shows "plus vite que le temps réel" or not from realTimeFactor.
        if (voice.engine == VoiceEngine.EMBEDDED && realTimeFactors.value[voice.id] == null) {
            scope.launch { benchmark(voice.id) }
        }
    }

    override fun download(voiceId: String, allowMetered: Boolean) {
        val entry = VoiceCatalogue.voice(voiceId) ?: return
        val pack = VoiceCatalogue.packageOf(entry) ?: return
        synchronized(downloads) {
            if (downloads[pack.id]?.isActive == true) return
            if (pack.id in installed.value) return
            downloads[pack.id] =
                scope.launch {
                    // The person's own setting also counts: with "Wi-Fi seulement" off, mobile data is allowed.
                    val allow = allowMetered || !settings.current().wifiOnlyDownloads
                    failures.update { it - pack.id }
                    progress.update { it + (pack.id to 0f) }
                    try {
                        val result =
                            try {
                                downloader.download(pack, allow) { p -> progress.update { m -> m + (pack.id to p) } }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                // Whatever else goes wrong (a file system error, a refused connection): a sentence for the person, no crash.
                                DownloadResult.Failed(DownloadFailure.OTHER)
                            }
                        when (result) {
                            DownloadResult.Success -> installed.value = withContext(io) { store.readyPackages() }
                            is DownloadResult.Failed -> failures.update { it + (pack.id to failureText(result)) }
                        }
                    } finally {
                        progress.update { it - pack.id }
                    }
                }
        }
    }

    private fun failureText(failed: DownloadResult.Failed): String =
        when (failed.reason) {
            DownloadFailure.METERED -> texts.get(R.string.speech_failure_metered)
            DownloadFailure.NO_SPACE ->
                texts.get(R.string.speech_failure_no_space, texts.get(R.string.speech_size_mb, ((failed.bytes + 999_999L) / 1_000_000L).toInt()))
            DownloadFailure.NETWORK -> texts.get(R.string.speech_failure_network)
            DownloadFailure.CORRUPT -> texts.get(R.string.speech_failure_corrupt)
            DownloadFailure.OTHER -> texts.get(R.string.speech_failure_other)
        }

    override fun cancelDownload(voiceId: String) {
        val pack = VoiceCatalogue.voice(voiceId)?.let { VoiceCatalogue.packageOf(it) } ?: return
        val job = synchronized(downloads) { downloads[pack.id] }
        scope.launch {
            job?.cancelAndJoin()
            // The person gave up: the partial archive goes too (a failure keeps it, to resume).
            withContext(io) { store.discard(pack) }
            progress.update { it - pack.id }
            failures.update { it - pack.id }
        }
    }

    override suspend fun delete(voiceId: String) {
        val pack = VoiceCatalogue.voice(voiceId)?.let { VoiceCatalogue.packageOf(it) } ?: return // a voice of the phone is not ours to delete
        val job = synchronized(downloads) { downloads[pack.id] }
        job?.cancelAndJoin()
        val ids = VoiceCatalogue.voicesOf(pack.id).map { it.id }
        // Let go of the voice first: a model that is loaded or a sentence being played must not outlive its files.
        ids.forEach { onVoiceDeleted(it) }
        withContext(io) {
            store.delete(pack.id)
            store.discard(pack)
            ids.forEach {
                cache.deleteVoice(it)
                benchmarks.remove(it)
            }
        }
        realTimeFactors.update { it - ids.toSet() }
        installed.value = withContext(io) { store.readyPackages() }
    }

    override suspend fun benchmark(voiceId: String): Float? {
        ensureScanned()
        val voice = snapshot().first.firstOrNull { it.id == voiceId && it.status == VoiceStatus.READY } ?: return null
        return benchmarkLock.withLock {
            val warm = File(workDir, "bench-warm.wav")
            val file = File(workDir, "bench.wav")
            try {
                // The first sentence loads the model and is not timed: what is measured is the voice at work, not its start.
                synthesiser.synthesise(voice, SampleTexts.warmUp(voice.language), warm)
                val start = nanoTime()
                synthesiser.synthesise(voice, SampleTexts.benchmark(voice.language), file)
                val seconds = (nanoTime() - start) / 1e9
                val audioSeconds = (Wav.durationMs(file) ?: 0L) / 1000.0
                if (audioSeconds <= 0.0) {
                    null
                } else {
                    val factor = (seconds / audioSeconds).toFloat()
                    benchmarks.put(voice.id, factor)
                    realTimeFactors.update { it + (voice.id to factor) }
                    factor
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } finally {
                warm.delete()
                file.delete()
            }
        }
    }

    override fun isUnmetered(): Boolean = network.isUnmetered()

    override fun openSystemVoiceSettings() {
        val candidates = scan.value?.candidates.orEmpty()
        // The engine that has a good voice waiting to be installed, else Google's if it is there.
        val engine =
            candidates.firstOrNull { it.notInstalled && SystemVoicePolicy.judge(it) is SystemVoiceVerdict.Accepted }?.enginePackage
                ?: candidates.firstOrNull { it.enginePackage == SystemVoicePolicy.GOOGLE_ENGINE }?.enginePackage
        settingsOpener.openVoiceSettings(engine)
    }

    private companion object {
        val SPEECH_PACKAGE = Regex("tts|speech|voice|smt", RegexOption.IGNORE_CASE)

        /** How long a look at the phone that could not see its voices is kept before the next question looks again: 20 seconds at first. */
        const val SCAN_RETRY_NANOS = 20_000_000_000L

        /** The wait doubles after each failure in a row, this many times at most: 20 s, 40 s, 80 s, 160 s, then 320 s. */
        const val SCAN_RETRY_DOUBLINGS = 4
    }
}
