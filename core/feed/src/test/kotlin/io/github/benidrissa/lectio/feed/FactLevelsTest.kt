package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.FactLevel
import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.FactState
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The level of a fact: earned by time, never by cramming, hints, self-grading, cued forms or contested answers. */
class FactLevelsTest {
    private val later = Fx.at(1000)

    private fun ev(
        at: Long,
        verdict: Verdict = Verdict.RIGHT,
        kind: ItemKind = ItemKind.CARD,
        evidence: EvidenceClass = EvidenceClass.RULES,
        hint: Boolean = false,
        contested: Boolean = false,
        gapDays: Float? = null,
        n: Int = 0,
        id: Long = 0,
        freshness: Freshness = Freshness.DUE,
    ): FeedEvent =
        Fx.event(n, at, verdict, kind, evidence, freshness = freshness, hintUsed = hint, contested = contested, gapDays = gapDays, id = id)

    // ---- what the service stores ----
    // A level is replayed from the gap stored in each event. Most tests state their answers by time only; `served` gives
    // them the gapDays the service would have stored (gapDays of the earlier answers and of the old card, measured before
    // the answer is written). An event that already has a gapDays keeps it.

    private fun snapshotFor(event: FeedEvent, main: FactSnapshot): FactSnapshot =
        if (event.factId == main.fact.id) main else Fx.fresh(event.factId.value.removePrefix("fact-").toInt())

    private fun filled(event: FeedEvent, soFar: List<FeedEvent>, main: FactSnapshot): FeedEvent =
        if (event.gapDays != null) event else event.copy(gapDays = FactLevels.gapDays(snapshotFor(event, main), soFar, event.at))

    private fun served(events: List<FeedEvent>, snapshot: FactSnapshot = Fx.fresh(0)): List<FeedEvent> {
        val done = ArrayList<FeedEvent>()
        for (event in FeedHistory.inOrder(events)) done.add(filled(event, done, snapshot))
        return done
    }

    private fun replay(snapshot: FactSnapshot, events: List<FeedEvent>, now: Long): FactState =
        FactLevels.replay(snapshot, served(events, snapshot), now)

    private fun changeOf(snapshot: FactSnapshot, earlier: List<FeedEvent>, event: FeedEvent, now: Long): LevelChange {
        val done = served(earlier, snapshot)
        return FactLevels.change(snapshot, done, filled(event, done, snapshot), now)
    }

    private fun levelOf(events: List<FeedEvent>, snapshot: FactSnapshot = Fx.fresh(0)): FactLevel =
        replay(snapshot, events, later).level

    private fun stateAt(level: FactLevel): FactState = FactState(Fx.factId(0), level, 0, null, null, 1f, false)

    private fun step(level: FactLevel, event: FeedEvent): FactLevel = FactLevels.transition(stateAt(level), event, Fx.fresh(0))

    /** CARD right on day 0, 7 and 35: RECALLED, RETAINED_7, ANCHORED_30. */
    private fun anchoredHistory(): List<FeedEvent> = listOf(ev(Fx.at(0)), ev(Fx.at(7)), ev(Fx.at(35)))

    // ---- the first answers ----

    @Test
    fun aNewFactAnsweredRightIsRecalled() {
        assertEquals(FactLevel.RECALLED, levelOf(listOf(ev(Fx.at(0)))))
    }

    @Test
    fun aNewFactAnsweredWrongIsTried() {
        assertEquals(FactLevel.TRIED, levelOf(listOf(ev(Fx.at(0), Verdict.WRONG))))
    }

    @Test
    fun aDeclinedAnswerLeavesANewFactNew() {
        assertEquals(FactLevel.NEW, levelOf(listOf(ev(Fx.at(0), Verdict.DECLINED))))
    }

    @Test
    fun aRejectedAttemptChangesNothingNotEvenTheGap() {
        assertEquals(FactLevel.NEW, levelOf(listOf(ev(Fx.at(0), Verdict.REJECTED))))
        // The rejected event on day 3 is no exposure: day 7 is seven days after day 0, not four after day 3.
        val events = listOf(ev(Fx.at(0)), ev(Fx.at(3), Verdict.REJECTED), ev(Fx.at(7)))
        assertEquals(FactLevel.RETAINED_7, levelOf(events))
    }

    @Test
    fun aPartialAnswerOnANewFactIsTriedAndNeverLowersALevel() {
        assertEquals(FactLevel.TRIED, levelOf(listOf(ev(Fx.at(0), Verdict.PARTIAL))))
        assertEquals(FactLevel.RECALLED, levelOf(listOf(ev(Fx.at(0)), ev(Fx.at(10), Verdict.PARTIAL))))
    }

    // ---- time is what climbs ----

    @Test
    fun rightAgainTheNextDayStaysRecalledAndFiveRightAnswersInFiveDaysNeverGoAboveIt() {
        assertEquals(FactLevel.RECALLED, levelOf(listOf(ev(Fx.at(0)), ev(Fx.at(1)))))
        assertEquals(FactLevel.RECALLED, levelOf((0..4).map { ev(Fx.at(it)) }))
    }

    @Test
    fun rightSixPointFourDaysAfterThePreviousExposureStaysRecalled() {
        assertEquals(FactLevel.RECALLED, levelOf(listOf(ev(Fx.at(0)), ev(Fx.at(6, 9, 36)))))
    }

    @Test
    fun rightSixPointFiveDaysAfterThePreviousExposureIsRetained7() {
        assertEquals(FactLevel.RETAINED_7, levelOf(listOf(ev(Fx.at(0)), ev(Fx.at(6, 12)))))
    }

    @Test
    fun twentySevenDaysLaterStaysRetained7AndTwentyEightMakesItAnchored30() {
        val base = listOf(ev(Fx.at(0)), ev(Fx.at(7)))
        assertEquals(FactLevel.RETAINED_7, levelOf(base + ev(Fx.at(34))))
        assertEquals(FactLevel.ANCHORED_30, levelOf(base + ev(Fx.at(35))))
    }

    @Test
    fun eightyFiveDaysLaterWithOnlyTheCardFormStaysAnchored30() {
        assertEquals(FactLevel.ANCHORED_30, levelOf(anchoredHistory() + ev(Fx.at(120))))
    }

    @Test
    fun eightyFiveDaysLaterWithASecondUncuedFormIsDurable90() {
        val events = listOf(ev(Fx.at(0)), ev(Fx.at(7), kind = ItemKind.SAY_AGAIN), ev(Fx.at(35)), ev(Fx.at(120)))
        assertEquals(FactLevel.DURABLE_90, levelOf(events))
        assertEquals(FactLevel.ANCHORED_30, levelOf(events.dropLast(1)))
    }

    @Test
    fun aCuedFormDoesNotCountAsTheSecondFormAndEightyFourDaysAreNotEnough() {
        val withCloze = listOf(ev(Fx.at(0)), ev(Fx.at(7)), ev(Fx.at(10), kind = ItemKind.CLOZE), ev(Fx.at(38)), ev(Fx.at(123)))
        assertEquals(FactLevel.ANCHORED_30, levelOf(withCloze))
        val tooSoon = listOf(ev(Fx.at(0)), ev(Fx.at(7), kind = ItemKind.SAY_AGAIN), ev(Fx.at(35)), ev(Fx.at(119)))
        assertEquals(FactLevel.ANCHORED_30, levelOf(tooSoon))
    }

    @Test
    fun aSecondFormThatWasSelfGradedOrHintedDoesNotCount() {
        val self = listOf(ev(Fx.at(0)), ev(Fx.at(7)), ev(Fx.at(35)), ev(Fx.at(36), kind = ItemKind.EXPLAIN, evidence = EvidenceClass.SELF))
        assertEquals(FactLevel.ANCHORED_30, levelOf(self + ev(Fx.at(121))))
        val hinted = listOf(ev(Fx.at(0)), ev(Fx.at(7)), ev(Fx.at(35)), ev(Fx.at(36), kind = ItemKind.EXPLAIN, hint = true))
        assertEquals(FactLevel.ANCHORED_30, levelOf(hinted + ev(Fx.at(121))))
    }

    @Test
    fun theGapIsTheStoredOneAndIsNeverRecomputedFromTheTimes() {
        // The gap was measured once, before the card was written: the replay trusts it, whatever the times say.
        assertEquals(FactLevel.RETAINED_7, levelOf(listOf(ev(Fx.at(0)), ev(Fx.at(1), gapDays = 100f))))
        assertEquals(FactLevel.RECALLED, levelOf(listOf(ev(Fx.at(0)), ev(Fx.at(7), gapDays = 0f))))
    }

    @Test
    fun aContestedEventIsStillAnExposureForTheNextGap() {
        // Day 9 is six days after the contested day 3 (not enough), though nine after day 0.
        val events = listOf(ev(Fx.at(0)), ev(Fx.at(3), contested = true), ev(Fx.at(9)))
        assertEquals(FactLevel.RECALLED, levelOf(events))
    }

    // ---- falling ----

    @Test
    fun aWrongAnswerTakesOneLevelDownFromEachLevelAndNeverBelowTried() {
        val expected =
            mapOf(
                FactLevel.NEW to FactLevel.TRIED,
                FactLevel.TRIED to FactLevel.TRIED,
                FactLevel.RECALLED to FactLevel.TRIED,
                FactLevel.RETAINED_7 to FactLevel.RECALLED,
                FactLevel.ANCHORED_30 to FactLevel.RETAINED_7,
                FactLevel.DURABLE_90 to FactLevel.ANCHORED_30,
            )
        for ((from, to) in expected) assertEquals("from $from", to, step(from, ev(Fx.at(0), Verdict.WRONG)))
    }

    @Test
    fun aDeclinedAnswerTakesOneLevelDownLikeAWrongOneButNeverRaisesANewFact() {
        val expected =
            mapOf(
                FactLevel.NEW to FactLevel.NEW,
                FactLevel.TRIED to FactLevel.TRIED,
                FactLevel.RECALLED to FactLevel.TRIED,
                FactLevel.RETAINED_7 to FactLevel.RECALLED,
                FactLevel.ANCHORED_30 to FactLevel.RETAINED_7,
                FactLevel.DURABLE_90 to FactLevel.ANCHORED_30,
            )
        for ((from, to) in expected) assertEquals("from $from", to, step(from, ev(Fx.at(0), Verdict.DECLINED)))
    }

    @Test
    fun aRejectedEventLeavesEveryLevelAsItIs() {
        for (level in FactLevel.values()) assertEquals(level, step(level, ev(Fx.at(0), Verdict.REJECTED)))
    }

    @Test
    fun afterADropTheLevelIsRegainedOnlyByTheSameRealDelay() {
        val history = listOf(ev(Fx.at(0)), ev(Fx.at(7)), ev(Fx.at(8), Verdict.WRONG))
        assertEquals(FactLevel.RECALLED, levelOf(history))
        assertEquals(FactLevel.RECALLED, levelOf(history + ev(Fx.at(9))))
        assertEquals(FactLevel.RETAINED_7, levelOf(history + ev(Fx.at(9)) + ev(Fx.at(16))))
    }

    // ---- what earns nothing ----

    @Test
    fun selfEvidenceNeverGoesAboveRecalledHoweverLongTheGap() {
        val events = listOf(ev(Fx.at(0), evidence = EvidenceClass.SELF), ev(Fx.at(30), evidence = EvidenceClass.SELF))
        assertEquals(FactLevel.RECALLED, levelOf(events))
        assertEquals(FactLevel.RECALLED, levelOf(events + ev(Fx.at(300), evidence = EvidenceClass.SELF)))
    }

    @Test
    fun aHintNeverRaisesAboveTriedFromNewAndNeverRaisesALevel() {
        assertEquals(FactLevel.TRIED, levelOf(listOf(ev(Fx.at(0), hint = true))))
        assertEquals(FactLevel.RECALLED, levelOf(listOf(ev(Fx.at(0)), ev(Fx.at(30), hint = true))))
        assertEquals(FactLevel.RETAINED_7, step(FactLevel.RETAINED_7, ev(Fx.at(0), hint = true, gapDays = 60f)))
    }

    @Test
    fun aContestedRightAnswerRaisesNothing() {
        assertEquals(FactLevel.RECALLED, levelOf(listOf(ev(Fx.at(0)), ev(Fx.at(30), contested = true))))
        assertEquals(FactLevel.RECALLED, step(FactLevel.RECALLED, ev(Fx.at(0), contested = true, gapDays = 30f)))
    }

    @Test
    fun aCuedKindCapsAtRecalledWhateverTheGap() {
        assertEquals(FactLevel.RECALLED, levelOf(listOf(ev(Fx.at(0), kind = ItemKind.CLOZE), ev(Fx.at(30), kind = ItemKind.CLOZE))))
        assertEquals(FactLevel.RECALLED, levelOf(listOf(ev(Fx.at(0)), ev(Fx.at(30), kind = ItemKind.PREDICT))))
        assertEquals(FactLevel.RETAINED_7, step(FactLevel.RETAINED_7, ev(Fx.at(0), kind = ItemKind.CLOZE, gapDays = 60f)))
    }

    // ---- transition on one event ----

    @Test
    fun transitionReadsTheGapFromTheEvent() {
        val event = { gap: Float? -> ev(Fx.at(0), gapDays = gap) }
        assertEquals(FactLevel.RECALLED, step(FactLevel.NEW, event(null)))
        assertEquals(FactLevel.RECALLED, step(FactLevel.TRIED, event(6.4f)))
        assertEquals(FactLevel.RETAINED_7, step(FactLevel.TRIED, event(6.5f)))
        assertEquals(FactLevel.RETAINED_7, step(FactLevel.RETAINED_7, event(27f)))
        assertEquals(FactLevel.ANCHORED_30, step(FactLevel.RETAINED_7, event(28f)))
        assertEquals(FactLevel.ANCHORED_30, step(FactLevel.ANCHORED_30, event(85f)))
    }

    // ---- the old card ----

    @Test
    fun anOldCardTypedRightEightDaysAfterItsLastReviewGoesStraightToRetained7() {
        val snapshot = Fx.old(0, step = 1, lastReviewedAt = Fx.at(-8), dueAt = Fx.at(-1))
        assertEquals(FactLevel.RETAINED_7, levelOf(listOf(ev(Fx.at(0))), snapshot))
    }

    @Test
    fun anOldCardReviewedTheDayBeforeStaysRecalled() {
        val snapshot = Fx.old(0, step = 1, lastReviewedAt = Fx.at(-1), dueAt = Fx.at(6))
        assertEquals(FactLevel.RECALLED, levelOf(listOf(ev(Fx.at(0))), snapshot))
    }

    @Test
    fun aReviewedOldCardStartsAtTriedWhateverItsStep() {
        assertEquals(FactLevel.TRIED, levelOf(emptyList(), Fx.old(0, step = 0, lastReviewedAt = Fx.at(-3), dueAt = Fx.at(-2))))
        assertEquals(FactLevel.TRIED, levelOf(emptyList(), Fx.old(0, step = 1, lastReviewedAt = Fx.at(-3), dueAt = Fx.at(4))))
        assertEquals(FactLevel.TRIED, levelOf(emptyList(), Fx.old(0, step = 4, lastReviewedAt = Fx.at(-3), dueAt = Fx.at(70))))
        // A card with reviews but no review date was reviewed too.
        assertEquals(FactLevel.TRIED, levelOf(emptyList(), Fx.old(0, step = 2, lastReviewedAt = null, dueAt = Fx.at(3), reviews = 3)))
    }

    @Test
    fun theWalkStartsFromTriedWhenTheFirstEventStoredAGapAndFromNewWhenItDidNot() {
        assertEquals(FactLevel.TRIED, levelOf(listOf(ev(Fx.at(0), Verdict.DECLINED, gapDays = 3f))))
        assertEquals(FactLevel.NEW, levelOf(listOf(ev(Fx.at(0), Verdict.DECLINED))))
        // The card is not read once there is an event: a step 4 card with no stored gap starts the walk from NEW.
        val card = Fx.old(0, step = 4, lastReviewedAt = Fx.at(-3), dueAt = Fx.at(70))
        assertEquals(FactLevel.NEW, FactLevels.replay(card, listOf(ev(Fx.at(0), Verdict.DECLINED)), later).level)
    }

    @Test
    fun theLevelDoesNotChangeWhenTheCardIsRewrittenAfterTheAnswers() {
        // The service writes the old card after each answer: the same events on the card of before and of after agree.
        val events = listOf(ev(Fx.at(0), gapDays = 10f), ev(Fx.at(8), gapDays = 8f))
        val before = Fx.old(0, step = 0, lastReviewedAt = Fx.at(-10), dueAt = Fx.at(-9))
        val after = Fx.old(0, step = 3, lastReviewedAt = Fx.at(8), dueAt = Fx.at(38), reviews = 3)
        assertEquals(FactLevel.RETAINED_7, FactLevels.replay(before, events, later).level)
        assertEquals(FactLevel.RETAINED_7, FactLevels.replay(after, events, later).level)
    }

    @Test
    fun aStepZeroCardRightTenDaysLaterStaysRetained7OnceTheFeedHasRewrittenTheCard() {
        val event = ev(Fx.at(0), gapDays = 10f)
        val before = Fx.old(0, step = 0, lastReviewedAt = Fx.at(-10), dueAt = Fx.at(-9))
        assertEquals(FactLevel.RETAINED_7, FactLevels.replay(before, listOf(event), later).level)
        // The card as the feed wrote it after the answer: step 1, two reviews, reviewed at the moment of the answer.
        val written = Fx.old(0, step = 1, lastReviewedAt = Fx.at(0), dueAt = Fx.at(7), reviews = 2)
        val state = FactLevels.replay(written, listOf(event), later)
        assertEquals(FactLevel.RETAINED_7, state.level)
        assertEquals(1, state.step)
        assertEquals(Fx.at(7), state.dueAt)
        assertFalse(state.legacy)
    }

    @Test
    fun anOldCardNeverReviewedStartsNew() {
        assertEquals(FactLevel.NEW, levelOf(emptyList(), Fx.old(0, step = 0, lastReviewedAt = null, dueAt = Fx.at(1))))
        assertEquals(FactLevel.NEW, levelOf(emptyList(), Fx.old(0, step = 2, lastReviewedAt = null, dueAt = Fx.at(1))))
    }

    @Test
    fun legacyIsTrueBeforeTheFirstEventAndFalseAfterIt() {
        val snapshot = Fx.old(0, step = 1, lastReviewedAt = Fx.at(-8), dueAt = Fx.at(-1))
        assertTrue(replay(snapshot, emptyList(), later).legacy)
        assertTrue(replay(snapshot, listOf(ev(Fx.at(0), Verdict.REJECTED)), later).legacy)
        assertFalse(replay(snapshot, listOf(ev(Fx.at(0))), later).legacy)
        assertFalse(replay(Fx.fresh(0), emptyList(), later).legacy)
        assertFalse(replay(Fx.fresh(0), listOf(ev(Fx.at(0), Verdict.DECLINED)), later).legacy)
    }

    // ---- anchor points ----

    @Test
    fun anchorPointsForEverySingleStep() {
        assertEquals(0, FactLevels.anchorPoints(FactLevel.NEW, FactLevel.TRIED, false))
        assertEquals(2, FactLevels.anchorPoints(FactLevel.TRIED, FactLevel.RECALLED, false))
        assertEquals(2, FactLevels.anchorPoints(FactLevel.NEW, FactLevel.RECALLED, false))
        assertEquals(10, FactLevels.anchorPoints(FactLevel.RECALLED, FactLevel.RETAINED_7, false))
        assertEquals(30, FactLevels.anchorPoints(FactLevel.RETAINED_7, FactLevel.ANCHORED_30, false))
        assertEquals(60, FactLevels.anchorPoints(FactLevel.ANCHORED_30, FactLevel.DURABLE_90, false))
    }

    @Test
    fun aJumpPaysEveryLevelItCrosses() {
        assertEquals(12, FactLevels.anchorPoints(FactLevel.TRIED, FactLevel.RETAINED_7, false))
        assertEquals(40, FactLevels.anchorPoints(FactLevel.RECALLED, FactLevel.ANCHORED_30, false))
        assertEquals(102, FactLevels.anchorPoints(FactLevel.NEW, FactLevel.DURABLE_90, false))
    }

    @Test
    fun aLevelRegainedPaysHalfRoundedHalfUp() {
        assertEquals(1, FactLevels.anchorPoints(FactLevel.TRIED, FactLevel.RECALLED, true))
        assertEquals(5, FactLevels.anchorPoints(FactLevel.RECALLED, FactLevel.RETAINED_7, true))
        assertEquals(15, FactLevels.anchorPoints(FactLevel.RETAINED_7, FactLevel.ANCHORED_30, true))
        assertEquals(30, FactLevels.anchorPoints(FactLevel.ANCHORED_30, FactLevel.DURABLE_90, true))
        assertEquals(51, FactLevels.anchorPoints(FactLevel.NEW, FactLevel.DURABLE_90, true))
    }

    @Test
    fun noAnchorPointsWhenTheLevelDoesNotRise() {
        assertEquals(0, FactLevels.anchorPoints(FactLevel.RETAINED_7, FactLevel.RETAINED_7, false))
        assertEquals(0, FactLevels.anchorPoints(FactLevel.ANCHORED_30, FactLevel.RECALLED, false))
        assertEquals(0, FactLevels.anchorPoints(FactLevel.ANCHORED_30, FactLevel.RECALLED, true))
    }

    // ---- change ----

    @Test
    fun aLevelReachedForTheFirstTimePaysInFull() {
        val first = changeOf(Fx.fresh(0), emptyList(), ev(Fx.at(0)), Fx.at(0))
        assertEquals(LevelChange(FactLevel.NEW, FactLevel.RECALLED, 2), first)
        val second = changeOf(Fx.fresh(0), listOf(ev(Fx.at(0))), ev(Fx.at(7)), Fx.at(7))
        assertEquals(LevelChange(FactLevel.RECALLED, FactLevel.RETAINED_7, 10), second)
    }

    @Test
    fun aLevelThatHadBeenReachedAndLostPaysHalf() {
        val earlier = listOf(ev(Fx.at(0)), ev(Fx.at(7)), ev(Fx.at(8), Verdict.WRONG))
        val change = changeOf(Fx.fresh(0), earlier, ev(Fx.at(15)), Fx.at(15))
        assertEquals(FactLevel.RECALLED, change.from)
        assertEquals(FactLevel.RETAINED_7, change.to)
        assertEquals(5, change.anchorPoints)
    }

    @Test
    fun aJumpPastTheHighestLevelEverReachedPaysHalfForTheOldLevelsAndFullForTheNewOnes() {
        // Highest was RECALLED, now TRIED; right seven days later: RECALLED regained (1) and RETAINED_7 new (10).
        val earlier = listOf(ev(Fx.at(0)), ev(Fx.at(1), Verdict.WRONG))
        val change = changeOf(Fx.fresh(0), earlier, ev(Fx.at(8)), Fx.at(8))
        assertEquals(LevelChange(FactLevel.TRIED, FactLevel.RETAINED_7, 11), change)
    }

    @Test
    fun anOldCardEarnsItsFirstRightAnswerInTheFeedLikeAnyFact() {
        // Reviewed means TRIED whatever the step, so the first right answer pays RECALLED, and RETAINED_7 on top after a week.
        val recalled = Fx.old(0, step = 1, lastReviewedAt = Fx.at(-8), dueAt = Fx.at(-1))
        assertEquals(
            LevelChange(FactLevel.TRIED, FactLevel.RETAINED_7, 12),
            changeOf(recalled, emptyList(), ev(Fx.at(0)), Fx.at(0)),
        )
        val tried = Fx.old(0, step = 0, lastReviewedAt = Fx.at(-8), dueAt = Fx.at(-7))
        assertEquals(
            LevelChange(FactLevel.TRIED, FactLevel.RETAINED_7, 12),
            changeOf(tried, emptyList(), ev(Fx.at(0)), Fx.at(0)),
        )
        val yesterday = Fx.old(0, step = 3, lastReviewedAt = Fx.at(-1), dueAt = Fx.at(20))
        assertEquals(
            LevelChange(FactLevel.TRIED, FactLevel.RECALLED, 2),
            changeOf(yesterday, emptyList(), ev(Fx.at(0)), Fx.at(0)),
        )
    }

    @Test
    fun changeAppliesTheSecondFormRuleAndKeepsOtherFactsOut() {
        val earlier = listOf(ev(Fx.at(0)), ev(Fx.at(7), kind = ItemKind.SAY_AGAIN), ev(Fx.at(35)), ev(Fx.at(3), n = 1))
        val change = changeOf(Fx.fresh(0), earlier, ev(Fx.at(120)), Fx.at(120))
        assertEquals(LevelChange(FactLevel.ANCHORED_30, FactLevel.DURABLE_90, 60), change)
    }

    @Test
    fun aRejectedEventChangesNoLevelAndEarnsNothing() {
        val change = changeOf(Fx.fresh(0), listOf(ev(Fx.at(0))), ev(Fx.at(9), Verdict.REJECTED), Fx.at(9))
        assertEquals(LevelChange(FactLevel.RECALLED, FactLevel.RECALLED, 0), change)
    }

    @Test
    fun levelChangeAgreesWithReplayOverSeveralSequencesAndCards() {
        val relearn = Freshness.RELEARN
        val sequences =
            listOf(
                listOf(ev(Fx.at(0)), ev(Fx.at(7)), ev(Fx.at(35)), ev(Fx.at(36), Verdict.WRONG), ev(Fx.at(44))),
                listOf(ev(Fx.at(0), Verdict.DECLINED), ev(Fx.at(1)), ev(Fx.at(9)), ev(Fx.at(10), Verdict.PARTIAL)),
                listOf(ev(Fx.at(0), Verdict.REJECTED), ev(Fx.at(1), Verdict.WRONG), ev(Fx.at(2), freshness = relearn), ev(Fx.at(10))),
                listOf(ev(Fx.at(0)), ev(Fx.at(8), Verdict.WRONG, contested = true), ev(Fx.at(9), contested = true), ev(Fx.at(20))),
                listOf(ev(Fx.at(0)), ev(Fx.at(7), kind = ItemKind.SAY_AGAIN), ev(Fx.at(35)), ev(Fx.at(36), freshness = relearn), ev(Fx.at(121))),
                listOf(ev(Fx.at(0), evidence = EvidenceClass.SELF), ev(Fx.at(9), hint = true), ev(Fx.at(30), kind = ItemKind.CLOZE), ev(Fx.at(60))),
                listOf(ev(Fx.at(0), Verdict.WRONG, gapDays = 2f), ev(Fx.at(1), gapDays = 100f), ev(Fx.at(2), Verdict.DECLINED, gapDays = 0f)),
            )
        val snapshots =
            listOf(
                Fx.fresh(0),
                Fx.old(0, step = 0, lastReviewedAt = Fx.at(-10), dueAt = Fx.at(-9)),
                Fx.old(0, step = 3, lastReviewedAt = Fx.at(-2), dueAt = Fx.at(20)),
                Fx.old(0, step = 0, lastReviewedAt = null, dueAt = Fx.at(1)),
            )
        for (snapshot in snapshots) {
            for ((index, sequence) in sequences.withIndex()) {
                val all = served(sequence, snapshot)
                for (k in all.indices) {
                    val earlier = all.subList(0, k)
                    val event = all[k]
                    val change = FactLevels.change(snapshot, earlier, event, event.at)
                    val where = "sequence $index, event $k, card ${snapshot.legacy}"
                    assertEquals(where, FactLevels.replay(snapshot, earlier + event, later).level, change.to)
                    assertEquals(where, FactLevels.replay(snapshot, earlier, later).level, change.from)
                    assertTrue(where, change.anchorPoints >= 0)
                    if (change.to <= change.from) assertEquals(where, 0, change.anchorPoints)
                }
            }
        }
    }

    @Test
    fun aRelearnedRightAnswerRaisesNothingAndPaysNoAnchorPoints() {
        val relearn = ev(Fx.at(8), freshness = Freshness.RELEARN, gapDays = 8f)
        assertEquals(FactLevel.RECALLED, step(FactLevel.RECALLED, relearn))
        assertEquals(FactLevel.RETAINED_7, step(FactLevel.RETAINED_7, relearn.copy(gapDays = 30f)))
        assertEquals(FactLevel.TRIED, step(FactLevel.NEW, relearn))
        // 8 days after a right answer, a plain one would reach RETAINED_7 (10 points); shown a moment before, it is nothing.
        val change = changeOf(Fx.fresh(0), listOf(ev(Fx.at(0))), ev(Fx.at(8), freshness = Freshness.RELEARN), Fx.at(8))
        assertEquals(LevelChange(FactLevel.RECALLED, FactLevel.RECALLED, 0), change)
        assertEquals(FactLevel.RECALLED, levelOf(listOf(ev(Fx.at(0)), ev(Fx.at(8), freshness = Freshness.RELEARN))))
    }

    @Test
    fun aSecondChanceMissedCostsNoSecondLevel() {
        // The miss has already cost its level; missing again a moment later, with the answer just shown, costs nothing more.
        for (verdict in listOf(Verdict.WRONG, Verdict.DECLINED, Verdict.PARTIAL)) {
            val again = ev(Fx.at(0, 0, 5), verdict = verdict, freshness = Freshness.RELEARN, gapDays = 0.003f)
            assertEquals(FactLevel.RETAINED_7, step(FactLevel.RETAINED_7, again))
            assertEquals(FactLevel.TRIED, step(FactLevel.TRIED, again))
        }
        // ANCHORED_30, missed: one level down. Missed again on the second chance: still RETAINED_7.
        val events =
            listOf(
                ev(Fx.at(0)), ev(Fx.at(7)), ev(Fx.at(35)),
                ev(Fx.at(70), verdict = Verdict.WRONG),
                ev(Fx.at(70, 0, 5), verdict = Verdict.WRONG, freshness = Freshness.RELEARN),
            )
        assertEquals(FactLevel.RETAINED_7, levelOf(events))
    }

    @Test
    fun aRelearnedAnswerIsNotASecondFormForDurable90() {
        val events =
            listOf(ev(Fx.at(0)), ev(Fx.at(7)), ev(Fx.at(35)), ev(Fx.at(36), kind = ItemKind.SAY_AGAIN, freshness = Freshness.RELEARN), ev(Fx.at(121)))
        assertEquals(FactLevel.ANCHORED_30, levelOf(events))
    }

    @Test
    fun aContestedWrongAnswerDoesNotDropTheLevel() {
        val contested = ev(Fx.at(0), Verdict.WRONG, contested = true)
        assertEquals(FactLevel.RETAINED_7, step(FactLevel.RETAINED_7, contested))
        assertEquals(FactLevel.DURABLE_90, step(FactLevel.DURABLE_90, contested))
        assertEquals(FactLevel.TRIED, step(FactLevel.NEW, contested))
        assertEquals(FactLevel.RECALLED, step(FactLevel.RECALLED, ev(Fx.at(0), Verdict.PARTIAL, contested = true)))
        assertEquals(FactLevel.RETAINED_7, levelOf(listOf(ev(Fx.at(0)), ev(Fx.at(7)), ev(Fx.at(8), Verdict.WRONG, contested = true))))
        // The same answer, not contested, drops it.
        assertEquals(FactLevel.RECALLED, levelOf(listOf(ev(Fx.at(0)), ev(Fx.at(7)), ev(Fx.at(8), Verdict.WRONG))))
    }

    // ---- gap ----

    @Test
    fun theGapOfANewFactIsNull() {
        assertNull(FactLevels.gapDays(Fx.fresh(0), emptyList(), Fx.at(0)))
        assertNull(FactLevels.gapDays(Fx.old(0, step = 0, lastReviewedAt = null, dueAt = Fx.at(1)), emptyList(), Fx.at(0)))
    }

    @Test
    fun theGapCountsFromTheOldCardsLastReview() {
        val snapshot = Fx.old(0, step = 1, lastReviewedAt = Fx.at(-3), dueAt = Fx.at(4))
        assertEquals(3f, FactLevels.gapDays(snapshot, emptyList(), Fx.at(0))!!, 0.0001f)
        assertEquals(3.5f, FactLevels.gapDays(snapshot, emptyList(), Fx.at(0, 12))!!, 0.0001f)
    }

    @Test
    fun theGapCountsFromTheLaterOfTheLastEventAndTheCardsLastReview() {
        // The card as written after an answer on day 5 is later than the event of day 2: the later one counts.
        val card = Fx.old(0, step = 1, lastReviewedAt = Fx.at(5), dueAt = Fx.at(12))
        assertEquals(1f, FactLevels.gapDays(card, listOf(ev(Fx.at(2))), Fx.at(6))!!, 0.0001f)
        val older = Fx.old(0, step = 1, lastReviewedAt = Fx.at(-3), dueAt = Fx.at(12))
        assertEquals(4f, FactLevels.gapDays(older, listOf(ev(Fx.at(2))), Fx.at(6))!!, 0.0001f)
    }

    @Test
    fun theGapThenCountsFromTheLastEventThatIsNotRejected() {
        val snapshot = Fx.old(0, step = 1, lastReviewedAt = Fx.at(-3), dueAt = Fx.at(4))
        val earlier = listOf(ev(Fx.at(1)), ev(Fx.at(3), Verdict.REJECTED), ev(Fx.at(4), n = 1))
        assertEquals(4f, FactLevels.gapDays(snapshot, earlier, Fx.at(5))!!, 0.0001f)
        val declined = earlier + ev(Fx.at(3, 12), Verdict.DECLINED)
        assertEquals(1.5f, FactLevels.gapDays(snapshot, declined, Fx.at(5))!!, 0.0001f)
        assertEquals(FactLevels.gapDays(snapshot, declined, Fx.at(5)), FactLevels.gapDays(snapshot, declined.reversed(), Fx.at(5)))
    }

    // ---- replay: order and filter ----

    @Test
    fun replayKeepsOnlyTheEventsOfItsFact() {
        val events = listOf(ev(Fx.at(0)), ev(Fx.at(7), n = 1), ev(Fx.at(8), Verdict.WRONG, n = 2))
        assertEquals(FactLevel.RECALLED, levelOf(events))
        assertEquals(FactLevel.RECALLED, levelOf(events, Fx.fresh(1)))
        assertEquals(FactLevel.TRIED, levelOf(events, Fx.fresh(2)))
        assertEquals(FactLevel.NEW, levelOf(events, Fx.fresh(3)))
    }

    @Test
    fun replayDoesNotDependOnTheOrderTheEventsAreHandedOverIn() {
        val events = served(anchoredHistory() + ev(Fx.at(36), Verdict.WRONG))
        val expected = FactLevels.replay(Fx.fresh(0), events, later)
        assertEquals(FactLevel.RETAINED_7, expected.level)
        assertEquals(expected, FactLevels.replay(Fx.fresh(0), events.reversed(), later))
        assertEquals(expected, FactLevels.replay(Fx.fresh(0), listOf(events[2], events[0], events[3], events[1]), later))
    }

    @Test
    fun replayFollowsTheIdsWhenEveryEventHasOne() {
        val byId = listOf(ev(Fx.at(0), id = 3, gapDays = 1f), ev(Fx.at(7), id = 1), ev(Fx.at(14), id = 2, gapDays = 7f))
        // In id order: day 7 (new, RECALLED), day 14 (gap 7, RETAINED_7), day 0 (gap 1, stays).
        assertEquals(FactLevel.RETAINED_7, levelOf(byId))
        assertEquals(FactLevel.RETAINED_7, levelOf(byId.reversed()))
    }

    // ---- replay: step, due date, retrieval ----

    @Test
    fun withoutACardTheStepComesFromTheEventsAndTheDueDateFromTheLastExposure() {
        val fresh = Fx.fresh(0)
        val oneRight = replay(fresh, listOf(ev(Fx.at(0))), later)
        assertEquals(1, oneRight.step)
        assertEquals(Fx.at(7), oneRight.dueAt)
        val twoRight = replay(fresh, listOf(ev(Fx.at(0)), ev(Fx.at(7))), later)
        assertEquals(2, twoRight.step)
        assertEquals(Fx.at(37), twoRight.dueAt)
        val wrong = replay(fresh, listOf(ev(Fx.at(0)), ev(Fx.at(7)), ev(Fx.at(8), Verdict.WRONG)), later)
        assertEquals(0, wrong.step)
        assertEquals(Fx.at(9), wrong.dueAt)
        val declined = replay(fresh, listOf(ev(Fx.at(0)), ev(Fx.at(1), Verdict.DECLINED)), later)
        assertEquals(0, declined.step)
    }

    @Test
    fun aPartialAnswerLeavesTheStepAndMovesTheDueDate() {
        val state = replay(Fx.fresh(0), listOf(ev(Fx.at(0)), ev(Fx.at(1), Verdict.PARTIAL)), later)
        assertEquals(1, state.step)
        assertEquals(Fx.at(8), state.dueAt)
    }

    @Test
    fun theStepOfAFactWithoutACardStopsAtTheTopOfTheLadder() {
        val state = replay(Fx.fresh(0), (0..7).map { ev(Fx.at(it)) }, later)
        assertEquals(5, state.step)
        assertEquals(Fx.at(7) + 365 * Thresholds.DAY_MILLIS, state.dueAt)
    }

    @Test
    fun withACardTheStepAndTheDueDateAreTheCardsOwn() {
        val snapshot = Fx.old(0, step = 2, lastReviewedAt = Fx.at(-8), dueAt = Fx.at(22))
        val state = replay(snapshot, listOf(ev(Fx.at(0)), ev(Fx.at(1), Verdict.WRONG)), later)
        assertEquals(2, state.step)
        assertEquals(Fx.at(22), state.dueAt)
        assertEquals(Fx.factId(0), state.factId)
    }

    @Test
    fun aFactWithoutExposureHasNoDueDateAndFullRetrievability() {
        val state = replay(Fx.fresh(0), emptyList(), later)
        assertNull(state.dueAt)
        assertEquals(1f, state.retrievability, 0f)
        assertFalse(state.fading)
        assertEquals(FactLevel.NEW, state.level)
        assertEquals(0, state.step)
    }

    @Test
    fun retrievabilityIsExactlyNinetyPercentWhenOneIntervalHasPassed() {
        val events = listOf(ev(Fx.at(0)))
        assertEquals(1f, replay(Fx.fresh(0), events, Fx.at(0)).retrievability, 0.00001f)
        assertEquals(0.9f, replay(Fx.fresh(0), events, Fx.at(7)).retrievability, 0.00001f)
        assertEquals(0.81f, replay(Fx.fresh(0), events, Fx.at(14)).retrievability, 0.00001f)
    }

    @Test
    fun retrievabilityCountsFromTheOldCardsLastReviewWhenThereIsNoEvent() {
        val snapshot = Fx.old(0, step = 1, lastReviewedAt = Fx.at(-7), dueAt = Fx.at(0))
        assertEquals(0.9f, replay(snapshot, emptyList(), Fx.at(0)).retrievability, 0.00001f)
    }

    @Test
    fun aFactFadesOnlyBeyondTwoIntervalsAfterItsDueDate() {
        val events = listOf(ev(Fx.at(0)))
        // Due on day 7, interval 7 days: fading after day 21.
        assertFalse(replay(Fx.fresh(0), events, Fx.at(21)).fading)
        assertTrue(replay(Fx.fresh(0), events, Fx.at(21, 0, 1)).fading)
        val card = Fx.old(0, step = 1, lastReviewedAt = Fx.at(-7), dueAt = Fx.at(0))
        assertFalse(replay(card, emptyList(), Fx.at(14)).fading)
        assertTrue(replay(card, emptyList(), Fx.at(14, 0, 1)).fading)
    }

    @Test
    fun lastRetrievalIsTheLastRightAnswerThatWasNotContested() {
        val events = listOf(ev(Fx.at(0)), ev(Fx.at(2), contested = true), ev(Fx.at(3), Verdict.WRONG), ev(Fx.at(4), Verdict.PARTIAL))
        assertEquals(Fx.at(0), replay(Fx.fresh(0), events, later).lastRetrievalAt)
    }

    @Test
    fun lastRetrievalIsTheOldCardsLastReviewOnlyWhileTheFactHasNoEventThenNull() {
        val card = Fx.old(0, step = 1, lastReviewedAt = Fx.at(-8), dueAt = Fx.at(-1))
        assertEquals(Fx.at(-8), replay(card, emptyList(), later).lastRetrievalAt)
        assertEquals(Fx.at(-8), replay(card, listOf(ev(Fx.at(0), Verdict.REJECTED)), later).lastRetrievalAt)
        assertNull(replay(card, listOf(ev(Fx.at(0), Verdict.WRONG)), later).lastRetrievalAt)
        assertNull(replay(Fx.fresh(0), listOf(ev(Fx.at(0), Verdict.WRONG)), later).lastRetrievalAt)
        assertEquals(Fx.at(0), replay(card, listOf(ev(Fx.at(0))), later).lastRetrievalAt)
        assertNull(replay(Fx.old(0, step = 0, lastReviewedAt = null, dueAt = Fx.at(1)), emptyList(), later).lastRetrievalAt)
    }

    @Test
    fun lastRetrievalAfterAWrongAnswerWrittenToTheCardIsTheLastRightNotTheCardsReview() {
        val events = listOf(ev(Fx.at(0), gapDays = 8f), ev(Fx.at(3), Verdict.WRONG, gapDays = 3f))
        // The card as the feed wrote it after the wrong answer: reviewed on day 3.
        val written = Fx.old(0, step = 0, lastReviewedAt = Fx.at(3), dueAt = Fx.at(4), reviews = 3)
        assertEquals(Fx.at(0), FactLevels.replay(written, events, later).lastRetrievalAt)
    }

    @Test
    fun aRelearnedRightAnswerIsNoRetrievalAndMovesNoStep() {
        val events = listOf(ev(Fx.at(0)), ev(Fx.at(1), freshness = Freshness.RELEARN))
        val state = replay(Fx.fresh(0), events, later)
        assertEquals(Fx.at(0), state.lastRetrievalAt)
        assertEquals(1, state.step)
        // It is an exposure all the same: the due date counts from it.
        assertEquals(Fx.at(8), state.dueAt)
    }

    @Test
    fun aCardNeverReviewedAndNeverAskedHasNoDueDateAndIsNotFading() {
        val card = Fx.old(0, step = 0, lastReviewedAt = null, dueAt = Fx.at(1))
        val state = replay(card, emptyList(), Fx.at(400))
        assertNull(state.dueAt)
        assertFalse(state.fading)
        assertEquals(1f, state.retrievability, 0f)
        assertNull(replay(card, listOf(ev(Fx.at(0), Verdict.REJECTED)), Fx.at(400)).dueAt)
        // Once the feed has asked it, the card's own schedule is read again.
        assertEquals(Fx.at(1), replay(card, listOf(ev(Fx.at(0))), later).dueAt)
        // A reviewed card with no event keeps its due date.
        assertEquals(Fx.at(-1), replay(Fx.old(0, step = 1, lastReviewedAt = Fx.at(-8), dueAt = Fx.at(-1)), emptyList(), later).dueAt)
    }

    @Test
    fun theCorrectingRowOfAContestChangesNothing() {
        val answers = listOf(ev(Fx.at(0)), ev(Fx.at(7), Verdict.WRONG, contested = true))
        val correction = Fx.event(0, Fx.at(8), Verdict.REJECTED, contested = true, gapDays = 1f, itemKey = "contest:2")
        for (snapshot in listOf(Fx.fresh(0), Fx.old(0, step = 1, lastReviewedAt = Fx.at(-8), dueAt = Fx.at(-1)))) {
            val without = replay(snapshot, answers, later)
            assertEquals(without, replay(snapshot, answers + correction, later))
            assertEquals(without.level, replay(snapshot, answers + correction, Fx.at(9)).level)
            val change = changeOf(snapshot, answers, correction, Fx.at(8))
            assertEquals(LevelChange(without.level, without.level, 0), change)
            assertEquals(0, FactLevels.anchorPoints(change.from, change.to, regained = false))
        }
        // Alone, it does not even make the fact legacy-free.
        val card = Fx.old(0, step = 1, lastReviewedAt = Fx.at(-8), dueAt = Fx.at(-1))
        assertTrue(replay(card, listOf(correction), later).legacy)
        assertEquals(FactLevel.NEW, replay(Fx.fresh(0), listOf(correction), later).level)
    }
    @Test
    fun aMissedBlankCostsNoLevel() {
        // A blank gives a cue: right, it proves nothing beyond RECALLED; missed or declined, it lowers nothing.
        for (verdict in listOf(Verdict.WRONG, Verdict.DECLINED)) {
            assertEquals(FactLevel.RETAINED_7, step(FactLevel.RETAINED_7, ev(Fx.at(0), verdict = verdict, kind = ItemKind.CLOZE)))
            assertEquals(FactLevel.RECALLED, step(FactLevel.RECALLED, ev(Fx.at(0), verdict = verdict, kind = ItemKind.CLOZE)))
        }
        // "Je ne sais pas" on a blank is no attempt: a new fact stays new. A wrong word is one: the fact was tried.
        assertEquals(FactLevel.NEW, step(FactLevel.NEW, ev(Fx.at(0), verdict = Verdict.DECLINED, kind = ItemKind.CLOZE)))
        assertEquals(FactLevel.TRIED, step(FactLevel.NEW, ev(Fx.at(0), verdict = Verdict.WRONG, kind = ItemKind.CLOZE)))
        // The same miss on a card costs one level.
        assertEquals(FactLevel.RECALLED, step(FactLevel.RETAINED_7, ev(Fx.at(0), verdict = Verdict.WRONG)))
    }

    @Test
    fun anAnswerGivenAheadOfTimeMovesNeitherTheStepNorTheDueDateOfAFactWithoutACard() {
        // Right on day 0: step 1, due on day 7. Right again ahead of time on day 3: still step 1, still due on day 7.
        val first = ev(Fx.at(0))
        val early = ev(Fx.at(3), freshness = Freshness.EARLY, gapDays = 3f)
        val before = FactLevels.replay(Fx.fresh(0), listOf(first), Fx.at(3))
        val after = FactLevels.replay(Fx.fresh(0), listOf(first, early), Fx.at(3))
        assertEquals(1, before.step)
        assertEquals(before.step, after.step)
        assertEquals(before.dueAt, after.dueAt)
        assertEquals(Fx.at(7), after.dueAt)
    }
    @Test
    fun aMissAheadOfTimeStillPutsAFactWithoutACardBackAtTheFirstStep() {
        // Right on day 0 (step 1, due on day 7), missed ahead of time on day 3: forgotten, so step 0 and due the day after.
        val first = ev(Fx.at(0))
        val missed = ev(Fx.at(3), verdict = Verdict.WRONG, freshness = Freshness.EARLY, gapDays = 3f)
        val state = FactLevels.replay(Fx.fresh(0), listOf(first, missed), Fx.at(3))
        assertEquals(0, state.step)
        assertEquals(Fx.at(4), state.dueAt)
    }
}
