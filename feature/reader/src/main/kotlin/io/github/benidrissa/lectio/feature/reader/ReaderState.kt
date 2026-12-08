package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.text.TextRange
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.AudioAvailability
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.Evidence
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.Skeleton
import io.github.benidrissa.lectio.model.TimeBudget
import io.github.benidrissa.lectio.model.VoiceReadiness

internal enum class ReaderPhase { LOADING, READY, UNAVAILABLE }

/** A passage of the text that answers one of the person's questions. Only the question is kept here, never its answer. */
internal data class AnswerMark(val questionId: Long, val block: Int, val range: TextRange, val question: String)

/** The sentence the voice is on. [sentence] is -1 when the voice reads the whole block (a heading, a caption). */
internal data class Spoken(val block: Int, val sentence: Int)

internal sealed interface ReaderSheet {
    data object Display : ReaderSheet

    data object Toc : ReaderSheet

    /** What is known of the skim mode: its evidence, its warning and a way to the sources. */
    data object SkimInfo : ReaderSheet

    /**
     * No natural voice is ready for the document; [readiness] tells which language is missing a voice, which languages have one,
     * and whether voices wait for a listen-and-accept or need a download.
     */
    data class NoVoice(val readiness: VoiceReadiness) : ReaderSheet {
        val availability: AudioAvailability get() = readiness.availability
    }

    data class Questions(val marks: List<AnswerMark>) : ReaderSheet
}

/** A short line shown for a few seconds at the bottom of the text. */
internal enum class ReaderNotice { MARK_HINT, NOTHING_TO_READ, AUDIO_FAILED }

/**
 * Asks the list to show [block]. With [exact] the block goes to the top of the screen (table of contents); otherwise the list only
 * moves when the block is not on screen yet (search results, the voice).
 */
internal data class ScrollRequest(val block: Int, val token: Long, val exact: Boolean)

internal data class SearchState(
    val query: String = "",
    val matches: List<SearchMatch> = emptyList(),
    /** Index in [matches] of the match in focus, or -1. */
    val current: Int = -1,
    val truncated: Boolean = false,
    val searching: Boolean = false,
    /** Changes each time the focus moves, so that the list scrolls again even to the same match. */
    val focusToken: Long = 0,
) {
    val byBlock: Map<Int, List<SearchMatch>> = matches.groupBy { it.block }
    val currentMatch: SearchMatch? get() = matches.getOrNull(current)
}

/** The blocks of the part this session works on, or null when it covers the whole document. */
internal val ReaderState.part: IntRange?
    get() = if (plan.hasPart) (plan.firstBlock ?: 0)..(plan.lastBlock ?: 0) else null

/** Everything the reader screen shows, kept by the view model so that a rotation loses nothing. */
internal data class ReaderState(
    val phase: ReaderPhase = ReaderPhase.LOADING,
    val document: DocumentInfo? = null,
    val content: DocumentContent? = null,
    /** The plan of the running session, or a plain one when the document is simply opened. */
    val plan: ReadingPlan = ReadingPlan(),
    /** The person chose "Continuer la lecture" at the end of the part: the end marker no longer asks. */
    val partContinued: Boolean = false,
    val skeleton: Skeleton? = null,
    /** The block to open the list on. */
    val initialBlock: Int = 0,
    val settings: AppSettings = AppSettings(),
    val skim: Boolean = false,
    /** Dimmed blocks that the person touched open; they stay open while the screen lives. */
    val revealed: Set<Int> = emptySet(),
    val coverage: Coverage = Coverage.EMPTY,
    /** Passages that answer a question, by block. */
    val marks: Map<Int, List<AnswerMark>> = emptyMap(),
    val budget: TimeBudget? = null,
    val timerHidden: Boolean = false,
    val skimEvidence: Evidence? = null,
    /** What the studies say of listening, shown where the voice is offered. */
    val listeningEvidence: Evidence? = null,
    /** The line "Ce mode retient l'essentiel, pas les détails." is on screen. */
    val skimWarning: Boolean = false,
    /** The voice is active for this document. */
    val audioActive: Boolean = false,
    val spoken: Spoken? = null,
    /** The list follows the spoken sentence until the person scrolls by hand. */
    val followVoice: Boolean = true,
    val followToken: Long = 0,
    val sheet: ReaderSheet? = null,
    val barsVisible: Boolean = true,
    val search: SearchState? = null,
    val scrollRequest: ScrollRequest? = null,
    val showOriginal: Boolean = false,
    val showPlayer: Boolean = false,
    val notice: ReaderNotice? = null,
    val noticeToken: Long = 0,
)
