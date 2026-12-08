package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.EnglishVariant
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LookupRequest
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationPhase
import io.github.benidrissa.lectio.model.TranslationSettings
import io.github.benidrissa.lectio.text.ContentBuilder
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

/** Each test here is a defect that was once in the code, or a rule that was only in the prompts and is now also in the code. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReviewTest {
    private val nb = "\u00A0"

    // ---- a quotation that opens in one segment and closes in another ---- -----------------------------------------------------

    /** An answer the model really gave to a passage of dialogue: its first five segments. */
    private val dialogue =
        listOf(
            "« Vous avez fini le livre ? »",
            "demanda Maya en refermant son carnet.",
            "« Presque, dit Ben.",
            "La note du professeur dit : “L’auteur affirme avec insistance que ‘personne n’est jamais libre’ — et c’est tout le propos.”",
            "Je n’en suis pas si sûr… »",
        )

    @Test
    fun `a quotation opened in one segment and closed in a later one keeps its depth, so the inner marks stay inner`() {
        val out = Typography.normalizeUnits(dialogue, "fr")
        assertEquals("«${nb}Vous avez fini le livre${nb}?${nb}»", out[0])
        assertEquals("«${nb}Presque, dit Ben.", out[2])
        assertEquals("La note du professeur dit${nb}: “L’auteur affirme avec insistance que ‘personne n’est jamais libre’ — et c’est tout le propos.”", out[3])
        assertEquals("Je n’en suis pas si sûr…${nb}»", out[4])
        // Alone, the middle segment is a complete quotation of its own and would have been given guillemets: the old reading.
        assertTrue(Typography.normalize(dialogue[3], "fr").contains("«"))
        // And putting it right twice changes nothing more.
        assertEquals(out, Typography.normalizeUnits(out, "fr"))
    }

    @Test
    fun `the same in English, and a block that does not balance is put right segment by segment, as before`() {
        val en = listOf("“Almost,” said Ben.", "“The teacher’s note says: “nobody is ever free” — and that is the point.", "I’m not so sure…”")
        val out = Typography.normalizeUnits(en, "en")
        assertEquals("“The teacher’s note says: ‘nobody is ever free’ — and that is the point.", out[1])
        assertEquals("I’m not so sure…”", out[2])
        // A closing mark that nothing opened: nothing is rewritten across segments, each segment is judged alone.
        val broken = listOf("Il dit « oui ».", "et ensuite » non « .")
        assertEquals(broken.map { Typography.normalize(it, "fr") }, Typography.normalizeUnits(broken, "fr"))
        assertEquals(listOf("A"), Typography.normalizeUnits(listOf("A"), "fr"))
    }

    @Test
    fun `the answer of a block with an open quotation reaches the checks as one block`() {
        val block = ReqBlock(1, 0, BlockKind.PARAGRAPH, 0, 0, listOf("a", "b", "c", "d", "e"))
        val reply = dialogue.mapIndexed { i, t -> "⟦1.${i + 1}⟧ $t" }.joinToString("\n")
        val assessed = Assess.run(TranslationDirection.EN_TO_FR, listOf(block), reply, truncated = false, level = 0)
        assertEquals("La note du professeur dit${nb}: “L’auteur affirme avec insistance que ‘personne n’est jamais libre’ — et c’est tout le propos.”", assessed.verdicts[3].text)
    }

    // ---- blocks that are not translated are named where they stand ---- -------------------------------------------------------

    private fun withFormula() =
        ContentBuilder.build(
            listOf(
                RawBlock(BlockKind.PARAGRAPH, Corpus.fr(1)),
                RawBlock(BlockKind.FORMULA, "E = mc^2"),
                RawBlock(BlockKind.IMAGE, "", image = "pic.png"),
                RawBlock(BlockKind.PARAGRAPH, Corpus.fr(2)),
                RawBlock(BlockKind.CODE, "print(1)"),
            ),
            "fr",
        )

    @Test
    fun `what stands after a block and is not translated is named, once for neighbours of one kind, and never when the next block is translated`() {
        val content = withFormula()
        val direction = TranslationDirection.FR_TO_EN
        assertEquals(listOf("formula, shown as it is", "picture, shown as it is"), Planner.keptNotes(content, 0, direction))
        assertEquals(emptyList<String>(), Planner.keptNotes(content, 2, direction))
        assertEquals(listOf("code, shown as it is"), Planner.keptNotes(content, 3, direction))
        val batch = Planner.batches(content, listOf(0, 1, 2, 3), direction, Budget.CLOUD, firstSmaller = false).single()
        assertEquals(2, batch.blocks.size)
        assertEquals(listOf("formula, shown as it is", "picture, shown as it is"), batch.blocks[0].after)
        assertEquals(listOf("code, shown as it is"), batch.blocks[1].after)
    }

    @Test
    fun `the excerpt says where something that is not translated is displayed, and the system prompt says what that line means`() {
        val content = withFormula()
        val batch = Planner.batches(content, listOf(0, 3), TranslationDirection.FR_TO_EN, Budget.CLOUD, firstSmaller = false).single()
        val ctx = ContextInfo("T", DocType.REPORT, "", emptyList(), emptyList(), null)
        val text = Wire.render(TranslationDirection.FR_TO_EN, ctx, batch.blocks, "k1")
        val lines = text.lines()
        val at = lines.indexOfFirst { it.startsWith("⟦1.1⟧") }
        assertEquals("⟦block: formula, shown as it is⟧", lines[at + 1])
        assertEquals("⟦block: picture, shown as it is⟧", lines[at + 2])
        assertTrue(lines[at + 3].startsWith("⟦2.1⟧"))
        for (direction in TranslationDirection.entries) {
            val system = PromptBook.cloudSystem(direction, EnglishVariant.BRITISH)
            assertTrue(system.contains("⟦block: formula, shown as it is⟧") && system.contains("write nothing for them"))
        }
        // A model that repeats such a line anyway adds nothing to the translation.
        val parsed = Wire.parse("⟦1.1⟧ The result.\n⟦block: formula, shown as it is⟧\n⟦2.1⟧ Next.")
        assertEquals(2, parsed.pieces.size)
        assertEquals(listOf("The result."), parsed.pieces[0].lines)
    }

    @Test
    fun `a request carries the note of a formula that follows a paragraph, a repair keeps it on the last sentence only, and an echoing answer is read`() = runTest {
        val content = withFormula()
        val llm = ScriptedLlm()
        llm.respond = { request, _ ->
            val honest = ScriptedLlm.honest(request)
            // The model repeats the line it was shown, as some do.
            honest.copy(text = honest.text.replace("⟦2.1⟧", "⟦block: formula, shown as it is⟧\n⟦2.1⟧"))
        }
        val rig = rig(content, llm)
        val session = rig.open()
        session.follow(0, 3)
        advanceUntilIdle()
        val prompt = llm.requests.first().prompt
        assertTrue(prompt.contains("⟦block: formula, shown as it is⟧\n⟦block: picture, shown as it is⟧\n⟦2.1⟧"))
        assertNotNull(session.state.value.view[0])
        assertNotNull(session.state.value.view[3])
        assertNull(session.state.value.view.failure(0))
        session.close()
        val rest = Assess.run(TranslationDirection.FR_TO_EN, listOf(ReqBlock(1, 0, BlockKind.PARAGRAPH, 0, 0, listOf("a", "b", "c"), after = listOf("formula, shown as it is"))), "⟦1.1⟧ A.\n⟦1.2⟧ B.", false, 0)
        assertEquals(2, rest.retry.single().firstSentence + 0)
        assertEquals(listOf("formula, shown as it is"), rest.retry.single().after)
    }

    // ---- terminology lines and the word help ----------------------------------------------------------------------------------------------------------------

    @Test
    fun `terminology lines that repeat the source are dropped`() {
        val parsed = Wire.parse("⟦1.1⟧ x\n⟦g⟧ Northanger Abbey = Northanger Abbey\n⟦g⟧ burlesque = Burlesque\n⟦g⟧ échantillon = sample")
        assertEquals(listOf("échantillon" to "sample"), parsed.terms)
    }

    @Test
    fun `the sense of a word has no full stop, and the dictionary prompt names the language with the right article and the reader's own`() {
        val reply = LlmReply("TRANSLATION: probably\nSENSE: faux ami : pas “without doubt”.\nOTHER: undoubtedly — certain", AiEngineKind.CLOUD, "claude-opus-5-5")
        val meaning = WordHelp.parse(reply, TranslationDirection.FR_TO_EN)!!
        assertEquals("faux ami${nb}: pas «${nb}without doubt${nb}»", meaning.sense)
        val en = PromptBook.lookupSystem(TranslationDirection.EN_TO_FR)
        assertTrue(en.contains("of an English document") && !en.contains("a English"))
        assertTrue(PromptBook.lookupSystem(TranslationDirection.FR_TO_EN).contains("of a French document"))
        assertTrue(en.contains("whose own language is French") && en.contains("only a hint of the subject"))
        assertTrue(en.contains("the equivalent of the whole expression") || en.contains("equivalent of the whole expression"))
    }

    // ---- the prompts ------------------------------------------------------------------------------------------------------------

    @Test
    fun `the prompts carry the rules of the measured evaluation, each in its direction, and no narrow space`() {
        val all = TranslationDirection.entries.flatMap { d -> EnglishVariant.entries.map { PromptBook.cloudSystem(d, it) } }
        for (p in all) {
            assertFalse(p.contains("\u202F") || p.contains("\u2009"))
            assertTrue(p.contains("not from its first dictionary equivalent"))
            assertTrue(p.contains("Keep the tense and aspect"))
            assertTrue(p.contains("never a new metaphor"))
            assertTrue(p.contains("Great Expectations") && p.contains("Do not put a title in quotation marks unless the source does"))
            assertTrue(p.contains("A segment may hold more than one sentence"))
            assertTrue(p.contains("never write a line whose two sides are the same"))
            assertTrue(p.contains("a passage in a third language"))
            assertTrue(p.contains("Keep each speech and each speech tag where the source has them"))
            assertTrue(p.contains("Words quoted as a specimen of language"))
            assertTrue(p.contains("version numbers and identifiers have no separator and keep their form"))
        }
        val en = PromptBook.cloudSystem(TranslationDirection.FR_TO_EN, EnglishVariant.BRITISH)
        assertTrue(en.contains("the Baron") && en.contains("never “my lord”"))
        assertTrue(en.contains("10 h 30 is 10:30; add a.m. or p.m. only when the source says matin"))
        assertTrue(en.contains("je compte faire") && en.contains("absolute participle"))
        assertTrue(en.contains("Never put a colon after a speech tag"))
        val fr = PromptBook.cloudSystem(TranslationDirection.EN_TO_FR, EnglishVariant.BRITISH)
        assertTrue(fr.contains("monsieur, madame, mademoiselle in full and in lower case"))
        assertTrue(fr.contains("equals on first-name terms") && fr.contains("one choice for the same two speakers"))
        assertTrue(fr.contains("‘ ’ inside those"))
        assertTrue(fr.contains("1${nb}h${nb}15") && fr.contains("AT&T"))
        assertTrue(fr.contains("éq.") && fr.contains("tabl."))
        assertTrue(fr.contains("grammatical sentence") && fr.contains("Le Rouge et le Noir"))
        assertTrue(fr.contains("un jeu de test") && fr.contains("complexes"))
        assertTrue(fr.contains("Every : ; ? ! and every guillemet in your reply already carries it"))
        assertTrue(fr.contains("compréhensif"))
        // One typography in the examples: the guillemets of a prompt have their no-break space, whatever the direction.
        assertFalse(fr.contains("« "))
        assertFalse(en.contains("« ") || en.contains(" »"))
    }

    @Test
    fun `a system prompt stays a cacheable prefix of a reasonable size`() {
        for (d in TranslationDirection.entries) {
            val p = PromptBook.cloudSystem(d, EnglishVariant.BRITISH)
            assertTrue("${d}: ${p.length} chars", p.length in 9_000..16_000)
        }
    }

    // ---- a session: what stays on the cloud's bill, and what does not --------------------------------------------------------------

    @Test
    fun `closing the session lets the request already sent finish, keeps its answer and its cost, and sends nothing more`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { request, _ ->
            delay(5_000)
            ScriptedLlm.honest(request)
        }
        val rig = rig(numberedDoc(40, sentences = 5), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceTimeBy(1_000)
        assertEquals(1, llm.requests.size)
        session.close()
        advanceUntilIdle()
        assertEquals("no repair, no reading ahead, no new window", 1, llm.requests.size)
        assertNotNull("the answer that was paid for is kept", session.state.value.view[0])
        assertTrue(rig.root().walkTopDown().any { it.isFile && it.name == "0.json" })
        assertTrue(rig.translator.document("doc").first().spentUsd > 0)
        // And reopening finds it, asking nothing for those blocks.
        val before = llm.requests.size
        val again = rig.open()
        again.follow(0, 0)
        advanceUntilIdle()
        assertNotNull(again.state.value.view[0])
        assertTrue(llm.requests.drop(before).none { it.prompt.contains(Corpus.en(1)) || it.prompt.contains(Corpus.fr(1)) })
        again.close()
    }

    @Test
    fun `a pause stops the repairs of a request in flight, and resuming asks again`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { request, n ->
            delay(2_000)
            val honest = ScriptedLlm.honest(request)
            if (n == 0) honest.copy(text = honest.text.lines().filterNot { it.startsWith("⟦1.3⟧") }.joinToString("\n")) else honest
        }
        val rig = rig(numberedDoc(2, sentences = 6), llm)
        val session = rig.open()
        session.follow(0, 1)
        advanceTimeBy(1_000)
        session.pause()
        advanceUntilIdle()
        assertEquals("the repair of the missing sentence is not sent while paused", 1, llm.requests.size)
        assertNull(session.state.value.view.failure(0))
        assertEquals(TranslationPhase.STOPPED, session.state.value.phase)
        session.resume()
        advanceUntilIdle()
        assertNotNull(session.state.value.view[0])
        assertNull(session.state.value.problem)
        session.close()
    }

    @Test
    fun `choosing the phone only while a request is in flight keeps the repairs from going to the cloud`() = runTest {
        val llm = ScriptedLlm(cloudReady = true, localReady = true)
        llm.respond = { request, n ->
            delay(2_000)
            val honest = ScriptedLlm.honest(request)
            if (request.route == io.github.benidrissa.lectio.model.LlmRoute.CLOUD && n == 0) honest.copy(text = honest.text.lines().filterNot { it.startsWith("⟦1.3⟧") }.joinToString("\n")) else honest
        }
        val rig = rig(numberedDoc(2, sentences = 6), llm)
        val session = rig.open()
        session.follow(0, 1)
        advanceTimeBy(1_000)
        rig.settings.update { it.copy(translation = TranslationSettings(phoneOnly = true)) }
        advanceUntilIdle()
        assertEquals("only the request that was already sent went to the cloud", 1, llm.cloudRequests.size)
        assertTrue(llm.localRequests.isNotEmpty())
        session.close()
    }

    @Test
    fun `a document of fifty thousand blocks is not scanned or planned as a whole`() = runTest {
        val content = numberedDoc(50_000, sentences = 1)
        val llm = ScriptedLlm()
        val rig = rig(content, llm)
        val session = rig.open()
        val started = System.nanoTime()
        session.follow(30_000, 30_001)
        advanceUntilIdle()
        val seconds = (System.nanoTime() - started) / 1e9
        assertTrue("took $seconds s", seconds < 20)
        val translated = content.blocks.indices.filter { session.state.value.view[it] != null }
        assertTrue(translated.first() == 30_000)
        // 1,200 words of 16 after two screen blocks: 75 blocks; nothing behind, nothing far ahead.
        assertTrue("${translated.size} blocks", translated.size in 70..90)
        assertTrue(llm.requests.size <= 4)
        session.close()
    }

    @Test
    fun `a lookup for a word goes to the phone when the person chose the phone only, and carries no title or author`() = runTest {
        val llm = ScriptedLlm(cloudReady = true, localReady = true)
        llm.respond = { request, _ -> LlmReply("TRANSLATION: sensitive\nSENSE: capable de percevoir.", AiEngineKind.LOCAL_MODEL, "gemma-4-e2b") }
        val rig = rig(numberedDoc(1), llm, settings = FakeSettings(io.github.benidrissa.lectio.model.AppSettings(translation = TranslationSettings(phoneOnly = true))))
        val meaning = rig.translator.lookup(LookupRequest(TranslationDirection.FR_TO_EN, "sensible", "Le seuil est sensible.")).getOrThrow()
        assertEquals("capable de percevoir", meaning.sense)
        assertTrue(llm.cloudRequests.isEmpty())
    }

    @Test
    fun `a block of thousands of words is not read ahead, it waits for the screen`() = runTest {
        val content = ContentBuilder.build(listOf(RawBlock(BlockKind.PARAGRAPH, Corpus.paragraph(1, 5)), RawBlock(BlockKind.PARAGRAPH, Corpus.paragraph(100, 200)), RawBlock(BlockKind.PARAGRAPH, Corpus.paragraph(500, 5))), "fr")
        val llm = ScriptedLlm()
        val rig = rig(content, llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertNotNull(session.state.value.view[0])
        assertNull(session.state.value.view[1])
        assertNull(session.state.value.view[2])
        assertEquals(1, llm.requests.size)
        session.close()
    }

    @Test
    fun `clearing one document does not touch the files in memory of another whose name starts the same way`() = runBlocking<Unit> {
        val dir = tempDir("prefix")
        val store = TranslationStore({ File(dir, it) }, { 7L }, kotlinx.coroutines.Dispatchers.IO)
        val content = numberedDoc(3, sentences = 2)
        val entry = io.github.benidrissa.lectio.model.TranslatedBlock(1, "A. B.", listOf(0, 3), listOf(0, 1), engine = AiEngineKind.CLOUD, model = "m", translatedAt = 5)
        store.put("doc1", TranslationDirection.FR_TO_EN, content.blocks[1], entry)
        store.put("doc12", TranslationDirection.FR_TO_EN, content.blocks[1], entry)
        store.clear("doc1")
        assertNull(store.best("doc1", TranslationDirection.FR_TO_EN, content.blocks[1]))
        // The same text is found for doc12 in memory: its entry was not dropped with doc1's.
        assertNotNull(store.sameText("doc12", TranslationDirection.FR_TO_EN, content.blocks[1]))
        File(dir, "doc12").deleteRecursively()
    }


    @Test
    fun `the typography of any mixture of spaces, numbers, ordinals and code is stable, and no mask of the code is left in it`() {
        val random = java.util.Random(20261207)
        repeat(4_000) {
            val one = TypographyFuzz.plain(random)
            for (language in listOf("fr", "en")) {
                val once = Typography.normalize(one, language)
                assertEquals("$language: <$one>", once, Typography.normalize(once, language))
                assertFalse("a mask is left in <$once>", once.any { it in '\u16A0'..'\u16EA' })
            }
        }
    }

    @Test
    fun `the typography of quotations, nested and cut across the segments of a block, is stable too`() {
        val random = java.util.Random(7)
        repeat(4_000) {
            val block = TypographyFuzz.segments(random)
            for (language in listOf("fr", "en")) {
                val once = Typography.normalizeUnits(block, language)
                assertEquals(block.size, once.size)
                assertEquals("$language: $block", once, Typography.normalizeUnits(once, language))
                // The marks of the first level are the language's own, whatever the model wrote.
                val open = if (language == "fr") "«" else "“"
                val text = once.joinToString(" ")
                if (block.any { '«' in it || '“' in it }) assertTrue("$language: <$text>", text.indexOf(open) >= 0)
            }
        }
    }

    @Test
    fun `closing the session cancels a request on the phone, which costs nothing`() = runTest {
        val llm = ScriptedLlm(cloudReady = false, localReady = true)
        var cancelled = false
        llm.respond = { _, _ ->
            try {
                delay(100_000)
                error("never")
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancelled = true
                throw e
            }
        }
        val rig = rig(numberedDoc(5), llm, settings = FakeSettings(io.github.benidrissa.lectio.model.AppSettings(translation = TranslationSettings(phoneOnly = true))))
        val session = rig.open()
        session.follow(0, 0)
        advanceTimeBy(1_000)
        assertEquals(1, llm.requests.size)
        session.close()
        advanceUntilIdle()
        assertTrue(cancelled)
    }
}
