package io.github.benidrissa.lectio.feature.library

import io.github.benidrissa.lectio.model.DocumentParseException
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.ImportService
import io.github.benidrissa.lectio.model.ImportStage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

/**
 * Runs the imports. It lives as long as the process and not as long as a screen: importing a 400 MB textbook takes minutes, and
 * leaving the library tab (or turning the phone) must neither stop it nor lose its result. The screen only watches [state].
 */
internal class ImportRunner(
    val importer: ImportService,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    private val mutableState = MutableStateFlow<ImportUiState>(ImportUiState.Idle)
    private var job: Job? = null

    val state: StateFlow<ImportUiState> get() = mutableState

    /** Starts [request] and returns true, or returns false when an import is already running (two at once would only slow both). */
    fun start(request: ImportRequest): Boolean {
        if (mutableState.value is ImportUiState.Running) return false
        mutableState.value = ImportUiState.Running(request, initialStage(request), null)
        job =
            scope.launch {
                var outcome: ImportUiState? = null
                try {
                    // Stops at the first result, so that a flow that stays open after Done cannot hold the card on screen.
                    progressOf(request).firstOrNull { progress ->
                        when (progress) {
                            is ImportProgress.Working ->
                                mutableState.value = ImportUiState.Running(request, progress.stage, progress.fraction?.coerceIn(0f, 1f))
                            is ImportProgress.Done -> outcome = ImportUiState.Succeeded(progress.document.id)
                            is ImportProgress.Failed ->
                                outcome = ImportUiState.Failed(request, progress.error, cleanDetail(progress.detail))
                        }
                        progress !is ImportProgress.Working
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: OutOfMemoryError) {
                    outcome = ImportUiState.Failed(request, ImportError.TOO_LARGE, null)
                } catch (e: LinkageError) {
                    outcome = ImportUiState.Failed(request, ImportError.UNKNOWN, null)
                } catch (e: DocumentParseException) {
                    outcome = ImportUiState.Failed(request, e.error, cleanDetail(e.message))
                } catch (e: Exception) {
                    outcome = ImportUiState.Failed(request, ImportError.UNKNOWN, cleanDetail(e.message))
                }
                mutableState.value = outcome ?: ImportUiState.Failed(request, ImportError.UNKNOWN, null)
            }
        return true
    }

    private fun progressOf(request: ImportRequest): Flow<ImportProgress> =
        when (request) {
            is ImportRequest.FromUri -> importer.importUri(request.uri, request.source)
            is ImportRequest.FromUrl -> importer.importUrl(request.url)
            is ImportRequest.FromText -> importer.importText(request.title, request.text)
        }

    private fun initialStage(request: ImportRequest): ImportStage =
        when (request) {
            is ImportRequest.FromUrl -> ImportStage.DOWNLOADING
            is ImportRequest.FromUri -> ImportStage.READING
            is ImportRequest.FromText -> ImportStage.ANALYZING
        }

    fun cancel() {
        if (mutableState.value !is ImportUiState.Running) return
        job?.cancel()
        job = null
        mutableState.value = ImportUiState.Idle
    }

    fun retry(): Boolean {
        val failed = mutableState.value as? ImportUiState.Failed ?: return false
        mutableState.value = ImportUiState.Idle
        return start(failed.request)
    }

    fun dismiss() {
        if (mutableState.value !is ImportUiState.Running) mutableState.value = ImportUiState.Idle
    }

    /** The screen has opened the document that the import produced. */
    fun opened() {
        if (mutableState.value is ImportUiState.Succeeded) mutableState.value = ImportUiState.Idle
    }

    companion object {
        private val lock = Any()
        private var current: ImportRunner? = null

        /** The runner of [importer]: always the same one for the importer of the running app. */
        fun of(importer: ImportService): ImportRunner =
            synchronized(lock) {
                current?.takeIf { it.importer === importer } ?: ImportRunner(importer).also { current = it }
            }
    }
}

/** Keeps a technical detail short enough for a card and drops it when blank. */
internal fun cleanDetail(detail: String?): String? = detail?.trim()?.takeIf { it.isNotEmpty() }?.let { if (it.length > MaxDetailLength) it.take(MaxDetailLength) + "…" else it }

private const val MaxDetailLength = 200
