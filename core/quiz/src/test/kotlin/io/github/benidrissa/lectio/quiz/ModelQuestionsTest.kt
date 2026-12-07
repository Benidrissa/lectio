package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.QuestionKind
import io.github.benidrissa.lectio.model.countWords
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Engine 1: a language model writes, the text decides. */
class ModelQuestionsTest {
    private val invented = "Le sommeil des dauphins dure exactement trois heures par jour selon une étude entièrement inventée."

    @Test
    fun `a model that copies sentences gives questions tied to the text`() {
        val llm = local(Models.honest("fr"))
        val env = Env(llm = llm)
        val done = env.done(env.generate(max = 12))
        assertEquals(AiEngineKind.LOCAL_MODEL, done.engine)
        assertEquals(0, done.rejected)
        assertTrue(done.created in 7..12)
        for (q in env.stored()) {
            assertEquals(AiEngineKind.LOCAL_MODEL, q.origin)
            assertEquals(env.textAt(q.passage.block, q.passage.start, q.passage.end), q.quote)
            assertTrue("the quote is a sentence of the document", env.sentences().any { it == q.quote })
            assertEquals(q.section, env.content.blocks[q.passage.block].section)
        }
        assertEquals("one request per section", 7, llm.requests.size)
        assertTrue("every kind the model named is kept", env.stored().map { it.kind }.toSet().containsAll(listOf(QuestionKind.CONCEPTUAL, QuestionKind.FACTUAL, QuestionKind.COMPARISON)))
    }

    @Test
    fun `the prompt is in the language of the document, asks for comparisons and word for word citations, with a low temperature`() {
        val fr = local(Models.honest("fr"))
        Env(llm = fr).generate(max = 12)
        val prompt = fr.requests.first().prompt
        assertTrue(prompt.contains("comparaison"))
        assertTrue(prompt.contains("mot pour mot"))
        assertTrue(prompt.contains("Q:") && prompt.contains("R:") && prompt.contains("CITATION:") && prompt.contains("TYPE:"))
        assertTrue(fr.requests.all { it.temperature <= 0.3f && it.maxOutputTokens in 100..1000 && !it.system.isNullOrBlank() })
        val en = local(Models.honest("en"))
        Env(Articles.englishBlocks, "en", llm = en).generate(max = 12)
        val english = en.requests.first().prompt
        assertTrue(english.contains("comparison"))
        assertTrue(english.contains("word for word"))
        assertFalse(english.contains("mot pour mot"))
    }

    @Test
    fun `invented citations are thrown away and counted`() {
        // Each reply holds one good block and one whose citation is not in the text.
        val llm =
            local { request ->
                val real = Models.questionsReply(request.prompt, "fr").split("\n\n").first()
                real + "\n\nQ: Combien d'heures dorment les dauphins ?\nR: Trois heures\nCITATION: $invented\nTYPE: FACTUEL"
            }
        val env = Env(llm = llm)
        val done = env.done(env.generate(max = 12))
        assertEquals("one invented question per section", 7, done.rejected)
        assertEquals(7, done.created)
        assertTrue(env.stored().none { it.quote.contains("dauphins") || it.text.contains("dauphins") || it.answer.contains("Trois") })
        assertEquals(env.stored().size, done.created)
    }

    @Test
    fun `a citation that only resembles the text is thrown away too`() {
        val llm =
            local { request ->
                // Shares a few words with real sentences but is not a sentence of the document.
                "Q: Que fait le sommeil ?\nR: Il protège\nCITATION: Le sommeil protège toujours tous les souvenirs de chaque étudiant sans aucune exception\nTYPE: CONCEPTUEL"
            }
        val env = Env(llm = llm)
        val done = env.done(env.generate(max = 12))
        assertTrue("rejected ${done.rejected}", done.rejected >= 1)
        // Whatever it said, nothing outside the text was stored; the rules wrote the questions instead.
        assertTrue(env.stored().all { env.sentences().any { s -> s == it.quote } })
        assertTrue(env.stored().all { it.origin == AiEngineKind.RULES })
    }

    @Test
    fun `a question whose answer is not supported by the passage is rejected`() {
        val llm =
            local { request ->
                val sentence = Models.sentences(Models.chunk(request.prompt), "fr").first()
                "Q: Quel animal est cité ?\nR: Le dauphin de la mer Baltique\nCITATION: $sentence\nTYPE: FACTUEL"
            }
        val env = Env(llm = llm)
        val done = env.done(env.generate(max = 12))
        assertEquals("rejected twice, then the model is left alone", 2, done.rejected)
        assertEquals(2, llm.requests.size)
        assertTrue(env.stored().none { it.answer.contains("dauphin") })
        assertTrue(env.stored().all { it.origin == AiEngineKind.RULES })
    }

    @Test
    fun `duplicates and questions without an answer are dropped`() {
        val llm =
            local { request ->
                val sentence = Models.sentences(Models.chunk(request.prompt), "fr").first()
                val one = "Q: ${Models.questionOf(sentence)}\nR: ${Models.answerOf(sentence)}\nCITATION: $sentence\nTYPE: FACTUEL"
                val noAnswer = "Q: Une autre question sans réponse ?\nCITATION: $sentence\nTYPE: FACTUEL"
                listOf(one, one, noAnswer).joinToString("\n\n")
            }
        val env = Env(llm = llm)
        val done = env.done(env.generate(max = 12))
        assertEquals("one per section, the copy and the unanswered one dropped", 7, done.created)
        assertEquals(0, done.rejected)
    }

    @Test
    fun `sloppy output is understood and the quote is the text actually there`() {
        val llm =
            local { request ->
                val sentences = Models.sentences(Models.chunk(request.prompt), "fr")
                val first = sentences.first()
                val second = sentences.last()
                // Numbering, bold, odd spacing, a preamble, a citation in guillemets and in lower case, a missing TYPE.
                "Bien sûr, voici les questions :\n\n" +
                    "1. **Q :**   ${Models.questionOf(first)}\n   **R :** ${Models.answerOf(first)}\n   **CITATION :** « ${first.lowercase()} »\n   **TYPE :** factuel\n\n" +
                    "2) Q: ${Models.questionOf(second)} bis\n   R:  ${Models.answerOf(second)}\n   CITATION: \"$second\"\n"
            }
        val env = Env(llm = llm)
        val done = env.done(env.generate(max = 12))
        assertTrue("created ${done.created}", done.created >= 7)
        assertEquals(0, done.rejected)
        for (q in env.stored()) {
            assertEquals(env.textAt(q.passage.block, q.passage.start, q.passage.end), q.quote)
            assertTrue("the quote is written as in the document, not as the model wrote it: ${q.quote}", env.sentences().any { it == q.quote })
        }
        assertTrue(env.stored().any { it.kind == QuestionKind.FACTUAL })
    }

    @Test
    fun `a model that fails falls back on the rules, and is not asked again when it cannot answer`() {
        val llm = local { throw LlmException(LlmFailure.NETWORK, "pas de réseau") }
        val env = Env(llm = llm)
        val done = env.done(env.generate(max = 12))
        assertEquals("one try, then the rules", 1, llm.requests.size)
        assertEquals(AiEngineKind.RULES, done.engine)
        assertTrue(done.created >= 7)
        assertTrue(env.stored().all { it.origin == AiEngineKind.RULES })
        assertTrue(env.stored().all { env.sentences().any { s -> s == it.quote } })
    }

    @Test
    fun `a model that answers nonsense falls back on the rules`() {
        val llm = local { "Je suis désolé, je ne peux pas vous aider avec cette demande." }
        val env = Env(llm = llm)
        val progress = env.generate(max = 12)
        val done = env.done(progress)
        assertEquals("two nonsense answers in a row and it is left alone", 2, llm.requests.size)
        assertEquals(AiEngineKind.RULES, done.engine)
        assertTrue(done.created >= 7)
        assertTrue(env.stored().all { it.origin == AiEngineKind.RULES })
    }

    @Test
    fun `an exception that is not an LlmException does not escape`() {
        val llm = local { throw IllegalStateException("le modèle a planté") }
        val env = Env(llm = llm)
        val done = env.done(env.generate(max = 12))
        assertTrue(done.created >= 7)
        assertTrue(env.stored().all { it.origin == AiEngineKind.RULES })
    }

    @Test
    fun `a model that fails for one section only leaves the others to the model`() {
        var calls = 0
        val honest = Models.honest("fr")
        val llm =
            local { request ->
                calls++
                if (calls == 3) throw LlmException(LlmFailure.OTHER, "une erreur passagère") else honest(request)
            }
        val env = Env(llm = llm)
        val done = env.done(env.generate(max = 12))
        val origins = env.stored().groupBy { it.section }.mapValues { (_, qs) -> qs.map { it.origin }.toSet() }
        assertEquals(7, origins.size)
        assertEquals("only the failed section was written by the rules", 1, origins.values.count { it == setOf(AiEngineKind.RULES) })
        assertEquals(AiEngineKind.LOCAL_MODEL, done.engine)
        assertEquals("every section was tried once", 7, llm.requests.size)
    }

    @Test
    fun `the cloud engine is reported when the cloud answers`() {
        val llm = ScriptedLlm(AiEngineKind.CLOUD, Models.honest("fr"))
        val env = Env(llm = llm)
        val done = env.done(env.generate(max = 12))
        assertEquals(AiEngineKind.CLOUD, done.engine)
        assertTrue(env.stored().all { it.origin == AiEngineKind.CLOUD })
    }

    @Test
    fun `engine tells which engine would write now`() {
        val llm = ScriptedLlm(null)
        val env = Env(llm = llm)
        assertEquals(AiEngineKind.RULES, runBlocking { env.questions.engine() })
        llm.kind = AiEngineKind.LOCAL_MODEL
        assertEquals(AiEngineKind.LOCAL_MODEL, runBlocking { env.questions.engine() })
        llm.kind = AiEngineKind.CLOUD
        assertEquals(AiEngineKind.CLOUD, runBlocking { env.questions.engine() })
        val broken =
            object : io.github.benidrissa.lectio.model.LlmClient {
                override suspend fun ready(): AiEngineKind? = throw IllegalStateException("boom")

                override suspend fun complete(request: io.github.benidrissa.lectio.model.LlmRequest) = throw IllegalStateException("boom")
            }
        val service = LectioQuestionService(env.documents, env.store, broken, env.reviews)
        assertEquals(AiEngineKind.RULES, runBlocking { service.engine() })
        val done = runBlocking { service.generate(env.id, PlanFocus.WHOLE_DOCUMENT, 12).toList() }.last()
        assertTrue(done is io.github.benidrissa.lectio.model.GenerationProgress.Done)
    }

    @Test
    fun `a long section is cut into chunks of about 900 words on paragraph boundaries`() {
        val llm = local(Models.honest("fr"))
        val env = Env(Articles.longBlocks(paragraphs = 30, wordsEach = 120), "fr", llm = llm)
        val words = env.content.sections.sumOf { it.wordCount }
        assertTrue("$words words", words >= 3_000)
        val done = env.done(env.generate(max = 12))
        assertTrue("several requests: ${llm.requests.size}", llm.requests.size >= 2)
        val paragraphs = env.content.blocks.filter { it.kind.name == "PARAGRAPH" }.map { it.text }.toSet()
        for (request in llm.requests) {
            val chunk = Models.chunk(request.prompt)
            assertTrue("chunk of ${countWords(chunk)} words", countWords(chunk) in 300..1_100)
            assertTrue("whole paragraphs only", chunk.split("\n\n").all { it in paragraphs })
        }
        assertTrue(done.created in 1..12)
        assertTrue(env.stored().all { env.textAt(it.passage.block, it.passage.start, it.passage.end) == it.quote })
    }

    @Test
    fun `two collectors at the same time do not store the same questions twice`() {
        val llm = local(Models.honest("fr"))
        val env = Env(llm = llm)
        runBlocking {
            coroutineScope {
                listOf(async { env.questions.generate(env.id, PlanFocus.WHOLE_DOCUMENT, 12).toList() }, async { env.questions.generate(env.id, PlanFocus.WHOLE_DOCUMENT, 12).toList() }).awaitAll()
            }
        }
        val passages = env.stored().map { it.passage }
        assertEquals(passages.size, passages.toSet().size)
        assertTrue(env.stored().size in 7..12)
        assertNotNull(env.stored().firstOrNull())
    }

    @Test
    fun `the model cannot go over the budget and a comparison it wrote survives the cut`() {
        val llm =
            local { request ->
                val sentences = Models.sentences(Models.chunk(request.prompt), "fr").take(3)
                val types = listOf("FACTUEL", "FACTUEL", "COMPARAISON")
                sentences.mapIndexed { i, sentence ->
                    "Q: ${Models.questionOf(sentence)}\nR: ${Models.answerOf(sentence)}\nCITATION: $sentence\nTYPE: ${types[i]}"
                }.joinToString("\n\n")
            }
        val env = Env(llm = llm)
        val done = env.done(env.generate(max = 7))
        assertEquals("one question per section, whatever the model wrote", 7, done.created)
        assertEquals(7, env.stored().map { it.section }.toSet().size)
        assertTrue("the comparison was kept: ${env.stored().map { Triple(it.section, it.kind, it.origin) }} requests=${llm.requests.size}", env.stored().all { it.kind == QuestionKind.COMPARISON })
    }

    @Test
    fun `progress names the model first and the rules once it has been given up`() {
        val llm = local { throw LlmException(LlmFailure.UNAUTHORIZED, "clé refusée") }
        val env = Env(llm = llm)
        val working = env.generate(max = 12).filterIsInstance<io.github.benidrissa.lectio.model.GenerationProgress.Working>()
        assertEquals(AiEngineKind.LOCAL_MODEL, working.first().engine)
        assertEquals(AiEngineKind.RULES, working.last().engine)
    }

    @Test
    fun `an english document goes through an english model`() {
        val llm = local(Models.honest("en"))
        val env = Env(Articles.englishBlocks, "en", llm = llm)
        val done = env.done(env.generate(max = 10))
        assertEquals(AiEngineKind.LOCAL_MODEL, done.engine)
        assertTrue(done.created >= 6)
        assertTrue(env.stored().all { env.textAt(it.passage.block, it.passage.start, it.passage.end) == it.quote })
        assertTrue(llm.requests.all { it.prompt.contains("Rules:") })
    }

    @Test
    fun `a collector that stops early does not block the next generation`() {
        val env = Env()
        runBlocking {
            kotlinx.coroutines.withTimeout(60_000) {
                env.questions.generate(env.id, PlanFocus.WHOLE_DOCUMENT, 12).first()
                val done = env.questions.generate(env.id, PlanFocus.WHOLE_DOCUMENT, 12).toList().last()
                assertTrue(done is io.github.benidrissa.lectio.model.GenerationProgress.Done)
            }
        }
        assertEquals("nothing stored twice", env.stored().size, env.stored().map { it.passage }.toSet().size)
    }
}
