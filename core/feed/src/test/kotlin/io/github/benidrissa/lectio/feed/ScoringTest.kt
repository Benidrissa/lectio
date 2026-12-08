package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.PointLine
import io.github.benidrissa.lectio.model.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScoringTest {
    private fun pts(
        kind: ItemKind = ItemKind.CARD,
        verdict: Verdict = Verdict.RIGHT,
        evidence: EvidenceClass = EvidenceClass.RULES,
        freshness: Freshness = Freshness.DUE,
        hint: Boolean = false,
        contested: Boolean = false,
        gapDays: Float? = null,
        dailyIndex: Int = 1,
        confidence: Confidence? = null,
        gold: Boolean = false,
        doubleDay: Boolean = false,
        coverage: Float? = null,
    ): List<PointLine> =
        Scoring.points(kind, verdict, evidence, freshness, hint, contested, gapDays, dailyIndex, confidence, gold, doubleDay, coverage)

    /** A day that is not a double day, so that the contest figures below do not depend on the mix of the day number. */
    private val plainDay: Long = generateSequence(Fx.DAY0) { it + 1 }.first { !DayClock.isDoubleDay(it) }

    private fun List<PointLine>.values(): List<Int> = map { it.points }

    private fun total(lines: List<PointLine>): Int = lines.sumOf { it.points }

    private val minutes = 1f / 1440f

    @Test
    fun cardDueAfterEightDaysRightAndSurePaysEightPlusOne() {
        assertEquals(listOf(8, 1), pts(gapDays = 8f, confidence = Confidence.SURE).values())
    }

    @Test
    fun cardNewRightAndUnsurePaysThree() {
        assertEquals(listOf(3), pts(freshness = Freshness.NEW, gapDays = null, confidence = Confidence.UNSURE).values())
    }

    @Test
    fun cardWrongAndSureAfterTwoDaysPaysOneWithoutBonus() {
        val lines = pts(verdict = Verdict.WRONG, gapDays = 2f, confidence = Confidence.SURE)
        assertEquals(listOf(1), lines.values())
        assertEquals("Essai", lines[0].label)
    }

    @Test
    fun cardRightThirtyMinutesAfterTheLastPaysNothing() {
        assertTrue(pts(gapDays = 30 * minutes, confidence = Confidence.SURE).isEmpty())
    }

    @Test
    fun clozeEarlyRightAfterOneDayAndSurePaysOnePlusOne() {
        assertEquals(
            listOf(1, 1),
            pts(kind = ItemKind.CLOZE, freshness = Freshness.EARLY, gapDays = 1f, confidence = Confidence.SURE).values(),
        )
    }

    @Test
    fun goldCardDueAfterEightDaysRightAndSurePaysEightEightOne() {
        val lines = pts(gapDays = 8f, confidence = Confidence.SURE, gold = true)
        assertEquals(listOf(8, 8, 1), lines.values())
        assertEquals(17, total(lines))
    }

    @Test
    fun declinedPaysNothingWhateverTheRest() {
        for (freshness in Freshness.values()) {
            assertTrue(pts(verdict = Verdict.DECLINED, freshness = freshness, gapDays = 8f, confidence = Confidence.UNSURE, gold = true).isEmpty())
        }
    }

    @Test
    fun rejectedPaysNothingWhateverTheRest() {
        for (freshness in Freshness.values()) {
            assertTrue(pts(verdict = Verdict.REJECTED, freshness = freshness, gapDays = 8f, confidence = Confidence.SURE, gold = true).isEmpty())
        }
    }

    @Test
    fun aGapUnderOneHourPaysNothingNotEvenTheCalibrationBonus() {
        assertTrue(pts(gapDays = 59 * minutes, confidence = Confidence.SURE).isEmpty())
        assertTrue(pts(gapDays = 0f, confidence = Confidence.SURE, gold = true).isEmpty())
    }

    @Test
    fun anAttemptBeyondTheDailyCapPaysNothingNotEvenTheCalibrationBonus() {
        assertTrue(pts(gapDays = 8f, dailyIndex = 51, confidence = Confidence.SURE).isEmpty())
        assertTrue(pts(gapDays = 8f, dailyIndex = 500, confidence = Confidence.SURE, gold = true).isEmpty())
    }

    @Test
    fun delayBandBoundsOnBothSides() {
        fun core(gap: Float) = pts(gapDays = gap).values()
        assertEquals(emptyList<Int>(), core(59 * minutes))
        assertEquals(listOf(1), core(1f / 24f))
        assertEquals(listOf(1), core(11 * (1f / 24f) + 59 * minutes))
        assertEquals(listOf(3), core(0.5f))
        assertEquals(listOf(3), core(1.99f))
        assertEquals(listOf(5), core(2f))
        assertEquals(listOf(5), core(6.99f))
        assertEquals(listOf(8), core(7f))
        assertEquals(listOf(8), core(29.99f))
        assertEquals(listOf(12), core(30f))
        assertEquals(listOf(12), core(400f))
    }

    @Test
    fun delayFactorGivesTheFactorOfEachBand() {
        assertEquals(0f, Scoring.delayFactor(0.01f, Freshness.DUE), 0f)
        assertEquals(0.25f, Scoring.delayFactor(0.2f, Freshness.DUE), 0f)
        assertEquals(1.0f, Scoring.delayFactor(1f, Freshness.DUE), 0f)
        assertEquals(1.5f, Scoring.delayFactor(2f, Freshness.DUE), 0f)
        assertEquals(2.5f, Scoring.delayFactor(7f, Freshness.DUE), 0f)
        assertEquals(4.0f, Scoring.delayFactor(30f, Freshness.DUE), 0f)
        assertEquals(1.0f, Scoring.delayFactor(null, Freshness.NEW), 0f)
    }

    @Test
    fun aNewFactWithoutPreviousExposureCountsAsOneOrdinaryDay() {
        assertEquals(listOf(3), pts(gapDays = null).values())
    }

    @Test
    fun dailyFactorIsFullUpToThirtyHalfUpToFiftyThenZero() {
        assertEquals(1f, Scoring.dailyFactor(1), 0f)
        assertEquals(1f, Scoring.dailyFactor(30), 0f)
        assertEquals(0.5f, Scoring.dailyFactor(31), 0f)
        assertEquals(0.5f, Scoring.dailyFactor(50), 0f)
        assertEquals(0f, Scoring.dailyFactor(51), 0f)
    }

    @Test
    fun halfPointsFromTheThirtyFirstToTheFiftiethAttemptAndNothingAfter() {
        assertEquals(listOf(8), pts(gapDays = 8f, dailyIndex = 30).values())
        assertEquals(listOf(4), pts(gapDays = 8f, dailyIndex = 31).values())
        assertEquals(listOf(4), pts(gapDays = 8f, dailyIndex = 50).values())
        assertTrue(pts(gapDays = 8f, dailyIndex = 51).isEmpty())
    }

    @Test
    fun theDailyReductionKeepsAtLeastOnePoint() {
        assertEquals(listOf(1), pts(verdict = Verdict.WRONG, gapDays = 2f, dailyIndex = 40).values())
    }

    @Test
    fun aHintHalvesThePoints() {
        assertEquals(listOf(4), pts(gapDays = 8f, hint = true).values())
    }

    @Test
    fun selfEvidenceHalvesThePoints() {
        assertEquals(listOf(4), pts(gapDays = 8f, evidence = EvidenceClass.SELF).values())
    }

    @Test
    fun aHintAndSelfEvidenceTogetherQuarterThePoints() {
        assertEquals(listOf(2), pts(gapDays = 8f, hint = true, evidence = EvidenceClass.SELF).values())
    }

    @Test
    fun exactAiAndRulesEvidencePayTheSame() {
        for (e in listOf(EvidenceClass.EXACT, EvidenceClass.AI, EvidenceClass.RULES)) {
            assertEquals(listOf(8), pts(gapDays = 8f, evidence = e).values())
        }
    }

    @Test
    fun earlyHalvesThePoints() {
        assertEquals(listOf(4), pts(gapDays = 8f, freshness = Freshness.EARLY).values())
    }

    @Test
    fun relearnHalvesAndIgnoresTheDelay() {
        assertEquals(listOf(2), pts(freshness = Freshness.RELEARN, gapDays = 8f).values())
        assertEquals(listOf(2), pts(freshness = Freshness.RELEARN, gapDays = 10 * minutes).values())
        assertEquals(listOf(2), pts(freshness = Freshness.RELEARN, gapDays = null).values())
        assertEquals(1f, Scoring.delayFactor(0.001f, Freshness.RELEARN), 0f)
    }

    @Test
    fun newDueAndOverdueAreNotReduced() {
        for (f in listOf(Freshness.NEW, Freshness.DUE, Freshness.OVERDUE)) {
            assertEquals(listOf(8), pts(freshness = f, gapDays = 8f).values())
        }
    }

    @Test
    fun partialPaysSixTenthsAndWrongThreeTenths() {
        val partial = pts(verdict = Verdict.PARTIAL, gapDays = 8f)
        assertEquals(listOf(5), partial.values())
        assertEquals("Réponse presque juste", partial[0].label)
        val wrong = pts(verdict = Verdict.WRONG, gapDays = 8f)
        assertEquals(listOf(2), wrong.values())
        assertEquals("Essai", wrong[0].label)
    }

    @Test
    fun contestedPaysHalfOfARightAnswerWithoutBonus() {
        val lines = pts(verdict = Verdict.RIGHT, contested = true, gapDays = 8f, confidence = Confidence.SURE, gold = true)
        assertEquals(listOf(4), lines.values())
        assertEquals("Réponse contestée", lines[0].label)
    }

    @Test
    fun contestedPartialAndWrongStillPayHalfOfARightAnswerWithoutBonus() {
        assertEquals(listOf(4), pts(verdict = Verdict.WRONG, contested = true, gapDays = 8f, confidence = Confidence.UNSURE).values())
        assertEquals(listOf(4), pts(verdict = Verdict.PARTIAL, contested = true, gapDays = 8f, confidence = Confidence.UNSURE).values())
    }

    @Test
    fun goldDoublesOnlyARightAnswerAndShowsAsItsOwnLine() {
        val lines = pts(gapDays = 8f, gold = true)
        assertEquals(listOf(PointLine("Réponse juste", 8), PointLine("Carte en or", 8)), lines)
        assertEquals(listOf(8), pts(gapDays = 8f, gold = false).values())
        assertEquals(1, pts(verdict = Verdict.WRONG, gapDays = 2f, gold = true).size)
        assertEquals(1, pts(verdict = Verdict.PARTIAL, gapDays = 8f, gold = true).size)
    }

    @Test
    fun goldDoublesTheRoundedCoreAndTheDailyReducedCore() {
        assertEquals(listOf(4, 4), pts(gapDays = 8f, gold = true, dailyIndex = 31).values())
    }

    @Test
    fun calibrationBonusIsPaidInTheFourCasesOfAMatchingConfidence() {
        assertEquals(listOf(3, 1), pts(verdict = Verdict.RIGHT, confidence = Confidence.SURE).values())
        assertEquals(listOf(1, 1), pts(verdict = Verdict.WRONG, confidence = Confidence.UNSURE).values())
        assertEquals(listOf(2, 1), pts(verdict = Verdict.PARTIAL, confidence = Confidence.UNSURE).values())
        assertEquals("Pari juste", pts(confidence = Confidence.SURE)[1].label)
    }

    @Test
    fun calibrationBonusIsNotPaidWhenTheConfidenceDidNotMatch() {
        assertEquals(listOf(3), pts(verdict = Verdict.RIGHT, confidence = Confidence.UNSURE).values())
        assertEquals(listOf(1), pts(verdict = Verdict.WRONG, confidence = Confidence.SURE).values())
        assertEquals(listOf(2), pts(verdict = Verdict.PARTIAL, confidence = Confidence.SURE).values())
    }

    @Test
    fun noConfidenceMeansNoCalibrationBonus() {
        assertEquals(listOf(3), pts(confidence = null).values())
        assertEquals(listOf(1), pts(verdict = Verdict.WRONG, confidence = null).values())
    }

    @Test
    fun aValidAttemptThatStillPaysEarnsAtLeastOnePoint() {
        val lines = pts(verdict = Verdict.WRONG, evidence = EvidenceClass.SELF, freshness = Freshness.EARLY, hint = true)
        assertEquals(listOf(1), lines.values())
        assertEquals(listOf(1), pts(kind = ItemKind.CLOZE, verdict = Verdict.WRONG, hint = true, freshness = Freshness.RELEARN).values())
    }

    @Test
    fun theLinesAlwaysSumToTheTotalAndAnEmptyListIsZero() {
        assertEquals(0, total(emptyList()))
        for (verdict in Verdict.values()) {
            for (gap in listOf(null, 0.01f, 1f, 8f, 40f)) {
                for (index in listOf(1, 31, 51)) {
                    val lines = pts(verdict = verdict, gapDays = gap, dailyIndex = index, confidence = Confidence.SURE, gold = true)
                    assertEquals(lines.sumOf { it.points }, total(lines))
                    assertTrue(lines.all { it.points >= 1 })
                }
            }
        }
    }

    @Test
    fun theBaseOfEachKindComesFromTheTable() {
        assertEquals(listOf(5), pts(kind = ItemKind.CLOZE, gapDays = 8f).values())
        assertEquals(listOf(8), pts(kind = ItemKind.CARD, gapDays = 8f).values())
        assertEquals(listOf(10), pts(kind = ItemKind.SAY_AGAIN, gapDays = 8f).values())
        assertEquals(listOf(15), pts(kind = ItemKind.EXPLAIN, gapDays = 8f).values())
        assertEquals(listOf(5), pts(kind = ItemKind.PREDICT, gapDays = 8f).values())
    }

    @Test
    fun theDoubleDayMultipliesOnlyGapsOfSevenDaysOrMore() {
        assertEquals(listOf(11), pts(gapDays = 8f, doubleDay = true).values())
        assertEquals(listOf(11), pts(gapDays = 7f, doubleDay = true).values())
        assertEquals(listOf(5), pts(gapDays = 6.99f, doubleDay = true).values())
        assertEquals(listOf(3), pts(gapDays = null, doubleDay = true).values())
        assertEquals(listOf(18), pts(gapDays = 31f, doubleDay = true).values())
        assertEquals(listOf(8), pts(gapDays = 8f, doubleDay = false).values())
    }

    @Test
    fun theProductIsRoundedHalfUp() {
        // 3 x 0.3 x 2.5 = 2.25 -> 2; 3 x 0.5 x 1.0 = 1.5 -> 2 (contested, new fact)
        assertEquals(listOf(2), pts(verdict = Verdict.WRONG, gapDays = 8f).values())
        assertEquals(listOf(2), pts(contested = true).values())
    }

    @Test
    fun pointSourceHasExactlyTheEightAttemptBasedEntriesWithTheirLabels() {
        assertEquals(
            listOf("ATTEMPT_RIGHT", "ATTEMPT_PARTIAL", "ATTEMPT_WRONG", "CONTESTED", "CALIBRATION", "GOLD", "RETOUR", "CHEST"),
            PointSource.values().map { it.name },
        )
        assertEquals(
            listOf(
                "Réponse juste", "Réponse presque juste", "Essai", "Réponse contestée", "Pari juste", "Carte en or",
                "Retour du passé", "Coffre",
            ),
            PointSource.values().map { it.label },
        )
    }

    @Test
    fun everyLineOfAnAttemptCarriesALabelOfPointSource() {
        val labels = PointSource.values().map { it.label }.toSet()
        val lines = pts(gapDays = 8f, confidence = Confidence.SURE, gold = true)
        assertTrue(lines.all { it.label in labels })
    }

    @Test
    fun anEmptyHandedWrongAnswerPaysTheAttemptLineOnlyNoBonusForTheBet() {
        // 3 x 0.3 = 0.9 -> 1, and no "Pari juste" although "Pas sûr" matched a wrong answer
        val lines = pts(verdict = Verdict.WRONG, freshness = Freshness.NEW, confidence = Confidence.UNSURE, coverage = 0f)
        assertEquals(listOf(1), lines.values())
        assertEquals("Essai", lines[0].label)
    }

    @Test
    fun aWrongAnswerWithSomeContentOrWithoutKnownCoverageStillPaysTheBetBonus() {
        assertEquals(listOf(1, 1), pts(verdict = Verdict.WRONG, freshness = Freshness.NEW, confidence = Confidence.UNSURE, coverage = 0.25f).values())
        assertEquals(listOf(1, 1), pts(verdict = Verdict.WRONG, freshness = Freshness.NEW, confidence = Confidence.UNSURE).values())
    }

    @Test
    fun theEmptyAnswerLimitIsIncludedInWhatIsNotEmptyHanded() {
        val limit = Thresholds.EMPTY_ANSWER_UNDER_COVERAGE
        assertEquals(listOf(1), pts(verdict = Verdict.WRONG, confidence = Confidence.UNSURE, coverage = limit - 0.01f).values())
        assertEquals(listOf(1, 1), pts(verdict = Verdict.WRONG, confidence = Confidence.UNSURE, coverage = limit).values())
    }

    @Test
    fun aRelearnAnswerPaysTheAttemptLineWithoutTheBetBonus() {
        // 3 x 0.5 (relearn) = 1.5 -> 2, the delay of ten minutes does not count, and "Sûr" earns nothing
        val lines = pts(freshness = Freshness.RELEARN, gapDays = 10 * minutes, confidence = Confidence.SURE, coverage = 1f)
        assertEquals(listOf(2), lines.values())
        assertEquals(listOf(2), pts(freshness = Freshness.RELEARN, confidence = Confidence.SURE).values())
    }

    @Test
    fun aRelearnAnswerStillPaysAtLeastOnePointAndGoldKeepsItsOwnRule() {
        assertEquals(listOf(1), pts(kind = ItemKind.CLOZE, freshness = Freshness.RELEARN, confidence = Confidence.SURE).values())
        // gold is not a bet: 2 + 2, still no calibration line
        assertEquals(listOf(2, 2), pts(freshness = Freshness.RELEARN, confidence = Confidence.SURE, gold = true).values())
    }

    @Test
    fun contestDeltaOfAPartialAnswerNeverGoesBelowZero() {
        // paid 3 (2 + 1 for "Pas sûr"); contested it would earn 3 x 0.5 = 1.5 -> 2 and no bet: 2 - 3 < 0, so 0
        val original =
            Fx.event(
                0, Fx.at(0), verdict = Verdict.PARTIAL, confidence = Confidence.UNSURE, freshness = Freshness.NEW,
                gapDays = null, coverage = 0.5f, points = 3, day = plainDay,
            )
        assertEquals(0, Scoring.contestDelta(original, 1))
    }

    @Test
    fun contestDeltaOfAWrongAnswerAfterEightDaysIsWhatTheContestedAnswerAddsToWhatWasPaid() {
        // paid 2 (3 x 0.3 x 2.5 = 2.25 -> 2); contested 3 x 0.5 x 2.5 = 3.75 -> 4, no gold, no bet: 4 - 2 = 2
        val original =
            Fx.event(
                0, Fx.at(0), verdict = Verdict.WRONG, confidence = Confidence.SURE, gapDays = 8f, coverage = 0.25f,
                points = 2, day = plainDay,
            )
        assertEquals(2, Scoring.contestDelta(original, 1))
    }

    @Test
    fun contestDeltaFollowsTheDailyRankOfTheOriginal() {
        // the same answer as a 31st attempt of the day: contested 3.75 -> 4, halved 2; stored as paid 1 gives 1, stored 2 gives 0; past the cap nothing
        val original =
            Fx.event(
                0, Fx.at(0), verdict = Verdict.WRONG, confidence = Confidence.SURE, gapDays = 8f, coverage = 0.25f,
                points = 1, day = plainDay,
            )
        assertEquals(1, Scoring.contestDelta(original, 31))
        assertEquals(0, Scoring.contestDelta(original.copy(points = 2), 31))
        assertEquals(0, Scoring.contestDelta(original, 51))
    }

    @Test
    fun contestDeltaIsZeroWhenTheAttemptWasPaidNothingAndStaysNothing() {
        // beyond the daily cap the contested answer pays nothing either
        val original = Fx.event(0, Fx.at(0), verdict = Verdict.WRONG, gapDays = 8f, coverage = 0.25f, points = 0, day = plainDay)
        assertEquals(0, Scoring.contestDelta(original, 51))
    }
}
