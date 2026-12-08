package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.TranslationPhase
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.model.TranslationSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pause each time a document's cloud spending passes one more step, and what it leaves alone. */
@OptIn(ExperimentalCoroutinesApi::class)
class SpendingEngineTest {
    /** A model that takes a second to answer, as one does: requests that leave together are all in flight when the first answer comes. */
    private fun costing(usd: Double): ScriptedLlm {
        val llm = ScriptedLlm()
        llm.respond = { request, _ ->
            delay(1_000)
            ScriptedLlm.honest(request).copy(usage = ScriptedLlm.costing(usd))
        }
        return llm
    }

    private fun spent(llm: ScriptedLlm, perRequest: Double) = llm.requests.size * perRequest

    @Test
    fun `the work pauses at each step, keeps what is on screen, sends nothing more, and moves on one step when the person accepts`() = runTest {
        val llm = costing(1.1)
        val rig = rig(numberedDoc(80, sentences = 5), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        // Three requests carried the screen and the reading ahead: 3.30 dollars, past the first step (2).
        assertEquals(3, llm.requests.size)
        assertEquals(3.3, session.state.value.spentUsd, 1e-6)
        assertEquals(2.0, session.state.value.pauseAtUsd, 0.0)
        assertEquals(TranslationPhase.IDLE, session.state.value.phase)

        // The reader moves on: nothing is sent, the work says why, and what was translated stays.
        session.follow(40, 40)
        advanceUntilIdle()
        assertEquals(3, llm.requests.size)
        assertEquals(TranslationPhase.STOPPED, session.state.value.phase)
        assertEquals(TranslationProblem.SPENDING_PAUSE, session.state.value.problem)
        assertEquals(2.0, session.state.value.pauseAtUsd, 0.0)
        assertNotNull(session.state.value.view[0])
        assertNotNull(session.state.value.view[15])
        assertNull(session.state.value.view[40])

        // Carrying on accepts what is spent: the next pause is the step above it, 4 dollars.
        session.resume()
        advanceUntilIdle()
        assertNotNull(session.state.value.view[40])
        assertEquals(4.0, session.state.value.pauseAtUsd, 0.0)
        assertEquals(5, llm.requests.size)
        assertEquals(5.5, session.state.value.spentUsd, 1e-6)
        assertNull(session.state.value.problem)

        // Past 4 dollars now: the next screen pauses again, at 4, and accepting moves the pause to 6.
        session.follow(70, 70)
        advanceUntilIdle()
        assertEquals(5, llm.requests.size)
        assertEquals(TranslationProblem.SPENDING_PAUSE, session.state.value.problem)
        assertEquals(4.0, session.state.value.pauseAtUsd, 0.0)
        session.resume()
        advanceUntilIdle()
        assertEquals(6.0, session.state.value.pauseAtUsd, 0.0)
        assertEquals(7, llm.requests.size)
        assertNotNull(session.state.value.view[70])
        session.close()
    }

    @Test
    fun `a pause in the middle of the repairs stops them, gives up on nothing, and resuming asks again`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { request, n ->
            val honest = ScriptedLlm.honest(request).copy(usage = ScriptedLlm.costing(2.5))
            if (n == 0) honest.copy(text = honest.text.lines().filterNot { it.startsWith("⟦1.3⟧") || it.startsWith("⟦2.5⟧") }.joinToString("\n")) else honest
        }
        val rig = rig(numberedDoc(2, sentences = 6), llm)
        val session = rig.open()
        session.follow(0, 1)
        advanceUntilIdle()
        assertEquals("the repair is not sent: 2.5 dollars are spent", 1, llm.requests.size)
        assertEquals(TranslationProblem.SPENDING_PAUSE, session.state.value.problem)
        assertEquals(TranslationPhase.STOPPED, session.state.value.phase)
        assertNull("not given up on, only not asked for yet", session.state.value.view.failure(0))
        assertNull(session.state.value.view[0])
        session.resume()
        advanceUntilIdle()
        assertEquals("accepted at 2.5: the next pause is the next multiple of 2", 4.0, session.state.value.pauseAtUsd, 0.0)
        assertEquals(5.0, session.state.value.spentUsd, 1e-6)
        assertNull(session.state.value.problem)
        assertNotNull(session.state.value.view[0])
        assertNotNull(session.state.value.view[1])
        session.close()
    }

    @Test
    fun `what is spent and what was accepted are kept with the document, so that reopening it does not ask again`() = runTest {
        val dir = tempDir("spending")
        val rig = rig(numberedDoc(80, sentences = 5), costing(0.7), dir = dir)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle() // three requests, 2.10 dollars
        session.follow(40, 40)
        advanceUntilIdle()
        assertEquals(TranslationProblem.SPENDING_PAUSE, session.state.value.problem)
        session.resume() // accepted at 2.10: the next pause is at 4
        advanceUntilIdle()
        session.close()
        assertEquals(3.5, rig.translator.document("doc").first().spentUsd, 1e-6)

        // Another translator over the same directory, as after a restart: the same figures, and nothing is asked again.
        val llm2 = costing(0.3)
        val again = rig(numberedDoc(80, sentences = 5), llm2, dir = dir)
        assertEquals(3.5, again.translator.document("doc").first().spentUsd, 1e-6)
        val s2 = again.open()
        s2.follow(70, 70)
        advanceUntilIdle()
        assertNull("3.50 is under the pause at 4: no question", s2.state.value.problem)
        assertEquals(2, llm2.requests.size) // the first one alone, as after any restart, then the rest of the screen
        assertNotNull(s2.state.value.view[79])
        assertEquals(3.5 + 0.6, s2.state.value.spentUsd, 1e-6)
        s2.close()

        // 4.10 are spent now, past the pause at 4: the question comes once, before anything is sent.
        val llm3 = costing(0.7)
        val third = rig(numberedDoc(80, sentences = 5), llm3, dir = dir)
        val s3 = third.open()
        s3.follow(60, 60)
        advanceUntilIdle()
        assertEquals(TranslationProblem.SPENDING_PAUSE, s3.state.value.problem)
        assertEquals(4.0, s3.state.value.pauseAtUsd, 0.0)
        assertEquals(0, llm3.requests.size)
        s3.resume()
        advanceUntilIdle()
        assertEquals(6.0, s3.state.value.pauseAtUsd, 0.0)
        assertNotNull(s3.state.value.view[60])
        s3.close()
    }

    @Test
    fun `the step is the person's choice`() = runTest {
        val llm = costing(2.5)
        val rig = rig(numberedDoc(80, sentences = 5), llm, settings = FakeSettings(AppSettings(translation = TranslationSettings(spendingStepUsd = 5))))
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        // Three requests, 7.5 dollars: the first pause is at 5.
        assertEquals(3, llm.requests.size)
        assertEquals(5.0, session.state.value.pauseAtUsd, 0.0)
        session.follow(40, 40)
        advanceUntilIdle()
        assertEquals(TranslationProblem.SPENDING_PAUSE, session.state.value.problem)
        assertEquals(3, llm.requests.size)
        session.close()
    }

    @Test
    fun `a block asked for one by one waits for the person as well, and nothing is sent in the meantime`() = runTest {
        val llm = costing(2.5)
        val rig = rig(numberedDoc(20, sentences = 5), llm)
        val session = rig.open()
        session.translateBlock(0)
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)
        session.translateBlock(10)
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)
        assertEquals(TranslationProblem.SPENDING_PAUSE, session.state.value.problem)
        assertEquals(1, session.state.value.pendingBlocks)
        session.resume()
        advanceUntilIdle()
        assertNotNull(session.state.value.view[10])
        session.close()
    }

    @Test
    fun `the model on the phone costs nothing and is never paused`() = runTest {
        val llm = ScriptedLlm(cloudReady = false, localReady = true)
        val rig = rig(numberedDoc(40, sentences = 5), llm, settings = FakeSettings(AppSettings(translation = TranslationSettings(phoneOnly = true))))
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(0.0, session.state.value.spentUsd, 0.0)
        assertNull(session.state.value.problem)
        assertEquals(0.0, rig.translator.document("doc").first().spentUsd, 0.0)
        assertTrue(llm.localRequests.size >= 15)
        session.close()
    }

    @Test
    fun `a reply that carries no usage is estimated from the lengths of the texts`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { request, _ -> ScriptedLlm.honest(request).copy(usage = null) }
        val rig = rig(numberedDoc(3, sentences = 3), llm)
        val session = rig.open()
        session.follow(0, 2)
        advanceUntilIdle()
        // About 10,000 characters of prompt and 1,000 of answer at 2.5 characters to a token: a few cents, not zero.
        assertTrue("${session.state.value.spentUsd}", session.state.value.spentUsd in 0.01..0.1)
        session.close()
    }
}
