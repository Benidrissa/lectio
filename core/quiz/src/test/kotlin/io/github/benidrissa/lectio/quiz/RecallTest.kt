package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.RecallResult
import io.github.benidrissa.lectio.model.SectionRole
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Module C: main ideas of the text, and which of them a recall holds. */
class RecallTest {
    /** Paraphrases of every sentence of the abstract and of the conclusion: other words, other order, same ideas. */
    private val abstractAndConclusion =
        "L'article fait le point sur les travaux concernant le rôle que joue le sommeil dans la mémoire. " +
            "D'après les études, dormir consolide les souvenirs récents, tandis que la privation de sommeil dégrade l'apprentissage. " +
            "Une courte sieste aide la mémoire sans pouvoir remplacer une nuit complète. " +
            "On en déduit des recommandations simples destinées aux étudiants et aux professionnels. " +
            "Pour conclure, le sommeil n'est pas du temps perdu pour apprendre, c'est une étape de la mémorisation. " +
            "Les résultats montrent que le fait de dormir après avoir appris protège les souvenirs, et que le manque de sommeil les fragilise. " +
            "Une sieste permet de tenir, mais la meilleure façon de consolider ce qu'on a lu reste une nuit complète. " +
            "Les études disponibles concernent surtout des étudiants, sur de courtes périodes. " +
            "Il faudrait des recherches plus longues pour confirmer ces effets chez les adultes plus âgés."

    private val unrelated =
        "Hier soir j'ai préparé une tarte aux pommes pour mes amis, avec de la crème fraîche et un peu de cannelle, puis nous avons regardé un film au salon."

    private fun roleOf(env: Env, block: Int): SectionRole = env.content.sections[env.content.blocks[block].section].role

    @Test
    fun `the main ideas are real sentences of the document with their passage`() {
        val env = Env()
        val result = env.compare("")
        assertTrue("${result.ideas.size} ideas", result.ideas.size in 5..10)
        for (idea in result.ideas) {
            val block = env.content.blocks[idea.passage.block]
            assertEquals(block.text.substring(idea.passage.start, idea.passage.end), idea.text)
            assertTrue("a sentence of the document: ${idea.text}", env.sentences().any { it == idea.text })
        }
        assertEquals("no idea twice", result.ideas.size, result.ideas.map { it.passage }.toSet().size)
        val perSection = result.ideas.groupingBy { env.content.blocks[it.passage.block].section }.eachCount()
        assertTrue("one or two per section: $perSection", perSection.values.all { it in 1..2 })
        assertTrue("in reading order", result.ideas.zipWithNext().all { (a, b) -> a.passage.block < b.passage.block || (a.passage.block == b.passage.block && a.passage.start < b.passage.start) })
    }

    @Test
    fun `the abstract and the conclusion come first`() {
        val env = Env()
        val roles = env.compare("").ideas.map { roleOf(env, it.passage.block) }
        assertTrue(roles.toString(), SectionRole.ABSTRACT in roles)
        assertTrue(roles.toString(), SectionRole.CONCLUSION in roles)
        assertTrue("never from references, appendix or exercises", roles.none { it in setOf(SectionRole.REFERENCES, SectionRole.APPENDIX, SectionRole.EXERCISES, SectionRole.FRONT_MATTER) })
    }

    @Test
    fun `key sections only when the focus says so`() {
        val env = Env()
        val keys = setOf(SectionRole.ABSTRACT, SectionRole.SUMMARY, SectionRole.CONCLUSION, SectionRole.RECOMMENDATIONS)
        val result = env.compare("", PlanFocus.KEY_SECTIONS)
        assertTrue(result.ideas.isNotEmpty())
        assertTrue(result.ideas.all { roleOf(env, it.passage.block) in keys })
        assertTrue("five ideas even from three sections", result.ideas.size >= 5)
        val plain = Env(Articles.plainBlocks, "fr")
        val sections = plain.compare("", PlanFocus.KEY_SECTIONS).ideas.map { plain.content.sections[plain.content.blocks[it.passage.block].section].title }.toSet()
        assertEquals(setOf("Le printemps", "L'hiver"), sections)
    }

    @Test
    fun `the number of ideas grows with the length of the document`() {
        val short = Env(Articles.plainBlocks, "fr").compare("").ideas.size
        val medium = Env().compare("").ideas.size
        val parts = (1..6).flatMap { part -> Articles.frenchBlocks.take(23).map { block -> if (block.kind.name == "HEADING") RawBlock(block.kind, block.text + " (partie $part)", block.level) else block } }
        val long = Env(parts, "fr").compare("").ideas.size
        assertTrue("$short $medium $long", short in 3..5 && medium in 5..10 && long in 7..10 && long >= medium)
    }

    @Test
    fun `paraphrased ideas are found and the others are not`() {
        val env = Env()
        val result = env.compare(abstractAndConclusion)
        assertEquals(AiEngineKind.RULES, result.engine)
        val found = result.ideas.filter { it.found }
        val missed = result.ideas.filterNot { it.found }
        val recalled = setOf(SectionRole.ABSTRACT, SectionRole.CONCLUSION)
        assertTrue("found: ${found.map { it.text }}", found.isNotEmpty())
        assertTrue("every idea of the abstract and of the conclusion is found: ${missed.map { it.text }}", missed.none { roleOf(env, it.passage.block) in recalled })
        assertTrue("an idea of the other sections is not found just because the topic is the same: ${found.map { it.text }}", found.all { roleOf(env, it.passage.block) in recalled })
        assertTrue("some ideas are missing", missed.isNotEmpty())
    }

    @Test
    fun `word order and inflection do not matter`() {
        val env = Env()
        val ideas = env.compare("").ideas
        // Each idea told backwards, words in the wrong order.
        val backwards = ideas.joinToString(". ") { idea -> idea.text.trimEnd('.').split(" ").reversed().joinToString(" ") }
        val result = env.compare(backwards)
        assertTrue("found ${result.ideas.count { it.found }} of ${result.ideas.size}", result.ideas.all { it.found })
        // The same ideas with plural and singular swapped.
        val inflected = ideas.joinToString(" ") { it.text.replace("souvenirs", "souvenir").replace("études", "étude").replace("étudiants", "étudiant").replace("minutes", "minute") }
        assertTrue(env.compare(inflected).ideas.all { it.found })
    }

    @Test
    fun `text that has nothing to do with the document finds nothing`() {
        val env = Env()
        val result = env.compare(unrelated)
        assertTrue(result.ideas.isNotEmpty())
        assertTrue(result.ideas.none { it.found })
        // A list of the topic's words is not a recall of its ideas.
        val keywords = env.compare("Le sommeil, la mémoire, les études, la sieste, la nuit.")
        assertTrue("found ${keywords.ideas.count { it.found }}", keywords.ideas.count { it.found } <= 1)
    }

    @Test
    fun `a blank recall finds nothing and asks nothing of a model`() {
        val llm = local(Models.honest("fr") { "1, 2, 3" })
        val env = Env(llm = llm)
        for (text in listOf("", "   ", "\n\t ")) {
            val result = env.compare(text)
            assertTrue(result.ideas.isNotEmpty())
            assertTrue(result.ideas.none { it.found })
            assertEquals(AiEngineKind.RULES, result.engine)
        }
        assertTrue("the document is not sent to a model for nothing", llm.requests.isEmpty())
    }

    @Test
    fun `the result is stored with what the person wrote`() {
        val env = Env()
        env.now = 5_000L
        val result = env.compare("Le sommeil consolide les souvenirs.", mode = AnswerMode.DICTATED, session = 42L)
        assertTrue(result.id > 0)
        assertEquals(42L, result.sessionId)
        assertEquals(AnswerMode.DICTATED, result.mode)
        assertEquals("Le sommeil consolide les souvenirs.", result.text)
        assertEquals(5_000L, result.createdAt)
        assertEquals(env.id, result.documentId)
        assertEquals(result, runBlocking { env.recallStore.latest(env.id) })
        env.compare("autre", session = null)
        assertEquals(2, env.recallStore.all().size)
        assertNull(env.recallStore.all().last().sessionId)
    }

    @Test
    fun `a document that is gone gives an empty result that is not stored`() {
        val env = Env()
        val result = runBlocking { env.recall.compare("absent", null, "Mon rappel", AnswerMode.TYPED, PlanFocus.WHOLE_DOCUMENT) }
        assertTrue(result.ideas.isEmpty())
        assertEquals("Mon rappel", result.text)
        assertEquals(0, env.recallStore.all().size)
    }

    @Test
    fun `with a model the ideas are its verified choices and it tells which are in the recall`() {
        val llm = local(Models.honest("fr") { "1, 3" })
        val env = Env(llm = llm)
        val result = env.compare("Je me souviens du rôle du sommeil, de la sieste et des effets de la privation de sommeil sur la mémoire.")
        assertEquals(AiEngineKind.LOCAL_MODEL, result.engine)
        assertTrue(result.ideas.size in 5..10)
        assertEquals(listOf(true, false, true), result.ideas.take(3).map { it.found })
        assertTrue(result.ideas.drop(3).none { it.found })
        for (idea in result.ideas) {
            assertEquals(env.textAt(idea.passage.block, idea.passage.start, idea.passage.end), idea.text)
            assertTrue(env.sentences().any { it == idea.text })
        }
        val judgement = llm.requests.last().prompt
        assertTrue("the ideas are numbered for the model", judgement.contains("1. ") && judgement.contains("3. "))
        assertTrue(judgement.contains("Je me souviens du rôle du sommeil"))
        assertTrue(llm.requests.dropLast(1).all { it.temperature <= 0.3f })
    }

    @Test
    fun `invented citations of a model are not kept and the rules complete the ideas`() {
        val honest = Models.honest("fr") { "AUCUNE" }
        val llm =
            local { request ->
                if (Models.isIdeas(request.prompt)) {
                    "IDEE: une idée\nCITATION: Le sommeil des dauphins dure exactement trois heures par jour selon une étude entièrement inventée." +
                        "\n\nIDEE: une autre\nCITATION: Les baleines bleues dorment debout dans les eaux froides de l'Atlantique nord chaque hiver."
                } else {
                    honest(request)
                }
            }
        val env = Env(llm = llm)
        val result = env.compare("Quelques mots écrits de mémoire sur le sommeil et la sieste, rien de plus.")
        assertTrue("${result.ideas.size} ideas", result.ideas.size in 5..10)
        assertTrue(result.ideas.none { it.text.contains("dauphins") || it.text.contains("baleines") })
        assertTrue(result.ideas.all { idea -> env.sentences().any { it == idea.text } })
        assertEquals("the model still judges what was kept", AiEngineKind.LOCAL_MODEL, result.engine)
    }

    @Test
    fun `when the model cannot be read with confidence the rules judge`() {
        val recall = abstractAndConclusion
        val expected = Env().compare(recall).ideas.map { it.found }
        for (reply in listOf("Les idées 1 et 2 sont présentes car le lecteur parle du sommeil.", "1, 99", "", "peut-être 1", "1\n2", "3, 3, x")) {
            val env = Env(llm = local(Models.honest("fr") { reply }))
            val result = env.compare(recall)
            assertEquals("reply <$reply>", AiEngineKind.RULES, result.engine)
            assertEquals(expected.size, result.ideas.size)
        }
        // A reply that claims more ideas than the few words written could hold is not believed either.
        val short = Env(llm = local(Models.honest("fr") { "1, 2, 3, 4, 5" }))
        val result = short.compare("Le sommeil aide.")
        assertEquals(AiEngineKind.RULES, result.engine)
        assertTrue(result.ideas.none { it.found })
    }

    @Test
    fun `a model that finds none is believed`() {
        val env = Env(llm = local(Models.honest("fr") { "AUCUNE" }))
        val result = env.compare(abstractAndConclusion)
        assertEquals(AiEngineKind.LOCAL_MODEL, result.engine)
        assertTrue(result.ideas.none { it.found })
    }

    @Test
    fun `a model that fails is asked once and the rules do everything`() {
        val llm = local { throw LlmException(LlmFailure.NETWORK, "hors ligne") }
        val env = Env(llm = llm)
        val result = env.compare(abstractAndConclusion)
        assertEquals(AiEngineKind.RULES, result.engine)
        assertEquals("one try, then nothing more", 1, llm.requests.size)
        assertTrue(result.ideas.size in 5..10)
        assertTrue(result.ideas.any { it.found })
    }

    @Test
    fun `the cloud is named when it judged`() {
        val env = Env(llm = ScriptedLlm(AiEngineKind.CLOUD, Models.honest("fr") { "2" }))
        val result = env.compare("Le sommeil protège les souvenirs et les consolide pendant la nuit entière.")
        assertEquals(AiEngineKind.CLOUD, result.engine)
        assertEquals(listOf(false, true), result.ideas.take(2).map { it.found })
    }

    @Test
    fun `an english document and an english recall`() {
        val env = Env(Articles.englishBlocks, "en")
        val ideas = env.compare("").ideas
        assertTrue(ideas.size in 5..10)
        val recall = "Most studies found that readers understand long informational texts slightly better on paper than on screen. In conclusion paper keeps a small advantage for long texts, and it grows when time is short."
        val result = env.compare(recall)
        assertTrue(result.ideas.any { it.found })
        assertFalse(env.compare("I baked an apple pie yesterday for my friends and we watched a film.").ideas.any { it.found })
        assertNotNull(result)
    }

    @Test
    fun `an english model prompt is in english`() {
        val llm = local(Models.honest("en") { "1" })
        val env = Env(Articles.englishBlocks, "en", llm = llm)
        env.compare("Readers understand long texts better on paper than on screens.")
        assertTrue(llm.requests.first().prompt.contains("main idea"))
        assertTrue(llm.requests.last().prompt.contains("Which numbered ideas"))
    }

    @Test
    fun `observe follows the store`() {
        val env = Env()
        env.compare("un premier rappel")
        env.compare("un second rappel")
        val seen: List<RecallResult> = runBlocking { env.recall.observe(env.id).first() }
        assertEquals(2, seen.size)
    }
}
