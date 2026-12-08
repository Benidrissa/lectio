package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LlmUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpendingTest {
    @Test
    fun `the next pause is the next multiple of the step above what was accepted`() {
        assertEquals(2.0, Spending.pauseAt(0.0, 2), 1e-9)
        assertEquals(4.0, Spending.pauseAt(2.0, 2), 1e-9)
        assertEquals(4.0, Spending.pauseAt(2.31, 2), 1e-9)
        assertEquals(6.0, Spending.pauseAt(4.5, 2), 1e-9)
        assertEquals(1.0, Spending.pauseAt(0.0, 1), 1e-9)
        assertEquals(5.0, Spending.pauseAt(0.0, 5), 1e-9)
        assertEquals(20.0, Spending.pauseAt(19.99, 20), 1e-9)
        assertEquals(40.0, Spending.pauseAt(20.0, 20), 1e-9)
        // A step that makes no sense is one dollar.
        assertEquals(1.0, Spending.pauseAt(0.0, 0), 1e-9)
    }

    @Test
    fun `the work pauses when the spending reaches the next pause, not before`() {
        assertFalse(Spending.mustPause(1.99, 0.0, 2))
        assertTrue(Spending.mustPause(2.0, 0.0, 2))
        assertTrue(Spending.mustPause(2.31, 0.0, 2))
        // Accepted at 2.31: the next pause is at 4, not at 4.31.
        assertFalse(Spending.mustPause(3.99, 2.31, 2))
        assertTrue(Spending.mustPause(4.0, 2.31, 2))
        // Passing two steps at once is one pause; accepting moves to the step above what is spent.
        assertTrue(Spending.mustPause(4.5, 2.0, 2))
        assertFalse(Spending.mustPause(4.5, 4.5, 2))
        assertTrue(Spending.mustPause(6.0, 4.5, 2))
        // The person lowers the step from 2 to 1 after accepting at 2.31 with 2.5 spent: the next pause is at 3.
        assertFalse(Spending.mustPause(2.5, 2.31, 1))
        assertTrue(Spending.mustPause(3.0, 2.31, 1))
    }

    @Test
    fun `usage is priced from the table of the model, cache and thinking included`() {
        // 1,000 fresh input tokens, 500 written to the cache, 2,000 read from it, 1,500 output tokens (thinking included).
        val usage = LlmUsage(inputTokens = 1_000, outputTokens = 1_500, thinkingTokens = 400, cacheReadTokens = 2_000, cacheWriteTokens = 500)
        val expected = (1_000 * 4.0 + 500 * 5.0 + 2_000 * 0.20 + 1_500 * 20.0) / 1_000_000
        assertEquals(expected, Pricing.usd(usage, "claude-opus-5-5"), 1e-12)
        assertEquals(0.0369, Pricing.usd(usage, "claude-opus-5-5"), 1e-9)
        // The model that answered a refused request runs again on is the dearer one.
        assertEquals((1_000 * 8.0 + 500 * 10.0 + 2_000 * 0.20 + 1_500 * 40.0) / 1_000_000, Pricing.usd(usage, "claude-fable-5-2"), 1e-12)
        // A model the table does not know is priced as the dearest, so that the guard never under-counts.
        assertEquals(Pricing.usd(usage, "claude-fable-5-2"), Pricing.usd(usage, "claude-unknown-9"), 1e-12)
        assertEquals("2026-12-07", Pricing.READ_ON)
    }

    @Test
    fun `a cloud reply without usage is estimated from the lengths of the texts, and the phone costs nothing`() {
        val request = LlmRequest(system = "s".repeat(2_500), prompt = "p".repeat(2_500))
        val reply = LlmReply("t".repeat(1_250), AiEngineKind.CLOUD, "claude-opus-5-5")
        // 5,000 characters of input and 1,250 of output at 2.5 characters to a token: 2,000 and 500 tokens.
        assertEquals((2_000 * 4.0 + 500 * 20.0) / 1_000_000, Pricing.cost(request, reply), 1e-12)
        assertEquals(0.0, Pricing.cost(request, reply.copy(engine = AiEngineKind.LOCAL_MODEL, model = "gemma-4-e2b")), 0.0)
        assertEquals(Pricing.usd(LlmUsage(10, 20), "claude-opus-5-5"), Pricing.cost(request, reply.copy(usage = LlmUsage(10, 20))), 1e-12)
    }
}
