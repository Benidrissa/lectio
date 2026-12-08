package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.LlmDetail
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LookupRequest
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.TranslatedOrigin
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationFlag
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.model.TranslationSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

/** Defects that were once in the engine, one test for each: paying twice, work that outlives a pause, answers that overlap. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReviewFixesTest {
    private val direction = TranslationDirection.FR_TO_EN

    /** A model that takes a second to answer, so that requests overlap. */
    private fun slow(usd: Double? = null): ScriptedLlm {
        val llm = ScriptedLlm()
        llm.respond = { request, _ ->
            delay(1_000)
            val reply = ScriptedLlm.honest(request)
            if (usd != null) reply.copy(usage = ScriptedLlm.costing(usd)) else reply
        }
        return llm
    }

    private fun stateFile(dir: File, id: String = "doc") = File(File(dir, id), "state.json")

    // ---- one request for a block, whatever the sessions ------------------------------------------------------------------------

    @Test
    fun `a session closed with a request in flight, then a new one on the same text, pay once`() = runTest {
        val llm = slow()
        val rig = rig(numberedDoc(2, sentences = 3), llm)
        val first = rig.open()
        first.follow(0, 1)
        advanceTimeBy(700) // settled at 500: the request is on its way (answer at 1500)
        assertEquals(1, llm.requests.size)
        first.close()
        val second = rig.open()
        second.follow(0, 1)
        advanceUntilIdle()
        assertEquals("the new session waited for the answer already paid for", 1, llm.requests.size)
        assertNotNull(second.state.value.view[0])
        assertNotNull(second.state.value.view[1])
        // And what it paid is counted once.
        assertTrue(rig.translator.document("doc").first().spentUsd > 0)
        second.close()
    }

    @Test
    fun `two sessions open at once on one document and direction send the same blocks once`() = runTest {
        val llm = slow()
        val rig = rig(numberedDoc(2, sentences = 3), llm)
        val a = rig.open()
        val b = rig.open()
        a.follow(0, 1)
        advanceTimeBy(600)
        b.follow(0, 1)
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)
        assertNotNull(a.state.value.view[1])
        assertNotNull(b.state.value.view[1])
        a.close()
        b.close()
    }

    @Test
    fun `when the request of the other session fails, this one asks for the blocks itself`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { request, n ->
            delay(1_000)
            if (n == 0) throw LlmException(LlmFailure.UNAUTHORIZED) else ScriptedLlm.honest(request)
        }
        val rig = rig(numberedDoc(1, sentences = 3), llm)
        val a = rig.open()
        a.follow(0, 0)
        advanceTimeBy(700)
        a.close()
        val b = rig.open()
        b.follow(0, 0)
        advanceUntilIdle()
        assertEquals(2, llm.requests.size)
        assertNotNull(b.state.value.view[0])
        b.close()
    }

    // ---- rest, and a place the reader has left ----------------------------------------------------------------------------------

    @Test
    fun `rest drops what is not sent yet, sends nothing more, and the same window is taken up again by the next follow`() = runTest {
        val llm = ScriptedLlm()
        val rig = rig(numberedDoc(3, sentences = 3), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceTimeBy(300)
        session.rest() // before the screen has stayed long enough
        advanceUntilIdle()
        assertEquals(0, llm.requests.size)
        session.follow(0, 0)
        advanceUntilIdle()
        assertTrue(llm.requests.isNotEmpty())
        assertNotNull(session.state.value.view[0])
        session.close()
    }

    @Test
    fun `rest keeps the answer of a request already sent, and starts no other`() = runTest {
        val llm = slow()
        val rig = rig(numberedDoc(40, sentences = 5), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceTimeBy(700)
        assertEquals(1, llm.requests.size)
        session.rest()
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)
        assertNotNull(session.state.value.view[0])
        session.close()
    }

    @Test
    fun `a reader who flings to another place does not pay for the next batch of the place they left`() = runTest {
        val llm = slow()
        val rig = rig(numberedDoc(80, sentences = 3), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceTimeBy(700) // the first request (blocks 0 to 5) is on its way until 1500
        assertEquals(1, llm.requests.size)
        session.follow(60, 60) // the answer comes at 1500, the new place settles at 1700
        advanceUntilIdle()
        assertTrue(llm.requests.size >= 2)
        assertTrue("the second request is for the new place", llm.requests[1].prompt.contains(Corpus.fr(60 * 3 + 1)))
        assertTrue(llm.requests.drop(1).none { it.prompt.contains(Corpus.fr(10 * 3 + 1)) })
        session.close()
    }

    // ---- the engine is the person's choice ---------------------------------------------------------------------------------------

    @Test
    fun `without a key the phone translates by itself when a model is installed`() = runTest {
        val llm = ScriptedLlm(cloudReady = false, localReady = true)
        val rig = rig(numberedDoc(2, sentences = 3), llm)
        val session = rig.open()
        session.follow(0, 1)
        advanceUntilIdle()
        assertEquals(2, llm.localRequests.size)
        assertEquals(0, llm.cloudRequests.size)
        assertNull(session.state.value.problem)
        assertEquals(AiEngineKind.LOCAL_MODEL, session.state.value.engine)
        assertNotNull(session.state.value.view[1])
        session.close()
    }

    // ---- money -------------------------------------------------------------------------------------------------------------------

    @Test
    fun `a refused or truncated answer that the service billed is added to the spending`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { _, _ -> throw LlmException(LlmFailure.OTHER, "cut", detail = LlmDetail.TRUNCATED, usage = ScriptedLlm.costing(0.3)) }
        val rig = rig(frDoc(para("Le résultat de la mesure numéro 1 est connu dans la ville et pour le groupe.")), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(0.3, session.state.value.spentUsd, 1e-6)
        assertEquals(0.3, rig.translator.document("doc").first().spentUsd, 1e-6)
        session.close()
    }

    @Test
    fun `an empty answer is counted, and the second attempt is not sent once the spending step is reached`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { _, _ -> throw LlmException(LlmFailure.OTHER, "empty", detail = LlmDetail.EMPTY, usage = ScriptedLlm.costing(2.5)) }
        val rig = rig(frDoc(para("Le résultat de la mesure numéro 1 est connu dans la ville et pour le groupe.")), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)
        assertEquals(2.5, session.state.value.spentUsd, 1e-6)
        assertEquals(TranslationProblem.SPENDING_PAUSE, session.state.value.problem)
        session.close()
    }

    @Test
    fun `a word looked up in a document is added to its spending, and one without a document is not`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { _, _ -> LlmReply("TRANSLATION: sensitive\nSENSE: réagit\n", AiEngineKind.CLOUD, "claude-opus-5-5", usage = ScriptedLlm.costing(0.05)) }
        val rig = rig(numberedDoc(1), llm)
        rig.translator.lookup(LookupRequest(direction, "sensible", "Le seuil est sensible.", documentId = "doc")).getOrThrow()
        assertEquals(0.05, rig.translator.document("doc").first().spentUsd, 1e-6)
        rig.translator.lookup(LookupRequest(direction, "sensible", "Le seuil est sensible.")).getOrThrow()
        rig.translator.lookup(LookupRequest(direction, "sensible", "Le seuil est sensible.", documentId = "elsewhere")).getOrThrow()
        assertEquals(0.05, rig.translator.document("doc").first().spentUsd, 1e-6)
        // The session of the document sees it in its own figure.
        val session = rig.open()
        advanceUntilIdle()
        assertEquals(0.05, session.state.value.spentUsd, 1e-6)
        session.close()
    }

    @Test
    fun `a request is not sent beside those in flight when they may already carry the spending to its step`() = runTest {
        val dir = tempDir("reserve")
        File(dir, "doc").mkdirs()
        stateFile(dir).writeText("""{"spentUsd":0.97}""")
        val tight = slow(0.001)
        val rigTight = rig(numberedDoc(80, sentences = 5), tight, dir = dir, settings = FakeSettings(AppSettings(translation = TranslationSettings(spendingStepUsd = 1))))
        val s1 = rigTight.open()
        s1.follow(0, 0)
        advanceUntilIdle()
        assertEquals("one request at a time near the step", 1, tight.maxInFlight)
        s1.close()

        val free = slow(0.001)
        val rigFree = rig(numberedDoc(80, sentences = 5), free, settings = FakeSettings(AppSettings(translation = TranslationSettings(spendingStepUsd = 1))))
        val s2 = rigFree.open()
        s2.follow(0, 0)
        advanceUntilIdle()
        assertTrue("far from the step they go together", free.maxInFlight >= 2)
        s2.close()
    }

    @Test
    fun `one block of thousands of words is sent in requests and the spending pause is asked between them`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { request, _ -> ScriptedLlm.honest(request).copy(usage = ScriptedLlm.costing(0.6)) }
        val settings = FakeSettings(AppSettings(translation = TranslationSettings(spendingStepUsd = 1)))
        val rig = rig(frDoc(para(Corpus.paragraph(1, 200))), llm, settings = settings)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(2, llm.requests.size)
        assertEquals(TranslationProblem.SPENDING_PAUSE, session.state.value.problem)
        session.close()
    }

    @Test
    fun `a spending file that was restored with nonsense is read as a sane one`() = runTest {
        val dir = tempDir("insane")
        File(dir, "doc").mkdirs()
        stateFile(dir).writeText("""{"spentUsd":-1000000000.0,"acceptedUsd":5000.0}""")
        val rig = rig(numberedDoc(1), dir = dir)
        assertEquals(0.0, rig.translator.document("doc").first().spentUsd, 0.0)
        val session = rig.open()
        advanceUntilIdle()
        assertEquals(2.0, session.state.value.pauseAtUsd, 0.0)
        session.close()
    }

    // ---- the checks of the answers --------------------------------------------------------------------------------------------

    @Test
    fun `a sentence fused the first time and answered apart the second is never carried twice`() = runTest {
        val llm = ScriptedLlm()
        val doc = frDoc(para(Corpus.paragraph(1, 4)))
        val rig = rig(doc, llm)
        val session = rig.open()
        llm.respond = { request, n ->
            if (n == 0) {
                // Sentences 1 and 2 fused, nothing for 3 and 4; and the person pauses before the repair goes out.
                session.pause()
                LlmReply("⟦1.1-2⟧ ${Corpus.en(1)} ${Corpus.en(2)}", AiEngineKind.CLOUD, "claude-opus-5-5")
            } else {
                ScriptedLlm.honest(request)
            }
        }
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)
        session.resume()
        advanceUntilIdle()
        val block = session.state.value.view[0]
        assertNotNull(block)
        assertEquals(listOf(Corpus.en(1), Corpus.en(2), Corpus.en(3), Corpus.en(4)).joinToString(" "), block!!.text)
        assertEquals(4, block.sentenceMap.size)
        // The fused unit of the first answer stays (it was paid for): it carries sentences 1 and 2.
        assertEquals(listOf(0, 0, 1, 2), block.sentenceMap)
        assertNull(session.state.value.view.failure(0))
        session.close()
    }

    @Test
    fun `a translation asked for again whose answer is incomplete leaves the good one in place`() = runTest {
        val llm = ScriptedLlm()
        val rig = rig(frDoc(para(Corpus.paragraph(1, 3))), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        val before = session.state.value.view[0]!!
        assertEquals(Corpus.paragraph(1, 3, french = false), before.text)
        // The careful requests keep the third sentence in French: it fails the checks at every level.
        llm.respond = { request, _ -> ScriptedLlm.honest(request) { s -> if (s == Corpus.fr(3)) s else Corpus.translate(s) } }
        session.retranslate(0)
        advanceUntilIdle()
        val after = session.state.value.view[0]!!
        assertEquals(before.text, after.text)
        assertFalse(TranslationFlag.PARTIAL in after.flags)
        session.close()
    }

    @Test
    fun `a translation asked for while the block is on its way is still done again, with care, afterwards`() = runTest {
        val llm = slow()
        val rig = rig(numberedDoc(1, sentences = 3), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceTimeBy(700)
        session.retranslate(0)
        advanceUntilIdle()
        assertEquals(2, llm.requests.size)
        assertTrue("the second one is the careful one", !llm.requests[1].cacheSystem && llm.requests[1].effort != llm.requests[0].effort)
        session.close()
    }

    @Test
    fun `a request that waits out a rate limit is not sent if the person paused meanwhile`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { request, n -> if (n == 0) throw LlmException(LlmFailure.RATE_LIMITED) else ScriptedLlm.honest(request) }
        val rig = rig(numberedDoc(1, sentences = 3), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceTimeBy(520) // sent at 500, refused, waiting until 550
        assertEquals(1, llm.requests.size)
        session.pause()
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)
        session.resume()
        advanceUntilIdle()
        assertEquals(2, llm.requests.size)
        assertNotNull(session.state.value.view[0])
        session.close()
    }

    @Test
    fun `a table is not sent to the phone's model, it is shown as it is`() = runTest {
        val llm = ScriptedLlm(cloudReady = false, localReady = true)
        val table = "Nom du produit\tVille de la vente\nUne grande boîte rouge\tLa ville de Paris en France"
        val rig = rig(frDoc(RawBlock(BlockKind.TABLE, table), para(Corpus.paragraph(1, 1))), llm, settings = FakeSettings(AppSettings(translation = TranslationSettings(phoneOnly = true))))
        val session = rig.open()
        session.follow(0, 1)
        advanceUntilIdle()
        assertEquals(1, llm.localRequests.size)
        assertEquals(TranslatedOrigin.KEPT, session.state.value.view[0]!!.origin)
        assertNull(session.state.value.view.failure(0))
        assertNotNull(session.state.value.view[1])
        session.close()
    }

    // ---- the format of the answer -----------------------------------------------------------------------------------------------

    @Test
    fun `two markers on one line are two pieces, and a marker left inside a text is never shown`() {
        val parsed = Wire.parse("⟦1.1⟧ Alpha one. ⟦1.2⟧ Beta two.")
        assertEquals(listOf(0, 1), parsed.pieces.map { it.from })
        assertEquals(listOf("Alpha one."), parsed.pieces[0].lines.map { it.trim() })
        val inner = Wire.parse("⟦1.1⟧ Alpha ⟦block 1⟧ one.")
        assertEquals(1, inner.pieces.size)
    }

    @Test
    fun `a line of the document that starts with double brackets cannot pass for a marker`() {
        assertEquals("a\n[ [2.1]] b\n  [ [g]] x = y", Wire.clean("a\n[[2.1]] b\n  [[g]] x = y"))
        assertEquals("sans [[crochets]] au début", Wire.clean("sans [[crochets]] au début"))
    }

    // ---- the store ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `one entry that does not make sense is dropped alone, the others of the shard are kept`() = runBlocking {
        val dir = tempDir("shard")
        val content = numberedDoc(5, sentences = 2)
        val store = TranslationStore({ File(dir, it) }, { 7L }, kotlinx.coroutines.Dispatchers.IO)
        val good = io.github.benidrissa.lectio.model.TranslatedBlock(1, "A. B.", listOf(0, 3), listOf(0, 1), engine = AiEngineKind.CLOUD, model = "m", translatedAt = 5)
        store.put("doc", direction, content.blocks[1], good)
        val file = File(dir, "doc/fr_to_en/cloud/0.json")
        val h = TranslationStore.hash(content.blocks[2])
        val bad = """{"b":2,"h":"$h","t":"x","u":[{"f":0,"t":2000000000,"s":0}]}"""
        file.writeText(file.readText().replaceFirst("\"blocks\":[", "\"blocks\":[$bad,"))
        val again = TranslationStore({ File(dir, it) }, { 7L }, kotlinx.coroutines.Dispatchers.IO)
        assertNull(again.best("doc", direction, content.blocks[2]))
        assertEquals("A. B.", again.best("doc", direction, content.blocks[1])!!.text)
        assertFalse(File(file.path + ".bad").exists())
    }

    @Test
    fun `several blocks are stored together, each shard written once`() = runBlocking {
        val dir = tempDir("putall")
        val content = numberedDoc(300, sentences = 2)
        val store = TranslationStore({ File(dir, it) }, { 7L }, kotlinx.coroutines.Dispatchers.IO)
        val entries = listOf(0, 1, 255, 256).map { content.blocks[it] to io.github.benidrissa.lectio.model.TranslatedBlock(it, "A. B.", listOf(0, 3), listOf(0, 1), engine = AiEngineKind.CLOUD, model = "m", translatedAt = 5) }
        store.putAll("doc", direction, entries)
        for (i in listOf(0, 1, 255, 256)) assertNotNull(store.best("doc", direction, content.blocks[i]))
        assertTrue(File(dir, "doc/fr_to_en/cloud/0.json").isFile && File(dir, "doc/fr_to_en/cloud/1.json").isFile)
    }
}
