package io.github.benidrissa.lectio.feed.service

import io.github.benidrissa.lectio.feed.DropRisk
import io.github.benidrissa.lectio.feed.Fx
import io.github.benidrissa.lectio.feed.PaceSignal
import io.github.benidrissa.lectio.feed.RunAdvice
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FeedAttempt
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.SurprisePolicy
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.testing.FakeFeedSources
import io.github.benidrissa.lectio.testing.FakeReviews
import io.github.benidrissa.lectio.testing.FeedSamples
import io.github.benidrissa.lectio.testing.InMemoryFeedEventStore
import io.github.benidrissa.lectio.testing.typedAttempt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The advice for a run, read from an in-memory log of invented answers. */
class PaceAdvisorTest {
    private val minute = 60_000L
    private val now = Fx.at(10)
    private val store = InMemoryFeedEventStore()
    private val advisor = PaceAdvisor(store, zone = { Fx.UTC }, dispatcher = Dispatchers.Unconfined)

    /** Four cards still to come: the second is the one the person is the most likely to find. */
    private val rest: List<FeedItem> =
        listOf(
            Fx.item(1).copy(retrievability = 0.4f),
            Fx.item(2).copy(retrievability = 0.9f),
            Fx.item(3, Freshness.NEW),
            Fx.item(4).copy(retrievability = 0.7f),
        )

    private suspend fun missed(n: Int, at: Long) = store.append(Fx.event(n, at, verdict = Verdict.WRONG, coverage = 0.3f))

    private suspend fun found(n: Int, at: Long) = store.append(Fx.event(n, at))

    @Test
    fun anEmptyLogAsksForNoChange() = runTest {
        assertTrue(advisor.advice(now, rest, skipsInARow = 0, atRunStart = true).changesNothing)
        assertTrue(advisor.advice(now, rest, skipsInARow = 0, atRunStart = false).changesNothing)
        assertTrue(advisor.advice(now, emptyList(), skipsInARow = 3, atRunStart = false).changesNothing)
        assertNull(advisor.advice(now, emptyList(), skipsInARow = 0, atRunStart = false).talk)
    }

    @Test
    fun twoMissesJustNowBringTheSurestCardNext() = runTest {
        found(10, now - 3 * minute)
        missed(11, now - 2 * minute)
        missed(12, now - minute)

        val advice = advisor.advice(now, rest, skipsInARow = 0, atRunStart = false)
        assertEquals(DropRisk.RISING, advice.risk)
        assertEquals(setOf(PaceSignal.MISSES_IN_A_ROW), advice.signals)
        assertEquals(rest[1].key, advice.nextKey)
        assertNull(advice.keep)
    }

    @Test
    fun aThirdMissOrACardPassedEndsTheRunOnTheSurestCard() = runTest {
        missed(11, now - 2 * minute)
        missed(12, now - minute)

        val advice = advisor.advice(now, rest, skipsInARow = 1, atRunStart = false)
        assertEquals(DropRisk.HIGH, advice.risk)
        assertEquals(rest[1].key, advice.nextKey)
        assertEquals(1, advice.keep)
    }

    @Test
    fun aTalkIsProposedAboutTheAnswerJustMissedEvenOnTheLastCard() = runTest {
        missed(11, now - 2 * minute)
        missed(12, now - minute)

        assertEquals(Fx.factId(12), advisor.advice(now, rest, skipsInARow = 0, atRunStart = false).talk)
        // The last card of the run: nothing to move, the talk is still worth proposing.
        val last = advisor.advice(now, emptyList(), skipsInARow = 0, atRunStart = false)
        assertTrue(last.changesNothing)
        assertEquals(Fx.factId(12), last.talk)
        // After a card passed the card on screen is not that answer; and a run that starts proposes none.
        assertNull(advisor.advice(now, rest, skipsInARow = 1, atRunStart = false).talk)
        assertNull(advisor.advice(now, rest, skipsInARow = 0, atRunStart = true).talk)
    }

    @Test
    fun anIdeaMissedYesterdayAndTodayIsWorthATalkAtOnce() = runTest {
        missed(11, Fx.at(9))
        found(10, now - 2 * minute)
        missed(11, now - minute)

        val advice = advisor.advice(now, rest, skipsInARow = 0, atRunStart = false)
        assertEquals(DropRisk.LOW, advice.risk)
        assertTrue(advice.changesNothing)
        assertEquals(Fx.factId(11), advice.talk)
    }

    @Test
    fun aRunAskedForInTheMiddleOfASessionIsLeftAsThePlannerMadeIt() = runTest {
        missed(11, now - 2 * minute)
        missed(12, now - minute)

        assertEquals(RunAdvice.NONE, advisor.advice(now, rest, skipsInARow = 0, atRunStart = true))
    }

    @Test
    fun aSessionThatStartsAfterABadEndIsShort() = runTest {
        // Yesterday ended on two misses; nothing since.
        found(10, Fx.at(9))
        missed(11, Fx.at(9) + minute)
        missed(12, Fx.at(9) + 2 * minute)

        val advice = advisor.advice(now, rest, skipsInARow = 0, atRunStart = true)
        assertEquals(setOf(PaceSignal.LAST_SESSION_ENDED_BADLY), advice.signals)
        assertEquals(2, advice.keep)
        assertNull(advice.nextKey)
        // In the middle of the run that follows, yesterday is no longer a reason: only what happens now.
        assertTrue(advisor.advice(now, rest, skipsInARow = 0, atRunStart = false).changesNothing)
    }

    @Test
    fun aReturnAfterDaysAwayIsShortToo() = runTest {
        found(10, Fx.at(6))

        val advice = advisor.advice(now, rest, skipsInARow = 0, atRunStart = true)
        assertEquals(setOf(PaceSignal.LONGER_AWAY_THAN_USUAL), advice.signals)
        assertEquals(2, advice.keep)
    }

    @Test
    fun theHabitsOfThePersonMoveTheirOwnThresholds() = runTest {
        // Three past sessions of two answers each: this person usually stops after two.
        for (day in 7..9) {
            found(20 + day, Fx.at(day))
            found(30 + day, Fx.at(day) + minute)
        }
        found(1, now - 2 * minute)
        found(2, now - minute)

        // Two answers today, one card passed: as long as usual and a skip, the surest card comes next.
        val advice = advisor.advice(now, rest, skipsInARow = 1, atRunStart = false)
        assertEquals(setOf(PaceSignal.SKIPPED, PaceSignal.PAST_USUAL_LENGTH), advice.signals)
        assertEquals(DropRisk.RISING, advice.risk)
        assertEquals(rest[1].key, advice.nextKey)
    }

    @Test
    fun answersWrittenByTheRealServiceAreReadTheSameWay() = runTest {
        // The service judges and writes; the advisor only reads what it wrote. Two answers that have nothing of what was expected.
        val at = FeedSamples.NOW
        val service =
            FeedServiceImpl(store, FakeFeedSources(), FakeReviews(), zone = { Fx.UTC }, surprises = SurprisePolicy { _, _ -> null }, dispatcher = Dispatchers.Unconfined, clock = { at })
        val offTopic = "Les oiseaux migrateurs traversent le désert chaque printemps"
        assertEquals(Verdict.WRONG, service.submit(FeedSamples.item(0), typedAttempt(offTopic), runId = 1, now = at).judgement.verdict)
        assertTrue(advisor.advice(at + 1_000, rest, skipsInARow = 0, atRunStart = false).changesNothing)
        assertEquals(Verdict.WRONG, service.submit(FeedSamples.item(1), typedAttempt("$offTopic encore"), runId = 1, now = at + minute).judgement.verdict)

        val advice = advisor.advice(at + minute + 1_000, rest, skipsInARow = 0, atRunStart = false)
        assertEquals(setOf(PaceSignal.MISSES_IN_A_ROW), advice.signals)
        assertEquals(rest[1].key, advice.nextKey)

        // « Je ne sais pas » on top of two misses: the run ends on the surest card.
        val declined = FeedAttempt(text = "", mode = AnswerMode.TYPED, confidence = null, declined = true)
        assertEquals(Verdict.DECLINED, service.submit(FeedSamples.item(2), declined, runId = 1, now = at + 2 * minute).judgement.verdict)
        val after = advisor.advice(at + 2 * minute + 1_000, rest, skipsInARow = 0, atRunStart = false)
        assertEquals(DropRisk.HIGH, after.risk)
        assertEquals(1, after.keep)
    }

    @Test
    fun aResetOfTheGameForgetsTheHabitsAndTheSession() = runTest {
        missed(11, now - 2 * minute)
        missed(12, now - minute)
        store.kvPut(QuestBoardReader.PREFS, PrefsJson.encode(EngagementPrefs(resetAt = now - 30_000)))

        assertTrue(advisor.advice(now, rest, skipsInARow = 0, atRunStart = false).changesNothing)
    }
}
