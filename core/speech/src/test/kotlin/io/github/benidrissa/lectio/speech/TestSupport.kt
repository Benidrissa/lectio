package io.github.benidrissa.lectio.speech

import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.VoiceEngine
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.model.VoiceStatus
import io.github.benidrissa.lectio.speech.audio.SynthesisException
import io.github.benidrissa.lectio.speech.audio.Synthesiser
import io.github.benidrissa.lectio.speech.audio.Wav
import io.github.benidrissa.lectio.speech.playback.PlayerPort
import io.github.benidrissa.lectio.speech.playback.QueuedClip
import io.github.benidrissa.lectio.speech.playback.ServiceLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

/** French strings are not needed by logic tests: a text is its resource id and its arguments. */
internal object FakeTexts : Texts {
    override fun get(id: Int, vararg args: Any): String = "r$id" + if (args.isEmpty()) "" else args.joinToString(prefix = "(", postfix = ")")
}

internal class FakeSettings(initial: AppSettings = AppSettings()) : SettingsRepository {
    private val state = MutableStateFlow(initial)
    override val settings: Flow<AppSettings> = state

    override suspend fun current(): AppSettings = state.value

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        state.update(transform)
    }
}

internal fun testVoice(
    id: String = "sys:test.engine:voice-1",
    engine: VoiceEngine = VoiceEngine.SYSTEM,
    language: String = "fr",
    status: VoiceStatus = VoiceStatus.READY,
): VoiceInfo = VoiceInfo(id = id, engine = engine, name = id, language = language, locale = language, status = status)

/**
 * A voice that "speaks" instantly: [msPerChar] milliseconds of a quiet tone for each character. A text of 100 characters is 1.9 s,
 * and a system-voice sentence gets 100 ms of pause, so 100 characters last exactly 2 s.
 */
internal class FakeSynthesiser(private val msPerChar: Int = 19) : Synthesiser {
    val texts = mutableListOf<String>()
    var failWith: SynthesisException? = null

    /** When set, the call number [blockAtCall] (1 based) waits for this before producing sound. */
    var gate: CompletableDeferred<Unit>? = null
    var blockAtCall: Int = Int.MAX_VALUE
    var released = 0

    override suspend fun synthesise(voice: VoiceInfo, text: String, target: File) {
        texts += text
        if (texts.size >= blockAtCall) gate?.await()
        failWith?.let { throw it }
        val frames = 22_050 * (text.length * msPerChar) / 1000
        Wav.writePcm16(target, ShortArray(frames) { ((it % 100) - 50).toShort() }, 22_050)
    }

    override fun release() {
        released++
    }
}

internal class FakeLink : ServiceLink {
    var connects = 0
    var disconnects = 0

    override fun connect() {
        connects++
    }

    override fun disconnect() {
        disconnects++
    }
}

/**
 * A player that behaves like ExoPlayer where the engine depends on it: it plays the queue in order once playback is wanted, reports
 * every change, pauses at the end of an item when asked, runs out of items ("ended") and carries on when one is appended.
 */
internal class FakePlayerPort : PlayerPort {
    override var listener: PlayerPort.Listener? = null

    private var wanted = false
    override var playWhenReady: Boolean
        get() = wanted
        set(value) {
            if (wanted == value) return
            wanted = value
            if (value && pausedAtEnd) {
                pausedAtEnd = false
                advance()
            }
            updatePlaying()
            listener?.onPlayWhenReadyChanged(value, false)
        }

    var queue = mutableListOf<QueuedClip>()
    var position = -1
    var ended = false
    var playing = false
    var pausedAtEnd = false
    var currentSpeed = 1f
    var pauseAtEnd = false
    var failOnAppend = false
    override var positionMs: Long = 0L
    val log = mutableListOf<String>()

    override val isPlaying: Boolean get() = playing
    override val currentIndex: Int? get() = queue.getOrNull(position)?.index

    val queuedIndices: List<Int> get() = queue.map { it.index }

    private fun updatePlaying() {
        val should = wanted && position in queue.indices && !ended && !pausedAtEnd
        if (should != playing) {
            playing = should
            listener?.onPlayingChanged()
        }
    }

    override fun setSpeed(speed: Float) {
        log += "speed $speed"
        currentSpeed = speed
    }

    override fun replaceQueue(first: QueuedClip) {
        log += "replace ${first.index}"
        queue = mutableListOf(first)
        position = 0
        ended = false
        pausedAtEnd = false
        listener?.onItemStarted(first.index)
        updatePlaying()
    }

    override fun append(item: QueuedClip) {
        if (failOnAppend) throw IllegalStateException("the player broke")
        log += "append ${item.index}"
        queue.add(item)
        if (ended) {
            ended = false
            position = queue.lastIndex
            listener?.onItemStarted(item.index)
        }
        updatePlaying()
    }

    override fun seekToItem(index: Int, positionMs: Long) {
        log += "seek $index"
        val p = queue.indexOfFirst { it.index == index }
        if (p >= 0) {
            position = p
            ended = false
            pausedAtEnd = false
            this.positionMs = positionMs
            listener?.onItemStarted(index)
        }
        updatePlaying()
    }

    override fun truncateAfter(index: Int) {
        log += "truncate $index"
        val p = queue.indexOfFirst { it.index == index }
        if (p >= 0 && p < queue.lastIndex) queue = queue.take(p + 1).toMutableList()
    }

    override fun clear() {
        log += "clear"
        queue = mutableListOf()
        position = -1
        ended = false
        pausedAtEnd = false
        positionMs = 0L
        updatePlaying()
    }

    override fun setPauseAtEndOfItem(enabled: Boolean) {
        pauseAtEnd = enabled
    }

    private fun advance() {
        positionMs = 0L
        if (position < queue.lastIndex) {
            position++
            listener?.onItemStarted(queue[position].index)
        } else {
            ended = true
            updatePlaying()
            listener?.onEnded()
        }
    }

    /** The item being played reaches its end. */
    fun finishCurrent() {
        if (!playing) return
        if (pauseAtEnd) {
            wanted = false
            pausedAtEnd = true
            updatePlaying()
            listener?.onPlayWhenReadyChanged(false, true)
            return
        }
        advance()
    }

    /** Somebody else pauses (a call, the lock screen, unplugged headphones). */
    fun externalPause() {
        wanted = false
        updatePlaying()
        listener?.onPlayWhenReadyChanged(false, false)
    }

    /** The file of an item cannot be played. */
    fun fail(index: Int?) {
        listener?.onItemError(index)
    }
}
