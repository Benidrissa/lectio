package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The quests of the day: which ones a day gets, and what makes each one move. Invented facts only. */
class QuestsTest {
    /** A day with an even number, and the next one. */
    private val even: Long = 20_000L
    private val odd: Long = 20_001L

    /** Today in the fixtures: ten days after the start, at noon. */
    private val now = Fx.at(10)
    private val today = Fx.dayOf(now)

    private fun kinds(day: Long, supply: QuestSupply) = Quests.choose(day, supply).map { it.kind }

    private fun done(kind: QuestKind, target: Int, vararg events: FeedEvent): Int =
        Quests.progress(listOf(QuestPlan(kind, target)), events.toList(), today).single().done

    // ---- Which quests ---------------------------------------------------------------------------------------------------

    @Test
    fun aDayWithLessThanThreeOpenFactsHasNoQuest() {
        assertEquals(emptyList<QuestPlan>(), Quests.choose(even, QuestSupply(open = 2, worked = 9, revenge = 2, longMemory = 2, documents = 2, dictates = true)))
        assertEquals(3, Quests.choose(even, QuestSupply(open = 3)).size)
    }

    @Test
    fun withoutAChallengeOfTheDayTheTwoQuestsOfEffortFrameLucid() {
        assertEquals(listOf(QuestKind.EFFORT, QuestKind.LUCID, QuestKind.RIGHT), kinds(even, QuestSupply(open = 8)))
        assertEquals(listOf(QuestKind.RIGHT, QuestKind.LUCID, QuestKind.EFFORT), kinds(odd, QuestSupply(open = 8)))
    }

    @Test
    fun aMissToRepairOrAnOldIdeaIsTheChallengeOfTheDay() {
        assertEquals(listOf(QuestKind.EFFORT, QuestKind.REVENGE, QuestKind.LUCID), kinds(even, QuestSupply(open = 8, revenge = 1)))
        assertEquals(listOf(QuestKind.RIGHT, QuestKind.LONG_MEMORY, QuestKind.LUCID), kinds(odd, QuestSupply(open = 8, longMemory = 2)))
    }

    @Test
    fun revengeAndLongMemoryTakeTurnsWhenTheDayCanServeBoth() {
        val both = QuestSupply(open = 8, revenge = 1, longMemory = 1, documents = 2, dictates = true)
        assertEquals(QuestKind.REVENGE, kinds(even, both)[1])
        assertEquals(QuestKind.LONG_MEMORY, kinds(odd, both)[1])
    }

    @Test
    fun twoDocumentsOrTheVoiceOnlyWhenThereIsNoStrongerChallenge() {
        assertEquals(QuestKind.TWO_BOOKS, kinds(even, QuestSupply(open = 8, documents = 2))[1])
        assertEquals(QuestKind.ALOUD, kinds(even, QuestSupply(open = 8, dictates = true))[1])
        // Both: they take turns.
        assertEquals(QuestKind.TWO_BOOKS, kinds(even, QuestSupply(open = 8, documents = 2, dictates = true))[1])
        assertEquals(QuestKind.ALOUD, kinds(odd, QuestSupply(open = 8, documents = 2, dictates = true))[1])
        assertEquals(QuestKind.REVENGE, kinds(even, QuestSupply(open = 8, revenge = 1, documents = 2, dictates = true))[1])
    }

    @Test
    fun everyDayHasThreeDifferentQuestsAndOneOfThemIsLucid() {
        val supplies =
            listOf(
                QuestSupply(open = 3),
                QuestSupply(open = 5, revenge = 1),
                QuestSupply(open = 40, revenge = 3, longMemory = 5, documents = 4, dictates = true),
                QuestSupply(open = 9, documents = 2),
            )
        for (day in 19_990L..20_020L) {
            for (supply in supplies) {
                val chosen = kinds(day, supply)
                assertEquals(QuestThresholds.PER_DAY, chosen.size)
                assertEquals(chosen, chosen.distinct())
                assertTrue(QuestKind.LUCID in chosen)
                assertTrue(chosen.first() == QuestKind.EFFORT || chosen.first() == QuestKind.RIGHT)
            }
        }
    }

    @Test
    fun theTargetOfEffortNeverAsksMoreThanTheDayHas() {
        fun effort(supply: QuestSupply) = Quests.choose(even, supply).first { it.kind == QuestKind.EFFORT }.target
        assertEquals(3, effort(QuestSupply(open = 3)))
        assertEquals(4, effort(QuestSupply(open = 3, worked = 1)))
        assertEquals(5, effort(QuestSupply(open = 30)))
    }

    @Test
    fun theTargetsAreThoseOfTheTable() {
        val plans = Quests.choose(even, QuestSupply(open = 8, revenge = 1)) + Quests.choose(odd, QuestSupply(open = 8, longMemory = 1)) +
            Quests.choose(even, QuestSupply(open = 8, documents = 2)) + Quests.choose(odd, QuestSupply(open = 8, dictates = true))
        val targets = plans.associate { it.kind to it.target }
        assertEquals(
            mapOf(
                QuestKind.EFFORT to 5, QuestKind.RIGHT to 3, QuestKind.LUCID to 3, QuestKind.REVENGE to 1,
                QuestKind.LONG_MEMORY to 1, QuestKind.TWO_BOOKS to 2, QuestKind.ALOUD to 2,
            ),
            targets,
        )
    }

    // ---- What moves a quest ---------------------------------------------------------------------------------------------

    @Test
    fun effortCountsEveryAnswerFromMemoryWithoutAHintRightOrWrong() {
        val events =
            arrayOf(
                Fx.event(0, now),
                Fx.event(1, now + 1, verdict = Verdict.WRONG, coverage = 0.25f),
                Fx.event(2, now + 2, verdict = Verdict.PARTIAL),
                // None of these is an answer searched without help.
                Fx.event(3, now + 3, hintUsed = true),
                Fx.event(4, now + 4, verdict = Verdict.DECLINED, confidence = null),
                Fx.event(5, now + 5, verdict = Verdict.REJECTED),
                Fx.event(6, now + 6, verdict = Verdict.WRONG, coverage = 0.05f),
                Fx.event(7, now + 7, freshness = Freshness.RELEARN),
                Fx.event(8, Fx.at(9)),
            )
        assertEquals(3, done(QuestKind.EFFORT, 5, *events))
    }

    @Test
    fun aFactAnsweredTwiceInTheDayCountsOnce() {
        assertEquals(1, done(QuestKind.EFFORT, 5, Fx.event(0, now, kind = ItemKind.CLOZE), Fx.event(0, now + 1)))
        assertEquals(1, done(QuestKind.RIGHT, 3, Fx.event(0, now, kind = ItemKind.CLOZE), Fx.event(0, now + 1)))
    }

    @Test
    fun rightCountsRightAnswersWithoutAHintAndAContestedOne() {
        val events =
            arrayOf(
                Fx.event(0, now),
                Fx.event(1, now + 1, verdict = Verdict.WRONG, contested = true),
                Fx.event(2, now + 2, verdict = Verdict.PARTIAL),
                Fx.event(3, now + 3, hintUsed = true),
                Fx.event(4, now + 4, verdict = Verdict.WRONG),
            )
        assertEquals(2, done(QuestKind.RIGHT, 3, *events))
    }

    @Test
    fun progressNeverGoesAboveTheTarget() {
        val events = Array(6) { Fx.event(it, now + it) }
        val quest = Quests.progress(listOf(QuestPlan(QuestKind.RIGHT, 3)), events.toList(), today).single()
        assertEquals(3, quest.done)
        assertTrue(quest.complete)
    }

    @Test
    fun lucidCountsBetsInARowThatMatchedTheOutcome() {
        val sureRight = { n: Int -> Fx.event(n, now + n) }
        val unsureWrong = { n: Int -> Fx.event(n, now + n, verdict = Verdict.WRONG, confidence = Confidence.UNSURE, coverage = 0.4f) }
        val sureWrong = { n: Int -> Fx.event(n, now + n, verdict = Verdict.WRONG, coverage = 0.4f) }
        val unsureRight = { n: Int -> Fx.event(n, now + n, confidence = Confidence.UNSURE) }

        assertEquals(2, done(QuestKind.LUCID, 3, sureRight(0), unsureWrong(1)))
        // A bet that did not match starts the count again.
        assertEquals(0, done(QuestKind.LUCID, 3, sureRight(0), unsureWrong(1), sureWrong(2)))
        assertEquals(1, done(QuestKind.LUCID, 3, sureRight(0), unsureRight(1), sureRight(2)))
        // Unsure and partly right is a bet that matched, as for the points.
        assertEquals(3, done(QuestKind.LUCID, 3, sureRight(0), Fx.event(1, now + 1, verdict = Verdict.PARTIAL, confidence = Confidence.UNSURE), unsureWrong(2)))
    }

    @Test
    fun lucidStaysDoneOnceReachedAndIgnoresWhatIsNotABet() {
        val row = Array(3) { Fx.event(it, now + it) }
        val miss = Fx.event(3, now + 3, verdict = Verdict.WRONG, coverage = 0.4f)
        assertEquals(3, done(QuestKind.LUCID, 3, *row, miss))
        // « Je ne sais pas » carries no bet, a second chance is no bet: neither breaks nor feeds the row.
        val declined = Fx.event(4, now + 1, verdict = Verdict.DECLINED, confidence = null)
        val again = Fx.event(5, now + 1, verdict = Verdict.WRONG, freshness = Freshness.RELEARN, coverage = 0.4f)
        assertEquals(2, done(QuestKind.LUCID, 3, row[0], declined, again, row[2]))
    }

    @Test
    fun lucidReadsAContestedAnswerAsRight() {
        val contested = Fx.event(1, now + 1, verdict = Verdict.WRONG, contested = true, coverage = 0.4f)
        assertEquals(2, done(QuestKind.LUCID, 3, Fx.event(0, now), contested))
        assertEquals(0, done(QuestKind.LUCID, 3, Fx.event(0, now), contested.copy(confidence = Confidence.UNSURE)))
    }

    @Test
    fun revengeIsAnIdeaMissedOnAnEarlierDayAndFoundAgainToday() {
        val missed = Fx.event(0, Fx.at(8), verdict = Verdict.WRONG)
        assertEquals(1, done(QuestKind.REVENGE, 1, missed, Fx.event(0, now)))
        assertEquals(1, done(QuestKind.REVENGE, 1, Fx.event(0, Fx.at(8), verdict = Verdict.DECLINED, confidence = null), Fx.event(0, now)))
        // Missed again today: no revenge yet.
        assertEquals(0, done(QuestKind.REVENGE, 1, missed, Fx.event(0, now, verdict = Verdict.WRONG)))
    }

    @Test
    fun revengeNeedsARealMissOnAnotherDay() {
        val right = Fx.event(0, now)
        // The second chance of the day of the miss was right: the idea was still missed that day.
        val secondChance = Fx.event(0, Fx.at(8, 1), freshness = Freshness.RELEARN)
        assertEquals(1, done(QuestKind.REVENGE, 1, Fx.event(0, Fx.at(8), verdict = Verdict.WRONG), secondChance, right))
        // Found again since: nothing left to repair.
        assertEquals(0, done(QuestKind.REVENGE, 1, Fx.event(0, Fx.at(7), verdict = Verdict.WRONG), Fx.event(0, Fx.at(8)), right))
        // The miss was contested: the person says it was no miss.
        assertEquals(0, done(QuestKind.REVENGE, 1, Fx.event(0, Fx.at(8), verdict = Verdict.WRONG, contested = true), right))
        // A miss of this morning, found again this afternoon as a second chance, is not a revenge.
        val thisMorning = Fx.event(0, now - Thresholds.HOUR_MILLIS, verdict = Verdict.WRONG)
        assertEquals(0, done(QuestKind.REVENGE, 1, thisMorning, Fx.event(0, now, freshness = Freshness.RELEARN)))
        // Never asked before.
        assertEquals(0, done(QuestKind.REVENGE, 1, right))
    }

    @Test
    fun longMemoryIsAQuestionAnsweredRightAWeekOrMoreLater() {
        assertEquals(1, done(QuestKind.LONG_MEMORY, 1, Fx.event(0, now, gapDays = 6.5f)))
        assertEquals(0, done(QuestKind.LONG_MEMORY, 1, Fx.event(0, now, gapDays = 6.4f)))
        assertEquals(0, done(QuestKind.LONG_MEMORY, 1, Fx.event(0, now, gapDays = null)))
        // A blank gives a cue, a hint too; a wrong answer found nothing.
        assertEquals(0, done(QuestKind.LONG_MEMORY, 1, Fx.event(0, now, gapDays = 30f, kind = ItemKind.CLOZE)))
        assertEquals(0, done(QuestKind.LONG_MEMORY, 1, Fx.event(0, now, gapDays = 30f, hintUsed = true)))
        assertEquals(0, done(QuestKind.LONG_MEMORY, 1, Fx.event(0, now, gapDays = 30f, verdict = Verdict.WRONG)))
    }

    @Test
    fun twoBooksCountsTheDocumentsAnsweredRight() {
        assertEquals(1, done(QuestKind.TWO_BOOKS, 2, Fx.event(0, now), Fx.event(1, now + 1)))
        assertEquals(2, done(QuestKind.TWO_BOOKS, 2, Fx.event(0, now), Fx.event(4, now + 1)))
        assertEquals(1, done(QuestKind.TWO_BOOKS, 2, Fx.event(0, now), Fx.event(4, now + 1, verdict = Verdict.WRONG)))
    }

    @Test
    fun aloudCountsDictatedAnswers() {
        val said = { n: Int -> Fx.event(n, now + n).copy(mode = AnswerMode.DICTATED) }
        assertEquals(2, done(QuestKind.ALOUD, 2, said(0), said(1), Fx.event(2, now + 2)))
        assertEquals(1, done(QuestKind.ALOUD, 2, said(0), Fx.event(1, now + 1)))
    }

    @Test
    fun onlyTheAnswersOfTheDayMoveAQuest() {
        val yesterday = Array(4) { Fx.event(it, Fx.at(9) + it) }
        for (kind in QuestKind.values()) assertEquals(kind.name, 0, done(kind, 3, *yesterday))
    }

    // ---- What the day has to work on --------------------------------------------------------------------------------------

    private fun supplyOf(snapshots: List<FactSnapshot>, events: List<FeedEvent>, prefs: EngagementPrefs = EngagementPrefs()): QuestSupply {
        val states = snapshots.associate { it.fact.id to FactLevels.replay(it, events, now) }
        return Quests.supply(snapshots, states, events, prefs, today, now, Fx.UTC)
    }

    @Test
    fun theSupplyCountsWhatTheFeedCanStillAskAndWhatWasAlreadyDone() {
        val snapshots =
            listOf(
                // New: open.
                Fx.fresh(0),
                // Missed two days ago, due since yesterday: open, a miss to repair.
                Fx.fresh(1),
                // An old card reviewed nine days ago and due: open, an old idea.
                Fx.old(2, step = 1, lastReviewedAt = Fx.at(1), dueAt = Fx.at(8)),
                // Answered right this morning: worked, not open.
                Fx.fresh(3),
                // An old card reviewed half an hour ago in the other screen: the feed would not ask it.
                Fx.old(4, step = 0, lastReviewedAt = now - Thresholds.HOUR_MILLIS / 2, dueAt = now - 1),
                // Found right eight days ago, due since yesterday, in the other document: open, an old idea.
                Fx.fresh(5),
            )
        val events =
            listOf(
                Fx.event(1, Fx.at(8), verdict = Verdict.WRONG, id = 1),
                Fx.event(5, Fx.at(2), id = 2),
                Fx.event(3, now - Thresholds.HOUR_MILLIS, id = 3),
            )

        assertEquals(QuestSupply(open = 4, worked = 1, revenge = 1, longMemory = 2, documents = 2, dictates = false), supplyOf(snapshots, events))
    }

    @Test
    fun aFactNotYetDueIsNotOpen() {
        // Found right yesterday: its next date is a week ahead.
        val supply = supplyOf(listOf(Fx.fresh(0), Fx.fresh(1)), listOf(Fx.event(0, Fx.at(9), id = 1)))
        assertEquals(1, supply.open)
    }

    @Test
    fun whatWasAlreadyAchievedTodayStaysReachable() {
        // The old idea of the day was already found this morning, and so was the miss to repair: both quests can still be set.
        val snapshots = listOf(Fx.fresh(0), Fx.fresh(1), Fx.fresh(2), Fx.fresh(3), Fx.fresh(4))
        val events =
            listOf(
                Fx.event(0, Fx.at(8), verdict = Verdict.WRONG, id = 1),
                Fx.event(0, now - 2 * Thresholds.HOUR_MILLIS, id = 2),
                Fx.event(1, Fx.at(1), id = 3),
                Fx.event(1, now - Thresholds.HOUR_MILLIS, gapDays = 9f, id = 4),
            )
        val supply = supplyOf(snapshots, events)
        assertEquals(3, supply.open)
        assertEquals(2, supply.worked)
        assertEquals(1, supply.revenge)
        assertEquals(1, supply.longMemory)
        assertEquals(2, supply.documents)
    }

    @Test
    fun theVoiceIsOfferedOnlyToSomeoneWhoHasDictatedAndKeptDictationOn() {
        val snapshots = listOf(Fx.fresh(0), Fx.fresh(1), Fx.fresh(2))
        val typed = listOf(Fx.event(5, Fx.at(3), id = 1))
        val said = listOf(Fx.event(5, Fx.at(3), id = 1).copy(mode = AnswerMode.DICTATED))
        assertFalse(supplyOf(snapshots, typed).dictates)
        assertTrue(supplyOf(snapshots, said).dictates)
        assertFalse(supplyOf(snapshots, said, EngagementPrefs(dictationEnabled = false)).dictates)
    }
}
