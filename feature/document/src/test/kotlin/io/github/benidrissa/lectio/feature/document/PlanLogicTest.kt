package io.github.benidrissa.lectio.feature.document

import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.Technique
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanLogicTest {
    @Test
    fun `the slider has four stops and any saved value lands on the nearest`() {
        assertEquals(listOf(5, 15, 30, 60), TimeStops)
        assertEquals(5, nearestTimeStop(0))
        assertEquals(5, nearestTimeStop(5))
        assertEquals(15, nearestTimeStop(14))
        assertEquals(15, nearestTimeStop(20))
        assertEquals(30, nearestTimeStop(26))
        assertEquals(60, nearestTimeStop(50))
        assertEquals(60, nearestTimeStop(90))
        assertEquals("a tie goes to the shorter time", 5, nearestTimeStop(10))
    }

    @Test
    fun `reviews without pre-questions are dropped, since the cards come from verified questions`() {
        val reviewsOnly = ReadingPlan(spacedReviews = true)
        assertFalse(reviewsOnly.consistent().spacedReviews)
        val both = ReadingPlan(prequestions = true, spacedReviews = true)
        assertEquals(both, both.consistent())
    }

    @Test
    fun `switching pre-questions off switches reviews off, and reviews cannot be switched on without them`() {
        val routine = ReadingPlan(prequestions = true, recall = true, spacedReviews = true)
        val withoutQuestions = routine.withPrequestions(false)
        assertFalse(withoutQuestions.prequestions)
        assertFalse(withoutQuestions.spacedReviews)
        assertTrue("the rest is kept", withoutQuestions.recall)

        assertFalse(ReadingPlan().withSpacedReviews(true).spacedReviews)
        assertTrue(ReadingPlan(prequestions = true).withSpacedReviews(true).spacedReviews)
        assertTrue(ReadingPlan().withPrequestions(true).prequestions)
    }

    @Test
    fun `each edit changes only its own part`() {
        val plan = ReadingPlan()
        assertEquals(ReadingMode.SKIM, plan.withReading(ReadingMode.SKIM).reading)
        assertTrue(plan.withRecall(true).recall)
        assertTrue(plan.withListen(true).listen)
        assertEquals(plan, plan.withRecall(true).withRecall(false))
    }

    @Test
    fun `the badges show the routine first when the plan is one, then every technique`() {
        val routine = ReadingPlan(prequestions = true, reading = ReadingMode.SKIM, recall = true, spacedReviews = true, listen = true)
        assertEquals(
            listOf(Technique.FULL_ROUTINE, Technique.PREQUESTIONS, Technique.SKIM, Technique.RECALL, Technique.SPACED_REVIEW, Technique.LISTENING),
            routine.badgeTechniques(),
        )
        assertEquals(listOf(Technique.SKIM), ReadingPlan(reading = ReadingMode.SKIM).badgeTechniques())
        assertTrue(ReadingPlan().badgeTechniques().isEmpty())
    }
}
