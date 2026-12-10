package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfShapes
import io.github.benidrissa.lectio.model.PdfTextLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A scanned book that comes with its text: the machine that read it guessed the size of the type page by page. The running text
 * of every page is the running text of the book, whatever size the page gives it.
 */
class PdfScansTest {
    private val parsers = LectioParsers()
    private val x0 = 60f

    private val texts =
        listOf(
            LOREM_FR,
            "La mémoire de travail garde quelques éléments à la fois pendant que le lecteur avance dans la phrase, et ce qui en sort doit " +
                "être repris plus tard pour ne pas être perdu avant la fin du chapitre que l'on est en train de lire avec attention.",
            "Un lecteur entraîné ne lit pas chaque mot avec le même soin : il s'attarde sur ce qui porte le sens et passe plus vite sur le reste, " +
                "ce qui lui laisse du temps pour revenir sur les passages difficiles quand le texte le demande vraiment.",
            "Relire un passage après un jour ou deux fixe mieux ce qu'il dit que le relire trois fois de suite, parce que l'effort de " +
                "retrouver ce que l'on a oublié est ce qui l'inscrit pour longtemps dans la mémoire de celui qui lit.",
        )

    /** A page that is a picture of itself, with the text a machine read from it. */
    private fun scan(number: Int, lines: List<PdfTextLine>): PdfPage = PdfPage(number, 595f, 842f, lines, PdfShapes.wholePage(595f, 842f))

    /** Two paragraphs in the size the machine gave this page, the same type on paper on every page. */
    private fun textPage(number: Int, size: Float, title: String? = null): PdfPage {
        val lines = ArrayList<PdfTextLine>()
        var y = 100f
        if (title != null) {
            lines.add(pl(title, x0, y, size = size * 1.6f, bold = true))
            y += 40f
        }
        for (k in 0 until 2) {
            val paragraph = paragraphLines(texts[(number + k) % texts.size], x0, y, size = size)
            lines.addAll(paragraph)
            y += paragraph.size * 14f + 16f
        }
        return scan(number, lines)
    }

    @Test
    fun theRunningTextOfAScannedBookIsTextOnEveryPageWhateverSizeThePageGivesIt() {
        // Ten points on most pages, twelve on two of them, eleven on another: on paper it is the same type.
        val sizes = listOf(10f, 10f, 12f, 10f, 11f, 12f, 10f)
        val doc = parsers.structurePdf(sizes.mapIndexed { i, size -> textPage(i + 1, size) }, null, null)
        assertTrue(doc.blocks.joinToString { "${it.kind} p${it.page}" }, doc.blocks.all { it.kind == BlockKind.PARAGRAPH })
        assertEquals(14, doc.blocks.size)
    }

    @Test
    fun aTitleOfAPageReadLargerIsStillItsTitle() {
        val pages = listOf(textPage(1, 10f), textPage(2, 10f), textPage(3, 12f, title = "Lire avec méthode"), textPage(4, 10f))
        val doc = parsers.structurePdf(pages, null, null)
        val third = doc.blocks.filter { it.page == 3 }
        assertEquals(listOf(BlockKind.HEADING, BlockKind.PARAGRAPH, BlockKind.PARAGRAPH), third.map { it.kind })
        assertEquals("Lire avec méthode", third[0].text)
        assertTrue(doc.blocks.filter { it.page != 3 }.all { it.kind == BlockKind.PARAGRAPH })
    }

    @Test
    fun aLineReadALittleOffInsideAParagraphStaysInItsParagraph() {
        // The third line of the first paragraph was given 8.5 points among lines of 10: one paragraph all the same.
        val page = textPage(1, 10f)
        val lines = page.lines.toMutableList()
        lines[2] = lines[2].copy(fontSize = 8.5f)
        val doc = parsers.structurePdf(listOf(scan(1, lines), textPage(2, 10f)), null, null)
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.PARAGRAPH), doc.blocks.filter { it.page == 1 }.map { it.kind })
    }

    @Test
    fun aPageBornDigitalKeepsItsSizes() {
        // No picture of the page under the text: the file says its sizes itself, and a page set larger is set larger.
        val small = (1..3).map { page(it, paragraphLines(texts[it % texts.size], x0, 100f, size = 10f) + paragraphLines(texts[(it + 1) % texts.size], x0, 200f, size = 10f)) }
        val large = page(4, listOf(pl("Un texte mis en avant, composé plus grand que le reste", x0, 100f, size = 14f)) + paragraphLines(texts[0], x0, 140f, size = 10f))
        val doc = parsers.structurePdf(small + large, null, null)
        assertEquals(BlockKind.HEADING, doc.blocks.first { it.page == 4 }.kind)
    }
}
