package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetentionReportTest {
    private val now = Fx.at(100)

    private fun probe(n: Int, gap: Float?, verdict: Verdict = Verdict.RIGHT, day: Int = 50): FeedEvent =
        Fx.event(n, Fx.at(day, 0, n), verdict = verdict, gapDays = gap)

    private fun report(vararg events: FeedEvent): RetentionReport = RetentionReport.build(events.toList(), now)

    private fun bucket(report: RetentionReport, days: Int): RetentionBucket = report.buckets.first { it.days == days }

    @Test
    fun aProbeIsAValidUncuedAttemptJudgedByExactAiOrRulesWithoutHintWithAGap() {
        val events =
            listOf(
                Fx.event(0, Fx.at(1), evidence = EvidenceClass.EXACT, gapDays = 8f),
                Fx.event(1, Fx.at(1), evidence = EvidenceClass.AI, gapDays = 8f),
                Fx.event(2, Fx.at(1), evidence = EvidenceClass.RULES, gapDays = 8f, verdict = Verdict.PARTIAL),
                Fx.event(3, Fx.at(1), evidence = EvidenceClass.RULES, gapDays = 8f, verdict = Verdict.WRONG),
            )
        val r = RetentionReport.build(events, now)
        assertEquals(4, bucket(r, 7).total)
        assertEquals(2, bucket(r, 7).right)
    }

    @Test
    fun whatIsNotAProbeIsLeftOut() {
        val left =
            listOf(
                Fx.event(0, Fx.at(1), evidence = EvidenceClass.SELF, gapDays = 8f),
                Fx.event(1, Fx.at(1), hintUsed = true, gapDays = 8f),
                Fx.event(2, Fx.at(1), kind = ItemKind.CLOZE, gapDays = 8f),
                Fx.event(3, Fx.at(1), verdict = Verdict.REJECTED, contested = true, gapDays = 8f),
                Fx.event(4, Fx.at(1), verdict = Verdict.REJECTED, gapDays = 8f),
                Fx.event(5, Fx.at(1), freshness = Freshness.RELEARN, gapDays = 8f),
                Fx.event(6, Fx.at(1), gapDays = null),
                Fx.event(7, Fx.at(1), verdict = Verdict.DECLINED, gapDays = null),
                Fx.event(8, Fx.at(1), verdict = Verdict.DECLINED, kind = ItemKind.CLOZE, gapDays = 8f),
            )
        for (event in left) {
            val r = RetentionReport.build(listOf(event), now)
            assertEquals("event of fact ${event.factId.value}", 0, r.buckets.sumOf { it.total } + r.sameDay.total)
            assertEquals(RetainedFigure(0, 0), r.retainedAt7)
        }
    }

    @Test
    fun theBucketsAreOneDayThreeSevenFourteenThirtyAndNinety() {
        assertEquals(listOf(1, 3, 7, 14, 30, 90), report().buckets.map { it.days })
    }

    @Test
    fun aProbeGoesToTheBucketOfTheLargestMarkNotAboveItsGap() {
        val r =
            report(
                probe(0, 0.5f),
                probe(1, 1.0f),
                probe(2, 2.9f),
                probe(3, 3.0f),
                probe(4, 6.9f),
                probe(5, 7.0f),
                probe(6, 13.9f),
                probe(7, 14.0f),
                probe(8, 29.9f),
                probe(9, 30.0f),
                probe(10, 89.9f),
                probe(11, 90.0f),
                probe(12, 200f),
            )
        assertEquals(1, r.sameDay.total)
        assertEquals(listOf(2, 2, 2, 2, 2, 2), r.buckets.map { it.total })
    }

    @Test
    fun aGapOfSixPointNineDaysIsInTheThreeDayBucketAndSevenIsInTheSevenDayOne() {
        val r = report(probe(0, 6.9f), probe(1, 7.0f, Verdict.WRONG))
        assertEquals(RetentionBucket(3, 1, 1, false), bucket(r, 3))
        assertEquals(RetentionBucket(7, 0, 1, false), bucket(r, 7))
    }

    @Test
    fun twoHundredDaysFallInTheNinetyDayBucketAndHalfADayInSameDay() {
        val r = report(probe(0, 200f), probe(1, 0.5f, Verdict.WRONG))
        assertEquals(1, bucket(r, 90).total)
        assertEquals(SameDayFigure(0, 1), r.sameDay)
        assertEquals(0, bucket(r, 1).total)
    }

    @Test
    fun aBucketUnderTheMinimumIsNotMeasuredAndWithEightProbesItIs() {
        val seven = (0 until 7).map { probe(it, 8f) }
        val eight = (0 until 8).map { probe(it, 8f) }
        val under = bucket(RetentionReport.build(seven, now), 7)
        val enough = bucket(RetentionReport.build(eight, now), 7)
        assertFalse(under.measured)
        assertEquals("pas encore mesuré", under.display)
        assertTrue(enough.measured)
        assertEquals("8 réponses justes sur 8", enough.display)
    }

    @Test
    fun retainedCountsDistinctFactsProbedAtTheGapAndThoseWithASuccess() {
        val r =
            report(
                probe(0, 7.0f),
                probe(0, 30f, day = 60),
                probe(1, 7.0f, Verdict.WRONG),
                probe(2, 6.4f),
                probe(3, 6.5f),
                probe(3, 28f, Verdict.WRONG, day = 60),
                probe(4, 10f),
                probe(4, 11f, day = 60),
            )
        assertEquals(RetainedFigure(3, 4), r.retainedAt7)
        assertEquals(RetainedFigure(1, 2), r.retainedAt30)
    }

    @Test
    fun aFactWrongThenRightAtAGapIsHeldOnce() {
        val r = report(probe(0, 10f, Verdict.WRONG), probe(0, 12f, day = 60), probe(0, 14f, day = 70))
        assertEquals(RetainedFigure(1, 1), r.retainedAt7)
    }

    @Test
    fun retainedFigureReadsNotMeasuredUnderTheMinimumOfIdeas() {
        assertEquals("pas encore mesuré", RetainedFigure(3, 4).display)
        assertEquals("6 idées sur 8", RetainedFigure(6, 8).display)
    }

    @Test
    fun pointsCannotBuyRetentionSelfGradedAndPastedAttemptsChangeNothing() {
        val honest = (0 until 10).map { probe(it, if (it % 2 == 0) 8f else 31f, if (it < 6) Verdict.RIGHT else Verdict.WRONG) }
        val gaming = mutableListOf<FeedEvent>()
        for (i in 20 until 70) {
            gaming += Fx.event(i % 6, Fx.at(40, 0, i), evidence = EvidenceClass.SELF, gapDays = 10f, points = 30)
            gaming += Fx.event(i % 6, Fx.at(40, 1, i % 50), verdict = Verdict.REJECTED, gapDays = 31f, points = 40)
            gaming += Fx.event(i % 6, Fx.at(40, 2, i % 50), hintUsed = true, gapDays = 10f, points = 40)
            gaming += Fx.event(i % 6, Fx.at(40, 3, i % 50), kind = ItemKind.CLOZE, gapDays = 10f, points = 40)
            gaming += Fx.event(i % 6, Fx.at(40, 4, i % 50), verdict = Verdict.REJECTED, contested = true, gapDays = 10f, points = 40, confidence = Confidence.UNSURE)
            gaming += Fx.event(i % 6, Fx.at(40, 5, i % 50), freshness = Freshness.RELEARN, gapDays = 10f, points = 40)
        }
        assertEquals(RetentionReport.build(honest, now), RetentionReport.build(honest + gaming, now))
    }

    @Test
    fun aDeclinedAnswerAtAGapIsAFailedProbeAndMakesItsFactProbedNotHeld() {
        val r = report(Fx.event(0, Fx.at(1), verdict = Verdict.DECLINED, evidence = EvidenceClass.SELF, hintUsed = true, gapDays = 8f))
        assertEquals(RetentionBucket(7, 0, 1, false), bucket(r, 7))
        assertEquals(RetainedFigure(0, 1), r.retainedAt7)
    }

    @Test
    fun aRightAndAContestedWrongAtAGapOfEightDaysGiveOneRightOnTwo() {
        val r =
            report(
                Fx.event(0, Fx.at(1), gapDays = 8f),
                Fx.event(1, Fx.at(1, 0, 1), verdict = Verdict.WRONG, contested = true, gapDays = 8f),
            )
        assertEquals(RetentionBucket(7, 1, 2, false), bucket(r, 7))
        assertEquals(RetainedFigure(1, 2), r.retainedAt7)
    }

    @Test
    fun aContestedAnswerIsNeverASuccessEvenWhenItsVerdictSaysRight() {
        val r = report(Fx.event(0, Fx.at(1), contested = true, gapDays = 8f))
        assertEquals(RetentionBucket(7, 0, 1, false), bucket(r, 7))
        assertEquals(RetainedFigure(0, 1), r.retainedAt7)
    }

    @Test
    fun aRelearnRightTenMinutesAfterAMissIsNotInTheSameDayFigure() {
        val miss = Fx.event(0, Fx.at(1), verdict = Verdict.WRONG, gapDays = 0.5f)
        val relearn = Fx.event(0, Fx.at(1, 0, 10), freshness = Freshness.RELEARN, gapDays = 10f / 1440f)
        assertEquals(SameDayFigure(0, 1), report(miss, relearn).sameDay)
    }

    @Test
    fun aRelearnEventIsNeverAProbeWhateverItsVerdict() {
        for (verdict in listOf(Verdict.RIGHT, Verdict.PARTIAL, Verdict.WRONG, Verdict.DECLINED)) {
            val r = report(Fx.event(0, Fx.at(1), verdict = verdict, freshness = Freshness.RELEARN, gapDays = 8f))
            assertEquals("verdict $verdict", 0, r.buckets.sumOf { it.total } + r.sameDay.total)
        }
    }

    @Test
    fun aRejectedRowThatIsContestedIsNoProbe() {
        val correction = Fx.event(0, Fx.at(1), verdict = Verdict.REJECTED, contested = true, gapDays = 8f, itemKey = "contest:7")
        val r = report(correction)
        assertEquals(0, r.buckets.sumOf { it.total } + r.sameDay.total)
        assertEquals(RetainedFigure(0, 0), r.retainedAt7)
    }

    @Test
    fun aDeclinedAnswerStillNeedsAnUncuedKindAndAKnownGap() {
        val cued = Fx.event(0, Fx.at(1), verdict = Verdict.DECLINED, kind = ItemKind.CLOZE, gapDays = 8f)
        val first = Fx.event(1, Fx.at(1), verdict = Verdict.DECLINED, gapDays = null)
        val r = report(cued, first)
        assertEquals(0, r.buckets.sumOf { it.total } + r.sameDay.total)
    }
}
