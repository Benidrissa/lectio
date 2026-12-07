package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.QuestionKind
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.countWords
import io.github.benidrissa.lectio.text.Words
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules engine: no model, everything built from the text itself. */
class RuleQuestionsTest {
    private fun french() = Env(Articles.frenchBlocks, "fr")

    private fun english() = Env(Articles.englishBlocks, "en")

    private fun Env.assertTiedToText(questions: List<Question>) {
        for (q in questions) {
            assertTrue("block ${q.passage.block} exists", q.passage.block in content.blocks.indices)
            val block = content.blocks[q.passage.block]
            assertTrue("range of ${q.text}", q.passage.start in 0 until q.passage.end && q.passage.end <= block.text.length)
            assertEquals("the quote is the text at the passage", block.text.substring(q.passage.start, q.passage.end), q.quote)
            assertEquals("the passage lies in the section of the question", q.section, block.section)
            assertTrue("a passage of running text", block.kind.name == "PARAGRAPH")
        }
    }

    @Test
    fun `the french article has the length the brief asks for`() {
        val words = Articles.frenchBlocks.filter { it.kind.name == "PARAGRAPH" }.sumOf { countWords(it.text) }
        assertTrue("$words words", words >= 800)
    }

    @Test
    fun `without a model every question is tied to a passage that exists, french`() {
        val env = french()
        val progress = env.generate(max = 12)
        val done = env.done(progress)
        assertEquals(AiEngineKind.RULES, done.engine)
        assertEquals(0, done.rejected)
        assertEquals(env.stored().size, done.created)
        assertTrue("some questions", done.created >= 6)
        env.assertTiedToText(env.stored())
        assertTrue(env.stored().all { it.origin == AiEngineKind.RULES })
        assertTrue(env.stored().all { it.documentId == env.id && it.createdAt == 1_000L && it.id > 0 })
        assertTrue(env.stored().all { it.guess == null && !it.revealed && !it.flagged && it.guessWasRight == null })
    }

    @Test
    fun `without a model every question is tied to a passage that exists, english`() {
        val env = english()
        val done = env.done(env.generate(max = 12))
        assertTrue(done.created >= 6)
        env.assertTiedToText(env.stored())
        assertTrue("english wording", env.stored().all { q -> q.text.startsWith("Fill in the blank") || q.text.startsWith("According to the text") || q.text.startsWith("In your view") })
    }

    @Test
    fun `the number of questions never exceeds the budget and every section gets one while it lasts`() {
        for (max in listOf(1, 2, 3, 5, 7, 8, 12, 20, 40)) {
            val env = french()
            val done = env.done(env.generate(max = max))
            assertTrue("budget $max gave ${done.created}", done.created <= max)
            assertEquals(env.stored().size, done.created)
            if (max in 7..40) {
                val sections = env.stored().map { it.section }.toSet()
                assertEquals("budget $max: one question at least in each of the 7 sections", 7, sections.size)
            }
        }
        val env = french()
        val done = env.done(env.generate(max = 7))
        assertEquals("seven questions for seven sections: one each", 7, done.created)
        assertEquals(7, env.stored().map { it.section }.toSet().size)
    }

    @Test
    fun `longer sections get more questions`() {
        val env = french()
        env.generate(max = 14)
        val bySection = env.stored().groupingBy { it.section }.eachCount()
        val words = env.content.sections.associate { it.index to it.wordCount }
        val longest = bySection.keys.maxBy { words.getValue(it) }
        val shortest = bySection.keys.minBy { words.getValue(it) }
        assertTrue("${bySection[longest]} for the longest, ${bySection[shortest]} for the shortest", bySection.getValue(longest) >= bySection.getValue(shortest))
    }

    @Test
    fun `questions are varied and never duplicated`() {
        val env = french()
        env.generate(max = 12)
        val questions = env.stored()
        assertTrue("kinds: ${questions.map { it.kind }.toSet()}", questions.map { it.kind }.toSet().size >= 3)
        assertEquals("no two identical questions", questions.size, questions.map { Words.fold(it.text) }.toSet().size)
        assertEquals("never two questions on the same sentence", questions.size, questions.map { it.passage }.toSet().size)
        assertEquals(questions.size, questions.map { it.answer to it.passage.block }.toSet().size)
    }

    @Test
    fun `a cloze has one blank, the answer is the removed words and nothing gives it away`() {
        for (env in listOf(french(), english())) {
            env.generate(max = 40)
            val clozes = env.stored().filter { it.text.contains(BLANK) }
            assertTrue("clozes in ${env.language}: ${clozes.size}", clozes.size >= 5)
            for (q in clozes) {
                assertEquals("one blank only: ${q.text}", 1, q.text.split(BLANK).size - 1)
                val opening = if (env.language == "fr") "«$NBSP" else "“"
                val closing = if (env.language == "fr") "$NBSP»" else "”"
                val shown = q.text.substringAfter(opening).substringBeforeLast(closing)
                assertEquals("the answer fills the blank and gives back the sentence", q.quote, shown.replace(BLANK, q.answer))
                assertFalse("never the first word: ${q.text}", shown.startsWith(BLANK))
                assertTrue("an answer", q.answer.isNotBlank())
                val lex = Lexicon.of(env.language)
                val answerWords = Words.tokens(q.answer)
                assertFalse("not a stop word: ${q.answer}", answerWords.all { lex.isStop(it) })
                val visible = Words.stems(shown.replace(BLANK, " "), env.language).toSet()
                val hidden = Words.stems(q.answer, env.language).filter { w -> !lex.isStop(w) }
                assertTrue("the answer '${q.answer}' is not visible in: ${q.text}", hidden.none { it in visible })
            }
        }
    }

    @Test
    fun `definitions ask what the term is and answer with the sentence`() {
        val env = french()
        env.generate(max = 40)
        val definitions = env.stored().filter { it.text.startsWith("D'après le texte") }
        assertTrue("definitions: ${env.stored().map { it.text }}", definitions.isNotEmpty())
        assertTrue(definitions.all { it.kind == QuestionKind.CONCEPTUAL && it.answer == it.quote })
        val consolidation = definitions.firstOrNull { it.text.contains("consolidation mnésique") }
        assertEquals("D'après le texte, qu'est-ce que la consolidation mnésique$NBSP?", consolidation?.text)
        val memory = definitions.firstOrNull { it.text.contains("mémoire de travail") }
        assertEquals("D'après le texte, qu'est-ce que la mémoire de travail$NBSP?", memory?.text)
        val english = english()
        english.generate(max = 40)
        val what = english.stored().firstOrNull { it.text == "According to the text, what is reading comprehension?" }
        assertEquals("Reading comprehension is the ability to build a coherent mental picture of what a text says.", what?.answer)
    }

    @Test
    fun `comparisons are asked as a comparison or as a blank on the second term`() {
        val env = french()
        env.generate(max = 40)
        val comparisons = env.stored().filter { it.kind == QuestionKind.COMPARISON }
        assertTrue("comparisons: ${comparisons.size}", comparisons.size >= 3)
        val pair = comparisons.firstOrNull { it.text.startsWith("Selon le texte, comment se comparent") }
        assertEquals("Selon le texte, comment se comparent la sieste courte et la nuit complète$NBSP?", pair?.text)
        assertEquals("La sieste courte est moins efficace que la nuit complète.", pair?.answer)
        val clozes = comparisons.filter { it.text.contains(BLANK) }
        assertTrue("a cloze marked as a comparison", clozes.isNotEmpty())
        // The blank sits after the comparison cue, on the second term.
        for (q in clozes) {
            val cues = listOf("que", "contrairement", "alors que", "tandis que", "plutôt que", "en revanche", "par rapport")
            val before = q.text.substringBefore(BLANK).lowercase()
            assertTrue("a cue before the blank: ${q.text}", cues.any { before.contains(it) })
        }
        val contrast = english().apply { generate(max = 40) }.stored().filter { it.kind == QuestionKind.COMPARISON }
        assertTrue(contrast.isNotEmpty())
    }

    @Test
    fun `a heading is predicted at most once per section and only when it says something`() {
        val env = french()
        env.generate(max = 40)
        val headings = env.stored().filter { it.text.startsWith("Selon vous, que va montrer la partie") }
        assertTrue("headings: ${env.stored().map { it.text }}", headings.isNotEmpty())
        assertEquals("one per section at most", headings.size, headings.map { it.section }.toSet().size)
        val titles = headings.map { it.text.substringAfter("«$NBSP").substringBefore("$NBSP»") }
        assertTrue(titles.toString(), titles.containsAll(listOf("Le sommeil et la consolidation des souvenirs")))
        val uninformative = listOf("Résumé", "Introduction", "Recommandations", "Conclusion")
        assertTrue("no question for ${titles}", titles.none { it in uninformative })
        for (q in headings) {
            assertEquals(QuestionKind.CONCEPTUAL, q.kind)
            assertEquals("the answer is the key sentence", q.quote, q.answer)
            assertTrue(q.text.endsWith("$NBSP»$NBSP?"))
        }
    }

    @Test
    fun `no question rests on a sentence that leans on the one before`() {
        val env = french()
        env.generate(max = 40)
        val bad = setOf("il", "elle", "ils", "elles", "cela", "ceci", "ce", "cet", "cette", "ces", "celui", "celle", "ceux", "mais", "donc", "car")
        for (q in env.stored()) {
            val first = Words.fold(Words.tokens(q.quote).first())
            assertFalse("'${q.quote}' starts with $first", first in bad)
        }
        val en = english()
        en.generate(max = 40)
        val badEn = setOf("it", "they", "he", "she", "this", "that", "these", "those", "but", "so")
        for (q in en.stored()) assertFalse(q.quote, Words.tokens(q.quote).first() in badEn)
    }

    @Test
    fun `a blank is never put in a sentence that refers to something it does not name`() {
        val env = french()
        env.generate(max = 40)
        // "Contrairement à la sieste courte, elle contient du sommeil lent profond": « elle » has no antecedent in the question.
        assertTrue(env.stored().none { it.quote.startsWith("Contrairement à la sieste courte, elle") && it.text.contains(BLANK) })
    }

    @Test
    fun `whole document skips front matter, references, appendix and exercises`() {
        val env = french()
        env.generate(max = 40)
        val skipped = setOf(SectionRole.FRONT_MATTER, SectionRole.REFERENCES, SectionRole.APPENDIX, SectionRole.EXERCISES)
        val roles = env.content.sections.associate { it.index to it.role }
        assertTrue(env.stored().none { roles.getValue(it.section) in skipped })
        assertTrue("the document does have those sections", roles.values.containsAll(listOf(SectionRole.REFERENCES, SectionRole.APPENDIX, SectionRole.EXERCISES)))
        assertTrue(env.stored().none { it.quote.contains("Scribner") || it.quote.contains("questionnaire") || it.quote.startsWith("Expliquez") })
    }

    @Test
    fun `key sections stay in the key sections`() {
        val env = french()
        val progress = env.generate(PlanFocus.KEY_SECTIONS, 6)
        val keys = setOf(SectionRole.ABSTRACT, SectionRole.SUMMARY, SectionRole.CONCLUSION, SectionRole.RECOMMENDATIONS)
        val roles = env.content.sections.associate { it.index to it.role }
        assertTrue(env.stored().isNotEmpty())
        assertTrue("only key sections: ${env.stored().map { roles[it.section] }}", env.stored().all { roles.getValue(it.section) in keys })
        assertEquals("the abstract, the recommendations and the conclusion", 3, env.stored().map { it.section }.toSet().size)
        assertEquals(6, env.done(progress).created)
        env.assertTiedToText(env.stored())
    }

    @Test
    fun `without a key section the first and the last text sections are used`() {
        val env = Env(Articles.plainBlocks, "fr")
        env.generate(PlanFocus.KEY_SECTIONS, 6)
        val titles = env.stored().map { env.content.sections[it.section].title }.toSet()
        assertEquals(setOf("Le printemps", "L'hiver"), titles)
    }

    @Test
    fun `generating twice adds nothing`() {
        val env = french()
        val first = env.done(env.generate(max = 12))
        val before = env.stored()
        val second = env.done(env.generate(max = 12))
        assertEquals(0, second.created)
        assertEquals(0, second.rejected)
        assertEquals(before, env.stored())
        assertTrue(first.created > 0)
        // A wider scope later only fills the sections that have nothing yet.
        val key = Env(Articles.frenchBlocks, "fr")
        key.generate(PlanFocus.KEY_SECTIONS, 3)
        val keyQuestions = key.stored()
        key.generate(PlanFocus.WHOLE_DOCUMENT, 12)
        assertTrue(key.stored().containsAll(keyQuestions))
        assertEquals(12, key.stored().size)
        assertEquals("no duplicated passage", key.stored().size, key.stored().map { it.passage }.toSet().size)
    }

    @Test
    fun `progress is reported section by section and ends with Done`() {
        val env = french()
        val progress = env.generate(max = 12)
        val working = progress.filterIsInstance<GenerationProgress.Working>()
        assertTrue(progress.last() is GenerationProgress.Done)
        assertEquals(0, working.first().sectionsDone)
        assertEquals(working.first().sectionsTotal, working.last().sectionsDone)
        assertTrue(working.zipWithNext().all { (a, b) -> b.sectionsDone == a.sectionsDone + 1 && a.sectionsTotal == b.sectionsTotal })
        assertTrue(working.all { it.engine == AiEngineKind.RULES })
        assertEquals(7, working.first().sectionsTotal)
    }

    @Test
    fun `an unknown language falls back on what the text is written in`() {
        val env = Env(Articles.englishBlocks, "en", declaredLanguage = "und")
        env.generate(max = 12)
        assertTrue(env.stored().isNotEmpty())
        assertTrue(env.stored().all { it.text.startsWith("Fill in") || it.text.startsWith("According") || it.text.startsWith("In your view") })
    }

    @Test
    fun `a missing document, an empty budget and a text-less document are handled`() {
        val env = french()
        val missing = runBlocking { env.questions.generate("nope", PlanFocus.WHOLE_DOCUMENT, 12).toList() }
        assertTrue(missing.single() is GenerationProgress.Failed)
        val none = env.done(env.generate(max = 0))
        assertEquals(0, none.created)
        assertEquals(0, env.stored().size)
        val empty = Env(listOf(RawBlock(BlockKind.HEADING, "Titre seul", 1)), "fr")
        val failed = empty.generate(max = 5).single()
        assertTrue(failed is GenerationProgress.Failed)
        assertTrue((failed as GenerationProgress.Failed).reason.isNotBlank())
    }
}
