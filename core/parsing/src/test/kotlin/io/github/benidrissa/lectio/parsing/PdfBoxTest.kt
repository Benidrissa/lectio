package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.ImportWarning
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDFont
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Real PDF files generated with PDFBox, read back with the line extractor, then structured. */
class PdfBoxTest {
    private val parsers = LectioParsers()

    private class Text(val text: String, val x: Float, val baseline: Float, val size: Float, val font: PDFont)

    private val regular = PDType1Font.TIMES_ROMAN
    private val bold = PDType1Font.TIMES_BOLD
    private val sans = PDType1Font.HELVETICA
    private val sansBold = PDType1Font.HELVETICA_BOLD

    private fun pdf(outline: List<Triple<String, Int, Int>> = emptyList(), pages: List<List<Text>>): ByteArray {
        PDDocument().use { doc ->
            val created = ArrayList<PDPage>()
            for (items in pages) {
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                created.add(page)
                PDPageContentStream(doc, page).use { cs ->
                    for (item in items) {
                        cs.beginText()
                        cs.setFont(item.font, item.size)
                        cs.newLineAtOffset(item.x, PDRectangle.A4.height - item.baseline)
                        cs.showText(item.text)
                        cs.endText()
                    }
                }
            }
            if (outline.isNotEmpty()) {
                val root = PDDocumentOutline()
                doc.documentCatalog.documentOutline = root
                val stack = ArrayList<org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode>()
                stack.add(root)
                for ((title, level, pageNumber) in outline) {
                    val item = PDOutlineItem()
                    item.title = title
                    val destination = PDPageFitDestination()
                    destination.page = created[pageNumber - 1]
                    item.destination = destination
                    while (stack.size > level) stack.removeAt(stack.size - 1)
                    stack.last().addLast(item)
                    stack.add(item)
                }
            }
            val out = ByteArrayOutputStream()
            doc.save(out)
            return out.toByteArray()
        }
    }

    /** Draws wrapped text: [lines] are already cut, [pitch] apart. */
    private fun block(lines: List<String>, x: Float, baseline: Float, size: Float = 11f, font: PDFont = regular, pitch: Float = 14f): List<Text> =
        lines.mapIndexed { i, l -> Text(l, x, baseline + i * pitch, size, font) }

    private val paragraphA =
        listOf(
            "La lecture attentive d'un texte long demande de relier chaque idée à ce que",
            "l'on sait déjà, et cela prend du temps. Les travaux sur la mémoire montrent",
            "que se tester après la lecture aide davantage que relire le même passage.",
        )
    private val paragraphB =
        listOf(
            "La répétition espacée complète cette approche : elle répartit les révisions sur",
            "plusieurs jours afin de consolider durablement ce qui a été lu et compris, sans",
            "épuiser l'attention.",
        )

    private val sectionNames = listOf("Introduction", "Méthode", "Résultats", "Discussion", "Conclusion")

    private fun singleColumnPages(): List<List<Text>> =
        (1..5).map { n ->
            val items = ArrayList<Text>()
            items.add(Text("Rapport sur la lecture - $n", 72f, 40f, 9f, sans))
            var y = 150f
            if (n == 1) {
                items.add(Text("La lecture en profondeur", 72f, y, 22f, bold))
                y += 50f
            }
            items.add(Text("$n ${sectionNames[n - 1]}", 72f, y, 14f, bold))
            y += 24f
            items.addAll(block(paragraphA, 72f, y))
            y += 3 * 14f + 10f
            items.addAll(block(paragraphB, 72f, y))
            y += 3 * 14f + 10f
            items.add(Text("Figure $n : Un schéma de la mémoire", 72f, y + 10f, 9f, regular))
            items.add(Text("$n", 300f, 800f, 9f, regular))
            items
        }

    @Test
    fun aGeneratedSingleColumnPdfIsStructuredFromRealExtractedLines() {
        val pages = PdfLineExtractor.extract(pdf(pages = singleColumnPages()))
        assertEquals(5, pages.size)
        assertTrue(pages[0].lines.any { it.bold && it.fontSize > 20f })
        val doc = parsers.structurePdf(pages, null, null)
        assertEquals(DocFormat.PDF, doc.format)
        assertEquals("La lecture en profondeur", doc.title)
        assertFalse(doc.texts.any { it.startsWith("Rapport sur la lecture") })
        assertEquals(5, doc.of(BlockKind.CAPTION).size)
        assertEquals(10, doc.of(BlockKind.PARAGRAPH).size)
        assertEquals(6, doc.of(BlockKind.HEADING).size)
        assertTrue(doc.of(BlockKind.PARAGRAPH).first().text.contains("La lecture attentive d'un texte long demande de relier chaque idée à ce que l'on sait déjà"))
        assertTrue(doc.of(BlockKind.PARAGRAPH).all { it.page != null })
    }

    @Test
    fun aGeneratedTwoColumnPdfIsReadColumnByColumn() {
        val left = listOf("gauche un lorem ipsum dolor sit amet", "gauche deux lorem ipsum dolor sit amet", "gauche trois lorem ipsum dolor sit", "gauche quatre lorem ipsum dolor sit amet", "gauche cinq lorem ipsum dolor sit amet", "gauche six lorem ipsum dolor sit amet", "gauche sept lorem ipsum dolor sit amet", "gauche huit lorem ipsum dolor sit")
        val right = left.map { it.replace("gauche", "droite") }
        val items = ArrayList<Text>()
        items.add(Text("Deux colonnes", 200f, 90f, 20f, bold))
        items.addAll(block(left, 60f, 140f, size = 10f, pitch = 13f))
        items.addAll(block(right, 310f, 140f, size = 10f, pitch = 13f))
        val doc = parsers.structurePdf(PdfLineExtractor.extract(pdf(pages = listOf(items))), null, null)
        val joined = doc.texts.joinToString(" ")
        assertTrue(joined, joined.indexOf("gauche huit") in 0 until joined.indexOf("droite un"))
        assertEquals("Deux colonnes", doc.title)
    }

    @Test
    fun theBookmarksOfARealPdfAreItsHeadings() {
        val outline = listOf(Triple("Partie un", 1, 1), Triple("Sous-partie", 2, 1), Triple("Partie deux", 1, 2))
        val p1 = ArrayList<Text>()
        p1.add(Text("Partie un", 72f, 100f, 18f, sansBold))
        p1.addAll(block(paragraphA, 72f, 140f))
        p1.add(Text("Sous-partie", 72f, 220f, 13f, sansBold))
        p1.addAll(block(paragraphB, 72f, 245f))
        val p2 = ArrayList<Text>()
        p2.add(Text("Partie deux", 72f, 100f, 18f, sansBold))
        p2.addAll(block(paragraphA, 72f, 140f))
        val bytes = pdf(outline, listOf(p1, p2))
        val (pages, entries) = PDDocument.load(bytes).use { PdfLineExtractor.extract(it) to PdfLineExtractor.outline(it) }
        assertEquals(listOf("Partie un" to 1, "Sous-partie" to 2, "Partie deux" to 1), entries.map { it.title to it.level })
        val doc = parsers.structurePdf(pages, null, null, entries)
        assertEquals(listOf(1 to "Partie un", 2 to "Sous-partie", 1 to "Partie deux"), doc.headings())
        assertEquals(3, doc.of(BlockKind.PARAGRAPH).size)
    }

    @Test
    fun aListingInCourierKeepsItsIndentationHoweverTheFileSpacesIt() {
        val courier = PDType1Font.COURIER
        // Courier at 9 points: 5.4 points a character.
        val items = ArrayList<Text>()
        items.addAll(block(paragraphA, 72f, 150f))
        val y = 150f + 3 * 14f + 12f
        items.add(Text("def moyenne(notes):", 90f, y, 9f, courier))
        // The indentation drawn as four spaces...
        items.add(Text("    total = sum(notes)", 90f, y + 11f, 9f, courier))
        // ...or skipped over, as most typesetters do.
        items.add(Text("return total / len(notes)", 90f + 4 * 5.4f, y + 22f, 9f, courier))
        items.add(Text("print(moyenne([12, 15]))  # 13.5", 90f, y + 44f, 9f, courier))
        items.addAll(block(paragraphB, 72f, y + 70f))
        val pages = PdfLineExtractor.extract(pdf(pages = listOf(items)))
        assertEquals(4, pages[0].lines.count { it.monospace })
        val doc = parsers.structurePdf(pages, null, null)
        assertEquals(
            listOf("def moyenne(notes):\n    total = sum(notes)\n    return total / len(notes)\n\nprint(moyenne([12, 15]))  # 13.5"),
            doc.of(BlockKind.CODE).map { it.text },
        )
        assertEquals(2, doc.of(BlockKind.PARAGRAPH).size)
    }

    @Test
    fun aGeneratedPdfWithATableWarnsAboutItsLayout() {
        val items = ArrayList<Text>()
        items.addAll(block(paragraphA, 72f, 100f))
        val rows = listOf(listOf("Groupe", "Effectif", "Moyenne"), listOf("Témoin", "32", "12,4"), listOf("Test", "31", "15,8"), listOf("Total", "63", "14,1"))
        rows.forEachIndexed { r, cells -> cells.forEachIndexed { c, t -> items.add(Text(t, 100f + c * 150f, 220f + r * 14f, 10f, regular)) } }
        items.addAll(block(paragraphB, 72f, 320f))
        val doc = parsers.structurePdf(PdfLineExtractor.extract(pdf(pages = listOf(items))), null, null)
        assertEquals(1, doc.of(BlockKind.TABLE).size)
        assertTrue(doc.warnings.contains(ImportWarning.COMPLEX_LAYOUT))
    }
}
