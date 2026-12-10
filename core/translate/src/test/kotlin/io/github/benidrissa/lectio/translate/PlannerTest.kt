package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.countWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannerTest {
    private val direction = TranslationDirection.FR_TO_EN

    @Test
    fun `blocks with nothing to translate are kept, never sent`() {
        val content = frDoc(
            heading("Méthodes"),
            RawBlock(BlockKind.CODE, "val x = 1"),
            RawBlock(BlockKind.FORMULA, "E = mc^2"),
            RawBlock(BlockKind.REFERENCE, "Dupont, J. (2019). Un titre. Revue, 12(3), 45-67."),
            para("12.5 — 3,4"),
            para("https://exemple.org/page"),
            para(Corpus.paragraph(1, 3, french = false)), // already English
            para(Corpus.paragraph(10, 2)),
        )
        val kept = content.blocks.map { Planner.isKept(it, direction) }
        assertEquals(listOf(false, true, true, true, true, true, true, false), kept)
        val batches = Planner.batches(content, content.blocks.indices.toList(), direction, Budget.CLOUD, firstSmaller = false)
        assertEquals(listOf(0, 7), batches.flatMap { b -> b.blocks.map { it.docBlock } })
        // The two translatable blocks are only separated by kept blocks: one request.
        assertEquals(1, batches.size)
    }

    @Test
    fun `cloud batches respect the word budget, the first one is smaller, blocks are never cut`() {
        val content = numberedDoc(60, sentences = 5) // 60 paragraphs of 80 words
        val batches = Planner.batches(content, content.blocks.indices.toList(), direction, Budget.CLOUD, firstSmaller = true)
        assertTrue(batches.first().words <= 300 + 80)
        assertTrue(batches.drop(1).all { it.words <= 700 + 80 })
        assertEquals(60, batches.sumOf { it.blocks.size })
        assertTrue(batches.all { b -> b.blocks.mapIndexed { i, r -> r.local == i + 1 }.all { it } })
        // Whole blocks: every request block holds all the sentences of its block.
        assertTrue(batches.flatMap { it.blocks }.all { it.firstSentence == 0 && it.sentences.size == content.blocks[it.docBlock].sentenceStarts.size })
        assertTrue(batches.drop(1).dropLast(1).all { it.words > 500 })
    }

    @Test
    fun `a gap starts a new request, a long block is cut between sentences at request time`() {
        val content = numberedDoc(10, sentences = 2)
        val batches = Planner.batches(content, listOf(0, 1, 7, 8), direction, Budget.CLOUD, firstSmaller = false)
        assertEquals(listOf(listOf(0, 1), listOf(7, 8)), batches.map { b -> b.blocks.map { it.docBlock } })
        val long = frDoc(para(Corpus.paragraph(1, 120))) // 1,920 words in one block
        val batch = Planner.batches(long, listOf(0), direction, Budget.CLOUD, firstSmaller = false).single()
        val requests = Planner.split(batch.blocks, Budget.CLOUD)
        assertTrue(requests.size >= 3)
        assertTrue(requests.all { r -> r.sumOf { b -> b.sentences.sumOf { countWords(it) } } <= 700 })
        assertEquals((0 until 120).toList(), requests.flatMap { r -> r.flatMap { b -> (b.firstSentence until b.firstSentence + b.sentences.size).toList() } })
    }

    @Test
    fun `local batches are one block, and a long block is cut in small requests`() {
        val content = numberedDoc(4, sentences = 3)
        val batches = Planner.batches(content, listOf(0, 1, 2, 3), direction, Budget.LOCAL, firstSmaller = false)
        assertEquals(4, batches.size)
        val long = frDoc(para(Corpus.paragraph(1, 40)))
        val pieces = Planner.split(Planner.batches(long, listOf(0), direction, Budget.LOCAL, false).single().blocks, Budget.LOCAL)
        assertTrue(pieces.size >= 3 && pieces.all { it.size == 1 && it.single().sentences.sumOf { s -> countWords(s) } <= 180 })
    }

    @Test
    fun `the screen is cut at a number of words, whatever the reader says`() {
        val content = numberedDoc(100, sentences = 5) // 80 words a block
        val screen = Planner.screen(content, 0..5_000, maxWords = 1_000)
        assertEquals(13, screen.size) // 13 blocks reach 1,040 words: the block that crosses the line is the last
        assertEquals((0..12).toList(), screen)
        assertEquals(listOf(4, 5), Planner.screen(content, 4..5, maxWords = 1_000))
        assertEquals(emptyList<Int>(), Planner.screen(content, 500..600, maxWords = 1_000))
    }

    @Test
    fun `the language share says when most of what was to be translated is already in the target language`() {
        val english = numberedDoc(5, sentences = 3, french = false) // 5 English blocks of 48 words
        val shareOfEnglish = Planner.languageShare(english, (0..4).toList(), direction)!!
        assertTrue(Planner.mostlyTargetLanguage(shareOfEnglish))
        val french = numberedDoc(5, sentences = 3)
        assertFalse(Planner.mostlyTargetLanguage(Planner.languageShare(french, (0..4).toList(), direction)!!))
        // Too few words to say anything.
        assertNull(Planner.languageShare(frDoc(para("Quelques mots seulement.")), listOf(0), direction))
        // Code and numbers do not count.
        val mixed = frDoc(RawBlock(BlockKind.CODE, "val x = 1"), para("12.5 — 3,4"), para(Corpus.paragraph(1, 3)))
        assertEquals(48 to 48, Planner.languageShare(mixed, listOf(0, 1, 2), TranslationDirection.EN_TO_FR))
        assertEquals(0 to 48, Planner.languageShare(mixed, listOf(0, 1, 2), direction))
    }

    @Test
    fun `context carries the section path, the previous blocks with their translations, and the glossary`() {
        val content = frDoc(
            heading("Résultats", 1),
            heading("Échantillon", 2),
            para(Corpus.paragraph(1, 2)),
            para(Corpus.paragraph(3, 2)),
            para(Corpus.paragraph(5, 2)),
            para(Corpus.paragraph(7, 2)),
        )
        val info = info(content = content)
        val batch = Batch(listOf(ReqBlock(1, 4, BlockKind.PARAGRAPH, 0, 0, Planner.sentencesOf(content.blocks[4]))))
        val ctx = Planner.context(content, info, batch, Budget.CLOUD, known = { if (it == 3) "Translated before." else null }, glossary = listOf("mesure" to "measurement", "absent" to "missing"))
        assertEquals("Résultats › Échantillon", ctx.sectionPath)
        assertEquals(2, ctx.preceding.size)
        assertEquals("Translated before.", ctx.preceding.last().translation)
        assertEquals(null, ctx.preceding.first().translation)
        assertEquals(listOf("mesure" to "measurement"), ctx.terminology)
        assertEquals(DocType.REPORT, ctx.docType)
        assertEquals("Titre du document", ctx.title)
    }

    @Test
    fun `the start of what follows is sent only when the excerpt ends on a heading or an item of a list`() {
        val content = frDoc(
            para(Corpus.paragraph(1, 2)),
            heading("Échantillon", 2),
            para(Corpus.paragraph(3, 2)),
            RawBlock(BlockKind.LIST_ITEM, Corpus.fr(5)),
            RawBlock(BlockKind.LIST_ITEM, Corpus.fr(6)),
        )
        val info = info(content = content)

        fun following(block: Int) = Planner.context(content, info, Batch(listOf(ReqBlock(1, block, content.blocks[block].kind, content.blocks[block].level, 0, Planner.sentencesOf(content.blocks[block])))), Budget.CLOUD, { null }, emptyList()).following
        assertNull("a paragraph is translated whole: what follows adds nothing", following(0))
        assertTrue("a heading is translated better knowing what it introduces", following(1)!!.startsWith("Le résultat de la mesure numéro 3"))
        assertTrue("an item, knowing its sisters", following(3)!!.startsWith("Le résultat de la mesure numéro 6"))
        assertNull(following(4)) // nothing follows the last block
    }

    @Test
    fun `a table is one segment and keeps the tab of its empty first cell`() {
        val content = frDoc(RawBlock(BlockKind.TABLE, "\tJanvier\tFévrier\nRécolte\t4\t5"))
        assertEquals(listOf("\tJanvier\tFévrier\nRécolte\t4\t5"), Planner.sentencesOf(content.blocks[0]))
    }

    @Test
    fun `the start of a table that follows is sent without the raw line break of a cell`() {
        val content = frDoc(heading("Récolte", 2), RawBlock(BlockKind.TABLE, "Prix\u2028au kilo\tStock\nPommes\t12"))
        val batch = Batch(listOf(ReqBlock(1, 0, BlockKind.HEADING, 2, 0, Planner.sentencesOf(content.blocks[0]))))
        val following = Planner.context(content, info(content = content), batch, Budget.CLOUD, { null }, emptyList()).following
        assertEquals("Prix au kilo\tStock\nPommes\t12", following)
    }
}
