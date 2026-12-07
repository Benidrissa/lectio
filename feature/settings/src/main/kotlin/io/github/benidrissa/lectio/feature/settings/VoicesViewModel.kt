package io.github.benidrissa.lectio.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.VoiceEngine
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.model.VoiceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class VoicesUiState(
    val groups: List<LanguageGroup> = groupVoices(emptyList()),
    /** Ids of the voices in use. */
    val chosen: Set<String> = emptySet(),
    /** The voice whose sample is playing. */
    val previewing: String? = null,
    /** The voice whose speed is being measured after it was chosen. */
    val benchmarking: String? = null,
    /** Speeds measured here, for voices that the repository does not report one for. */
    val measured: Map<String, Float> = emptyMap(),
    /** Voices whose speed could not be measured. */
    val measureFailed: Set<String> = emptySet(),
    /** The voice waiting for the answer to "Vous n'êtes pas en Wi-Fi. Télécharger quand même ?". */
    val askMeteredFor: String? = null,
    /** The voice waiting for the answer to the question about deleting its model. */
    val askDeleteFor: String? = null,
) {
    fun voice(id: String?): VoiceInfo? = id?.let { wanted -> groups.firstNotNullOfOrNull { group -> group.voices.firstOrNull { it.id == wanted } } }

    /** The speed to tell the person about: the one the repository knows, else the one just measured. */
    fun speedOf(voice: VoiceInfo): Float? = voice.realTimeFactor ?: measured[voice.id]
}

/** Transient things only the page knows about (what is playing, which question is open). */
private data class Transient(
    val previewing: String? = null,
    val benchmarking: String? = null,
    val measured: Map<String, Float> = emptyMap(),
    val measureFailed: Set<String> = emptySet(),
    val askMeteredFor: String? = null,
    val askDeleteFor: String? = null,
)

internal class VoicesViewModel(
    private val voices: VoiceRepository,
    private val settings: SettingsRepository,
) : ViewModel() {
    private val transient = MutableStateFlow(Transient())
    private var previewJob: Job? = null

    val state: StateFlow<VoicesUiState> =
        combine(voices.voices, voices.chosenVoices().catch { emit(emptyList()) }, transient) { list, chosen, t ->
            VoicesUiState(
                groups = groupVoices(list),
                chosen = chosen.map { it.id }.toSet(),
                previewing = t.previewing,
                benchmarking = t.benchmarking,
                measured = t.measured,
                measureFailed = t.measureFailed,
                askMeteredFor = t.askMeteredFor,
                askDeleteFor = t.askDeleteFor,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), VoicesUiState())

    /** Looks again at what the phone offers: when the page opens and when the person comes back from the system settings. */
    fun refresh() {
        viewModelScope.launch { softly { voices.refresh() } }
    }

    fun preview(voiceId: String) {
        previewJob?.cancel()
        val job =
            viewModelScope.launch {
                transient.update { it.copy(previewing = voiceId) }
                try {
                    softly { voices.preview(voiceId) }
                } finally {
                    // A newer sample may have taken over meanwhile: only clear what is still ours.
                    transient.update { if (it.previewing == voiceId) it.copy(previewing = null) else it }
                }
            }
        previewJob = job
    }

    fun stopPreview() {
        previewJob?.cancel()
        previewJob = null
        transient.update { it.copy(previewing = null) }
        voices.stopPreview()
    }

    /** The person validated the voice by ear. A model that runs on the phone is then timed once, and the result shown. */
    fun use(voice: VoiceInfo) {
        stopPreview()
        viewModelScope.launch {
            softly { voices.select(voice.id) }
            if (voice.engine == VoiceEngine.EMBEDDED) measure(voice.id)
        }
    }

    private suspend fun measure(voiceId: String) {
        transient.update { it.copy(benchmarking = voiceId, measureFailed = it.measureFailed - voiceId) }
        try {
            val factor = softly { voices.benchmark(voiceId) }
            transient.update {
                if (factor != null) {
                    it.copy(measured = it.measured + (voiceId to factor))
                } else {
                    it.copy(measureFailed = it.measureFailed + voiceId)
                }
            }
        } finally {
            transient.update { if (it.benchmarking == voiceId) it.copy(benchmarking = null) else it }
        }
    }

    /**
     * Starts a download, after one question when the connection is metered and the person asked for Wi-Fi only. The model is never
     * downloaded on mobile data without a yes.
     */
    fun download(voice: VoiceInfo) {
        viewModelScope.launch {
            val wifiOnly = softly { settings.current().wifiOnlyDownloads } ?: true
            if (wifiOnly && !voices.isUnmetered()) {
                transient.update { it.copy(askMeteredFor = voice.id) }
            } else {
                voices.download(voice.id, allowMetered = !wifiOnly)
            }
        }
    }

    fun confirmMetered() {
        val id = transient.value.askMeteredFor ?: return
        transient.update { it.copy(askMeteredFor = null) }
        voices.download(id, allowMetered = true)
    }

    fun dismissMetered() {
        transient.update { it.copy(askMeteredFor = null) }
    }

    fun cancelDownload(voiceId: String) {
        voices.cancelDownload(voiceId)
    }

    fun askDelete(voiceId: String) {
        transient.update { it.copy(askDeleteFor = voiceId) }
    }

    fun dismissDelete() {
        transient.update { it.copy(askDeleteFor = null) }
    }

    fun confirmDelete() {
        val id = transient.value.askDeleteFor ?: return
        transient.update { it.copy(askDeleteFor = null) }
        viewModelScope.launch { softly { voices.delete(id) } }
    }

    fun openSystemVoiceSettings() {
        try {
            voices.openSystemVoiceSettings()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // No settings screen to open on this phone: the explanation on the card still stands.
        }
    }

    override fun onCleared() {
        voices.stopPreview()
    }
}
