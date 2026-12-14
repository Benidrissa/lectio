package io.github.benidrissa.lectio.importer

import io.github.benidrissa.lectio.model.PdfShapes
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.PDPage
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.util.Matrix
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.parsing.LectioParsers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PdfTextExtractorTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @get:Rule
    val temp = TemporaryFolder()

    private val extractor by lazy { PdfTextExtractor(context, Messages(context)) }

    /** U+00AD, built here so that no tool turns the escape into the character on the way to this file. */
    private val SOFT_HYPHEN = 0xAD.toChar().toString()

    private fun extract(file: File, maxPages: Int = 3000, seen: MutableList<Int> = ArrayList()): PdfExtraction =
        blocking(timeoutMs = 120_000) { extractor.extract(file, temp.newFolder(), maxPages, 20) { page, _ -> seen.add(page) } }

    private fun failure(file: File): ImportFailure = assertThrows(ImportFailure::class.java) { extract(file) }

    @Test
    fun linesCarryTheirTextPlaceSizeAndStyle() {
        val file =
            TestPdfs.create(context, temp.newFile("style.pdf")) { document ->
                TestPdfs.page(
                    document,
                    listOf(
                        Line("Titre du chapitre", TestPdfs.bold, 20f, 72f, 700f),
                        Line("Un premier paragraphe en caractères normaux.", TestPdfs.body, 11f, 72f, 660f),
                        Line("Une ligne en italique pour l'exemple.", TestPdfs.italic, 11f, 72f, 640f),
                    ),
                )
            }
        val result = extract(file)

        assertEquals(1, result.pageCount)
        assertFalse(result.truncated)
        val page = result.pages.single()
        assertEquals(612f, page.width, 0.5f)
        assertEquals(792f, page.height, 0.5f)
        assertEquals(
            listOf("Titre du chapitre", "Un premier paragraphe en caractères normaux.", "Une ligne en italique pour l'exemple."),
            page.lines.map { it.text },
        )
        val (heading, body, italic) = page.lines
        assertEquals(20f, heading.fontSize, 0.6f)
        assertTrue(heading.bold)
        assertFalse(heading.italic)
        assertEquals(11f, body.fontSize, 0.6f)
        assertFalse(body.bold)
        assertFalse(body.italic)
        assertTrue(italic.italic)
        assertFalse(italic.bold)
        // Origin at the top left, y is the top of the line: the title is above the paragraph, 40 points higher on the page.
        assertTrue("title above body: ${heading.y} < ${body.y}", heading.y < body.y)
        assertTrue(body.y < italic.y)
        assertEquals(792f - 700f, heading.y + heading.height, 3f)
        assertEquals(72f, heading.x, 1.5f)
        assertTrue(heading.width > 80f && heading.height > 5f)
    }

    @Test
    fun aListingInAFixedWidthFontKeepsItsSpacingAndIsMeasuredFromItsFirstVisibleCharacter() {
        val courier = PDType1Font.COURIER
        // Courier at 9 points: 5.4 points a character.
        val file =
            TestPdfs.create(context, temp.newFile("code.pdf")) { document ->
                TestPdfs.page(
                    document,
                    listOf(
                        Line("Une moyenne se calcule en divisant une somme par un nombre de valeurs.", TestPdfs.body, 11f, 72f, 614f),
                        Line("Voici la fonction qui le fait, écrite en Python, avec numpy.mean en tête :", TestPdfs.body, 11f, 72f, 600f),
                        Line("def moyenne(notes):", courier, 9f, 90f, 580f),
                        // The indentation drawn as four spaces, and a comment set apart by three...
                        Line("    total = sum(notes)   # somme", courier, 9f, 90f, 569f),
                        // ...or the indentation skipped over, as most typesetters do.
                        Line("return total / len(notes)", courier, 9f, 90f + 4 * 5.4f, 558f),
                        Line("La bibliothèque numpy fait la même chose avec une seule fonction, plus rapide.", TestPdfs.body, 11f, 72f, 530f),
                        Line("Elle accepte aussi les tableaux à plusieurs dimensions et les valeurs manquantes.", TestPdfs.body, 11f, 72f, 516f),
                    ),
                )
            }
        val lines = extract(file).pages.single().lines

        assertEquals(listOf(false, false, true, true, true, false, false), lines.map { it.monospace })
        val (first, second, third) = lines.filter { it.monospace }
        assertEquals(listOf("def moyenne(notes):", "total = sum(notes)   # somme", "return total / len(notes)"), listOf(first.text, second.text, third.text))
        assertEquals(90f, first.x, 0.5f)
        assertEquals(90f + 4 * 5.4f, second.x, 0.5f)
        assertEquals(second.x, third.x, 0.5f)
        assertEquals(19 * 5.4f, first.width, 1f)

        // The same lines, given to the structurer the way the import does: one block of code, indented as on the page.
        val document = LectioParsers().structurePdf(extract(file).pages, null, null)
        assertEquals(
            listOf("def moyenne(notes):\n    total = sum(notes)   # somme\n    return total / len(notes)"),
            document.blocks.filter { it.kind == BlockKind.CODE }.map { it.text },
        )
        assertEquals(2, document.blocks.count { it.kind == BlockKind.PARAGRAPH })
    }

    /**
     * A book made from web pages draws its formulas as shapes: the text of the page has a blank where one stands, and the shapes are
     * the only trace of it. Both are noted in the one pass that reads the text.
     */
    @Test
    fun whatThePageDrawsBesideItsTextIsNotedWithTheBlanksOfItsLines() {
        val file =
            TestPdfs.create(context, temp.newFile("drawn.pdf")) { document ->
                val page = PDPage(PDRectangle.LETTER)
                document.addPage(page)
                PDPageContentStream(document, page).use { stream ->
                    for ((x, words) in listOf(72f to "La valeur", 170f to "reste positive ici.")) {
                        stream.beginText()
                        stream.setFont(TestPdfs.body, 11f)
                        stream.newLineAtOffset(x, 700f)
                        stream.showText(words)
                        stream.endText()
                    }
                    // A tinted box behind the text, then, in a state of its own, the outline of a letter in the blank of the line.
                    stream.setNonStrokingColor(0.92f)
                    stream.addRect(60f, 690f, 400f, 30f)
                    stream.fill()
                    stream.saveGraphicsState()
                    stream.setNonStrokingColor(0f, 0f, 0f)
                    stream.moveTo(140f, 700f)
                    stream.curveTo(142f, 708f, 146f, 708f, 148f, 700f)
                    stream.fill()
                    stream.restoreGraphicsState()
                    // After the state is given back the colour is the light one again: this rule is drawn with the pen, in dark red.
                    stream.setStrokingColor(0.5f, 0f, 0f)
                    stream.moveTo(72f, 600f)
                    stream.lineTo(372f, 600f)
                    stream.stroke()
                    // A path that only clips draws nothing.
                    stream.addRect(0f, 0f, 10f, 10f)
                    stream.clip()
                }
            }
        val page = extract(file).pages.single()

        val line = page.lines.single()
        assertEquals("La valeur reste positive ici.", line.text)
        val gap = line.gaps.single()
        assertEquals("La valeur".length, gap.at)
        assertTrue(gap.left > 72f + 30f && gap.left < 140f)
        assertEquals(170f, gap.right, 1f)
        // The baseline of the line, measured from its top: where the words stand.
        assertEquals(792f - 700f, line.y + line.baseline, 0.6f)

        // Three shapes, in the order they are drawn: the tinted box, the letter, the rule.
        val shapes = page.shapes
        assertEquals(3, shapes.size)
        assertFalse(shapes.crowded)
        // The tinted box is kept as what it is, a light shape: no formula is made of it, and a drawing may be.
        assertEquals(PdfShapes.BOX, shapes.kinds[0])
        assertEquals(92, shapes.tones[0].toInt())
        assertEquals(60f, shapes.x(0), 0.01f)
        assertEquals(400f, shapes.width(0), 0.01f)
        assertEquals(30f, shapes.height(0), 0.01f)
        // The letter: an outline in black ink, in the blank of the line and on its baseline.
        assertEquals(PdfShapes.PATH, shapes.kinds[1])
        assertEquals(0, shapes.tones[1].toInt())
        assertEquals(140f, shapes.x(1), 0.01f)
        assertEquals(8f, shapes.width(1), 0.01f)
        assertEquals(792f - 700f, shapes.y(1) + shapes.height(1), 0.01f)
        assertTrue(shapes.x(1) > gap.left && shapes.x(1) + shapes.width(1) < gap.right)
        // The rule: dark, straight, and without thickness. It is drawn after the state that held the black was given back.
        assertEquals(PdfShapes.BOX, shapes.kinds[2])
        assertTrue(shapes.tones[2] in 1..30)
        assertEquals(72f, shapes.x(2), 0.01f)
        assertEquals(300f, shapes.width(2), 0.01f)
        assertEquals(0f, shapes.height(2), 0.01f)
        // A white ground is nothing drawn: it is not kept (see the next test).
    }

    /**
     * A figure is, in the file, a picture or strokes drawn at its place. Each picture is noted with its box and with the number
     * under which the file keeps it, so that a logo drawn on every page is told from the figures; and only what shows of it is
     * noted, when it is drawn through a window or inside a frame.
     */
    @Test
    fun picturesAreNotedWithTheirPlaceTheirNumberAndOnlyWhatShowsOfThem() {
        val file =
            TestPdfs.create(context, temp.newFile("pictures.pdf")) { document ->
                val logo = TestPdfs.grayPicture(document)
                val figure = TestPdfs.grayPicture(document)
                val first = PDPage(PDRectangle.LETTER)
                document.addPage(first)
                PDPageContentStream(document, first).use { stream ->
                    stream.beginText()
                    stream.setFont(TestPdfs.body, 11f)
                    stream.newLineAtOffset(72f, 720f)
                    stream.showText("Une page avec deux images et un fond blanc.")
                    stream.endText()
                    // A white ground under everything: not a shape.
                    stream.setNonStrokingColor(1f)
                    stream.addRect(0f, 0f, 612f, 792f)
                    stream.fill()
                    stream.drawImage(logo, 500f, 740f, 40f, 20f)
                    // The figure, 200 by 120, shown through a window of 100 by 50.
                    stream.saveGraphicsState()
                    stream.addRect(150f, 520f, 100f, 50f)
                    stream.clip()
                    stream.drawImage(figure, 100f, 500f, 200f, 120f)
                    stream.restoreGraphicsState()
                    // The window is gone with its state: the same figure, whole.
                    stream.drawImage(figure, 100f, 300f, 200f, 120f)
                }
                // A page with no text at all: the logo again, and nothing else.
                val second = PDPage(PDRectangle.LETTER)
                document.addPage(second)
                PDPageContentStream(document, second).use { stream -> stream.drawImage(logo, 500f, 740f, 40f, 20f) }
            }
        val pages = extract(file).pages
        val shapes = pages[0].shapes
        assertEquals(3, shapes.size)
        assertTrue((0 until 3).all { shapes.kinds[it] == PdfShapes.PICTURE })
        // The logo, at the top right.
        assertEquals(500f, shapes.x(0), 0.01f)
        assertEquals(792f - 760f, shapes.y(0), 0.01f)
        assertEquals(40f, shapes.width(0), 0.01f)
        assertEquals(20f, shapes.height(0), 0.01f)
        // The figure through its window: the window, not the picture.
        assertEquals(150f, shapes.x(1), 0.01f)
        assertEquals(792f - 570f, shapes.y(1), 0.01f)
        assertEquals(100f, shapes.width(1), 0.01f)
        assertEquals(50f, shapes.height(1), 0.01f)
        // The figure whole.
        assertEquals(100f, shapes.x(2), 0.01f)
        assertEquals(792f - 420f, shapes.y(2), 0.01f)
        assertEquals(200f, shapes.width(2), 0.01f)
        assertEquals(120f, shapes.height(2), 0.01f)
        // The numbers: the two drawings of the figure are one picture, the logo another, and the logo is the same on both pages.
        val numbers = shapes.pictures
        assertEquals(3, numbers.size)
        assertTrue(numbers.all { it != 0 })
        assertEquals(numbers[1], numbers[2])
        assertTrue(numbers[0] != numbers[1])
        // The page without text keeps what it draws: it may be nothing but a figure.
        assertTrue(pages[1].lines.isEmpty())
        assertEquals(1, pages[1].shapes.size)
        assertEquals(numbers[0], pages[1].shapes.pictures.single())
        assertFalse(pages[0].shapes.coversPage(612f, 792f))
    }

    @Test
    fun theWordsOfALineHaveTheirPlaces() {
        val file =
            TestPdfs.create(context, temp.newFile("words.pdf")) { document ->
                TestPdfs.page(document, listOf(Line("Un premier paragraphe en caractères normaux.", TestPdfs.body, 11f, 72f, 660f)))
            }
        val line = extract(file).pages.single().lines.single()
        val words = line.words
        // Two edges a word, in the order of the words.
        assertEquals(2 * 6, words.size)
        assertEquals(line.x, words[0], 0.01f)
        assertEquals(line.x + line.width, words[11], 0.01f)
        for (k in 0 until 6) assertTrue(words[2 * k] < words[2 * k + 1])
        for (k in 1 until 6) assertTrue(words[2 * k] > words[2 * k - 1])
        // "paragraphe" and "caractères" are the longest words, "Un" and "en" the shortest.
        val widths = (0 until 6).map { words[2 * it + 1] - words[2 * it] }
        assertEquals(setOf(2, 4), widths.indices.sortedByDescending { widths[it] }.take(2).toSet())
        assertEquals(setOf(0, 3), widths.indices.sortedBy { widths[it] }.take(2).toSet())
    }

    @Test
    fun theInkMasksOfAScannedSheetAreNotPictures() {
        val file =
            TestPdfs.create(context, temp.newFile("masks.pdf")) { document ->
                fun mask() = TestPdfs.grayPicture(document).also { it.cosObject.setBoolean(com.tom_roush.pdfbox.cos.COSName.getPDFName("ImageMask"), true) }
                // A sheet as a scanner that parts the ink from the paper writes it: the picture of the sheet, then masks that
                // paint its text over it, and the text a machine read.
                val scanned = PDPage(PDRectangle.LETTER)
                document.addPage(scanned)
                val sheet = TestPdfs.grayPicture(document)
                val first = mask()
                val second = mask()
                PDPageContentStream(document, scanned).use { stream ->
                    stream.drawImage(sheet, 0f, 0f, 612f, 792f)
                    stream.drawImage(first, 72f, 600f, 400f, 120f)
                    stream.drawImage(second, 72f, 300f, 300f, 200f)
                    stream.beginText()
                    // Written without being painted: the text of a scan.
                    stream.setRenderingMode(com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode.NEITHER)
                    stream.setFont(TestPdfs.body, 11f)
                    stream.newLineAtOffset(72f, 700f)
                    stream.showText("Le texte de la feuille, lu par une machine.")
                    stream.endText()
                }
                // A page born digital on a picture that covers it, with a mask drawn on it: a drawing in one colour, a picture
                // like another, and text that the file prints.
                val digital = PDPage(PDRectangle.LETTER)
                document.addPage(digital)
                val ground = TestPdfs.grayPicture(document)
                val drawing = mask()
                PDPageContentStream(document, digital).use { stream ->
                    stream.drawImage(ground, 0f, 0f, 612f, 792f)
                    stream.beginText()
                    stream.setFont(TestPdfs.body, 11f)
                    stream.newLineAtOffset(72f, 700f)
                    stream.showText("Une page de texte avec un dessin au trait.")
                    stream.endText()
                    stream.drawImage(drawing, 100f, 300f, 200f, 120f)
                }
            }
        val pages = extract(file).pages
        // The scanned sheet: one picture, the sheet itself, and text that is marked as read from it.
        val shapes = pages[0].shapes
        assertEquals(1, (0 until shapes.size).count { shapes.kinds[it] == PdfShapes.PICTURE })
        assertTrue(shapes.coversPage(612f, 792f))
        assertEquals(1, shapes.pictures.size)
        assertTrue(pages[0].lines.single().hidden)
        // The other page keeps its drawing, and its text is its own.
        val drawn = pages[1].shapes
        assertEquals(2, drawn.size)
        assertTrue((0 until 2).all { drawn.kinds[it] == PdfShapes.PICTURE })
        assertEquals(200f, drawn.width(1), 0.01f)
        assertFalse(pages[1].lines.single().hidden)
    }

    @Test
    fun aLineThatIsOnlyASoftHyphenDoesNotLoseThePage() {
        val file =
            TestPdfs.create(context, temp.newFile("soft.pdf")) { document ->
                TestPdfs.page(
                    document,
                    listOf(
                        Line("Une ligne de texte avant le trait.", TestPdfs.body, 11f, 72f, 700f),
                        Line(SOFT_HYPHEN, TestPdfs.body, 11f, 72f, 660f),
                        Line("Une ligne de texte après le trait.", TestPdfs.body, 11f, 72f, 620f),
                    ),
                )
            }
        val lines = extract(file).pages.single().lines
        assertTrue(lines.any { it.text.startsWith("Une ligne de texte avant") })
        assertTrue(lines.any { it.text.startsWith("Une ligne de texte après") })
    }

    @Test
    fun aDrawingPlacedInAFrameShowsOnlyWhatTheFrameLetsThrough() {
        val file =
            TestPdfs.create(context, temp.newFile("form.pdf")) { document ->
                val page = PDPage(PDRectangle.LETTER)
                document.addPage(page)
                // A drawing kept as an object of its own, 200 by 200, of which its frame shows a corner of 50 by 50.
                val form = com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject(document)
                form.bBox = PDRectangle(0f, 0f, 50f, 50f)
                form.resources = com.tom_roush.pdfbox.pdmodel.PDResources()
                form.stream.createOutputStream().use { it.write("0 0 0 rg 0 0 200 200 re f".toByteArray()) }
                PDPageContentStream(document, page).use { stream ->
                    stream.beginText()
                    stream.setFont(TestPdfs.body, 11f)
                    stream.newLineAtOffset(72f, 720f)
                    stream.showText("Un dessin dans son cadre.")
                    stream.endText()
                    stream.saveGraphicsState()
                    stream.transform(Matrix.getTranslateInstance(100f, 400f))
                    stream.drawForm(form)
                    stream.restoreGraphicsState()
                    // After the drawing, the page is whole again.
                    stream.setNonStrokingColor(0f)
                    stream.addRect(300f, 300f, 200f, 200f)
                    stream.fill()
                }
            }
        val shapes = extract(file).pages.single().shapes
        assertEquals(2, shapes.size)
        assertEquals(100f, shapes.x(0), 0.01f)
        assertEquals(792f - 450f, shapes.y(0), 0.01f)
        assertEquals(50f, shapes.width(0), 0.01f)
        assertEquals(50f, shapes.height(0), 0.01f)
        assertEquals(300f, shapes.x(1), 0.01f)
        assertEquals(200f, shapes.width(1), 0.01f)
        assertEquals(200f, shapes.height(1), 0.01f)
    }

    @Test
    fun aPageOfThousandsOfStrokesIsCrowdedAndStillSaysWhereItDraws() {
        val file =
            TestPdfs.create(context, temp.newFile("crowded.pdf")) { document ->
                val page = PDPage(PDRectangle.LETTER)
                document.addPage(page)
                PDPageContentStream(document, page).use { stream ->
                    stream.beginText()
                    stream.setFont(TestPdfs.body, 11f)
                    stream.newLineAtOffset(72f, 740f)
                    stream.showText("Une carte de milliers de points.")
                    stream.endText()
                    stream.setNonStrokingColor(0f)
                    // 6 200 dots in a block from (100, 100) to (500, 500).
                    for (i in 0 until 6200) {
                        stream.addRect(100f + (i % 100) * 4f, 100f + (i / 100) * 6.45f, 2f, 2f)
                        stream.fill()
                    }
                }
            }
        val shapes = extract(file).pages.single().shapes
        assertTrue(shapes.crowded)
        // The first 6 000 are kept one by one; the rest come as one box, which says where the drawing goes on.
        assertEquals(6001, shapes.size)
        val last = shapes.size - 1
        assertEquals(100f, shapes.x(last), 0.01f)
        assertEquals(398f, shapes.width(last), 0.01f)
        assertTrue(shapes.tones[last] > 62)
        assertTrue(shapes.y(last) + shapes.height(last) <= 792f - 100f - 59f * 6.45f + 0.5f)
    }

    @Test
    fun aPageOfTextAloneHasNoShapesAndItsLinesNoBlanks() {
        val file = TestPdfs.article(context, temp.newFile("plain.pdf"))
        val page = extract(file).pages.first()
        assertEquals(0, page.shapes.size)
        assertTrue(page.lines.all { it.gaps.isEmpty() })
    }

    @Test
    fun columnsKeepTheOrderOfTheContentStream() {
        val file =
            TestPdfs.create(context, temp.newFile("columns.pdf")) { document ->
                TestPdfs.page(
                    document,
                    listOf(
                        Line("Gauche un", TestPdfs.body, 11f, 72f, 700f),
                        Line("Gauche deux", TestPdfs.body, 11f, 72f, 680f),
                        Line("Gauche trois", TestPdfs.body, 11f, 72f, 660f),
                        Line("Droite un", TestPdfs.body, 11f, 320f, 700f),
                        Line("Droite deux", TestPdfs.body, 11f, 320f, 680f),
                        Line("Droite trois", TestPdfs.body, 11f, 320f, 660f),
                    ),
                )
            }
        val lines = extract(file).pages.single().lines
        assertEquals(
            listOf("Gauche un", "Gauche deux", "Gauche trois", "Droite un", "Droite deux", "Droite trois"),
            lines.map { it.text },
        )
        assertTrue(lines[3].x > lines[0].x + 100f)
    }

    @Test
    fun textRunningUpTheMarginIsLeftOut() {
        val file =
            TestPdfs.create(context, temp.newFile("stamp.pdf")) { document ->
                val page = TestPdfs.page(document, listOf(Line("Texte normal de la page.", TestPdfs.body, 11f, 72f, 700f)))
                PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND, true).use { stream ->
                    stream.beginText()
                    stream.setFont(TestPdfs.body, 9f)
                    stream.setTextMatrix(Matrix.getRotateInstance(Math.PI / 2, 30f, 300f))
                    stream.showText("Filigrane vertical sur la marge")
                    stream.endText()
                }
            }
        assertEquals(listOf("Texte normal de la page."), extract(file).pages.single().lines.map { it.text })
    }

    @Test
    fun progressIsReportedPageByPage() {
        val file = TestPdfs.article(context, temp.newFile("five.pdf"), pages = 5)
        val seen = ArrayList<Int>()
        val result = extract(file, seen = seen)
        assertEquals(listOf(1, 2, 3, 4, 5), seen)
        assertEquals(listOf(1, 2, 3, 4, 5), result.pages.map { it.number })
        assertTrue(result.pages[4].lines.first().text.contains("Chapitre 5"))
    }

    @Test
    fun theNumberOfPagesIsCapped() {
        val file = TestPdfs.article(context, temp.newFile("eight.pdf"), pages = 8)
        val result = extract(file, maxPages = 5)
        assertEquals(5, result.pages.size)
        assertEquals(8, result.pageCount)
        assertTrue(result.truncated)
    }

    @Test
    fun theOutlineIsReadWithLevelsPagesAndOffsetsFromTheTop() {
        val file =
            TestPdfs.create(context, temp.newFile("outline.pdf")) { document ->
                val pages = (1..6).map { TestPdfs.page(document, listOf(Line("Page $it", TestPdfs.body, 11f, 72f, 700f))) }
                val outline = TestPdfs.outlineOf(document)
                val part = TestPdfs.bookmark("Partie 1", TestPdfs.destination(pages[0], null))
                val chapterA = TestPdfs.bookmark("Chapitre A", TestPdfs.destination(pages[1], 650))
                val chapterB = TestPdfs.bookmarkByAction("Chapitre   B", TestPdfs.destination(pages[3], 500))
                val annex = TestPdfs.bookmark("Annexes", TestPdfs.destination(pages[5], null))
                outline.addLast(part)
                part.addLast(chapterA)
                part.addLast(chapterB)
                outline.addLast(annex)
            }
        val outline = extract(file).outline
        assertEquals(listOf("Partie 1", "Chapitre A", "Chapitre B", "Annexes"), outline.map { it.title })
        assertEquals(listOf(1, 2, 2, 1), outline.map { it.level })
        assertEquals(listOf(1, 2, 4, 6), outline.map { it.page })
        assertNull(outline[0].top)
        assertEquals(792f - 650f, outline[1].top ?: -1f, 0.5f)
        assertEquals(792f - 500f, outline[2].top ?: -1f, 0.5f)
        assertNull(outline[3].top)
    }

    @Test
    fun bookmarksThatPointNowhereAreSkippedAndAMissingOutlineIsEmpty() {
        val plain = TestPdfs.article(context, temp.newFile("plain.pdf"), pages = 2)
        assertTrue(extract(plain).outline.isEmpty())

        val file =
            TestPdfs.create(context, temp.newFile("broken-outline.pdf")) { document ->
                val page = TestPdfs.page(document, listOf(Line("Une page", TestPdfs.body, 11f, 72f, 700f)))
                val outline = TestPdfs.outlineOf(document)
                outline.addLast(com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem().also { it.title = "Sans destination" })
                outline.addLast(TestPdfs.bookmark("Avec destination", TestPdfs.destination(page, null)))
            }
        assertEquals(listOf("Avec destination"), extract(file).outline.map { it.title })
    }

    @Test
    fun aBigBookIsReadQuicklyWithItsOutline() {
        val chapters = 65
        val pagesInBook = 650
        val file =
            TestPdfs.create(context, temp.newFile("book.pdf")) { document ->
                val outline = TestPdfs.outlineOf(document)
                var chapter: com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem? = null
                for (number in 1..pagesInBook) {
                    val lines = ArrayList<Line>()
                    lines.add(Line("Page $number du manuel", TestPdfs.bold, 16f, 72f, 720f))
                    for (row in 0 until 8) lines.add(Line("Ligne $row de la page $number avec un peu de texte courant.", TestPdfs.body, 11f, 72f, 690f - row * 15f))
                    val page = TestPdfs.page(document, lines)
                    if ((number - 1) % 10 == 0) {
                        val item = TestPdfs.bookmark("Chapitre ${(number - 1) / 10 + 1}", TestPdfs.destination(page, 720))
                        outline.addLast(item)
                        chapter = item
                    } else if (number % 5 == 0) {
                        chapter?.addLast(TestPdfs.bookmark("Section $number", TestPdfs.destination(page, 700)))
                    }
                }
            }
        val seen = ArrayList<Int>()
        val started = System.nanoTime()
        val result = extract(file, seen = seen)
        val seconds = (System.nanoTime() - started) / 1e9
        println("PDF of $pagesInBook pages: ${"%.1f".format(seconds)} s, ${result.outline.size} bookmarks, file ${file.length() / 1024} KB")

        assertEquals(pagesInBook, result.pages.size)
        assertEquals((1..pagesInBook).toList(), seen)
        assertFalse(result.truncated)
        assertEquals(9, result.pages[0].lines.size)
        assertTrue(result.pages[649].lines.first().text.contains("Page 650"))
        assertEquals(chapters, result.outline.count { it.level == 1 })
        // 65 chapters, and a section on every fifth page (none of which opens a chapter).
        assertEquals(chapters + pagesInBook / 5, result.outline.size)
        assertEquals(pagesInBook / 5, result.outline.count { it.level == 2 })
        assertTrue(result.outline.all { it.page in 1..pagesInBook })
        assertEquals(1, result.outline.first().page)
        assertEquals(641, result.outline.last { it.level == 1 }.page)
        assertTrue("took $seconds s", seconds < 90)
    }

    @Test
    fun scansAreToldFromTextPagesAndBlankPages() {
        val file =
            TestPdfs.create(context, temp.newFile("mixed.pdf")) { document ->
                TestPdfs.page(document, listOf(Line("Une page de texte courant avec de quoi lire.", TestPdfs.body, 11f, 72f, 700f)))
                TestPdfs.page(document, emptyList(), picture = true)
                TestPdfs.page(document, emptyList())
                TestPdfs.page(document, listOf(Line("Une figure accompagnée d'une légende assez longue.", TestPdfs.body, 11f, 72f, 700f)), picture = true)
            }
        val result = extract(file)
        assertEquals(listOf(2), result.scanPages)
        assertEquals(4, result.pages.size)
        assertTrue(result.pages[1].lines.isEmpty())
    }

    @Test
    fun theDocumentInformationIsReported() {
        val file =
            TestPdfs.create(context, temp.newFile("info.pdf")) { document ->
                TestPdfs.page(document, listOf(Line("Texte", TestPdfs.body, 11f, 72f, 700f)))
                document.documentInformation.title = "L'attention en classe"
                document.documentInformation.author = "Camille Martin"
                document.documentCatalog.language = "fr-FR"
            }
        val result = extract(file)
        assertEquals("L'attention en classe", result.title)
        assertEquals("Camille Martin", result.author)
        assertEquals("fr-FR", result.language)
    }

    @Test
    fun aPasswordProtectedFileIsRefused() {
        val file = TestPdfs.withPassword(context, temp.newFile("secret.pdf"), userPassword = "secret", ownerPassword = "owner")
        assertEquals(ImportError.PASSWORD_PROTECTED, failure(file).error)
    }

    @Test
    fun aFileWhoseOwnerForbidsExtractingTheTextIsNotForced() {
        val locked = AccessPermission().also {
            it.setCanExtractContent(false)
            it.setCanExtractForAccessibility(false)
        }
        val file = TestPdfs.withPassword(context, temp.newFile("locked.pdf"), userPassword = "", ownerPassword = "owner", permission = locked)
        assertEquals(ImportError.DRM_PROTECTED, failure(file).error)
    }

    @Test
    fun aFileThatAllowsReadingAloudIsRead() {
        val accessible = AccessPermission().also {
            it.setCanExtractContent(false)
            it.setCanExtractForAccessibility(true)
        }
        val file = TestPdfs.withPassword(context, temp.newFile("accessible.pdf"), userPassword = "", ownerPassword = "owner", permission = accessible)
        assertEquals("Texte confidentiel de la page un.", extract(file).pages.single().lines.single().text)
    }

    @Test
    fun aFileThatIsNotAPdfIsCorrupted() {
        val file = temp.newFile("broken.pdf").also { it.writeText("%PDF-1.4\nthis is not really a document\n%%EOF") }
        assertEquals(ImportError.CORRUPTED, failure(file).error)
    }
}
