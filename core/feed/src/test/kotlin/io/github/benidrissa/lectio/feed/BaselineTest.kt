package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.ReviewGrade
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BaselineTest {
    private val now = Fx.at(400)

    private fun r(card: Long, day: Int, grade: ReviewGrade = ReviewGrade.GOOD) = ReviewLine(card, Fx.at(day), grade)

    @Test
    fun theLadderOneEightThirtyEightDaysGivesACardHeldAtSevenAndAtThirtyDays() {
        val report = Baseline.build(listOf(r(1, 0), r(1, 1), r(1, 9), r(1, 47)), now)
        assertEquals(BaselineReport(cardsCompared = 1, heldAt7 = 1, heldAt30 = 1, selfGraded = true), report)
    }

    @Test
    fun aGapOfEightDaysHoldsAtSevenOnly() {
        val report = Baseline.build(listOf(r(1, 0), r(1, 8)), now)
        assertEquals(1, report.heldAt7)
        assertEquals(0, report.heldAt30)
    }

    @Test
    fun easyPressedThreeDaysRunningGivesNothing() {
        val report = Baseline.build(listOf(r(1, 0, ReviewGrade.EASY), r(1, 1, ReviewGrade.EASY), r(1, 2, ReviewGrade.EASY)), now)
        assertEquals(BaselineReport(1, 0, 0), report)
    }

    @Test
    fun aForgottenReviewTakesOneStepDownFromAMonthToAWeek() {
        val report = Baseline.build(listOf(r(1, 0), r(1, 8), r(1, 40), r(1, 41, ReviewGrade.FORGOT)), now)
        assertEquals(BaselineReport(1, 1, 0), report)
    }

    @Test
    fun aForgottenReviewTakesAWeekDownToNothing() {
        val report = Baseline.build(listOf(r(1, 0), r(1, 8), r(1, 9, ReviewGrade.FORGOT)), now)
        assertEquals(BaselineReport(1, 0, 0), report)
    }

    @Test
    fun aForgottenReviewIsThePreviousReviewOfTheNextOne() {
        val report = Baseline.build(listOf(r(1, 0), r(1, 20, ReviewGrade.FORGOT), r(1, 22)), now)
        assertEquals(BaselineReport(1, 0, 0), report)
    }

    @Test
    fun aCardWithOneReviewIsNotInTheDenominator() {
        val report = Baseline.build(listOf(r(1, 0), r(2, 0), r(2, 9)), now)
        assertEquals(1, report.cardsCompared)
        assertEquals(1, report.heldAt7)
    }

    @Test
    fun reviewsAreReadInTheOrderOfTimeAndCardsApart() {
        val report = Baseline.build(listOf(r(1, 9), r(2, 3), r(1, 0), r(2, 4)), now)
        assertEquals(BaselineReport(2, 1, 0), report)
    }

    @Test
    fun noReviewGivesAnEmptyReportThatSaysItRestsOnSelfGradedReviews() {
        val report = Baseline.build(emptyList(), now)
        assertEquals(0, report.cardsCompared)
        assertTrue(report.selfGraded)
    }
}
