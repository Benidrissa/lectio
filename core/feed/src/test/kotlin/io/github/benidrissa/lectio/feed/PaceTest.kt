package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The adaptation of a run: the habits read from a log, the risk of a drop, and what is changed. Invented facts only. */
class PaceTest {
    private val minute = 60_000L
    private val now = Fx.at(10)

    private fun right(n: Int, at: Long, ms: Long = 4_000) = Fx.event(n, at).copy(durationMs = ms)

    private fun wrong(n: Int, at: Long, ms: Long = 4_000) = Fx.event(n, at, verdict = Verdict.WRONG, coverage = 0.3f).copy(durationMs = ms)

    private fun declined(n: Int, at: Long) = Fx.event(n, at, verdict = Verdict.DECLINED, confidence = null)

    /** A session of [verdicts] (true: right), one answer a minute from [start]. */
    private fun session(start: Long, vararg verdicts: Boolean, firstFact: Int = 0): List<FeedEvent> =
        verdicts.mapIndexed { i, ok -> if (ok) right(firstFact + i, start + i * minute) else wrong(firstFact + i, start + i * minute) }

    private fun item(n: Int, freshness: Freshness = Freshness.DUE, chance: Float = 1f, kind: ItemKind = ItemKind.CARD): FeedItem =
        Fx.item(n, freshness, kind).copy(retrievability = chance)

    // ---- Sessions -------------------------------------------------------------------------------------------------------

    @Test
    fun answersMoreThanHalfAnHourApartAreTwoSessions() {
        val events = listOf(right(0, now), right(1, now + 10 * minute), right(2, now + 40 * minute), right(3, now + 71 * minute))
        assertEquals(listOf(3, 1), Pace.sessions(events).map { it.size })
        // In any order, and a refused answer is no answer.
        val refused = Fx.event(9, now + 200 * minute, verdict = Verdict.REJECTED)
        assertEquals(listOf(3, 1), Pace.sessions(events.reversed() + refused).map { it.size })
    }

    @Test
    fun theSessionUnderWayIsTheOneWhoseLastAnswerIsRecent() {
        val events = session(Fx.at(9), true, true) + session(now - 5 * minute, true, false)
        val (past, current) = Pace.split(events, now)
        assertEquals(1, past.size)
        assertEquals(2, current.size)

        // An hour later nothing is under way: both are past sessions.
        val (later, none) = Pace.split(events, now + 60 * minute)
        assertEquals(2, later.size)
        assertTrue(none.isEmpty())
        assertEquals(emptyList<List<FeedEvent>>() to emptyList<FeedEvent>(), Pace.split(emptyList(), now))
    }

    // ---- Habits ---------------------------------------------------------------------------------------------------------

    @Test
    fun aNewReaderHasNoHabitYet() {
        val profile = Pace.profile(listOf(session(Fx.at(9), true, false)), now, Fx.UTC)
        assertEquals(1, profile.sessions)
        assertNull(profile.usualSessionAnswers)
        assertNull(profile.usualAnswerMs)
        assertNull(profile.successRate)
        assertNull(profile.usualReturnDays)
        assertEquals(PaceThresholds.MISSES_IN_A_ROW, profile.missesInARow)
        assertEquals(ReaderProfile(), Pace.profile(emptyList(), now, Fx.UTC))
    }

    @Test
    fun theUsualLengthOfASessionIsTheMiddleOneOfTheLatest() {
        val past = listOf(session(Fx.at(5), true, true), session(Fx.at(6), true, true, true, true, true, true), session(Fx.at(7), true, true, true, true))
        assertEquals(4, Pace.profile(past, now, Fx.UTC).usualSessionAnswers)
        assertNull(Pace.profile(past.take(2), now, Fx.UTC).usualSessionAnswers)
    }

    @Test
    fun theUsualTimeAndTheRateOfSuccessNeedEightAnswers() {
        val seven = List(7) { right(it, Fx.at(8) + it * minute, ms = 1_000L * (it + 1)) }
        assertNull(Pace.profile(listOf(seven), now, Fx.UTC).usualAnswerMs)

        val eight = seven + wrong(7, Fx.at(8) + 7 * minute, ms = 8_000)
        val profile = Pace.profile(listOf(eight), now, Fx.UTC)
        assertEquals(4_000L, profile.usualAnswerMs)
        assertEquals(7f / 8f, profile.successRate)
    }

    @Test
    fun aPersonWhoUsuallyMissesMoreThanHalfIsGivenOneMoreMiss() {
        val mostlyWrong = List(8) { if (it < 3) right(it, Fx.at(8) + it * minute) else wrong(it, Fx.at(8) + it * minute) }
        val profile = Pace.profile(listOf(mostlyWrong), now, Fx.UTC)
        assertEquals(3f / 8f, profile.successRate)
        assertEquals(PaceThresholds.MISSES_IN_A_ROW_WHEN_OFTEN_WRONG, profile.missesInARow)
    }

    @Test
    fun theDaysBetweenTwoDaysOfPracticeAndTheDaysAway() {
        val past = listOf(session(Fx.at(1), true), session(Fx.at(2), true), session(Fx.at(3), true), session(Fx.at(5), true))
        val profile = Pace.profile(past, now, Fx.UTC)
        assertEquals(1f, profile.usualReturnDays)
        assertEquals(5, profile.daysAway)
        assertNull(Pace.profile(past.take(3), now, Fx.UTC).usualReturnDays)
        // A session earlier today: the person is not away.
        assertNull(Pace.profile(past + listOf(session(now - 3 * 60 * minute, true)), now, Fx.UTC).daysAway)
    }

    @Test
    fun theLastDayOfPracticeIsTheDayOfTheLastAnswer() {
        // A session that starts ten minutes before the turn of the day (04:00) and ends ten minutes after it.
        val late = listOf(right(0, Fx.at(8, 15, 50)), right(1, Fx.at(8, 16, 10)))
        assertEquals(listOf(Fx.dayOf(Fx.at(8)), Fx.dayOf(Fx.at(9))), late.map { it.day })
        assertEquals(1, Pace.profile(listOf(late), now, Fx.UTC).daysAway)
    }

    @Test
    fun theLastSessionEndedBadlyWhenItEndedOnMissesInARow() {
        assertTrue(Pace.profile(listOf(session(Fx.at(9), true, false, false)), now, Fx.UTC).lastSessionEndedBadly)
        assertFalse(Pace.profile(listOf(session(Fx.at(9), false, false, true)), now, Fx.UTC).lastSessionEndedBadly)
        assertFalse(Pace.profile(listOf(session(Fx.at(8), false, false), session(Fx.at(9), true, false)), now, Fx.UTC).lastSessionEndedBadly)
        // The second chance of the first miss, found right, does not make the end a good one.
        val secondChance = Fx.event(1, Fx.at(9) + 4 * minute, freshness = Freshness.RELEARN)
        assertTrue(Pace.profile(listOf(session(Fx.at(9), true, false, false) + secondChance), now, Fx.UTC).lastSessionEndedBadly)
    }

    // ---- The risk in a session --------------------------------------------------------------------------------------------

    private val plain = ReaderProfile()

    private fun risk(profile: ReaderProfile, events: List<FeedEvent>, skips: Int = 0) = Pace.read(profile, events, skips)

    @Test
    fun aSessionThatGoesWellIsNoRisk() {
        assertEquals(PaceReading(DropRisk.LOW, emptySet(), 0), risk(plain, emptyList()))
        assertEquals(PaceReading(DropRisk.LOW, emptySet(), 0), risk(plain, session(now, true, false, true)))
        // One miss is an ordinary thing.
        assertEquals(DropRisk.LOW, risk(plain, session(now, true, true, false)).risk)
    }

    @Test
    fun twoMissesInARowRaiseTheRiskAndThreeMakeItHigh() {
        val two = risk(plain, session(now, true, false, false))
        assertEquals(DropRisk.RISING, two.risk)
        assertEquals(setOf(PaceSignal.MISSES_IN_A_ROW), two.signals)
        assertEquals(DropRisk.HIGH, risk(plain, session(now, false, false, false)).risk)
    }

    @Test
    fun whatIsNotAMissDoesNotCountInTheRow() {
        val partly = Fx.event(1, now + minute, verdict = Verdict.PARTIAL)
        assertEquals(DropRisk.LOW, risk(plain, listOf(wrong(0, now), partly, wrong(2, now + 2 * minute))).risk)
        val contested = wrong(1, now + minute).copy(contested = true)
        assertEquals(DropRisk.LOW, risk(plain, listOf(wrong(0, now), contested)).risk)
        // A second chance, right or wrong, is left out: the row of real misses goes on through it.
        val again = Fx.event(0, now + 2 * minute, freshness = Freshness.RELEARN)
        assertEquals(DropRisk.RISING, risk(plain, listOf(wrong(0, now), wrong(1, now + minute), again)).risk)
        val refused = Fx.event(5, now + 3 * minute, verdict = Verdict.REJECTED)
        assertEquals(DropRisk.RISING, risk(plain, listOf(wrong(0, now), wrong(1, now + minute), refused)).risk)
    }

    @Test
    fun givingUpWeighsMoreThanAMiss() {
        val once = risk(plain, listOf(right(0, now), declined(1, now + minute)))
        assertEquals(DropRisk.LOW, once.risk)
        assertEquals(setOf(PaceSignal.GAVE_UP), once.signals)
        // A miss then « Je ne sais pas »: two misses in a row, and the person gave up.
        val after = risk(plain, listOf(wrong(0, now), declined(1, now + minute)))
        assertEquals(DropRisk.HIGH, after.risk)
        assertEquals(setOf(PaceSignal.MISSES_IN_A_ROW, PaceSignal.GAVE_UP), after.signals)
    }

    @Test
    fun cardsPassedAreASignalTheLogDoesNotHold() {
        assertEquals(PaceReading(DropRisk.LOW, setOf(PaceSignal.SKIPPED), 1), risk(plain, session(now, true), skips = 1))
        assertEquals(DropRisk.RISING, risk(plain, session(now, true), skips = 2).risk)
        assertEquals(DropRisk.HIGH, risk(plain, session(now, true, false, false), skips = 1).risk)
    }

    @Test
    fun aSessionAsLongAsUsualIsASignalOnlyWhenTheUsualIsKnown() {
        val usual = ReaderProfile(sessions = 5, usualSessionAnswers = 4)
        assertEquals(emptySet<PaceSignal>(), risk(usual, session(now, true, true, true)).signals)
        val reached = risk(usual, session(now, true, true, true, true))
        assertEquals(PaceReading(DropRisk.LOW, setOf(PaceSignal.PAST_USUAL_LENGTH), 1), reached)
        // With a card passed, the risk rises.
        assertEquals(DropRisk.RISING, risk(usual, session(now, true, true, true, true), skips = 1).risk)
        assertEquals(emptySet<PaceSignal>(), risk(plain, session(now, true, true, true, true, true, true, true)).signals)
    }

    @Test
    fun anAnswerFarSlowerThanUsualOrAMissInNoTimeBreaksTheRhythm() {
        val usual = ReaderProfile(usualAnswerMs = 4_000)
        assertEquals(setOf(PaceSignal.RHYTHM_BROKEN), risk(usual, listOf(right(0, now, ms = 12_000))).signals)
        assertEquals(emptySet<PaceSignal>(), risk(usual, listOf(right(0, now, ms = 11_999))).signals)
        assertEquals(setOf(PaceSignal.RHYTHM_BROKEN), risk(usual, listOf(wrong(0, now, ms = 1_000))).signals)
        // Right in no time is a memory that holds, not a drop.
        assertEquals(emptySet<PaceSignal>(), risk(usual, listOf(right(0, now, ms = 1_000))).signals)
        // Without a usual time nothing is said.
        assertEquals(emptySet<PaceSignal>(), risk(plain, listOf(right(0, now, ms = 600_000))).signals)
    }

    @Test
    fun theHintTwiceInARowIsASignal() {
        val hinted = { n: Int -> Fx.event(n, now + n * minute, hintUsed = true) }
        assertEquals(setOf(PaceSignal.HINTS), risk(plain, listOf(hinted(0), hinted(1))).signals)
        assertEquals(emptySet<PaceSignal>(), risk(plain, listOf(hinted(0), right(1, now + minute))).signals)
        assertEquals(emptySet<PaceSignal>(), risk(plain, listOf(hinted(0))).signals)
    }

    @Test
    fun aPersonWhoOftenMissesIsReadWithTheirOwnMeasure() {
        val often = ReaderProfile(successRate = 0.4f)
        assertEquals(DropRisk.LOW, risk(often, session(now, false, false)).risk)
        assertEquals(DropRisk.RISING, risk(often, session(now, false, false, false)).risk)
        assertEquals(DropRisk.HIGH, risk(often, session(now, false, false, false, false)).risk)
    }

    // ---- The risk at the start --------------------------------------------------------------------------------------------

    @Test
    fun aStartIsARiskAfterABadEndOrAfterDaysAway() {
        assertEquals(PaceReading(DropRisk.LOW, emptySet(), 0), Pace.readStart(plain))
        assertEquals(PaceReading(DropRisk.RISING, setOf(PaceSignal.LAST_SESSION_ENDED_BADLY), 2), Pace.readStart(ReaderProfile(lastSessionEndedBadly = true)))
        assertEquals(setOf(PaceSignal.LONGER_AWAY_THAN_USUAL), Pace.readStart(ReaderProfile(daysAway = 3)).signals)
        assertEquals(emptySet<PaceSignal>(), Pace.readStart(ReaderProfile(daysAway = 2)).signals)
        assertEquals(DropRisk.HIGH, Pace.readStart(ReaderProfile(daysAway = 4, lastSessionEndedBadly = true)).risk)
    }

    @Test
    fun daysAwayAreMeasuredAgainstThePersonsOwnRhythm() {
        // Someone who comes every other day is not away after three days, and is after four.
        assertEquals(emptySet<PaceSignal>(), Pace.readStart(ReaderProfile(daysAway = 3, usualReturnDays = 2f)).signals)
        assertEquals(setOf(PaceSignal.LONGER_AWAY_THAN_USUAL), Pace.readStart(ReaderProfile(daysAway = 4, usualReturnDays = 2f)).signals)
        // Someone who comes every day is away after three days, as anyone.
        assertEquals(setOf(PaceSignal.LONGER_AWAY_THAN_USUAL), Pace.readStart(ReaderProfile(daysAway = 3, usualReturnDays = 1f)).signals)
    }

    // ---- What is changed --------------------------------------------------------------------------------------------------

    private val rising = PaceReading(DropRisk.RISING, setOf(PaceSignal.MISSES_IN_A_ROW), 2)
    private val high = PaceReading(DropRisk.HIGH, setOf(PaceSignal.MISSES_IN_A_ROW), 3)

    @Test
    fun aLowRiskOrAnEmptyRestChangesNothing() {
        val rest = listOf(item(1, chance = 0.4f), item(2, chance = 0.9f))
        assertTrue(Pace.advise(PaceReading(DropRisk.LOW, emptySet(), 1), rest).changesNothing)
        assertTrue(Pace.advise(high, emptyList()).changesNothing)
        assertTrue(RunAdvice.NONE.changesNothing)
    }

    @Test
    fun whenTheRiskRisesTheSurestCardComesNext() {
        val rest = listOf(item(1, chance = 0.4f), item(2, chance = 0.9f), item(3, chance = 0.7f))
        val advice = Pace.advise(rising, rest)
        assertEquals(rest[1].key, advice.nextKey)
        assertNull(advice.keep)
        assertEquals(DropRisk.RISING, advice.risk)
        assertEquals(setOf(PaceSignal.MISSES_IN_A_ROW), advice.signals)
    }

    @Test
    fun whenTheRiskIsHighTheRunEndsOnTheSurestCard() {
        val rest = listOf(item(1, chance = 0.4f), item(2, chance = 0.9f), item(3, chance = 0.7f))
        val advice = Pace.advise(high, rest)
        assertEquals(rest[1].key, advice.nextKey)
        assertEquals(1, advice.keep)
    }

    @Test
    fun withNoCardSureEnoughAHighRiskEndsTheRunAtOnce() {
        val rest = listOf(item(1, Freshness.NEW), item(2, chance = 0.5f))
        assertEquals(RunAdvice(DropRisk.HIGH, setOf(PaceSignal.MISSES_IN_A_ROW), nextKey = null, keep = 0), Pace.advise(high, rest))
        // A risk that only rises then leaves the run as it is.
        assertTrue(Pace.advise(rising, rest).changesNothing)
    }

    @Test
    fun theSurestCardIsNeverASecondChanceAndRarelyANewFact() {
        val again = item(1, Freshness.RELEARN, chance = 1f)
        val due = item(2, chance = 0.7f)
        assertEquals(due.key, Pace.surest(listOf(again, due))?.key)
        assertNull(Pace.surest(listOf(again)))
        // A fact never asked is a coin toss; with a blank, its cue makes it just sure enough.
        assertNull(Pace.surest(listOf(item(3, Freshness.NEW))))
        val blank = item(4, Freshness.NEW, kind = ItemKind.CLOZE)
        assertEquals(blank.key, Pace.surest(listOf(item(3, Freshness.NEW), blank))?.key)
        // The earliest wins a tie.
        val first = item(5, chance = 0.8f)
        assertEquals(first.key, Pace.surest(listOf(first, item(6, chance = 0.8f)))?.key)
    }

    @Test
    fun theChanceOfACardIsItsRetrievabilityAndACueAddsALittle() {
        assertEquals(0.7f, Pace.chance(item(1, chance = 0.7f)))
        assertEquals(0.5f, Pace.chance(item(1, Freshness.NEW)))
        assertEquals(0.85f, Pace.chance(item(1, chance = 0.7f, kind = ItemKind.CLOZE)), 0.0001f)
        assertEquals(1f, Pace.chance(item(1, chance = 0.95f, kind = ItemKind.CLOZE)))
    }

    // ---- The tutor ---------------------------------------------------------------------------------------------------------

    private fun talk(session: List<FeedEvent>, history: List<FeedEvent> = session, profile: ReaderProfile = plain) =
        Pace.talkAbout(Pace.read(profile, session), session, history)

    @Test
    fun aTalkIsProposedAboutTheIdeaThatMakesTheDropComeCloser() {
        // Two misses in a row: the talk is about the second, the one on screen.
        assertEquals(Fx.factId(2), talk(session(now, true, false, false)))
        // « Je ne sais pas » after a miss.
        assertEquals(Fx.factId(1), talk(listOf(wrong(0, now), declined(1, now + minute))))
    }

    @Test
    fun anOrdinaryMissOrARightAnswerProposesNoTalk() {
        assertNull(talk(session(now, true, true, false)))
        assertNull(talk(listOf(right(0, now), declined(1, now + minute))))
        assertNull(talk(session(now, false, false, true)))
        assertNull(talk(emptyList()))
        // Contested: the person says it was no miss.
        assertNull(talk(listOf(wrong(0, now), wrong(1, now + minute).copy(contested = true))))
        // A risk that comes from the length of the session says nothing of an idea.
        val usual = ReaderProfile(sessions = 5, usualSessionAnswers = 2, usualAnswerMs = 1_000)
        assertNull(talk(listOf(right(0, now), wrong(1, now + minute, ms = 9_000)), profile = usual))
    }

    @Test
    fun anIdeaMissedTwoDaysInARowResistsWhateverTheRisk() {
        val yesterday = wrong(3, Fx.at(9))
        val today = listOf(right(0, now), wrong(3, now + minute))
        assertEquals(Fx.factId(3), talk(today, history = today + yesterday))
        // Found again in between, or on its last answer of yesterday: it does not resist.
        assertNull(talk(today, history = today + yesterday + right(3, Fx.at(9) + 5 * minute)))
        assertNull(talk(today, history = today + wrong(3, Fx.at(7)) + right(3, Fx.at(9))))
        // The second chance of yesterday, found right a moment after the answer was shown, changes nothing to that day.
        val secondChance = Fx.event(3, Fx.at(9) + 5 * minute, freshness = Freshness.RELEARN)
        assertEquals(Fx.factId(3), talk(today, history = today + yesterday + secondChance))
        // Missed for the first time today.
        assertNull(talk(today, history = today))
    }

    @Test
    fun theTalkIsAlwaysAboutTheLastAnswerNeverAnOlderOne() {
        // The second chance of an older miss was missed too: the last real answer was right, nothing is proposed.
        val again = Fx.event(0, now + 3 * minute, verdict = Verdict.WRONG, freshness = Freshness.RELEARN)
        assertNull(talk(listOf(wrong(0, now), wrong(1, now + minute), right(2, now + 2 * minute), again)))
    }

    @Test
    fun atTheStartARiskOnlyShortensTheRun() {
        val start = PaceReading(DropRisk.RISING, setOf(PaceSignal.LAST_SESSION_ENDED_BADLY), 2)
        val rest = listOf(item(1, chance = 0.4f), item(2, chance = 0.9f), item(3, chance = 0.7f), item(4))
        val advice = Pace.advise(start, rest, atStart = true)
        // Three cards with the one on screen; the order is the planner's, which already opens on the surest.
        assertEquals(RunAdvice(DropRisk.RISING, setOf(PaceSignal.LAST_SESSION_ENDED_BADLY), nextKey = null, keep = 2), advice)
        // A run already that short is left alone.
        assertTrue(Pace.advise(start, rest.take(2), atStart = true).changesNothing)
    }
}
