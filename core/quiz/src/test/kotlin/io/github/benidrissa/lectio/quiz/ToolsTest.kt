package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.QuestionKind
import io.github.benidrissa.lectio.model.RawBlock
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The small parts: sharing a budget, cutting into chunks, matching stems, recognising sentence shapes. */
class ToolsTest {
    @Test
    fun `a budget is shared at least one each while it lasts`() {
        assertArrayEquals(intArrayOf(1, 1, 1), distribute(3, listOf(10, 10, 10)))
        assertArrayEquals(intArrayOf(0, 0, 0), distribute(0, listOf(10, 10, 10)))
        assertEquals(12, distribute(12, listOf(500, 100, 300, 50, 50)).sum())
        assertTrue(distribute(12, listOf(500, 100, 300, 50, 50)).all { it >= 1 })
        val shares = distribute(10, listOf(900, 100))
        assertTrue("${shares.toList()}", shares[0] > shares[1] && shares.sum() == 10)
        // Fewer questions than sections: the longest sections come first.
        assertArrayEquals(intArrayOf(1, 0, 1, 0), distribute(2, listOf(300, 50, 200, 100)))
        assertArrayEquals(intArrayOf(), distribute(5, emptyList()))
    }

    @Test
    fun `a cap limits what one entry takes`() {
        val shares = distribute(8, listOf(1000, 10, 10), cap = 3)
        assertTrue(shares.toList().toString(), shares.all { it <= 3 } && shares.sum() == 8)
        // The priority decides who gets the first units when the total is short.
        assertArrayEquals(intArrayOf(0, 1, 0), distribute(1, listOf(900, 10, 500), priority = listOf(0, 1, 0)))
    }

    @Test
    fun `chunks hold about 900 words and whole paragraphs`() {
        val env = Env(Articles.longBlocks(paragraphs = 30, wordsEach = 120), "fr")
        val index = DocIndex(env.content, "fr")
        val section = index.sections.single()
        val chunks = Chunker.chunks(section)
        assertTrue(chunks.size in 3..5)
        assertEquals(section.words, chunks.sumOf { it.words })
        assertTrue(chunks.all { it.words in 300..1_100 })
        val paragraphs = section.blocks.map { it.text }.toSet()
        assertTrue(chunks.all { chunk -> chunk.text.split("\n\n").all { it in paragraphs } })
        val small = DocIndex(Articles.content(Articles.frenchBlocks, "fr"), "fr").sections.map { Chunker.chunks(it).size }
        assertTrue("short sections are sent whole", small.all { it == 1 })
    }

    @Test
    fun `a paragraph larger than a chunk is cut on sentences`() {
        val sentence = "Le sommeil consolide les souvenirs récents pendant la nuit entière et il protège la mémoire. "
        val huge = sentence.repeat(120)
        val env = Env(listOf(RawBlock(BlockKind.HEADING, "Titre", 1), RawBlock(BlockKind.PARAGRAPH, huge.trim())), "fr")
        val chunks = Chunker.chunks(DocIndex(env.content, "fr").sections.single())
        assertTrue("${chunks.size} chunks", chunks.size >= 2)
        assertTrue(chunks.all { it.words <= 1_100 })
    }

    @Test
    fun `stems that differ by inflection or a typo are close`() {
        assertTrue(StemMatch.close("souvenir", "souvenir"))
        assertTrue(StemMatch.close("retenir", "retenu"))
        assertTrue(StemMatch.close("consolid", "consolidation"))
        assertTrue(StemMatch.close("memoir", "memoire"))
        assertTrue("one letter wrong", StemMatch.close("apprentissage", "apprentisage"))
        assertFalse(StemMatch.close("sommeil", "sieste"))
        assertFalse(StemMatch.close("test", "testy"))
        assertFalse(StemMatch.close("mot", "moto"))
    }

    @Test
    fun `figures written with separators are the same figure`() {
        assertEquals("3000 mots", Passages.normalizeNumbers("3 000 mots"))
        assertEquals("12345678", Passages.normalizeNumbers("12\u00A0345\u202F678"))
        assertEquals("a year followed by a number is not one figure", "en 2009 100 personnes", Passages.normalizeNumbers("en 2009 100 personnes"))
    }

    @Test
    fun `comparison cues are recognised in french and english`() {
        val fr = Lexicon.of("fr").patterns
        assertNotNull(fr.comparison("La sieste est plus efficace que le café."))
        assertNotNull(fr.comparison("Contrairement à la lecture, l'écoute ne permet pas de revenir en arrière."))
        assertNotNull(fr.comparison("Les uns survolent alors que les autres relisent."))
        assertNotNull(fr.comparison("Il réussit mieux que ses camarades."))
        assertNull(fr.comparison("Le sommeil consolide les souvenirs."))
        val en = Lexicon.of("en").patterns
        assertNotNull(en.comparison("Paper is better than screens for long texts."))
        assertNotNull(en.comparison("Unlike paper, a screen invites scrolling."))
        assertNotNull(en.comparison("Readers differ from listeners in speed."))
        assertNull(en.comparison("Readers study the chapter carefully."))
    }

    @Test
    fun `definitions are recognised and vague subjects are not`() {
        val fr = Lexicon.of("fr").patterns
        assertEquals("la mémoire de travail", fr.definition("La mémoire de travail est un système à capacité limitée.")?.term)
        assertEquals("la consolidation", fr.definition("La consolidation désigne le processus par lequel un souvenir se fixe.")?.term)
        assertEquals(true, fr.definition("Les pré-questions sont des questions posées avant la lecture du texte.")?.plural)
        assertEquals("effet de test", fr.definition("On appelle effet de test le gain de mémoire obtenu en se testant.")?.term)
        assertNull("not a definition", fr.definition("La nuit est longue et fraîche."))
        assertNull("a pronoun is not a term", fr.definition("Il est un système à capacité limitée."))
        assertNull("a vague subject", fr.definition("Le but est un objectif à long terme pour les étudiants."))
        assertNull("a demonstrative", fr.definition("Cette étude est une expérience menée auprès d'étudiants."))
        val en = Lexicon.of("en").patterns
        assertEquals("working memory", en.definition("Working memory is a system with a limited capacity.")?.term)
        assertEquals("screen reading", en.definition("Screen reading refers to any reading done on a device.")?.term)
        assertNull(en.definition("The night is long and quiet tonight."))
    }

    @Test
    fun `the two terms of a comparison are named only when they can be found reliably`() {
        val fr = Lexicon.of("fr").patterns
        assertEquals(
            "Selon le texte, comment se comparent la sieste courte et la nuit complète$NBSP?",
            fr.comparedPair("La sieste courte est moins efficace que la nuit complète.")?.question,
        )
        assertEquals(
            "Selon le texte, qu'est-ce qui distingue le cerveau humain d'un ordinateur$NBSP?",
            fr.comparedPair("Le cerveau humain, contrairement à un ordinateur, oublie ce qui ne sert pas.")?.question,
        )
        assertNull("a phrase, not a noun", fr.comparedPair("Les insectes sont plus nombreux que pendant les autres saisons."))
        assertNull(fr.comparedPair("Les gens dorment plus longtemps que ne le font leurs voisins qui travaillent."))
        val en = Lexicon.of("en").patterns
        assertEquals("According to the text, how do paper and screens compare?", en.comparedPair("Paper is better than screens.") { it == "paper" }?.question)
        assertEquals(
            "According to the text, what distinguishes a screen from paper?",
            en.comparedPair("A screen, unlike paper, invites scrolling.")?.question,
        )
    }

    @Test
    fun `a sentence that refers to something unnamed is spotted, an impersonal one is not`() {
        val fr = Lexicon.of("fr")
        assertTrue(fr.hangingPronoun("Contrairement à la sieste courte, elle contient du sommeil lent profond."))
        assertTrue(fr.hangingPronoun("Ces résultats montrent un effet net."))
        assertFalse(fr.hangingPronoun("Il est recommandé d'apprendre dans la journée."))
        assertFalse(fr.hangingPronoun("Les étudiants révisent avant de dormir."))
        val en = Lexicon.of("en")
        assertTrue(en.hangingPronoun("They found that it works."))
        assertFalse(en.hangingPronoun("It is important to sleep well."))
    }

    @Test
    fun `adjectives are told from verbs well enough to cut a noun phrase`() {
        val fr = Lexicon.of("fr")
        for (word in listOf("récents", "profond", "paradoxal", "complète", "émotionnelle", "immunitaires", "éveillés", "courte", "efficace")) assertTrue(word, fr.looksAdjectival(word))
        for (word in listOf("rejoue", "comparé", "stockent", "souvenirs", "sommeil", "sieste")) assertFalse(word, fr.looksAdjectival(word))
        assertTrue(Lexicon.of("en").looksAdjectival("informational"))
        assertFalse(Lexicon.of("en").looksAdjectival("readers"))
    }

    @Test
    fun `numbers in letters are one span`() {
        val fr = Lexicon.of("fr").spelledNumber
        assertEquals("quatre-vingt-dix", fr.find("une sieste de quatre-vingt-dix minutes")?.value)
        assertEquals("vingt", fr.find("de vingt minutes")?.value)
        assertNull(fr.find("une sieste courte"))
        assertEquals("twenty five", Lexicon.of("en").spelledNumber.find("read for twenty five minutes")?.value)
    }

    @Test
    fun `a heading says something or it is not asked about`() {
        val index = DocIndex(Articles.content(Articles.frenchBlocks, "fr"), "fr")
        val writer = RuleQuestionWriter(index)
        assertEquals("Le sommeil et la consolidation des souvenirs", writer.informativeHeading("2. Le sommeil et la consolidation des souvenirs"))
        assertEquals("Les effets de la privation de sommeil", writer.informativeHeading("Chapitre 3 : Les effets de la privation de sommeil"))
        assertEquals("Mémoire", writer.informativeHeading("II. Mémoire"))
        for (title in listOf("Introduction", "Conclusion", "Résumé", "Chapitre 2", "3.1", "", "Notes", "Annexe A")) assertNull(title, writer.informativeHeading(title))
    }

    @Test
    fun `the language of a document comes from the document`() {
        val fr = Articles.content(Articles.frenchBlocks, "fr")
        val en = Articles.content(Articles.englishBlocks, "en")
        assertEquals("fr", resolveLanguage(Articles.info("a", "t", "fr", fr), fr))
        assertEquals("en", resolveLanguage(Articles.info("a", "t", "en-GB", en), en))
        assertEquals("en", resolveLanguage(Articles.info("a", "t", "und", en), en))
        assertEquals("fr", resolveLanguage(Articles.info("a", "t", "und", fr), fr))
        assertEquals("fr", resolveLanguage(Articles.info("a", "t", "de", Articles.content(emptyList(), "fr")), Articles.content(emptyList(), "fr")))
    }

    @Test
    fun `an answer is supported by the paragraph or it is not`() {
        val paragraph = "Une étude menée auprès de 48 étudiants a comparé deux groupes. Le groupe qui avait dormi huit heures a retrouvé 85 % des mots."
        assertTrue(Passages.supports("48 étudiants", QuestionKind.FACTUAL, paragraph, "fr"))
        assertTrue(Passages.supports("85 %", QuestionKind.FACTUAL, paragraph, "fr"))
        assertFalse("a wrong figure", Passages.supports("90 %", QuestionKind.FACTUAL, paragraph, "fr"))
        assertFalse("nothing in common", Passages.supports("les dauphins de la mer", QuestionKind.FACTUAL, paragraph, "fr"))
        assertTrue("a reformulated conceptual answer only has to touch the text", Passages.supports("Le groupe qui dort retrouve plus de mots", QuestionKind.CONCEPTUAL, paragraph, "fr"))
        assertFalse(Passages.supports("", QuestionKind.CONCEPTUAL, paragraph, "fr"))
        assertFalse("only stop words", Passages.supports("le de la", QuestionKind.CONCEPTUAL, paragraph, "fr"))
    }
}
