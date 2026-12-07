package io.github.benidrissa.lectio.app

import io.github.benidrissa.lectio.app.navigation.SessionFlow
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.SessionStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The pure rule of the session flow, for the three plans of the brief and the edges. */
class SessionFlowTest {
    private val skimOnly = ReadingPlan(reading = ReadingMode.SKIM)
    private val questionsAndReading = ReadingPlan(prequestions = true, spacedReviews = true)
    private val fullRoutine = ReadingPlan(prequestions = true, reading = ReadingMode.SKIM_THEN_TARGETED, recall = true, spacedReviews = true)

    private fun walk(plan: ReadingPlan?): List<SessionStep> {
        val steps = mutableListOf(SessionFlow.firstStep(plan))
        while (true) steps += SessionFlow.next(plan, steps.last()) ?: break
        return steps
    }

    @Test
    fun `a skim alone goes to the reading, then the wrap-up`() {
        assertEquals(listOf(SessionStep.READING, SessionStep.WRAP_UP), walk(skimOnly))
    }

    @Test
    fun `pre-questions and reading go through the questions first, without a recall`() {
        assertEquals(listOf(SessionStep.PREQUESTIONS, SessionStep.READING, SessionStep.WRAP_UP), walk(questionsAndReading))
    }

    @Test
    fun `the full routine goes through every step`() {
        assertEquals(
            listOf(SessionStep.PREQUESTIONS, SessionStep.READING, SessionStep.RECALL, SessionStep.WRAP_UP),
            walk(fullRoutine),
        )
    }

    @Test
    fun `plain reading is the reading and the wrap-up`() {
        assertEquals(listOf(SessionStep.READING, SessionStep.WRAP_UP), walk(ReadingPlan()))
    }

    @Test
    fun `a session whose plan is gone still starts at the reading`() {
        assertEquals(SessionStep.READING, SessionFlow.firstStep(null))
        assertNull(SessionFlow.next(null, SessionStep.READING))
    }

    @Test
    fun `a step that the plan does not have has no next step`() {
        assertNull(SessionFlow.next(skimOnly, SessionStep.RECALL))
    }
}
