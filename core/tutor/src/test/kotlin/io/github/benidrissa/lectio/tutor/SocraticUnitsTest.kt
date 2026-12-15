package io.github.benidrissa.lectio.tutor

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.Section
import io.github.benidrissa.lectio.model.SectionRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Builds a document section by section: a heading (when the level is above 0) and paragraphs that hold the words asked for. */
internal class SampleBook {
    private val blocks = ArrayList<Block>()
    private val sections = ArrayList<Section>()

    fun section(title: String, level: Int, words: Int, paragraphs: Int = 1): SampleBook {
        val index = sections.size
        val first = blocks.size
        if (level > 0) blocks.add(Block(blocks.size, BlockKind.HEADING, title, level = level, section = index))
        val each = if (paragraphs == 0) 0 else words / paragraphs
        repeat(paragraphs) { blocks.add(Block(blocks.size, BlockKind.PARAGRAPH, List(each) { "mot" }.joinToString(" "), section = index)) }
        sections.add(Section(index, title, level, SectionRole.BODY, first, blocks.lastIndex, each * paragraphs))
        return this
    }

    /** Adds a block that is not running text to the last section: its words are not counted in the section, as in a real document. */
    fun extra(kind: BlockKind, text: String): SampleBook {
        val last = sections.last()
        blocks.add(Block(blocks.size, kind, text, section = last.index))
        sections[sections.lastIndex] = last.copy(lastBlock = blocks.lastIndex)
        return this
    }

    fun content() = DocumentContent(blocks.toList(), sections.toList())
}

class SocraticUnitsTest {
    private val cut = SocraticCut(maxWords = 1_000, smallWords = 300, minWords = 20, sliceWords = 500)

    @Test
    fun `each chapter that fits is one unit, named by its heading and its blocks`() {
        val content = SampleBook().section("Les nombres", 1, 600).section("Les fractions", 1, 800).section("Les angles", 1, 400).content()
        val units = SocraticUnits.of(content, cut)
        assertEquals(listOf("Les nombres", "Les fractions", "Les angles"), units.map { it.title })
        assertEquals(listOf("0-1", "2-3", "4-5"), units.map { it.key })
        assertEquals(listOf(600, 800, 400), units.map { it.wordCount })
        assertTrue(units.all { it.parent.isEmpty() && it.from.isEmpty() && it.parts == 0 })
    }

    @Test
    fun `a chapter that fits keeps its sub-sections with it`() {
        val content =
            SampleBook()
                .section("Chapitre 1", 1, 100)
                .section("1.1 Définitions", 2, 300)
                .section("1.2 Exemples", 2, 300)
                .section("Chapitre 2", 1, 500)
                .content()
        val units = SocraticUnits.of(content, cut)
        assertEquals(listOf("Chapitre 1", "Chapitre 2"), units.map { it.title })
        assertEquals(700, units[0].wordCount)
        assertEquals(0, units[0].firstBlock)
        assertEquals(5, units[0].lastBlock)
    }

    @Test
    fun `a chapter that is too long is divided along its sub-headings, each under the chapter's name`() {
        val content =
            SampleBook()
                .section("Chapitre 1", 1, 400)
                .section("1.1 Définitions", 2, 700)
                .section("1.2 Exemples", 2, 600)
                .section("Chapitre 2", 1, 500)
                .content()
        val units = SocraticUnits.of(content, cut)
        assertEquals(listOf("Chapitre 1", "1.1 Définitions", "1.2 Exemples", "Chapitre 2"), units.map { it.title })
        // The chapter's own text before its first sub-heading is a unit of its own, and is not said to sit under itself.
        assertEquals("", units[0].parent)
        assertEquals(400, units[0].wordCount)
        assertEquals("Chapitre 1", units[1].parent)
        assertEquals("Chapitre 1", units[2].parent)
        assertEquals("", units[3].parent)
    }

    @Test
    fun `a chapter heading with nothing under it goes with its first sub-part`() {
        val content =
            SampleBook()
                .section("Chapitre 1", 1, 0, paragraphs = 0)
                .section("1.1 Définitions", 2, 700)
                .section("1.2 Exemples", 2, 600)
                .content()
        val units = SocraticUnits.of(content, cut)
        assertEquals(listOf("1.1 Définitions", "1.2 Exemples"), units.map { it.title })
        assertEquals(listOf("Chapitre 1", "Chapitre 1"), units.map { it.parent })
        // The chapter's heading is the first block of the first unit: the tutor reads it with what follows.
        assertEquals(0, units[0].firstBlock)
        assertEquals("0-2", units[0].key)
        assertEquals(700, units[0].wordCount)
    }

    @Test
    fun `short sections that follow each other are taken together until they are worth a conversation`() {
        val book = SampleBook()
        for (i in 1..6) book.section("Point $i", 1, 120)
        val units = SocraticUnits.of(book.content(), cut)
        // 120 + 120 + 120 reaches the 300 words asked for: three by three.
        assertEquals(2, units.size)
        assertEquals("", units[0].title)
        assertEquals("Point 1", units[0].from)
        assertEquals("Point 3", units[0].to)
        assertEquals("Point 4", units[1].from)
        assertEquals("Point 6", units[1].to)
        assertEquals(360, units[0].wordCount)
    }

    @Test
    fun `a long text without headings is cut by size between two blocks, and its pieces are numbered`() {
        val content = SampleBook().section("", 0, 2_000, paragraphs = 20).content()
        val units = SocraticUnits.of(content, cut)
        assertEquals(4, units.size)
        assertEquals(listOf(1, 2, 3, 4), units.map { it.part })
        assertTrue(units.all { it.parts == 4 && it.wordCount == 500 })
        // Nothing is lost and nothing is said twice: the units follow each other block by block.
        assertEquals(0, units.first().firstBlock)
        assertEquals(19, units.last().lastBlock)
        for (i in 1 until units.size) assertEquals(units[i - 1].lastBlock + 1, units[i].firstBlock)
    }

    @Test
    fun `a long chapter without sub-headings is cut by size and keeps its name`() {
        val content = SampleBook().section("Un long chapitre", 1, 1_500, paragraphs = 15).section("Un autre", 1, 400).content()
        val units = SocraticUnits.of(content, cut)
        assertEquals(listOf("Un long chapitre", "Un long chapitre", "Un long chapitre", "Un autre"), units.map { it.title })
        assertEquals(listOf(1, 2, 3, 0), units.map { it.part })
        // The heading goes with the text it announces.
        assertEquals(0, units[0].firstBlock)
        assertTrue(units[0].lastBlock >= 1)
    }

    @Test
    fun `a title page of a few words is not offered, but a document of a few words still gives one conversation`() {
        val content = SampleBook().section("", 0, 6).section("Chapitre 1", 1, 2_000, paragraphs = 10).content()
        val units = SocraticUnits.of(content, cut)
        assertFalse(units.any { it.wordCount < cut.minWords })
        assertTrue(units.all { it.title == "Chapitre 1" })

        val tiny = SocraticUnits.of(SampleBook().section("", 0, 8).content(), cut)
        assertEquals(1, tiny.size)
        assertEquals(8, tiny[0].wordCount)
    }

    @Test
    fun `a chapter made of a table or of code is offered, though it has few words of running text`() {
        val table = List(30) { "ligne\tvaleur\tunité" }.joinToString("\n")
        // The long chapter that follows is cut on its own, so the short section before it stands alone.
        val content =
            SampleBook()
                .section("Chapitre 1", 1, 400)
                .section("Tables de conversion", 1, 5)
                .extra(BlockKind.TABLE, table)
                .section("Chapitre 3", 1, 1_500, paragraphs = 15)
                .content()
        val units = SocraticUnits.of(content, cut)
        assertEquals(listOf("Chapitre 1", "Tables de conversion", "Chapitre 3", "Chapitre 3", "Chapitre 3"), units.map { it.title })
        // Its size is then counted on every block but the headings.
        assertEquals(95, units[1].wordCount)
        assertTrue(SocraticMarkdown.of(content, units[1].firstBlock, units[1].lastBlock).contains("| ligne | valeur | unité |"))
        // A section that holds nothing but a picture and three words is still left out.
        val bare =
            SampleBook()
                .section("Chapitre 1", 1, 400)
                .section("Planche", 1, 3)
                .extra(BlockKind.IMAGE, "")
                .section("Chapitre 3", 1, 1_500, paragraphs = 15)
                .content()
        assertEquals(listOf("Chapitre 1", "Chapitre 3", "Chapitre 3", "Chapitre 3"), SocraticUnits.of(bare, cut).map { it.title })
    }

    @Test
    fun `a document with no text gives no unit`() {
        assertEquals(emptyList<SocraticUnit>(), SocraticUnits.of(DocumentContent(emptyList(), emptyList()), cut))
    }

    @Test
    fun `the units of a book never overlap and come in the order of the text`() {
        val book = SampleBook().section("", 0, 30)
        for (chapter in 1..5) {
            book.section("Chapitre $chapter", 1, 150)
            for (part in 1..4) book.section("$chapter.$part", 2, 100 * part)
        }
        val units = SocraticUnits.of(book.content(), cut)
        assertTrue(units.size > 5)
        for (i in 1 until units.size) assertTrue(units[i].firstBlock > units[i - 1].lastBlock)
        assertTrue(units.all { it.wordCount <= cut.maxWords })
        assertEquals(units.map { it.key }.distinct(), units.map { it.key })
    }

    @Test
    fun `the text of a unit keeps the shape of the document as Markdown`() {
        val blocks =
            listOf(
                Block(0, BlockKind.HEADING, "Les fractions", level = 2),
                Block(1, BlockKind.PARAGRAPH, "Une fraction est un partage."),
                Block(2, BlockKind.LIST_ITEM, "le numérateur"),
                Block(3, BlockKind.LIST_ITEM, "le dénominateur", level = 1),
                Block(4, BlockKind.QUOTE, "Partager, c'est diviser."),
                Block(5, BlockKind.IMAGE, ""),
                Block(6, BlockKind.IMAGE, "Un disque coupé en quatre"),
                Block(7, BlockKind.CAPTION, "Figure 1"),
                Block(8, BlockKind.CODE, "x = 1 / 4"),
                Block(9, BlockKind.TABLE, "Fraction\tValeur\n1/2\t0,5\n1/4\t0,25", level = 1),
                Block(10, BlockKind.FOOTNOTE, "Voir le chapitre 3."),
                Block(11, BlockKind.PARAGRAPH, "   "),
            )
        val content = DocumentContent(blocks, listOf(Section(0, "Les fractions", 2, SectionRole.BODY, 0, 11, 20)))
        val expected =
            """
            ## Les fractions

            Une fraction est un partage.

            - le numérateur
              - le dénominateur

            > Partager, c'est diviser.

            [Figure]

            [Figure : Un disque coupé en quatre]

            *Figure 1*

            ```
            x = 1 / 4
            ```

            | Fraction | Valeur |
            | --- | --- |
            | 1/2 | 0,5 |
            | 1/4 | 0,25 |

            Note : Voir le chapitre 3.
            """.trimIndent()
        assertEquals(expected, SocraticMarkdown.of(content, 0, 11))
        // Any order, and brought back inside the document.
        assertEquals("Une fraction est un partage.", SocraticMarkdown.of(content, 1, 1))
        assertEquals(expected, SocraticMarkdown.of(content, 40, -3))
    }

    @Test
    fun `a table without column names has no rule under its first row, and a stroke inside a cell stays in its cell`() {
        val content =
            DocumentContent(
                listOf(Block(0, BlockKind.TABLE, "a|b\tc\nd\te", level = -1)),
                listOf(Section(0, "", 0, SectionRole.BODY, 0, 0, 0)),
            )
        assertEquals("| a\\|b | c |\n| d | e |", SocraticMarkdown.of(content, 0, 0))
    }

    /** The same document with each block on the page [pageOf] gives it, as a PDF has them. */
    private fun DocumentContent.onPages(pageOf: (Block) -> Int?): DocumentContent = copy(blocks = blocks.map { it.copy(page = pageOf(it)) })

    @Test
    fun `a chapter that runs over too many pages is cut where a page ends, into pieces of the same number of pages`() {
        // A book of pictures: thirty pages of twenty words each, far below what the words alone would cut.
        val paged = cut.copy(maxPages = 12, slicePages = 6)
        val content = SampleBook().section("Les figures planes", 1, 600, paragraphs = 30).content().onPages { if (it.kind == BlockKind.HEADING) 1 else it.index }
        val units = SocraticUnits.of(content, paged)
        assertEquals(5, units.size)
        assertEquals(listOf(1, 2, 3, 4, 5), units.map { it.part })
        assertTrue(units.all { it.title == "Les figures planes" && it.parts == 5 })
        assertEquals(listOf(1..6, 7..12, 13..18, 19..24, 25..30), units.map { SocraticUnits.pages(content, it) })
        // Nothing is lost and nothing is said twice, and the heading goes with the first page.
        assertEquals(0, units.first().firstBlock)
        assertEquals(30, units.last().lastBlock)
        for (i in 1 until units.size) assertEquals(units[i - 1].lastBlock + 1, units[i].firstBlock)

        // The same chapter on few pages is one conversation, as before; so is it in a document without pages.
        assertEquals(1, SocraticUnits.of(content.onPages { 1 + it.index / 4 }, paged).size)
        assertEquals(1, SocraticUnits.of(content.onPages { null }, paged).size)
    }

    @Test
    fun `a text the words already cut small enough is cut the same way with pages as without`() {
        val paged = cut.copy(maxPages = 12, slicePages = 6)
        // Twenty pages of a hundred words, no heading: the words cut it in four, five pages each, well within the limit.
        val plain = SampleBook().section("", 0, 2_000, paragraphs = 20).content()
        val onPages = plain.onPages { it.index + 1 }
        assertEquals(SocraticUnits.of(plain, paged).map { it.key }, SocraticUnits.of(onPages, paged).map { it.key })
        assertEquals(4, SocraticUnits.of(onPages, paged).size)
        // The same for a named chapter with sub-headings: its sub-parts are what they were.
        val book = SampleBook().section("Chapitre", 1, 400, paragraphs = 4).section("Un", 2, 500, paragraphs = 5).section("Deux", 2, 500, paragraphs = 5).content()
        assertEquals(SocraticUnits.of(book, paged).map { it.key }, SocraticUnits.of(book.onPages { 1 + it.index / 2 }, paged).map { it.key })
        // Only the stretch the words left on too many pages is cut again: here the second half of the text is one line a page.
        val uneven = plain.onPages { if (it.index < 10) 1 + it.index / 5 else it.index * 3 }
        val units = SocraticUnits.of(uneven, paged)
        assertEquals(SocraticUnits.of(plain, paged).take(2).map { it.key }, units.take(2).map { it.key })
        assertTrue(units.size > 4)
        assertTrue(units.all { unit -> SocraticUnits.pages(uneven, unit)!!.let { it.last - it.first + 1 } <= 12 })
        assertEquals(0, units.first().firstBlock)
        assertEquals(19, units.last().lastBlock)
        for (i in 1 until units.size) assertEquals(units[i - 1].lastBlock + 1, units[i].firstBlock)
    }

    @Test
    fun `pages that cannot be, missing or out of order do not lose a block nor say a page that is none`() {
        val paged = cut.copy(maxPages = 12, slicePages = 6)
        val content = SampleBook().section("", 0, 600, paragraphs = 30).content()
        // A page 0 and a negative one as a damaged file might give, a block that does not know its page, a note sent back to an earlier page.
        val odd =
            content.onPages {
                when (it.index) {
                    3 -> 0
                    4 -> -2
                    7 -> null
                    20 -> 2
                    else -> it.index + 1
                }
            }
        val units = SocraticUnits.of(odd, paged)
        assertEquals(0, units.first().firstBlock)
        assertEquals(29, units.last().lastBlock)
        for (i in 1 until units.size) assertEquals(units[i - 1].lastBlock + 1, units[i].firstBlock)
        assertTrue(units.size >= 3)
        // The pages of a unit are real pages of the file.
        assertTrue(units.all { unit -> SocraticUnits.pages(odd, unit)!!.first >= 1 })
        assertEquals(1..3, SocraticUnits.pages(odd, SocraticUnit(key = "0-4", title = "", firstBlock = 0, lastBlock = 4, wordCount = 100)))
    }

    @Test
    fun `a number of pages that does not divide evenly gives pieces of nearly the same size, none above the limit`() {
        val paged = cut.copy(maxPages = 12, slicePages = 6)
        val content = SampleBook().section("", 0, 500, paragraphs = 25).content().onPages { it.index + 1 }
        val units = SocraticUnits.of(content, paged)
        // Twenty-five pages: five pieces of five pages rather than four of six and a single page left over.
        assertEquals(listOf(1..5, 6..10, 11..15, 16..20, 21..25), units.map { SocraticUnits.pages(content, it) })
    }

    @Test
    fun `short sections are not taken together over more pages than a conversation may hold`() {
        val book = SampleBook()
        for (i in 1..6) book.section("Leçon $i", 1, 100)
        // Each lesson stands five pages after the one before it.
        val content = book.content().onPages { 1 + 5 * it.section }
        val together = SocraticUnits.of(content, cut.copy(maxPages = 12))
        assertEquals(listOf("Leçon 1" to "Leçon 3", "Leçon 4" to "Leçon 6"), together.map { it.from to it.to })
        val apart = SocraticUnits.of(content, cut.copy(maxPages = 8))
        assertEquals(listOf("Leçon 1" to "Leçon 2", "Leçon 3" to "Leçon 4", "Leçon 5" to "Leçon 6"), apart.map { it.from to it.to })
        assertTrue(apart.all { unit -> SocraticUnits.pages(content, unit)!!.let { it.last - it.first + 1 } <= 8 })
    }

    @Test
    fun `the pages of a unit are those its blocks stand on, and a document without pages has none`() {
        val content = SampleBook().section("Un", 1, 100, paragraphs = 4).section("Deux", 1, 100, paragraphs = 4).content()
        val units = SocraticUnits.of(content, cut.copy(smallWords = 50))
        assertEquals(2, units.size)
        assertEquals(null, SocraticUnits.pages(content, units[0]))
        // Blocks 0 to 4 are the first chapter, 5 to 9 the second; a block that does not know its page is passed over.
        val paged = content.onPages { if (it.index == 6) null else 40 + it.index / 2 }
        assertEquals(40..42, SocraticUnits.pages(paged, units[0]))
        assertEquals(42..44, SocraticUnits.pages(paged, units[1]))
    }

    @Test
    fun `a unit needs its pages when it holds a picture, a formula or a piece of the page`() {
        val plain = SampleBook().section("Texte", 1, 100).content()
        assertFalse(SocraticUnits.needsPages(plain, SocraticUnits.of(plain, cut).single()))
        // A table is carried by the text itself: it does not ask for the pages.
        val table = SampleBook().section("Tableau", 1, 100).extra(BlockKind.TABLE, "a\tb\nc\td").content()
        assertFalse(SocraticUnits.needsPages(table, SocraticUnits.of(table, cut).single()))
        for (kind in listOf(BlockKind.IMAGE, BlockKind.FORMULA)) {
            val content = SampleBook().section("Chapitre", 1, 100).extra(kind, "").content()
            assertTrue("$kind", SocraticUnits.needsPages(content, SocraticUnits.of(content, cut).single()))
        }
    }
}
