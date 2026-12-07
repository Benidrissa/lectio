package io.github.benidrissa.lectio.feature.settings

import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AiManager
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.PronunciationRepository
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.model.VoiceRepository
import io.github.benidrissa.lectio.ui.LocalGraph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** How long a flow stays warm after the screen stops looking at it (a rotation takes far less). */
internal const val STOP_TIMEOUT_MS = 5_000L

/** Runs [block], and turns any failure into null so that a screen never crashes on a store that misbehaves. */
internal suspend fun <T> softly(block: suspend () -> T): T? =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

/** The preferences, read and written for the pages that only change settings (privacy, display, reminders). */
internal class SettingsViewModel(private val repository: SettingsRepository) : ViewModel() {
    /** Null until the first value is read, so that a screen never shows the defaults in place of the person's own choices. */
    val settings: StateFlow<AppSettings?> =
        repository.settings
            .map<AppSettings, AppSettings?> { it }
            .catch { emit(AppSettings()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    /** Changes the settings in a scope that outlives the page, so that a choice made just before leaving is not lost. */
    fun update(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch { softly { repository.update(transform) } }
    }
}

@Composable
internal fun settingsViewModel(): SettingsViewModel {
    val graph = LocalGraph.current
    return viewModel(factory = viewModelFactory { initializer { SettingsViewModel(graph.settings) } })
}

/** The ids of the voices in use, one per language: what the voices page marks and what the main page names. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun VoiceRepository.chosenVoices(): Flow<List<VoiceInfo>> =
    voices
        .map { list -> list.map { it.language }.distinct() }
        .distinctUntilChanged()
        .flatMapLatest { languages ->
            if (languages.isEmpty()) {
                flowOf(emptyList<VoiceInfo>())
            } else {
                combine(languages.map { selected(it) }) { chosen -> chosen.filterNotNull() }
            }
        }

/** What the main page says about each page. */
internal data class MainState(
    val settings: AppSettings = AppSettings(),
    /** The name of the voice in use, French first; null when none has been chosen. */
    val voiceName: String? = null,
    val engine: AiEngineKind = AiEngineKind.RULES,
    val dictionaryEntries: Int = 0,
    val loaded: Boolean = false,
)

internal class MainViewModel(
    settings: SettingsRepository,
    voices: VoiceRepository,
    ai: AiManager,
    pronunciation: PronunciationRepository,
) : ViewModel() {
    private val voiceName: Flow<String?> =
        voices.chosenVoices()
            .map { chosen -> (chosen.firstOrNull { it.language == "fr" } ?: chosen.firstOrNull())?.name }
            .catch { emit(null) }
    private val engine: Flow<AiEngineKind> = ai.status.map { activeEngine(it) }.distinctUntilChanged()
    private val entries: Flow<Int> = pronunciation.observe().map { it.size }.catch { emit(0) }

    val state: StateFlow<MainState> =
        combine(settings.settings.catch { emit(AppSettings()) }, voiceName, engine, entries) { s, name, e, n ->
            MainState(s, name, e, n, loaded = true)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), MainState())
}
