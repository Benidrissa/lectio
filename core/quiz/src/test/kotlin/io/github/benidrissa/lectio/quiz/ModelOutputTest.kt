package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.QuestionKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelOutputTest {
    @Test
    fun `reads the strict format`() {
        val reply =
            """
            Q: Quelle est la durée de la sieste ?
            R: Vingt minutes
            CITATION: Une sieste de vingt minutes améliore l'attention.
            TYPE: FACTUEL

            Q: Pourquoi dormir ?
            R: Pour consolider les souvenirs
            CITATION: Le sommeil consolide les souvenirs récents.
            TYPE: CONCEPTUEL
            """.trimIndent()
        val blocks = ModelOutput.blocks(reply)
        assertEquals(2, blocks.size)
        assertEquals("Quelle est la durée de la sieste ?", blocks[0].head)
        assertEquals("Vingt minutes", blocks[0].answer)
        assertEquals("Une sieste de vingt minutes améliore l'attention.", blocks[0].citation)
        assertEquals("FACTUEL", blocks[0].type)
        assertEquals("Pourquoi dormir ?", blocks[1].head)
    }

    @Test
    fun `survives numbering, bold, extra spaces, a preamble and quotes`() {
        val reply =
            """
            Voici les questions demandées :

            1. **Q :**   Quelle différence entre la sieste et la nuit ?
               **R :** La nuit est plus efficace
               **CITATION :** « La sieste courte est moins efficace que la nuit complète. »
               **TYPE :** comparaison

            2) Q: Combien d'étudiants ?
               R:  48
               CITATION: "Une étude menée auprès de 48 étudiants a comparé deux groupes."

            J'espère que ces questions vous aideront.
            """.trimIndent()
        val blocks = ModelOutput.blocks(reply)
        assertEquals(2, blocks.size)
        assertEquals("Quelle différence entre la sieste et la nuit ?", blocks[0].head)
        assertEquals("La nuit est plus efficace", blocks[0].answer)
        assertEquals("« La sieste courte est moins efficace que la nuit complète. »", blocks[0].citation)
        assertEquals("comparaison", blocks[0].type)
        assertEquals("Combien d'étudiants ?", blocks[1].head)
        assertEquals("48", blocks[1].answer)
        assertNull("a missing TYPE stays missing", blocks[1].type)
        // The closing remark is a continuation of the last field, never a block of its own.
        assertEquals(2, blocks.size)
    }

    @Test
    fun `reads english labels and blocks without blank lines`() {
        val reply = "Question 1: Why?\nAnswer: Because\nSource: Paper is better.\nQuestion 2: How?\nAnswer: By reading\nSource: Readers should read."
        val blocks = ModelOutput.blocks(reply)
        assertEquals(2, blocks.size)
        assertEquals("Why?", blocks[0].head)
        assertEquals("Because", blocks[0].answer)
        assertEquals("Paper is better.", blocks[0].citation)
        assertEquals("How?", blocks[1].head)
    }

    @Test
    fun `joins a value that the model wrapped on two lines`() {
        val reply = "Q: Quelle est la phrase\nqui compare la sieste et la nuit ?\nR: La nuit\nCITATION: La sieste courte est moins efficace\nque la nuit complète."
        val block = ModelOutput.blocks(reply).single()
        assertEquals("Quelle est la phrase qui compare la sieste et la nuit ?", block.head)
        assertEquals("La sieste courte est moins efficace que la nuit complète.", block.citation)
    }

    @Test
    fun `a label met twice starts a new block even without a question`() {
        val reply = "IDEE: premier\nCITATION: Phrase une du texte original ici.\nCITATION: Phrase deux du texte original ici."
        val blocks = ModelOutput.blocks(reply)
        assertEquals(2, blocks.size)
        assertNull(blocks[1].head)
    }

    @Test
    fun `nothing parsable gives no block and never throws`() {
        assertTrue(ModelOutput.blocks("").isEmpty())
        assertTrue(ModelOutput.blocks("Je ne sais pas répondre à cette demande.").isEmpty())
        assertTrue(ModelOutput.blocks("\n\n   \n").isEmpty())
    }

    @Test
    fun `cleans the quotes, ellipses and brackets around a citation`() {
        assertEquals("La nuit est longue.", ModelOutput.cleanCitation("« La nuit est longue. »"))
        assertEquals("La nuit est longue.", ModelOutput.cleanCitation("\"La nuit est longue.\""))
        assertEquals("La nuit est longue.", ModelOutput.cleanCitation("“…La nuit est longue.…”"))
        assertEquals("La nuit est longue", ModelOutput.cleanCitation("[...] La nuit est longue [...]"))
        assertEquals("la deuxième partie est la plus longue", ModelOutput.cleanCitation("début ... la deuxième partie est la plus longue ... fin"))
    }

    @Test
    fun `maps the kinds a model names`() {
        assertEquals(QuestionKind.COMPARISON, ModelOutput.kindOf("COMPARAISON"))
        assertEquals(QuestionKind.COMPARISON, ModelOutput.kindOf("comparison"))
        assertEquals(QuestionKind.CONCEPTUAL, ModelOutput.kindOf("Conceptuel"))
        assertEquals(QuestionKind.FACTUAL, ModelOutput.kindOf("factuelle"))
        assertNull(ModelOutput.kindOf(null))
        assertNull(ModelOutput.kindOf("autre chose"))
        assertEquals(QuestionKind.COMPARISON, ModelOutput.inferKind("Quelle est la différence entre A et B ?", true))
        assertEquals(QuestionKind.CONCEPTUAL, ModelOutput.inferKind("Pourquoi le sommeil aide-t-il ?", true))
        assertEquals(QuestionKind.FACTUAL, ModelOutput.inferKind("Combien d'étudiants ?", true))
        assertEquals(QuestionKind.COMPARISON, ModelOutput.inferKind("What is the difference between paper and screens?", false))
    }

    @Test
    fun `reads the numbers of a judgement strictly`() {
        assertEquals(listOf(1, 3), ModelOutput.numbers("1, 3", 5))
        assertEquals(listOf(1, 3), ModelOutput.numbers("3,1", 5))
        assertEquals(listOf(2), ModelOutput.numbers("2", 5))
        assertEquals(listOf(1, 2, 4), ModelOutput.numbers("Réponse : 1, 2 et 4.", 5))
        assertEquals(listOf(1, 2), ModelOutput.numbers("[1, 2]", 5))
        assertEquals(listOf(1, 5), ModelOutput.numbers("**1, 5**", 5))
        assertEquals(emptyList<Int>(), ModelOutput.numbers("AUCUNE", 5))
        assertEquals(emptyList<Int>(), ModelOutput.numbers("Aucune.", 5))
        assertEquals(emptyList<Int>(), ModelOutput.numbers("none", 5))
    }

    @Test
    fun `any doubt in a judgement gives null so that the rules decide`() {
        assertNull(ModelOutput.numbers("", 5))
        assertNull(ModelOutput.numbers("Je pense que 1 et 3 sont présentes.", 5))
        assertNull(ModelOutput.numbers("1, 3 car elles sont citées", 5))
        assertNull("out of range", ModelOutput.numbers("1, 7", 5))
        assertNull("zero is not an idea", ModelOutput.numbers("0, 1", 5))
        assertNull("two lines", ModelOutput.numbers("1\n2", 5))
        assertNull(ModelOutput.numbers("beaucoup", 5))
    }
}
