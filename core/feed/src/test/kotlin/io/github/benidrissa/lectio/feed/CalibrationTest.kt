package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationTest {
    private fun e(i: Int, verdict: Verdict, confidence: Confidence?): FeedEvent =
        Fx.event(i % 6, Fx.at(1, 0, i), verdict = verdict, confidence = confidence)

    private fun series(vararg pairs: Pair<Confidence?, Verdict>): List<FeedEvent> =
        pairs.mapIndexed { i, (c, v) -> e(i, v, c) }

    @Test
    fun hitsTotalAndTheTwoFixedAnswersOnAMadeUpSeries() {
        val s =
            series(
                Confidence.SURE to Verdict.RIGHT,
                Confidence.SURE to Verdict.WRONG,
                Confidence.UNSURE to Verdict.WRONG,
                Confidence.UNSURE to Verdict.RIGHT,
                Confidence.SURE to Verdict.PARTIAL,
                Confidence.UNSURE to Verdict.PARTIAL,
                Confidence.SURE to Verdict.RIGHT,
                Confidence.UNSURE to Verdict.WRONG,
            )
        val r = Calibration.build(s)
        assertEquals(CalibrationReport(hits = 5, total = 8, alwaysSure = 3, alwaysUnsure = 5, tellsApart = false), r)
    }

    @Test
    fun onlyTheLatestWindowOfConfidentAttemptsCounts() {
        val old = (0 until 10).map { e(it, Verdict.WRONG, Confidence.SURE) }
        val recent = (10 until 40).map { e(it, Verdict.RIGHT, Confidence.SURE) }
        val r = Calibration.build(old + recent)
        assertEquals(30, Thresholds.CALIBRATION_WINDOW)
        assertEquals(30, r.total)
        assertEquals(30, r.hits)
        assertEquals(30, r.alwaysSure)
    }

    @Test
    fun theResultDoesNotDependOnTheOrderOfTheList() {
        val old = (0 until 10).map { e(it, Verdict.WRONG, Confidence.SURE) }
        val recent = (10 until 40).map { e(it, Verdict.RIGHT, Confidence.SURE) }
        assertEquals(Calibration.build(old + recent), Calibration.build(recent + old))
    }

    @Test
    fun attemptsWithoutConfidenceAreLeftOutAndTakeNoPlaceInTheWindow() {
        val confident = (0 until 30).map { e(it, Verdict.RIGHT, Confidence.SURE) }
        val without = (30 until 36).map { e(it, Verdict.WRONG, null) }
        val r = Calibration.build(confident + without)
        assertEquals(30, r.total)
        assertEquals(30, r.hits)
    }

    @Test
    fun declinedAndRejectedAreNotAttemptsForCalibration() {
        val s = (0 until 8).map { e(it, Verdict.RIGHT, Confidence.SURE) } +
            e(8, Verdict.DECLINED, Confidence.UNSURE) + e(9, Verdict.REJECTED, Confidence.SURE)
        assertEquals(8, Calibration.build(s).total)
    }

    @Test
    fun alwaysAnsweringSureNeverTellsApartWhateverTheResults() {
        for (rights in 0..30) {
            val s = (0 until 30).map { e(it, if (it < rights) Verdict.RIGHT else Verdict.WRONG, Confidence.SURE) }
            val r = Calibration.build(s)
            assertEquals(rights, r.hits)
            assertEquals(rights, r.alwaysSure)
            assertFalse("rights=$rights", r.tellsApart)
        }
    }

    @Test
    fun alwaysAnsweringUnsureNeverTellsApartWhateverTheResults() {
        for (rights in 0..30) {
            val s = (0 until 30).map { e(it, if (it < rights) Verdict.RIGHT else Verdict.WRONG, Confidence.UNSURE) }
            val r = Calibration.build(s)
            assertEquals(30 - rights, r.hits)
            assertEquals(30 - rights, r.alwaysUnsure)
            assertFalse("rights=$rights", r.tellsApart)
        }
    }

    @Test
    fun aPersonSureWhenRightAndUnsureWhenWrongTellsApart() {
        val s = (0 until 10).map { e(it, Verdict.RIGHT, Confidence.SURE) } + (10 until 20).map { e(it, Verdict.WRONG, Confidence.UNSURE) }
        val r = Calibration.build(s)
        assertEquals(CalibrationReport(20, 20, 10, 10, true), r)
        assertEquals("20 sur 20", r.display)
    }

    @Test
    fun fewerThanTheMinimumSaysNothing() {
        val seven = (0 until 7).map { e(it, Verdict.RIGHT, Confidence.SURE) }
        val s = seven.dropLast(1) + e(6, Verdict.WRONG, Confidence.UNSURE)
        val r = Calibration.build(s)
        assertEquals(7, r.total)
        assertFalse(r.tellsApart)
        assertEquals("pas encore mesuré", r.display)
        val eight = s + e(7, Verdict.WRONG, Confidence.UNSURE)
        assertTrue(Calibration.build(eight).tellsApart)
    }

    @Test
    fun relearnAnswersAreLeftOutAndTakeNoPlaceInTheWindow() {
        val unsureWrong = (0 until 4).map { e(it, Verdict.WRONG, Confidence.UNSURE) }
        val relearned = (4 until 8).map { Fx.event(it % 6, Fx.at(1, 0, it), freshness = Freshness.RELEARN, confidence = Confidence.SURE) }
        val r = Calibration.build(unsureWrong + relearned)
        assertEquals(CalibrationReport(hits = 4, total = 4, alwaysSure = 0, alwaysUnsure = 4, tellsApart = false), r)
    }

    @Test
    fun relearnAnswersDoNotPushOlderAttemptsOutOfTheWindow() {
        val real = (0 until 30).map { e(it, Verdict.RIGHT, Confidence.SURE) }
        val relearned = (30 until 40).map { Fx.event(it % 6, Fx.at(1, 0, it), freshness = Freshness.RELEARN, verdict = Verdict.WRONG, confidence = Confidence.SURE) }
        val r = Calibration.build(real + relearned)
        assertEquals(30, r.total)
        assertEquals(30, r.hits)
    }

    @Test
    fun fourUnsureWrongAndFourSureRightRelearnGiveATotalOfFourAndDoNotTellApart() {
        val s =
            (0 until 4).map { e(it, Verdict.WRONG, Confidence.UNSURE) } +
                (4 until 8).map { Fx.event(it % 6, Fx.at(1, 0, it), freshness = Freshness.RELEARN, verdict = Verdict.RIGHT, confidence = Confidence.SURE) }
        val r = Calibration.build(s)
        assertEquals(4, r.total)
        assertFalse(r.tellsApart)
        assertEquals("pas encore mesuré", r.display)
    }

    @Test
    fun aRejectedRowThatIsContestedIsNoCalibrationAttempt() {
        val correction = Fx.event(0, Fx.at(1, 0, 50), verdict = Verdict.REJECTED, contested = true, confidence = Confidence.SURE, itemKey = "contest:3")
        val s = (0 until 8).map { e(it, Verdict.RIGHT, Confidence.SURE) } + correction
        assertEquals(8, Calibration.build(s).total)
    }
}
