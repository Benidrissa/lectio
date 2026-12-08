package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.LlmDetail
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LookupRequest
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationException
import io.github.benidrissa.lectio.model.TranslationFailure
import io.github.benidrissa.lectio.model.TranslationPhase
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.model.TranslationSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What was paid for is kept: partial answers, blocks given up on, lookups. Nothing is asked twice for the same passage. */
@OptIn(ExperimentalCoroutinesApi::class)
class PaidWorkTest {
    private val direction = TranslationDirection.FR_TO_EN

    private fun segmentsOf(llm: ScriptedLlm, request: Int) = ScriptedLlm.segments(llm.requests[request].prompt)

    /** The reply of an honest model, without the lines for the sentences [dropped] of block 1 (1-based, as they are written in the reply). */
    private fun without(request: io.github.benidrissa.lectio.model.LlmRequest, vararg dropped: Int): LlmReply {
        val honest = ScriptedLlm.honest(request)
        return honest.copy(text = honest.text.lines().filterNot { l -> dropped.any { l.startsWith("⟦1.$it⟧") } }.joinToString("\n"))
    }

    private fun pending(dir: File) = File(File(File(dir, "doc"), "fr_to_en"), "pending")

    // ---- 4 and 6: accepted sentences are kept ---------------------------------------------------------------------------------------

    @Test
    fun `closing the session between a reply and its repair keeps what was accepted, and the next session asks only for the rest`() = runTest {
        val dir = tempDir("partial")
        val llm = ScriptedLlm()
        lateinit var first: TranslationSession
        llm.respond = { request, n ->
            if (n == 0) {
                // The screen goes off while the answer is being checked: the repair is never sent.
                first.close()
                without(request, 3, 5)
            } else {
                ScriptedLlm.honest(request)
            }
        }
        val rig = rig(numberedDoc(1, sentences = 6), llm, dir = dir)
        first = rig.open()
        first.follow(0, 0)
        advanceUntilIdle()
        assertEquals("the repair was not sent: the session was closed", 1, llm.requests.size)
        assertTrue(pending(dir).isDirectory)

        // A new translator over the same directory, as after the screen came back (or the process died).
        val llm2 = ScriptedLlm()
        val again = rig(numberedDoc(1, sentences = 6), llm2, dir = dir)
        val second = again.open()
        second.follow(0, 0)
        advanceUntilIdle()
        assertEquals(1, llm2.requests.size)
        assertEquals("only the sentences that are missing are asked for", listOf(3, 5), segmentsOf(llm2, 0).map { it.second })
        val view = second.state.value.view[0]!!
        assertEquals(Corpus.paragraph(1, 6, french = false).split(Regex("(?<=\\.) ")).size, view.sentenceMap.size)
        assertEquals(Corpus.paragraph(1, 6, french = false), view.text)
        assertTrue(view.flags.isEmpty())
        // Finished: nothing is left to ask for, and the pending file is gone.
        assertFalse(pending(dir).listFiles().orEmpty().any { it.name.endsWith(".json") })
        second.close()
    }

    @Test
    fun `a repair interrupted by the network does not pay again for the sentences already accepted`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { request, n ->
            when (n) {
                0 -> without(request, 3, 5)
                // The first repair and its three waits fail: the work parks, then goes on by itself.
                in 1..4 -> throw LlmException(LlmFailure.NETWORK, "offline")
                else -> ScriptedLlm.honest(request)
            }
        }
        val rig = rig(numberedDoc(1, sentences = 6), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertNotNull(session.state.value.view[0])
        val later = llm.requests.drop(1)
        assertTrue(later.isNotEmpty())
        for (i in 1 until llm.requests.size) {
            val sent = segmentsOf(llm, i).map { it.second }
            assertTrue("request $i asks for sentences already accepted: $sent", sent.all { it == 3 || it == 5 })
        }
        session.close()
    }

    // ---- 9: a block given up on is not asked for again by itself ------------------------------------------------------------------

    @Test
    fun `a block that failed its checks is not sent again by a new session, only when the person asks`() = runTest {
        val dir = tempDir("failed")
        val llm = ScriptedLlm()
        // The model returns the French as it is: every attempt fails (language, echo).
        llm.respond = { request, _ -> ScriptedLlm.honest(request) { it } }
        val rig = rig(numberedDoc(1, sentences = 3), llm, dir = dir)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        val paid = llm.requests.size
        assertTrue("the ladder was climbed: $paid", paid >= 2)
        assertEquals(TranslationFailure.CHECKS_FAILED, session.state.value.view.failure(0))
        session.close()

        // The screen comes back: a new session, even a new process. Nothing is sent, and the block still says it failed.
        val llm2 = ScriptedLlm()
        llm2.respond = { request, _ -> ScriptedLlm.honest(request) }
        val again = rig(numberedDoc(1, sentences = 3), llm2, dir = dir)
        val second = again.open()
        second.follow(0, 0)
        advanceUntilIdle()
        assertEquals("a failed block is not asked for again by itself", 0, llm2.requests.size)
        assertEquals(TranslationFailure.CHECKS_FAILED, second.state.value.view.failure(0))
        assertNull(second.state.value.view[0])

        // The person asks (« Réessayer »): one careful request, and the answer replaces the failure.
        second.retranslate(0)
        advanceUntilIdle()
        assertEquals(1, llm2.requests.size)
        assertNotNull(second.state.value.view[0])
        assertNull(second.state.value.view.failure(0))
        second.close()

        // And it is stored: a third session finds the translation.
        val llm3 = ScriptedLlm()
        val third = rig(numberedDoc(1, sentences = 3), llm3, dir = dir).open()
        third.follow(0, 0)
        advanceUntilIdle()
        assertEquals(0, llm3.requests.size)
        assertNotNull(third.state.value.view[0])
        assertNull(third.state.value.view.failure(0))
        third.close()
    }

    @Test
    fun `a block that was refused is remembered as refused`() = runTest {
        val dir = tempDir("refused")
        val llm = ScriptedLlm()
        llm.respond = { _, _ -> throw LlmException(LlmFailure.OTHER, "refused", detail = LlmDetail.REFUSED) }
        val rig = rig(numberedDoc(1, sentences = 1), llm, dir = dir)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(TranslationFailure.REFUSED, session.state.value.view.failure(0))
        session.close()
        val llm2 = ScriptedLlm()
        val second = rig(numberedDoc(1, sentences = 1), llm2, dir = dir).open()
        second.follow(0, 0)
        advanceUntilIdle()
        assertEquals(0, llm2.requests.size)
        assertEquals(TranslationFailure.REFUSED, second.state.value.view.failure(0))
        second.close()
    }

    @Test
    fun `a mark of failure does not apply to a block whose text changed`() = runTest {
        val dir = tempDir("changed")
        val llm = ScriptedLlm()
        llm.respond = { request, _ -> ScriptedLlm.honest(request) { it } }
        val session = rig(numberedDoc(1, sentences = 3), llm, dir = dir).open()
        session.follow(0, 0)
        advanceUntilIdle()
        session.close()
        val llm2 = ScriptedLlm()
        val other = rig(frDoc(para(Corpus.paragraph(50, 3))), llm2, dir = dir).open()
        other.follow(0, 0)
        advanceUntilIdle()
        assertTrue(llm2.requests.isNotEmpty())
        assertNotNull(other.state.value.view[0])
        other.close()
    }

    @Test
    fun `a damaged pending file is set aside, and the block is asked for again`() = runTest {
        val dir = tempDir("damaged")
        val llm = ScriptedLlm()
        llm.respond = { request, _ -> ScriptedLlm.honest(request) { it } }
        val session = rig(numberedDoc(1, sentences = 3), llm, dir = dir).open()
        session.follow(0, 0)
        advanceUntilIdle()
        session.close()
        val files = pending(dir).listFiles().orEmpty().filter { it.name.endsWith(".json") }
        assertTrue(files.isNotEmpty())
        files.forEach { it.writeText("{ not json") }
        val llm3 = ScriptedLlm()
        val third = rig(numberedDoc(1, sentences = 3), llm3, dir = dir).open()
        third.follow(0, 0)
        advanceUntilIdle()
        assertTrue(llm3.requests.isNotEmpty())
        assertNotNull(third.state.value.view[0])
        third.close()
    }

    @Test
    fun `clearing the translations clears what was kept of the unfinished work and of the failures`() = runTest {
        val dir = tempDir("clear")
        val llm = ScriptedLlm()
        llm.respond = { request, _ -> ScriptedLlm.honest(request) { it } }
        val rig = rig(numberedDoc(1, sentences = 3), llm, dir = dir)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        session.close()
        assertTrue(rig.translator.storedBytes() > 0)
        rig.translator.clear(null)
        assertEquals("what the document remembers of itself (its state) is not a stored translation", 0L, rig.translator.storedBytes())
        val llm2 = ScriptedLlm()
        val second = rig(numberedDoc(1, sentences = 3), llm2, dir = dir).open()
        second.follow(0, 0)
        advanceUntilIdle()
        assertTrue("cleared: asked for again", llm2.requests.isNotEmpty())
        second.close()
    }

    // ---- 5: a block to retranslate is not re-sent without end -------------------------------------------------------------------

    @Test
    fun `a retranslation whose task dies on an unexpected exception is not sent again and again`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { request, n ->
            if (n == 0) {
                ScriptedLlm.honest(request)
            } else {
                // Paced, so that a request sent without end shows as many requests over a minute, not as a hang.
                delay(10_000)
                throw IllegalStateException("unexpected")
            }
        }
        val rig = rig(numberedDoc(1, sentences = 3), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertNotNull(session.state.value.view[0])
        session.retranslate(0)
        advanceTimeBy(60_000)
        assertEquals("one request for the translation, one for the retranslation, and no more", 2, llm.requests.size)
        assertNotNull("the old translation stays", session.state.value.view[0])
        session.close()
    }

    // ---- 2: a timeout is the network's, not the size's -------------------------------------------------------------------------------

    @Test
    fun `a timeout waits and retries, then says the network is down, and does not cut the request in halves`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { _, _ -> throw LlmException(LlmFailure.NETWORK, "timeout", detail = LlmDetail.TIMEOUT) }
        val rig = rig(numberedDoc(4, sentences = 4), llm)
        val session = rig.open()
        session.follow(0, 3)
        advanceTimeBy(700)
        assertEquals(TranslationPhase.WAITING, session.state.value.phase)
        assertEquals(TranslationProblem.OFFLINE, session.state.value.problem)
        advanceUntilIdle()
        assertEquals(TranslationPhase.STOPPED, session.state.value.phase)
        assertEquals(TranslationProblem.OFFLINE, session.state.value.problem)
        // The same request every time: one attempt and its three waits, then the cooldowns (2): bounded, and never a smaller request.
        val sizes = llm.requests.map { ScriptedLlm.segments(it.prompt).size }.toSet()
        assertEquals("the request was never halved: $sizes", 1, sizes.size)
        assertTrue("${llm.requests.size} requests", llm.requests.size <= 12)
        for (b in 0..3) assertNull("no block is given up on", session.state.value.view.failure(b))
        session.close()
    }

    @Test
    fun `an answer cut short for length is still halved`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { request, _ ->
            if (ScriptedLlm.segments(request.prompt).size > 4) throw LlmException(LlmFailure.OTHER, "cut", detail = LlmDetail.TRUNCATED) else ScriptedLlm.honest(request)
        }
        val rig = rig(numberedDoc(1, sentences = 8), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertNotNull(session.state.value.view[0])
        assertTrue(llm.requests.size >= 3)
        session.close()
    }

    // ---- 23, 26, 27: word lookups ---------------------------------------------------------------------------------------------------

    private fun lookup(word: String = "sensible", sentence: String = "Le seuil est sensible.", id: String? = "doc") = LookupRequest(direction, word, sentence, documentId = id)

    private val meaning = "TRANSLATION: sensitive\nSENSE: qui réagit facilement."

    @Test
    fun `the same long press is answered again from memory, without a request and without a cost`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { _, _ -> LlmReply(meaning, AiEngineKind.CLOUD, "claude-opus-5-5", usage = ScriptedLlm.costing(0.1)) }
        val rig = rig(numberedDoc(1), llm)
        val a = rig.translator.lookup(lookup()).getOrThrow()
        val b = rig.translator.lookup(lookup()).getOrThrow()
        assertEquals(a, b)
        assertEquals(1, llm.requests.size)
        assertEquals(0.1, rig.translator.document("doc").first().spentUsd, 1e-6)
        // Another word, another sentence, another direction: another question.
        rig.translator.lookup(lookup("seuil")).getOrThrow()
        rig.translator.lookup(lookup(sentence = "Le seuil est sensible, dit-il.")).getOrThrow()
        rig.translator.lookup(LookupRequest(TranslationDirection.EN_TO_FR, "sensible", "Le seuil est sensible.", documentId = "doc")).getOrThrow()
        assertEquals(4, llm.requests.size)
    }

    @Test
    fun `a lookup in flight finishes when the caller leaves, and its answer and its cost are kept`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { _, _ ->
            delay(1_000)
            LlmReply(meaning, AiEngineKind.CLOUD, "claude-opus-5-5", usage = ScriptedLlm.costing(0.1))
        }
        val rig = rig(numberedDoc(1), llm)
        val caller = launch { rig.translator.lookup(lookup()) }
        advanceTimeBy(200)
        assertEquals(1, llm.requests.size)
        caller.cancel() // the person turned the phone, or left the screen
        advanceUntilIdle()
        assertEquals("paid, and its cost is counted", 0.1, rig.translator.document("doc").first().spentUsd, 1e-6)
        // The caller who comes back finds the answer: no second request.
        assertEquals("sensitive", rig.translator.lookup(lookup()).getOrThrow().translation)
        assertEquals(1, llm.requests.size)
    }

    @Test
    fun `two lookups of the same thing at once are one request`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { _, _ ->
            delay(1_000)
            LlmReply(meaning, AiEngineKind.CLOUD, "claude-opus-5-5", usage = ScriptedLlm.costing(0.1))
        }
        val rig = rig(numberedDoc(1), llm)
        val first = launch { rig.translator.lookup(lookup()) }
        val second = launch { rig.translator.lookup(lookup()) }
        advanceUntilIdle()
        first.join()
        second.join()
        assertEquals(1, llm.requests.size)
        assertEquals(0.1, rig.translator.document("doc").first().spentUsd, 1e-6)
    }

    @Test
    fun `a failed lookup is not remembered`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { _, n -> if (n == 0) throw LlmException(LlmFailure.NETWORK, "offline") else LlmReply(meaning, AiEngineKind.CLOUD, "m") }
        val rig = rig(numberedDoc(1), llm)
        assertEquals(TranslationProblem.OFFLINE, (rig.translator.lookup(lookup()).exceptionOrNull() as TranslationException).problem)
        assertEquals("sensitive", rig.translator.lookup(lookup()).getOrThrow().translation)
        assertEquals(2, llm.requests.size)
    }

    @Test
    fun `a new lookup is not sent while the spending stands at a pause the person has not accepted, but one in memory is`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { request, _ ->
            if (request.prompt.contains("seuil")) LlmReply(meaning, AiEngineKind.CLOUD, "claude-opus-5-5", usage = ScriptedLlm.costing(2.5)) else ScriptedLlm.honest(request)
        }
        val rig = rig(numberedDoc(1), llm)
        // The first lookup costs 2.5 dollars: the document stands at the pause of 2 (the default step).
        rig.translator.lookup(lookup("seuil")).getOrThrow()
        assertEquals(1, llm.requests.size)
        val paused = rig.translator.lookup(lookup("autre", "Un autre mot."))
        assertEquals(TranslationProblem.SPENDING_PAUSE, (paused.exceptionOrNull() as TranslationException).problem)
        assertEquals("nothing was sent", 1, llm.requests.size)
        // What is in memory is answered, whatever the spending.
        assertEquals("sensitive", rig.translator.lookup(lookup("seuil")).getOrThrow().translation)
        assertEquals(1, llm.requests.size)
        // The person accepts (resume on a session), and lookups go on.
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(TranslationProblem.SPENDING_PAUSE, session.state.value.problem)
        session.resume()
        advanceUntilIdle()
        llm.respond = { _, _ -> LlmReply(meaning, AiEngineKind.CLOUD, "claude-opus-5-5") }
        assertTrue(rig.translator.lookup(lookup("autre", "Un autre mot.")).isSuccess)
        session.close()
    }

    @Test
    fun `a lookup on the phone is not stopped by the spending pause, and a lookup without a document is not counted`() = runTest {
        val llm = ScriptedLlm(cloudReady = false, localReady = true)
        llm.respond = { _, _ -> LlmReply(meaning, AiEngineKind.LOCAL_MODEL, "gemma-4-e2b") }
        val rig = rig(numberedDoc(1), llm)
        assertTrue(rig.translator.lookup(lookup()).isSuccess)
        assertTrue(rig.translator.lookup(lookup(id = null, word = "autre")).isSuccess)
        assertEquals(0.0, rig.translator.document("doc").first().spentUsd, 0.0)
    }

    @Test
    fun `clearing the translations also forgets the meanings in memory`() = runTest {
        val llm = ScriptedLlm()
        val rig = rig(numberedDoc(1), llm)
        llm.respond = { _, _ -> LlmReply(meaning, AiEngineKind.CLOUD, "m") }
        rig.translator.lookup(lookup()).getOrThrow()
        rig.translator.clear(null)
        rig.translator.lookup(lookup()).getOrThrow()
        assertEquals(2, llm.requests.size)
    }

    // ---- 24: a term set in the listing font is not translated ---------------------------------------------------------------------------

    @Test
    fun `a term set in the listing font is kept as it is`() {
        val term = io.github.benidrissa.lectio.model.Block(0, BlockKind.PARAGRAPH, "select", listOf(0), spans = listOf(io.github.benidrissa.lectio.model.TextSpan(0, 6, io.github.benidrissa.lectio.model.SpanKind.CODE)))
        assertTrue(Planner.isKept(term, direction))
        val word = term.copy(spans = emptyList())
        assertFalse(Planner.isKept(word, direction))
        // A sentence of which only one word is code is translated.
        val sentence = io.github.benidrissa.lectio.model.Block(1, BlockKind.PARAGRAPH, "Appelez select avant de fermer.", listOf(0), spans = listOf(io.github.benidrissa.lectio.model.TextSpan(8, 14, io.github.benidrissa.lectio.model.SpanKind.CODE)))
        assertFalse(Planner.isKept(sentence, direction))
    }
}
