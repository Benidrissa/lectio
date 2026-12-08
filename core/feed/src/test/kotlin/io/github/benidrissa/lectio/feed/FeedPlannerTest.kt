package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FactLevel
import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.FactState
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.LegacyCard
import io.github.benidrissa.lectio.model.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The planner of the feed: who is asked, in which order, and when the run is short. States are always given by hand. */
class FeedPlannerTest {
    private val now = Fx.at(10)
    private val hour = Thresholds.HOUR_MILLIS
    private val day = Thresholds.DAY_MILLIS

    private fun documentOf(n: Int): String = if (n % 6 >= 4) "doc-b" else "doc-a"

    /** A fact already seen, with an old card. */
    private fun seen(n: Int, document: String = documentOf(n), step: Int = 0, dueAt: Long = now - hour): FactSnapshot =
        FactSnapshot(Fx.fact(n, document = document), LegacyCard(step, step + 1, now - 20 * day, dueAt))

    private fun state(
        n: Int,
        level: FactLevel = FactLevel.TRIED,
        r: Float = 0.5f,
        step: Int = 0,
        dueAt: Long? = now - hour,
    ): FactState = FactState(Fx.factId(n), level, step, null, dueAt, r, false)

    private fun planOf(
        snapshots: List<FactSnapshot>,
        states: List<FactState>,
        events: List<FeedEvent> = emptyList(),
        size: Int = 5,
        prefs: EngagementPrefs = EngagementPrefs(),
    ): FeedPlan = FeedPlanner.plan(snapshots, states.associateBy { it.factId }, events, prefs, now, 7L, size, Fx.UTC)

    private fun ids(plan: FeedPlan): List<String> = plan.items.map { it.fact.id.value }

    /** [count] due facts 0..count-1 whose retrievability rises with the number. */
    private fun dueFacts(count: Int, document: (Int) -> String = { documentOf(it) }): Pair<List<FactSnapshot>, List<FactState>> =
        (0 until count).map { seen(it, document(it)) } to (0 until count).map { state(it, r = 0.1f + 0.1f * it) }

    @Test
    fun withNothingToAskThePlanIsEmptyAndExhausted() {
        val plan = planOf(emptyList(), emptyList())
        assertTrue(plan.items.isEmpty())
        assertTrue(plan.exhausted)
        assertFalse(plan.reprise)
        assertEquals(0, plan.payableCount)
    }

    @Test
    fun dueFactsComeByLowestRetrievability() {
        val snapshots = (0..3).map { seen(it) }
        val states = listOf(state(0, r = 0.8f), state(1, r = 0.5f), state(2, r = 0.7f), state(3, r = 0.6f))
        assertEquals(listOf("fact-1", "fact-3", "fact-2", "fact-0"), ids(planOf(snapshots, states)))
    }

    @Test
    fun equalRetrievabilityIsSettledByTheFactId() {
        val plan = planOf(listOf(seen(2), seen(1)), listOf(state(2, r = 0.4f), state(1, r = 0.4f)))
        assertEquals(listOf("fact-1", "fact-2"), ids(plan))
    }

    @Test
    fun overdueDueNewAndEarlyAreLabelled() {
        val snapshots =
            listOf(
                seen(0, dueAt = now - 3 * day),
                seen(1, dueAt = now - hour),
                Fx.fresh(2),
                seen(3, dueAt = now + 2 * day),
            )
        val states =
            listOf(
                state(0, dueAt = now - 3 * day),
                state(1, dueAt = now - hour),
                state(2, dueAt = null, level = FactLevel.NEW, r = 1f),
                state(3, dueAt = now + 2 * day),
            )
        val labels = planOf(snapshots, states).items.associate { it.fact.id.value to it.freshness }
        assertEquals(Freshness.OVERDUE, labels["fact-0"])
        assertEquals(Freshness.DUE, labels["fact-1"])
        assertEquals(Freshness.NEW, labels["fact-2"])
        assertEquals(Freshness.EARLY, labels["fact-3"])
    }

    @Test
    fun overdueMeansMoreThanOneIntervalLate() {
        // Step 0 is one day, step 1 is seven days; exactly one interval late is still only due.
        val snapshots = listOf(seen(0, step = 0), seen(1, step = 0), seen(2, step = 1), seen(3, step = 1))
        val states =
            listOf(
                state(0, step = 0, dueAt = now - day),
                state(1, step = 0, dueAt = now - day - 1),
                state(2, step = 1, dueAt = now - 7 * day),
                state(3, step = 1, dueAt = now - 7 * day - 1),
            )
        val labels = planOf(snapshots, states).items.associate { it.fact.id.value to it.freshness }
        assertEquals(Freshness.DUE, labels["fact-0"])
        assertEquals(Freshness.OVERDUE, labels["fact-1"])
        assertEquals(Freshness.DUE, labels["fact-2"])
        assertEquals(Freshness.OVERDUE, labels["fact-3"])
    }

    @Test
    fun newFactsMissedInARecallComeBeforeOtherNewFactsThenTheMostRecentlyCreated() {
        val snapshots =
            listOf(
                FactSnapshot(Fx.fact(0, createdAt = Fx.at(-5))),
                FactSnapshot(Fx.fact(1, createdAt = Fx.at(-1))),
                FactSnapshot(Fx.fact(2, createdAt = Fx.at(-20), missedInRecall = true)),
                FactSnapshot(Fx.fact(3, createdAt = Fx.at(-10))),
            )
        val states = (0..3).map { state(it, level = FactLevel.NEW, dueAt = null, r = 1f) }
        val plan = planOf(snapshots, states)
        assertEquals(listOf("fact-2", "fact-1", "fact-0", "fact-3"), ids(plan))
        assertTrue(plan.items.all { it.freshness == Freshness.NEW })
    }

    @Test
    fun slotOneIsTheDueFactMostLikelyToBeRightAmongThoseAtRecalledOrAbove() {
        val snapshots = (0..3).map { seen(it) }
        val states =
            listOf(
                state(0, level = FactLevel.RECALLED, r = 0.9f),
                state(1, level = FactLevel.TRIED, r = 0.95f),
                state(2, level = FactLevel.RETAINED_7, r = 0.6f),
                state(3, level = FactLevel.TRIED, r = 0.2f),
            )
        val first = planOf(snapshots, states).items.first()
        assertEquals("fact-0", first.fact.id.value)
        assertEquals(0.9f, first.retrievability, 0.0001f)
    }

    @Test
    fun withoutAFactAtRecalledOrAboveSlotOneIsTheMostUrgent() {
        val snapshots = (0..2).map { seen(it) }
        val states = listOf(state(0, r = 0.9f), state(1, r = 0.3f), state(2, r = 0.6f))
        assertEquals("fact-1", planOf(snapshots, states).items.first().fact.id.value)
    }

    @Test
    fun slotThreeIsANewFactWhenThereIsOne() {
        val snapshots =
            listOf(
                seen(0, "doc-a"), seen(1, "doc-b"), seen(2, "doc-a"), FactSnapshot(Fx.fact(3, document = "doc-a")), seen(4, "doc-b"),
            )
        val states =
            listOf(
                state(0, r = 0.2f), state(1, r = 0.3f), state(2, r = 0.4f),
                state(3, level = FactLevel.NEW, dueAt = null, r = 1f), state(4, r = 0.5f),
            )
        val items = planOf(snapshots, states).items
        assertEquals(5, items.size)
        assertEquals("fact-3", items[2].fact.id.value)
        assertEquals(Freshness.NEW, items[2].freshness)
    }

    @Test
    fun twoItemsOfOneDocumentDoNotFollowOneAnotherWhenAnotherOrderExists() {
        // Four facts of doc-a and two of doc-b; the five most urgent are three of doc-a and two of doc-b.
        val snapshots = (0..5).map { seen(it) }
        val states =
            listOf(
                state(0, r = 0.1f), state(1, r = 0.2f), state(2, r = 0.3f),
                state(4, r = 0.4f), state(5, r = 0.5f), state(3, r = 0.9f),
            )
        val plan = planOf(snapshots, states)
        assertEquals(setOf("fact-0", "fact-1", "fact-2", "fact-4", "fact-5"), ids(plan).toSet())
        assertEquals("fact-0", ids(plan).first())
        val documents = plan.items.map { it.fact.documentId }
        for (i in 1 until documents.size) assertTrue("neighbours $i: $documents", documents[i] != documents[i - 1])
    }

    @Test
    fun whenEveryFactIsOfOneDocumentThePlanStillHasItsFiveItems() {
        val (snapshots, states) = dueFacts(6) { "doc-a" }
        val plan = planOf(snapshots, states)
        assertEquals(5, plan.items.size)
        assertEquals(listOf("fact-0", "fact-1", "fact-2", "fact-3", "fact-4"), ids(plan))
        assertFalse(plan.exhausted)
    }

    @Test
    fun aFactAskedTodayIsNotAskedAgain() {
        val (snapshots, states) = dueFacts(3)
        val events = listOf(Fx.event(0, now - 2 * hour, Verdict.RIGHT))
        assertEquals(listOf("fact-1", "fact-2"), ids(planOf(snapshots, states, events)))
    }

    @Test
    fun aRejectedAttemptTodayDoesNotMakeAFactAskedToday() {
        val (snapshots, states) = dueFacts(2)
        val events = listOf(Fx.event(0, now - 2 * hour, Verdict.REJECTED))
        assertEquals(listOf("fact-0", "fact-1"), ids(planOf(snapshots, states, events)))
    }

    @Test
    fun aFactAskedYesterdayIsAskedAgainToday() {
        val (snapshots, states) = dueFacts(2)
        val events = listOf(Fx.event(0, now - 20 * hour, Verdict.RIGHT))
        assertEquals(listOf("fact-0", "fact-1"), ids(planOf(snapshots, states, events)))
    }

    @Test
    fun aFactMissedTodayComesBackOnceAsRelearnOnlyWhenTheRunWouldBeShort() {
        val (snapshots, states) = dueFacts(3)
        val events = listOf(Fx.event(0, now - 2 * hour, Verdict.WRONG))
        val short = planOf(snapshots, states, events)
        assertEquals(listOf("fact-1", "fact-2", "fact-0"), ids(short))
        assertEquals(Freshness.RELEARN, short.items.last().freshness)
        assertTrue(short.exhausted)

        val (more, moreStates) = dueFacts(7)
        val enough = planOf(more, moreStates, events)
        assertEquals(setOf("fact-1", "fact-2", "fact-3", "fact-4", "fact-5"), ids(enough).toSet())
        assertEquals(5, enough.items.size)
        assertFalse(enough.exhausted)
    }

    @Test
    fun aDeclinedFactAlsoComesBackAsRelearn() {
        val (snapshots, states) = dueFacts(2)
        val events = listOf(Fx.event(0, now - 2 * hour, Verdict.DECLINED))
        val plan = planOf(snapshots, states, events)
        assertEquals(Freshness.RELEARN, plan.items.single { it.fact.id.value == "fact-0" }.freshness)
    }

    @Test
    fun aFactMissedTodayDoesNotComeBackASecondTime() {
        val (snapshots, states) = dueFacts(3)
        val events =
            listOf(
                Fx.event(0, now - 3 * hour, Verdict.WRONG),
                Fx.event(0, now - hour, Verdict.WRONG, freshness = Freshness.RELEARN),
            )
        assertEquals(listOf("fact-1", "fact-2"), ids(planOf(snapshots, states, events)))
    }

    @Test
    fun aFactRightThreeTimesInARowIsLeftOutUntilItIsDue() {
        val snapshots = listOf(seen(0), seen(1))
        val three = (3 downTo 1).map { Fx.event(0, now - (it + 2) * day, Verdict.RIGHT) }
        val resting = planOf(snapshots, listOf(state(0, dueAt = now + 3 * day), state(1)), three)
        assertEquals(listOf("fact-1"), ids(resting))
        val due = planOf(snapshots, listOf(state(0, dueAt = now - hour, r = 0.2f), state(1)), three)
        assertEquals(listOf("fact-0", "fact-1"), ids(due))
    }

    @Test
    fun aFactRightTwiceThenWrongIsNotAtRest() {
        val snapshots = listOf(seen(0), seen(1))
        val events =
            listOf(
                Fx.event(0, now - 6 * day, Verdict.RIGHT),
                Fx.event(0, now - 5 * day, Verdict.RIGHT),
                Fx.event(0, now - 4 * day, Verdict.WRONG),
            )
        val plan = planOf(snapshots, listOf(state(0, dueAt = now + day, r = 0.4f), state(1)), events)
        assertEquals(setOf("fact-0", "fact-1"), ids(plan).toSet())
    }

    @Test
    fun atMostThreeEarlyItemsAreOfferedInADayAndTodaysEarlyEventsCount() {
        val snapshots = (0..4).map { seen(it, dueAt = now + day) }
        val states = (0..4).map { state(it, dueAt = now + day, r = 0.9f - 0.1f * it) }
        val fresh = planOf(snapshots, states)
        assertEquals(setOf("fact-4", "fact-3", "fact-2"), ids(fresh).toSet())
        assertTrue(fresh.items.all { it.freshness == Freshness.EARLY })

        val oneDone = listOf(Fx.event(20, now - 2 * hour, freshness = Freshness.EARLY))
        assertEquals(setOf("fact-4", "fact-3"), ids(planOf(snapshots, states, oneDone)).toSet())

        val threeDone = (20..22).map { Fx.event(it, now - 2 * hour, freshness = Freshness.EARLY) }
        assertTrue(planOf(snapshots, states, threeDone).items.isEmpty())
        val fiveDone = (20..24).map { Fx.event(it, now - 2 * hour, freshness = Freshness.EARLY) }
        assertTrue(planOf(snapshots, states, fiveDone).items.isEmpty())
    }

    @Test
    fun earlyItemsComeAfterTheDueOnes() {
        val snapshots = listOf(seen(0, dueAt = now + day), seen(1))
        val states = listOf(state(0, dueAt = now + day, r = 0.1f), state(1, r = 0.9f))
        assertEquals(listOf("fact-1", "fact-0"), ids(planOf(snapshots, states)))
    }

    @Test
    fun aFactWithoutQuestionOrAnswerIsLeftOut() {
        val snapshots =
            listOf(
                FactSnapshot(Fx.fact(0, question = null)),
                FactSnapshot(Fx.fact(1, answer = null)),
                FactSnapshot(Fx.fact(2, question = "  ")),
                FactSnapshot(Fx.fact(3)),
            )
        val states = (0..3).map { state(it, level = FactLevel.NEW, dueAt = null, r = 1f) }
        assertEquals(listOf("fact-3"), ids(planOf(snapshots, states)))
    }

    @Test
    fun theSameArgumentsGiveTheSamePlanWhateverTheOrderOfTheSnapshots() {
        val snapshots =
            listOf(seen(0), seen(1, dueAt = now - 4 * day), seen(2, dueAt = now + day), Fx.fresh(3), Fx.fresh(4), Fx.fresh(5), seen(6))
        val states =
            listOf(
                state(0, r = 0.3f), state(1, r = 0.2f, dueAt = now - 4 * day), state(2, r = 0.8f, dueAt = now + day),
                state(3, level = FactLevel.NEW, dueAt = null, r = 1f), state(4, level = FactLevel.NEW, dueAt = null, r = 1f),
                state(5, level = FactLevel.NEW, dueAt = null, r = 1f), state(6, level = FactLevel.RECALLED, r = 0.7f),
            )
        val first = planOf(snapshots, states)
        assertEquals(first, planOf(snapshots, states))
        assertEquals(first, planOf(snapshots.reversed(), states.reversed()))
        assertEquals(first, planOf(snapshots.shuffled(java.util.Random(3)), states))
        assertEquals(5, first.items.size)
    }

    @Test
    fun afterSevenDaysAwayTheRunHasThreeItemsAndIsARepriseOtherwiseNot() {
        val (snapshots, states) = dueFacts(6)
        val away = listOf(Fx.event(50, now - 8 * day, Verdict.RIGHT))
        val back = planOf(snapshots, states, away)
        assertTrue(back.reprise)
        assertEquals(3, back.items.size)
        assertEquals(listOf("fact-0", "fact-1", "fact-2"), ids(back))
        assertFalse(back.exhausted)

        val exactly = planOf(snapshots, states, listOf(Fx.event(50, now - 7 * day, Verdict.RIGHT)))
        assertTrue(exactly.reprise)

        val recent = planOf(snapshots, states, listOf(Fx.event(50, now - 6 * day, Verdict.RIGHT)))
        assertFalse(recent.reprise)
        assertEquals(5, recent.items.size)
    }

    @Test
    fun withoutAnyEventThereIsNoReprise() {
        val (snapshots, states) = dueFacts(6)
        val plan = planOf(snapshots, states)
        assertFalse(plan.reprise)
        assertEquals(5, plan.items.size)
    }

    @Test
    fun eventsBeforeTheResetDoNotMakeARepriseNorHideAFact() {
        val (snapshots, states) = dueFacts(6)
        val events = listOf(Fx.event(0, now - 8 * day, Verdict.RIGHT))
        val plan = planOf(snapshots, states, events, prefs = EngagementPrefs(resetAt = now - 5 * day))
        assertFalse(plan.reprise)
        assertEquals(5, plan.items.size)
    }

    @Test
    fun aShortRepriseAsksNoMoreThanTheSizeAsked() {
        val (snapshots, states) = dueFacts(6)
        val away = listOf(Fx.event(50, now - 9 * day, Verdict.RIGHT))
        assertEquals(2, planOf(snapshots, states, away, size = 2).items.size)
    }

    @Test
    fun theRunIsExhaustedWhenThereAreFewerCandidatesThanItAsked() {
        for ((count, exhausted) in listOf(0 to true, 4 to true, 5 to false, 6 to false)) {
            val (snapshots, states) = dueFacts(count)
            val plan = planOf(snapshots, states)
            assertEquals("candidates $count", exhausted, plan.exhausted)
            assertEquals(minOf(count, 5), plan.items.size)
        }
    }

    @Test
    fun payableCountGoesDownAsTodaysValidAttemptsApproachFifty() {
        val (snapshots, states) = dueFacts(6)
        fun today(valid: Int, verdict: Verdict = Verdict.RIGHT) = (100 until 100 + valid).map { Fx.event(it, now - 3 * hour, verdict) }
        assertEquals(5, planOf(snapshots, states, today(0)).payableCount)
        assertEquals(5, planOf(snapshots, states, today(45)).payableCount)
        assertEquals(4, planOf(snapshots, states, today(46)).payableCount)
        assertEquals(2, planOf(snapshots, states, today(48)).payableCount)
        assertEquals(0, planOf(snapshots, states, today(50)).payableCount)
        assertEquals(0, planOf(snapshots, states, today(60)).payableCount)
    }

    @Test
    fun rejectedAndDeclinedAttemptsAreNotCountedInThePayableCount() {
        val (snapshots, states) = dueFacts(6)
        val junk = (100 until 130).map { Fx.event(it, now - 3 * hour, if (it % 2 == 0) Verdict.REJECTED else Verdict.DECLINED) }
        assertEquals(5, planOf(snapshots, states, junk).payableCount)
    }

    @Test
    fun yesterdaysAttemptsDoNotCountInThePayableCount() {
        val (snapshots, states) = dueFacts(6)
        val yesterday = (100 until 150).map { Fx.event(it, now - 20 * hour, Verdict.RIGHT) }
        assertEquals(5, planOf(snapshots, states, yesterday).payableCount)
    }

    @Test
    fun theItemsRetrievabilityIsTheStates() {
        val items = planOf(listOf(seen(0)), listOf(state(0, r = 0.37f))).items
        assertEquals(0.37f, items.single().retrievability, 0.00001f)
        assertEquals("fact-0:CARD:0", items.single().key)
    }

    @Test
    fun theSizeAskedIsRespected() {
        val (snapshots, states) = dueFacts(6)
        assertEquals(2, planOf(snapshots, states, size = 2).items.size)
        assertEquals(1, planOf(snapshots, states, size = 1).items.size)
        assertEquals(6, planOf(snapshots, states, size = 8).items.size)
        assertTrue(planOf(snapshots, states, size = 0).items.isEmpty())
    }

    @Test
    fun theDayIsTheLocalDayWithItsRolloverAtFourInTheMorning() {
        val (snapshots, states) = dueFacts(2)
        // 02:00 on the day of `now` still belongs to the evening before: it is yesterday, so fact 0 is askable again.
        val night = Fx.event(0, Fx.at(10, -10), Verdict.RIGHT)
        assertEquals(listOf("fact-0", "fact-1"), ids(planOf(snapshots, states, listOf(night))))
        // 05:00 belongs to today.
        val morning = Fx.event(0, Fx.at(10, -7), Verdict.RIGHT)
        assertEquals(listOf("fact-1"), ids(planOf(snapshots, states, listOf(morning))))
    }

    @Test
    fun hundredsOfFactsSeenAndNotYetDueDoNotPushTheNewOnesOut() {
        // 320 facts seen: 10 due, 310 asked ahead of time. 20 new facts. The cut keeps the due, then the new, then the early.
        val due = (0 until 10).map { seen(it) }
        val early = (10 until 320).map { seen(it, dueAt = now + 5 * day) }
        val fresh = (320 until 340).map { Fx.fresh(it) }
        val states =
            (0 until 10).map { state(it) } +
                (10 until 320).map { state(it, dueAt = now + 5 * day) } +
                (320 until 340).map { state(it, level = FactLevel.NEW, r = 1f, dueAt = null) }
        val plan = planOf(due + early + fresh, states)
        assertEquals(5, plan.items.size)
        assertTrue(plan.items.any { it.freshness == Freshness.NEW })
        assertFalse(plan.exhausted)
    }

    @Test
    fun withOnlyFactsAheadOfTimeAndNewOnesTheNewOnesAreServed() {
        val early = (0 until 400).map { seen(it, dueAt = now + 5 * day) }
        val fresh = (400 until 450).map { Fx.fresh(it) }
        val states =
            (0 until 400).map { state(it, dueAt = now + 5 * day) } +
                (400 until 450).map { state(it, level = FactLevel.NEW, r = 1f, dueAt = null) }
        val plan = planOf(early + fresh, states)
        assertEquals(5, plan.items.size)
        assertTrue(plan.items.count { it.freshness == Freshness.NEW } >= 2)
    }

    @Test
    fun threeHundredFactsWithoutQuestionOrAnswerDoNotPushTheFiveCardsOutOfTheRun() {
        // The 300 facts that cannot be asked are the most recently created, so they would fill the cut to FACTS_MAX first.
        val cards = (0..4).map { Fx.fresh(it) }
        val blank =
            (100 until 100 + 300).map { n ->
                FactSnapshot(Fx.fact(n, question = if (n % 2 == 0) null else "Une question ?", answer = if (n % 2 == 0) "Une réponse" else null, createdAt = Fx.at(-1)))
            }
        val snapshots = cards + blank
        val states = snapshots.map { state(it.fact.id.value.removePrefix("fact-").toInt(), level = FactLevel.NEW, dueAt = null, r = 1f) }
        val plan = planOf(snapshots, states)
        assertEquals(setOf("fact-0", "fact-1", "fact-2", "fact-3", "fact-4"), ids(plan).toSet())
        assertEquals(5, plan.items.size)
        assertFalse(plan.exhausted)
    }

    @Test
    fun aFactMissingFromStatesWhoseOnlyEventIsAtOrBeforeTheResetIsNewWithFullRetrievability() {
        val reset = now - 5 * day
        val events = listOf(Fx.event(0, reset, Verdict.RIGHT), Fx.event(0, reset - day, Verdict.RIGHT))
        val plan = planOf(listOf(Fx.fresh(0)), emptyList(), events, prefs = EngagementPrefs(resetAt = reset))
        val item = plan.items.single()
        assertEquals(Freshness.NEW, item.freshness)
        assertEquals(1f, item.retrievability, 0.00001f)
        assertFalse(plan.reprise)
    }

    @Test
    fun aFactRightOnItsLastThreeExposuresApartFromARelearnIsResting() {
        val snapshots = listOf(seen(0), seen(1))
        val events =
            listOf(
                Fx.event(0, now - 8 * day, Verdict.RIGHT),
                Fx.event(0, now - 7 * day, Verdict.RIGHT),
                Fx.event(0, now - 6 * day, Verdict.RIGHT),
                // A second chance of the same day, missed: it is skipped when looking at the last three.
                Fx.event(0, now - 5 * day, Verdict.WRONG, freshness = Freshness.RELEARN),
            )
        val resting = planOf(snapshots, listOf(state(0, dueAt = now + 3 * day), state(1)), events)
        assertEquals(listOf("fact-1"), ids(resting))
        val due = planOf(snapshots, listOf(state(0, dueAt = now - hour, r = 0.2f), state(1)), events)
        assertEquals(listOf("fact-0", "fact-1"), ids(due))
    }

    @Test
    fun theRunHasTheDefaultSizeWhenNoSizeIsGiven() {
        val (snapshots, states) = dueFacts(8)
        val plan = FeedPlanner.plan(snapshots, states.associateBy { it.factId }, emptyList(), EngagementPrefs(), now, 7L, zone = Fx.UTC)
        assertEquals(Thresholds.RUN_SIZE, plan.items.size)
    }
}
