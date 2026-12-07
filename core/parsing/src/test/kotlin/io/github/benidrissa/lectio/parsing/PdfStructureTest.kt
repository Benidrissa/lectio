package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocumentParseException
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportWarning
import io.github.benidrissa.lectio.model.ParsedDocument
import io.github.benidrissa.lectio.model.PdfOutlineEntry
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfTextLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Synthetic pages: each test builds the lines a PDF extractor would hand over and checks what comes out. */
class PdfStructureTest {
    private val parsers = LectioParsers()

    private fun structure(pages: List<PdfPage>, title: String? = null, outline: List<PdfOutlineEntry> = emptyList()): ParsedDocument =
        parsers.structurePdf(pages, title, null, outline)

    private val bodyX = 72f
    private val pageNumberY = 800f

    /** The text of a paragraph on page [n]; body text starts below the running-head zone, so the pages may repeat each other. */
    private fun varied(text: String, @Suppress("UNUSED_PARAMETER") n: Int, @Suppress("UNUSED_PARAMETER") k: Int = 0): String = text

    /** A page of a single column: running header, page number, then the paragraphs one under the other. */
    private fun bodyPage(
        number: Int,
        paragraphs: List<String>,
        header: String? = "Rapport sur la lecture et la mémoire",
        startY: Float = 150f,
        extra: List<PdfTextLine> = emptyList(),
    ): PdfPage {
        val lines = ArrayList<PdfTextLine>()
        if (header != null) lines.add(pl(header, bodyX, 36f, size = 9f))
        var y = startY
        for (p in paragraphs) {
            val l = paragraphLines(p, bodyX, y)
            lines.addAll(l)
            y += l.size * 14f + 10f
        }
        lines.addAll(extra)
        lines.add(pl("$number", 300f, pageNumberY, size = 9f))
        return page(number, lines)
    }

    private val para1 = "Le cerveau humain traite l'information écrite en alternant des fixations et des mouvements rapides des yeux ce qui explique pourquoi la lecture dépend de la compréhension plus que de la vitesse pure."
    private val para2 = "Les études sur la mémoire montrent que se tester après la lecture aide davantage que relire le même texte plusieurs fois de suite pendant la même séance de travail à la maison."
    private val para3 = "Enfin la répétition espacée complète ces deux approches en répartissant les révisions sur plusieurs jours afin de consolider durablement ce qui a été appris pendant la lecture."

    private val pool =
        listOf(
            para1,
            para2,
            para3,
            "Une quatrième phrase, très différente des autres, parle de sommeil et de consolidation des souvenirs pendant la nuit qui suit un apprentissage de longue haleine.",
            "La cinquième aborde la lecture à voix haute, qui ralentit le regard mais aide parfois à rester attentif lorsque le texte est difficile ou particulièrement dense.",
            "Enfin la sixième rappelle que les méthodes décrites ici se combinent, qu'aucune ne garantit un résultat et que chacune demande un effort réel de la part du lecteur.",
        )


    // ---- running headers, footers, page numbers ----

    @Test
    fun runningHeadersFootersAndPageNumbersAreDropped() {
        val pages = (1..6).map { bodyPage(it, listOf(varied(para1, it), varied(para2, it, 1))) }
        val doc = structure(pages)
        assertEquals(DocFormat.PDF, doc.format)
        assertEquals(6, doc.pageCount)
        assertFalse(doc.texts.any { it.contains("Rapport sur la lecture") })
        assertFalse(doc.texts.any { it.trim().all { c -> c.isDigit() } })
        assertEquals(12, doc.of(BlockKind.PARAGRAPH).size)
        assertEquals((1..6).flatMap { listOf(it, it) }, doc.blocks.map { it.page })
    }

    @Test
    fun aHeaderWhoseNumberChangesIsStillDropped() {
        val pages =
            (1..8).map { n ->
                val chapter = (n + 1) / 2
                bodyPage(n, listOf(varied(para1, n)), header = "Chapitre $chapter · La mémoire")
            }
        val doc = structure(pages)
        assertFalse(doc.texts.any { it.contains("La mémoire") && it.contains("Chapitre") })
        assertEquals(8, doc.of(BlockKind.PARAGRAPH).size)
    }

    @Test
    fun aBodyLineAtTheTopThatDoesNotRepeatIsKept() {
        val pages = (1..5).map { bodyPage(it, listOf(pool[it]), header = null, startY = 60f) }
        val doc = structure(pages)
        assertEquals(5, doc.of(BlockKind.PARAGRAPH).size)
    }

    // ---- paragraphs ----

    @Test
    fun linesOfOneParagraphAreJoinedAndGapsSplitParagraphs() {
        val doc = structure((1..3).map { bodyPage(it, listOf(varied(para1, it), varied(para2, it, 1), varied(para3, it, 2))) })
        val paragraphs = doc.of(BlockKind.PARAGRAPH)
        assertEquals(9, paragraphs.size)
        assertEquals(varied(para1, 1), paragraphs[0].text)
        assertEquals(varied(para2, 1, 1), paragraphs[1].text)
    }

    @Test
    fun aFirstLineIndentStartsAParagraphWithoutAnyGap() {
        val lines = ArrayList<PdfTextLine>()
        var y = 100f
        for (p in listOf(para1, para2, para3)) {
            val l = paragraphLines(p, bodyX, y, firstIndent = 18f)
            lines.addAll(l)
            y += l.size * 14f
        }
        val doc = structure(listOf(page(1, lines)))
        assertEquals(listOf(para1, para2, para3), doc.of(BlockKind.PARAGRAPH).map { it.text })
    }

    @Test
    fun aShortLastLineFollowedByACapitalStartsANewParagraph() {
        val lines = ArrayList<PdfTextLine>()
        var y = 100f
        for (p in listOf(para1, para2)) {
            val l = paragraphLines(p, bodyX, y)
            lines.addAll(l)
            y += l.size * 14f
        }
        val doc = structure(listOf(page(1, lines)))
        assertEquals(listOf(para1, para2), doc.of(BlockKind.PARAGRAPH).map { it.text })
    }

    @Test
    fun aParagraphContinuesAcrossPages() {
        val full = "$para1 $para2"
        val all = paragraphLines(full, bodyX, 100f)
        val cut = all.size - 4
        val first = page(1, all.take(cut).map { it.copy(y = it.y + 500f - all.first().y) } + pl("1", 300f, pageNumberY, size = 9f))
        val second = page(2, all.drop(cut).mapIndexed { i, l -> l.copy(y = 100f + i * 14f) } + pl("2", 300f, pageNumberY, size = 9f))
        val doc = structure(listOf(first, second))
        val paragraphs = doc.of(BlockKind.PARAGRAPH)
        assertEquals(1, paragraphs.size)
        assertEquals(full, paragraphs.single().text)
        assertEquals(1, paragraphs.single().page)
    }

    // ---- hyphenation ----

    @Test
    fun wordsCutAtTheEndOfALineAreRejoinedButRealHyphensStay() {
        val lines =
            listOf(
                pl("Ceci est un exem-", bodyX, 100f, width = 470f),
                pl("ple de mot coupé, et un autre peut-", bodyX, 114f, width = 470f),
                pl("être plus délicat, avec un soit-disant composé et", bodyX, 128f, width = 470f),
                pl("une fin de paragraphe.", bodyX, 142f, width = 200f),
            )
        val doc = structure(listOf(page(1, lines)))
        val text = doc.of(BlockKind.PARAGRAPH).single().text
        assertEquals("Ceci est un exemple de mot coupé, et un autre peut-être plus délicat, avec un soit-disant composé et une fin de paragraphe.", text)
    }

    @Test
    fun aHyphenatedWordAtTheEndOfAPageIsRejoined() {
        val first = page(1, listOf(pl("Un texte qui se termine par un mot cou-", bodyX, 760f, width = 470f)))
        val second = page(2, listOf(pl("pé au bas de la page précédente.", bodyX, 100f, width = 300f)))
        val doc = structure(listOf(first, second))
        assertEquals("Un texte qui se termine par un mot coupé au bas de la page précédente.", doc.of(BlockKind.PARAGRAPH).single().text)
    }

    // ---- headings ----

    private fun headedPages(): List<PdfPage> {
        val p1 = ArrayList<PdfTextLine>()
        p1.add(pl("Mémoire et lecture", bodyX, 100f, size = 20f, bold = true))
        p1.addAll(paragraphLines(para1, bodyX, 150f))
        p1.add(pl("1 Introduction", bodyX, 220f, size = 14f, bold = true))
        p1.addAll(paragraphLines(para2, bodyX, 245f))
        p1.add(pl("2.1 Méthode", bodyX, 320f, size = 12f, bold = true))
        val third = paragraphLines(para3, bodyX, 342f)
        p1.add(third[0])
        p1.add(pl("Une ligne en gras au milieu du texte courant", bodyX, 356f, bold = true))
        p1.add(third[1].copy(y = 370f))
        p1.add(third[2].copy(y = 384f))
        val p2 = ArrayList<PdfTextLine>()
        p2.add(pl("II. RÉSULTATS", bodyX, 100f, size = 11f, bold = true))
        p2.addAll(paragraphLines(para1, bodyX, 125f))
        p2.add(pl("CONCLUSION", bodyX, 200f))
        p2.addAll(paragraphLines(para2, bodyX, 225f))
        return listOf(page(1, p1), page(2, p2))
    }

    @Test
    fun headingsAreFoundBySizeNumberingAndCapitals() {
        val doc = structure(headedPages())
        val headings = doc.headings().map { it.second }
        assertEquals(listOf("Mémoire et lecture", "1 Introduction", "2.1 Méthode", "II. RÉSULTATS", "CONCLUSION"), headings)
    }

    @Test
    fun headingLevelsFollowSizeRankAndNumberingDepth() {
        val doc = structure(headedPages())
        val byText = doc.headings().associate { it.second to it.first }
        assertEquals(1, byText["Mémoire et lecture"])
        assertTrue(byText.getValue("1 Introduction") > byText.getValue("Mémoire et lecture") || byText.getValue("1 Introduction") == 1)
        assertTrue("subsection deeper than section", byText.getValue("2.1 Méthode") > byText.getValue("1 Introduction"))
        assertEquals(byText["1 Introduction"], byText["II. RÉSULTATS"])
        assertEquals(byText["1 Introduction"], byText["CONCLUSION"])
    }

    @Test
    fun aBoldLineInsideRunningTextIsNotAHeading() {
        val doc = structure(headedPages())
        assertFalse(doc.headings().any { it.second.startsWith("Une ligne en gras") })
        assertTrue(doc.texts.any { it.contains("Une ligne en gras") })
    }

    // ---- captions ----

    @Test
    fun captionsAreBlocksOfTheirOwnWithTheirFollowingLines() {
        val lines = ArrayList<PdfTextLine>()
        lines.addAll(paragraphLines(para1, bodyX, 100f))
        lines.add(pl("Figure 3: Évolution du rappel en fonction du délai entre la lecture", bodyX, 220f, size = 9f))
        lines.add(pl("et le test, avec les écarts-types.", bodyX, 232f, size = 9f))
        lines.addAll(paragraphLines(para2, bodyX, 270f))
        lines.add(pl("Tableau 2 Résultats par groupe", bodyX, 380f, size = 9f, bold = true))
        lines.addAll(paragraphLines(para3, bodyX, 420f))
        lines.add(pl("Fig. 4. Un autre schéma", bodyX, 520f, size = 9f))
        val doc = structure(listOf(page(1, lines)))
        val captions = doc.of(BlockKind.CAPTION).map { it.text }
        assertEquals(
            listOf("Figure 3: Évolution du rappel en fonction du délai entre la lecture et le test, avec les écarts-types.", "Tableau 2 Résultats par groupe", "Fig. 4. Un autre schéma"),
            captions,
        )
        assertEquals(listOf(para1, para2, para3), doc.of(BlockKind.PARAGRAPH).map { it.text })
    }

    @Test
    fun aSentenceThatMerelyStartsWithFigureIsNotACaption() {
        val lines = paragraphLines("Figure 3 montre clairement que le rappel diminue avec le temps écoulé depuis la lecture initiale du texte proposé aux participants de cette étude.", bodyX, 100f)
        val doc = structure(listOf(page(1, lines)))
        assertTrue(doc.of(BlockKind.CAPTION).isEmpty())
        assertEquals(1, doc.of(BlockKind.PARAGRAPH).size)
    }

    // ---- footnotes ----

    @Test
    fun smallNumberedTextAtTheBottomIsAFootnote() {
        val lines = ArrayList<PdfTextLine>()
        lines.addAll(paragraphLines(para1, bodyX, 100f))
        lines.addAll(paragraphLines(para2, bodyX, 200f))
        lines.add(pl("1 Voir aussi l'étude de référence citée plus haut dans le texte principal.", bodyX, 740f, size = 8f))
        lines.add(pl("2 Les chiffres sont arrondis à l'unité.", bodyX, 752f, size = 8f))
        val doc = structure(listOf(page(1, lines)))
        assertEquals(listOf("1 Voir aussi l'étude de référence citée plus haut dans le texte principal.", "2 Les chiffres sont arrondis à l'unité."), doc.of(BlockKind.FOOTNOTE).map { it.text })
        assertEquals(listOf(para1, para2), doc.of(BlockKind.PARAGRAPH).map { it.text })
    }

    // ---- references ----

    @Test
    fun entriesAfterAReferencesHeadingAreOneBlockEach() {
        val lines = ArrayList<PdfTextLine>()
        lines.add(pl("Références", bodyX, 100f, size = 14f, bold = true))
        lines.add(pl("[1] Duggan, G. B., et Payne, S. J. (2009). Text skimming: the process and", bodyX, 130f, size = 10f, width = 440f))
        lines.add(pl("effectiveness of foraging through text under time pressure. JEP:A, 15(3), 228–242.", bodyX + 14f, 142f, size = 10f, width = 440f))
        lines.add(pl("[2] Dunlosky, J., Rawson, K. A., Marsh, E. J., Nathan, M. J., et Willingham, D. T.", bodyX, 154f, size = 10f, width = 440f))
        lines.add(pl("(2013). Improving students' learning with effective learning techniques.", bodyX + 14f, 166f, size = 10f, width = 420f))
        lines.add(pl("[3] Rayner, K. et al. (2016). So much to read, so little time.", bodyX, 178f, size = 10f, width = 330f))
        val doc = structure(listOf(page(1, lines)))
        val refs = doc.of(BlockKind.REFERENCE)
        assertEquals(3, refs.size)
        assertTrue(refs[0].text.startsWith("[1] Duggan") && refs[0].text.endsWith("228–242."))
        assertTrue(refs[1].text.contains("(2013). Improving"))
        assertEquals("Références", doc.headings().single().second)
    }

    @Test
    fun authorYearEntriesWithHangingIndentAreSplit() {
        val lines = ArrayList<PdfTextLine>()
        lines.add(pl("Bibliographie", bodyX, 100f, size = 14f, bold = true))
        lines.add(pl("Dunlosky, J., Rawson, K. A., Marsh, E. J., Nathan, M. J., et Willingham, D. T. (2013).", bodyX, 130f, size = 10f, width = 440f))
        lines.add(pl("Improving students' learning with effective learning techniques. Psychological", bodyX + 14f, 142f, size = 10f, width = 440f))
        lines.add(pl("Science in the Public Interest, 14(1), 4–58.", bodyX + 14f, 154f, size = 10f, width = 250f))
        lines.add(pl("Rayner, K., Schotter, E. R., Masson, M. E. J., Potter, M. C., et Treiman, R. (2016).", bodyX, 166f, size = 10f, width = 440f))
        lines.add(pl("So much to read, so little time. Psychological Science in the Public Interest.", bodyX + 14f, 178f, size = 10f, width = 420f))
        val doc = structure(listOf(page(1, lines)))
        assertEquals(2, doc.of(BlockKind.REFERENCE).size)
    }

    // ---- formulas ----

    @Test
    fun isolatedMathematicalLinesAreFormulasAndManyOfThemWarn() {
        val lines = ArrayList<PdfTextLine>()
        var y = 100f
        repeat(7) { i ->
            lines.addAll(paragraphLines(para1.take(120) + " comme suit.", bodyX, y))
            y += 40f
            lines.add(pl("x² + y² = z² (${i + 1})", 220f, y, width = 150f))
            y += 40f
        }
        val doc = structure(listOf(page(1, lines)))
        assertEquals(7, doc.of(BlockKind.FORMULA).size)
        assertTrue(doc.warnings.contains(ImportWarning.COMPLEX_LAYOUT))
    }

    @Test
    fun aSingleFormulaIsKeptWithoutWarning() {
        val lines = ArrayList<PdfTextLine>()
        lines.addAll(paragraphLines(para1, bodyX, 100f))
        lines.add(pl("E = m × c²", 250f, 200f, width = 80f))
        lines.addAll(paragraphLines(para2, bodyX, 240f))
        val doc = structure(listOf(page(1, lines)))
        assertEquals(listOf("E = m × c²"), doc.of(BlockKind.FORMULA).map { it.text })
        assertFalse(doc.warnings.contains(ImportWarning.COMPLEX_LAYOUT))
    }

    // ---- columns ----

    private fun columnLines(prefix: String, x: Float, y0: Float, count: Int, width: Float = 225f): List<PdfTextLine> =
        (1..count).map { i -> pl("$prefix l$i lorem ipsum dolor sit amet elit sed", x, y0 + (i - 1) * 14f, width = width) }

    @Test
    fun twoColumnsGivenRowByRowAreReorderedColumnByColumn() {
        val left = columnLines("gauche", 72f, 120f, 12)
        val right = columnLines("droite", 310f, 120f, 12)
        // As a naive extractor gives them: each row, left segment then right segment.
        val interleaved = left.indices.flatMap { listOf(left[it], right[it]) }
        val title = pl("Un article sur deux colonnes", 150f, 70f, size = 18f, bold = true, width = 300f)
        val doc = structure(listOf(page(1, listOf(title) + interleaved)))
        val joined = doc.texts.joinToString(" ")
        assertTrue(joined.indexOf("gauche l1 ") in 0 until joined.indexOf("gauche l12 "))
        assertTrue(joined.indexOf("gauche l12 ") < joined.indexOf("droite l1 "))
        assertTrue(joined.indexOf("droite l1 ") < joined.indexOf("droite l12 "))
        assertEquals("Un article sur deux colonnes", doc.blocks.first().text)
        assertEquals(BlockKind.HEADING, doc.blocks.first().kind)
        assertFalse("clean columns do not call for a warning", doc.warnings.contains(ImportWarning.COMPLEX_LAYOUT))
    }

    @Test
    fun aParagraphRunsFromTheBottomOfTheLeftColumnToTheTopOfTheRightOne() {
        val left = (1..10).map { i -> pl("la phrase qui commence en bas de colonne $i et se poursuit", 72f, 120f + (i - 1) * 14f, width = 225f) }
        val right = (1..6).map { i -> pl("et continue en haut de la seconde colonne $i jusqu'au bout", 310f, 120f + (i - 1) * 14f, width = if (i == 6) 140f else 225f) }
        val filler = (1..4).map { i -> pl("un remplissage pour équilibrer la colonne de droite $i lorem ipsum", 310f, 120f + (5 + i) * 14f, width = 225f) }
        val doc = structure(listOf(page(1, (left.indices.map { listOf(left[it], (right + filler).getOrNull(it)) }.flatMap { it.filterNotNull() }))))
        val first = doc.of(BlockKind.PARAGRAPH).first()
        assertTrue(first.text, first.text.contains("colonne 10 et se poursuit et continue en haut de la seconde colonne 1"))
    }

    @Test
    fun aWideCaptionBetweenTwoColumnZonesKeepsItsPlace() {
        val leftTop = columnLines("gaucheA", 72f, 100f, 8)
        val rightTop = columnLines("droiteA", 310f, 100f, 8)
        val wide = pl("Figure 1: Une figure sur toute la largeur de la page avec sa légende explicative", 72f, 230f, size = 9f, width = 460f)
        val leftBottom = columnLines("gaucheB", 72f, 260f, 8)
        val rightBottom = columnLines("droiteB", 310f, 260f, 8)
        val lines = (0 until 8).flatMap { listOf(leftTop[it], rightTop[it]) } + wide + (0 until 8).flatMap { listOf(leftBottom[it], rightBottom[it]) }
        val doc = structure(listOf(page(1, lines)))
        val order = doc.texts.joinToString("\n")
        val positions = listOf("gaucheA l1 ", "droiteA l1 ", "Figure 1:", "gaucheB l1 ", "droiteB l1 ").map { order.indexOf(it) }
        assertTrue(positions.toString(), positions.all { it >= 0 } && positions == positions.sorted())
    }

    // ---- tables ----

    @Test
    fun rowsOfAlignedCellsBecomeATableAndWarn() {
        val lines = ArrayList<PdfTextLine>()
        lines.addAll(paragraphLines(para1, bodyX, 100f))
        val rows = listOf(listOf("Groupe", "Effectif", "Score moyen"), listOf("Témoin", "32", "12,4"), listOf("Test", "31", "15,8"), listOf("Total", "63", "14,1"))
        rows.forEachIndexed { r, cells ->
            cells.forEachIndexed { c, text -> lines.add(pl(text, 100f + c * 140f, 220f + r * 14f, size = 10f, width = text.length * 5f)) }
        }
        lines.addAll(paragraphLines(para2, bodyX, 320f))
        val doc = structure(listOf(page(1, lines)))
        assertEquals("Groupe\tEffectif\tScore moyen\nTémoin\t32\t12,4\nTest\t31\t15,8\nTotal\t63\t14,1", doc.of(BlockKind.TABLE).single().text)
        assertTrue(doc.warnings.contains(ImportWarning.COMPLEX_LAYOUT))
        assertEquals(listOf(para1, para2), doc.of(BlockKind.PARAGRAPH).map { it.text })
    }

    // ---- boxes, margin notes, lists ----

    @Test
    fun anIndentedSmallerBoxIsNotGluedToTheBodyParagraph() {
        val lines = ArrayList<PdfTextLine>()
        lines.addAll(paragraphLines(para1, bodyX, 100f))
        val box = paragraphLines("À retenir : les trois méthodes se complètent et doivent être combinées avec prudence selon le temps disponible.", bodyX + 24f, 100f + 4 * 14f, perLine = 9, size = 10f, pitch = 13f, fullWidth = 400f)
        lines.addAll(box)
        lines.addAll(paragraphLines(para2, bodyX, 100f + 4 * 14f + box.size * 13f + 2f))
        val doc = structure(listOf(page(1, lines)))
        val texts = doc.of(BlockKind.PARAGRAPH).map { it.text }
        assertEquals(3, texts.size)
        assertTrue(texts[1].startsWith("À retenir"))
        assertTrue(texts[2].startsWith("Les études"))
    }

    @Test
    fun bulletsBecomeListItemsWithoutTheirMarker() {
        val lines = ArrayList<PdfTextLine>()
        lines.addAll(paragraphLines(para1, bodyX, 100f))
        lines.add(pl("• premier point à retenir", bodyX + 12f, 200f, width = 160f))
        lines.add(pl("• second point un peu plus long qui", bodyX + 12f, 214f, width = 300f))
        lines.add(pl("tient sur deux lignes", bodyX + 24f, 228f, width = 120f))
        lines.add(pl("• troisième point", bodyX + 12f, 242f, width = 110f))
        val doc = structure(listOf(page(1, lines)))
        assertEquals(listOf("premier point à retenir", "second point un peu plus long qui tient sur deux lignes", "troisième point"), doc.of(BlockKind.LIST_ITEM).map { it.text })
    }

    @Test
    fun aMarginNoteBesideTheTextIsNotGluedToTheBodyParagraph() {
        val lines = ArrayList<PdfTextLine>()
        // Body text in a column 72..450, notes in a narrow column 470..560, the way a textbook sets them.
        val body = (1..20).map { i -> pl("ligne $i du texte principal qui court sur toute la colonne centrale du manuel", 72f, 150f + (i - 1) * 14f, width = 378f) }
        val notes = (1..6).map { i -> pl("Voir aussi la note $i du chapitre", 470f, 164f + (i - 1) * 14f, size = 9f, width = 90f) }
        val interleaved = ArrayList<PdfTextLine>()
        for (i in body.indices) {
            interleaved.add(body[i])
            notes.getOrNull(i - 1)?.let { interleaved.add(it) }
        }
        lines.addAll(interleaved)
        val doc = structure(listOf(page(1, lines)))
        val paragraphs = doc.of(BlockKind.PARAGRAPH).map { it.text }
        assertEquals(2, paragraphs.size)
        assertTrue(paragraphs[0].startsWith("ligne 1 du texte principal") && paragraphs[0].endsWith("manuel") && !paragraphs[0].contains("Voir aussi"))
        assertTrue(paragraphs[1].startsWith("Voir aussi la note 1") && paragraphs[1].contains("note 6"))
    }

    @Test
    fun aListOfKeyTermsGivesOneBlockPerDefinition() {
        val lines = ArrayList<PdfTextLine>()
        lines.add(pl("Key Terms", bodyX, 150f, size = 16f, bold = true))
        val terms =
            listOf(
                "cellule l'unité de base du vivant, qui contient un noyau et du cytoplasme.",
                "organite une structure spécialisée à l'intérieur d'une cellule eucaryote.",
                "membrane la fine enveloppe qui sépare la cellule de son milieu extérieur.",
            )
        terms.forEachIndexed { i, t -> lines.add(pl(t, bodyX, 190f + i * 14f, width = 400f)) }
        lines.add(pl("Fin de la liste, retour au texte ordinaire du chapitre.", bodyX, 190f + terms.size * 14f + 18f, width = 400f))
        val doc = structure(listOf(page(1, lines)))
        assertEquals(terms, doc.of(BlockKind.PARAGRAPH).map { it.text }.take(3))
    }

    @Test
    fun numberedExercisesAreSeparateParagraphs() {
        val lines = listOf(
            pl("1. Expliquez la différence entre une cellule procaryote et une cellule eucaryote.", bodyX, 150f, width = 430f),
            pl("2. Décrivez le rôle de la membrane plasmique dans les échanges avec le milieu.", bodyX, 164f, width = 430f),
            pl("3. Pourquoi les mitochondries sont-elles appelées les centrales de la cellule ?", bodyX, 178f, width = 430f),
        )
        val doc = structure(listOf(page(1, lines)))
        assertEquals(3, doc.of(BlockKind.PARAGRAPH).size)
    }

    // ---- title, abstract ----

    @Test
    fun theGivenTitleIsUsedWhenMeaningful() {
        val pages = listOf(headedPages()[0])
        assertEquals("Un titre fourni", structure(pages, title = "Un titre fourni").title)
        assertEquals("Mémoire et lecture", structure(pages, title = "Microsoft Word - rapport.docx").title)
        assertEquals("Mémoire et lecture", structure(pages, title = "rapport_final_v2.pdf").title)
        assertEquals("Mémoire et lecture", structure(pages, title = null).title)
        assertEquals("Mémoire et lecture", structure(pages, title = "Untitled").title)
    }

    @Test
    fun noTitleWhenNothingStandsOut() {
        val doc = structure(listOf(bodyPage(1, listOf(para1, para2))))
        assertNull(doc.title)
    }

    @Test
    fun anAbstractLabelOpeningAParagraphBecomesAHeading() {
        val lines = ArrayList<PdfTextLine>()
        lines.add(pl("Mémoire et lecture", bodyX, 100f, size = 20f, bold = true))
        lines.addAll(paragraphLines("Abstract. $para1", bodyX, 150f, size = 10f, pitch = 13f))
        lines.addAll(paragraphLines("Résumé — $para2", bodyX, 300f, size = 10f, pitch = 13f))
        val doc = structure(listOf(page(1, lines)))
        val blocks = doc.blocks.map { it.kind to it.text }
        assertTrue(blocks.toString(), blocks.contains(BlockKind.HEADING to "Abstract"))
        assertTrue(blocks.toString(), blocks.contains(BlockKind.HEADING to "Résumé"))
        assertTrue(doc.of(BlockKind.PARAGRAPH).any { it.text == para1 })
    }

    // ---- the PDF's own outline ----

    private fun outlinePages(): List<PdfPage> {
        val p1 = ArrayList<PdfTextLine>()
        p1.add(pl("Chapitre 1", bodyX, 100f, size = 26f))
        p1.add(pl("Les bases de la lecture", bodyX, 135f, size = 22f))
        p1.addAll(paragraphLines(para1, bodyX, 200f))
        p1.add(pl("1.1 Fixations", bodyX, 290f, size = 14f, bold = true))
        p1.addAll(paragraphLines(para2, bodyX, 315f))
        p1.add(pl("Un mot en gras", bodyX, 400f, bold = true))
        p1.addAll(paragraphLines(para3, bodyX, 420f))
        val p2 = ArrayList<PdfTextLine>()
        p2.add(pl("2 Mémoire", bodyX, 100f, size = 20f))
        p2.addAll(paragraphLines(para1, bodyX, 150f))
        p2.add(pl("Un gros titre de décoration", bodyX, 240f, size = 24f))
        p2.addAll(paragraphLines(para2, bodyX, 290f))
        return listOf(page(1, p1), page(2, p2))
    }

    @Test
    fun outlineEntriesAreTheHeadings() {
        val outline =
            listOf(
                PdfOutlineEntry("Chapitre 1 : Les bases de la lecture", 1, 1),
                PdfOutlineEntry("1.1. Fixations", 2, 1),
                PdfOutlineEntry("2 Mémoire", 1, 2),
                PdfOutlineEntry("Annexe", 1, 99),
            )
        val doc = structure(outlinePages(), outline = outline)
        val headings = doc.headings()
        assertEquals(listOf(1 to "Chapitre 1 Les bases de la lecture", 2 to "1.1 Fixations", 1 to "2 Mémoire"), headings.filter { it.second != "Un mot en gras" })
        assertFalse("a big decorative line is not promoted when an outline exists", headings.any { it.second.contains("décoration") })
        assertFalse(headings.any { it.second == "Annexe" })
    }

    @Test
    fun anOutlineEntryWithoutAMatchingLineIsInsertedAtTheTopOfItsPage() {
        val outline = listOf(PdfOutlineEntry("Introduction générale", 1, 1), PdfOutlineEntry("2 Mémoire", 1, 2))
        val doc = structure(outlinePages(), outline = outline)
        assertEquals(BlockKind.HEADING, doc.blocks.first().kind)
        assertEquals("Introduction générale", doc.blocks.first().text)
        assertEquals(1, doc.blocks.first().page)
        assertEquals(1, doc.blocks.first().level)
    }

    @Test
    fun smallBoldRunInTitlesStayAtADeeperLevelWithAnOutline() {
        val outline = listOf(PdfOutlineEntry("Les bases de la lecture", 1, 1), PdfOutlineEntry("1.1 Fixations", 2, 1))
        val doc = structure(outlinePages(), outline = outline)
        val bold = doc.headings().firstOrNull { it.second == "Un mot en gras" }
        assertNotNull(bold)
        assertEquals(3, bold!!.first)
    }

    @Test
    fun anOutlineLevelIsClampedAndTwoLinesCanMakeOneTitle() {
        val outline = listOf(PdfOutlineEntry("Chapitre 1 Les bases de la lecture", 9, 1))
        val doc = structure(outlinePages(), outline = outline)
        val heading = doc.of(BlockKind.HEADING).first()
        assertEquals(6, heading.level)
        assertEquals("Chapitre 1 Les bases de la lecture", heading.text)
        assertFalse(doc.texts.contains("Les bases de la lecture"))
    }

    // ---- textbooks: contents and index pages ----

    @Test
    fun aPageOfContentsBecomesCompactListItems() {
        val lines = ArrayList<PdfTextLine>()
        lines.add(pl("Table des matières", bodyX, 100f, size = 18f, bold = true))
        val entries = listOf("1 Introduction" to 5, "2 La mémoire de travail" to 17, "2.1 Modèles" to 19, "3 Les stratégies de lecture" to 41, "4 Conclusion" to 77, "5 Glossaire" to 80, "6 Bibliographie" to 91, "7 Annexes" to 99, "8 Remerciements" to 103)
        entries.forEachIndexed { i, (title, number) ->
            lines.add(pl("$title " + ". ".repeat(20) + number, bodyX, 150f + i * 18f, width = 440f))
        }
        val doc = structure(listOf(page(1, lines), bodyPage(2, listOf(para1), header = null)))
        val items = doc.of(BlockKind.LIST_ITEM).map { it.text }
        assertEquals(entries.map { it.first }, items)
        assertEquals("Table des matières", doc.headings().first().second)
        assertEquals(1, doc.of(BlockKind.PARAGRAPH).size)
    }

    @Test
    fun anIndexPageIsOneCompactBlock() {
        val lines = ArrayList<PdfTextLine>()
        lines.add(pl("Index", bodyX, 100f, size = 18f, bold = true))
        val terms = (1..30).map { "terme$it, ${it * 3}, ${it * 5}–${it * 5 + 2}" }
        terms.forEachIndexed { i, t -> lines.add(pl(t, bodyX, 140f + i * 14f, size = 10f, width = 150f)) }
        val doc = structure(listOf(page(1, lines)))
        val items = doc.of(BlockKind.LIST_ITEM)
        assertEquals(1, items.size)
        assertTrue(items.single().text.startsWith("terme1; terme2; terme3"))
        assertFalse(items.single().text.contains("15–17"))
    }

    // ---- degenerate input ----

    @Test
    fun aDocumentWithoutTextIsEmpty() {
        try {
            structure(listOf(page(1, emptyList()), page(2, listOf(pl("   ", 72f, 100f)))))
            fail("expected EMPTY_DOCUMENT")
        } catch (e: DocumentParseException) {
            assertEquals(ImportError.EMPTY_DOCUMENT, e.error)
        }
        try {
            structure(emptyList())
            fail("expected EMPTY_DOCUMENT")
        } catch (e: DocumentParseException) {
            assertEquals(ImportError.EMPTY_DOCUMENT, e.error)
        }
    }

    @Test
    fun ligaturesAndControlCharactersAreCleaned() {
        val doc = structure(listOf(page(1, listOf(pl("Un ﬁchier de ﬂux avec (cid:12) des re­pères.", bodyX, 100f, width = 300f)))))
        assertEquals("Un fichier de flux avec des repères.", doc.of(BlockKind.PARAGRAPH).single().text)
    }

    // ---- scale ----

    @Test
    fun aThousandPagesAreStructuredInSeconds() {
        val pages =
            (1..1000).map { n ->
                val lines = ArrayList<PdfTextLine>()
                lines.add(pl("Manuel de lecture — chapitre ${(n - 1) / 40 + 1}", bodyX, 36f, size = 9f))
                if (n % 40 == 1) lines.add(pl("${(n - 1) / 40 + 1} Un chapitre sur la mémoire", bodyX, 150f, size = 18f, bold = true))
                var y = if (n % 40 == 1) 190f else 150f
                repeat(3) { k ->
                    val l = paragraphLines("$para1 $para2 ($n/$k).", bodyX, y)
                    lines.addAll(l)
                    y += l.size * 14f + 12f
                }
                lines.add(pl("$n", 300f, pageNumberY, size = 9f))
                page(n, lines)
            }
        val started = System.nanoTime()
        val doc = structure(pages)
        val seconds = (System.nanoTime() - started) / 1e9
        assertTrue("took $seconds s", seconds < 8.0)
        assertEquals(25, doc.of(BlockKind.HEADING).size)
        assertEquals(3000, doc.of(BlockKind.PARAGRAPH).size)
        assertFalse(doc.texts.any { it.startsWith("Manuel de lecture") })

        // The same book with a bookmark on every page: matching a thousand entries to their lines is just as quick.
        val outline = (1..1000).map { n -> PdfOutlineEntry(if (n % 40 == 1) "${(n - 1) / 40 + 1} Un chapitre sur la mémoire" else "Section $n", if (n % 40 == 1) 1 else 2, n) }
        val startedWithOutline = System.nanoTime()
        val withOutline = structure(pages, outline = outline)
        val secondsWithOutline = (System.nanoTime() - startedWithOutline) / 1e9
        assertTrue("took $secondsWithOutline s with an outline", secondsWithOutline < 8.0)
        assertEquals(1000, withOutline.of(BlockKind.HEADING).size)
    }
}
