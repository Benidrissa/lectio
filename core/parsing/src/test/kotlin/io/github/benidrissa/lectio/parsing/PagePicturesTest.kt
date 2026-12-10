package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfShapes
import io.github.benidrissa.lectio.model.PdfTextLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The picture of a scanned page, looked at for what it prints besides its text: paper, ink, the ink of the text taken out, and the
 * rest gathered into blocks.
 */
class PagePicturesTest {
    private val parsers = LectioParsers()
    private val width = 600
    private val height = 800

    /** A page drawn on white paper, one pixel to a point. */
    private class Canvas(val width: Int, val height: Int, paper: Int = WHITE) {
        val pixels = IntArray(width * height) { paper }

        fun fill(x: Int, y: Int, w: Int, h: Int, colour: Int = BLACK): Canvas {
            for (row in y until minOf(height, y + h)) for (column in x until minOf(width, x + w)) pixels[row * width + column] = colour
            return this
        }

        /** The ink of a line of text: a row of small dark marks with blanks between them. */
        fun text(line: PdfTextLine, colour: Int = BLACK): Canvas {
            var x = line.x.toInt()
            val end = (line.x + line.width).toInt()
            while (x < end) {
                fill(x, line.y.toInt(), 3, line.height.toInt(), colour)
                x += 7
            }
            return this
        }
    }

    private fun scan(lines: List<PdfTextLine>): PdfPage = PdfPage(1, width.toFloat(), height.toFloat(), lines, PdfShapes.wholePage(width.toFloat(), height.toFloat()))

    private fun textLines(): List<PdfTextLine> = (0 until 6).map { PdfTextLine("Une ligne de texte courant de la page numérisée.", 60f, 80f + it * 16f, 480f, 9f, 11f) }

    /** The pictures found, each as left, top, right, bottom; the picture of the page itself is not one of them. */
    private fun found(page: PdfPage): List<FloatArray> {
        val shapes = page.shapes
        return (0 until shapes.size).filter { shapes.kinds[it] == PdfShapes.PICTURE && !(shapes.width(it) >= 0.9f * page.width && shapes.height(it) >= 0.9f * page.height) }
            .map { floatArrayOf(shapes.x(it), shapes.y(it), shapes.x(it) + shapes.width(it), shapes.y(it) + shapes.height(it)) }
    }

    @Test
    fun aPhotographOnAPageOfTextIsFoundAndTheTextIsNot() {
        val lines = textLines()
        val canvas = Canvas(width, height).fill(120, 300, 320, 200, GREY)
        for (line in lines) canvas.text(line)
        val page = parsers.findPictures(scan(lines), canvas.pixels, width, height)
        val box = found(page).single()
        // The grid of the search is two points wide: the box is right to within a cell.
        assertEquals(120f, box[0], 2.5f)
        assertEquals(300f, box[1], 2.5f)
        assertEquals(440f, box[2], 2.5f)
        assertEquals(500f, box[3], 2.5f)
        // The page keeps its text, the picture of itself, and the picture found has no number of its own.
        assertEquals(lines, page.lines)
        assertTrue(page.shapes.coversPage(width.toFloat(), height.toFloat()))
        assertEquals(listOf(0, 0), page.shapes.pictures.toList())
    }

    @Test
    fun aPageOfTextAloneComesBackAsItWas() {
        val lines = textLines()
        val canvas = Canvas(width, height)
        for (line in lines) canvas.text(line)
        val page = scan(lines)
        assertSame(page, parsers.findPictures(page, canvas.pixels, width, height))
    }

    @Test
    fun thePiecesOfASparseDrawingAreOneBlock() {
        // A plot: two thin axes, a few bars a little apart, a row of dots.
        val canvas = Canvas(width, height).fill(100, 300, 2, 200).fill(100, 500, 300, 2)
        for (k in 0 until 8) canvas.fill(112 + k * 36, 380 + (k % 3) * 30, 24, 120 - (k % 3) * 30, GREY)
        for (k in 0 until 12) canvas.fill(110 + k * 24, 320, 3, 3)
        val page = parsers.findPictures(scan(emptyList()), canvas.pixels, width, height)
        val box = found(page).single()
        assertTrue(box[0] <= 102f && box[1] <= 304f && box[2] >= 396f && box[3] >= 498f)
        assertTrue(box[2] <= 410f && box[3] <= 510f)
    }

    @Test
    fun aPalePanelASpeckAndTheShadowOfTheScannerAreNotPictures() {
        val lines = textLines()
        // A tint barely darker than the paper, behind the text; a speck; a dark strip down the left edge.
        val canvas = Canvas(width, height).fill(50, 70, 500, 110, 0xFFF4F4EC.toInt()).fill(300, 400, 6, 6).fill(0, 0, 8, height)
        for (line in lines) canvas.text(line)
        val page = scan(lines)
        val looked = parsers.findPictures(page, canvas.pixels, width, height)
        assertTrue(found(looked).isEmpty())
        // The speck is noted for what it is: ink too small to be a picture, which only a caption could make part of a figure.
        val shapes = looked.shapes
        val ink = (0 until shapes.size).filter { shapes.kinds[it] == PdfShapes.INK }
        assertEquals(1, ink.size)
        assertEquals(300f, shapes.x(ink[0]), 2.5f)
        assertEquals(400f, shapes.y(ink[0]), 2.5f)
        assertTrue(shapes.width(ink[0]) <= 10f && shapes.height(ink[0]) <= 10f)
        assertEquals(page.shapes.size + 1, shapes.size)
    }

    @Test
    fun aPageOfTextWithNothingElseOnItComesBackUntouched() {
        val lines = textLines()
        val canvas = Canvas(width, height).fill(0, 0, 8, height)
        for (line in lines) canvas.text(line)
        val page = scan(lines)
        assertSame(page, parsers.findPictures(page, canvas.pixels, width, height))
    }

    @Test
    fun aPageCoveredByAPhotographIsItsOwnPicture() {
        // Dark tones that change all over the page: no paper to be seen, and no single colour for a ground.
        val canvas = Canvas(width, height)
        for (y in 0 until height) for (x in 0 until width) {
            val tone = (x * 97 + y * 61) % 140
            canvas.pixels[y * width + x] = (0xFF shl 24) or (tone shl 16) or ((tone * 2 / 3) shl 8) or (140 - tone)
        }
        val page = parsers.findPictures(PdfPage(1, width.toFloat(), height.toFloat(), emptyList()), canvas.pixels, width, height)
        assertTrue(page.shapes.coversPage(width.toFloat(), height.toFloat()))
    }

    @Test
    fun aPagePrintedWhiteOnBlackIsItsOwnPicture() {
        // The page that opens a chapter, white letters on black: next to no paper to be seen. The page is shown as it is.
        val canvas = Canvas(width, height, BLACK).fill(150, 300, 300, 60, WHITE)
        val page = parsers.findPictures(PdfPage(1, width.toFloat(), height.toFloat(), emptyList()), canvas.pixels, width, height)
        assertTrue(page.shapes.coversPage(width.toFloat(), height.toFloat()))
    }

    @Test
    fun theShadeOfACurledCornerIsNotAPicture() {
        val lines = textLines()
        val canvas = Canvas(width, height).fill(0, 0, 70, 60, GREY).fill(120, 300, 320, 200, GREY)
        for (line in lines) canvas.text(line)
        val page = parsers.findPictures(scan(lines), canvas.pixels, width, height)
        assertEquals(120f, found(page).single()[0], 2.5f)
    }

    @Test
    fun aLineReadOutOfAPictureDoesNotEraseThePicture() {
        // The cells of a coloured grid, which the machine that read the page took for rows of bullets: each "line" lies on ink
        // from end to end, where the letters of a real line leave most of their box blank.
        val lines = ArrayList(textLines())
        val canvas = Canvas(width, height)
        for (line in lines) canvas.text(line)
        for (row in 0 until 8) {
            for (column in 0 until 10) canvas.fill(150 + column * 20, 300 + row * 14, 18, 12, GREY)
            lines.add(PdfTextLine("••••••••••", 150f, 300f + row * 14f, 200f, 12f, 30f))
        }
        val page = parsers.findPictures(scan(lines), canvas.pixels, width, height)
        val box = found(page).single()
        assertEquals(150f, box[0], 2.5f)
        assertEquals(300f, box[1], 2.5f)
        assertEquals(348f, box[2], 2.5f)
        assertEquals(410f, box[3], 2.5f)
    }

    @Test
    fun aNoteThatTheMachineDidNotReadIsNotAPicture() {
        // Five lines printed in a pale colour beside the text, of which the file has no text: rows of marks the height of
        // letters, at one distance from each other. A paragraph, not a figure.
        val lines = textLines()
        val canvas = Canvas(width, height).fill(120, 500, 320, 200, GREY)
        for (line in lines) canvas.text(line)
        for (row in 0 until 5) canvas.text(PdfTextLine("x", 60f, 300f + row * 14f, if (row == 4) 90f else 170f, 8f, 9f), 0xFF7090A0.toInt())
        val page = parsers.findPictures(scan(lines), canvas.pixels, width, height)
        val box = found(page).single()
        assertEquals(500f, box[1], 2.5f)
    }

    @Test
    fun aPictureThatCannotBeUsedChangesNothing() {
        val page = scan(textLines())
        assertSame(page, parsers.findPictures(page, IntArray(10), width, height))
        assertSame(page, parsers.findPictures(page, IntArray(40 * 40), 40, 40))
        assertSame(page, parsers.findPictures(page, IntArray(0), 0, 0))
    }

    @Test
    fun aScannedPageGivesItsFigureWithItsCaptionLikeAnyOtherPage() {
        // What the import makes of it from end to end: the photograph found in the picture of the page becomes the figure.
        val lines = ArrayList(paragraphLines(LOREM_FR, 60f, 100f, fullWidth = 470f))
        lines.add(pl("Figure 2 La photographie de la page numérisée.", 60f, 512f, size = 9f))
        lines.addAll(paragraphLines("Le texte reprend sous la figure et continue jusqu'au bas de la page, comme dans n'importe quel livre imprimé puis numérisé avec soin.", 60f, 550f))
        val canvas = Canvas(width, height).fill(120, 300, 320, 200, GREY)
        for (line in lines) canvas.text(line)
        val page = parsers.findPictures(scan(lines), canvas.pixels, width, height)
        val doc = parsers.structurePdf(listOf(page), null, null)
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.CAPTION, BlockKind.PARAGRAPH), doc.blocks.map { it.kind })
        val clip = checkNotNull(doc.blocks[1].clip)
        assertEquals(120f, clip.x, 8f)
        assertEquals(300f, clip.y, 8f)
        assertFalse(clip.width > 340f)
    }

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val BLACK = 0xFF000000.toInt()
        const val GREY = 0xFF707070.toInt()
    }
}
