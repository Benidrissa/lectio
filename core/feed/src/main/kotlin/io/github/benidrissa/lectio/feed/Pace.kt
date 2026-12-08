package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.model.cued
import java.time.ZoneId

/** How near the person is to dropping the run. */
enum class DropRisk { LOW, RISING, HIGH }

/** What the reading of the risk saw. Each one is a fact of the log or of the screen, never a guess about the person. */
enum class PaceSignal {
    /** Several answers missed in a row (as many as is unusual for this person). */
    MISSES_IN_A_ROW,

    /** The last answer was « Je ne sais pas ». */
    GAVE_UP,

    /** Cards were passed just now. */
    SKIPPED,

    /** The session is as long as this person's sessions usually are. */
    PAST_USUAL_LENGTH,

    /** The last answer took far longer than this person's usual one, or was missed in a fraction of it. */
    RHYTHM_BROKEN,

    /** The last answers all needed the hint. */
    HINTS,

    /** At the start of a session: the one before ended on answers missed in a row. */
    LAST_SESSION_ENDED_BADLY,

    /** At the start of a session: the person has been away longer than usual. */
    LONGER_AWAY_THAN_USUAL,
}

/**
 * The habits of one person, read from their own log: nothing here is an average of other people. A value is null until the log
 * holds enough to say it ([PaceThresholds]); the reading of the risk then does without it.
 */
data class ReaderProfile(
    /** Past sessions the habits were read from (the session under way is not one of them). */
    val sessions: Int = 0,
    /** The usual number of answers in a session. */
    val usualSessionAnswers: Int? = null,
    /** The usual time of an answer, in milliseconds. */
    val usualAnswerMs: Long? = null,
    /** The usual share of right answers, 0 to 1. */
    val successRate: Float? = null,
    /** The usual number of days from one day of practice to the next. */
    val usualReturnDays: Float? = null,
    /** Days since the last day of practice before today; null when there was none. */
    val daysAway: Int? = null,
    /** The last past session ended on as many misses in a row as is a signal for this person. */
    val lastSessionEndedBadly: Boolean = false,
) {
    /** How many misses in a row are unusual for this person. */
    val missesInARow: Int
        get() = if (successRate != null && successRate < PaceThresholds.OFTEN_WRONG_UNDER) PaceThresholds.MISSES_IN_A_ROW_WHEN_OFTEN_WRONG else PaceThresholds.MISSES_IN_A_ROW
}

/** The risk at one moment, with what it was read from. */
data class PaceReading(val risk: DropRisk, val signals: Set<PaceSignal>, val score: Int)

/**
 * What to do with the cards of the run that were not shown yet. [nextKey] is the key of the card to bring next (the one the
 * person is the most likely to find), null to leave the order. [keep] is how many of those cards stay in the run, counted after
 * the move, null to keep them all: the others are not lost, they are still due and come back in a later run.
 *
 * [talk] is apart from the run: the fact of the answer just given, when it is worth proposing a talk with the tutor about it
 * ([Pace.talkAbout]); null otherwise.
 */
data class RunAdvice(
    val risk: DropRisk,
    val signals: Set<PaceSignal>,
    val nextKey: String? = null,
    val keep: Int? = null,
    val talk: FactId? = null,
) {
    /** Nothing to change in the cards to come ([talk] is not about them). */
    val changesNothing: Boolean get() = nextKey == null && keep == null

    companion object {
        val NONE = RunAdvice(DropRisk.LOW, emptySet())
    }
}

/**
 * The adaptation of a run to the person: when a drop is coming, and what to change. Pure: the same arguments give the same
 * answer.
 *
 * The apps that hold attention best predict the moment a person is about to leave and change what comes next so that they
 * stay. This reads the same kind of signals, from the person's own log only, and uses them the other way round: when a drop
 * is coming it brings forward a card the person is likely to find, and when it is near it ends the run on that card, so that
 * the session finishes well and the person comes back. What builds memory is coming back after a delay, not a longer sitting.
 * Nothing here changes a point, a level or a due date: only the order and the length of a run.
 */
object Pace {
    /**
     * The answers of the log cut into sessions, oldest first: two answers more than [PaceThresholds.SESSION_GAP_MINUTES] apart
     * belong to two sessions. Refused attempts and the correcting rows of a contest are not answers.
     */
    fun sessions(events: List<FeedEvent>): List<List<FeedEvent>> {
        val answers = events.filter { FeedHistory.isExposure(it) }.sortedWith(compareBy<FeedEvent>({ it.at }, { it.id }))
        val out = ArrayList<MutableList<FeedEvent>>()
        for (event in answers) {
            val last = out.lastOrNull()
            if (last != null && event.at - last.last().at <= SESSION_GAP_MILLIS) last.add(event) else out.add(mutableListOf(event))
        }
        return out
    }

    /**
     * The session under way at [now] (its last answer is at most [PaceThresholds.SESSION_GAP_MINUTES] old), or an empty list,
     * and the sessions before it.
     */
    fun split(events: List<FeedEvent>, now: Long): Pair<List<List<FeedEvent>>, List<FeedEvent>> {
        val all = sessions(events)
        val last = all.lastOrNull() ?: return emptyList<List<FeedEvent>>() to emptyList()
        return if (now - last.last().at <= SESSION_GAP_MILLIS) all.dropLast(1) to last else all to emptyList()
    }

    /** The habits of the person from their [past] sessions, seen on the day of [now]. */
    fun profile(past: List<List<FeedEvent>>, now: Long, zone: ZoneId = ZoneId.systemDefault()): ReaderProfile {
        val recent = past.takeLast(PaceThresholds.PROFILE_SESSIONS)
        val answers = past.flatten().filter { isJudged(it) }.takeLast(PaceThresholds.PROFILE_ANSWERS)
        val enough = answers.size >= PaceThresholds.PROFILE_MIN_ANSWERS
        val times = answers.map { it.durationMs }.filter { it > 0 }
        val successRate = if (enough) answers.count { isRight(it) }.toFloat() / answers.size else null
        val days = past.map { it.first().day }.distinct().sorted()
        // The last day of practice is the day of the last answer: a session that runs past the turn of the day ends on the next.
        val lastDay = past.maxOfOrNull { session -> session.maxOf { it.day } }
        val returns = days.zipWithNext { a, b -> (b - a).toInt() }.takeLast(PaceThresholds.PROFILE_SESSIONS)
        val today = DayClock.dayOf(now, zone)
        val draft =
            ReaderProfile(
                sessions = recent.size,
                usualSessionAnswers = if (recent.size >= PaceThresholds.PROFILE_MIN_SESSIONS) median(recent.map { it.size.toLong() })?.toInt() else null,
                usualAnswerMs = if (times.size >= PaceThresholds.PROFILE_MIN_ANSWERS) median(times) else null,
                successRate = successRate,
                usualReturnDays = if (returns.size >= PaceThresholds.PROFILE_MIN_RETURNS) median(returns.map { it.toLong() })?.toFloat() else null,
                daysAway = lastDay?.takeIf { it < today }?.let { (today - it).toInt() },
            )
        val lastSession = past.lastOrNull().orEmpty()
        return draft.copy(lastSessionEndedBadly = missesAtTheEnd(lastSession) >= draft.missesInARow)
    }

    /**
     * The risk in the middle of a session: [session] holds its answers so far, [skipsInARow] the cards passed just now (the log
     * does not hold them, the screen counts them).
     */
    fun read(profile: ReaderProfile, session: List<FeedEvent>, skipsInARow: Int = 0): PaceReading {
        val signals = LinkedHashSet<PaceSignal>()
        var score = 0
        val judged = session.filter { isJudged(it) }
        val last = judged.lastOrNull()

        val misses = missesAtTheEnd(session)
        if (misses >= profile.missesInARow) {
            signals += PaceSignal.MISSES_IN_A_ROW
            score += if (misses > profile.missesInARow) PaceThresholds.WEIGHT_MISSES_ONE_MORE else PaceThresholds.WEIGHT_MISSES
        }
        if (last?.verdict == Verdict.DECLINED) {
            signals += PaceSignal.GAVE_UP
            score += PaceThresholds.WEIGHT_GAVE_UP
        }
        if (skipsInARow > 0) {
            signals += PaceSignal.SKIPPED
            score += if (skipsInARow > 1) PaceThresholds.WEIGHT_SKIPS else PaceThresholds.WEIGHT_SKIP
        }
        val usualLength = profile.usualSessionAnswers
        if (usualLength != null && usualLength > 0 && session.size >= usualLength) {
            signals += PaceSignal.PAST_USUAL_LENGTH
            score += PaceThresholds.WEIGHT_PAST_USUAL_LENGTH
        }
        val usualTime = profile.usualAnswerMs
        if (last != null && usualTime != null && last.durationMs > 0) {
            val slow = last.durationMs >= usualTime * PaceThresholds.SLOW_FACTOR
            val rushed = last.verdict == Verdict.WRONG && !last.contested && last.durationMs <= usualTime / PaceThresholds.RUSHED_DIVISOR
            if (slow || rushed) {
                signals += PaceSignal.RHYTHM_BROKEN
                score += PaceThresholds.WEIGHT_RHYTHM
            }
        }
        val latest = judged.takeLast(PaceThresholds.HINTS_IN_A_ROW)
        if (latest.size == PaceThresholds.HINTS_IN_A_ROW && latest.all { it.hintUsed }) {
            signals += PaceSignal.HINTS
            score += PaceThresholds.WEIGHT_HINTS
        }
        return PaceReading(levelOf(score), signals, score)
    }

    /** The risk before the first answer of a session: what the past says of this start. */
    fun readStart(profile: ReaderProfile): PaceReading {
        val signals = LinkedHashSet<PaceSignal>()
        if (profile.lastSessionEndedBadly) signals += PaceSignal.LAST_SESSION_ENDED_BADLY
        val away = profile.daysAway
        val usual = profile.usualReturnDays
        if (away != null && away >= PaceThresholds.AWAY_MIN_DAYS && (usual == null || away >= usual * PaceThresholds.AWAY_USUAL_FACTOR)) {
            signals += PaceSignal.LONGER_AWAY_THAN_USUAL
        }
        val score = signals.size * PaceThresholds.WEIGHT_START
        return PaceReading(levelOf(score), signals, score)
    }

    /**
     * What to do with [rest], the cards of the run after the one on screen, none of them shown yet, in their order.
     *
     * In the middle of a session: nothing while the risk is low; when it rises, the surest card comes next; when it is high the
     * run ends after that card, or at once when no card left is sure enough to be worth ending on. At the start of a session
     * ([atStart]) a risk only shortens the run to [PaceThresholds.GENTLE_RUN_SIZE] cards, the one on screen included: the planner
     * already opens every run on its surest card.
     */
    fun advise(reading: PaceReading, rest: List<FeedItem>, atStart: Boolean = false): RunAdvice {
        if (reading.risk == DropRisk.LOW || rest.isEmpty()) return RunAdvice(reading.risk, reading.signals)
        if (atStart) {
            val keep = (PaceThresholds.GENTLE_RUN_SIZE - 1).takeIf { it < rest.size }
            return RunAdvice(reading.risk, reading.signals, keep = keep)
        }
        val breather = surest(rest)
        // The first of the rest is next anyway: naming it changes nothing in the order, and still marks it for the screen.
        return when (reading.risk) {
            DropRisk.HIGH -> RunAdvice(reading.risk, reading.signals, nextKey = breather?.key, keep = if (breather != null) 1 else 0)
            else -> RunAdvice(reading.risk, reading.signals, nextKey = breather?.key)
        }
    }

    /**
     * The fact to propose a talk with the tutor about, right after an answer: the fact of the last answer of [session], when
     * that answer was missed and either the drop is coming because of misses or of « Je ne sais pas » ([reading]), or the idea
     * resists: it was missed on each of the last [PaceThresholds.STUBBORN_DAYS] days it was asked, today included ([history]
     * holds the counted events of every day). Null otherwise: a single miss is an ordinary thing, and an idea that is only
     * forgotten comes back by itself.
     *
     * The reason is not to keep the person a little longer. A missed answer that comes back missed is rarely a matter of
     * memory: something was not understood, and being asked questions about it is what helps. It is also the moment the person
     * is the most likely to leave, so it is a way to bring them back that is worth their time.
     */
    fun talkAbout(reading: PaceReading, session: List<FeedEvent>, history: List<FeedEvent>): FactId? {
        val last = session.lastOrNull { isJudged(it) } ?: return null
        if (!isMiss(last)) return null
        val pressed = reading.risk != DropRisk.LOW && (PaceSignal.MISSES_IN_A_ROW in reading.signals || PaceSignal.GAVE_UP in reading.signals)
        return if (pressed || resists(last.factId, history)) last.factId else null
    }

    /** Whether the fact was missed on each of the last [PaceThresholds.STUBBORN_DAYS] days it was asked (the last answer of a day speaks for that day). */
    private fun resists(factId: FactId, history: List<FeedEvent>): Boolean {
        val byDay = history.filter { it.factId == factId && isJudged(it) }.sortedWith(compareBy<FeedEvent>({ it.at }, { it.id })).groupBy { it.day }
        val lastDays = byDay.keys.sorted().takeLast(PaceThresholds.STUBBORN_DAYS)
        return lastDays.size == PaceThresholds.STUBBORN_DAYS && lastDays.all { day -> isMiss(byDay.getValue(day).last()) }
    }

    /**
     * The card of [rest] the person is the most likely to find, when that chance is at least
     * [PaceThresholds.BREATHER_MIN_CHANCE]; the earliest one wins a tie. A second chance is never chosen: it must stay some
     * cards away from its miss.
     */
    fun surest(rest: List<FeedItem>): FeedItem? =
        rest.filter { it.freshness != Freshness.RELEARN }
            .maxByOrNull { chance(it) }
            ?.takeIf { chance(it) >= PaceThresholds.BREATHER_MIN_CHANCE }

    /**
     * The chance that a card is found, 0 to 1: the retrievability of its fact, [PaceThresholds.NEW_FACT_CHANCE] for a fact never
     * asked, a little more when the form gives a cue.
     */
    fun chance(item: FeedItem): Float {
        val base = if (item.freshness == Freshness.NEW) PaceThresholds.NEW_FACT_CHANCE else item.retrievability
        return (base + if (item.kind.cued) PaceThresholds.CUE_BONUS else 0f).coerceIn(0f, 1f)
    }

    private fun levelOf(score: Int): DropRisk =
        when {
            score >= PaceThresholds.HIGH_FROM -> DropRisk.HIGH
            score >= PaceThresholds.RISING_FROM -> DropRisk.RISING
            else -> DropRisk.LOW
        }

    /** An answer that was judged or declined, the second chances left out: what says something of how the session goes. */
    private fun isJudged(event: FeedEvent): Boolean = event.freshness != Freshness.RELEARN && FeedHistory.isExposure(event)

    private fun isRight(event: FeedEvent): Boolean = event.verdict == Verdict.RIGHT || event.contested

    /** A miss: wrong or « Je ne sais pas », unless the person contested the verdict. Partly right is no miss. */
    private fun isMiss(event: FeedEvent): Boolean = !event.contested && (event.verdict == Verdict.WRONG || event.verdict == Verdict.DECLINED)

    /** How many misses in a row the answers of [session] end on. */
    private fun missesAtTheEnd(session: List<FeedEvent>): Int = session.filter { isJudged(it) }.takeLastWhile { isMiss(it) }.size

    /** The middle value (the lower of the two middle ones for an even count); null for an empty list. */
    private fun median(values: List<Long>): Long? = if (values.isEmpty()) null else values.sorted()[(values.size - 1) / 2]

    private const val SESSION_GAP_MILLIS: Long = PaceThresholds.SESSION_GAP_MINUTES * 60_000L
}
