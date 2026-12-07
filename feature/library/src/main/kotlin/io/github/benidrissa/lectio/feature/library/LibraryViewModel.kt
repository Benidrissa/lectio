package io.github.benidrissa.lectio.feature.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportService
import io.github.benidrissa.lectio.model.ImportStage
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.SourceKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where an import stands. It lives in the [LibraryViewModel], so a rotation does not interrupt it. */
internal sealed interface ImportUiState {
    data object Idle : ImportUiState

    data class Running(val request: ImportRequest, val stage: ImportStage, val fraction: Float?) : ImportUiState

    data class Failed(val request: ImportRequest, val error: ImportError, val detail: String?) : ImportUiState

    /** Done: the screen opens the document sheet, then calls [LibraryViewModel.importOpened]. */
    data class Succeeded(val documentId: String) : ImportUiState
}

/** One-off messages for the snackbar. */
internal enum class Notice { IMPORT_BUSY, ACTION_FAILED, DELETED }

internal data class LibraryUiState(
    /** True until the library has been read once, so that the welcome is not flashed at someone who has documents. */
    val loading: Boolean = true,
    val totalCount: Int = 0,
    /** The documents to show: filtered, most recent first. */
    val items: List<DocumentInfo> = emptyList(),
    val wordsPerMinute: Int = AppSettings().wordsPerMinute,
    val filters: LibraryFilters = LibraryFilters(),
    val typeCounts: Map<DocType, Int> = emptyMap(),
    val sourceCounts: Map<SourceKind, Int> = emptyMap(),
    val import: ImportUiState = ImportUiState.Idle,
    val notice: Notice? = null,
) {
    val showSearch: Boolean get() = totalCount >= SearchThreshold || filters.query.isNotEmpty()
    val showFilters: Boolean get() = totalCount >= FilterThreshold || filters.activeCount > 0
    val isEmptyLibrary: Boolean get() = !loading && totalCount == 0
    val hasNoMatch: Boolean get() = !loading && totalCount > 0 && items.isEmpty()
}

internal class LibraryViewModel(
    private val documents: DocumentRepository,
    importer: ImportService,
    settings: SettingsRepository,
) : ViewModel() {
    private val filters = MutableStateFlow(LibraryFilters())
    // The import runs in the process-wide runner, not in this view model: it must outlive the screen.
    private val runner = ImportRunner.of(importer)
    private val notice = MutableStateFlow<Notice?>(null)

    private val library: Flow<List<DocumentInfo>> = documents.observeAll().catch { emit(emptyList()) }
    private val wordsPerMinute: Flow<Int> =
        settings.settings.map { it.wordsPerMinute }.catch { emit(AppSettings().wordsPerMinute) }.distinctUntilChanged()

    val state: StateFlow<LibraryUiState> =
        combine(library, wordsPerMinute, filters, runner.state, notice) { all, wpm, f, imp, note ->
            LibraryUiState(
                loading = false,
                totalCount = all.size,
                items = all.visibleIn(f),
                wordsPerMinute = wpm,
                filters = f,
                typeCounts = all.groupingBy { it.docType }.eachCount(),
                sourceCounts = all.groupingBy { it.source }.eachCount(),
                import = imp,
                notice = note,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUiState())

    fun setQuery(query: String) = filters.update { it.copy(query = query) }

    fun setTypeFilter(type: DocType?) = filters.update { it.copy(type = type) }

    fun setSourceFilter(source: SourceKind?) = filters.update { it.copy(source = source) }

    fun clearFilters() = filters.update { LibraryFilters(query = it.query) }

    /** Starts an import, unless one is already running: two at once would only slow both. */
    fun startImport(request: ImportRequest) {
        if (!runner.start(request)) notifyImportBusy()
    }

    fun cancelImport() = runner.cancel()

    fun retryImport() {
        runner.retry()
    }

    fun dismissImport() = runner.dismiss()

    /** The screen has opened the document that the import produced. */
    fun importOpened() = runner.opened()

    /** The person asked for a second import while one runs: say so rather than ignore the touch. */
    fun notifyImportBusy() {
        notice.value = Notice.IMPORT_BUSY
    }

    fun noticeShown() {
        notice.value = null
    }

    fun rename(id: String, title: String) {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return
        act { documents.rename(id, trimmed) }
    }

    fun setFinished(id: String, finished: Boolean) = act { documents.setFinished(id, finished) }

    fun delete(id: String) = act(onSuccess = Notice.DELETED) { documents.delete(id) }

    private fun act(onSuccess: Notice? = null, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
                if (onSuccess != null) notice.value = onSuccess
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice.value = Notice.ACTION_FAILED
            }
        }
    }
}
