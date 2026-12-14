package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.CLIP_CHAR
import io.github.benidrissa.lectio.model.CLIP_MARK
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfShapes
import io.github.benidrissa.lectio.model.PdfTextLine
import io.github.benidrissa.lectio.model.SpanKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A scanned page laid out again from its picture ([PageCut]): what a machine read well stays text, what it cannot have read
 * (expressions, the items of an exercise set in columns) is shown as the piece of the page, and drawings are pictures.
 *
 * The pages are drawn here: every letter is a small dark mark on the sheet, two pixels to a point, and the "text read by a
 * machine" is given with it, right or wrong.
 */
class PageCutTest {
    private val parsers = LectioParsers()

    /** A sheet of 500 by 700 points, drawn two pixels to a point, with the lines a machine read from it. */
    private class Sheet(paper: Int = WHITE, private val scale: Int = 2, private val printedByTheFile: Boolean = false) {
        val widthPoints = 500f
        val heightPoints = 700f
        val width = (widthPoints * scale).toInt()
        val height = (heightPoints * scale).toInt()
        val pixels = IntArray(width * height) { paper }
        val lines = ArrayList<PdfTextLine>()

        fun fill(x: Float, y: Float, w: Float, h: Float, colour: Int = BLACK): Sheet {
            for (row in (y * scale).toInt() until minOf(height, ((y + h) * scale).toInt())) {
                for (column in (x * scale).toInt() until minOf(width, ((x + w) * scale).toInt())) pixels[row * width + column] = colour
            }
            return this
        }

        /**
         * Prints [printed] with its baseline at [base], from [x] on: each letter a mark 3 points wide and 7 high, a point between
         * two letters, 4 between two words. The machine read [read] (the same words when it is left out), one word for one.
         * A word of [printed] made of '#' is drawn twice as high: something that is not type.
         */
        fun line(x: Float, base: Float, printed: String, read: String = printed, colour: Int = BLACK): Sheet {
            val shown = printed.split(' ')
            val said = read.split(' ')
            require(shown.size == said.size)
            val edges = FloatArray(2 * shown.size)
            var at = x
            for ((k, word) in shown.withIndex()) {
                edges[2 * k] = at
                for (c in word) {
                    val tall = c == '#'
                    fill(at, base - (if (tall) 16f else 7f), 3f, if (tall) 20f else 7f, colour)
                    at += 4f
                }
                edges[2 * k + 1] = at - 1f
                at += 4f
            }
            // (As the reader of a text layer gives it: the top of the letters, the baseline at the bottom, a size.)
            lines.add(PdfTextLine(read, x, base - 7f, at - 4f - 1f - x, 7f, 10f, words = edges, hidden = !printedByTheFile))
            return this
        }

        fun page(): PdfPage = PdfPage(1, widthPoints, heightPoints, ArrayList(lines), PdfShapes.wholePage(widthPoints, heightPoints))
    }

    private fun laid(sheet: Sheet): PdfPage = parsers.findPictures(sheet.page(), sheet.pixels, sheet.width, sheet.height)

    /** The lines of a paragraph, set close: nothing in them a machine misreads. */
    private fun Sheet.paragraph(x: Float, base: Float, lines: Int = 4): Sheet {
        for (k in 0 until lines) line(x, base + 10f * k, (if (k == 0) "These" else "these") + " words make one line of plain running text of the page")
        return this
    }

    /** An exercise: the line that opens it, then its items in two columns, the expressions misread as they are in life. */
    private fun Sheet.exercise(base: Float): Sheet {
        line(40f, base, "Work out each of these products in your head:")
        for (k in 0 until 3) {
            line(60f, base + 16f + 16f * k, "a 2x2x2x3x3", "a 2x2x2%3x3")
            line(280f, base + 16f + 16f * k, "b 4x4x7x7x7", "6 4x4x7?7x7")
        }
        return this
    }

    /** Three exercises: what it takes for a page to be laid out from its picture on its own account. */
    private fun Sheet.exercises(top: Float = 100f): Sheet = exercise(top).exercise(top + 100f).exercise(top + 200f)

    @Test
    fun theItemsOfAnExerciseAreShownAsPrintedAndItsOpeningLineIsText() {
        val sheet = Sheet().exercises()
        val page = laid(sheet)
        assertTrue(page.laidOut)
        val opening = page.lines.filter { it.text.startsWith("Work out each") }
        assertEquals(3, opening.size)
        assertTrue(opening.all { it.clips.isEmpty() && it.opens && !it.apart })
        // The two columns of each exercise: two pieces side by side, in one block, each as high as the three rows.
        val grids = page.lines.filter { it.apart }
        assertEquals(3, grids.size)
        for (grid in grids) {
            assertEquals(2, grid.clips.size)
            assertEquals("$CLIP_CHAR $CLIP_CHAR", grid.text)
            assertTrue(grid.clips[0].x < grid.clips[1].x)
            assertEquals(grid.clips[0].height, grid.clips[1].height, 0.01f)
            assertTrue(grid.clips[0].height > 30f)
            // The first column holds its items and nothing of the second.
            assertTrue(grid.clips[0].x <= 60f && grid.clips[0].x + grid.clips[0].width < 280f)
        }
        // Nothing the machine misread is given as text.
        assertTrue(page.lines.none { "%" in it.text || "?" in it.text })
        // The opening line comes before its items.
        assertTrue(page.lines.indexOf(opening[0]) < page.lines.indexOf(grids[0]))
    }

    @Test
    fun anExpressionInASentenceIsShownInItsPlaceAndTheSentenceStaysText() {
        val sheet = Sheet().exercises()
        sheet.line(40f, 400f, "here the result of 12+6/3 changes with the order", "here the result of 12+6+3 changes with the order")
        val page = laid(sheet)
        val sentence = page.lines.single { it.text.startsWith("here the result") }
        assertEquals("here the result of $CLIP_CHAR changes with the order", sentence.text)
        val clip = sentence.clips.single()
        // The piece is where the expression is printed: after "of", before "changes".
        val words = sheet.lines.last().words
        assertTrue(clip.x >= words[2 * 3 + 1] && clip.x + clip.width <= words[2 * 5])
        assertTrue(clip.textSize in 6f..12f)
    }

    @Test
    fun aPageOfPlainTextIsLeftAsItIsWithItsLayoutSetAside() {
        val sheet = Sheet().paragraph(40f, 100f).paragraph(40f, 180f).paragraph(40f, 260f)
        val page = laid(sheet)
        assertFalse(page.laidOut)
        assertEquals(sheet.lines.map { it.text }, page.lines.map { it.text })
        val aside = page.relaid
        assertNotNull(aside)
        assertTrue(aside!!.all { it.clips.isEmpty() && it.figure == null })
        // Each paragraph is one block: its first line opens it, the others go on.
        assertEquals(3, aside.count { it.opens })
        assertEquals(9, aside.count { it.joins })
    }

    @Test
    fun aBookMostlyLaidOutFromItsPicturesIsLaidOutThroughout() {
        val exercises = (1..5).map { n -> laid(Sheet().exercises()).copy(number = n) }
        val prose = laid(Sheet().paragraph(40f, 100f).paragraph(40f, 180f)).copy(number = 6)
        val settled = PageCut.settle(exercises + prose)
        assertTrue(settled.all { it.laidOut })
        assertTrue(settled.all { it.relaid == null })
        // A book of plain text with one page of exercises: its pages of text stay as they were read.
        val plain = (1..5).map { n -> laid(Sheet().paragraph(40f, 100f).paragraph(40f, 180f)).copy(number = n) }
        val mixed = PageCut.settle(plain + exercises[0].copy(number = 6))
        assertEquals(listOf(false, false, false, false, false, true), mixed.map { it.laidOut })
        assertTrue(mixed.all { it.relaid == null })
    }

    @Test
    fun aDrawingIsAPictureAndTheWordReadOffItIsNotText() {
        val sheet = Sheet().exercises()
        // A filled drawing, and what a machine made of it.
        sheet.fill(180f, 420f, 140f, 90f, GREY)
        sheet.lines.add(PdfTextLine("Wr SY", 200f, 450f, 60f, 7f, 10f, words = floatArrayOf(200f, 225f, 235f, 260f), hidden = true))
        val page = laid(sheet)
        val figure = page.lines.single { it.figure != null }.figure!!
        assertTrue(figure.x <= 181f && figure.x + figure.width >= 319f && figure.y <= 421f && figure.y + figure.height >= 509f)
        assertTrue(page.lines.none { "SY" in it.text })
    }

    @Test
    fun aWordWhereTheInkIsTooTallForTypeIsShownAsPrinted() {
        val sheet = Sheet().exercises()
        // A sign twice the height of the type, read as a word.
        sheet.line(40f, 420f, "so the sign ### stands for the number ten", "so the sign NAW stands for the number ten")
        val page = laid(sheet)
        val sentence = page.lines.single { it.text.startsWith("so the sign") }
        assertEquals("so the sign $CLIP_CHAR stands for the number ten", sentence.text)
        assertTrue(sentence.clips.single().height >= 18f)
    }

    @Test
    fun thePaperOfAnOldBookIsPaperToo() {
        val cream = 0xFFCDC5B2.toInt()
        val sheet = Sheet(paper = cream).exercises()
        val page = laid(sheet)
        assertTrue(page.laidOut)
        assertEquals(3, page.lines.count { it.apart && it.clips.size == 2 })
    }

    @Test
    fun aPictureTooCoarseOrAPlateLeavesThePageAlone() {
        // One pixel to a point: the blank between two rows cannot be told from the rows.
        val coarse = Sheet(scale = 1).exercises()
        val same = coarse.page()
        assertFalse(parsers.findPictures(same, coarse.pixels, coarse.width, coarse.height).laidOut)
        // A plate: a picture over most of the sheet, a few words.
        val plate = Sheet().fill(20f, 20f, 460f, 500f, GREY).line(40f, 600f, "Chapter 2 Whole numbers")
        val page = laid(plate)
        assertFalse(page.laidOut)
        assertNull(page.relaid)
    }

    @Test
    fun theBlocksOfABookLaidOutFromItsPictures() {
        // (Each page a little lower than the one before: what stands at one place at the top of every page is a running head.)
        val pages =
            (1..4).map { n ->
                val sheet = Sheet().exercises(120f + 9f * n)
                sheet.line(40f, 440f + 9f * n, "here the result of 12+6/3 changes with the order", "here the result of 12+6+3 changes with the order")
                sheet.paragraph(40f, 500f + 9f * n)
                laid(sheet).copy(number = n)
            }
        val doc = parsers.structurePdf(pages, "Un manuel", null)
        val first = doc.blocks.filter { it.page == 1 }
        // The items of an exercise: a paragraph that is nothing but pieces of the page, two of them.
        val grids = first.filter { it.kind == BlockKind.PARAGRAPH && it.text == "$CLIP_MARK $CLIP_MARK" }
        assertEquals(3, grids.size)
        assertTrue(grids.all { block -> block.spans.count { it.kind == SpanKind.CLIP && it.clip?.page == 1 } == 2 })
        // The sentence keeps its words around the piece of the page.
        val sentence = first.single { it.text.startsWith("here the result") }
        assertEquals("here the result of $CLIP_MARK changes with the order", sentence.text)
        assertEquals(1, sentence.spans.count { it.kind == SpanKind.CLIP })
        // The line that opens an exercise is not a title, and nothing runs into it.
        val opening = first.filter { it.text == "Work out each of these products in your head:" }
        assertEquals(3, opening.size)
        assertTrue(opening.all { it.kind == BlockKind.PARAGRAPH })
        // The lines of the paragraph are one paragraph.
        assertEquals(1, first.count { it.kind == BlockKind.PARAGRAPH && it.text.startsWith("These words make one line") && it.text.length > 150 })
        // Every piece of the book is shown at one scale.
        val sizes = doc.blocks.flatMap { block -> block.spans.mapNotNull { it.clip?.textSize } }.distinct()
        assertEquals(1, sizes.size)
    }

    @Test
    fun textThatTheFilePrintsOverAPictureIsLeftAsItIs() {
        // A page born digital on a picture that covers it (a slide): its text is right as it stands, whatever its words look like.
        val sheet = Sheet(printedByTheFile = true).exercises()
        val page = laid(sheet)
        assertFalse(page.laidOut)
        assertNull(page.relaid)
        assertEquals(sheet.lines.map { it.text }, page.lines.map { it.text })
    }

    @Test
    fun aPageWithTypeTooPaleToBeCutIsLeftAsItWasRead() {
        // Lines printed in a grey so pale that it does not count as ink: the cut does not see them, and gives the page up
        // rather than leave them out.
        val sheet = Sheet().exercises()
        for (k in 0 until 6) sheet.line(40f, 420f + 14f * k, "a note set in a very pale grey at the foot of the page", colour = 0xFFE4E4E4.toInt())
        val page = laid(sheet)
        assertFalse(page.laidOut)
        assertNull(page.relaid)
        assertEquals(sheet.lines.size, page.lines.size)
    }

    @Test
    fun theFirstWordsOfAPageMayGoOnFromThePageBefore() {
        val sheet = Sheet()
        sheet.line(40f, 80f, "and so the sentence of the page before ends on this one")
        sheet.line(40f, 90f, "with a second line of the same paragraph of the page")
        sheet.exercise(160f).exercise(260f).exercise(360f)
        val page = laid(sheet)
        assertTrue(page.laidOut)
        val first = page.lines.first()
        assertTrue(first.text.startsWith("and so the sentence"))
        // Neither told to open a block nor told to go on: what stands before it decides, as on any page.
        assertFalse(first.opens)
        assertFalse(first.joins)
        assertTrue(page.lines[1].joins)
        // A page that opens on a capital opens a block.
        val other = Sheet()
        other.line(40f, 80f, "This page opens on a sentence of its own for sure")
        other.exercise(160f).exercise(260f).exercise(360f)
        assertTrue(laid(other).lines.first().opens)
    }

    @Test
    fun aPageThatIsNotAScanIsNeverTouched() {
        val sheet = Sheet().exercise(100f)
        val untouched = PdfPage(1, sheet.widthPoints, sheet.heightPoints, emptyList(), PdfShapes.NONE)
        assertSame(untouched, PageCut.find(untouched, sheet.pixels, sheet.width, sheet.height))
    }

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val BLACK = 0xFF101010.toInt()
        const val GREY = 0xFF707070.toInt()
    }
}
