package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Verdict

/** What the log of events means, said once for every part of the engine. */
object FeedHistory {
    /**
     * The events that count for the game on the day [today]: those after the person's reset, and not dated more than
     * [Thresholds.FUTURE_DAYS_TOLERATED] day after today (a clock that was ahead). Levels, the board and the planner are all
     * built from these. Only the gap of a new answer is measured on the whole log: resetting the game does not make a fact
     * seen five minutes ago a new one.
     */
    fun counted(events: List<FeedEvent>, prefs: EngagementPrefs, today: Long): List<FeedEvent> =
        events.filter { it.at > prefs.resetAt && it.day <= today + Thresholds.FUTURE_DAYS_TOLERATED }

    /**
     * Replay order: by time, then by id (stable for events that have none). On one device the two orders are the same. They are
     * not once the log holds what the person did on another device: an answer of yesterday that arrives today gets a later id,
     * and is still an answer of yesterday.
     */
    fun inOrder(events: List<FeedEvent>): List<FeedEvent> = events.sortedWith(compareBy<FeedEvent>({ it.at }, { it.id }))

    /**
     * A valid attempt: an answer that was judged right, partly right or wrong. "Je ne sais pas" (DECLINED), a refused answer
     * (REJECTED) and the correcting row of a contest (which is stored as REJECTED) are not.
     */
    fun isValidAttempt(event: FeedEvent): Boolean =
        event.verdict == Verdict.RIGHT || event.verdict == Verdict.PARTIAL || event.verdict == Verdict.WRONG

    /** An exposure: the answer was shown afterwards. Every event but a refused one. */
    fun isExposure(event: FeedEvent): Boolean = event.verdict != Verdict.REJECTED

    /**
     * A wrong answer that came back empty-handed: under [Thresholds.EMPTY_ANSWER_UNDER_COVERAGE] of what was expected. Four
     * words of any kind pass the gate; they are an attempt, paid as any attempt (the bet included), but they are not work on
     * a fact: see [countsForTheDay]. A [coverage] that is not known (null) is never empty-handed.
     */
    fun isEmptyHanded(verdict: Verdict, coverage: Float?): Boolean =
        verdict == Verdict.WRONG && coverage != null && coverage < Thresholds.EMPTY_ANSWER_UNDER_COVERAGE

    /** Whether [event] makes its fact one of the facts worked on that day: a valid attempt that is not empty-handed. */
    fun countsForTheDay(event: FeedEvent): Boolean = isValidAttempt(event) && !isEmptyHanded(event.verdict, event.coverage)

    /**
     * The rank, from 1, of [event] among the valid attempts of its day in [events] (replay order): the `dailyIndex` it was paid
     * with. For an event that is not in [events], the rank it would take at the end of its day.
     */
    fun dailyIndexOf(event: FeedEvent, events: List<FeedEvent>): Int {
        val sameDay = inOrder(events).filter { it.day == event.day && isValidAttempt(it) }
        val position = if (event.id != 0L) sameDay.indexOfFirst { it.id == event.id } else sameDay.indexOfFirst { it === event }
        return if (position >= 0) position + 1 else sameDay.size + 1
    }
}
