package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.FixedWidthText
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfTextLine
import io.github.benidrissa.lectio.model.SpanKind
import io.github.benidrissa.lectio.model.TextSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Program listings in a PDF: lines set in a fixed-width font become code blocks that keep their lines and their indentation. */
class PdfCodeTest {
    private val parsers = LectioParsers()

    private val para1 = "Le cerveau humain traite l'information écrite en alternant des fixations et des mouvements rapides des yeux ce qui explique pourquoi la lecture dépend de la compréhension plus que de la vitesse pure."
    private val para2 = "Les études sur la mémoire montrent que se tester après la lecture aide davantage que relire le même texte plusieurs fois de suite pendant la même séance de travail à la maison."
    private val para3 = "Enfin la répétition espacée complète ces deux approches en répartissant les révisions sur plusieurs jours afin de consolider durablement ce qui a été appris pendant la lecture."

    private val codeSize = 9f

    /** One character of the listing font, in points. */
    private val unit = 4.5f
    private val codePitch = 11f

    /** A line of code whose first character stands in [column], counted from [left]. */
    private fun code(text: String, column: Int, y: Float, left: Float = 90f): PdfTextLine =
        PdfTextLine(text, left + column * unit, y, text.length * unit, codeSize * 1.2f, codeSize, monospace = true)

    private fun structure(vararg pages: PdfPage) = parsers.structurePdf(pages.toList(), null, null)

    @Test
    fun aListingKeepsItsLinesItsIndentationAndItsBlankLines() {
        val lines = ArrayList<PdfTextLine>()
        val first = paragraphLines(para1, 72f, 100f)
        lines.addAll(first)
        var y = 100f + first.size * 14f + 10f
        lines.add(code("def signe(x):", 0, y))
        lines.add(code("if x < 0:", 4, y + codePitch))
        lines.add(code("return -1", 8, y + 2 * codePitch))
        lines.add(code("return 1", 4, y + 3 * codePitch))
        // One blank line, then the call.
        lines.add(code("print(signe(-3))", 0, y + 5 * codePitch))
        y += 6 * codePitch + 10f
        lines.addAll(paragraphLines(para2, 72f, y))

        val doc = structure(page(1, lines))
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.CODE, BlockKind.PARAGRAPH), doc.blocks.map { it.kind })
        assertEquals("def signe(x):\n    if x < 0:\n        return -1\n    return 1\n\nprint(signe(-3))", doc.of(BlockKind.CODE).single().text)
        assertEquals(listOf(para1, para2), doc.of(BlockKind.PARAGRAPH).map { it.text })
    }

    @Test
    fun aLineOfRunningTextMadeOfCodeWordsStaysInItsParagraph() {
        val lines =
            listOf(
                pl("Pour charger les deux modules dont le chapitre a besoin on écrit simplement dans", 72f, 100f, width = 470f),
                // Nearly all of this line is names of functions, set in the listing font inside the sentence.
                PdfTextLine("numpy.linalg.norm puis collections.defaultdict et itertools.chain", 72f, 114f, 470f, 13.2f, 11f, monospace = true),
                pl("le fichier de départ, puis on poursuit la lecture du chapitre sans rien changer.", 72f, 128f, width = 400f),
            ) + paragraphLines(para2, 72f, 160f) + paragraphLines(para3, 72f, 230f)
        val doc = structure(page(1, lines))
        assertTrue(doc.of(BlockKind.CODE).isEmpty())
        assertEquals(3, doc.of(BlockKind.PARAGRAPH).size)
        assertTrue(doc.of(BlockKind.PARAGRAPH).first().text.contains("on écrit simplement dans numpy.linalg.norm puis collections.defaultdict et itertools.chain le fichier"))
    }

    @Test
    fun aListingRunsOverThePageBreakWithItsIndentation() {
        // A book: the margins of left-hand and right-hand pages differ by 18 points.
        val p1 = ArrayList<PdfTextLine>()
        val first = paragraphLines(para1, 72f, 100f)
        p1.addAll(first)
        val y = 100f + first.size * 14f + 10f
        p1.add(code("def traiter(items):", 0, y))
        p1.add(code("for item in items:", 4, y + codePitch))
        // The second page holds nothing but the end of the listing, all of it indented: only the margin of the other
        // left-hand pages says how much.
        val p2 = listOf(code("afficher(item)", 8, 150f, left = 108f), code("return len(items)", 4, 150f + codePitch, left = 108f))
        val p3 = paragraphLines(para2, 72f, 150f)
        val p4 = paragraphLines(para3, 90f, 150f)

        val doc = structure(page(1, p1), page(2, p2), page(3, p3), page(4, p4))
        assertEquals("def traiter(items):\n    for item in items:\n        afficher(item)\n    return len(items)", doc.of(BlockKind.CODE).single().text)
        assertEquals(listOf(para1, para2, para3), doc.of(BlockKind.PARAGRAPH).map { it.text })
    }

    @Test
    fun aDocumentTypedInAFixedWidthFontFromEndToEndIsTextToRead() {
        val lines = ArrayList<PdfTextLine>()
        var y = 100f
        for (p in listOf(para1, para2, para3)) {
            val l = paragraphLines(p, 72f, y).map { it.copy(monospace = true) }
            lines.addAll(l)
            y += l.size * 14f + 10f
        }
        val doc = structure(page(1, lines))
        assertTrue(doc.of(BlockKind.CODE).isEmpty())
        assertEquals(listOf(para1, para2, para3), doc.of(BlockKind.PARAGRAPH).map { it.text })
    }

    @Test
    fun aCommentSetApartOnTheLineComesBackWithItsSpacesAndIsNotATable() {
        val lines = ArrayList<PdfTextLine>()
        val first = paragraphLines(para1, 72f, 100f)
        lines.addAll(first)
        val y = 100f + first.size * 14f + 10f
        // An extractor cuts a line at a wide run of spaces: statement and comment arrive as two pieces of the same row.
        listOf("x = 1" to "# un", "total = x + 2" to "# trois", "print(total)" to "# affiche").forEachIndexed { row, (statement, comment) ->
            lines.add(code(statement, 0, y + row * codePitch))
            lines.add(code(comment, 20, y + row * codePitch))
        }
        lines.addAll(paragraphLines(para2, 72f, y + 3 * codePitch + 10f))
        val doc = structure(page(1, lines))
        assertTrue(doc.of(BlockKind.TABLE).isEmpty())
        assertEquals("x = 1               # un\ntotal = x + 2       # trois\nprint(total)        # affiche", doc.of(BlockKind.CODE).single().text)
    }

    @Test
    fun shortLinesOfCodeAreNotTakenForTheLabelsOfAFigure() {
        val lines = ArrayList<PdfTextLine>()
        val first = paragraphLines(para1, 72f, 100f)
        lines.addAll(first)
        val y = 100f + first.size * 14f + 10f
        val listing = listOf("a = 1" to 0, "if a:" to 0, "b = 2" to 4, "if b:" to 4, "c = 3" to 8, "d = 4" to 8, "print(a)" to 0)
        listing.forEachIndexed { row, (text, column) -> lines.add(code(text, column, y + row * codePitch)) }
        lines.addAll(paragraphLines(para2, 72f, y + listing.size * codePitch + 10f))
        val doc = structure(page(1, lines))
        assertEquals("a = 1\nif a:\n    b = 2\n    if b:\n        c = 3\n        d = 4\nprint(a)", doc.of(BlockKind.CODE).single().text)
    }

    @Test
    fun aSmallListingAtTheFootOfThePageIsNotAFootnote() {
        val lines = ArrayList<PdfTextLine>()
        lines.addAll(paragraphLines(para1, 72f, 100f))
        lines.addAll(paragraphLines(para2, 72f, 200f))
        // "1 + 1" opens like the number of a note; it is the first line of a session.
        lines.add(code("1 + 1", 0, 600f))
        lines.add(code("2", 0, 600f + codePitch))
        val doc = structure(page(1, lines))
        assertTrue(doc.of(BlockKind.FOOTNOTE).isEmpty())
        assertEquals("1 + 1\n2", doc.of(BlockKind.CODE).single().text)
    }

    // ---- what looks like something else ----

    @Test
    fun aNumberPrintedByAProgramAtTheEdgeOfThePageIsNotThePageNumber() {
        val p1 = paragraphLines(para1, 72f, 150f) + paragraphLines(para2, 72f, 250f)
        // The second page opens with the end of a session: "42" is its answer. Its own number, alone at the foot, goes.
        val p2 =
            listOf(code(">>> 6 * 7", 0, 90f), code("42", 0, 90f + codePitch), code(">>> quit()", 0, 90f + 2 * codePitch)) +
                paragraphLines(para3, 72f, 200f) +
                listOf(PdfTextLine("2", 300f, 800f, 4.5f, codeSize * 1.2f, codeSize, monospace = true))
        val doc = structure(page(1, p1), page(2, p2))
        assertEquals(">>> 6 * 7\n42\n>>> quit()", doc.of(BlockKind.CODE).single().text)
        assertFalse(doc.texts.any { it == "2" })
    }

    @Test
    fun aRunningFootWithTheTitleOfTheSectionDoesNotCutAListingInTwo() {
        val p1 = ArrayList<PdfTextLine>()
        p1.addAll(paragraphLines(para1, 72f, 150f))
        p1.add(code("projet", 0, 660f))
        p1.add(code("├── LISEZMOI.md", 0, 660f + codePitch))
        p1.add(pl("Le sommeil et la mémoire | 25", 72f, 800f, size = 9f))
        val p2 = ArrayList<PdfTextLine>()
        p2.add(code("└── sources", 0, 150f))
        p2.addAll(paragraphLines(para2, 72f, 200f))
        p2.add(pl("26 | Chapitre 2 : Les méthodes de lecture", 72f, 800f, size = 9f))
        val doc = structure(page(1, p1), page(2, p2))
        assertEquals("projet\n├── LISEZMOI.md\n└── sources", doc.of(BlockKind.CODE).single().text)
        assertFalse(doc.texts.any { it.contains("| 25") || it.startsWith("26 |") })
    }

    @Test
    fun aLineWithABarAndANumberThatDoesNotComeBackIsPartOfTheText() {
        // Three pages; only the last one ends with such a line, at the very foot of the page: it is a total, not a running foot.
        val p1 = paragraphLines(para1, 72f, 150f)
        val p2 = paragraphLines(para2, 72f, 150f)
        val p3 = paragraphLines(para3, 72f, 150f) + listOf(pl("Total des inscrits | 45", 72f, 760f))
        val doc = structure(page(1, p1), page(2, p2), page(3, p3))
        assertTrue(doc.texts.any { it == "Total des inscrits | 45" })
    }

    @Test
    fun aNameAloneOnItsLineAboveItsExplanationIsATermNotAListing() {
        val lines = ArrayList<PdfTextLine>()
        val first = paragraphLines(para1, 72f, 100f)
        lines.addAll(first)
        var y = 100f + first.size * 14f + 12f
        val definitions = listOf("LecteurDeTexte" to "Un lecteur pour les fichiers de texte brut.", "contenu()" to "Rend le texte sans aucun traitement.")
        for ((term, definition) in definitions) {
            lines.add(code(term, 0, y))
            lines.add(pl(definition, 108f, y + 14f))
            y += 2 * 14f + 6f
        }
        // A command of one word followed by ordinary, unindented text is a listing of one line.
        lines.add(code("quit()", 0, y))
        lines.addAll(paragraphLines(para2, 72f, y + 30f))
        val doc = structure(page(1, lines))
        assertEquals(listOf("quit()"), doc.of(BlockKind.CODE).map { it.text })
        val terms = doc.blocks.filter { it.spans.isNotEmpty() }
        assertEquals(listOf("LecteurDeTexte", "contenu()"), terms.map { it.text })
        assertTrue(terms.all { it.kind == BlockKind.PARAGRAPH && it.spans == listOf(TextSpan(0, it.text.length, SpanKind.CODE)) })
        assertTrue(doc.of(BlockKind.PARAGRAPH).any { it.text == "Un lecteur pour les fichiers de texte brut." })
    }

    @Test
    fun aNoteThatEndsWithAnAddressInTheListingFontIsStillANote() {
        val lines = ArrayList<PdfTextLine>()
        lines.addAll(paragraphLines(para1, 72f, 100f))
        lines.addAll(paragraphLines(para2, 72f, 200f))
        lines.add(pl("1 Le détail des mesures figure dans l'annexe en ligne du rapport, à l'adresse indiquée ici", 72f, 660f, size = 8f, width = 400f))
        lines.add(PdfTextLine("(https://exemple.org/annexes/mesures.html).", 72f, 670f, 190f, 9.6f, 8f, monospace = true))
        val doc = structure(page(1, lines))
        assertTrue(doc.of(BlockKind.CODE).isEmpty())
        val note = doc.of(BlockKind.FOOTNOTE).single().text
        assertTrue(note, note.startsWith("1 Le détail des mesures") && note.endsWith("(https://exemple.org/annexes/mesures.html)."))
    }

    @Test
    fun anAddressCutAfterItsSchemeStaysInItsSentence() {
        val lines =
            listOf(
                pl("Le formulaire d'inscription et le programme complet de la formation se trouvent à l'adresse http:", 72f, 100f, width = 470f),
                PdfTextLine("//exemple.org/inscription.", 72f, 114f, 140f, 13.2f, 11f, monospace = true),
            ) + paragraphLines(para2, 72f, 160f) + paragraphLines(para3, 72f, 230f)
        val doc = structure(page(1, lines))
        assertTrue(doc.of(BlockKind.CODE).isEmpty())
        assertTrue(doc.of(BlockKind.PARAGRAPH).first().text.endsWith("se trouvent à l'adresse http://exemple.org/inscription."))
        assertEquals(3, doc.of(BlockKind.PARAGRAPH).size)
    }

    @Test
    fun aTableWhoseFirstColumnIsInTheListingFontIsStillATable() {
        val lines = ArrayList<PdfTextLine>()
        val first = paragraphLines(para1, 72f, 100f)
        lines.addAll(first)
        val y = 100f + first.size * 14f + 12f
        val rows = listOf("len(seq)" to "Longueur d'une séquence", "list(seq)" to "Séquence changée en liste", "max(args)" to "Le plus grand des arguments", "min(args)" to "Le plus petit des arguments", "sorted(seq)" to "Liste triée des éléments", "tuple(seq)" to "Séquence changée en n-uplet")
        rows.forEachIndexed { row, (name, description) ->
            lines.add(code(name, 0, y + row * 14f))
            lines.add(pl(description, 200f, y + row * 14f, size = 10f))
        }
        lines.addAll(paragraphLines(para2, 72f, y + rows.size * 14f + 12f))
        val doc = structure(page(1, lines))
        assertTrue(doc.of(BlockKind.CODE).isEmpty())
        assertEquals(rows.joinToString("\n") { "${it.first}\t${it.second}" }, doc.of(BlockKind.TABLE).single().text)
    }

    @Test
    fun commentsLinedUpBesideTheirStatementsDoNotMakeTwoColumns() {
        val p1 = paragraphLines(para1, 72f, 150f) + paragraphLines(para2, 72f, 250f) + paragraphLines(para3, 72f, 350f)
        // A page of nothing but code: twelve statements, five of them with a comment far to their right.
        val p2 = ArrayList<PdfTextLine>()
        for (row in 0 until 12) {
            val y = 150f + row * codePitch
            p2.add(code("valeur_$row = calcule(donnees, $row)", 0, y))
            if (row % 3 == 0 || row == 1) p2.add(code("# explique la ligne numéro $row", 50, y))
        }
        val doc = structure(page(1, p1), page(2, p2))
        val listing = doc.of(BlockKind.CODE).single().text.lines()
        assertEquals(12, listing.size)
        assertEquals("valeur_0 = calcule(donnees, 0)" + " ".repeat(20) + "# explique la ligne numéro 0", listing[0])
        assertEquals("valeur_2 = calcule(donnees, 2)", listing[2])
        assertTrue(doc.of(BlockKind.PARAGRAPH).none { it.text.contains("explique la ligne") })
    }

    @Test
    fun aTitleSetInTheListingFontAfterAListingIsNotCode() {
        val lines = ArrayList<PdfTextLine>()
        val first = paragraphLines(para1, 72f, 100f)
        lines.addAll(first)
        var y = 100f + first.size * 14f + 12f
        lines.add(code("compteur = Counter(mots)", 0, y))
        lines.add(code("print(compteur)", 0, y + codePitch))
        y += codePitch + 44f
        // The name of the next function, as the title of its section: larger than the text.
        lines.add(PdfTextLine("Counter.most_common", 72f, y, 19 * 7.5f, 18f, 15f, monospace = true))
        lines.addAll(paragraphLines(para2, 72f, y + 34f))
        val doc = structure(page(1, lines))
        assertEquals(listOf("compteur = Counter(mots)\nprint(compteur)"), doc.of(BlockKind.CODE).map { it.text })
        assertEquals(listOf("Counter.most_common"), doc.of(BlockKind.HEADING).map { it.text })
    }

    @Test
    fun aNumberedStepThatIntroducesAListingIsNotAHeading() {
        val lines = ArrayList<PdfTextLine>()
        val first = paragraphLines(para1, 72f, 100f)
        lines.addAll(first)
        var y = 100f + first.size * 14f + 24f
        lines.add(pl("1. Recopier les trois lignes suivantes, puis les exécuter :", 72f, y))
        y += 24f
        lines.add(code("a = 3", 0, y))
        lines.add(code("b = 4", 0, y + codePitch))
        lines.add(code("print(a + b)", 0, y + 2 * codePitch))
        lines.addAll(paragraphLines(para2, 72f, y + 2 * codePitch + 30f))
        val doc = structure(page(1, lines))
        assertTrue(doc.of(BlockKind.HEADING).isEmpty())
        assertEquals("a = 3\nb = 4\nprint(a + b)", doc.of(BlockKind.CODE).single().text)
    }

    // ---- the text of a fixed-width line, from the place of its characters ----

    private fun rebuild(text: String, columns: List<Int>, advance: Float = 5.4f): String? {
        val glyphs = text.map { it.toString() }
        return FixedWidthText.rebuild(glyphs, FloatArray(glyphs.size) { 100f + columns[it] * advance }, FloatArray(glyphs.size) { advance })
    }

    @Test
    fun charactersGoBackToTheirColumnsWhetherTheSpacesWereDrawnOrSkipped() {
        // "x=1" then a comment eight columns further, the gap skipped over without any space character.
        assertEquals("x=1     #a", rebuild("x=1#a", listOf(0, 1, 2, 8, 9)))
        // The same line with its spaces drawn: the blanks count for nothing, the columns say it all.
        assertEquals("x=1     #a", rebuild("x=1     #a", (0..9).toList()))
        // Leading spaces are not part of the text: the place of the line on the page carries the indentation.
        assertEquals("ab", rebuild("  ab", listOf(0, 1, 2, 3)))
        // A glyph of several characters (an emoji, a ligature) fills one column like any other.
        val glyphs = listOf("a", "\uD83D\uDE80", "b")
        assertEquals("a\uD83D\uDE80 b", FixedWidthText.rebuild(glyphs, floatArrayOf(0f, 6f, 18f), floatArrayOf(6f, 6f, 6f)))
    }

    @Test
    fun aFontThatIsNotFixedWidthAfterAllIsLeftAlone() {
        val glyphs = "illumination".map { it.toString() }
        val widths = FloatArray(glyphs.size) { if (glyphs[it] == "i" || glyphs[it] == "l") 2.2f else if (glyphs[it] == "m") 8f else 5f }
        val starts = FloatArray(glyphs.size)
        for (i in 1 until glyphs.size) starts[i] = starts[i - 1] + widths[i - 1]
        assertNull(FixedWidthText.rebuild(glyphs, starts, widths))
        assertNull(FixedWidthText.rebuild(emptyList(), FloatArray(0), FloatArray(0)))
        assertNull(FixedWidthText.rebuild(listOf(" ", " "), floatArrayOf(0f, 5f), floatArrayOf(5f, 5f)))
    }
}
