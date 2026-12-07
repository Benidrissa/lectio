package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.partOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A session works on one chapter of a textbook: questions and ideas come from that part only, and never from what a book prints around its text. */
class PartTest {
    private fun h(text: String, level: Int) = RawBlock(BlockKind.HEADING, text, level)

    private fun p(text: String) = RawBlock(BlockKind.PARAGRAPH, text)

    private val exerciseTexts =
        listOf(
            "Exercice 1. Calculez la masse de glucose produite par la photosynthèse d'une feuille pendant une heure d'ensoleillement.",
            "Expliquez pourquoi les feuilles des arbres paraissent vertes pendant tout l'été.",
            "Pourquoi la chlorophylle absorbe-t-elle surtout la lumière rouge et la lumière bleue du spectre solaire ?",
            "Question 3. Quelle est la fonction des stomates dans la feuille de la plante verte ?",
        )
    private val caption = "Figure 1.2 : Schéma de la chaîne de transport des électrons dans la membrane des thylakoïdes."
    private val hiddenInExercises = "Le thylakoïde héberge les complexes protéiques qui captent la lumière et fabriquent l'énergie chimique de la cellule."
    private val hiddenInTerms = "Le stroma désigne le liquide du chloroplaste où se déroulent les réactions du cycle de Calvin."
    private val hiddenInFormulas = "La photosynthèse transforme six molécules de dioxyde de carbone et six molécules d'eau en une molécule de glucose."

    private val textbook: List<RawBlock> =
        listOf(
            h("Chapitre 1 : La photosynthèse", 1),
            h("Les pigments", 2),
            p(
                "La chlorophylle est le pigment principal des plantes vertes. Elle absorbe surtout la lumière rouge et la lumière bleue, ce qui explique " +
                    "la couleur verte des feuilles. Les carotènes sont des pigments orange qui protègent la cellule contre un excès de lumière.",
            ),
            p(caption),
            p(
                "Une feuille contient environ 3 milligrammes de chlorophylle par gramme de matière fraîche. Contrairement à la chlorophylle, les carotènes " +
                    "ne participent presque pas à la capture de l'énergie lumineuse.",
            ),
            p(exerciseTexts[2]),
            h("Le cycle de Calvin", 2),
            p(
                "Le cycle de Calvin désigne la suite de réactions qui fixent le dioxyde de carbone dans la cellule. Il se déroule dans le stroma du chloroplaste " +
                    "et consomme l'énergie produite pendant la phase lumineuse. Chaque tour du cycle fixe une molécule de dioxyde de carbone.",
            ),
            p(
                "La rubisco est l'enzyme qui catalyse la première étape de la fixation du carbone. Cette enzyme est la protéine la plus abondante de la planète, " +
                    "alors que beaucoup d'autres enzymes restent rares dans la cellule.",
            ),
            h("Résumé des formules", 2),
            p(hiddenInFormulas),
            h("Termes clés", 2),
            p("chlorophylle, stomate, thylakoïde, stroma, glucose, carotène, rubisco"),
            p(hiddenInTerms),
            h("Exercices", 2),
            p(exerciseTexts[0]),
            p(exerciseTexts[1]),
            p(exerciseTexts[3]),
            h("Partie A", 3),
            p(hiddenInExercises),
            p(
                "La phase lumineuse de la photosynthèse produit de l'oxygène et de l'énergie chimique à partir de l'eau et de la lumière solaire reçue.",
            ),
            h("Chapitre 2 : La tectonique des plaques", 1),
            h("Les dorsales océaniques", 2),
            p(
                "Une dorsale océanique est une chaîne de montagnes sous-marines où naît le plancher océanique. Le magma remonte du manteau et se solidifie " +
                    "de part et d'autre de la dorsale. La dorsale atlantique s'écarte d'environ 2 centimètres par an.",
            ),
            p(
                "Les roches du fond de l'océan sont plus jeunes près de la dorsale que loin d'elle. Cette observation a confirmé que les fonds océaniques " +
                    "s'étendent au fil du temps.",
            ),
            h("Les zones de subduction", 2),
            p(
                "Une zone de subduction est une région où une plaque océanique plonge sous une autre plaque. La plaque plongeante fond lentement dans le manteau, " +
                    "alors que la plaque supérieure se soulève en formant une chaîne volcanique. Les séismes les plus puissants se produisent dans ces zones.",
            ),
            p(
                "Les fosses océaniques sont plus profondes que les plaines abyssales voisines. La fosse des Mariannes dépasse onze mille mètres de profondeur, " +
                    "ce qui en fait le point le plus bas de la planète.",
            ),
        )

    private fun env() = Env(textbook, "fr")

    private fun partOfChapter(env: Env, title: String): ReadingPlan {
        val section = env.content.sections.first { it.title.startsWith(title) }
        val part = env.content.partOf(section.index)
        return ReadingPlan(prequestions = true, firstBlock = part.firstBlock, lastBlock = part.lastBlock)
    }

    private fun generate(env: Env, plan: ReadingPlan, max: Int = 10): List<GenerationProgress> =
        runBlocking { env.questions.generate(env.id, plan, max).toList() }

    private fun blocksStarting(env: Env, vararg starts: String): Set<Int> =
        env.content.blocks.filter { block -> starts.any { block.text.startsWith(it) } }.map { it.index }.toSet()

    @Test
    fun `questions for a chapter come from its blocks only`() {
        val env = env()
        val plan = partOfChapter(env, "Chapitre 1")
        val done = env.done(generate(env, plan))
        assertTrue(done.created >= 3)
        assertTrue(env.stored().isNotEmpty())
        for (q in env.stored()) {
            assertTrue("block ${q.passage.block} is outside the part", plan.covers(q.passage.block))
            assertEquals(env.textAt(q.passage.block, q.passage.start, q.passage.end), q.quote)
        }
    }

    @Test
    fun `nothing is built from exercises, printed questions, captions, term lists or a summary of formulas`() {
        val env = env()
        generate(env, partOfChapter(env, "Chapitre 1"), 12)
        val forbidden = blocksStarting(env, *exerciseTexts.toTypedArray(), caption, hiddenInExercises, hiddenInTerms, hiddenInFormulas, "chlorophylle, stomate", "La phase lumineuse")
        assertTrue(forbidden.size >= 8)
        val stored = env.stored()
        assertTrue(stored.isNotEmpty())
        for (q in stored) {
            assertFalse("question built on block ${q.passage.block}: ${q.text}", q.passage.block in forbidden)
            assertFalse(q.text.contains("Figure 1.2"))
        }
        // The model never sees them either.
        val llm = local(Models.honest("fr"))
        val withModel = Env(textbook, "fr", llm = llm)
        generate(withModel, partOfChapter(withModel, "Chapitre 1"), 12)
        val prompts = llm.requests.joinToString("\n") { it.prompt }
        assertFalse(prompts.contains("Calculez la masse"))
        assertFalse(prompts.contains("Figure 1.2"))
        assertFalse(prompts.contains("thylakoïde héberge"))
        assertFalse(prompts.contains("six molécules de dioxyde"))
        assertTrue(llm.requests.isNotEmpty())
    }

    @Test
    fun `questions written for chapter one stay when chapter two is worked on later`() {
        val env = env()
        val first = partOfChapter(env, "Chapitre 1")
        val second = partOfChapter(env, "Chapitre 2")
        generate(env, first, 8)
        val afterFirst = env.stored()
        assertTrue(afterFirst.isNotEmpty())
        // Working on chapter one again adds nothing.
        generate(env, first, 8)
        assertEquals(afterFirst, env.stored())
        val done = env.done(generate(env, second, 8))
        assertTrue(done.created >= 3)
        assertEquals(afterFirst, env.stored().take(afterFirst.size))
        val added = env.stored().drop(afterFirst.size)
        assertTrue(added.all { second.covers(it.passage.block) })
        assertTrue(afterFirst.all { first.covers(it.passage.block) })
        assertEquals(env.stored().size, env.stored().map { it.text }.toSet().size)
    }

    @Test
    fun `the focus applies inside the part and falls back to its first and last text sections`() {
        val env = env()
        val plan = partOfChapter(env, "Chapitre 2").copy(focus = PlanFocus.KEY_SECTIONS)
        generate(env, plan, 6)
        val sections = env.stored().map { env.content.sections[it.section].title }.toSet()
        assertEquals(setOf("Les dorsales océaniques", "Les zones de subduction"), sections)
        // A part with one text section only: that one.
        val one = Env(textbook, "fr")
        val onePlan = partOfChapter(one, "Les zones de subduction").copy(focus = PlanFocus.KEY_SECTIONS)
        generate(one, onePlan, 6)
        assertEquals(setOf("Les zones de subduction"), one.stored().map { one.content.sections[it.section].title }.toSet())
    }

    @Test
    fun `a plan without a part still covers the whole document, and the older overload agrees`() {
        val whole = env()
        generate(whole, ReadingPlan(prequestions = true), 12)
        val old = env()
        old.generate(PlanFocus.WHOLE_DOCUMENT, 12)
        assertEquals(old.stored().map { it.passage }, whole.stored().map { it.passage })
        val titles = whole.stored().map { whole.content.sections[it.section].title }.toSet()
        assertTrue(titles.any { it.startsWith("Les dorsales") } && titles.any { it.startsWith("Les pigments") })
        assertTrue(titles.none { it == "Exercices" || it == "Termes clés" || it == "Résumé des formules" || it == "Partie A" })
    }

    @Test
    fun `a part that holds only exercises or is out of range fails with a French sentence`() {
        val env = env()
        val exercises = env.content.sections.first { it.title == "Exercices" }
        val only = ReadingPlan(firstBlock = exercises.firstBlock, lastBlock = exercises.lastBlock)
        val failed = generate(env, only).last() as GenerationProgress.Failed
        assertTrue(failed.reason.contains("texte"))
        val outside = ReadingPlan(firstBlock = 10_000, lastBlock = 20_000)
        assertTrue(generate(env, outside).last() is GenerationProgress.Failed)
        assertTrue(env.stored().isEmpty())
    }

    @Test
    fun `recall ideas come from the part only, and recall of the part is judged against the part`() {
        val env = env()
        val plan = partOfChapter(env, "Chapitre 2")
        val recall =
            "Une dorsale océanique est une chaîne de montagnes sous-marines où naît le plancher océanique, le magma remonte du manteau. " +
                "Dans une zone de subduction une plaque océanique plonge sous une autre plaque."
        val result = runBlocking { env.recall.compare(env.id, 1L, recall, AnswerMode.TYPED, plan) }
        assertTrue(result.ideas.size >= 3)
        for (idea in result.ideas) {
            assertTrue("idea outside the part: ${idea.text}", plan.covers(idea.passage.block))
            assertEquals(idea.text, env.textAt(idea.passage.block, idea.passage.start, idea.passage.end))
        }
        assertTrue(result.ideas.any { it.found })
        assertEquals(AiEngineKind.RULES, result.engine)
        val forbidden = blocksStarting(env, *exerciseTexts.toTypedArray(), caption, hiddenInExercises, hiddenInTerms, hiddenInFormulas)
        val whole = runBlocking { env.recall.compare(env.id, 1L, recall, AnswerMode.TYPED, ReadingPlan()) }
        assertTrue(whole.ideas.none { it.passage.block in forbidden })
        // The older overload keeps working.
        assertTrue(runBlocking { env.recall.compare(env.id, 1L, recall, AnswerMode.TYPED, PlanFocus.WHOLE_DOCUMENT) }.ideas.isNotEmpty())
    }

    @Test
    fun `an English textbook chapter skips its review questions and key terms`() {
        val blocks =
            listOf(
                h("Chapter 4: Memory", 1),
                h("Working memory", 2),
                p(
                    "Working memory is a system with a limited capacity that holds a few items in mind during a task. It is distinct from long-term memory, " +
                        "which stores knowledge for years. Most adults can hold about four chunks of information at once.",
                ),
                p("Figure 4.1: The multi-store model of memory with its three stages."),
                p("Why does working memory have such a limited capacity for new information?"),
                h("Review Questions", 2),
                p("Explain the difference between working memory and long-term memory in your own words."),
                p("Describe one experiment that measured the capacity of working memory in adults."),
                p("Calculate the number of chunks in the following sequence of twelve letters."),
                h("Key Terms", 2),
                p("Working memory is the system that holds a few items in mind during a task, as defined by Baddeley."),
                h("Summary of Formulas", 2),
                p("The capacity of working memory equals four chunks plus or minus one chunk for most healthy adults."),
            )
        val env = Env(blocks, "en")
        val plan = ReadingPlan(prequestions = true, firstBlock = 0, lastBlock = blocks.lastIndex)
        generate(env, plan, 6)
        assertTrue(env.stored().isNotEmpty())
        assertTrue(env.stored().all { env.content.sections[it.section].title == "Working memory" })
        assertTrue(env.stored().none { it.quote.startsWith("Figure") || it.quote.endsWith("?") || it.quote.startsWith("Explain") })
    }

    @Test
    fun `a part of a very long book is answered quickly by the rules`() {
        // 40 chapters of 25 sections of 40 paragraphs: 40 000 blocks and about 560 000 words, built the way the importer does.
        val vocabulary = List(1500) { i -> "mot" + Integer.toString(i, 26).map { ('a' + it.digitToInt(26)) }.joinToString("") }
        val random = java.util.Random(7)
        fun sentence(): String {
            val words = List(11 + random.nextInt(8)) { vocabulary[random.nextInt(vocabulary.size)] }
            return "Le " + words.joinToString(" ") + " reste une idée centrale du chapitre."
        }
        val raw = ArrayList<RawBlock>()
        for (chapter in 1..40) {
            raw.add(h("Chapitre $chapter : sujet ${vocabulary[chapter]}", 1))
            for (section in 1..25) {
                raw.add(h("$chapter.$section Notion ${vocabulary[chapter * 25 + section]}", 2))
                repeat(40) { raw.add(p(sentence() + " " + sentence() + " " + sentence())) }
            }
        }
        val env = Env(raw, "fr")
        assertTrue(env.content.blocks.size > 40_000)
        val section = env.content.sections.first { it.title.startsWith("Chapitre 21") }
        val part = env.content.partOf(section.index)
        val plan = ReadingPlan(prequestions = true, recall = true, firstBlock = part.firstBlock, lastBlock = part.lastBlock)
        val started = System.nanoTime()
        val progress = generate(env, plan, 12)
        val generated = (System.nanoTime() - started) / 1_000_000
        val done = env.done(progress)
        assertEquals(12, done.created)
        assertTrue(env.stored().all { plan.covers(it.passage.block) })
        val recallStarted = System.nanoTime()
        val result = runBlocking { env.recall.compare(env.id, null, "quelque chose", AnswerMode.TYPED, plan) }
        val compared = (System.nanoTime() - recallStarted) / 1_000_000
        assertTrue(result.ideas.size in 5..10)
        assertTrue(result.ideas.all { plan.covers(it.passage.block) })
        println("part of ${part.wordCount} words in a book of ${env.content.blocks.size} blocks: generate $generated ms, compare $compared ms")
        assertTrue("generate took $generated ms", generated < 6_000)
        assertTrue("compare took $compared ms", compared < 6_000)
    }
}
