package io.github.benidrissa.lectio.feature.reader

import io.github.benidrissa.lectio.highlight.KeyPlan
import io.github.benidrissa.lectio.highlight.KeySentences
import io.github.benidrissa.lectio.model.CloudModel
import io.github.benidrissa.lectio.model.LlmClient
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The sentences an AI chooses for the skim mode, on the page being read: instead of the first sentence of each paragraph, the one
 * that carries its idea. This is the first, measuring step of the idea: one request per touch of a button, for the paragraphs on
 * screen and nothing else, and the figures the person needs to judge it (what it cost, how long it took, in how many paragraphs the
 * choice differs from the first sentence). Nothing is sent by itself and nothing is stored: the choices live as long as the screen.
 *
 * A paragraph already sent during the visit is not sent again, answered or not.
 */
internal class KeySentenceController(
    llm: LlmClient?,
    private val scope: CoroutineScope,
    private val state: () -> ReaderState,
    private val update: ((ReaderState) -> ReaderState) -> Unit,
    private val viewport: () -> IntRange,
    private val compute: CoroutineDispatcher,
    /** Milliseconds, to time a request. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val engine: KeySentences? = llm?.let { KeySentences(it) }
    private var job: Job? = null

    /** True when an AI is wired at all: otherwise the reader does not show the way here. */
    val offered: Boolean get() = engine != null

    private fun change(transform: (KeySentencesUi) -> KeySentencesUi) = update { it.copy(keys = transform(it.keys)) }

    /** The button of the skim mode and the line of the menu: says what would be sent, and waits for the person. */
    fun openSheet() {
        val engine = engine ?: return
        update { it.copy(sheet = ReaderSheet.KeySentences) }
        scope.launch {
            val ready = safe { engine.ready() } ?: false
            change { it.copy(ready = ready) }
            if (state().keys.phase != KeyPhase.ASKING) refreshOffer()
        }
    }

    fun setModel(model: CloudModel) {
        if (state().keys.phase == KeyPhase.ASKING) return
        change { it.copy(model = model) }
    }

    /** The switch that puts the first sentences back, to compare, and the AI's again. */
    fun setShown(shown: Boolean) = change { it.copy(shown = shown) }

    /** « Demander à l'IA »: one request for the paragraphs on screen that were not sent yet. */
    fun ask() {
        val engine = engine ?: return
        if (job?.isActive == true) return
        job =
            scope.launch {
                val snapshot = state()
                val content = snapshot.content ?: return@launch
                val plan = planNow(engine) ?: return@launch
                if (plan.isEmpty) {
                    showOffer(plan)
                    return@launch
                }
                val model = snapshot.keys.model
                change { it.copy(phase = KeyPhase.ASKING, error = null) }
                val started = clock()
                try {
                    val outcome = engine.ask(content, plan, model)
                    val usage = outcome.usage
                    val figures =
                        KeyFigures(
                            asked = outcome.asked.size,
                            answered = outcome.picks.size,
                            moved = outcome.moved,
                            millis = (clock() - started).coerceAtLeast(0),
                            costUsd = outcome.costUsd,
                            model = outcome.model,
                            inputTokens = usage?.let { it.inputTokens + it.cacheReadTokens + it.cacheWriteTokens },
                            outputTokens = usage?.outputTokens,
                            thinkingTokens = usage?.thinkingTokens,
                        )
                    change {
                        it.copy(
                            picks = it.picks + outcome.picks,
                            asked = it.asked + outcome.asked,
                            shown = true,
                            phase = KeyPhase.DONE,
                            last = figures,
                            spentUsd = it.spentUsd + (outcome.costUsd ?: 0.0),
                            requests = it.requests + 1,
                        )
                    }
                } catch (e: CancellationException) {
                    // The screen was left while the model was answering: the request may be billed all the same, and nothing counts it.
                    change { if (it.phase == KeyPhase.ASKING) it.copy(phase = KeyPhase.IDLE) else it }
                    throw e
                } catch (e: LlmException) {
                    val billed = engine.billed(e, model)
                    change {
                        it.copy(
                            phase = KeyPhase.FAILED,
                            ready = if (e.failure == LlmFailure.NOT_READY || e.failure == LlmFailure.UNAUTHORIZED) false else it.ready,
                            error = e.message.orEmpty(),
                            spentUsd = it.spentUsd + (billed ?: 0.0),
                            // A request the service answered and billed counts as sent, whatever it answered.
                            requests = it.requests + if (billed != null) 1 else 0,
                        )
                    }
                } catch (e: Exception) {
                    // Every known failure is an LlmException; this is for the one nobody foresaw. The reader goes on as it was.
                    change { it.copy(phase = KeyPhase.FAILED, error = "") }
                }
                refreshOffer()
            }
    }

    private suspend fun planNow(engine: KeySentences): KeyPlan? {
        val snapshot = state()
        val content = snapshot.content ?: return null
        val skeleton = snapshot.skeleton ?: return null
        val shown = viewport()
        // A paragraph that answers one of the person's questions is shown whole: there is nothing to choose in it.
        val skip = snapshot.keys.asked + snapshot.marks.keys
        return withContext(compute) { engine.plan(content, skeleton, shown.first, shown.last, skip) }
    }

    private suspend fun refreshOffer() {
        val engine = engine ?: return
        showOffer(planNow(engine))
    }

    private fun showOffer(plan: KeyPlan?) = change { it.copy(offerBlocks = plan?.blocks?.size ?: 0, offerWords = plan?.words ?: 0, offerCut = plan?.cut ?: false) }

    private inline fun <T> safe(block: () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
}
