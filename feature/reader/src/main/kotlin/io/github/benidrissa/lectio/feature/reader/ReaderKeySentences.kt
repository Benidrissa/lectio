package io.github.benidrissa.lectio.feature.reader

import io.github.benidrissa.lectio.highlight.KeyPlan
import io.github.benidrissa.lectio.highlight.KeySentences
import io.github.benidrissa.lectio.model.CloudModel
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentKeySentences
import io.github.benidrissa.lectio.model.KeySentenceSettings
import io.github.benidrissa.lectio.model.KeySentenceStore
import io.github.benidrissa.lectio.model.LlmClient
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The sentences an AI chooses for the skim mode: instead of the first sentence of each paragraph, the one that carries its idea.
 *
 * What is sent is a whole page of the document (the page of the book for a PDF, a passage of that length otherwise), so that the
 * model judges each paragraph in its context. A request leaves in two ways. The person presses the button, for the pages on screen.
 * Or, once they turned the automatic mode on, the reader asks by itself while they read in skim mode: for the pages on screen,
 * then for the page after them so that it is ready when they get there, once the page has stopped moving, one request at a time
 * (see [KeySentences.planAhead]). Never a chapter, never the document.
 *
 * What comes back is kept with the document ([store]): a paragraph that was asked about is never asked about again, in this visit
 * or a later one, whether the model answered about it or not, and also when the request failed after the service billed it. What
 * each request cost is added up with it, and the automatic requests stop and wait for the person each time the total has grown by
 * [KeySentences.PAUSE_STEP_USD]. They also stop on any failure, so that a request that fails is not sent again and again; only a
 * lost network is tried again by itself, after a moment.
 */
internal class KeySentenceController(
    private val documentId: String,
    llm: LlmClient?,
    private val store: KeySentenceStore,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
    /** For what must be written even when the screen is left at that moment: the person's choice of mode and of model. */
    private val lasting: CoroutineScope,
    private val state: () -> ReaderState,
    private val update: ((ReaderState) -> ReaderState) -> Unit,
    private val viewport: () -> IntRange,
    private val compute: CoroutineDispatcher,
    /** Milliseconds, to time a request and to wait after a failure of the network. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** How long the page must stay where it is before an automatic request leaves: pages only passed through are not sent. */
    private val settleMillis: Long = SETTLE_MILLIS,
    /** How long the automatic requests wait after the network failed before one is tried again. */
    private val retryMillis: Long = RETRY_MILLIS,
) {
    private val engine: KeySentences? = llm?.let { KeySentences(it) }

    /** One request at a time, whoever asked for it. */
    private var asking = false
    private var settle: Job? = null

    /** What the store held the last time it was read or written. */
    @Volatile
    private var known = DocumentKeySentences()

    /** When the automatic requests, stopped by a failure of the network, may try again by themselves. */
    private var retryAt: Long? = null

    /** True when an AI is wired at all: otherwise the reader does not show the way here. */
    val offered: Boolean get() = engine != null

    private fun change(transform: (KeySentencesUi) -> KeySentencesUi) = update { it.copy(keys = transform(it.keys)) }

    /**
     * When the document opens: the choices kept for it, as far as they still hold for its text, what they have cost, and the
     * person's settings. Nothing is sent here.
     */
    suspend fun restore(content: DocumentContent) {
        val engine = engine ?: return
        val kept = safe { store.read(documentId) } ?: DocumentKeySentences()
        known = kept
        val restored = withContext(compute) { engine.restore(content, kept.picks) }
        val chosen = safe { settings.current() }?.keySentences ?: KeySentenceSettings()
        change {
            it.copy(
                picks = restored.picks,
                asked = restored.asked,
                auto = chosen.auto,
                model = chosen.model,
                spentUsd = kept.spentUsd,
                requests = kept.requests,
                paused = KeySentences.mustPause(kept.spentUsd, kept.acceptedUsd),
            )
        }
    }

    /** The button of the skim mode and the line of the menu: says what would be sent, and waits for the person. */
    fun openSheet() {
        val engine = engine ?: return
        update { it.copy(sheet = ReaderSheet.KeySentences) }
        scope.launch {
            readReady(engine)
            if (!asking) refreshOffer()
        }
    }

    fun setModel(model: CloudModel) {
        if (asking) return
        change { it.copy(model = model) }
        persist { it.copy(model = model) }
    }

    /** The switch of the automatic mode. Turning it on is the person saying that the pages they read in skim mode may be sent. */
    fun setAuto(on: Boolean) {
        retryAt = null
        change { it.copy(auto = on, held = false) }
        persist { it.copy(auto = on) }
        // A request already on its way finishes: it is paid for.
        if (on) follow(now = true) else settle?.cancel()
    }

    /** The switch that puts the first sentences back, to compare, and the AI's again. */
    fun setShown(shown: Boolean) = change { it.copy(shown = shown) }

    /** « Demander à l'IA »: one request for the pages on screen, to choose in their paragraphs that were not asked about yet. */
    fun ask() {
        if (engine == null) return
        settle?.cancel()
        begin(auto = false)
    }

    /**
     * The page moved, the skim mode was turned on, a request ended: when the automatic mode is on and nothing holds it, a request
     * leaves once the page has stayed in place for [settleMillis] ([now]: at once), if there is something to ask.
     */
    fun follow(now: Boolean = false) {
        if (engine == null) return
        val snapshot = state()
        val keys = snapshot.keys
        if (!snapshot.skim || !keys.auto || keys.paused) return
        if (keys.held && !mayRetry()) return
        // The request on its way looks again when it ends.
        if (asking) return
        settle?.cancel()
        settle =
            scope.launch {
                if (!now) delay(settleMillis)
                begin(auto = true)
            }
    }

    /**
     * « Continuer » after a pause on spending, « Reprendre » after a failure: the automatic requests start again. Carrying on after
     * a pause accepts what has been spent: the next pause is one step above it.
     */
    fun resume() {
        retryAt = null
        val wasPaused = state().keys.paused
        change { it.copy(paused = false, held = false) }
        scope.launch {
            if (wasPaused) withContext(NonCancellable) { record { it.copy(acceptedUsd = it.spentUsd) } }
            follow(now = true)
        }
    }

    /**
     * « Effacer les repères de ce document »: the choices are forgotten, what they cost is not. The paragraphs can then be asked
     * about again, by the other model for instance, and are paid for again.
     */
    fun clear() {
        if (engine == null || asking) return
        settle?.cancel()
        // No request leaves while the choices are being erased: its answer would be kept by the store and forgotten by the screen.
        asking = true
        scope.launch {
            try {
                val kept = withContext(NonCancellable) { record { DocumentKeySentences(spentUsd = it.spentUsd, acceptedUsd = it.acceptedUsd, requests = it.requests, erased = it.erased + 1) } }
                change {
                    it.copy(picks = emptyMap(), asked = emptySet(), shown = true, last = null, phase = KeyPhase.IDLE, error = null, failedBilled = false, spentUsd = kept.spentUsd, requests = kept.requests)
                }
                refreshOffer()
            } finally {
                asking = false
            }
            follow()
        }
    }

    /**
     * What another device of the person asked and paid for may have arrived since this document was opened (a synchronisation
     * ran meanwhile): the store is looked at again before anything is sent, so that those paragraphs are not asked a second time.
     * An erasing that arrived the same way is taken too.
     */
    private suspend fun takeWhatArrived(engine: KeySentences, content: DocumentContent) {
        val kept = safe { store.read(documentId) } ?: return
        if (kept == known) return
        // What this visit knows and the store does not (a write that the disk refused) is not forgotten, unless it was erased since.
        val all =
            if (kept.erased > known.erased) {
                kept
            } else {
                kept.copy(
                    picks = known.picks + kept.picks,
                    spentUsd = maxOf(known.spentUsd, kept.spentUsd),
                    acceptedUsd = maxOf(known.acceptedUsd, kept.acceptedUsd),
                    requests = maxOf(known.requests, kept.requests),
                )
            }
        known = all
        val restored = withContext(compute) { engine.restore(content, all.picks) }
        change {
            it.copy(picks = restored.picks, asked = restored.asked, spentUsd = all.spentUsd, requests = all.requests, paused = it.paused || KeySentences.mustPause(all.spentUsd, all.acceptedUsd))
        }
    }

    private fun begin(auto: Boolean) {
        if (asking) return
        asking = true
        scope.launch {
            val sent =
                try {
                    request(auto)
                } finally {
                    asking = false
                }
            // What the reader reached while the model was answering. Only after a request that left: a look that found nothing
            // to ask is not followed by another, the next one waits for the page to move.
            if (sent) follow()
        }
    }

    /** True when a request left the phone, whatever came back. */
    private suspend fun request(auto: Boolean): Boolean {
        val engine = engine ?: return false
        val before = state()
        val content = before.content ?: return false
        if (auto) {
            // What was true when the wait began may no longer be.
            if (!before.skim || !before.keys.auto || before.keys.paused) return false
            if (before.keys.held && !mayRetry()) return false
            if (!readReady(engine)) return false
        }
        takeWhatArrived(engine, content)
        val plan = planNow(engine, ahead = auto) ?: return false
        if (plan.isEmpty) {
            if (!auto) showOffer(plan)
            return false
        }
        val model = state().keys.model
        change { it.copy(phase = KeyPhase.ASKING, error = null, failedBilled = false) }
        val started = clock()
        try {
            // Once the text has left the phone its answer is paid for: it is waited for and kept even if the screen is left meanwhile.
            // The message is written and the answer read off the main thread: a textbook has tens of thousands of blocks to go through.
            val (outcome, kept) =
                withContext(NonCancellable + compute) {
                    val outcome = engine.ask(content, plan, model)
                    val chosen = engine.keep(content, outcome)
                    outcome to record { it.copy(picks = it.picks + chosen, spentUsd = it.spentUsd + (outcome.costUsd ?: 0.0), requests = it.requests + 1) }
                }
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
            retryAt = null
            change {
                it.copy(
                    picks = it.picks + outcome.picks,
                    asked = it.asked + outcome.asked,
                    // The person who put the first sentences back to compare keeps them while the reader asks by itself.
                    shown = if (auto) it.shown else true,
                    phase = KeyPhase.DONE,
                    held = false,
                    last = figures,
                    spentUsd = kept.spentUsd,
                    requests = kept.requests,
                    paused = KeySentences.mustPause(kept.spentUsd, kept.acceptedUsd),
                )
            }
        } catch (e: CancellationException) {
            change { if (it.phase == KeyPhase.ASKING) it.copy(phase = KeyPhase.IDLE) else it }
            throw e
        } catch (e: LlmException) {
            // A request the service answered and billed counts as sent, whatever it answered: its paragraphs keep their first sentence
            // and are not sent again. Sending them again would be paying again, most often for the same failure.
            val billed = engine.billed(e, model)
            val kept =
                if (billed != null) {
                    val unanswered = engine.keepUnanswered(content, plan)
                    withContext(NonCancellable) { record { it.copy(picks = unanswered + it.picks, spentUsd = it.spentUsd + billed, requests = it.requests + 1) } }
                } else {
                    known
                }
            val lost = e.failure == LlmFailure.NOT_READY || e.failure == LlmFailure.UNAUTHORIZED
            // Without the network nothing was billed and nothing is wrong with the request: it may leave again by itself, later.
            retryAt = if (e.failure == LlmFailure.NETWORK) clock() + retryMillis else null
            change {
                it.copy(
                    phase = KeyPhase.FAILED,
                    ready = if (lost) false else it.ready,
                    error = e.message.orEmpty(),
                    failedBilled = billed != null,
                    asked = if (billed != null) it.asked + plan.blocks else it.asked,
                    // No request leaves by itself after a failure: one that fails each time would be paid for each time.
                    held = true,
                    spentUsd = kept.spentUsd,
                    requests = kept.requests,
                    paused = KeySentences.mustPause(kept.spentUsd, kept.acceptedUsd),
                )
            }
        } catch (e: Exception) {
            // Every known failure is an LlmException; this is for the one nobody foresaw. The reader goes on as it was.
            retryAt = null
            change { it.copy(phase = KeyPhase.FAILED, error = "", failedBilled = false, held = true) }
        }
        refreshOffer()
        return true
    }

    private fun mayRetry(): Boolean = retryAt?.let { clock() >= it } ?: false

    /** Whether the cloud model can answer now (a key and the agreement): read each time, the person may have just given or withdrawn them. */
    private suspend fun readReady(engine: KeySentences): Boolean {
        val ready = safe { engine.ready() } ?: false
        change { it.copy(ready = ready) }
        return ready
    }

    private suspend fun planNow(engine: KeySentences, ahead: Boolean): KeyPlan? {
        val snapshot = state()
        val content = snapshot.content ?: return null
        val skeleton = snapshot.skeleton ?: return null
        val shown = viewport()
        // A paragraph that answers one of the person's questions is shown whole: there is nothing to choose in it.
        val skip = snapshot.keys.asked + snapshot.marks.keys
        return withContext(compute) {
            if (ahead) engine.planAhead(content, skeleton, shown.first, shown.last, skip) else engine.plan(content, skeleton, shown.first, shown.last, skip)
        }
    }

    /** What the button would send now: the pages on screen, never those ahead. */
    private suspend fun refreshOffer() {
        val engine = engine ?: return
        showOffer(planNow(engine, ahead = false))
    }

    private fun showOffer(plan: KeyPlan?) = change { it.copy(offerBlocks = plan?.blocks?.size ?: 0, offerWords = plan?.words ?: 0, offerCut = plan?.cut ?: false) }

    /** Writes to the store and remembers what it holds. A store that fails loses nothing of this visit: the change is applied to what was known. */
    private suspend fun record(change: (DocumentKeySentences) -> DocumentKeySentences): DocumentKeySentences {
        val next = safe { store.update(documentId, change) } ?: change(known)
        known = next
        return next
    }

    private fun persist(transform: (KeySentenceSettings) -> KeySentenceSettings) {
        lasting.launch { safe { settings.update { it.copy(keySentences = transform(it.keySentences)) } } }
    }

    private inline fun <T> safe(block: () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    private companion object {
        const val SETTLE_MILLIS = 1_200L
        const val RETRY_MILLIS = 60_000L
    }
}
