package io.github.benidrissa.lectio.feature.feed

import androidx.annotation.StringRes
import io.github.benidrissa.lectio.model.Dictation
import io.github.benidrissa.lectio.model.DictationEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Why a dictation ended without text, and the line that says it. */
internal enum class DictationProblem(@StringRes val message: Int) {
    /** The phone has no offline speech pack for the language. */
    OFFLINE_PACK_MISSING(R.string.flux_dictation_offline_missing),

    /** The recogniser ran but heard nothing. */
    NOTHING_HEARD(R.string.flux_dictation_nothing_heard),
    OTHER(R.string.flux_dictation_failed),
}

/** What the dictation button and the live words show. */
internal sealed interface DictationUi {
    data object Idle : DictationUi

    /** [partial] holds the words recognised so far, shown live. */
    data class Listening(val partial: String = "") : DictationUi

    data class Failed(val problem: DictationProblem) : DictationUi
}

/**
 * One dictation at a time, driven from a view model's scope; the pattern of the practice screens, copied so that the two do not
 * depend on each other. Flux is the first screen of the app, so the speech stack is built by [provider] only when it is first
 * needed, on [dispatcher] and never on the main thread. A failure never throws: it becomes [DictationUi.Failed] and the typed way
 * stays open.
 */
internal class FluxDictation(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val provider: () -> Dictation,
) {
    private val mutable = MutableStateFlow<DictationUi>(DictationUi.Idle)
    val state: StateFlow<DictationUi> = mutable

    private val dictation: Dictation? by lazy {
        try {
            provider()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        }
    }

    private var job: Job? = null
    private var sink: ((String) -> Unit)? = null
    private var heard: String = ""

    /** Starts listening in [language]; the final text goes to [onText]. A dictation already running is dropped. */
    fun start(language: String, onText: (String) -> Unit) {
        job?.cancel()
        heard = ""
        sink = onText
        mutable.value = DictationUi.Listening()
        job =
            scope.launch {
                try {
                    val source = withContext(dispatcher) { dictation }
                    if (source == null) {
                        mutable.value = DictationUi.Failed(DictationProblem.OTHER)
                        return@launch
                    }
                    var ended = false
                    source.listen(language).collect { event ->
                        if (ended) return@collect
                        when (event) {
                            is DictationEvent.Partial -> {
                                heard = event.text
                                mutable.value = DictationUi.Listening(event.text)
                            }
                            is DictationEvent.Final -> {
                                ended = true
                                val text = event.text.trim()
                                if (text.isEmpty()) {
                                    mutable.value = DictationUi.Failed(DictationProblem.NOTHING_HEARD)
                                } else {
                                    onText(text)
                                    mutable.value = DictationUi.Idle
                                }
                            }
                            is DictationEvent.Failed -> {
                                ended = true
                                mutable.value =
                                    DictationUi.Failed(
                                        if (event.offlineMissing) DictationProblem.OFFLINE_PACK_MISSING else DictationProblem.OTHER,
                                    )
                            }
                        }
                    }
                    // The recogniser stopped without a verdict: keep what it had heard rather than lose it.
                    if (mutable.value is DictationUi.Listening) {
                        if (heard.isNotBlank()) onText(heard.trim())
                        mutable.value = DictationUi.Idle
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // No microphone permission, no recogniser service...: the person is told, and can type.
                    mutable.value = DictationUi.Failed(DictationProblem.OTHER)
                }
            }
    }

    /** The person pressed stop: what was heard so far is kept. */
    fun stop() {
        val wasListening = mutable.value is DictationUi.Listening
        val spoken = heard
        val target = sink
        end()
        if (wasListening && spoken.isNotBlank()) target?.invoke(spoken.trim())
    }

    /** The person left the question, or closed the note: listening stops and nothing is kept. */
    fun cancel() = end()

    private fun end() {
        job?.cancel()
        job = null
        sink = null
        heard = ""
        mutable.value = DictationUi.Idle
    }
}
