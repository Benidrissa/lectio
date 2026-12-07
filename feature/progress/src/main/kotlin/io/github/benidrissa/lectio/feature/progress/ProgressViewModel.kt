package io.github.benidrissa.lectio.feature.progress

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.benidrissa.lectio.model.ProgressRepository
import io.github.benidrissa.lectio.model.ProgressSummary
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

internal data class ProgressUiState(
    /** False until the figures have been read once. */
    val loaded: Boolean = false,
    val summary: ProgressSummary = ProgressSummary(),
)

/** The figures of the progress screen, followed from [ProgressRepository] while the screen is on. */
internal class ProgressViewModel(progress: ProgressRepository) : ViewModel() {
    val state: StateFlow<ProgressUiState> =
        progress
            .observe()
            .map { ProgressUiState(loaded = true, summary = it) }
            // A failing store gives an empty screen rather than a crash.
            .catch { emit(ProgressUiState(loaded = true)) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), ProgressUiState())

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
