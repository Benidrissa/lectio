package io.github.benidrissa.lectio.text

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.SectionRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Textbooks of 700 000 words and 50 000 blocks must import without trouble: everything here is linear. The limits are far above what
 * a linear implementation needs, even on a busy machine; a quadratic one would take minutes.
 */
class ScaleTest {
    private val sentence = "Le survol aide à retenir les idées principales, mais pas les détails (voir fig. 3, p. 12)."

    private inline fun <T> timed(limitMillis: Long, label: String, block: () -> T): T {
        val start = System.nanoTime()
        val result = block()
        val elapsed = (System.nanoTime() - start) / 1_000_000
        assertTrue("$label took $elapsed ms", elapsed < limitMillis)
        return result
    }

    @Test(timeout = 180_000) fun contentBuilderOnFiftyThousandBlocks() {
        val raw = ArrayList<RawBlock>(50_000)
        for (i in 0 until 50_000) {
            raw.add(
                when {
                    i % 25 == 0 -> RawBlock(BlockKind.HEADING, "${i / 25 + 1}. Chapitre ${i / 25 + 1}", level = 1 + (i / 25) % 3)
                    i % 7 == 0 -> RawBlock(BlockKind.IMAGE, "", image = "img$i.png")
                    i % 11 == 0 -> RawBlock(BlockKind.CAPTION, "Figure $i. Légende de la figure.")
                    else -> RawBlock(BlockKind.PARAGRAPH, "$sentence $sentence Fin du bloc numéro $i.")
                },
            )
        }
        val content = timed(60_000, "ContentBuilder.build") { ContentBuilder.build(raw, "fr") }
        assertEquals(50_000, content.blocks.size)
        assertEquals(2_000, content.sections.size)
        content.sections.zipWithNext { a, b -> assertEquals(a.lastBlock + 1, b.firstBlock) }
        assertEquals(content.blocks.lastIndex, content.sections.last().lastBlock)
        assertTrue(content.blocks.all { it.section in content.sections.indices })
        assertTrue(content.sections.all { it.role == SectionRole.BODY })
    }

    @Test(timeout = 180_000) fun sentencesOnAFiveThousandCharacterParagraph() {
        val paragraph = (sentence + " ").repeat(60).trim().take(5_000)
        val starts = timed(5_000, "Sentences.starts") { Sentences.starts(paragraph, "fr") }
        assertTrue(starts.size in 50..61)
        val many = timed(20_000, "100 paragraphs") { (1..100).map { Sentences.starts(paragraph, "fr").size } }
        assertEquals(100, many.size)
    }

    @Test(timeout = 180_000) fun sentencesOnAwkwardInput() {
        val dots = "a.b.c.d.e.f.".repeat(10_000)
        val longRun = "x".repeat(200_000)
        val brackets = "([{«“".repeat(20_000) + ". Fin."
        val stops = "...?!…".repeat(20_000)
        val urls = "https://example.com/a.b.c.d ".repeat(5_000)
        val noSpaces = "Mot.Autre.Mot.Autre".repeat(10_000)
        for (text in listOf(dots, longRun, brackets, stops, urls, noSpaces)) {
            val starts = timed(20_000, "awkward input") { Sentences.starts(text, "fr") }
            assertTrue(starts.isNotEmpty())
            for (i in 1 until starts.size) assertTrue(starts[i] > starts[i - 1])
        }
    }

    @Test(timeout = 180_000) fun languageOfSevenHundredThousandWords() {
        val paragraph = "Le survol aide à retenir les idées principales et la lecture complète permet de comprendre les détails du texte. "
        val text = paragraph.repeat(700_000 / 20)
        assertTrue(text.split(' ').size >= 600_000)
        val language = timed(3_000, "Lang.detect") { Lang.detect(text) }
        assertEquals("fr", language)
    }

    @Test(timeout = 180_000) fun fuzzyInAThreeThousandCharacterBlock() {
        val block = ("Les études montrent que le survol aide à retenir les idées principales, mais pas les détails. " +
            "Duggan et Payne (2009) ont testé trois expériences avec environ 32 étudiants. ").repeat(20).take(3_000) +
            " La conclusion finale du chapitre résume tout ce que nous avons appris sur la mémoire."
        timed(5_000, "50 locate calls") {
            repeat(50) {
                assertNotNull(Fuzzy.locate("la conclusion finale du chapitre résume tout ce que nous avons appris", block))
                assertNotNull(Fuzzy.locate("La conclusion finale du chapitre resume tout ce que vous avez appris sur la mémoire", block))
                assertNull(Fuzzy.locate("les pré-questions guident la lecture vers les passages qui répondent aux questions posées", block))
            }
        }
    }

    @Test(timeout = 180_000) fun fuzzyInAWholeChapter() {
        val chapter = (sentence + " Une phrase de remplissage sans rapport avec la citation cherchée. ").repeat(5_000) + "Le rappel libre améliore nettement la mémoire durable des lecteurs."
        val range = timed(20_000, "locate in 700 KB") { Fuzzy.locate("le rappel libre améliorait nettement la mémoire durable des lecteurs", chapter) }
        assertNotNull(range)
        assertTrue(chapter.substring(range!!).endsWith("des lecteurs"))
    }

    @Test(timeout = 180_000) fun speechTextOnAwkwardInput() {
        val inputs =
            listOf(
                "a".repeat(100_000),
                "[1".repeat(20_000),
                "!?".repeat(50_000),
                "x@".repeat(20_000),
                "http://".repeat(10_000),
                "p. ".repeat(30_000),
                "et al. ".repeat(10_000),
                " ".repeat(100_000) + "fin",
            )
        for (text in inputs) timed(30_000, "SpeechText on awkward input") { SpeechText.spoken(text, "fr", emptyList()) }
    }

    @Test(timeout = 180_000) fun wordsAndStemsOnALongText() {
        val text = (sentence + " ").repeat(20_000)
        val stems = timed(90_000, "Words.stems") { Words.stems(text, "fr") }
        assertTrue(stems.size > 100_000)
    }
}
