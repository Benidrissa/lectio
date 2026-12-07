package io.github.benidrissa.lectio.feature.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.benidrissa.lectio.model.BackupReport
import io.github.benidrissa.lectio.model.BackupService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate

internal enum class BackupWork { EXPORTING, IMPORTING }

internal sealed interface BackupOutcome {
    data class Exported(val report: BackupReport) : BackupOutcome

    data class Imported(val report: BackupReport) : BackupOutcome

    /** [message] is the sentence of the backup service itself (it is in French), or null for a failure without one. */
    data class Failed(val work: BackupWork, val message: String?) : BackupOutcome
}

internal data class BackupUiState(
    val working: BackupWork? = null,
    val outcome: BackupOutcome? = null,
)

/**
 * The export and the import. The passwords live here, not in the screen, so that a rotation (or the system file picker, which covers
 * the whole screen) does not lose them; they are wiped as soon as they have been used, and when the page is left.
 */
internal class BackupViewModel(
    private val backup: BackupService,
    private val today: () -> LocalDate = LocalDate::now,
) : ViewModel() {
    var password by mutableStateOf("")
    var confirmation by mutableStateOf("")

    /** The backup file the person picked, waiting for its password. */
    var importUri by mutableStateOf<String?>(null)
    var importPassword by mutableStateOf("")

    private val _state = MutableStateFlow(BackupUiState())
    val state: StateFlow<BackupUiState> = _state

    fun suggestedName(): String = backupFileName(today())

    fun exportProblem(): PasswordProblem? = passwordProblem(password, confirmation)

    /** Writes the backup to the place the person chose. Nothing happens while the two passwords do not agree. */
    fun export(targetUri: String) {
        if (_state.value.working != null || exportProblem() != null) return
        val chars = password.toCharArray()
        _state.update { BackupUiState(working = BackupWork.EXPORTING) }
        viewModelScope.launch {
            val result =
                try {
                    backup.export(targetUri, chars)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                } finally {
                    chars.fill('\u0000')
                }
            result.fold(
                onSuccess = {
                    password = ""
                    confirmation = ""
                    finish(BackupOutcome.Exported(it))
                },
                onFailure = { finish(BackupOutcome.Failed(BackupWork.EXPORTING, it.message?.takeIf { m -> m.isNotBlank() })) },
            )
        }
    }

    fun pickImport(uri: String) {
        importUri = uri
        importPassword = ""
    }

    fun cancelImport() {
        importUri = null
        importPassword = ""
    }

    /** Reads the picked file with the password typed for it, and merges it into the library. */
    fun import() {
        val uri = importUri ?: return
        if (_state.value.working != null || importPassword.isEmpty()) return
        val chars = importPassword.toCharArray()
        importUri = null
        importPassword = ""
        _state.update { BackupUiState(working = BackupWork.IMPORTING) }
        viewModelScope.launch {
            val result =
                try {
                    backup.import(uri, chars)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                } finally {
                    chars.fill('\u0000')
                }
            result.fold(
                onSuccess = { finish(BackupOutcome.Imported(it)) },
                onFailure = { finish(BackupOutcome.Failed(BackupWork.IMPORTING, it.message?.takeIf { m -> m.isNotBlank() })) },
            )
        }
    }

    private fun finish(outcome: BackupOutcome) {
        _state.update { BackupUiState(working = null, outcome = outcome) }
    }

    /** Forgets what was typed and the last result: called when the page is left. A running operation carries on with its own copy. */
    fun wipe() {
        password = ""
        confirmation = ""
        importUri = null
        importPassword = ""
        _state.update { if (it.working == null) BackupUiState() else it }
    }
}
