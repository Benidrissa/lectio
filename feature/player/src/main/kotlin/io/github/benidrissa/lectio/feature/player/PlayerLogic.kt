package io.github.benidrissa.lectio.feature.player

import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.sentence
import io.github.benidrissa.lectio.model.sentenceCount
import kotlinx.coroutines.CancellationException

/* The pure rules of the audio controls, kept apart from the screens so that they are tested without any interface. */

internal const val MIN_SPEED = 0.8f
internal const val MAX_SPEED = 2f

/** Above this speed the interface reminds the person that understanding drops. */
internal const val SPEED_WARNING_ABOVE = 1.5f

/** The speed slider moves in steps of 0.1 from 0.8 to 2.0: thirteen positions, hence eleven steps between the two ends. */
internal const val SPEED_SLIDER_STEPS = 11

/** Four values fit in one row of a narrow phone; the slider reaches everything in between. */
internal val QUICK_SPEEDS: List<Float> = listOf(0.8f, 1f, 1.5f, 2f)

/** Minutes offered by the sleep timer. 0 stands for "off". */
internal val SLEEP_OPTIONS: List<Int> = listOf(0, 5, 15, 30, 60)

/** Longest sentence shown in the large text, for a block that is read whole and is not a sentence (a very long caption). */
private const val MAX_SHOWN_CHARS = 700

/** Rounds to the nearest tenth and keeps the speed inside the range the voice accepts. */
internal fun snapSpeed(raw: Float): Float = (Math.round(raw * 10) / 10f).coerceIn(MIN_SPEED, MAX_SPEED)

/** True above 1.5×. A small margin keeps a slider value such as 1.5000001 from raising the reminder. */
internal fun isAboveWarningSpeed(speed: Float): Boolean = speed > SPEED_WARNING_ABOVE + 0.001f

/** "1,5" for 1.5 and "1" for 1.0: the number of a speed in French, without the times sign. */
internal fun formatSpeedNumber(speed: Float): String {
    val hundredths = Math.round(speed * 100)
    val whole = hundredths / 100
    val fraction = hundredths % 100
    return when {
        fraction == 0 -> whole.toString()
        fraction % 10 == 0 -> "$whole,${fraction / 10}"
        else -> "$whole,${fraction.toString().padStart(2, '0')}"
    }
}

/** "1,5×". */
internal fun formatSpeed(speed: Float): String = formatSpeedNumber(speed) + "×"

/**
 * Whole minutes left on the sleep timer, rounded up. 0 means "less than a minute", which is also what is shown for a timer
 * whose time has just run out but which the player has not cleared yet.
 */
internal fun sleepMinutesLeft(endsAt: Long, now: Long): Int {
    val left = endsAt - now
    return if (left <= 60_000L) 0 else ((left + 59_999L) / 60_000L).toInt()
}

/** The option of the sleep timer that a remaining time most likely comes from: the smallest one that is not shorter. */
internal fun nearestSleepOption(minutesLeft: Int): Int =
    SLEEP_OPTIONS.filter { it > 0 }.firstOrNull { it >= minutesLeft } ?: SLEEP_OPTIONS.last()

/** Share of the items that are generated and cached, 0..1. */
internal fun preparedFraction(prepared: Int, total: Int): Float =
    if (total <= 0) 0f else (prepared.toFloat() / total).coerceIn(0f, 1f)

internal fun AudioState.isFullyPrepared(): Boolean = total > 0 && preparedItems >= total

/** True when the voice has been measured and speaks more slowly than the phone can make it: the whole audio should be made ahead. */
internal fun shouldSuggestPreparing(realTimeFactor: Float?): Boolean = realTimeFactor != null && realTimeFactor > 1f

/** The small bar is shown from the moment the voice is asked for until it ends. A finished or idle player shows nothing. */
internal fun AudioState.showsMiniBar(): Boolean = status != AudioStatus.IDLE && status != AudioStatus.ENDED

/** True while the person wants sound: the button then offers a pause. */
internal fun AudioState.wantsToPlay(): Boolean =
    status == AudioStatus.PLAYING || status == AudioStatus.BUFFERING || status == AudioStatus.PREPARING

/** The error to tell about. A player in the error status always has one, even if the controller left the detail out. */
internal fun AudioState.shownError(): AudioError? = error ?: if (status == AudioStatus.ERROR) AudioError.OTHER else null

/** True when the voice cannot go on (as opposed to a problem such as a full storage, with which it carries on). */
internal fun AudioState.hasFailed(): Boolean = status == AudioStatus.ERROR

/** Pressing play again retries after a failure, except when there is no voice at all: then another voice must be chosen. */
internal fun AudioState.canRetry(): Boolean = hasFailed() && shownError() != AudioError.NO_VOICE

/** An error for which the person can fix something by choosing another voice. */
internal fun AudioError.isAboutVoice(): Boolean = this == AudioError.NO_VOICE || this == AudioError.VOICE_FAILED

/** Position in the list of what is spoken, 0..1, counting the item being spoken. */
internal fun AudioState.positionFraction(): Float = if (total <= 0) 0f else ((index + 1).toFloat() / total).coerceIn(0f, 1f)

/** The item being spoken, 1 based, never outside the list. */
internal fun AudioState.shownPosition(): Int = if (total <= 0) 0 else (index + 1).coerceIn(1, total)

/**
 * The text to show for what is being spoken: the sentence of the block, or the whole block when the voice reads a heading or a
 * caption (no sentence number). Null when nothing is being spoken or the document is not loaded.
 */
internal fun spokenText(content: DocumentContent?, block: Int?, sentence: Int?): String? {
    if (content == null || block == null) return null
    val found = content.blocks.getOrNull(block) ?: return null
    // A document with odd sentence offsets must not crash the player: fall back to the whole block.
    val text =
        try {
            if (sentence != null && sentence in 0 until found.sentenceCount) found.sentence(sentence) else found.text.trim()
        } catch (e: IndexOutOfBoundsException) {
            found.text.trim()
        }
    if (text.isBlank()) return null
    return shortenShown(text)
}

private fun shortenShown(text: String): String =
    if (text.length <= MAX_SHOWN_CHARS) text else text.take(MAX_SHOWN_CHARS).trimEnd() + "…"

/**
 * The text to show in the large sentence. When the voice reads a translation, what is said is [AudioState.text]: the sentence of
 * the stored document is the source text and would show the wrong language. Between two items that text is null, and so is the
 * result, so that the sheet keeps the sentence it showed. Without a translation the sentence is looked up in the document,
 * unless the player was given what is said (the sentences an AI chose in the skim, which can be two).
 */
internal fun shownSpokenText(state: AudioState, content: DocumentContent?): String? {
    val given = state.text?.trim()?.takeIf { it.isNotEmpty() }?.let(::shortenShown)
    return if (state.translated) given else given ?: spokenText(content, state.block, state.sentence)
}

/**
 * Keeps the text of the document being listened to, so that the sentence can be looked up at every step of the voice without
 * reading it again. It lives as long as the sheet that created it.
 */
internal class ContentCache(private val documents: DocumentRepository) {
    private var cachedId: String? = null
    private var cached: DocumentContent? = null

    /** The text of [documentId], or null when there is none or it cannot be read. A failure is not remembered: the next call tries again. */
    suspend fun get(documentId: String?): DocumentContent? {
        if (documentId == null) return null
        if (documentId == cachedId) return cached
        val loaded =
            try {
                documents.content(documentId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } catch (e: OutOfMemoryError) {
                null
            }
        if (loaded != null) {
            cachedId = documentId
            cached = loaded
        }
        return loaded
    }
}
