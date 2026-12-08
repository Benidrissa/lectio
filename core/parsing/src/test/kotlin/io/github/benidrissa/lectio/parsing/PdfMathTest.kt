package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.CLIP_MARK
import io.github.benidrissa.lectio.model.ParsedDocument
import io.github.benidrissa.lectio.model.PdfGap
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfShapes
import io.github.benidrissa.lectio.model.PdfTextLine
import io.github.benidrissa.lectio.model.SpanKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Formulas that a PDF draws as shapes: found by their place among the lines, and never by reading them. */
class PdfMathTest {
    private val parsers = LectioParsers()
    private val x0 = 60f

    /** The shapes of a synthetic page. A "letter" is a dark outline about the size of a character of 11 points. */
    private class Drawn {
        private val boxes = ArrayList<Float>()
        private val tones = ArrayList<Byte>()
        private val kinds = ArrayList<Byte>()

        fun shape(x: Float, y: Float, width: Float, height: Float, tone: Int = 0, kind: Byte = PdfShapes.PATH): Drawn {
            boxes.addAll(listOf(x, y, width, height))
            tones.add(tone.toByte())
            kinds.add(kind)
            return this
        }

        fun letter(x: Float, y: Float, tone: Int = 0): Drawn = shape(x, y, 5f, 7f, tone)

        /** Letters side by side from [x], two points apart: a word, or one side of an equation. */
        fun word(x: Float, y: Float, letters: Int): Drawn {
            repeat(letters) { letter(x + it * 7f, y) }
            return this
        }

        fun build(): PdfShapes = PdfShapes(boxes.toFloatArray(), tones.toByteArray(), kinds.toByteArray())
    }

    private fun page(lines: List<PdfTextLine>, drawn: Drawn): PdfPage = PdfPage(1, 595f, 842f, lines, drawn.build())

    private fun structure(page: PdfPage): ParsedDocument = parsers.structurePdf(listOf(page), null, null)

    /** A line whose text has a blank after its first [before] characters, [blank] points wide. */
    private fun lineWithBlank(text: String, before: Int, y: Float, blank: Float = 20f): PdfTextLine {
        val base = pl(text, x0, y)
        val left = x0 + before * 5.5f
        return base.copy(width = base.width + blank, gaps = listOf(PdfGap(before, left, left + blank)))
    }

    private val para1 = LOREM_FR
    private val para2 = "La mémoire de travail garde quelques éléments à la fois pendant que le lecteur avance dans la phrase, et ce qui en sort doit " +
        "être repris plus tard pour ne pas être perdu avant la fin du chapitre que l'on est en train de lire avec attention."

    @Test
    fun aFormulaDrawnInABlankOfALineGoesIntoItsSentence() {
        val lines = ArrayList(paragraphLines(para1, x0, 100f))
        val y = 100f + lines.size * 14f
        // "La valeur de" [formula] "reste positive dans ce cas.": the blank starts after the twelfth character.
        lines.add(lineWithBlank("La valeur de reste positive dans ce cas.", 12, y))
        val left = x0 + 12 * 5.5f
        val drawn = Drawn().letter(left + 4f, y + 5f).shape(left + 10f, y + 2f, 4f, 5f)
        val found = PdfMath.find(page(lines, drawn))
        assertEquals(1, found.inline.size)
        assertEquals(lines.size - 1, found.inline[0].line)
        assertEquals(12, found.inline[0].at)
        assertTrue(found.display.isEmpty())

        val doc = structure(page(lines, drawn))
        val block = doc.blocks.single { it.text.contains("La valeur de") }
        assertTrue(block.text, block.text.contains("La valeur de $CLIP_MARK reste positive"))
        val span = block.spans.single { it.kind == SpanKind.CLIP }
        assertEquals(CLIP_MARK, block.text.substring(span.start, span.end))
        val clip = checkNotNull(span.clip)
        assertEquals(1, clip.page)
        assertEquals(11f, clip.textSize, 0.01f)
        // The clip holds both shapes, with a little air around them.
        assertTrue(clip.x <= left + 4f && clip.x + clip.width >= left + 14f)
        assertTrue(clip.y <= y + 2f && clip.y + clip.height >= y + 12f)
    }

    @Test
    fun aFormulaDrawnBetweenTwoParagraphsIsABlockOfItsOwn() {
        val first = paragraphLines(para1, x0, 100f)
        val formulaY = 100f + first.size * 14f + 12f
        val second = paragraphLines(para2, x0, formulaY + 30f)
        val drawn = Drawn().word(250f, formulaY, 6)
        val doc = structure(page(first + second, drawn))
        val kinds = doc.blocks.map { it.kind }
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.FORMULA, BlockKind.PARAGRAPH), kinds)
        val formula = doc.of(BlockKind.FORMULA).single()
        assertEquals(CLIP_MARK, formula.text)
        val clip = checkNotNull(formula.spans.single().clip)
        assertTrue(clip.x <= 250f && clip.x + clip.width >= 250f + 5 * 7f + 5f)
        assertEquals(0f, clip.descent, 0.001f)
        // Shown as the page prints it, it is not a formula "that the extraction may have garbled".
        assertTrue(doc.warnings.isEmpty())
    }

    @Test
    fun anEquationSetInColumnsWithItsStepsIsOnePiece() {
        val first = paragraphLines(para1, x0, 100f)
        val top = 100f + first.size * 14f + 14f
        val second = paragraphLines(para2, x0, top + 60f)
        val drawn = Drawn()
        // Three steps, each "left side   =   right side" with blanks far wider than those inside a formula.
        for (row in 0 until 3) {
            val y = top + row * 15f
            drawn.word(200f, y, 2).shape(240f, y + 3f, 6f, 2f).word(270f, y, 3)
        }
        val found = PdfMath.find(page(first + second, drawn))
        assertEquals(1, found.display.size)
        val clip = found.display[0].clip
        assertTrue(clip.x <= 200f && clip.x + clip.width >= 270f + 2 * 7f + 5f)
        assertTrue(clip.y <= top && clip.y + clip.height >= top + 2 * 15f + 7f)
        assertEquals(first.size - 1, found.display[0].after)
    }

    @Test
    fun inkOverTheWordsIsNotAFormula() {
        val lines = paragraphLines(para1, x0, 100f)
        // An underline under the third and fourth words of the second line, and a frame around a word of the third.
        val drawn = Drawn().shape(x0 + 40f, 100f + 14f + 14.5f, 30f, 0.6f, kind = PdfShapes.BOX).shape(x0 + 90f, 100f + 28f + 3f, 4f, 9f).shape(x0 + 96f, 100f + 28f + 3f, 4f, 9f)
        val found = PdfMath.find(page(lines, drawn))
        assertTrue(found.isEmpty)
    }

    @Test
    fun theLabelsOfAPlotAreLeftToThePlot() {
        val first = paragraphLines(para1, x0, 100f)
        val top = 100f + first.size * 14f + 20f
        val second = paragraphLines(para2, x0, top + 200f)
        val drawn = Drawn()
        // Two axes that meet, a curve, and numbers drawn along the axes.
        drawn.shape(200f, top, 0.6f, 150f, kind = PdfShapes.BOX).shape(200f, top + 150f, 200f, 0.6f, kind = PdfShapes.BOX)
        drawn.shape(205f, top + 10f, 180f, 130f)
        for (k in 0 until 5) drawn.word(188f, top + 10f + k * 28f, 2).word(215f + k * 36f, top + 156f, 2)
        val found = PdfMath.find(page(first + second, drawn))
        assertTrue(found.isEmpty)
    }

    @Test
    fun tintedBoxesAndBadgesAreNotInk() {
        val first = paragraphLines(para1, x0, 100f)
        val y = 100f + first.size * 14f + 16f
        val second = paragraphLines(para2, x0, y + 40f)
        // A light box behind the text, pale "letters" (a watermark), and two solid squares the size of a letter.
        val drawn = Drawn().shape(x0, y - 4f, 470f, 30f, tone = 93, kind = PdfShapes.BOX).word(250f, y, 5).shape(100f, y, 12f, 12f, kind = PdfShapes.BOX).shape(116f, y, 12f, 12f, kind = PdfShapes.BOX)
        val pale = Drawn().shape(x0, y - 4f, 470f, 30f, tone = 93, kind = PdfShapes.BOX)
        repeat(5) { pale.letter(250f + it * 7f, y, tone = 80) }
        pale.shape(100f, y, 12f, 12f, kind = PdfShapes.BOX).shape(116f, y, 12f, 12f, kind = PdfShapes.BOX)
        assertTrue(PdfMath.find(page(first + second, pale)).isEmpty)
        // The same page with dark letters has one formula: the box and the badges changed nothing.
        val found = PdfMath.find(page(first + second, drawn))
        assertEquals(1, found.display.size)
        assertTrue(found.display[0].clip.x > 240f)
    }

    @Test
    fun aMarkSetApartBeforeALineIsNotAFormulaButALetterCloseToItIs() {
        val lines = ArrayList(paragraphLines(para1, x0, 100f))
        val y = 100f + lines.size * 14f + 20f
        lines.add(pl("est le nombre que l'on cherche dans cette équation simple.", x0 + 14f, y))
        // A pictogram a line's width before the text is decoration.
        val mark = Drawn().shape(x0 - 8f, y + 3f, 8f, 8f).shape(x0 - 6f, y + 5f, 4f, 4f)
        assertTrue(PdfMath.find(page(lines, mark)).isEmpty)
        // A letter drawn where a word would stand opens the sentence.
        val letter = Drawn().letter(x0 + 6f, y + 5f)
        val found = PdfMath.find(page(lines, letter))
        assertEquals(1, found.inline.size)
        assertEquals(0, found.inline[0].at)
        val doc = structure(page(lines, letter))
        assertTrue(doc.blocks.any { it.text.startsWith("$CLIP_MARK est le nombre") })
    }

    @Test
    fun aFormulaPrintedInPiecesBeforeALineIsOneClip() {
        val lines = ArrayList(paragraphLines(para1, x0, 100f))
        val y = 100f + lines.size * 14f + 20f
        lines.add(pl("Ce nombre, lui, ne dépend pas du choix que l'on fait au départ.", x0 + 80f, y))
        // "{n  |  n > 0}": three pieces with wide blanks, the last one against the first word.
        val drawn = Drawn().word(x0, y + 4f, 2).shape(x0 + 26f, y + 2f, 0.8f, 10f).word(x0 + 40f, y + 4f, 5)
        val found = PdfMath.find(page(lines, drawn))
        assertTrue(found.display.isEmpty())
        assertEquals(1, found.inline.size)
        val clip = found.inline[0].clip
        assertTrue(clip.x <= x0 && clip.x + clip.width >= x0 + 40f + 4 * 7f + 5f)
    }

    @Test
    fun aFormulaAtTheTopGoesBeforeTheTextEvenWhenTheFileWritesTheRunningHeadLast() {
        val body = paragraphLines(para1, x0, 200f)
        val head = pl("12 Chapitre 3 • Mesures", x0, 30f, size = 8f)
        val drawn = Drawn().word(250f, 120f, 6)
        val found = PdfMath.find(page(body + head, drawn))
        assertEquals(1, found.display.size)
        assertEquals(-1, found.display[0].after)
    }

    @Test
    fun twoFormulasOneAboveTheOtherInTwoLinesStayInTheirLines() {
        val lines = ArrayList(paragraphLines(para1, x0, 100f))
        val y = 100f + lines.size * 14f
        lines.add(lineWithBlank("On pose alors comme première valeur de départ.", 7, y))
        lines.add(lineWithBlank("On pose ensuite comme seconde valeur de départ.", 7, y + 14f))
        val left = x0 + 7 * 5.5f
        // Two tall pieces (fractions), the foot of the first touching the head of the second.
        val drawn = Drawn().shape(left + 4f, y + 1f, 5f, 13f).shape(left + 10f, y + 1f, 5f, 13f).shape(left + 4f, y + 15f, 5f, 13f).shape(left + 10f, y + 15f, 5f, 13f)
        val found = PdfMath.find(page(lines, drawn))
        assertEquals(2, found.inline.size)
        assertEquals(listOf(lines.size - 2, lines.size - 1), found.inline.map { it.line })
        assertTrue(found.display.isEmpty())
    }

    @Test
    fun numberedExercisesThatAreOnlyFormulasAreNotHeadings() {
        val lines = ArrayList(paragraphLines(para1, x0, 100f))
        val y = 100f + lines.size * 14f + 24f
        lines.add(pl("9.", x0, y))
        lines.add(pl("10.", x0 + 200f, y))
        lines.addAll(paragraphLines(para2, x0, y + 40f))
        val drawn = Drawn().word(x0 + 16f, y + 4f, 8).word(x0 + 222f, y + 4f, 8)
        val doc = structure(page(lines, drawn))
        assertFalse(doc.blocks.any { it.kind == BlockKind.HEADING })
        // Each number keeps its formula, whether the two columns come out as one line or as two.
        val exercises = doc.blocks.filter { it.spans.any { span -> span.kind == SpanKind.CLIP } }
        assertEquals("9. $CLIP_MARK 10. $CLIP_MARK", exercises.joinToString(" ") { it.text })
        assertEquals(2, exercises.sumOf { it.spans.count { span -> span.kind == SpanKind.CLIP } })
    }

    @Test
    fun aDrawingInTheRunningHeadOrRepeatedOnEveryPageIsTheDesignOfThePageNotAFormula() {
        val body = paragraphLines(para1, x0, 200f)
        // A mark drawn in the strip of the running head.
        assertTrue(PdfMath.find(page(body, Drawn().word(60f, 24f, 6))).isEmpty)
        // An ornament drawn at the same place of three pages, in the body this time; on the third page a real formula as well.
        fun pageOf(number: Int, extra: Drawn.() -> Unit = {}): PdfPage {
            val lines = paragraphLines(para1, x0, 200f) + paragraphLines(para2, x0, 420f)
            return PdfPage(number, 595f, 842f, lines, Drawn().word(480f, 120f, 4).apply(extra).build())
        }
        val doc = parsers.structurePdf(listOf(pageOf(1), pageOf(2), pageOf(3) { word(250f, 330f, 6) }), null, null)
        val formula = doc.of(BlockKind.FORMULA).single()
        assertEquals(3, formula.page)
        assertTrue(checkNotNull(formula.spans.single().clip).x in 240f..250f)
    }

    @Test
    fun aPageWithoutShapesIsReadAsBefore() {
        val lines = paragraphLines(para1, x0, 100f) + paragraphLines(para2, x0, 200f)
        assertTrue(PdfMath.find(PdfPage(1, 595f, 842f, lines)).isEmpty)
        val doc = structure(PdfPage(1, 595f, 842f, lines))
        assertTrue(doc.blocks.none { it.text.contains(CLIP_MARK) || it.spans.isNotEmpty() })
    }
}
