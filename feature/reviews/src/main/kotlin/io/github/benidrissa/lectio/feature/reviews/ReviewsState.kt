package io.github.benidrissa.lectio.feature.reviews

import io.github.benidrissa.lectio.model.ReviewCard
import io.github.benidrissa.lectio.model.ReviewGrade
import io.github.benidrissa.lectio.model.ReviewScheduler

/** About half a minute a card: an indicative figure from practice, not from a study. The screen says so. */
internal const val SECONDS_PER_CARD: Int = 30

/** Indicative minutes for [cards] cards, rounded up, at least one minute when there is a card. */
internal fun estimatedMinutes(cards: Int): Int = if (cards <= 0) 0 else (cards * SECONDS_PER_CARD + 59) / 60

/** The cards due today for one document. */
internal data class DocumentDue(val documentId: String, val title: String, val count: Int)

/** What the voice is doing for the current card in the "à voix haute" mode. */
internal enum class VoiceStep { NONE, SPEAKING_QUESTION, LISTENING, SPEAKING_ANSWER }

/** Why the voice is not used: the screen says so and keeps the touch way. */
internal enum class VoiceNotice {
    /** No natural voice for the language: audio stays off, and the person may choose or download one. */
    NO_NATURAL_VOICE,

    /** Good voices are on the phone, but none was listened to and accepted yet. */
    NEEDS_VALIDATION,

    /** The language of the document is not known and several languages have a voice: the reader asks which one it is. */
    LANGUAGE_UNKNOWN,

    /** The voice started and failed. */
    VOICE_FAILED,
}

/** Why dictation did not give an answer: the screen says so and keeps the touch way. */
internal enum class DictationNotice { UNAVAILABLE, PERMISSION_DENIED, OFFLINE_PACK_MISSING, NOTHING_HEARD }

/** The review in progress. [queue] is the list of the cards that were due when it started. */
internal data class ReviewSession(
    val queue: List<ReviewCard>,
    val position: Int = 0,
    /** True once the answer is shown. */
    val revealed: Boolean = false,
    /** What the person typed or dictated (or said, in voice mode), kept to compare with the answer. */
    val answer: String = "",
    val voice: VoiceStep = VoiceStep.NONE,
    /** True when the voice is ready for the current card, so that the answer is spoken as well. */
    val voiceOk: Boolean = false,
    /** The words heard so far while listening. */
    val partial: String = "",
    /** True while the microphone is open, from the voice mode or from the dictation button. */
    val dictating: Boolean = false,
    val dictation: DictationNotice? = null,
    val confirmRemove: Boolean = false,
    /** True while a grade or a removal is being saved: the buttons ignore touches. */
    val busy: Boolean = false,
    val forgot: Int = 0,
    val good: Int = 0,
    val easy: Int = 0,
    val removed: Int = 0,
) {
    val card: ReviewCard get() = queue[position.coerceIn(0, queue.lastIndex)]
    val total: Int get() = queue.size
    val reviewed: Int get() = forgot + good + easy

    /** Days until [card] comes back when graded [grade], from the scheduler of the contract. */
    fun returnInDays(grade: ReviewGrade): Int = ReviewScheduler.intervalDays(ReviewScheduler.next(card, grade, 0L).step)
}

/** The sober summary at the end of a session: « 9 cartes revues, 7 sues. Prochaine révision demain. » */
internal data class SessionSummary(
    val reviewed: Int,
    val known: Int,
    val removed: Int,
    /** Cards still due when the session ended (the person left early). */
    val remainingDue: Int,
    /** When the next card falls due, when none is due now. */
    val next: WhenLabel?,
)

internal data class ReviewsUiState(
    /** False until the deck has been read once. */
    val loaded: Boolean = false,
    val cardsTotal: Int = 0,
    val dueCount: Int = 0,
    val dueByDocument: List<DocumentDue> = emptyList(),
    val estimatedMinutes: Int = 0,
    /** When the next card falls due, said in days; only when nothing is due now. */
    val next: WhenLabel? = null,
    val voiceMode: Boolean = false,
    val voiceNotice: VoiceNotice? = null,
    /** The language that has no voice, for the notice that names it; empty when none is named. */
    val voiceNoticeLanguage: String = "",
    val dictationAvailable: Boolean = true,
    /** True while the screen must ask for the RECORD_AUDIO permission. */
    val micRequest: Boolean = false,
    val session: ReviewSession? = null,
    val summary: SessionSummary? = null,
    /** True when saving a grade failed. */
    val problem: Boolean = false,
)
