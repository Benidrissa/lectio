package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The contest: who may ask for it, what the correcting row is, and that only the sums of points read it. */
class ContestTest {
    private val prefs = EngagementPrefs(firstUseDay = Fx.DAY0 - 10)
    private val now = Fx.at(1, 2)

    /** A day that is not a double day, so that the figures of the gap of 8 days do not depend on the mix of the day number. */
    private val plainDay: Long = generateSequence(Fx.DAY0) { it + 1 }.first { !DayClock.isDoubleDay(it) }

    /** A wrong answer on a new fact, covering a quarter of the expected answer: paid 1 (3 x 0.3 = 0.9), contested it pays 2. */
    private fun wrong(id: Long = 7, at: Long = Fx.at(1)): FeedEvent =
        Fx.event(
            1, at, verdict = Verdict.WRONG, confidence = Confidence.SURE, freshness = Freshness.NEW, gapDays = null,
            coverage = 0.25f, points = 1, id = id,
        )

    @Test
    fun aPartialOrWrongAnswerJudgedByTheRulesWithContentIsContestable() {
        assertTrue(Contest.contestable(wrong()))
        assertTrue(Contest.contestable(Fx.event(1, Fx.at(1), verdict = Verdict.PARTIAL, coverage = 0.5f)))
    }

    @Test
    fun aRightDeclinedOrRejectedAnswerIsNotContestable() {
        assertFalse(Contest.contestable(Fx.event(1, Fx.at(1), verdict = Verdict.RIGHT)))
        assertFalse(Contest.contestable(wrong().copy(verdict = Verdict.DECLINED)))
        assertFalse(Contest.contestable(wrong().copy(verdict = Verdict.REJECTED)))
    }

    @Test
    fun anAnswerAlreadyContestedIsNotContestableAgain() {
        assertFalse(Contest.contestable(wrong().copy(contested = true)))
    }

    @Test
    fun onlyTheRulesAreContestedNotTheAiTheExactComparisonOrThePerson() {
        assertFalse(Contest.contestable(wrong().copy(evidence = EvidenceClass.AI)))
        assertFalse(Contest.contestable(wrong().copy(evidence = EvidenceClass.EXACT)))
        assertFalse(Contest.contestable(wrong().copy(evidence = EvidenceClass.SELF)))
    }

    @Test
    fun anAnswerWithoutContentToContestIsNotContestable() {
        assertFalse(Contest.contestable(wrong().copy(coverage = Thresholds.CONTEST_MIN_COVERAGE - 0.01f)))
        assertTrue(Contest.contestable(wrong().copy(coverage = Thresholds.CONTEST_MIN_COVERAGE)))
    }

    @Test
    fun aCorrectionIsNotContestable() {
        val original = wrong()
        assertFalse(Contest.contestable(Contest.correction(original, listOf(original))))
    }

    @Test
    fun theCorrectionIsACopyThatCarriesOnlyTheDifferenceInPoints() {
        val original = wrong()
        val correction = Contest.correction(original, listOf(original))
        assertEquals(0L, correction.id)
        assertEquals(Verdict.REJECTED, correction.verdict)
        assertTrue(correction.contested)
        assertEquals("contest:7", correction.itemKey)
        assertEquals(1, correction.points)
        assertEquals(0, correction.anchorPoints)
        assertEquals(0L, correction.textHash)
        assertNull(correction.confidence)
        assertFalse(correction.gold)
        assertEquals(0L, correction.durationMs)
        assertEquals(original.at, correction.at)
        assertEquals(original.day, correction.day)
        assertEquals(original.factId, correction.factId)
        assertEquals(original.kind, correction.kind)
        assertEquals(original.runId, correction.runId)
    }

    @Test
    fun theDeltaReadsTheDailyRankOfTheOriginalAmongTheEventsOfItsDay() {
        // 30 valid attempts before it on the same day: the original is the 31st, paid at half
        val earlier = (0 until 30).map { Fx.event(10 + it, Fx.at(1, 0, it), id = it + 100L, day = plainDay) }
        val original = wrong(id = 500, at = Fx.at(1, 1)).copy(gapDays = 8f, points = 1, day = plainDay)
        // contested 3 x 0.5 x 2.5 = 3.75 -> 4, halved to 2, paid 1: 1
        assertEquals(1, Contest.delta(original, earlier + original))
        // alone on its day: contested 4, paid 1: 3
        assertEquals(3, Contest.delta(original, listOf(original)))
    }

    @Test
    fun isCorrectionAndOriginalIdRecognizeOnlyTheCorrectingRow() {
        val original = wrong()
        val correction = Contest.correction(original, listOf(original))
        assertTrue(Contest.isCorrection(correction))
        assertEquals(7L, Contest.originalId(correction))
        assertFalse(Contest.isCorrection(original))
        assertNull(Contest.originalId(original))
        assertFalse(Contest.isCorrection(correction.copy(contested = false)))
        assertFalse(Contest.isCorrection(correction.copy(itemKey = "fact-1:CARD:0")))
        assertNull(Contest.originalId(correction.copy(itemKey = "contest:abc")))
    }

    @Test
    fun theCorrectionIsNoExposureNoValidAttemptAndDoesNotCountForTheDay() {
        val original = wrong()
        val correction = Contest.correction(original, listOf(original))
        assertFalse(FeedHistory.isExposure(correction))
        assertFalse(FeedHistory.isValidAttempt(correction))
        assertFalse(FeedHistory.countsForTheDay(correction))
    }

    @Test
    fun theCorrectionDoesNotTakeARankInTheDay() {
        val original = wrong()
        val other = Fx.event(2, Fx.at(1, 1), id = 8)
        val correction = Contest.correction(original, listOf(original)).copy(id = 9)
        assertEquals(2, FeedHistory.dailyIndexOf(other, listOf(original, correction, other)))
    }

    @Test
    fun theCorrectionIsNeverARetentionProbe() {
        val original = wrong().copy(gapDays = 3f)
        assertTrue(RetentionProbes.isProbe(original))
        assertFalse(RetentionProbes.isProbe(Contest.correction(original, listOf(original))))
    }

    @Test
    fun theCorrectionTakesNoPlaceInTheCalibrationWindow() {
        val originals = (0 until 8).map { wrong(id = it + 1L, at = Fx.at(1, 0, it)) }
        val corrections = originals.map { Contest.correction(it, originals) }
        assertEquals(Calibration.build(originals), Calibration.build(originals + corrections))
        assertEquals(8, Calibration.build(originals + corrections).total)
    }

    @Test
    fun theCorrectionDoesNotChangeTheLevelOfTheFact() {
        val original = wrong()
        val snapshot = Fx.fresh(1)
        val correction = Contest.correction(original, listOf(original)).copy(id = 8)
        assertEquals(
            FactLevels.replay(snapshot, listOf(original), now),
            FactLevels.replay(snapshot, listOf(original, correction), now),
        )
    }

    @Test
    fun theCorrectionPointsAreInTodaysPointsAndInTheTotal() {
        val original = wrong()
        val before = ScoreboardBuilder.build(listOf(original), emptyList(), emptyMap(), prefs, now, Fx.UTC)
        val correction = Contest.correction(original, listOf(original)).copy(id = 8)
        val after = ScoreboardBuilder.build(listOf(original, correction), emptyList(), emptyMap(), prefs, now, Fx.UTC)
        assertEquals(1, before.todayPoints)
        assertEquals(2, after.todayPoints)
        assertEquals(before.totalPoints + 1, after.totalPoints)
        assertEquals(before.validAttemptsToday, after.validAttemptsToday)
        assertEquals(before.anchorPoints, after.anchorPoints)
    }
}
