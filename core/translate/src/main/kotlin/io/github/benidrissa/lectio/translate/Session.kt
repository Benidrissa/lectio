package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.CloudModels
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.EnglishVariant
import io.github.benidrissa.lectio.model.LlmClient
import io.github.benidrissa.lectio.model.LlmDetail
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LlmRoute
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.TranslatedBlock
import io.github.benidrissa.lectio.model.TranslatedOrigin
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationFailure
import io.github.benidrissa.lectio.model.TranslationFlag
import io.github.benidrissa.lectio.model.TranslationPhase
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.model.TranslationSession
import io.github.benidrissa.lectio.model.TranslationState
import io.github.benidrissa.lectio.model.TranslationView
import io.github.benidrissa.lectio.model.countWords
import io.github.benidrissa.lectio.text.Sentences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** What every session of a translator shares. */
internal class Env(
    val documents: DocumentRepository,
    val llm: LlmClient,
    val settings: SettingsRepository,
    val store: TranslationStore,
    val states: DocumentStates,
    val scope: CoroutineScope,
    val clock: () -> Long,
    val tuning: Tuning,
    val newId: () -> String,
) {
    /** When the cloud's cache of each system prompt stops being warm (epoch milliseconds): the first request after that is alone. */
    val warm = ConcurrentHashMap<String, Long>()

    /**
     * The blocks that a session has sent to the cloud and that are not answered yet, for every session of the translator: a session
     * that is closed leaves its requests to finish (they are paid for), and the session that replaces it must wait for them instead of
     * sending the same text again.
     */
    val claims = ConcurrentHashMap<ClaimKey, Claim>()
}

internal data class ClaimKey(val doc: String, val direction: TranslationDirection, val block: Int)

/** The cloud request of one session that is on its way: [done] completes once its answer is stored and its cost counted. */
internal class Claim(val owner: Any, val done: CompletableDeferred<Unit> = CompletableDeferred())

/** Thrown inside a task to end the whole session's work (or park it), not just this request. */
private class Stop(val problem: TranslationProblem?, val phase: TranslationPhase, val retryAfterMs: Long? = null) : Exception()

/**
 * Thrown inside a task to end it quietly: the session was paused, stopped or closed, or the person chose the phone only. What came back
 * before stays; nothing more is sent.
 */
private class Halt : Exception()

internal class Acc(val from: Int, val to: Int, val text: String, val flags: Set<TranslationFlag>)

private class Outcome(val bad: List<ReqBlock>, val units: Int, val failedUnits: Int, val reply: LlmReply? = null)

private class View(
    override val revision: Long,
    private val blocks: ConcurrentHashMap<Int, TranslatedBlock>,
    private val failures: ConcurrentHashMap<Int, TranslationFailure>,
) : TranslationView {
    override fun get(block: Int): TranslatedBlock? = blocks[block]

    override fun failure(block: Int): TranslationFailure? = failures[block]
}

/** What stops by itself and may start again by itself: a new attempt, after a while or after the reader moved, is allowed. */
private val TRANSIENT = setOf(TranslationProblem.OFFLINE, TranslationProblem.SERVICE_BUSY, TranslationProblem.RATE_LIMITED)

/**
 * The translation of one document in one direction, for as long as its screen is open.
 *
 * What it asks for, in this order: the blocks the person asked for one by one ([translateBlock], [retranslate]), the titles the table
 * of contents shows while it is open ([followTitles], at most [Tuning.maxTitles] of them), the blocks on screen once the screen has
 * stayed still for [Tuning.settleMs], then the reading ahead (about [Tuning.aheadWords] words, started again only when fewer than
 * [Tuning.refillWords] words are left of it). Nothing else, ever: no range, no chapter, no whole document, no whole table.
 */
internal class Session(private val env: Env, private val docId: String, private val direction: TranslationDirection) : TranslationSession {
    private val tuning get() = env.tuning
    private val job = SupervisorJob(env.scope.coroutineContext[Job])
    private val sc = CoroutineScope(env.scope.coroutineContext + job)
    private val translations = ConcurrentHashMap<Int, TranslatedBlock>()
    private val failures = ConcurrentHashMap<Int, TranslationFailure>()
    private val checked = ConcurrentHashMap.newKeySet<Int>()
    private val inFlight = ConcurrentHashMap.newKeySet<Int>()

    /** The claims of other sessions this one is waiting for (watched once each), and the blocks it found claimed in the last look. */
    private val watching = ConcurrentHashMap.newKeySet<Claim>()
    private val waitingOnOthers = ConcurrentHashMap.newKeySet<Int>()

    /** What the requests that are on their way are expected to cost, by task: not yet in the document's spending. */
    private val reserved = ConcurrentHashMap<Job, Double>()
    private val tasks = ConcurrentHashMap.newKeySet<Job>()

    /** The tasks that run on the phone's model: they cost nothing, so closing the session cancels them instead of waiting. */
    private val localTasks = ConcurrentHashMap.newKeySet<Job>()
    private val partials = ConcurrentHashMap<Int, MutableList<Acc>>()
    private val dropped = ConcurrentHashMap<Int, TranslationFailure>()
    private val keptCache = ConcurrentHashMap<Int, Boolean>()
    private val explicit: MutableSet<Int> = Collections.synchronizedSet(LinkedHashSet())
    private val forced = ConcurrentHashMap.newKeySet<Int>()
    private val revision = AtomicLong()
    private val stateLock = Mutex()
    private val loadLock = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** The latest window the reader reported, and the one that has stayed long enough to be worth asking for. */
    @Volatile private var window: IntRange? = null

    @Volatile private var settled: IntRange? = null

    /** The blocks whose translation is still wanted: the screen and the reading ahead. A repair is not sent for a block outside it. */
    @Volatile private var relevant: IntRange? = null

    @Volatile private var settleJob: Job? = null

    /** The headings the table of contents shows, as last reported, and those that have stayed long enough to be worth asking for. */
    @Volatile private var titleWindow: List<Int> = emptyList()

    @Volatile private var titles: List<Int> = emptyList()

    @Volatile private var titlesJob: Job? = null

    @Volatile private var paused = false

    @Volatile private var stopped = false

    @Volatile private var waiting = false

    @Volatile private var closed = false

    @Volatile private var phoneMode = false

    /** True while the reading ahead is being filled again: it goes on until the 1,200 words are there. */
    @Volatile private var refilling = false

    @Volatile private var sameLanguageChecked = false

    @Volatile private var sameLanguageAccepted = false

    @Volatile private var engine: AiEngineKind? = null

    @Volatile private var engineByRule = false

    @Volatile private var problem: TranslationProblem? = null

    @Volatile private var reducedConcurrency = false

    @Volatile private var queued = 0

    @Volatile private var step = 2

    @Volatile private var readAhead = true

    @Volatile private var english = EnglishVariant.BRITISH

    @Volatile private var phoneOnly = false

    @Volatile private var docState: StateFlow<StoredState>? = null

    private var cooldowns = 0
    private var strikes = 0

    @Volatile private var content: DocumentContent? = null

    @Volatile private var info: DocumentInfo? = null

    @Volatile private var glossary: List<Pair<String, String>> = emptyList()

    private val _state = MutableStateFlow(TranslationState(View(0, translations, failures)))
    override val state: StateFlow<TranslationState> = _state

    init {
        sc.launch {
            prime()
            for (ignored in wake) schedule()
        }
    }

    // ---- the calls of the screen -------------------------------------------------------------------------------------------

    override fun follow(firstVisible: Int, lastVisible: Int) {
        val new = firstVisible.coerceAtLeast(0)..maxOf(firstVisible, lastVisible).coerceAtLeast(0)
        if (window == new) return
        window = new
        // Nothing is asked for while the screen is moving: the same window has to stay for a moment. A reader who scrolls through
        // pays nothing, and what they left behind is never translated: work queued for a place the reader has left is dropped at once,
        // not when the new place has settled (a request that finishes in between must not start the old place's next batch).
        val old = settled
        if (old != null && (new.last < old.first || new.first > old.last)) {
            settled = null
            relevant = null
            refilling = false
        }
        settleJob?.cancel()
        settleJob =
            sc.launch {
                delay(tuning.settleMs)
                refilling = false
                settled = new
                tryAgainIfTransient()
                wake.trySend(Unit)
            }
    }

    override fun translateBlock(block: Int) {
        sc.launch {
            val c = loadContent() ?: return@launch
            if (block !in c.blocks.indices) return@launch
            explicit.add(block)
            tryAgainIfTransient()
            wake.trySend(Unit)
        }
    }

    override fun followTitles(headings: List<Int>) {
        val new = headings.asSequence().filter { it >= 0 }.distinct().take(tuning.maxTitles).toList()
        if (new == titleWindow) return
        titleWindow = new
        // As for the text: nothing is asked for while the list is moving, and a title the person has scrolled past is dropped at once,
        // not when the list has settled (a request that finishes in between must not carry it).
        titlesJob?.cancel()
        titles = titles.filter { it in new }
        if (new.isEmpty()) {
            // The table is closed: what was queued for it is no longer counted as waiting.
            wake.trySend(Unit)
            return
        }
        titlesJob =
            sc.launch {
                delay(tuning.settleMs)
                // Only the list that is still the one reported: a list that settled just as the next one came must not come back.
                if (titleWindow !== new) return@launch
                titles = new
                tryAgainIfTransient()
                wake.trySend(Unit)
            }
    }

    /**
     * The text is not in front of the person: what is on screen and what is queued for it is forgotten, the titles of the table of
     * contents with it, and nothing is asked for until the next [follow] or [followTitles] (which are taken as new even when the
     * window is the same). Requests already sent finish and are kept. The passages the person asked for one by one (long press,
     * "Retraduire") are theirs and stay.
     */
    override fun rest() {
        settleJob?.cancel()
        titlesJob?.cancel()
        window = null
        settled = null
        relevant = null
        refilling = false
        titleWindow = emptyList()
        titles = emptyList()
        queued = 0
        publish()
    }

    override fun pause() {
        paused = true
        publish()
    }

    override fun resume() {
        if (problem == TranslationProblem.SAME_LANGUAGE) sameLanguageAccepted = true
        // The agreement was withdrawn (or the key removed): once the person carries on, the engine is chosen again by the rule.
        if (problem == TranslationProblem.CONSENT_WITHDRAWN && !phoneMode) engine = null
        sc.launch {
            // Carrying on after a spending pause is accepting what has been spent: the next pause is one step above it. This is written
            // before the work is let go, or a task that ends in between would stop again on the old figure. It is decided from the
            // spending too, not from the problem alone: a request that was still in flight may have replaced the problem meanwhile.
            if (problem == TranslationProblem.SPENDING_PAUSE || spendingReached()) env.states.update(docId) { it.copy(acceptedUsd = it.spentUsd) }
            paused = false
            stopped = false
            waiting = false
            problem = null
            cooldowns = 0
            strikes = 0
            wake.trySend(Unit)
        }
    }

    override fun continueOnPhone() {
        phoneMode = true
        engine = null
        engineByRule = false
        paused = false
        stopped = false
        waiting = false
        problem = null
        cooldowns = 0
        wake.trySend(Unit)
    }

    override fun retranslate(block: Int) {
        sc.launch {
            val c = loadContent() ?: return@launch
            if (block !in c.blocks.indices) return@launch
            // The old translation stays on screen until the new one arrives.
            failures.remove(block)
            partials.remove(block)
            forced.add(block)
            explicit.add(block)
            revision.incrementAndGet()
            tryAgainIfTransient()
            wake.trySend(Unit)
        }
    }

    /**
     * Ends the session. A request already sent is not cancelled: it is paid for whatever happens, so its answer is waited for, stored
     * (the person finds it when they come back) and added to the document's spending. Nothing new is sent, no repair, no new window.
     */
    override fun close() {
        closed = true
        settleJob?.cancel()
        titlesJob?.cancel()
        wake.close()
        if (tasks.all { it in localTasks }) job.cancel() else localTasks.forEach { it.cancel() }
    }

    // ---- loading ------------------------------------------------------------------------------------------------------------

    private suspend fun prime() {
        try {
            docState = env.states.state(docId)
            refreshSettings()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The state file is a convenience: a session works without it.
        }
        publish()
    }

    private suspend fun refreshSettings() {
        val t = env.settings.current().translation
        step = t.spendingStepUsd
        readAhead = t.readAhead
        english = t.english
        phoneOnly = t.phoneOnly
    }

    private suspend fun loadContent(): DocumentContent? {
        content?.let { return it }
        return loadLock.withLock {
            content?.let { return@withLock it }
            try {
                val c = env.documents.content(docId)
                info = env.documents.get(docId)
                glossary = env.store.glossary(docId, direction)
                docState = env.states.state(docId)
                content = c
                c
            } catch (e: NoSuchElementException) {
                // The document was deleted while its screen was open: nothing to translate, nothing to say.
                stop(Stop(null, TranslationPhase.STOPPED))
                null
            }
        }
    }

    // ---- scheduling ---------------------------------------------------------------------------------------------------------

    private fun tryAgainIfTransient() {
        if (stopped && problem in TRANSIENT) {
            stopped = false
            problem = null
            cooldowns = 0
        }
    }

    /**
     * The engine by the rule: the phone when the person chose it (phoneOnly, or continueOnPhone for this session); else the cloud when
     * it is ready (key and agreement); else, when nothing is provided for the cloud, the phone's model if one is installed; else nobody.
     */
    private suspend fun pickEngine(): AiEngineKind? {
        if (phoneMode) {
            engineByRule = false
            return if (env.llm.ready(LlmRoute.LOCAL) != null) AiEngineKind.LOCAL_MODEL else null
        }
        engineByRule = true
        if (!phoneOnly && env.llm.ready(LlmRoute.CLOUD) != null) return AiEngineKind.CLOUD
        return if (env.llm.ready(LlmRoute.LOCAL) != null) AiEngineKind.LOCAL_MODEL else null
    }

    private suspend fun currentEngine(): AiEngineKind? {
        val now = engine
        // The person chose "the phone only" while the cloud was at work, or took the choice back: the session follows. So does a session
        // that runs on the phone for want of a cloud: once a key and the agreement appear, its next requests go to the cloud.
        if (now == AiEngineKind.CLOUD && phoneOnly) engine = null
        if (now == AiEngineKind.LOCAL_MODEL && engineByRule) engine = null
        return engine ?: pickEngine().also { engine = it }
    }

    private fun systemKey(): String = "${direction.name}/${english.name}"

    private fun capacity(current: AiEngineKind): Int =
        when {
            current != AiEngineKind.CLOUD -> 1
            env.clock() >= (env.warm[systemKey()] ?: 0L) -> 1 // the first request writes the cache; the others could not read it yet
            reducedConcurrency -> 1
            else -> tuning.inFlightCloud
        }

    private fun kept(block: Block): Boolean = keptCache.getOrPut(block.index) { Planner.isKept(block, direction) }

    private fun keptEntry(block: Block): TranslatedBlock =
        TranslatedBlock(
            block = block.index,
            text = block.text,
            sentenceStarts = if (block.text.isBlank()) emptyList() else block.sentenceStarts.ifEmpty { listOf(0) },
            sentenceMap = if (block.text.isBlank()) emptyList() else block.sentenceStarts.ifEmpty { listOf(0) }.indices.toList(),
            origin = TranslatedOrigin.KEPT,
            engine = engine ?: AiEngineKind.CLOUD,
            translatedAt = env.clock(),
        )

    /** True when [i] still has to be asked for. Blocks that need no translation are settled here, without a request. */
    private suspend fun needs(c: DocumentContent, i: Int): Boolean {
        val block = c.blocks.getOrNull(i) ?: return false
        if (kept(block)) {
            forced.remove(i) // nothing to translate again
            if (!translations.containsKey(i)) {
                translations[i] = keptEntry(block)
                revision.incrementAndGet()
            }
            return false
        }
        if (inFlight.contains(i)) return false
        // Another session (the one this one replaces, say) has this block on its way and paid for: wait for its answer, then read it
        // from the store, rather than ask again.
        val claim = env.claims[ClaimKey(docId, direction, i)]
        if (claim != null && claim.owner !== this && !claim.done.isCompleted) {
            waitingOnOthers.add(i)
            if (watching.add(claim)) {
                claim.done.invokeOnCompletion {
                    watching.remove(claim)
                    wake.trySend(Unit)
                }
            }
            return false
        }
        if (forced.contains(i)) {
            // On the phone, a block that the cloud has translated keeps the cloud's translation: it would win in the view anyway.
            val held = translations[i]
            if (engine == AiEngineKind.LOCAL_MODEL && held != null && held.origin == TranslatedOrigin.MODEL && held.engine == AiEngineKind.CLOUD) {
                forced.remove(i)
                return false
            }
            return true
        }
        if (translations.containsKey(i) || failures.containsKey(i)) return false
        if (checked.add(i)) {
            val stored = env.store.best(docId, direction, block)
            if (stored != null) {
                translations[i] = stored
                // A block that was left partly in the source language is still shown as given up on.
                env.store.failureOf(docId, direction, block)?.let { failures[i] = it }
                revision.incrementAndGet()
                return false
            }
            // The same text elsewhere in the document (a running header) has been translated: it is not paid for twice.
            if (countWords(block.text) >= 3) {
                val same = env.store.sameText(docId, direction, block)
                if (same != null) {
                    translations[i] = same
                    env.store.put(docId, direction, block, same)
                    revision.incrementAndGet()
                    return false
                }
            }
            // A block that was given up on (its checks failed, the service refused it) is not asked for again by itself: the person asks
            // (retranslate). What the earlier session paid for in a block that is not finished is not paid for again.
            val failed = env.store.failureOf(docId, direction, block)
            if (failed != null) {
                failures[i] = failed
                revision.incrementAndGet()
                return false
            }
            if (!partials.containsKey(i)) {
                val kept = env.store.partialOf(docId, direction, block, Planner.sentencesOf(block).size)
                if (kept != null) partials[i] = Collections.synchronizedList(kept.toMutableList())
            }
        }
        return true
    }

    /** The stretches of sentences of [block] that no accepted sentence covers, when some are accepted already; null when none is. */
    private fun missingOf(block: Int): List<IntRange>? {
        val list = partials[block] ?: return null
        val source = content?.blocks?.getOrNull(block) ?: return null
        val total = Planner.sentencesOf(source).size
        val covered = BooleanArray(total)
        synchronized(list) { for (a in list) for (k in a.from..a.to) if (k in 0 until total) covered[k] = true }
        if (covered.none { it }) return null
        val gaps = Assess.runs(covered.indices.filter { !covered[it] })
        return gaps.takeIf { it.isNotEmpty() }
    }

    /** What has to be asked for now, in the order it is wanted. */
    private suspend fun wanted(c: DocumentContent): List<Int> {
        val result = LinkedHashSet<Int>()
        waitingOnOthers.clear()
        for (i in explicit.toList()) if (needs(c, i)) result.add(i)
        // The titles of the table of contents come before the text: the table covers the text while it is open.
        for (i in titles) if (isShownTitle(c, i) && needs(c, i)) result.add(i)
        val s = settled
        var end = -1
        if (s != null) {
            val screen = Planner.screen(c, s, tuning.maxScreenWords)
            for (i in screen) if (needs(c, i)) result.add(i)
            end = screen.lastOrNull() ?: s.first
            if (readAhead) {
                val ahead = ArrayList<Int>()
                var words = 0
                var lead = 0
                var leadOpen = true
                var i = end + 1
                val last = minOf(c.blocks.size - 1, end + tuning.maxAheadBlocks)
                while (i <= last && words < tuning.aheadWords) {
                    val count = countWords(c.blocks[i].text)
                    // "About 1,200 words, never more": a block that would take the reading ahead well past that (one block of thousands
                    // of words) is left for when it is on screen.
                    if (words + count > tuning.aheadWords + tuning.aheadWords / 4) break
                    if (needs(c, i)) {
                        ahead.add(i)
                        leadOpen = false
                    } else if (leadOpen) {
                        // What is on its way is not there yet: the lead is what the reader can read now.
                        if (inFlight.contains(i)) leadOpen = false else lead += count
                    }
                    words += count
                    end = i
                    i++
                }
                // The reading ahead starts again only when the reader has used up half of it: fewer, bigger requests, which pay the
                // context and the cache read of a request once instead of at every screen. Once started, it goes on until it is full.
                if (lead < tuning.refillWords) refilling = true
                if (refilling) {
                    result.addAll(ahead)
                    if (ahead.isEmpty()) refilling = false
                }
            }
            relevant = s.first..end
        }
        return result.toList()
    }

    /**
     * True when [i] is a title the table of contents shows: in the list it reported, a heading, and of the length of a title. The
     * table is not a way to ask for any block of the document, nor for a paragraph that the import took for a heading.
     */
    private fun isShownTitle(c: DocumentContent, i: Int): Boolean {
        if (i !in titles) return false
        val block = c.blocks.getOrNull(i) ?: return false
        return block.kind == BlockKind.HEADING && countWords(block.text) <= tuning.maxTitleWords
    }

    private fun isRelevant(block: Int): Boolean = block in explicit || forced.contains(block) || relevant?.contains(block) == true || block in titles

    private fun spendingReached(): Boolean {
        val state = docState?.value ?: return false
        return Spending.mustPause(state.spentUsd, state.acceptedUsd, step)
    }

    /**
     * True when what is spent, plus what the requests still on their way are expected to cost, reaches the next pause: another request
     * is not started alongside them (it would be paid for before anyone knew whether the step was passed). The expectation is
     * [Pricing.estimate]: an estimate, so the step stays approximate, but three requests no longer leave together just under it.
     */
    private fun spendingReachedWithInFlight(): Boolean {
        val state = docState?.value ?: return false
        return Spending.mustPause(state.spentUsd + reserved.values.sum(), state.acceptedUsd, step)
    }

    private suspend fun schedule() {
        try {
            stateLock.withLock {
                if (closed) return
                val c = loadContent() ?: return
                refreshSettings()
                if (paused || stopped || waiting) {
                    publish()
                    return
                }
                val current = currentEngine()
                if (current == null) {
                    stop(Stop(TranslationProblem.NO_ENGINE, TranslationPhase.STOPPED))
                    return
                }
                if (!sameLanguageChecked && !sameLanguageAccepted) {
                    val s = settled
                    val share = if (s != null) Planner.languageShare(c, Planner.screen(c, s, tuning.maxScreenWords), direction) else null
                    if (share != null) {
                        sameLanguageChecked = true
                        // Most of what was to be translated is already in the target language: the document's language is probably
                        // wrong, and sending it would pay for nothing. The person corrects it, or says to carry on.
                        if (Planner.mostlyTargetLanguage(share)) {
                            stop(Stop(TranslationProblem.SAME_LANGUAGE, TranslationPhase.STOPPED))
                            return
                        }
                    }
                }
                var order = wanted(c)
                queued = order.size
                if (order.isNotEmpty() && current == AiEngineKind.CLOUD && spendingReached()) {
                    stop(Stop(TranslationProblem.SPENDING_PAUSE, TranslationPhase.STOPPED))
                    return
                }
                while (tasks.size < capacity(current) && order.isNotEmpty()) {
                    if (tasks.isNotEmpty() && current == AiEngineKind.CLOUD && spendingReachedWithInFlight()) break
                    val batch = nextBatch(c, order, current) ?: break
                    launchTask(batch, current)
                    order = wanted(c)
                    queued = order.size
                }
                publish()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Fail soft: a file that cannot be read must not end the session's loop. The next event tries again.
            publish()
        }
    }

    private fun nextBatch(c: DocumentContent, order: List<Int>, current: AiEngineKind): Batch? {
        val again = order.firstOrNull { forced.contains(it) }
        if (again != null) {
            // A translation asked for again goes alone, with more care: a different effort must not mix with the others.
            val block = c.blocks[again]
            return Batch(listOf(ReqBlock(1, block.index, block.kind, block.level, 0, Planner.sentencesOf(block), after = Planner.keptNotes(c, block.index, direction))), careful = true)
        }
        val cold = env.clock() >= (env.warm[systemKey()] ?: 0L)
        // Only the sentences that no accepted translation covers are asked for (the model on the phone takes whole blocks).
        val missing: (Int) -> List<IntRange>? = if (current == AiEngineKind.CLOUD) ::missingOf else { _ -> null }
        // The titles the table of contents shows go together, as the outline they are (one request for the cloud, one title at a time
        // for the phone): they are far from each other in the document, and one by one each would pay for a request of its own. A
        // title the person also asked for by itself (a long press on it in the text) goes as such, with what surrounds it.
        val first = order.firstOrNull()
        if (first != null && first !in explicit && isShownTitle(c, first)) {
            Planner.titles(c, order.filter { it !in explicit && isShownTitle(c, it) }, direction, Budget.of(current), missing)?.let { return it }
        }
        return Planner.batches(c, order, direction, Budget.of(current), firstSmaller = tasks.isEmpty() && cold, missing = missing).firstOrNull()
    }

    private fun launchTask(batch: Batch, current: AiEngineKind) {
        val blocks = batch.blocks.map { it.docBlock }
        inFlight.addAll(blocks)
        // The cloud requests of this task are on record for every session: see Env.claims.
        val claim = if (current == AiEngineKind.CLOUD) Claim(this) else null
        val keys = if (claim != null) blocks.distinct().map { ClaimKey(docId, direction, it) } else emptyList()
        if (claim != null) for (key in keys) env.claims.putIfAbsent(key, claim)
        val estimate = if (current == AiEngineKind.CLOUD) Pricing.estimate(batch.blocks.sumOf { b -> b.sentences.sumOf { it.length } }) else 0.0
        val task =
            sc.launch(start = CoroutineStart.LAZY) {
                try {
                    if (current == AiEngineKind.CLOUD) processCloud(batch) else processLocal(batch)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Stop) {
                    stop(e)
                } catch (e: Halt) {
                    // Quiet end: see Halt.
                } catch (e: Exception) {
                    // Whatever went wrong, the blocks are not asked for again without end: a block the person asked to translate again has had
                    // its request, and one that has no translation is shown as the source.
                    for (b in blocks) {
                        forced.remove(b)
                        if (!translations.containsKey(b)) failures[b] = TranslationFailure.CHECKS_FAILED
                    }
                } finally {
                    inFlight.removeAll(blocks.toSet())
                    reserved.remove(coroutineContext[Job])
                    tasks.remove(coroutineContext[Job])
                    localTasks.remove(coroutineContext[Job])
                    revision.incrementAndGet()
                    if (!closed) wake.trySend(Unit) else if (tasks.all { it in localTasks }) job.cancel()
                }
            }
        // Not in the task's own finally: a task that is cancelled before it ever runs must not leave its blocks claimed for good.
        if (claim != null) {
            task.invokeOnCompletion {
                for (key in keys) env.claims.remove(key, claim)
                claim.done.complete(Unit)
            }
        }
        tasks.add(task)
        if (estimate > 0) reserved[task] = estimate
        if (current != AiEngineKind.CLOUD) localTasks.add(task)
        task.start()
    }

    private fun stop(e: Stop) {
        problem = e.problem
        if (e.phase == TranslationPhase.WAITING && cooldowns < tuning.maxCooldowns) {
            if (!waiting) {
                waiting = true
                cooldowns++
                val after = e.retryAfterMs ?: tuning.cooldownMs
                sc.launch {
                    delay(after)
                    waiting = false
                    wake.trySend(Unit)
                }
            }
        } else {
            stopped = true
            waiting = false
        }
        publish()
    }

    private fun publish() {
        val phase =
            when {
                stopped || paused -> TranslationPhase.STOPPED
                waiting -> TranslationPhase.WAITING
                tasks.isNotEmpty() || waitingOnOthers.isNotEmpty() -> TranslationPhase.WORKING
                else -> TranslationPhase.IDLE
            }
        val stored = docState?.value
        _state.value =
            TranslationState(
                view = View(revision.get(), translations, failures),
                phase = phase,
                engine = engine,
                problem = problem,
                pendingBlocks = inFlight.size + queued + waitingOnOthers.size,
                spentUsd = stored?.spentUsd ?: 0.0,
                pauseAtUsd = Spending.pauseAt(stored?.acceptedUsd ?: 0.0, step),
            )
    }

    // ---- the cloud ladder ---------------------------------------------------------------------------------------------------

    /**
     * The whole batch in one request; then only what failed the checks, again; then block by block; then each block as one segment,
     * unaligned. What still fails is shown as the source. The ladder is bounded: at most four requests for any sentence. A repair is
     * not sent for a block the reader has left, and no request at all is sent once the spending has reached its next pause.
     */
    private suspend fun processCloud(batch: Batch) {
        var work: List<ReqBlock> = batch.blocks
        var failedUnits = 0
        var totalUnits = 0
        // When nearly everything fails the checks the cause is not one sentence but the whole answer (wrong language, an instruction
        // obeyed, a format ignored): the same request is asked once more, and then the ladder is not climbed, to keep its cost down.
        var systemic = false
        var last: LlmReply? = null
        val left = HashSet<Int>()
        for (level in 0..3) {
            if (level > 0) {
                val (stay, gone) = work.partition { isRelevant(it.docBlock) }
                left.addAll(gone.map { it.docBlock })
                work = stay
            }
            if (work.isEmpty() || (systemic && level >= 2)) break
            val groups: List<List<ReqBlock>> =
                when (level) {
                    0, 1 -> Planner.split(work, Budget.CLOUD)
                    2 -> work.map { listOf(it) }
                    else -> work.distinctBy { it.docBlock }.map { listOf(wholeJoined(it)) }
                }
            val bad = ArrayList<ReqBlock>()
            for (group in groups) {
                val outcome = askChecked(group, level, batch.careful, batch.titles)
                outcome.reply?.let { last = it }
                bad.addAll(outcome.bad)
                if (level == 0) {
                    totalUnits += outcome.units
                    failedUnits += outcome.failedUnits
                }
            }
            if (level == 0 && Assess.isSystemic(totalUnits, failedUnits)) systemic = true
            work = bad
        }
        // Whatever is still not translated is settled: what was translated stays, the rest is shown as the source. A block the reader
        // left before its repairs were sent is not settled: it was never given up on.
        for (block in batch.blocks.map { it.docBlock }.distinct()) {
            if ((translations.containsKey(block) && block !in forced) || block in left) continue
            settle(block, dropped.remove(block) ?: TranslationFailure.CHECKS_FAILED, last)
        }
        // A translation asked for again has had its careful request: it is not asked for a third time. (A request that was already in
        // flight when the person asked does not count: the flag stays for the careful one.)
        if (batch.careful) for (b in batch.blocks) forced.remove(b.docBlock)
        // A batch that mostly fails the checks, several times in a row, is not worth paying for.
        if (totalUnits > 0 && failedUnits * 2 >= totalUnits) strikes++ else strikes = 0
        if (strikes >= tuning.qualityBreaker) throw Stop(TranslationProblem.QUALITY, TranslationPhase.STOPPED)
    }

    /** The whole block as one segment: the last resort, which gives up sentence by sentence matching for this block. */
    private fun wholeJoined(part: ReqBlock): ReqBlock {
        val block = content?.blocks?.getOrNull(part.docBlock)
        val sentences = if (block != null) Planner.sentencesOf(block) else part.sentences
        return ReqBlock(1, part.docBlock, part.kind, part.level, 0, listOf(sentences.joinToString(if (part.kind == BlockKind.TABLE) "\n" else " ")), covers = sentences.size, after = part.after)
    }

    /**
     * Whether one more request to the cloud may leave now, asked before every request, repairs included: not once the session was
     * paused, stopped or closed (a request in flight finishes, what follows from it does not), not once the person chose the phone only,
     * and not once the document's spending has reached its next pause. What came back before stays.
     */
    private suspend fun ensureMaySend() {
        if (closed || paused || stopped) throw Halt()
        if (env.settings.current().translation.phoneOnly) {
            phoneOnly = true
            throw Halt()
        }
        if (spendingReached()) throw Stop(TranslationProblem.SPENDING_PAUSE, TranslationPhase.STOPPED)
    }

    private suspend fun askChecked(group: List<ReqBlock>, level: Int, careful: Boolean, titles: Boolean = false): Outcome {
        val numbered = group.mapIndexed { i, b -> b.withLocal(i + 1) }
        val c = content ?: return Outcome(emptyList(), 0, 0)
        ensureMaySend()
        val request = buildCloudRequest(c, numbered, careful, titles)
        val reply =
            try {
                callWithRetries(request)
            } catch (e: LlmException) {
                noteFailure(e)
                return onError(e, numbered, level, careful, titles)
            }
        noteReply(request, reply)
        val assessed = Assess.run(direction, numbered, reply.text, reply.truncated, level)
        // The blocks this answer completes are written together: one write per shard, not one per block.
        val sink = ArrayList<Pair<Block, TranslatedBlock>>()
        for (v in assessed.verdicts) {
            if (v.accepted) accept(v.block.docBlock, Acc(v.from, v.to, v.text, if (v.problems.isEmpty()) emptySet() else setOf(TranslationFlag.UNVERIFIED)), reply, sink)
        }
        env.store.putAll(docId, direction, sink)
        // What was accepted of blocks that are not finished is kept as well: it was paid for, and the session may end before the repair.
        val unfinished =
            assessed.verdicts.filter { it.accepted }.map { it.block.docBlock }.distinct().mapNotNull { b ->
                val source = c.blocks.getOrNull(b) ?: return@mapNotNull null
                val list = partials[b] ?: return@mapNotNull null
                if (translations.containsKey(b)) null else source to synchronized(list) { list.toList() }
            }
        env.store.putPartials(docId, direction, unfinished)
        if (!assessed.ignored) addTerms(assessed.terms)
        return Outcome(assessed.retry, assessed.units, assessed.failed, reply)
    }

    private suspend fun onError(e: LlmException, group: List<ReqBlock>, level: Int, careful: Boolean, titles: Boolean): Outcome {
        when {
            // Halved: a refusal, an answer cut short for length, a request the service says is too long. Not a timeout, which is a failure
            // of the network or of the service and not of the size: it waits and tries again (callWithRetries), then shows the waiting state.
            e.detail == LlmDetail.REFUSED || e.detail == LlmDetail.TRUNCATED || e.detail == LlmDetail.TOO_LONG ||
                e.failure == LlmFailure.OUT_OF_MEMORY -> {
                val halves = halve(group)
                if (halves == null) {
                    val why = if (e.detail == LlmDetail.REFUSED) TranslationFailure.REFUSED else TranslationFailure.CHECKS_FAILED
                    for (b in group.map { it.docBlock }.toSet()) dropped[b] = why
                    return Outcome(emptyList(), group.size, group.size)
                }
                val first = askChecked(halves.first, level, careful, titles)
                val second = askChecked(halves.second, level, careful, titles)
                return Outcome(first.bad + second.bad, first.units + second.units, first.failedUnits + second.failedUnits, second.reply ?: first.reply)
            }
            e.detail == LlmDetail.BILLING -> throw Stop(TranslationProblem.BILLING, TranslationPhase.STOPPED)
            e.failure == LlmFailure.UNAUTHORIZED -> throw Stop(TranslationProblem.KEY_REFUSED, TranslationPhase.STOPPED)
            // The agreement was taken back, or the key removed, while the work ran: it stops. It does not go on with the phone's model.
            e.failure == LlmFailure.NOT_READY -> throw Stop(TranslationProblem.CONSENT_WITHDRAWN, TranslationPhase.STOPPED)
            // No network, a service that fails or is overloaded, a limit of requests: the work waits and tries again by itself, a few
            // times. The model on the phone is offered to the person (continueOnPhone), never used in the cloud's place.
            e.failure == LlmFailure.NETWORK -> throw Stop(TranslationProblem.OFFLINE, TranslationPhase.WAITING)
            e.failure == LlmFailure.RATE_LIMITED -> throw Stop(TranslationProblem.RATE_LIMITED, TranslationPhase.WAITING)
            else -> throw Stop(TranslationProblem.SERVICE_BUSY, TranslationPhase.WAITING)
        }
    }

    private fun halve(group: List<ReqBlock>): Pair<List<ReqBlock>, List<ReqBlock>>? {
        if (group.size > 1) {
            val mid = group.size / 2
            return group.subList(0, mid) to group.subList(mid, group.size)
        }
        val block = group.single()
        if (block.sentences.size != block.covers || block.sentences.size < 2) return null
        val mid = block.sentences.size / 2
        val a = ReqBlock(1, block.docBlock, block.kind, block.level, block.firstSentence, block.sentences.subList(0, mid))
        val b = ReqBlock(1, block.docBlock, block.kind, block.level, block.firstSentence + mid, block.sentences.subList(mid, block.sentences.size), after = block.after)
        return listOf(a) to listOf(b)
    }

    private fun buildCloudRequest(c: DocumentContent, blocks: List<ReqBlock>, careful: Boolean, titles: Boolean): LlmRequest {
        val i = info ?: error("no document info")
        val known = { index: Int -> translations[index]?.takeIf { it.origin == TranslatedOrigin.MODEL }?.text }
        val batch = Batch(blocks, titles = titles)
        val context = Planner.context(c, i, batch, Budget.CLOUD, known, glossary)
        return Requests.cloud(direction, english, context, blocks, env.newId(), Requests.askTerms(batch.words, glossary.size), careful)
    }

    /** Adds what the reply cost to the document's spending, and notes that the cache of the system prompt is warm. */
    private suspend fun noteReply(request: LlmRequest, reply: LlmReply) {
        if (reply.engine == AiEngineKind.CLOUD) {
            if (request.cacheSystem) env.warm[systemKey()] = env.clock() + tuning.cacheWarmMs
            val usd = Pricing.cost(request, reply)
            if (usd > 0) env.states.update(docId) { it.copy(spentUsd = it.spentUsd + usd) }
        }
        reducedConcurrency = false
        // A request got through: the network or the service is back.
        if (problem in TRANSIENT) {
            problem = null
            cooldowns = 0
        }
    }

    /**
     * Adds to the document's spending what a request that failed after the service answered it used (a refusal, an answer cut short, an
     * empty answer): the service bills them. The model is not told with the failure: a refusal may have been run again on the dearer
     * model, so it is priced as that one; the others as the model the app asks for.
     */
    private suspend fun noteFailure(e: LlmException) {
        // A request that timed out comes back with no usage, so nothing is counted for it, nor for the retries that follow it: what the
        // service may have billed for an answer it never delivered cannot be known. It is not guessed at.
        val usage = e.usage ?: return
        val usd = Pricing.usd(usage, if (e.detail == LlmDetail.REFUSED) CloudModels.REFUSAL_FALLBACK else CloudModels.MAIN)
        if (usd > 0) env.states.update(docId) { it.copy(spentUsd = it.spentUsd + usd) }
    }

    /** One request, with the waiting the network, the rate limit and an overloaded service call for. Everything else is the caller's. */
    private suspend fun callWithRetries(request: LlmRequest): LlmReply {
        var network = 0
        var rate = 0
        var busy = 0
        var empty = 0
        while (true) {
            // After a wait, or an empty answer, the request leaves again only if a new one could: not once the session was closed, paused
            // or stopped meanwhile, nor once the spending has reached its step.
            if (network + rate + busy + empty > 0) ensureMaySend()
            try {
                return env.llm.complete(request)
            } catch (e: LlmException) {
                when {
                    // The account's own spend limit or credit comes back as a rate limit too (429): waiting cures nothing, the person
                    // has to be told at once.
                    e.detail == LlmDetail.BILLING -> throw e
                    e.failure == LlmFailure.RATE_LIMITED && rate < tuning.rateBackoffMs.size -> {
                        reducedConcurrency = true
                        delay(tuning.rateBackoffMs[rate++])
                    }
                    e.failure == LlmFailure.NETWORK && network < tuning.networkBackoffMs.size -> delay(tuning.networkBackoffMs[network++])
                    e.detail == LlmDetail.OVERLOADED && busy < tuning.busyBackoffMs.size -> delay(tuning.busyBackoffMs[busy++])
                    e.detail == LlmDetail.EMPTY && empty < 1 -> {
                        noteFailure(e)
                        empty++
                    }
                    else -> throw e
                }
            }
        }
    }

    // ---- the model on the phone -----------------------------------------------------------------------------------------------

    private suspend fun processLocal(batch: Batch) {
        for (group in Planner.split(batch.blocks, Budget.LOCAL)) {
            // Paused, stopped or closed between two groups of a long block: nothing more is asked of the model.
            if (closed || paused || stopped) throw Halt()
            val block = group.single()
            if (block.kind == BlockKind.TABLE) {
                // The model on the phone does not keep the rows and the columns of a table: it is shown as it is, once, for this session,
                // and nothing is stored (the cloud, when it translates this document, will not find a stand-in in the store).
                val source = content?.blocks?.getOrNull(block.docBlock)
                if (source != null && !translations.containsKey(block.docBlock)) {
                    translations[block.docBlock] = keptEntry(source)
                    revision.incrementAndGet()
                }
                continue
            }
            var accepted = false
            for (attempt in 0..1) {
                val text = block.sentences.joinToString(if (block.kind == BlockKind.TABLE) "\n" else " ")
                val request = Requests.local(direction, english, text, if (block.kind == BlockKind.HEADING) block.level else null, env.newId())
                val reply =
                    try {
                        env.llm.complete(request)
                    } catch (e: LlmException) {
                        when {
                            e.failure == LlmFailure.OUT_OF_MEMORY -> throw Stop(TranslationProblem.OUT_OF_MEMORY, TranslationPhase.STOPPED)
                            e.failure == LlmFailure.NOT_READY -> throw Stop(TranslationProblem.NO_ENGINE, TranslationPhase.STOPPED)
                            attempt == 0 && (e.detail == LlmDetail.TIMEOUT || e.detail == LlmDetail.EMPTY) -> continue
                            else -> break
                        }
                    }
                val cleaned = Typography.normalize(cleanPlain(reply.text), direction.target)
                val problems = Check.unit(direction, block.kind, text, cleaned)
                if (Check.accepts(problems, if (attempt == 1) 3 else 0)) {
                    for (acc in alignGuess(block, cleaned, if (problems.isEmpty()) emptySet() else setOf(TranslationFlag.UNVERIFIED))) accept(block.docBlock, acc, reply)
                    accepted = true
                    break
                }
            }
            if (!accepted) markFailed(block.docBlock, TranslationFailure.CHECKS_FAILED)
        }
        if (batch.careful) for (b in batch.blocks) forced.remove(b.docBlock)
    }

    private fun cleanPlain(text: String): String {
        val out = text.trim().removePrefix("```").removeSuffix("```").trim()
        val lines = out.lines()
        // "Here is the translation:" and its like, on a line of their own before the text.
        val body = if (lines.size > 1 && lines.first().trimEnd().endsWith(":") && lines.first().length < 60) lines.drop(1).joinToString("\n").trim() else out
        return body.lines().joinToString(" ") { it.trim() }.trim()
    }

    /** The model on the phone gives plain text. When it has as many sentences as the source, they are matched in order (and flagged). */
    private fun alignGuess(block: ReqBlock, text: String, flags: Set<TranslationFlag>): List<Acc> {
        val k = block.covers
        if (k == 1 || block.kind == BlockKind.TABLE) return listOf(Acc(block.firstSentence, block.lastSentence, text, flags))
        val starts = Sentences.starts(text, direction.target)
        if (starts.size != k) return listOf(Acc(block.firstSentence, block.lastSentence, text, flags))
        return starts.indices.map { j ->
            val end = if (j + 1 < starts.size) starts[j + 1] else text.length
            Acc(block.firstSentence + j, block.firstSentence + j, text.substring(starts[j], end).trim(), flags + TranslationFlag.ALIGNMENT_GUESSED)
        }
    }

    // ---- results --------------------------------------------------------------------------------------------------------------

    private suspend fun addTerms(terms: List<Pair<String, String>>) {
        val clean =
            terms.map { Wire.clean(it.first).trim() to Wire.clean(it.second).trim() }
                .filter { (a, b) -> a.length in 2..60 && b.length in 2..60 && '\n' !in a + b && a != b }
                .take(8)
        if (clean.isEmpty()) return
        env.store.addTerms(docId, direction, clean)
        glossary = env.store.glossary(docId, direction)
    }

    private suspend fun accept(docBlock: Int, acc: Acc, reply: LlmReply, sink: MutableList<Pair<Block, TranslatedBlock>>? = null) {
        val c = content ?: return
        val source = c.blocks[docBlock]
        val list = partials.getOrPut(docBlock) { Collections.synchronizedList(ArrayList()) }
        // A new unit replaces the ones it contains (a block-level translation replaces the sentences before it). One that only overlaps
        // an older unit (the model fused the sentences differently the second time) is not added: the older one, already paid for,
        // stays, and no sentence is ever carried twice.
        list.removeAll { it.from >= acc.from && it.to <= acc.to }
        if (list.any { it.from <= acc.to && it.to >= acc.from }) return
        list.add(acc)
        val total = Planner.sentencesOf(source).size
        val covered = list.sortedBy { it.from }
        var next = 0
        var complete = true
        for (a in covered) {
            if (a.from != next) {
                complete = false
                break
            }
            next = a.to + 1
        }
        if (!complete || next != total) return
        finish(source, covered, reply.engine, reply.model, sink)
    }

    /** Gives up on a block: what was translated stays, the sentences that could not be are left in the source language and flagged. */
    private suspend fun settle(docBlock: Int, why: TranslationFailure, reply: LlmReply?) {
        val c = content ?: return
        val source = c.blocks[docBlock]
        if (docBlock in forced && translations.containsKey(docBlock)) {
            // The person asked for this block again and the new answer is incomplete: the good translation stays, as it was on screen,
            // and a mixed one (some sentences left in the source language) does not replace it.
            partials.remove(docBlock)
            return
        }
        val done = partials[docBlock]?.sortedBy { it.from }.orEmpty()
        if (done.isEmpty()) {
            markFailed(docBlock, why)
            rememberFailure(source, why)
            return
        }
        val sentences = Planner.sentencesOf(source)
        val units = ArrayList<Acc>()
        var next = 0
        for (acc in done) {
            if (acc.from < next) continue // overlaps what is already there: never the same sentence twice
            for (gap in next until acc.from) units.add(Acc(gap, gap, sentences[gap], setOf(TranslationFlag.PARTIAL)))
            units.add(acc)
            next = acc.to + 1
        }
        for (gap in next until sentences.size) units.add(Acc(gap, gap, sentences[gap], setOf(TranslationFlag.PARTIAL)))
        finish(source, units, reply?.engine ?: AiEngineKind.CLOUD, reply?.model.orEmpty())
        failures[docBlock] = why
        rememberFailure(source, why)
    }

    /** Written with the translations: a new session does not send this block again by itself. */
    private suspend fun rememberFailure(source: Block, why: TranslationFailure) {
        if (failures[source.index] == why) env.store.markFailed(docId, direction, source, why)
    }

    private suspend fun finish(source: Block, units: List<Acc>, engine: AiEngineKind, model: String, sink: MutableList<Pair<Block, TranslatedBlock>>? = null) {
        val builder = StringBuilder()
        val starts = ArrayList<Int>()
        val map = ArrayList<Int>()
        val flags = LinkedHashSet<TranslationFlag>()
        units.forEachIndexed { index, unit ->
            if (builder.isNotEmpty()) builder.append(' ')
            starts.add(builder.length)
            builder.append(unit.text)
            repeat(unit.to - unit.from + 1) { map.add(index) }
            flags.addAll(unit.flags)
        }
        if (units.size == 1 && map.size > 1) flags.add(TranslationFlag.BLOCK_LEVEL)
        val translated =
            TranslatedBlock(
                block = source.index,
                text = builder.toString(),
                sentenceStarts = starts,
                sentenceMap = map,
                origin = TranslatedOrigin.MODEL,
                flags = flags,
                engine = engine,
                model = model,
                translatedAt = env.clock(),
            )
        // The two engines are stored apart, and the view gives the cloud's when both exist.
        if (sink != null) sink.add(source to translated) else env.store.put(docId, direction, source, translated)
        val existing = translations[source.index]
        val cloudHolds = existing != null && existing.origin == TranslatedOrigin.MODEL && existing.engine == AiEngineKind.CLOUD && engine != AiEngineKind.CLOUD
        if (!cloudHolds) translations[source.index] = translated
        failures.remove(source.index) // settle() sets it again when the block is only partly translated
        partials.remove(source.index)
        revision.incrementAndGet()
        publish()
    }

    private fun markFailed(block: Int, why: TranslationFailure) {
        // A translation asked for again that failed: the old one stays.
        if (translations.containsKey(block)) return
        failures[block] = why
        partials.remove(block)
        revision.incrementAndGet()
    }
}
