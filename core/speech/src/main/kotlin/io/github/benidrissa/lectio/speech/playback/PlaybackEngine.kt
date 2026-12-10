package io.github.benidrissa.lectio.speech.playback

import io.github.benidrissa.lectio.model.AudioController
import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.AudioRequest
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.SpeechAnswer
import io.github.benidrissa.lectio.model.SpeechItem
import io.github.benidrissa.lectio.model.SpeechKind
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.speech.audio.AudioCache
import io.github.benidrissa.lectio.speech.audio.Clip
import io.github.benidrissa.lectio.speech.audio.ClipProvider
import io.github.benidrissa.lectio.speech.audio.SleepTimer
import io.github.benidrissa.lectio.speech.audio.SynthesisException
import io.github.benidrissa.lectio.speech.audio.Timeline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The audio player of design 2.6 (without Android): it turns the items of a request into clips ahead of the listener, queues them
 * in a [PlayerPort], and keeps [state] true to what is heard.
 *
 * Everything here runs on one thread (the main thread in the app, the test dispatcher in tests): [scope] must be single-threaded.
 * Calls return at once; each one is handled in a coroutine of [scope].
 *
 * How it works:
 *  - the generator makes the clip of each item in order, from the start index, and queues it at the end of the player. It keeps
 *    about [AHEAD_MS] of audio or [AHEAD_ITEMS] items ahead of the listener and waits when that is reached; [prepareAll] lifts the
 *    limit and also fills in the items before the start;
 *  - the player plays the queue. When it runs out of items before the generator catches up, [AudioStatus.BUFFERING] shows, and it
 *    carries on by itself when the next clip is queued;
 *  - a jump inside the queue only moves the player; a jump outside it (or an unreadable file) restarts the queue at the target,
 *    reusing every clip that is already in the cache;
 *  - a request with a source of text ([AudioRequest.source]: the voice reads a translation made as the listening advances) is
 *    asked for the text of each item just before its clip is made, so never further than the generator runs ahead. Such a
 *    request is never prepared whole. When the source cannot give a text without the person, nothing more is made, the player
 *    says what it holds, and the request ends with [AudioError.TRANSLATION_STOPPED]; playing again asks for that item again.
 *    When what the source gives has changed, [refreshAhead] drops what is queued behind the sentence being spoken and asks again.
 */
internal class PlaybackEngine(
    private val scope: CoroutineScope,
    private val port: PlayerPort,
    private val clips: ClipProvider,
    private val cache: AudioCache,
    /** The accepted, validated, ready voice for a language, or null (then nothing is played: [AudioError.NO_VOICE]). */
    private val voiceFor: suspend (String) -> VoiceInfo?,
    private val savedSpeed: suspend () -> Float,
    private val saveSpeed: suspend (Float) -> Unit,
    private val link: ServiceLink,
    /** Called when the player lets go (stop, end, error), to free what voices keep in memory. */
    private val onIdle: () -> Unit = {},
    /** Where the cache's files are read, counted and trimmed: never the main thread. */
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
) : AudioController, Transport, PlayerPort.Listener {
    private val mutableState = MutableStateFlow(AudioState())
    override val state: StateFlow<AudioState> = mutableState.asStateFlow()

    private var request: AudioRequest? = null
    private var voice: VoiceInfo? = null
    private var epoch = 0
    private var generation: Job? = null
    private val ready = HashMap<Int, Clip>()
    private val retried = HashSet<Int>()

    // With a source of text: each item as it is written, for the screen, and the sentence it says when that is not the one it
    // names; the item the source could not give, if any; and whether the player has said everything it holds and waits for more.
    private val shown = HashMap<Int, String>()
    private val said = HashMap<Int, Int>()
    private var haltedAt: Int? = null
    private var drained = false

    // The queue of the player holds the items queueStart..queueEnd (empty when queueEnd < queueStart).
    private var queueStart = 0
    private var queueEnd = -1

    // The next item the generator will make, and the item that is being spoken.
    private var frontier = 0
    private var current = 0

    private var wantPlay = true
    private var firstQueued = false
    private var finished = false
    private var failure: AudioError? = null
    private var softError: AudioError? = null
    private var prepareAll = false
    private var speed = 1f

    private val sleep = SleepTimer(clock)
    private var sleepJob: Job? = null
    private var sleepPausePending = false
    private val wake = Channel<Unit>(Channel.CONFLATED)

    init {
        port.listener = this
    }

    // ---- the contract ----------------------------------------------------------------------------------------------------

    override fun start(request: AudioRequest) {
        generation?.cancel()
        val mine = ++epoch
        generation = scope.launch { guarded(mine) { run(request, mine) } }
    }

    /**
     * Whatever goes wrong inside the player must not take the app with it: an unexpected exception ends the request with
     * [AudioError.OTHER], unless a newer request has taken over.
     */
    private suspend fun guarded(mine: Int, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SynthesisException) {
            if (mine == epoch) fail(e.error)
        } catch (e: Exception) {
            if (mine == epoch) fail(AudioError.OTHER)
        }
    }

    /** A control called by the person: a failure of the player is an error of the request, never a crash. */
    private fun control(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(AudioError.OTHER)
            }
        }
    }

    override fun play() {
        control {
            val req = request ?: return@control
            when {
                finished -> start(req.copy(startIndex = 0))
                failure != null -> start(req.copy(startIndex = current.coerceIn(0, req.items.lastIndex)))
                else -> {
                    wantPlay = true
                    port.playWhenReady = true
                    refresh()
                }
            }
        }
    }

    override fun pause() {
        control {
            if (request == null || finished || failure != null) return@control
            wantPlay = false
            port.playWhenReady = false
            refresh()
        }
    }

    override fun stop() {
        control { shutDown() }
    }

    private fun shutDown() {
        epoch++
        generation?.cancel()
        sleepJob?.cancel()
        sleep.cancel()
        sleepPausePending = false
        port.setPauseAtEndOfItem(false)
        port.clear()
        request?.source?.release()
        request = null
        voice = null
        ready.clear()
        shown.clear()
        said.clear()
        haltedAt = null
        drained = false
        finished = false
        failure = null
        softError = null
        prepareAll = false
        firstQueued = false
        queueStart = 0
        queueEnd = -1
        link.disconnect()
        mutableState.value = AudioState(speed = speed)
        onIdle()
    }

    override fun seekTo(index: Int) {
        control { seekInternal(index) }
    }

    override fun seekToBlock(block: Int, sentence: Int) {
        control {
            val req = request ?: return@control
            // Headings and captions have no sentence number: they count as the first sentence of their block.
            val target = req.items.indexOfFirst { it.block > block || (it.block == block && maxOf(it.sentence, 0) >= sentence) }
            if (target >= 0) seekInternal(target)
        }
    }

    override fun rewind(seconds: Int) {
        control { jump(back = true, seconds = seconds) }
    }

    override fun forward(seconds: Int) {
        control { jump(back = false, seconds = seconds) }
    }

    override fun repeatSentence() {
        control {
            val req = request ?: return@control
            if (req.items.isEmpty()) return@control
            val target = current.coerceIn(0, req.items.lastIndex)
            wantPlay = true
            if (finished || failure != null) {
                start(req.copy(startIndex = target))
            } else if (inQueue(target)) {
                // The player speaks again, even when it had said everything it holds.
                drained = false
                port.playWhenReady = true
                port.seekToItem(target, 0L)
                refresh()
            } else {
                rebuild(target)
            }
        }
    }

    override fun setSpeed(speed: Float) {
        control {
            // A number that is not a number must not reach the player (it would refuse it and the request would fail).
            if (!speed.isFinite()) return@control
            val value = speed.coerceIn(MIN_SPEED, MAX_SPEED)
            this@PlaybackEngine.speed = value
            if (request != null && !finished && failure == null) {
                port.setSpeed(value)
                refresh()
            } else {
                // Nothing plays: the player is not even created for this. The next request applies the speed.
                mutableState.value = mutableState.value.copy(speed = value)
            }
            saveSpeed(value)
        }
    }

    override fun setSleepTimer(minutes: Int?) {
        control {
            sleepJob?.cancel()
            sleepJob = null
            sleepPausePending = false
            port.setPauseAtEndOfItem(false)
            if (minutes == null || minutes <= 0) {
                sleep.cancel()
            } else {
                val endsAt = sleep.start(minutes)
                sleepJob =
                    scope.launch {
                        delay((endsAt - clock()).coerceAtLeast(0L))
                        try {
                            sleepDue()
                        } catch (e: Exception) {
                            sleep.cancel()
                        }
                    }
            }
            publishIdleOrRefresh()
        }
    }

    override fun prepareAll() {
        control {
            if (request == null || finished || failure != null) return@control
            // A text that is translated as the listening advances is never asked for whole.
            if (request?.source != null) return@control
            prepareAll = true
            softError = null
            wake.trySend(Unit)
            // The loop has already ended when everything ahead was made: it is started again only to fill in what is behind.
            if (generation?.isActive != true) {
                val mine = epoch
                generation = scope.launch { guarded(mine) { generate(mine) } }
            }
        }
    }

    override fun refreshAhead() {
        control {
            val req = request ?: return@control
            if (req.source == null || finished || failure != null) return@control
            generation?.cancel()
            val mine = ++epoch
            if (inQueue(current)) {
                // The sentence being spoken stays as it is; what was queued behind it is taken out and made again.
                port.truncateAfter(current)
                queueEnd = current
                frontier = current + 1
            } else {
                // Nothing is being spoken yet (the first sentence is still being made): it is asked for again.
                if (queueEnd >= queueStart) port.clear()
                queueStart = current
                queueEnd = current - 1
                frontier = current
            }
            val from = frontier
            ready.keys.removeAll { it >= from }
            shown.keys.removeAll { it >= from }
            said.keys.removeAll { it >= from }
            haltedAt = null
            wake.tryReceive()
            refresh()
            generation = scope.launch { guarded(mine) { generate(mine) } }
        }
    }

    /** Takes the speed saved in the settings as the current one (at start-up), without saving it again. */
    fun restoreSpeed(value: Float) {
        control {
            if (!value.isFinite()) return@control
            speed = value.coerceIn(MIN_SPEED, MAX_SPEED)
            if (request != null && !finished && failure == null) refresh() else mutableState.value = mutableState.value.copy(speed = speed)
        }
    }

    /** A voice was deleted: if it is the one speaking, stop. */
    fun voiceRemoved(voiceId: String) {
        control { if (voice?.id == voiceId) shutDown() }
    }

    // ---- the Transport of the notification (same calls as the controller) -----------------------------------------------------

    // play, pause, stop, rewind and forward are the ones above.

    // ---- the work ---------------------------------------------------------------------------------------------------------

    private suspend fun run(req: AudioRequest, mine: Int) {
        resetFor(req)
        if (req.items.isEmpty()) {
            finishEnded()
            return
        }
        link.connect()
        // The cache is kept under its limit from the start of every request, not only when the whole request is prepared.
        withContext(io) { cache.trim() }
        // A speed that cannot be read (or is not a number) is no reason to stay silent: normal speed.
        val saved =
            try {
                savedSpeed().takeIf { it.isFinite() } ?: 1f
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                1f
            }.coerceIn(MIN_SPEED, MAX_SPEED)
        if (mine != epoch) return
        speed = saved
        port.setSpeed(saved)
        refresh()
        val chosen = voiceFor(req.language)
        if (mine != epoch) return
        if (chosen == null) {
            fail(AudioError.NO_VOICE)
            return
        }
        voice = chosen
        refresh()
        generate(mine)
    }

    private fun resetFor(req: AudioRequest) {
        // A request that is replaced lets go of what its source held (a request played again keeps its source: it was let go
        // when it ended).
        request?.source?.takeIf { it !== req.source }?.release()
        // No request while the player is emptied: whatever it reports meanwhile must not publish the old document's state.
        request = null
        port.setPauseAtEndOfItem(false)
        port.clear()
        sleepPausePending = false
        request = req
        voice = null
        ready.clear()
        retried.clear()
        shown.clear()
        said.clear()
        haltedAt = null
        drained = false
        finished = false
        failure = null
        softError = null
        prepareAll = false
        firstQueued = false
        wantPlay = true
        val first = if (req.items.isEmpty()) 0 else req.startIndex.coerceIn(0, req.items.lastIndex)
        queueStart = first
        queueEnd = first - 1
        frontier = first
        current = first
        wake.tryReceive()
        mutableState.value =
            AudioState(
                status = AudioStatus.PREPARING,
                documentId = req.documentId,
                title = req.title,
                index = first,
                total = req.items.size,
                speed = speed,
                sleepTimerEndsAt = sleep.endsAt,
                skim = req.skim,
                translated = req.source?.translates == true,
                preparable = req.source == null,
            )
    }

    /** Makes the clips in order from [frontier], waiting whenever the listener is far enough behind. */
    private suspend fun generate(mine: Int) {
        val req = request ?: return
        val chosen = voice ?: return
        try {
            while (frontier < req.items.size) {
                while (mine == epoch && !prepareAll && !needsMore()) wake.receive()
                if (mine != epoch) return
                if (prepareAll && !hasRoom()) {
                    stopPreparing()
                }
                val index = frontier
                val item = textOf(req, index, mine) ?: return
                val clip = clips.clip(req.documentId, chosen, item)
                if (mine != epoch) return
                ready[index] = clip
                frontier = index + 1
                enqueue(index, clip, req)
            }
            if (prepareAll) fillBehind(mine, req, chosen)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SynthesisException) {
            if (mine == epoch) fail(e.error)
        }
    }

    /**
     * The item to make a clip of: itself or, when the request has a source of text, with what the source gives for it. Null when
     * the request was replaced or moved meanwhile, or when the source cannot give the text (then [halt] has been told).
     */
    private suspend fun textOf(req: AudioRequest, index: Int, mine: Int): SpeechItem? {
        val item = req.items[index]
        val source = req.source ?: return item
        // The sound between two sections has no text.
        if (item.kind == SpeechKind.SECTION_CUE) return item
        val answer =
            try {
                source.textFor(index, item)
            } catch (e: CancellationException) {
                // Ours (a stop, a jump, a new request) goes up; a time limit of the source's own is an answer it did not give.
                currentCoroutineContext().ensureActive()
                SpeechAnswer.Stop
            } catch (_: Exception) {
                SpeechAnswer.Stop
            }
        if (mine != epoch) return null
        return when (answer) {
            is SpeechAnswer.Say -> {
                shown[index] = answer.shown
                answer.sentence?.let { said[index] = it }
                item.copy(text = answer.spoken)
            }
            SpeechAnswer.AsIs -> item
            SpeechAnswer.Skip -> {
                // Said with the item before: a short silence holds its place in the queue, and the screen keeps that sentence.
                shown[index - 1]?.let { shown[index] = it }
                item.copy(text = "")
            }
            SpeechAnswer.Stop -> {
                halt(index)
                null
            }
        }
    }

    /**
     * The source cannot give the text of item [index] without the person: nothing more is made. The request ends once the player
     * has said what it holds (see [onEnded]), and at once when it holds nothing more.
     */
    private fun halt(index: Int) {
        haltedAt = index
        if (queueEnd < queueStart || drained) stopForText()
    }

    private fun stopForText() {
        val at = haltedAt ?: return
        // Playing again starts with the first sentence that was not said, and asks the source for it again.
        current = at
        fail(AudioError.TRANSLATION_STOPPED)
    }

    /** True while fewer than [AHEAD_ITEMS] items or [AHEAD_MS] of audio are ready beyond the one being spoken. */
    private fun needsMore(): Boolean {
        val ahead = frontier - 1 - current
        if (ahead < 0) return true
        if (ahead >= AHEAD_ITEMS) return false
        var ms = 0L
        for (i in current + 1 until frontier) ms += ready[i]?.durationMs ?: 0L
        return ms < AHEAD_MS
    }

    private fun enqueue(index: Int, clip: Clip, req: AudioRequest) {
        val queued = QueuedClip(index, clip.file, req.title)
        if (queueEnd < queueStart) {
            queueStart = index
            queueEnd = index
            port.playWhenReady = wantPlay
            port.replaceQueue(queued)
            firstQueued = true
        } else if (index == queueEnd + 1) {
            port.append(queued)
            queueEnd = index
        } else {
            return
        }
        drained = false
        refresh()
    }

    /** With the whole request being prepared, the items before the start are made too (they are cached, not queued). */
    private suspend fun fillBehind(mine: Int, req: AudioRequest, chosen: VoiceInfo) {
        for (index in req.items.indices) {
            if (mine != epoch || !prepareAll) return
            if (index in ready) continue
            if (!hasRoom()) {
                stopPreparing()
                return
            }
            ready[index] = clips.clip(req.documentId, chosen, req.items[index])
            refresh()
        }
    }

    /** Room for another sentence: trims the least recently used files of other documents when the cache is full. */
    private suspend fun hasRoom(): Boolean {
        val protect = ready.values.map { it.file }.toSet()
        return withContext(io) {
            if (cache.totalBytes() + SENTENCE_ESTIMATE <= cache.maxBytes) {
                true
            } else {
                cache.trim(SENTENCE_ESTIMATE, protect) + SENTENCE_ESTIMATE <= cache.maxBytes
            }
        }
    }

    private fun stopPreparing() {
        prepareAll = false
        softError = AudioError.STORAGE_FULL
        refresh()
    }

    private suspend fun seekInternal(requested: Int) {
        val req = request ?: return
        if (req.items.isEmpty()) return
        val target = requested.coerceIn(0, req.items.lastIndex)
        when {
            finished || failure != null -> start(req.copy(startIndex = target))
            inQueue(target) -> {
                current = target
                drained = false
                port.seekToItem(target, 0L)
                refresh()
                wake.trySend(Unit)
            }
            else -> rebuild(target)
        }
    }

    private fun inQueue(index: Int): Boolean = queueEnd >= queueStart && index in queueStart..queueEnd

    /** Starts the queue again at [target]: the clips already in the cache are reused, the others are made. */
    private fun rebuild(target: Int) {
        generation?.cancel()
        val mine = ++epoch
        port.setPauseAtEndOfItem(false)
        sleepPausePending = false
        port.clear()
        queueStart = target
        queueEnd = target - 1
        frontier = target
        current = target
        firstQueued = true
        shown.clear()
        said.clear()
        haltedAt = null
        drained = false
        wake.tryReceive()
        refresh()
        generation = scope.launch { guarded(mine) { generate(mine) } }
    }

    private suspend fun jump(back: Boolean, seconds: Int) {
        val req = request ?: return
        if (req.items.isEmpty()) return
        val chosen = voice ?: return
        val mine = epoch
        val position = if (inQueue(current)) port.positionMs else 0L
        val durationOf: suspend (Int) -> Long = { index ->
            if (req.source != null) {
                // A sentence that is not made yet may not be translated yet, and a jump must not ask for it: its length is
                // judged from the sentence of the document. The generator asks for the text where the jump lands.
                ready[index]?.durationMs ?: estimatedMs(req.items[index])
            } else {
                val clip = clips.clip(req.documentId, chosen, req.items[index])
                // The request may have been replaced or stopped while the clip was made: its table is not this one's.
                if (mine == epoch) ready[index] = clip
                clip.durationMs
            }
        }
        val target =
            try {
                if (back) {
                    Timeline.backTarget(current, position, seconds * 1000L, durationOf)
                } else {
                    Timeline.forwardTarget(current, position, seconds * 1000L, req.items.lastIndex, durationOf)
                }
            } catch (e: SynthesisException) {
                if (mine == epoch) fail(e.error)
                return
            }
        if (mine != epoch) return
        wantPlay = true
        port.playWhenReady = true
        seekInternal(target)
    }

    // ---- the sleep timer ---------------------------------------------------------------------------------------------------

    private fun sleepDue() {
        sleepJob = null
        if (request != null && !finished && failure == null && firstQueued && wantPlay) {
            // The time is up: the voice finishes the sentence it is saying, then stops.
            sleepPausePending = true
            port.setPauseAtEndOfItem(true)
        } else {
            sleep.cancel()
            publishIdleOrRefresh()
        }
    }

    private fun completeSleep() {
        sleepPausePending = false
        port.setPauseAtEndOfItem(false)
        sleep.cancel()
    }

    // ---- what the player tells us ------------------------------------------------------------------------------------------

    override fun onItemStarted(index: Int) {
        current = index
        drained = false
        refresh()
        wake.trySend(Unit)
    }

    override fun onPlayingChanged() {
        refresh()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, atEndOfItem: Boolean) {
        wantPlay = playWhenReady
        if (!playWhenReady && atEndOfItem && sleepPausePending) completeSleep()
        refresh()
    }

    override fun onEnded() {
        val req = request ?: return
        if (finished || failure != null) return
        if (inQueue(current + 1)) {
            // The end was reported late: the next sentence had been queued meanwhile. Go on with it.
            port.seekToItem(current + 1, 0L)
            return
        }
        if (queueEnd >= req.items.lastIndex && frontier >= req.items.size) {
            if (sleepPausePending) completeSleep()
            finishEnded()
        } else if (haltedAt != null) {
            // Everything that could be had was said, and the source gives no more.
            stopForText()
        } else {
            // The player caught up with the generator: it carries on by itself when the next clip is queued.
            drained = true
            refresh()
        }
    }

    override fun onItemError(index: Int?) {
        val req = request ?: return
        val bad = (index ?: current).coerceIn(0, req.items.lastIndex)
        if (!retried.add(bad)) {
            fail(AudioError.OTHER)
            return
        }
        // The file is unreadable (damaged cache): make it again.
        ready.remove(bad)?.file?.delete()
        rebuild(bad)
    }

    // ---- the state -----------------------------------------------------------------------------------------------------------

    private fun refresh() {
        val req = request ?: return
        if (finished || failure != null) return
        val status =
            when {
                !wantPlay -> AudioStatus.PAUSED
                !firstQueued -> AudioStatus.PREPARING
                port.isPlaying -> AudioStatus.PLAYING
                else -> AudioStatus.BUFFERING
            }
        val item = req.items.getOrNull(current)?.takeIf { firstQueued && it.kind != SpeechKind.SECTION_CUE }
        mutableState.value =
            AudioState(
                status = status,
                documentId = req.documentId,
                title = req.title,
                index = current,
                total = req.items.size,
                // A heading or a caption is not one sentence of its block: the whole block is the one being read. A source of text
                // may have said another sentence of the block than the one the item names.
                block = item?.block,
                sentence = item?.let { said[current] ?: it.sentence }?.takeIf { it >= 0 },
                speed = speed,
                sleepTimerEndsAt = sleep.endsAt,
                voice = voice,
                error = softError,
                preparedItems = ready.size,
                skim = req.skim,
                translated = req.source?.translates == true,
                text = if (req.source != null && item != null) shown[current] else null,
                preparable = req.source == null,
            )
    }

    private fun publishIdleOrRefresh() {
        if (request != null && !finished && failure == null) refresh() else mutableState.value = mutableState.value.copy(sleepTimerEndsAt = sleep.endsAt)
    }

    private fun finishEnded() {
        val req = request ?: return
        finished = true
        generation?.cancel()
        sleepJob?.cancel()
        sleep.cancel()
        port.setPauseAtEndOfItem(false)
        link.disconnect()
        req.source?.release()
        mutableState.value =
            AudioState(
                status = AudioStatus.ENDED,
                documentId = req.documentId,
                title = req.title,
                index = (req.items.size - 1).coerceAtLeast(0),
                total = req.items.size,
                speed = speed,
                voice = voice,
                preparedItems = ready.size,
                skim = req.skim,
                translated = req.source?.translates == true,
                preparable = req.source == null,
            )
        onIdle()
    }

    private fun fail(error: AudioError) {
        val req = request
        failure = error
        generation?.cancel()
        sleepJob?.cancel()
        sleep.cancel()
        port.setPauseAtEndOfItem(false)
        port.clear()
        link.disconnect()
        req?.source?.release()
        mutableState.value =
            AudioState(
                status = AudioStatus.ERROR,
                documentId = req?.documentId,
                title = req?.title.orEmpty(),
                index = current,
                total = req?.items?.size ?: 0,
                speed = speed,
                voice = voice,
                error = error,
                preparedItems = ready.size,
                skim = req?.skim ?: false,
                translated = req?.source?.translates == true,
                preparable = req?.source == null,
            )
        onIdle()
    }

    companion object {
        /** The generator keeps this much audio ready beyond the sentence being spoken … */
        const val AHEAD_MS = 60_000L

        /** … or this many sentences, whichever comes first. */
        const val AHEAD_ITEMS = 15

        const val MIN_SPEED = 0.8f
        const val MAX_SPEED = 2.0f

        // What a sentence weighs in the cache (a bit over 20 s of 22 kHz speech): used to decide whether another one fits.
        private const val SENTENCE_ESTIMATE = 1_000_000L

        // How long a sentence that is not made yet probably lasts, for a jump of 10 or 30 seconds: about fifteen characters a second.
        private const val ESTIMATE_MS_PER_CHAR = 65L
        private const val ESTIMATE_MIN_MS = 400L

        private fun estimatedMs(item: SpeechItem): Long = (item.text.length * ESTIMATE_MS_PER_CHAR).coerceAtLeast(ESTIMATE_MIN_MS)
    }
}
