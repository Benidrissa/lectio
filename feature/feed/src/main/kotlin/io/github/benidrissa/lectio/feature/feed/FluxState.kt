package io.github.benidrissa.lectio.feature.feed

import androidx.annotation.StringRes
import io.github.benidrissa.lectio.feed.QuestBoard
import io.github.benidrissa.lectio.feed.QuestKind
import io.github.benidrissa.lectio.feed.service.FeedSupply
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FactLevel
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.FeedOutcome
import io.github.benidrissa.lectio.model.Scoreboard
import io.github.benidrissa.lectio.model.Surprise
import io.github.benidrissa.lectio.model.Confidence

/** Which of the faces of Flux is on screen. */
internal enum class FluxScreenKind {
    /** The first run is being prepared. */
    LOADING,

    /** The service threw. Show « Flux est indisponible » and the library button; [FluxViewModel.retry] tries again. */
    UNAVAILABLE,

    /** prefs.enabled is false: show « Flux est désactivé » and « Réactiver Flux » ([FluxViewModel.enable]). */
    DISABLED,

    /** The current card of the run: [FluxState.current]. */
    CARDS,

    /** The recap of the run: [FluxState.recap]. */
    RECAP,

    /** Nothing more today, or nothing at all yet ([FluxState.neverAny]), with the supply counts. */
    END,
}

/** Where a card of the run is. */
internal enum class CardPhase {
    /** The person types or dictates from memory; the source is hidden. */
    ASKING,

    /** Long answer or self-evaluation: show the answer and the source, the person picks Juste / Presque / Raté. Nothing is recorded yet. */
    GRADING,

    /** Judged: [FluxCard.outcome] holds the verdict, the points and the level. */
    ANSWERED,

    /** « Passer ». */
    SKIPPED,
}

/**
 * One card of the run. [text] is what is in the answer field. Buttons « Sûr » and « Pas sûr » are enabled when [canAnswer].
 */
internal data class FluxCard(
    val item: FeedItem,
    val phase: CardPhase = CardPhase.ASKING,
    val text: String = "",
    val hintShown: Boolean = false,
    /** True when the last try was rejected (copied, too short...): the card stays in ASKING with [text] to rephrase. */
    val rejected: Boolean = false,
    /** The reason given by the service, or null: then the screen uses its own line. Only meaningful when [rejected]. */
    val rejectedMessage: String? = null,
    /** In GRADING: the bet already made with the button « Sûr » or « Pas sûr ». */
    val confidence: Confidence? = null,
    /** The text that was judged, once ANSWERED. */
    val givenText: String = "",
    val outcome: FeedOutcome? = null,
    /** « Ma réponse était juste » was used. */
    val contested: Boolean = false,
    /** « Cette carte est inutile » was used. */
    val flaggedUseless: Boolean = false,
    /** A submit is on its way: every button is off. */
    val submitting: Boolean = false,
    /** The text came from dictation and was not edited after. */
    val dictated: Boolean = false,
    /** One change of the text added more than a few characters at once (a paste). Stays until the field is emptied. */
    val pasted: Boolean = false,
    /** When the card became current, for the elapsed time of the attempt. */
    val shownAt: Long = 0,
    /** The points the contest of this answer added (the correcting row of the log), 0 before a contest. */
    val correctionPoints: Int = 0,
    /** The quests of the day this answer completed, for « Quête accomplie ». */
    val questsDone: List<QuestKind> = emptyList(),
    /** The adaptation brought this card forward as the one the person is the most likely to find: « Pour reprendre pied ». */
    val breather: Boolean = false,
    /** The idea of this card resists: a talk with the tutor is proposed under its answer, and on the recap until it is opened. */
    val tutorOffer: Boolean = false,
    /** The person opened the tutor from this card: the recap does not propose it again. */
    val tutorOpened: Boolean = false,
) {
    /** A talk with the tutor is proposed about this card: its idea resists, and the person did not contest the verdict since. */
    val proposesTutor: Boolean get() = tutorOffer && !contested

    /** Not shown yet and nothing done on it: only such a card may be moved or left for a later run by the adaptation. */
    val untouched: Boolean
        get() = phase == CardPhase.ASKING && text.isEmpty() && !hintShown && !submitting && outcome == null

    /**
     * « Sûr » and « Pas sûr » are on: enough words, and the last try was not refused with this very text (the same words would be
     * refused again and written to the log again). Typing anything clears [rejected].
     */
    val canAnswer: Boolean
        get() = phase == CardPhase.ASKING && !submitting && !rejected && FluxFormat.wordCount(text) >= item.minWords

    /** « Indice » can be offered: not used yet, and the expected answer has a letter or a digit to start with. */
    val hintAvailable: Boolean
        get() = !hintShown && FluxFormat.hint(item.expected) != null

    /** The hint to show: null until « Indice » is used. */
    val hint: FluxHint?
        get() = if (hintShown) FluxFormat.hint(item.expected) else null

    /** « Ma réponse était juste » can be offered: the service said it is contestable and it was not used yet. */
    val canContest: Boolean
        get() = phase == CardPhase.ANSWERED && outcome?.contestable == true && !contested
}

/** A fact whose level changed in the run: [from] and [to] (a drop is a change too). */
internal data class FluxLevelChange(val factSentence: String, val documentTitle: String, val from: FactLevel, val to: FactLevel)

/** The recap of a finished run. The appointment is in [FluxState.appointmentAt]. */
internal data class FluxRecap(
    /** Points won in the run. */
    val points: Int,
    /** Cards that were judged (not skipped). */
    val answered: Int,
    val levelChanges: List<FluxLevelChange>,
    /** The last surprise of the run, for the one line of the recap. */
    val surprise: Surprise?,
    /** From the quiet hours start to the day's roll-over by the local clock: « Terminer » first and the sleep line. */
    val late: Boolean,
    /** False when the service said the run was the last one: « Encore cinq » would find nothing. */
    val canContinue: Boolean,
    /** The choices of « Quand voulez-vous revoir ? » that make sense now. */
    val choices: List<AppointmentChoice>,
)

/** A quiet notice for an action that failed. The state stays usable. */
internal enum class FluxNotice(@StringRes val message: Int) {
    SUBMIT_FAILED(R.string.flux_notice_submit_failed),
    NEXT_RUN_FAILED(R.string.flux_notice_next_run_failed),
    SETTINGS_FAILED(R.string.flux_notice_settings_failed),
    MARK_FAILED(R.string.flux_notice_mark_failed),
}

/**
 * Everything the Flux screen shows. It is immutable: the view model replaces it after each action. [screen] says which face to
 * draw; the other fields are read by that face.
 */
internal data class FluxState(
    val screen: FluxScreenKind = FluxScreenKind.LOADING,
    /** Sober mode (hide points, ring, flame, level), haptics, judge mode, quiet hours... */
    val prefs: EngagementPrefs = EngagementPrefs(),
    /** For the header: ring, streak, level. Null until the service gave one. */
    val board: Scoreboard? = null,
    val runId: Long = 0,
    /** The run, in order. A requeued card is appended. */
    val cards: List<FluxCard> = emptyList(),
    /** The current card; meaningful on [FluxScreenKind.CARDS]. */
    val index: Int = 0,
    /** Set on [FluxScreenKind.RECAP]. */
    val recap: FluxRecap? = null,
    /** The « Objectif du jour atteint » moment is showing: draw it over the screen, then call dismissGoalReached. Once a day. */
    val showGoalReached: Boolean = false,
    /** The answer that reached the goal also earned a rest: the goal moment says « Répit gagné ». */
    val restGained: Boolean = false,
    /** The run is a restart after days away: three items, and no backlog count in the header. */
    val reprise: Boolean = false,
    /** True while « Encore cinq » or « Réactiver Flux » waits for the service. */
    val busy: Boolean = false,
    /** The true supply, for the end state; null when unknown. */
    val supply: FeedSupply? = null,
    /** On END: no idea at all yet (first launch): « Lisez une partie, puis revenez ». Else: nothing more today. */
    val neverAny: Boolean = false,
    /** « Jour sans matière : votre série est gardée »: a streak to keep, fewer than 3 payable ideas and no valid attempt today. */
    val neutralDay: Boolean = false,
    /** The next appointment (recap and end): its moment, null when none, and the number of ideas then. */
    val appointmentAt: Long? = null,
    val appointmentCount: Int = 0,
    /** The choice made in this session, to mark it in the drop-down. */
    val appointmentChoice: AppointmentChoice? = null,
    /** For « Reprendre ma lecture »: the document opened last, null when none was ever opened. */
    val lastDocumentId: String? = null,
    /** Idle, Listening(partial) or Failed(problem): the mic button and its note. */
    val dictation: DictationUi = DictationUi.Idle,
    val notice: FluxNotice? = null,
    /** The quests of the day and how far along they are; null until they were read, or when the app gives no source for them. */
    val quests: QuestBoard? = null,
    /** The adaptation made this run shorter, and why: said on the recap. Null for a run left at its length. */
    val paceNote: PaceNote? = null,
) {
    val current: FluxCard? get() = if (screen == FluxScreenKind.CARDS) cards.getOrNull(index) else null

    /**
     * The bet buttons are on. Not while the dictation listens: the words not yet written into the field would be lost, so the
     * person stops the dictation first (or it ends by itself).
     */
    val canAnswer: Boolean get() = current?.canAnswer == true && dictation !is DictationUi.Listening

    /**
     * The microphone is offered when the settings allow it. Whether the phone has a recogniser is not asked at the start (that
     * would build the speech stack on the first screen of the app): the first touch finds out, and says so in a note.
     */
    val dictationAvailable: Boolean get() = prefs.dictationEnabled

    /**
     * The card the recap proposes a talk with the tutor about: the last idea that resisted and was not talked about yet. Not an
     * answer the person contested since: they say it was no miss.
     */
    val tutorCard: FluxCard? get() = cards.lastOrNull { it.proposesTutor && !it.tutorOpened }

    /** « n sur m » of the run: [position] counts from 1. */
    val position: Int get() = index + 1
    val total: Int get() = cards.size

    /** « Aujourd'hui : 14 réponses, il en reste 16 avant que les points baissent » (the daily line of the menu). Null without a board. */
    val answersToday: Int? get() = board?.validAttemptsToday
    val answersLeftAtFullPay: Int? get() = board?.let { FluxFormat.answersLeftAtFullPay(it.validAttemptsToday) }
}
