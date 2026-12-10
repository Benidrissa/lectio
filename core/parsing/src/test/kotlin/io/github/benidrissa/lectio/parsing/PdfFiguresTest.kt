package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.ParsedDocument
import io.github.benidrissa.lectio.model.PdfGap
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfShapes
import io.github.benidrissa.lectio.model.PdfTextLine
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.SpanKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Figures of a PDF: found from what the page draws (pictures, strokes), shown as the piece of the page they are, with the labels
 * printed in them taken out of the text and their caption kept beside them.
 */
class PdfFiguresTest {
    private val parsers = LectioParsers()
    private val x0 = 60f

    /** What a synthetic page draws. */
    private class Drawn {
        private val boxes = ArrayList<Float>()
        private val tones = ArrayList<Byte>()
        private val kinds = ArrayList<Byte>()
        private val numbers = ArrayList<Int>()

        fun shape(x: Float, y: Float, width: Float, height: Float, tone: Int = 0, kind: Byte = PdfShapes.PATH): Drawn {
            boxes.addAll(listOf(x, y, width, height))
            tones.add(tone.toByte())
            kinds.add(kind)
            return this
        }

        /** A picture; [number] names it inside the file (the same on every page that draws it), 0 when the file does not say. */
        fun picture(x: Float, y: Float, width: Float, height: Float, number: Int = 0): Drawn {
            shape(x, y, width, height, 100, PdfShapes.PICTURE)
            numbers.add(number)
            return this
        }

        /** A stroke without thickness, level or upright. */
        fun rule(x: Float, y: Float, width: Float, height: Float): Drawn = shape(x, y, width, height, 0, PdfShapes.BOX)

        fun build(): PdfShapes = PdfShapes(boxes.toFloatArray(), tones.toByteArray(), kinds.toByteArray(), pictures = numbers.toIntArray())
    }

    private fun page(number: Int, lines: List<PdfTextLine>, drawn: Drawn = Drawn()): PdfPage = PdfPage(number, 595f, 842f, lines, drawn.build())

    private fun structure(vararg pages: PdfPage): ParsedDocument = parsers.structurePdf(pages.toList(), null, null)

    private fun kinds(doc: ParsedDocument): List<BlockKind> = doc.blocks.map { it.kind }

    private fun ParsedDocument.figures(): List<RawBlock> = blocks.filter { it.kind == BlockKind.IMAGE }

    private val para1 = LOREM_FR
    private val para2 =
        "La mémoire de travail garde quelques éléments à la fois pendant que le lecteur avance dans la phrase, et ce qui en sort doit " +
            "être repris plus tard pour ne pas être perdu avant la fin du chapitre que l'on est en train de lire avec attention."
    private val para3 =
        "Un lecteur entraîné ne lit pas chaque mot avec le même soin : il s'attarde sur ce qui porte le sens et passe plus vite sur le reste, " +
            "ce qui lui laisse du temps pour revenir sur les passages difficiles quand le texte le demande vraiment."

    /** A page of two paragraphs with a picture and its label between them, as a textbook prints its figures. */
    private fun figurePage(number: Int, caption: PdfTextLine?, picture: Drawn = Drawn().picture(150f, 190f, 260f, 150f, 100 + number)): PdfPage {
        val lines = ArrayList(paragraphLines(para1, x0, 100f))
        if (caption != null) lines.add(caption)
        lines.addAll(paragraphLines(para2, x0, 390f))
        return page(number, lines, picture)
    }

    @Test
    fun aPictureBecomesAFigureAtItsPlaceWithItsLabelAsACaption() {
        // "Figure 2.2" alone on its line, in bold, centred under the picture: the label of the figure, not the title of a section.
        val doc = structure(figurePage(1, pl("Figure 2.2", 255f, 348f, bold = true)))
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.CAPTION, BlockKind.PARAGRAPH), kinds(doc))
        assertEquals("Figure 2.2", doc.blocks[2].text)
        val figure = doc.blocks[1]
        assertEquals("", figure.text)
        assertNull(figure.image)
        assertEquals(1, figure.page)
        val clip = checkNotNull(figure.clip)
        assertEquals(1, clip.page)
        // The piece of the page is the picture, with a little air around it and nothing of the text.
        assertTrue(clip.x <= 150f && clip.x >= 144f)
        assertTrue(clip.y <= 190f && clip.y >= 184f)
        assertTrue(clip.x + clip.width >= 410f && clip.x + clip.width <= 416f)
        assertTrue(clip.y + clip.height >= 340f && clip.y + clip.height <= 346f)
        // The size of the text of the page goes with it: the reader shows the figure at the scale of its own text.
        assertEquals(11f, clip.textSize, 0.01f)
        assertTrue(doc.blocks.none { it.kind == BlockKind.HEADING })
    }

    @Test
    fun aPictureWithoutCaptionIsStillAFigure() {
        val doc = structure(figurePage(1, null))
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.PARAGRAPH), kinds(doc))
    }

    @Test
    fun aCaptionOfSeveralLinesInSmallTypeIsOneCaption() {
        // Small type set with wide leading: three lines fourteen points apart in a type of seven.
        val lines = ArrayList(paragraphLines(para1, x0, 100f))
        lines.add(pl("Figure 3.5 Le train ralentit avant la gare : sa vitesse diminue", x0, 348f, size = 7f))
        lines.add(pl("pendant que son accélération pointe vers l'arrière. (a) Départ.", x0, 362f, size = 7f))
        lines.add(pl("(b) Arrivée en gare.", x0, 376f, size = 7f))
        lines.addAll(paragraphLines(para2, x0, 404f))
        val doc = structure(page(1, lines, Drawn().picture(150f, 190f, 260f, 150f, 7)))
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.CAPTION, BlockKind.PARAGRAPH), kinds(doc))
        val caption = doc.blocks[2].text
        assertTrue(caption, caption.startsWith("Figure 3.5 Le train ralentit"))
        assertTrue(caption, caption.endsWith("(b) Arrivée en gare."))
        assertTrue(doc.blocks[3].text.startsWith("La mémoire de travail"))
    }

    @Test
    fun theLabelsOfADrawingAreInTheFigureAndNoLongerInTheText() {
        val lines = ArrayList(paragraphLines(para1, x0, 100f))
        // A plot: the numbers along its axes, the name of an axis, and its caption.
        for ((k, label) in listOf("30", "20", "10", "0").withIndex()) lines.add(pl(label, 100f, 205f + k * 48f, size = 8f))
        for ((k, label) in listOf("2001", "2002", "2003").withIndex()) lines.add(pl(label, 150f + k * 90f, 366f, size = 8f))
        lines.add(pl("Années", 235f, 380f, size = 8f))
        lines.add(pl("Figure 1.4 Évolution du nombre de lecteurs réguliers.", x0, 404f, size = 9f, italic = true))
        lines.addAll(paragraphLines(para2, x0, 440f))
        val drawn =
            Drawn()
                // Two axes that meet, and a curve that touches both.
                .rule(120f, 200f, 0f, 160f)
                .rule(120f, 360f, 260f, 0f)
                .shape(120.5f, 220f, 250f, 139.5f)
        // The ticks of the axis: small ink that a formula could be made of, were it not part of the drawing.
        for (k in 0 until 6) drawn.shape(117f, 210f + k * 28f, 3f, 1f)
        val doc = structure(page(1, lines, drawn))
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.CAPTION, BlockKind.PARAGRAPH), kinds(doc))
        assertEquals("Figure 1.4 Évolution du nombre de lecteurs réguliers.", doc.blocks[2].text)
        val all = doc.blocks.joinToString(" ") { it.text }
        for (label in listOf("2001", "2003", "Années", "30")) assertFalse(label, all.contains(label))
        assertTrue(doc.blocks.none { b -> b.spans.any { it.kind == SpanKind.CLIP } })
        // The piece of the page holds the labels to the left and under the axes.
        val clip = checkNotNull(doc.blocks[1].clip)
        assertTrue(clip.x <= 100f)
        assertTrue(clip.y + clip.height >= 388f && clip.y + clip.height < 402f)
    }

    @Test
    fun aRuledTableStaysTextUnlessItsCaptionCallsItAFigure() {
        fun grid(label: String): PdfPage {
            val lines = ArrayList(paragraphLines(para1, x0, 100f))
            val drawn = Drawn()
            for (row in 0 until 4) {
                for (column in 0 until 2) {
                    drawn.shape(150f + column * 120f, 190f + row * 24f, 120f, 24f, 46, PdfShapes.BOX)
                    lines.add(pl(if (row == 0) listOf("Rappels", "Fréquence")[column] else "${row * (column + 3)}", 160f + column * 120f, 196f + row * 24f, size = 9f))
                }
            }
            lines.add(pl(label, 150f, 294f, bold = true))
            lines.addAll(paragraphLines(para2, x0, 330f))
            return page(1, lines, drawn)
        }
        val table = structure(grid("Table 2.7"))
        assertTrue(table.figures().isEmpty())
        // Its label is the label of a table: a caption, never the title of a section.
        assertEquals(listOf("Table 2.7"), table.of(BlockKind.CAPTION).map { it.text })
        assertTrue(table.blocks.none { it.kind == BlockKind.HEADING && it.text.startsWith("Table") })
        assertTrue(table.blocks.joinToString(" ") { it.text }.contains("Fréquence"))

        val figure = structure(grid("Figure 2.7"))
        assertEquals(1, figure.figures().size)
        assertEquals(listOf("Figure 2.7"), figure.of(BlockKind.CAPTION).map { it.text })
        assertFalse(figure.blocks.joinToString(" ") { it.text }.contains("Fréquence"))
    }

    @Test
    fun pictogramsAndWhatComesBackOnEveryPageAreNotFigures() {
        val pages =
            (1..4).map { number ->
                val drawn =
                    Drawn()
                        // The mark of the publisher at the top of every page: the same picture, four times.
                        .picture(470f, 40f, 60f, 60f, 77)
                        // A pictogram beside the text: too small to be a figure.
                        .picture(30f, 104f, 20f, 20f, 200 + number)
                if (number == 2) drawn.picture(150f, 190f, 260f, 150f, 9)
                val lines = ArrayList(paragraphLines(para1, x0, 100f))
                lines.addAll(paragraphLines(para2, x0, 390f))
                page(number, lines, drawn)
            }
        val doc = structure(*pages.toTypedArray())
        val figures = doc.figures()
        assertEquals(1, figures.size)
        assertEquals(2, figures[0].page)
        assertEquals(150f, checkNotNull(figures[0].clip).x, 6f)
    }

    @Test
    fun whatACaptionNamesIsAFigureHoweverSmallOrOftenPrinted() {
        val pages =
            (1..3).map { number ->
                val lines = ArrayList(paragraphLines(para1, x0, 100f))
                lines.add(pl("Figure $number Le symbole utilisé dans ce chapitre.", x0, 232f, size = 9f))
                lines.addAll(paragraphLines(para2, x0, 270f))
                page(number, lines, Drawn().picture(x0, 196f, 28f, 28f, 5))
            }
        val doc = structure(*pages.toTypedArray())
        assertEquals(3, doc.figures().size)
        assertEquals(3, doc.of(BlockKind.CAPTION).size)
    }

    @Test
    fun aBookThatPrintsItsCaptionsAboveHasThemReadBeforeTheFigure() {
        val pages =
            (1..3).map { number ->
                val lines = ArrayList(paragraphLines(listOf(para1, para2, para3)[number - 1], x0, 140f))
                // The blank after "Schéma" is one that does not break, as such labels are often set.
                lines.add(pl("Schéma\u00A0$number.1 Les étapes de la lecture d'un chapitre", x0, 226f, size = 13f, bold = true))
                lines.addAll(paragraphLines(listOf(para2, para3, para1)[number - 1], x0, 450f))
                page(number, lines, Drawn().picture(100f, 262f, 300f, 160f, 300 + number))
            }
        val doc = structure(*pages.toTypedArray())
        assertEquals(3, doc.figures().size)
        for (number in 1..3) {
            val here = doc.blocks.filter { it.page == number }
            assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.CAPTION, BlockKind.IMAGE, BlockKind.PARAGRAPH), here.map { it.kind })
            assertTrue(here[1].text.contains("$number.1 Les étapes"))
        }
    }

    @Test
    fun aCaptionBetweenTwoFiguresGoesWhereTheBookPutsItsCaptions() {
        // Two pages leave no doubt: the caption is under its figure.
        val plain = (1..2).map { figurePage(it, pl("Figure $it Une figure et sa légende.", x0, 348f, size = 9f)) }
        // On the third, the first caption stands nearer the second picture than its own.
        val lines = ArrayList<PdfTextLine>()
        lines.add(pl("Figure 3 La première figure de la page.", x0, 262f, size = 9f))
        lines.add(pl("Figure 4 La seconde figure de la page.", x0, 432f, size = 9f))
        lines.addAll(paragraphLines(para2, x0, 470f))
        val drawn = Drawn().picture(150f, 100f, 260f, 150f, 21).picture(150f, 280f, 260f, 140f, 22)
        val doc = structure(plain[0], plain[1], page(3, lines, drawn))
        val here = doc.blocks.filter { it.page == 3 }
        assertEquals(listOf(BlockKind.IMAGE, BlockKind.CAPTION, BlockKind.IMAGE, BlockKind.CAPTION, BlockKind.PARAGRAPH), here.map { it.kind })
        assertEquals(100f, checkNotNull(here[0].clip).y, 6f)
        assertTrue(here[1].text.startsWith("Figure 3"))
        assertEquals(280f, checkNotNull(here[2].clip).y, 6f)
        assertTrue(here[3].text.startsWith("Figure 4"))
    }

    @Test
    fun aPageThatIsOnlyAPictureIsNotLost() {
        val first = page(1, paragraphLines(para1, x0, 100f) + paragraphLines(para2, x0, 200f))
        val plate = page(2, emptyList(), Drawn().picture(80f, 120f, 430f, 560f, 31))
        val last = page(3, paragraphLines(para3, x0, 100f))
        val doc = structure(first, plate, last)
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.PARAGRAPH), kinds(doc))
        assertEquals(2, doc.blocks[2].page)
        assertEquals(560f, checkNotNull(doc.blocks[2].clip).height, 10f)
    }

    @Test
    fun aSentenceIsReadToItsEndBeforeTheFigureThatInterruptsIt() {
        // The page had no better place for the figure than the middle of a sentence.
        val lines = ArrayList<PdfTextLine>()
        lines.add(pl("Le lecteur avance dans le texte ligne après ligne, et quand il rencontre une figure", x0, 100f, width = 470f))
        lines.add(pl("placée au milieu d'une phrase, il termine d'abord la phrase qu'il avait commencée, puis", x0, 114f, width = 470f))
        lines.add(pl("Figure 5 Une figure au milieu d'une phrase.", x0, 290f, size = 9f))
        lines.add(pl("seulement il regarde la figure, comme le ferait toute personne attentive à ce qu'elle lit", x0, 320f, width = 470f))
        lines.add(pl("et soucieuse de ne pas perdre le fil.", x0, 334f))
        val doc = structure(page(1, lines, Drawn().picture(150f, 136f, 260f, 146f, 3)))
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.CAPTION), kinds(doc))
        assertTrue(doc.blocks[0].text.contains("puis seulement il regarde la figure"))
        assertTrue(doc.blocks[0].text.endsWith("le fil."))
    }

    @Test
    fun aSentenceThatOnlyCitesAFigureIsNotItsCaption() {
        val lines = ArrayList(paragraphLines(para1, x0, 100f))
        lines.addAll(paragraphLines("Figure 3 montre comment la vitesse de lecture change avec la difficulté du texte, et pourquoi il ne sert à rien de vouloir tout lire au même rythme du début à la fin.", x0, 352f))
        val doc = structure(page(1, lines, Drawn().picture(150f, 190f, 260f, 150f, 3)))
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.PARAGRAPH), kinds(doc))
    }

    @Test
    fun labelsOfAnAppendixAndLabelsMisreadFromAScanAreStillLabels() {
        val appendix = structure(figurePage(1, pl("Figure A1 Le tableau périodique des éléments.", x0, 348f, size = 9f)))
        assertEquals(listOf("Figure A1 Le tableau périodique des éléments."), appendix.of(BlockKind.CAPTION).map { it.text })
        // "FIGURE" as a machine read it from a scan: a letter lost, the hyphen of the number gone.
        val misread = structure(figurePage(1, pl("FIG RE 1 2 Carte de la région étudiée.", x0, 348f, size = 9f)))
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.CAPTION, BlockKind.PARAGRAPH), kinds(misread))
    }

    @Test
    fun theLabelOfAFigurePrintedAtTheTopOfEveryPageIsNotARunningHead() {
        val pages =
            (1..5).map { number ->
                val lines = ArrayList<PdfTextLine>()
                lines.add(pl("FIGURE 6.$number", x0, 60f, size = 12f, bold = true))
                lines.addAll(paragraphLines(para2, x0, 300f))
                lines.addAll(paragraphLines(para3, x0, 420f))
                page(number, lines, Drawn().picture(100f, 84f, 300f, 180f, 60 + number))
            }
        val doc = structure(*pages.toTypedArray())
        assertEquals((1..5).map { "FIGURE 6.$it" }, doc.of(BlockKind.CAPTION).map { it.text })
        assertEquals(5, doc.figures().size)
    }

    @Test
    fun thePiecesOfOneFigureAreOneFigureAndTwoCaptionedFiguresAreTwo() {
        // A figure cut in four strips of the same width, each with its label to the left, under one caption.
        val lines = ArrayList(paragraphLines(para1, x0, 100f))
        val drawn = Drawn()
        for (k in 0 until 4) {
            drawn.picture(160f, 190f + k * 58f, 340f, 40f, 40 + k)
            lines.add(pl("${2001 + k}", 125f, 200f + k * 58f, size = 9f, bold = true))
        }
        lines.add(pl("Figure 1.9 Les pluies de chaque année.", 110f, 418f, size = 9f, italic = true))
        lines.addAll(paragraphLines(para2, x0, 450f))
        val one = structure(page(1, lines, drawn))
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.CAPTION, BlockKind.PARAGRAPH), kinds(one))
        val clip = checkNotNull(one.blocks[1].clip)
        assertTrue(clip.x <= 125f && clip.y <= 190f && clip.y + clip.height >= 404f)
        assertFalse(one.blocks.joinToString(" ") { it.text }.contains("2003"))

        val two = structure(figurePage(1, pl("Figure 1 La première.", x0, 348f, size = 9f)).let { first ->
            val more = ArrayList(first.lines)
            more.add(pl("Figure 2 La seconde.", x0, 668f, size = 9f))
            page(1, more, Drawn().picture(150f, 190f, 260f, 150f, 1).picture(150f, 510f, 260f, 150f, 2))
        })
        assertEquals(2, two.figures().size)
        assertEquals(2, two.of(BlockKind.CAPTION).size)
    }

    // --- pages that are pictures of themselves ---

    /** A scanned page that came with its text: one picture covers it, and its figure is partly a picture of its own. */
    private fun scannedPage(number: Int, title: PdfTextLine?, withText: Boolean = true): PdfPage {
        val lines = ArrayList<PdfTextLine>()
        if (withText) lines.addAll(paragraphLines(para1, x0, 100f))
        if (title != null) lines.add(title)
        // The numbers of an axis: the highest one stands above the picture that was cut out of the page.
        for ((k, label) in listOf("4 000", "3 000", "2 000", "1 000").withIndex()) lines.add(pl(label, x0, 232f + k * 50f, size = 9f))
        lines.add(pl("2001 2002 2003 2004", 100f, 432f, size = 9f).let { it.copy(gaps = listOf(PdfGap(5, 124f, 190f), PdfGap(10, 214f, 280f), PdfGap(15, 304f, 370f)), width = 360f) })
        lines.add(pl("FIGURE 1-$number Les pluies de chaque mois de l'année", x0, 452f, size = 8f, italic = true))
        if (withText) lines.addAll(paragraphLines(para2, x0, 490f))
        val drawn = Drawn().picture(0f, 0f, 595f, 842f, 500 + number).picture(90f, 270f, 420f, 155f, 600 + number)
        return page(number, lines, drawn)
    }

    @Test
    fun onAScannedPageTheFigureFillsTheBlankBetweenTheTextAndItsCaption() {
        val doc = structure(scannedPage(1, null))
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.CAPTION, BlockKind.PARAGRAPH), kinds(doc))
        val clip = checkNotNull(doc.blocks[1].clip)
        // The number that stands above the picture is part of the figure: the top of the plot is in the picture of the page.
        assertTrue("top ${clip.y}", clip.y <= 232f)
        assertTrue(clip.y > 150f)
        assertTrue(clip.x <= x0)
        assertTrue(clip.y + clip.height >= 440f && clip.y + clip.height < 452f)
        val all = doc.blocks.joinToString(" ") { it.text }
        assertFalse(all.contains("4 000"))
        assertFalse(all.contains("2003"))
        assertTrue(doc.blocks[2].text.startsWith("FIGURE 1-1"))
    }

    @Test
    fun aTitleSetRightOverAChartIsTheTitleOfTheChart() {
        // Between the running text and the caption, what the page prints is the figure: a title set right over the plot, with
        // no text of its own under it, is the title of the chart, however large it is printed. It is shown with the chart, and
        // it is not a section of the book.
        val titled =
            (1..3).map { number ->
                val lines = ArrayList<PdfTextLine>()
                lines.add(pl("Partie $number du chapitre", x0, 100f, size = 16f, bold = true))
                lines.addAll(paragraphLines(para1, x0, 130f))
                lines.addAll(paragraphLines(para2, x0, 230f))
                page(number, lines)
            }
        val doc = structure(titled[0], titled[1], titled[2], scannedPage(4, pl("Les pluies de l'année", x0, 200f, size = 16f, bold = true)))
        val here = doc.blocks.filter { it.page == 4 }
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.CAPTION, BlockKind.PARAGRAPH), here.map { it.kind })
        assertTrue(checkNotNull(here[1].clip).y <= 200f)
    }

    @Test
    fun aTitleThatTheTextFollowsStaysATitleUnderAFigure() {
        // The caption stands over its figure here, and the figure ends where the next section starts: its title is set in bold
        // right under the plot, and the text follows it.
        val lines = ArrayList(paragraphLines(para1, x0, 100f))
        lines.add(pl("FIGURE 2-1 Les pluies de chaque mois de l'année", x0, 196f, size = 8f, italic = true))
        for ((k, label) in listOf("4 000", "3 000", "2 000", "1 000").withIndex()) lines.add(pl(label, x0, 232f + k * 50f, size = 9f))
        lines.add(pl("Ce que disent les chiffres", x0, 446f, size = 12f, bold = true))
        lines.addAll(paragraphLines(para2, x0, 470f))
        val drawn = Drawn().picture(0f, 0f, 595f, 842f, 510).picture(90f, 214f, 420f, 211f, 610)
        val doc = structure(page(1, lines, drawn))
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.CAPTION, BlockKind.IMAGE, BlockKind.HEADING, BlockKind.PARAGRAPH), kinds(doc))
        assertEquals("Ce que disent les chiffres", doc.blocks[3].text)
        val clip = checkNotNull(doc.blocks[2].clip)
        assertTrue("bottom ${clip.y + clip.height}", clip.y + clip.height < 446f)
        assertFalse(doc.blocks.joinToString(" ") { it.text }.contains("3 000"))
    }

    @Test
    fun aTitlePageWithASmallOrnamentIsNotAFigure() {
        // The page that opens a part of a scanned book: its title, large, and a small ornament. The title is read as a title.
        val text = page(1, paragraphLines(para1, x0, 100f) + paragraphLines(para2, x0, 200f) + paragraphLines(para3, x0, 300f))
        val lines = listOf(pl("Deuxième partie", 180f, 300f, size = 24f, bold = true), pl("Lire avec méthode", 200f, 340f, size = 14f))
        val drawn = Drawn().picture(0f, 0f, 595f, 842f, 520).picture(270f, 400f, 60f, 40f, 620)
        val doc = structure(text, page(2, lines, drawn))
        val here = doc.blocks.filter { it.page == 2 }
        assertTrue(here.any { it.kind == BlockKind.HEADING && it.text == "Deuxième partie" })
        assertTrue(here.none { it.kind == BlockKind.IMAGE && checkNotNull(it.clip).height > 200f })
    }

    @Test
    fun aScannedPageWithoutRunningTextIsOneFigure() {
        // The second page of a figure that fills two: pictures, labels, no sentence and no caption.
        val lines = ArrayList<PdfTextLine>()
        lines.add(pl("36 | Chapitre 1", x0, 30f, size = 8f))
        val drawn = Drawn().picture(0f, 0f, 595f, 842f, 700)
        for (row in 0 until 5) {
            lines.add(pl("${2006 + row}", x0, 130f + row * 120f, size = 14f, bold = true))
            for (column in 0 until 3) drawn.picture(140f + column * 140f, 110f + row * 120f, 110f, 70f, 701 + row * 3 + column)
        }
        lines.add(pl("Juillet Août Septembre", 150f, 90f, size = 9f).let { it.copy(width = 360f, gaps = listOf(PdfGap(8, 190f, 290f), PdfGap(13, 320f, 430f))) })
        val text = page(1, paragraphLines(para1, x0, 100f) + paragraphLines(para2, x0, 200f) + paragraphLines(para3, x0, 300f))
        val doc = structure(text, page(2, lines, drawn))
        val here = doc.blocks.filter { it.page == 2 }
        assertEquals(1, here.count { it.kind == BlockKind.IMAGE })
        val clip = checkNotNull(here.first { it.kind == BlockKind.IMAGE }.clip)
        assertTrue(clip.y <= 92f && clip.y + clip.height >= 660f)
        assertTrue(here.none { it.text.contains("2008") || it.text.contains("Août") })
    }

    @Test
    fun scannedPagesWithoutAnyTextAreShownEachAsThePictureItIs() {
        // Pages bound into a book of text that are only pictures of themselves: none is "the same thing at the same place".
        val text = page(1, paragraphLines(para1, x0, 100f) + paragraphLines(para2, x0, 200f))
        val plates = (2..6).map { page(it, emptyList(), Drawn().picture(0f, 0f, 595f, 842f, 900 + it)) }
        val doc = structure(text, *plates.toTypedArray())
        val figures = doc.figures()
        assertEquals(listOf(2, 3, 4, 5, 6), figures.map { it.page })
        for (figure in figures) {
            val clip = checkNotNull(figure.clip)
            assertEquals(595f, clip.width, 1f)
            assertEquals(842f, clip.height, 1f)
        }
    }

    // --- a scanned book that came with its text: what a machine read, and how the book is laid out ---

    private val para4 =
        "Relire un passage après un jour ou deux fixe mieux ce qu'il dit que le relire trois fois de suite, parce que l'effort de " +
            "retrouver ce que l'on a oublié est ce qui l'inscrit pour longtemps dans la mémoire de celui qui lit."
    private val texts by lazy { listOf(para1, para2, para3, para4) }

    /** The picture of the page itself, which a scanned page always draws. */
    private fun scanned(number: Int): Drawn = Drawn().picture(0f, 0f, 595f, 842f, 3000 + number)

    /** A scanned page: text, a photograph cut out of the page, a line under it, text again. The text differs from page to page. */
    private fun scanWithFigure(number: Int, under: PdfTextLine?): PdfPage {
        val lines = ArrayList(paragraphLines(texts[number % 4], x0, 130f))
        if (under != null) lines.add(under)
        lines.addAll(paragraphLines(texts[(number + 1) % 4], x0, 480f))
        return page(number, lines, scanned(number).picture(90f, 250f, 420f, 170f, 3500 + number))
    }

    @Test
    fun aCaptionSetInTheMarginGathersWhatIsDrawnBesideIt() {
        // The book sets its captions in the left margin, at the foot of the figure. Here the figure is two charts side by side
        // under a title of their own: one figure, title and names included, and nothing of the margin in it.
        val column = 170f
        val lines = ArrayList(paragraphLines(para1, column, 130f, fullWidth = 380f))
        lines.add(pl("Trois mesures d'un pays", column, 262f, size = 15f, bold = true))
        lines.add(pl("Population", column, 292f, size = 9f, bold = true))
        lines.add(pl("Superficie", 330f, 292f, size = 9f, bold = true))
        lines.add(pl("Figure 6-6 Trois mesures côte à côte", 30f, 402f, size = 8f, italic = true, width = 120f))
        lines.addAll(paragraphLines(para2, column, 450f, fullWidth = 380f))
        val drawn = scanned(1).picture(column, 310f, 110f, 80f, 801).picture(330f, 310f, 110f, 80f, 802)
        val doc = structure(page(1, lines, drawn))
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.CAPTION, BlockKind.PARAGRAPH), kinds(doc))
        val clip = checkNotNull(doc.blocks[1].clip)
        assertTrue("top ${clip.y}", clip.y <= 264f && clip.y > 200f)
        assertTrue("left ${clip.x}", clip.x >= 155f)
        assertTrue(clip.x + clip.width >= 440f)
        val all = doc.blocks.joinToString(" ") { it.text }
        assertFalse(all.contains("Population"))
        assertFalse(all.contains("Trois mesures d'un pays"))
        assertTrue(doc.blocks[2].text.startsWith("Figure 6-6"))
    }

    @Test
    fun onAScannedPageTheWordFigureMisreadIsStillTheLabelOfACaption() {
        // What a machine makes of "FIGURE 3-13" printed small in a pale colour: a letter for a digit, a comma for a number, a
        // blank in the word. Each is the caption of the figure it stands under.
        val misread = listOf("FIGURE l 13 Les repères du plan", "flGURE 2 22 Les étapes de la récolte", "FIGURE 2 , Les outils du jardin", "FIG u RE Les signes de la carte", "FIGURE6 14 Une courbe vue de près")
        for ((k, text) in misread.withIndex()) {
            val doc = structure(scanWithFigure(k + 1, pl(text, x0, 430f, size = 8f, italic = true)))
            assertEquals(text, listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.CAPTION, BlockKind.PARAGRAPH), kinds(doc))
            assertEquals(text, doc.blocks[2].text)
        }
        // A sentence that cites a figure is a sentence, on a scanned page as on any other.
        val cited = structure(scanWithFigure(9, pl("Figure 2, que l'on a vue plus haut, montre la même chose autrement.", x0, 430f)))
        assertTrue(cited.of(BlockKind.CAPTION).isEmpty())
    }

    @Test
    fun onAScannedBookACaptionThatLostItsWordIsKnownByItsType() {
        // Five figures with their captions in small italics: that is how this book sets its captions. On the sixth page the
        // machine lost "FIGURE 1-6": the line in small italics under the figure is its caption all the same.
        val pages = (1..5).map { scanWithFigure(it, pl("FIGURE 1-$it Les pluies de chaque mois", x0, 430f, size = 8f, italic = true)) }
        val sixth = scanWithFigure(6, pl("( . Les pluies de chaque année", x0, 430f, size = 8f, italic = true))
        val doc = structure(*pages.toTypedArray(), sixth)
        val here = doc.blocks.filter { it.page == 6 }
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.CAPTION, BlockKind.PARAGRAPH), here.map { it.kind })
        assertEquals("( . Les pluies de chaque année", here[2].text)
        // In a book that does not set its captions apart, such a line is a line of the text.
        val plain = structure(scanWithFigure(6, pl("( . Les pluies de chaque année", x0, 430f, size = 8f, italic = true)))
        assertTrue(plain.of(BlockKind.CAPTION).isEmpty())
    }

    @Test
    fun aCaptionThatPointsToTheNextPageMakesThatPageItsFigure() {
        // "FIGURE 2-3 (page suivante)": the figure fills the next page, which holds no running text: names, a few pictures.
        val first = ArrayList(paragraphLines(para1, x0, 130f))
        first.add(pl("FIGURE 2-3 (page suivante) Les marées d'une année entière", x0, 300f, size = 8f, italic = true))
        first.addAll(paragraphLines(para2, x0, 340f))
        val second = ArrayList<PdfTextLine>()
        for ((k, name) in listOf("Lundi", "Mardi", "Mercredi", "Jeudi", "Vendredi", "Samedi").withIndex()) second.add(pl(name, 80f + (k % 3) * 150f, 130f + (k / 3) * 480f, size = 10f, bold = true))
        val drawn = scanned(2).picture(80f, 200f, 120f, 70f, 811).picture(260f, 200f, 120f, 70f, 812)
        val doc = structure(page(1, first, scanned(1)), page(2, second, drawn))
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.CAPTION, BlockKind.PARAGRAPH), doc.blocks.filter { it.page == 1 }.map { it.kind })
        assertTrue(doc.of(BlockKind.CAPTION).single().text.startsWith("FIGURE 2-3"))
        val there = doc.blocks.filter { it.page == 2 }
        assertEquals(listOf(BlockKind.IMAGE), there.map { it.kind })
        val clip = checkNotNull(there[0].clip)
        assertTrue(clip.y <= 132f && clip.y + clip.height >= 620f)
        // Without that caption the page is read as it stands: its two pictures, and its words.
        val alone = structure(page(1, paragraphLines(para1, x0, 130f) + paragraphLines(para2, x0, 340f), scanned(1)), page(2, second, drawn))
        assertTrue(alone.blocks.any { it.page == 2 && it.text.contains("Samedi") })
    }

    @Test
    fun aPageShownWholeKeepsTheTitleOfItsChapter() {
        // The page that opens a chapter, printed white on black: shown as the picture it is. The pages that follow print the
        // name of the chapter in their running head: that line of the plate is the title of the chapter, and is read.
        val opener = page(1, listOf(pl("Ch. 2", 250f, 250f, size = 30f), pl("Lire les cartes", 120f, 330f, size = 36f, bold = true)), scanned(1).picture(0f, 0f, 595f, 842f, 0))
        val pages =
            (2..4).map { number ->
                val lines = arrayListOf(pl("${10 + number} | CHAPITRE 2 : Lire les cartes", x0, 30f, size = 8f))
                lines.addAll(paragraphLines(texts[number % 4], x0, 130f))
                lines.addAll(paragraphLines(texts[(number + 1) % 4], x0, 260f))
                page(number, lines, scanned(number))
            }
        val doc = structure(opener, *pages.toTypedArray())
        val first = doc.blocks.filter { it.page == 1 }
        assertEquals(1, first.count { it.kind == BlockKind.IMAGE })
        assertTrue(first.joinToString { "${it.kind}: ${it.text}" }, first.any { it.kind != BlockKind.IMAGE && it.text == "Lire les cartes" })
        assertTrue(first.none { it.text.contains("Ch. 2") })
        assertEquals(842f, checkNotNull(first.first { it.kind == BlockKind.IMAGE }.clip).height, 1f)
    }

    @Test
    fun aFaintFigureOfAScannedPageIsKnownByItsWords() {
        // Nothing of the plot was dark enough to be seen: only the numbers of its axes and the names of its points were read.
        // Between the text and the caption that names a figure, those words are the figure.
        val lines = ArrayList(paragraphLines(para1, x0, 130f))
        for ((k, label) in listOf("30", "20", "10", "0").withIndex()) lines.add(pl(label, 100f, 250f + k * 40f, size = 8f))
        for ((k, label) in listOf("Lyon", "Lille", "Nantes").withIndex()) lines.add(pl(label, 200f + k * 90f, 270f + k * 30f, size = 8f))
        lines.add(pl("FIGURE 4-7 Les villes de la tournée", x0, 430f, size = 8f, italic = true))
        lines.addAll(paragraphLines(para2, x0, 480f))
        val doc = structure(page(1, lines, scanned(1)))
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.CAPTION, BlockKind.PARAGRAPH), kinds(doc))
        val clip = checkNotNull(doc.blocks[1].clip)
        assertTrue(clip.y <= 250f && clip.y + clip.height >= 378f && clip.x <= 100f && clip.x + clip.width >= 400f)
        assertFalse(doc.blocks.joinToString(" ") { it.text }.contains("Nantes"))
    }

    @Test
    fun aTablePrintedInAFigureOfAScannedPageIsPartOfTheFigure() {
        // A page of a report shown as a picture: it has a title of its own ("Tableau 12."), rules, rows of numbers. The caption
        // of the book calls it a figure: it is shown whole, and its numbers are not read out as text.
        val lines = arrayListOf(pl("Tableau 12. Production de blé par région de 2010 à 2020", x0, 130f, size = 10f, bold = true))
        for (row in 0 until 8) lines.add(pl("Région ${row + 1}   ${70 + row},4   ${18 + row},2   ${6 + row},1", x0, 200f + row * 16f, size = 8f))
        lines.add(pl("FIGURE 3-26 Un tableau de chiffres montré comme une image", x0, 350f, size = 8f, italic = true))
        lines.addAll(paragraphLines(para1, x0, 400f))
        val drawn = scanned(1).rule(x0, 150f, 400f, 0.5f).rule(x0, 190f, 400f, 0.5f).rule(x0, 150f, 0.5f, 40f).rule(x0 + 400f, 150f, 0.5f, 40f)
        val doc = structure(page(1, lines, drawn))
        val figure = doc.figures().single()
        val clip = checkNotNull(figure.clip)
        assertTrue("clip ${clip.y}..${clip.y + clip.height}", clip.y <= 152f && clip.y + clip.height >= 320f)
        assertTrue(doc.of(BlockKind.CAPTION).any { it.text.startsWith("FIGURE 3-26") })
        assertFalse(doc.blocks.joinToString(" ") { it.text }.contains("Région 5"))
    }

    @Test
    fun onAScannedBookTheRunningTextIsKnownByTheDistanceBetweenItsLines() {
        // The words of a chart set in two lines read like a paragraph, in the size a machine gave them. The running text of the
        // book keeps one distance from line to line, and they do not: they are the chart's.
        val pages =
            (1..4).map { number ->
                page(number, paragraphLines(texts[number % 4], x0, 130f) + paragraphLines(texts[(number + 1) % 4], x0, 260f) + paragraphLines(texts[(number + 2) % 4], x0, 390f), scanned(number))
            }
        val lines = ArrayList(paragraphLines(para1, x0, 130f))
        lines.add(pl("Ce que l'on voit quand on regarde de près les chiffres", 90f, 226f))
        lines.add(pl("de chaque mois de l'année passée", 90f, 237f))
        lines.add(pl("FIGURE 5-1 Les pluies de chaque mois", x0, 430f, size = 8f, italic = true))
        lines.addAll(paragraphLines(para2, x0, 480f))
        val fifth = page(5, lines, scanned(5).picture(90f, 250f, 420f, 170f, 3505))
        val doc = structure(*pages.toTypedArray(), fifth)
        val here = doc.blocks.filter { it.page == 5 }
        assertEquals(here.joinToString { "${it.kind}: ${it.text.take(20)}" }, listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.CAPTION, BlockKind.PARAGRAPH), here.map { it.kind })
        assertTrue(checkNotNull(here[1].clip).y <= 228f)
        assertFalse(here.joinToString(" ") { it.text }.contains("regarde de près"))
    }

    @Test
    fun theSmallWordsUnderTheRowsOfOneFigureAreNotCaptions() {
        // Three rows of pictures, each with small italic words under it, over one caption: one figure. The book sets its
        // captions in small italics, and those words are not captions for that.
        val pages = (1..5).map { scanWithFigure(it, pl("FIGURE 1-$it Les pluies de chaque mois", x0, 430f, size = 8f, italic = true)) }
        val lines = ArrayList<PdfTextLine>()
        val drawn = scanned(6)
        for (row in 0 until 3) {
            for (column in 0 until 3) drawn.picture(80f + column * 150f, 130f + row * 150f, 120f, 90f, 900 + row * 3 + column)
            lines.add(pl("pomme reinette   poire conférence   coing", 80f, 228f + row * 150f, size = 8f, italic = true).let { it.copy(width = 420f, gaps = listOf(PdfGap(17, 150f, 230f), PdfGap(36, 310f, 380f))) })
        }
        lines.add(pl("FIGURE 2-11 Les fruits de la saison en images", x0, 580f, size = 8f, italic = true))
        lines.addAll(paragraphLines(para1, x0, 620f))
        val doc = structure(*pages.toTypedArray(), page(6, lines, drawn))
        val here = doc.blocks.filter { it.page == 6 }
        assertEquals(here.joinToString { "${it.kind}: ${it.text.take(20)}" }, listOf(BlockKind.IMAGE, BlockKind.CAPTION, BlockKind.PARAGRAPH), here.map { it.kind })
        assertTrue(here[1].text.startsWith("FIGURE 2-11"))
        val clip = checkNotNull(here[0].clip)
        assertTrue(clip.y <= 130f && clip.y + clip.height >= 520f)
    }

    @Test
    fun aLineOfAParagraphThatStartsWithTheNameOfAFigureIsNotACaption() {
        // "...comme le montre la / Figure 4-24. Le graphique...": the sentence goes on from the line above.
        val lines = arrayListOf(
            pl("Les cycles d'une semaine se comparent mieux quand on les superpose, comme le montre la", x0, 130f),
            pl("Figure 4-24. Le graphique en étoile dit la même chose autrement et se lit plus vite.", x0, 144f),
            pl("On y voit d'un coup d'œil les jours où l'activité baisse et ceux où elle reprend.", x0, 158f),
        )
        lines.add(pl("FIGURE 4-25 Les marées d'une semaine", x0, 430f, size = 8f, italic = true))
        lines.addAll(paragraphLines(para2, x0, 480f))
        val doc = structure(page(1, lines, scanned(1).picture(90f, 250f, 420f, 170f, 3501)))
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.CAPTION, BlockKind.PARAGRAPH), kinds(doc))
        assertTrue(doc.blocks[0].text.contains("Figure 4-24. Le graphique"))
        assertTrue(doc.blocks[2].text.startsWith("FIGURE 4-25"))
    }

    @Test
    fun aNoteSetOverAFigureOfAScannedPageStaysText() {
        // A note printed in a pale colour, which the machine read in scraps, right over a chart in the margin column.
        val lines = ArrayList(paragraphLines(para1, 250f, 130f, fullWidth = 300f))
        lines.addAll(paragraphLines(para2, 250f, 260f, fullWidth = 300f))
        lines.add(pl("Note: mon vil age a été", 40f, 300f, size = 9f))
        lines.add(pl("cl ssé prem er", 40f, 314f, size = 9f))
        lines.add(pl("de to t le p ys", 40f, 328f, size = 9f))
        for ((k, label) in listOf("30", "20", "10").withIndex()) lines.add(pl(label, 40f, 360f + k * 36f, size = 8f))
        lines.add(pl("FIGURE 1-24 Les notes d'une classe", 40f, 485f, size = 8f, italic = true))
        val doc = structure(page(1, lines, scanned(1).picture(60f, 350f, 160f, 120f, 3502)))
        val figure = doc.figures().single()
        assertTrue("top ${checkNotNull(figure.clip).y}", checkNotNull(figure.clip).y >= 336f)
        val all = doc.blocks.joinToString(" ") { it.text }
        assertTrue(all, all.contains("Note: mon vil age") && all.contains("de to t le p ys"))
        assertTrue(doc.of(BlockKind.CAPTION).single().text.startsWith("FIGURE 1-24"))
    }

    @Test
    fun theStepsPrintedUnderADrawingAreTextNotItsLabels() {
        // The caption stands over the drawing, and a numbered list follows it: the list is text, the number of an axis is not.
        val lines = ArrayList(paragraphLines(para1, x0, 100f))
        lines.add(pl("Figure 19.4 Le point choisi est au-dessus de la droite", x0, 200f, size = 9f, italic = true))
        lines.add(pl("10", 100f, 240f, size = 8f))
        lines.add(pl("1. Poser x égal à zéro puis résoudre.", x0, 384f))
        lines.add(pl("2. Tracer la droite obtenue.", x0, 398f))
        lines.add(pl("3. Hachurer la zone permise.", x0, 412f))
        lines.addAll(paragraphLines(para2, x0, 450f))
        val drawn = Drawn().rule(120f, 220f, 0f, 140f).rule(120f, 360f, 260f, 0f).shape(120.5f, 230f, 250f, 129.5f)
        for (k in 0 until 5) drawn.shape(117f, 230f + k * 28f, 3f, 1f)
        val doc = structure(page(1, lines, drawn))
        val figure = doc.figures().single()
        val clip = checkNotNull(figure.clip)
        assertTrue("bottom ${clip.y + clip.height}", clip.y + clip.height < 384f)
        assertTrue(clip.x <= 100f)
        val all = doc.blocks.joinToString(" ") { it.text }
        assertTrue(all.contains("Tracer la droite obtenue") && all.contains("Hachurer la zone permise"))
        assertTrue(doc.of(BlockKind.CAPTION).single().text.startsWith("Figure 19.4"))
        assertEquals(BlockKind.CAPTION, doc.blocks[doc.blocks.indexOf(figure) - 1].kind)
    }

    @Test
    fun aPictureUnderRunningTextIsTheGroundOfABoxNotAFigure() {
        // A tinted panel drawn as a picture, with paragraphs printed on it.
        val lines = ArrayList(paragraphLines(para1, x0, 100f))
        lines.addAll(paragraphLines(para2, x0 + 10f, 210f, fullWidth = 440f))
        val doc = structure(page(1, lines, Drawn().picture(x0, 196f, 470f, 80f, 8)))
        assertTrue(doc.figures().isEmpty())
        assertEquals(2, doc.of(BlockKind.PARAGRAPH).size)
    }

    @Test
    fun aDocumentWithoutAnythingDrawnIsReadAsBefore() {
        val doc = structure(page(1, paragraphLines(para1, x0, 100f) + paragraphLines(para2, x0, 200f)))
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.PARAGRAPH), kinds(doc))
        assertNotNull(doc.blocks[0].text)
    }
}
