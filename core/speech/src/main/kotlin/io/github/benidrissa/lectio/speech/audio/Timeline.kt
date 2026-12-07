package io.github.benidrissa.lectio.speech.audio

import io.github.benidrissa.lectio.model.SpeechKind

/**
 * The arithmetic of "back 10 or 30 seconds" and "forward", over the durations of the generated sentences.
 *
 * Time is audio time at normal speed (a "10 seconds" button always means 10 seconds of recording, whatever the playback speed).
 * [durationOf] may generate the sentence on demand, which is why it suspends.
 */
internal object Timeline {
    /**
     * The sentence to go back to: the latest one that started at least [backMs] before now, or the first one of the list.
     * With [positionMs] already past [backMs] into a long sentence, that is the current sentence again.
     */
    suspend fun backTarget(current: Int, positionMs: Long, backMs: Long, durationOf: suspend (Int) -> Long): Int {
        var index = current
        var elapsed = positionMs.coerceAtLeast(0L)
        while (elapsed < backMs && index > 0) {
            index--
            elapsed += durationOf(index)
        }
        return index
    }

    /**
     * The sentence to go forward to: the first one that starts at least [forwardMs] from now, or the last one of the list when
     * fewer than that remain.
     */
    suspend fun forwardTarget(current: Int, positionMs: Long, forwardMs: Long, last: Int, durationOf: suspend (Int) -> Long): Int {
        if (current >= last) return last
        var index = current + 1
        // Time from now to the start of [index].
        var until = (durationOf(current) - positionMs.coerceAtLeast(0L)).coerceAtLeast(0L)
        while (until < forwardMs && index < last) {
            until += durationOf(index)
            index++
        }
        return index.coerceAtMost(last)
    }
}

/** Pauses that the voice leaves after what it says: a longer one after a heading, a short one between sentences. */
internal object SpeechTiming {
    fun pauseAfterMs(kind: SpeechKind, embeddedVoice: Boolean): Int =
        when (kind) {
            SpeechKind.HEADING -> 700
            SpeechKind.CAPTION, SpeechKind.NOTICE -> 400
            // Neural models of the phone end a sentence without any silence; the engines of the system usually leave a little.
            SpeechKind.TEXT -> if (embeddedVoice) 220 else 100
            SpeechKind.SECTION_CUE -> 0
        }
}
