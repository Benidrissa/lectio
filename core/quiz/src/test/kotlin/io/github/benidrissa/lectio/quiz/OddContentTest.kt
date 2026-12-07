package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.Section
import io.github.benidrissa.lectio.model.SectionRole
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Content as a parser may leave it when something went wrong: the services answer with the contract's values, never an exception. */
class OddContentTest {
    private val long = "Le sommeil consolide les souvenirs " + "et protège la mémoire de travail ".repeat(400) + "pendant la nuit."

    private val blocks =
        listOf(
            Block(0, BlockKind.HEADING, "Un chapitre étrange", level = 1, section = 0),
            // Sentence starts that are not increasing, and out of range.
            Block(1, BlockKind.PARAGRAPH, "La consolidation protège les souvenirs récents pendant le sommeil profond de la nuit. Elle dure plusieurs heures.", sentenceStarts = listOf(5, 3, 9999), section = 0),
            Block(2, BlockKind.PARAGRAPH, "", section = 0),
            Block(3, BlockKind.PARAGRAPH, "   \n  ", section = 0),
            Block(4, BlockKind.PARAGRAPH, long, section = 0),
            Block(5, BlockKind.PARAGRAPH, "Une étude de 2019 a comparé deux groupes de quarante étudiants qui apprenaient une liste de mots pendant une semaine entière.", section = 0),
            Block(6, BlockKind.PARAGRAPH, "Les participants du premier groupe ont retrouvé 85 % des mots alors que ceux du second n'en ont retrouvé que 60 % le lendemain.", section = 0),
        )

    private val content =
        DocumentContent(
            blocks,
            listOf(
                Section(0, "Un chapitre étrange", 1, SectionRole.BODY, 0, 6, 900),
                // A section whose blocks are not in the document, and one whose range is reversed.
                Section(1, "Fantôme", 2, SectionRole.BODY, 50, 60, 10),
                Section(2, "À l'envers", 2, SectionRole.BODY, 6, 2, 10),
            ),
        )

    private fun env(declared: String = "fr"): Env {
        val env = Env(language = "fr", declaredLanguage = declared)
        env.documents.put(Articles.info("odd", "Étrange", declared, content), content)
        return env
    }

    @Test
    fun `odd content gives questions with valid passages, not an exception`() {
        val env = env("und")
        val progress = runBlocking { env.questions.generate("odd", io.github.benidrissa.lectio.model.PlanFocus.WHOLE_DOCUMENT, 6).toList() }
        assertTrue(progress.last() is GenerationProgress.Done)
        val stored = env.stored().filter { it.documentId == "odd" }
        assertTrue(stored.isNotEmpty())
        for (q in stored) {
            val text = blocks[q.passage.block].text
            assertTrue(q.passage.start >= 0 && q.passage.end <= text.length && q.passage.start < q.passage.end)
            assertEquals(text.substring(q.passage.start, q.passage.end), q.quote)
        }
    }

    @Test
    fun `odd content gives a recall result, not an exception`() {
        val env = env()
        val result = runBlocking { env.recall.compare("odd", null, "Le sommeil protège les souvenirs récents.", AnswerMode.TYPED) }
        assertTrue(result.ideas.all { it.passage.block in blocks.indices })
        assertEquals(io.github.benidrissa.lectio.model.AiEngineKind.RULES, result.engine)
    }

    @Test
    fun `a document without any block gives a French failure and an empty comparison`() {
        val empty = DocumentContent(emptyList(), emptyList())
        val env = Env()
        env.documents.put(Articles.info("vide", "Vide", "fr", empty), empty)
        val progress = runBlocking { env.questions.generate("vide", io.github.benidrissa.lectio.model.PlanFocus.WHOLE_DOCUMENT, 6).toList() }
        assertTrue(progress.last() is GenerationProgress.Failed)
        val result = runBlocking { env.recall.compare("vide", null, "texte", AnswerMode.TYPED) }
        assertTrue(result.ideas.isEmpty())
    }
}
