package io.github.benidrissa.lectio.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AiManager
import io.github.benidrissa.lectio.model.AiModelInfo
import io.github.benidrissa.lectio.model.AiPreference
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Which "Tester" button a result belongs to. */
internal enum class TestTarget { LOCAL, CLOUD }

internal sealed interface TestOutcome {
    data object Running : TestOutcome

    data class Answer(val text: String, val engine: AiEngineKind, val model: String) : TestOutcome

    /** [message] is the explanation of the model's own code when it gave one; [failure] picks a standard sentence otherwise. */
    data class Failed(val message: String?, val failure: LlmFailure?) : TestOutcome
}

internal data class AiUiState(
    val status: AiStatus = AiStatus(),
    val catalog: List<AiModelInfo> = emptyList(),
    /** The model waiting for the answer to "Vous n'êtes pas en Wi-Fi. Télécharger quand même ?". */
    val askMeteredFor: String? = null,
    /** The installed model waiting for the answer to "Supprimer le modèle ?". */
    val askDeleteFor: String? = null,
    val tests: Map<TestTarget, TestOutcome> = emptyMap(),
)

private data class AiTransient(
    val askMeteredFor: String? = null,
    /** The installed model waiting for the answer to "Supprimer le modèle ?". */
    val askDeleteFor: String? = null,
    val tests: Map<TestTarget, TestOutcome> = emptyMap(),
)

internal class AiViewModel(
    private val ai: AiManager,
    private val settings: SettingsRepository,
    /** True on Wi-Fi: the connection check lives with the voices, which the AI page shares the question with. */
    private val isUnmetered: () -> Boolean,
) : ViewModel() {
    private val transient = MutableStateFlow(AiTransient())

    val state: StateFlow<AiUiState> =
        combine(ai.status, transient) { status, t ->
            AiUiState(status, ai.catalog, t.askMeteredFor, t.askDeleteFor, t.tests)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), AiUiState(status = ai.status.value, catalog = ai.catalog))

    fun setPreference(preference: AiPreference) {
        viewModelScope.launch { softly { ai.setPreference(preference) } }
    }

    /** Starts a download, after one question when the connection is metered and the person asked for Wi-Fi only. */
    fun download(model: AiModelInfo) {
        viewModelScope.launch {
            val wifiOnly = softly { settings.current().wifiOnlyDownloads } ?: true
            if (wifiOnly && !isUnmetered()) {
                transient.update { it.copy(askMeteredFor = model.id) }
            } else {
                ai.downloadModel(model.id, allowMetered = !wifiOnly)
            }
        }
    }

    fun confirmMetered() {
        val id = transient.value.askMeteredFor ?: return
        transient.update { it.copy(askMeteredFor = null) }
        ai.downloadModel(id, allowMetered = true)
    }

    fun dismissMetered() {
        transient.update { it.copy(askMeteredFor = null) }
    }

    fun cancelDownload() {
        ai.cancelDownload()
    }

    fun importModel(uri: String) {
        ai.importModel(uri)
    }

    /** Makes an installed model the one that answers. What the previous one said when tested no longer describes the page. */
    fun selectModel(id: String) {
        transient.update { it.copy(tests = it.tests - TestTarget.LOCAL) }
        viewModelScope.launch { softly { ai.selectModel(id) } }
    }

    fun askDelete(id: String) {
        transient.update { it.copy(askDeleteFor = id) }
    }

    fun dismissDelete() {
        transient.update { it.copy(askDeleteFor = null) }
    }

    fun confirmDelete() {
        val id = transient.value.askDeleteFor ?: return
        transient.update { it.copy(askDeleteFor = null, tests = it.tests - TestTarget.LOCAL) }
        viewModelScope.launch { softly { ai.deleteModel(id) } }
    }

    fun setConsent(consent: Boolean) {
        viewModelScope.launch {
            softly { ai.setCloudConsent(consent) }
            if (!consent) transient.update { it.copy(tests = it.tests - TestTarget.CLOUD) }
        }
    }

    fun saveKey(key: String) {
        val clean = key.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch { softly { ai.setCloudKey(clean) } }
    }

    fun clearKey() {
        viewModelScope.launch {
            softly { ai.setCloudKey(null) }
            transient.update { it.copy(tests = it.tests - TestTarget.CLOUD) }
        }
    }

    /** Asks the model that answers now one short question, and keeps what it says (or why it could not) under the button pressed. */
    fun test(target: TestTarget) {
        viewModelScope.launch {
            setTest(target, TestOutcome.Running)
            val outcome =
                try {
                    val result = ai.selfTest()
                    result.fold(
                        onSuccess = { reply -> TestOutcome.Answer(reply.text.trim(), reply.engine, reply.model) },
                        onFailure = { e -> failed(e) },
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed(e)
                }
            setTest(target, outcome)
        }
    }

    private fun failed(e: Throwable): TestOutcome.Failed =
        TestOutcome.Failed(message = e.message?.takeIf { it.isNotBlank() }, failure = (e as? LlmException)?.failure)

    private fun setTest(target: TestTarget, outcome: TestOutcome) {
        transient.update { it.copy(tests = it.tests + (target to outcome)) }
    }
}
