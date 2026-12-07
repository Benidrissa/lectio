package io.github.benidrissa.lectio.feature.practice

import io.github.benidrissa.lectio.model.Dictation
import io.github.benidrissa.lectio.model.DictationEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Why a dictation ended without text. */
internal enum class DictationProblem {
    /** The phone has no offline speech pack for the language. */
    OFFLINE_PACK_MISSING,

    /** The recogniser ran but heard nothing. */
    NOTHING_HEARD,
    OTHER,
}

/** What the dictation button and the live words show. */
internal sealed interface DictationUi {
    data object Idle : DictationUi

    /** [partial] holds the words recognised so far, shown live. */
    data class Listening(val partial: String = "") : DictationUi

    data class Failed(val problem: DictationProblem) : DictationUi
}

/**
 * One dictation at a time, driven from a view model's scope. A failure never throws: it becomes [DictationUi.Failed] and the typed
 * way stays open. The text recognised is handed to the sink given to [start].
 */
internal class DictationSession(private val scope: CoroutineScope, private val dictation: Dictation) {
    private val mutable = MutableStateFlow<DictationUi>(DictationUi.Idle)
    val state: StateFlow<DictationUi> = mutable

    private var job: Job? = null
    private var sink: ((String) -> Unit)? = null
    private var heard: String = ""

    /** True when the phone has a speech recogniser at all. */
    val available: Boolean get() = attempt { dictation.available }.getOrDefault(false)

    /** Starts listening in [language]; the final text goes to [onText]. A dictation already running is dropped. */
    fun start(language: String, onText: (String) -> Unit) {
        job?.cancel()
        heard = ""
        sink = onText
        mutable.value = DictationUi.Listening()
        job =
            scope.launch {
                try {
                    var ended = false
                    dictation.listen(language).collect { event ->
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
                } catch (e: Exception) {
                    // No microphone permission, no recogniser service...: the person is told, and can type.
                    mutable.value = DictationUi.Failed(DictationProblem.OTHER)
                }
            }
    }

    /** The person pressed « Arrêter »: what was heard so far is kept. */
    fun stop() {
        val wasListening = mutable.value is DictationUi.Listening
        val spoken = heard
        val target = sink
        end()
        if (wasListening && spoken.isNotBlank()) target?.invoke(spoken.trim())
    }

    /** The person left the question: listening stops and nothing is kept. */
    fun cancel() = end()

    private fun end() {
        job?.cancel()
        job = null
        sink = null
        heard = ""
        mutable.value = DictationUi.Idle
    }
}
