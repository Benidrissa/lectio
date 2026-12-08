package io.github.benidrissa.lectio.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.benidrissa.lectio.model.AiManager
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.Translator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the translation page shows. [settings] is null until the first value is read. */
internal data class TranslationPageState(
    val settings: AppSettings? = null,
    val ai: AiStatus = AiStatus(),
    /** Bytes of translations kept on the phone; null until counted. */
    val storedBytes: Long? = null,
    val askClear: Boolean = false,
)

internal class TranslationViewModel(
    private val repository: SettingsRepository,
    ai: AiManager,
    private val translator: Translator,
) : ViewModel() {
    private val stored = MutableStateFlow<Long?>(null)
    private val asking = MutableStateFlow(false)

    val state: StateFlow<TranslationPageState> =
        combine(repository.settings.catch { emit(AppSettings()) }, ai.status, stored, asking) { settings, status, bytes, ask ->
            TranslationPageState(settings, status, bytes, ask)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), TranslationPageState())

    init {
        refreshStored()
    }

    private fun refreshStored() {
        viewModelScope.launch { stored.value = softly { translator.storedBytes() } ?: 0L }
    }

    fun update(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch { softly { repository.update(transform) } }
    }

    fun askClear() = asking.update { true }

    fun dismissClear() = asking.update { false }

    fun confirmClear() {
        asking.value = false
        viewModelScope.launch {
            softly { translator.clear(null) }
            stored.value = softly { translator.storedBytes() } ?: 0L
        }
    }
}
