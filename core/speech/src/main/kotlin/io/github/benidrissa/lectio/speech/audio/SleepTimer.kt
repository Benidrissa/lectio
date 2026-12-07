package io.github.benidrissa.lectio.speech.audio

/** The sleep timer's clock: when it ends and whether that time has come. The player acts on it at the end of the sentence. */
internal class SleepTimer(private val now: () -> Long) {
    /** Wall-clock time at which the voice should stop, or null when no timer is set. */
    var endsAt: Long? = null
        private set

    /** Starts (or restarts) the timer. Returns the time at which it ends. */
    fun start(minutes: Int): Long {
        val end = now() + minutes.coerceAtLeast(1) * 60_000L
        endsAt = end
        return end
    }

    fun cancel() {
        endsAt = null
    }

    fun remainingMs(): Long? = endsAt?.let { (it - now()).coerceAtLeast(0L) }

    fun isDue(): Boolean = endsAt?.let { now() >= it } ?: false
}
