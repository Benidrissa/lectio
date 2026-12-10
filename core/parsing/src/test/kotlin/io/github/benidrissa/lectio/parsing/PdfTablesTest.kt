package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.CELL_BREAK
import io.github.benidrissa.lectio.model.ParsedDocument
import io.github.benidrissa.lectio.model.PdfGap
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfShapes
import io.github.benidrissa.lectio.model.PdfTextLine
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.text.ContentBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tables of a PDF: found from the grid the page draws (the boxes of the cells, rules, a tinted panel), rebuilt as rows of cells
 * with the piece of the page they were read from, and left alone where the page draws something else with boxes.
 */
class PdfTablesTest {
    private val parsers = LectioParsers()
    private val x0 = 60f

    /** What a synthetic page draws. */
    private class Drawn {
        private val boxes = ArrayList<Float>()
        private val tones = ArrayList<Byte>()
        private val kinds = ArrayList<Byte>()

        fun shape(x: Float, y: Float, width: Float, height: Float, tone: Int = 90, kind: Byte = PdfShapes.BOX): Drawn {
            boxes.addAll(listOf(x, y, width, height))
            tones.add(tone.toByte())
            kinds.add(kind)
            return this
        }

        /** A level rule, as thin as a printer draws it. */
        fun rule(x: Float, y: Float, width: Float, tone: Int = 0): Drawn = shape(x, y, width, 0.6f, tone)

        /** The boxes of the cells of a grid: [rows] rows of [height] under [top], one column from each of [lefts] to the next. */
        fun grid(lefts: List<Float>, top: Float, rows: Int, height: Float = 22f): Drawn {
            for (r in 0 until rows) for (c in 0 until lefts.size - 1) shape(lefts[c], top + r * height, lefts[c + 1] - lefts[c], height)
            return this
        }

        fun build(): PdfShapes = PdfShapes(boxes.toFloatArray(), tones.toByteArray(), kinds.toByteArray())
    }

    private fun page(number: Int, lines: List<PdfTextLine>, drawn: Drawn): PdfPage = PdfPage(number, 595f, 842f, lines, drawn.build())

    private fun structure(vararg pages: PdfPage): ParsedDocument = parsers.structurePdf(pages.toList(), null, null)

    private fun ParsedDocument.tables(): List<RawBlock> = blocks.filter { it.kind == BlockKind.TABLE }

    private fun ParsedDocument.textOutsideTables(): String = blocks.filter { it.kind != BlockKind.TABLE }.joinToString(" ") { it.text }

    /**
     * One printed row of a table as a PDF gives it: one line of text with a wide blank between two cells. [lefts] says where the
     * text of each cell starts; an empty cell prints nothing.
     */
    private fun row(cells: List<String>, lefts: List<Float>, y: Float, size: Float = 9f): PdfTextLine {
        val text = StringBuilder()
        val gaps = ArrayList<PdfGap>()
        var first = Float.NaN
        var end = 0f
        for ((k, cell) in cells.withIndex()) {
            if (cell.isEmpty()) continue
            if (first.isNaN()) {
                first = lefts[k]
            } else {
                text.append("   ")
                gaps.add(PdfGap(text.length, end, lefts[k]))
            }
            text.append(cell)
            end = lefts[k] + cell.length * size * 0.5f
        }
        return PdfTextLine(text.toString(), first, y, end - first, size * 1.2f, size, gaps = gaps)
    }

    private val before =
        "Le verger du nord donne ses premiers fruits au début de la saison sèche, quand les pluies se font rares et que les marchés " +
            "de la région attendent les mangues avec impatience depuis plusieurs semaines déjà."
    private val after =
        "Les quantités récoltées varient beaucoup d'une année à l'autre selon la date des premières pluies, et les producteurs notent " +
            "chaque semaine ce que chaque parcelle a donné pour préparer la saison suivante."

    private val lefts = listOf(100f, 220f, 340f, 460f)
    private val starts = lefts.dropLast(1).map { it + 8f }
    private val harvest = listOf(listOf("Verger", "Fruit", "Kilos"), listOf("Nord", "Mangue", "120"), listOf("Sud", "Papaye", "85"), listOf("Est", "Goyave", "42"))
    private val harvestText = "Verger\tFruit\tKilos\nNord\tMangue\t120\nSud\tPapaye\t85\nEst\tGoyave\t42"

    /** A page of two paragraphs with, between them, what [between] adds: lines of text and what is drawn. */
    private fun pageWith(number: Int = 1, between: (MutableList<PdfTextLine>, Drawn) -> Unit): PdfPage {
        val lines = ArrayList(paragraphLines(before, x0, 100f))
        val drawn = Drawn()
        between(lines, drawn)
        lines.addAll(paragraphLines(after, x0, 520f))
        return page(number, lines, drawn)
    }

    private fun MutableList<PdfTextLine>.rows(rows: List<List<String>>, top: Float, height: Float = 22f, at: List<Float> = starts) {
        for ((r, cells) in rows.withIndex()) add(row(cells, at, top + r * height + 6f))
    }

    @Test
    fun aGridOfCellsBecomesATableWithThePieceOfThePageItWasReadFrom() {
        val doc =
            structure(
                pageWith { lines, drawn ->
                    lines.add(pl("Tableau 2.1 Récoltes par verger", 100f, 180f, bold = true))
                    drawn.grid(lefts, 200f, 4)
                    lines.rows(harvest, 200f)
                },
            )
        val table = doc.tables().single()
        assertEquals(harvestText, table.text)
        val clip = table.clip
        assertNotNull(clip)
        assertEquals(1, clip!!.page)
        assertTrue(clip.x in 95f..100f && clip.y in 195f..200f)
        assertTrue(clip.width in 360f..366f && clip.height in 88f..94f)
        // The rows are in the table and nowhere else; the label stays in the text, and is not a title.
        val outside = doc.textOutsideTables()
        assertFalse(outside.contains("Mangue"))
        assertTrue(outside.contains("Tableau 2.1 Récoltes par verger"))
        assertTrue(doc.blocks.none { it.kind == BlockKind.HEADING && it.text.startsWith("Tableau") })
        assertTrue(outside.contains("saison suivante"))
    }

    @Test
    fun theTableKeepsItsPlaceAndItsClipInTheDocument() {
        val doc =
            structure(
                pageWith { lines, drawn ->
                    drawn.grid(lefts, 200f, 4)
                    lines.rows(listOf(listOf("", "Lundi", "Mardi"), listOf("Matin", "Cueillette", "Tri"), listOf("Midi", "Pesée", "Vente"), listOf("Soir", "Arrosage", "Repos")), 200f)
                },
            )
        // The corner of the grid is empty: a cell all the same, in the text of the block as in the document built from it.
        assertTrue(doc.tables().single().text.startsWith("\tLundi\tMardi\nMatin\t"))
        val content = ContentBuilder.build(doc.blocks, "fr")
        val block = content.blocks.single { it.kind == BlockKind.TABLE }
        assertTrue(block.text.startsWith("\tLundi\tMardi\nMatin\t"))
        assertNotNull(block.clip)
        val index = content.blocks.indexOf(block)
        assertTrue(content.blocks[index - 1].text.contains("semaines déjà"))
        assertTrue(content.blocks[index + 1].text.startsWith("Les quantités"))
    }

    @Test
    fun rulesAtTheHeadAndTheFootWithColumnsOfBlanksAreATable() {
        val doc =
            structure(
                pageWith { lines, drawn ->
                    lines.add(pl("Table 3 Prix des fruits au marché", 100f, 180f, bold = true))
                    drawn.rule(100f, 200f, 360f).rule(100f, 220f, 360f).rule(100f, 290f, 360f)
                    lines.add(row(listOf("Fruit", "Prix", "Origine"), starts, 205f))
                    for ((k, cells) in listOf(listOf("Mangue", "350", "Nord"), listOf("Papaye", "275", "Sud"), listOf("Goyave", "180", "Est"), listOf("Ananas", "420", "Ouest")).withIndex()) {
                        lines.add(row(cells, starts, 226f + k * 16f))
                    }
                },
            )
        assertEquals("Fruit\tPrix\tOrigine\nMangue\t350\tNord\nPapaye\t275\tSud\nGoyave\t180\tEst\nAnanas\t420\tOuest", doc.tables().single().text)
    }

    @Test
    fun aTintedPanelIsATableWhenALabelNamesItOrABandHeadsIt() {
        val body = listOf(listOf("Mangue", "350", "Nord"), listOf("Papaye", "275", "Sud"), listOf("Goyave", "180", "Est"), listOf("Ananas", "420", "Ouest"))

        fun panel(label: String?, band: Boolean): ParsedDocument =
            structure(
                pageWith { lines, drawn ->
                    if (label != null) lines.add(pl(label, 100f, 180f, bold = true))
                    if (band) drawn.shape(100f, 200f, 360f, 20f, 40)
                    drawn.shape(100f, 220f, 360f, 76f, 92)
                    if (band) lines.add(row(listOf("Fruit", "Prix", "Origine"), starts, 205f))
                    for ((k, cells) in body.withIndex()) lines.add(row(cells, starts, 226f + k * 16f))
                },
            )
        // A panel alone, that nothing names: columns of words on a tint, which may be anything.
        assertTrue(panel(null, band = false).tables().isEmpty())
        // A line that only starts like a label ("Tableaux de bord", the plural of the word and no number) names nothing.
        assertTrue(panel("Tableaux de bord du verger", band = false).tables().isEmpty())
        assertEquals("Mangue\t350\tNord\nPapaye\t275\tSud\nGoyave\t180\tEst\nAnanas\t420\tOuest", panel("Tableau 4.2 Prix au marché", band = false).tables().single().text)
        assertEquals("Fruit\tPrix\tOrigine\nMangue\t350\tNord\nPapaye\t275\tSud\nGoyave\t180\tEst\nAnanas\t420\tOuest", panel(null, band = true).tables().single().text)
    }

    @Test
    fun aCellOnSeveralLinesIsOneCell() {
        val doc =
            structure(
                pageWith { lines, drawn ->
                    drawn.grid(lefts, 200f, 3, height = 30f)
                    lines.add(row(listOf("Parcelle", "Fruits", "Kilos"), starts, 206f))
                    // A sentence that goes on, and two names one under the other.
                    lines.add(row(listOf("Parcelle haute,", "Mangue", "120"), starts, 234f))
                    lines.add(row(listOf("côté rivière", "Papaye", ""), starts, 245f))
                    lines.add(row(listOf("Parcelle basse", "Goyave", "42"), starts, 264f))
                },
            )
        assertEquals("Parcelle\tFruits\tKilos\nParcelle haute, côté rivière\tMangue${CELL_BREAK}Papaye\t120\nParcelle basse\tGoyave\t42", doc.tables().single().text)
    }

    @Test
    fun aCellThatSpansTwoRowsGivesItsTextToTheFirst() {
        val doc =
            structure(
                pageWith { lines, drawn ->
                    drawn.grid(lefts, 200f, 1)
                    // The first column of the two rows that follow is one tall cell, its text set in its middle.
                    drawn.shape(100f, 222f, 120f, 44f)
                    drawn.grid(lefts.drop(1), 222f, 2)
                    drawn.grid(lefts, 266f, 1)
                    lines.add(row(listOf("Période", "Fruit", "Kilos"), starts, 206f))
                    lines.add(row(listOf("", "Mangue", "120"), starts, 228f))
                    lines.add(row(listOf("Saison sèche", "", ""), starts, 240f))
                    lines.add(row(listOf("", "Papaye", "85"), starts, 250f))
                    lines.add(row(listOf("Pluies", "Goyave", "42"), starts, 272f))
                },
            )
        assertEquals("Période\tFruit\tKilos\nSaison sèche\tMangue\t120\n\tPapaye\t85\nPluies\tGoyave\t42", doc.tables().single().text)
    }

    @Test
    fun theNamesOfTheColumnsPrintedOverTheGridAreItsFirstRow() {
        val doc =
            structure(
                pageWith { lines, drawn ->
                    lines.add(row(harvest[0], starts, 186f))
                    drawn.grid(lefts, 200f, 3)
                    lines.rows(harvest.drop(1), 200f)
                },
            )
        val table = doc.tables().single()
        assertEquals(harvestText, table.text)
        // The piece of the page shown for the table holds those names too.
        assertTrue(table.clip!!.y < 187f)
    }

    @Test
    fun cellsThatHoldDrawingsMakeAPictureOfTheTable() {
        val doc =
            structure(
                pageWith { lines, drawn ->
                    drawn.grid(lefts, 200f, 4)
                    lines.rows(harvest.map { listOf(it[0], it[1], "") }, 200f)
                    // The third column holds formulas that the page draws as shapes: small dark glyphs, which no text says.
                    for (r in 1..3) for (k in 0 until 3) drawn.shape(350f + k * 9f, 206f + r * 22f, 6f, 8f, 0, PdfShapes.PATH)
                },
            )
        assertTrue(doc.tables().isEmpty())
        val picture = doc.blocks.single { it.kind == BlockKind.IMAGE }
        assertTrue(picture.clip!!.y in 195f..200f && picture.clip!!.height in 88f..94f)
        // What the picture shows is not said twice.
        assertFalse(doc.blocks.joinToString(" ") { it.text }.contains("Mangue"))
    }

    @Test
    fun aGridUnderTheCaptionOfAFigureIsNotATable() {
        fun under(caption: String): ParsedDocument =
            structure(
                pageWith { lines, drawn ->
                    lines.add(pl(caption, 100f, 180f, bold = true))
                    drawn.grid(lefts, 200f, 4)
                    lines.rows(harvest, 200f)
                },
            )
        assertTrue(under("Schéma 3. Répartition des récoltes").tables().isEmpty())
        assertEquals(1, under("Tableau 3. Répartition des récoltes").tables().size)
        // The label of a box of text is not the caption of a drawing: a table set in a box is a table.
        assertEquals(harvestText, under("Encadré 3. Répartition des récoltes").tables().single().text)
    }

    @Test
    fun runningTextOnTwoColumnsInAPanelIsNotATable() {
        val left = listOf("Le marché ouvre tôt le matin", "et les premiers clients arrivent vite", "pour choisir les plus beaux fruits", "avant la grande chaleur de midi.", "Les vendeurs rangent alors leurs étals", "et comptent la recette de la journée.")
        val right = listOf("Une bonne mangue se reconnaît vite", "à son parfum et à sa couleur", "plus qu'à sa taille ou son poids.", "Les habitués le savent depuis longtemps", "et ne se fient jamais au prix", "affiché sur les ardoises du marché.")
        val doc =
            structure(
                pageWith { lines, drawn ->
                    // A boxed text set on two columns, the second on a lighter ground.
                    drawn.shape(60f, 190f, 475f, 130f, 92).shape(300f, 196f, 225f, 118f, 97)
                    for (k in left.indices) lines.add(row(listOf(left[k], right[k]), listOf(70f, 310f), 204f + k * 16f, size = 10f))
                },
            )
        assertTrue(doc.tables().isEmpty())
        val text = doc.blocks.joinToString(" ") { it.text }
        assertTrue(text.contains("grande chaleur de midi") && text.contains("ardoises du marché"))
    }

    @Test
    fun aPanelThatHoldsTextAndATableGivesTheTableAlone() {
        val doc =
            structure(
                pageWith { lines, drawn ->
                    drawn.shape(60f, 150f, 475f, 330f, 95)
                    lines.addAll(paragraphLines("Dans ce village, chaque famille tient le compte de ce que donnent ses arbres, et le tableau qui suit reprend les chiffres de la dernière saison.", 70f, 160f, perLine = 11, fullWidth = 450f))
                    lines.add(pl("Tableau 5.1 Récoltes de la saison", 100f, 250f, bold = true))
                    drawn.grid(lefts, 270f, 4)
                    lines.rows(harvest, 270f)
                },
            )
        val table = doc.tables().single()
        assertEquals(harvestText, table.text)
        assertTrue(table.clip!!.y in 265f..270f)
        assertTrue(doc.textOutsideTables().contains("chaque famille tient le compte"))
    }

    @Test
    fun anExerciseInItsBoxKeepsItsTextBesideItsTable() {
        val doc =
            structure(
                pageWith { lines, drawn ->
                    // The band of the title, the body of the box under it, and a small table in the body with its label under it.
                    drawn.shape(60f, 150f, 475f, 28f, 92).shape(60f, 178f, 475f, 232f, 92)
                    lines.add(pl("À vous de jouer 4.1", 70f, 158f, bold = true))
                    lines.addAll(paragraphLines("Deux vergers sont comparés dans le tableau qui suit, et l'on demande lequel des deux a donné le plus de fruits par arbre.", 70f, 190f, perLine = 11, fullWidth = 450f))
                    drawn.grid(lefts, 250f, 4)
                    lines.rows(harvest, 250f)
                    lines.add(pl("Tableau 4.3", 100f, 346f, bold = true))
                },
            )
        val table = doc.tables().single()
        assertEquals(harvestText, table.text)
        assertTrue(table.clip!!.y in 245f..250f && table.clip!!.height in 88f..94f)
        // The box is not shown as a picture of itself: its words are text.
        assertTrue(doc.blocks.none { it.kind == BlockKind.IMAGE })
        assertTrue(doc.textOutsideTables().contains("lequel des deux a donné le plus de fruits"))
        assertTrue(doc.textOutsideTables().contains("À vous de jouer 4.1"))
    }

    @Test
    fun aBandSetOverTheGridIsNotARowOfTheTable() {
        val doc =
            structure(
                pageWith { lines, drawn ->
                    // The title of a part, in a dark band set right against the table that follows it.
                    drawn.shape(100f, 150f, 360f, 48f, 30)
                    lines.add(pl("Les récoltes de la saison", 112f, 166f, size = 16f, bold = true))
                    drawn.grid(lefts, 200f, 4)
                    lines.rows(harvest, 200f)
                },
            )
        val table = doc.tables().single()
        assertEquals(harvestText, table.text)
        assertTrue(table.clip!!.y in 195f..200f)
    }

    @Test
    fun aLineThatRunsAcrossTheDrawnColumnsIsOneCell() {
        val doc =
            structure(
                pageWith { lines, drawn ->
                    lines.add(pl("Tableau 6.2 Dépenses du verger", 100f, 180f, bold = true))
                    drawn.grid(lefts, 200f, 4)
                    lines.add(row(listOf("Poste", "Dépense", "Mois"), starts, 206f))
                    // The name of a group of rows, printed across the cells of its row.
                    lines.add(pl("Frais de la première saison de récolte", 108f, 228f, size = 9f))
                    lines.add(row(listOf("Paniers", "120", "Mars"), starts, 250f))
                    lines.add(row(listOf("Échelles", "85", "Avril"), starts, 272f))
                },
            )
        assertEquals("Poste\tDépense\tMois\nFrais de la première saison de récolte\t\t\nPaniers\t120\tMars\nÉchelles\t85\tAvril", doc.tables().single().text)
    }

    @Test
    fun rulesOfTheLayoutDrawnInAnotherInkAreNotRulesOfTheTable() {
        val doc =
            structure(
                pageWith { lines, drawn ->
                    // Two rules of the layout over an exercise, as wide as the rules of the table that follows, in a darker ink.
                    drawn.rule(100f, 150f, 360f, tone = 10).rule(100f, 196f, 360f, tone = 10)
                    lines.addAll(paragraphLines("On demande de comparer les prix relevés au marché pendant la semaine, puis de dire quel fruit a le plus augmenté.", 100f, 160f, perLine = 9, fullWidth = 350f))
                    lines.add(pl("Table 3 Prix des fruits au marché", 100f, 210f, bold = true))
                    drawn.rule(100f, 230f, 360f, tone = 46).rule(100f, 250f, 360f, tone = 46).rule(100f, 320f, 360f, tone = 46)
                    lines.add(row(listOf("Fruit", "Prix", "Origine"), starts, 235f))
                    for ((k, cells) in listOf(listOf("Mangue", "350", "Nord"), listOf("Papaye", "275", "Sud"), listOf("Goyave", "180", "Est"), listOf("Ananas", "420", "Ouest")).withIndex()) {
                        lines.add(row(cells, starts, 256f + k * 16f))
                    }
                },
            )
        val table = doc.tables().single()
        assertEquals("Fruit\tPrix\tOrigine\nMangue\t350\tNord\nPapaye\t275\tSud\nGoyave\t180\tEst\nAnanas\t420\tOuest", table.text)
        assertTrue(table.clip!!.y in 225f..231f)
        assertTrue(doc.textOutsideTables().contains("quel fruit a le plus augmenté"))
    }

    @Test
    fun strokesThatLieAcrossOneAnotherAreADrawingNotATable() {
        val doc =
            structure(
                pageWith { lines, drawn ->
                    // A grid set on its corner: the bounds of its slanted strokes overlap one another.
                    for (k in 0 until 6) drawn.shape(120f + k * 30f, 200f + k * 12f, 150f, 90f, 0, PdfShapes.PATH)
                    lines.rows(listOf(listOf("A", "E", "I"), listOf("O", "U", "X"), listOf("A", "I", "O"), listOf("E", "U", "A")), 215f, at = listOf(150f, 230f, 310f))
                },
            )
        assertTrue(doc.tables().isEmpty())
    }

    @Test
    fun aTableWhoseRowsCannotBeToldIsShownAsItIsPrinted() {
        val doc =
            structure(
                pageWith { lines, drawn ->
                    lines.add(pl("Tableau 7.1 Avantages et limites", 100f, 180f, bold = true))
                    drawn.shape(100f, 200f, 360f, 20f, 40).shape(100f, 220f, 360f, 110f, 92)
                    val two = listOf(108f, 288f)
                    lines.add(row(listOf("Avantages", "Limites"), two, 205f))
                    // Items that go on over two lines in both columns, with nothing to say where a row ends.
                    lines.add(row(listOf("1. Récolte plus rapide", "1. Coût des paniers"), two, 228f))
                    lines.add(row(listOf("et moins fatigante", ""), two, 240f))
                    lines.add(row(listOf("2. Fruits moins abîmés", "2. Formation des cueilleurs"), two, 256f))
                    lines.add(row(listOf("au transport", ""), two, 268f))
                    lines.add(row(listOf("3. Tri plus simple", "3. Entretien du matériel"), two, 284f))
                    lines.add(row(listOf("au marché", ""), two, 296f))
                },
            )
        assertTrue(doc.tables().isEmpty())
        val picture = doc.blocks.single { it.kind == BlockKind.IMAGE }
        assertTrue(picture.clip!!.y in 195f..200f && picture.clip!!.height in 128f..134f)
        assertFalse(doc.blocks.joinToString(" ") { it.text }.contains("Fruits moins abîmés"))
    }

    @Test
    fun itemsNumberedDownOneColumnThenTheNextAreAListShownAsPrinted() {
        val doc =
            structure(
                pageWith { lines, drawn ->
                    lines.add(pl("Tableau 8.1 Les étapes de la récolte", 100f, 180f, bold = true))
                    drawn.shape(100f, 200f, 360f, 90f, 92)
                    val two = listOf(108f, 288f)
                    val left = listOf("1. Repérer les fruits mûrs", "2. Cueillir sans tirer", "3. Poser dans le panier", "4. Porter à l'ombre")
                    val right = listOf("5. Trier par taille", "6. Peser les paniers", "7. Noter les poids", "8. Charger la charrette")
                    for (k in left.indices) lines.add(row(listOf(left[k], right[k]), two, 208f + k * 18f))
                },
            )
        // Read as rows, the list would pair its first item with its fifth.
        assertTrue(doc.tables().isEmpty())
        assertEquals(1, doc.blocks.count { it.kind == BlockKind.IMAGE })
    }

    @Test
    fun aListWithItsMarksInAColumnIsNotATable() {
        val doc =
            structure(
                pageWith { lines, drawn ->
                    val two = listOf(100f, 130f, 460f)
                    drawn.grid(two, 200f, 4)
                    val items = listOf("Cueillir les fruits mûrs", "Trier les fruits abîmés", "Peser chaque panier", "Noter le poids du jour")
                    for ((k, item) in items.withIndex()) lines.add(row(listOf("■", item), listOf(108f, 138f), 206f + k * 22f))
                },
            )
        assertTrue(doc.tables().isEmpty())
        assertTrue(doc.blocks.joinToString(" ") { it.text }.contains("Peser chaque panier"))
    }

    @Test
    fun whatTheLayoutDrawsInTheMarginsIsNoPartOfATable() {
        // Tabs down the edge of every page, the table of one page set right against them.
        val edge = listOf(36f, 156f, 276f, 396f)
        val pages =
            (1..5).map { number ->
                val lines = ArrayList(paragraphLines(before, x0, 100f))
                val drawn = Drawn()
                for (k in 0 until 9) drawn.shape(0f, 60f + k * 38f, 36f, 36f, 70)
                if (number == 3) {
                    drawn.grid(edge, 200f, 4)
                    lines.rows(harvest, 200f, at = edge.dropLast(1).map { it + 8f })
                }
                lines.addAll(paragraphLines(after, x0, 520f))
                page(number, lines, drawn)
            }
        val doc = structure(*pages.toTypedArray())
        val table = doc.tables().single()
        assertEquals(harvestText, table.text)
        assertTrue(table.clip!!.x > 30f)
    }
}
