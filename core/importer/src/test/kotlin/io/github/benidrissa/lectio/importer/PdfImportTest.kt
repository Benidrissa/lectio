package io.github.benidrissa.lectio.importer

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.ImportStage
import io.github.benidrissa.lectio.model.ImportWarning
import io.github.benidrissa.lectio.model.PageClip
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfShapes
import io.github.benidrissa.lectio.model.PdfTextLine
import io.github.benidrissa.lectio.model.SourceKind
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PdfImportTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @get:Rule
    val temp = TemporaryFolder()

    private fun uri(file: File): String = Uri.fromFile(file).toString()

    private val recognised = { page: Int ->
        listOf(
            OcrLine("Texte reconnu de la page $page", 100, 200, 500, 240, 90f),
            OcrLine("Seconde ligne reconnue ici", 100, 260, 520, 300, 88f),
        )
    }

    /** A document whose pages are, in order, text ("t") or scans ("s"). */
    private fun mixed(pattern: String): File =
        TestPdfs.create(context, temp.newFile("mixed-$pattern.pdf")) { document ->
            for ((index, kind) in pattern.withIndex()) {
                if (kind == 't') {
                    TestPdfs.page(document, listOf(Line("Page de texte numéro ${index + 1} avec assez de caractères.", TestPdfs.body, 11f, 72f, 700f)))
                } else {
                    TestPdfs.page(document, emptyList(), picture = true)
                }
            }
        }

    @Test
    fun aTextPdfKeepsItsLinesItsOutlineAndItsCover() {
        val file =
            TestPdfs.create(context, temp.newFile("book.pdf")) { document ->
                val first = TestPdfs.page(document, listOf(Line("Chapitre 1", TestPdfs.bold, 20f, 72f, 700f), Line("Un texte courant sur la première page.", TestPdfs.body, 11f, 72f, 670f)))
                val second = TestPdfs.page(document, listOf(Line("Chapitre 2", TestPdfs.bold, 20f, 72f, 700f), Line("Un texte courant sur la seconde page.", TestPdfs.body, 11f, 72f, 670f)))
                val outline = TestPdfs.outlineOf(document)
                outline.addLast(TestPdfs.bookmark("Chapitre 1", TestPdfs.destination(first, 700)))
                outline.addLast(TestPdfs.bookmark("Chapitre 2", TestPdfs.destination(second, null)))
                document.documentInformation.title = "Un manuel de lecture"
                document.documentInformation.author = "Camille Martin"
                document.documentCatalog.language = "fr"
            }
        val harness = Harness(context)
        val events = harness.run(harness.importer.importUri(uri(file)))

        val info = events.done()
        assertEquals(DocFormat.PDF, info.format)
        assertEquals("Un manuel de lecture", info.title)
        assertEquals("Camille Martin", info.author)
        assertEquals("fr", info.language)
        assertEquals(2, info.pageCount)
        assertTrue(info.warnings.isEmpty())

        val call = harness.parsers.pdfCalls.single()
        assertEquals(listOf(1, 2), call.pages.map { it.number })
        assertEquals(listOf("Chapitre 1", "Un texte courant sur la première page."), call.pages[0].lines.map { it.text })
        assertTrue(call.pages[0].lines[0].bold)
        assertEquals("Un manuel de lecture", call.title)
        assertEquals(listOf("Chapitre 1", "Chapitre 2"), call.outline.map { it.title })
        assertEquals(listOf(1, 2), call.outline.map { it.page })

        val added = harness.documents.added.single()
        assertEquals("cover.jpg", added.cover)
        assertEquals(listOf(listOf("cover.jpg")), harness.documents.imageNames.toList())
        assertEquals("original.pdf", harness.documents.originalNames.single())
        assertEquals(1, harness.raster.rendered.size)
        // About 600 pixels wide: one point becomes just under one pixel for a letter page.
        assertEquals(600f / 612f, harness.raster.scales.single(), 0.01f)
        assertTrue(harness.leftovers().isEmpty())
        assertTrue(file.isFile)
    }

    @Test
    fun theCoverIsTheFirstPageThatIsNotBlank() {
        val file = TestPdfs.article(context, temp.newFile("a.pdf"), pages = 2)
        // A book that opens on two empty pages: the third is the one to show.
        val raster = FakeRaster(pages = 8, blank = setOf(0, 1))
        val harness = Harness(context, raster = raster)
        harness.run(harness.importer.importUri(uri(file))).done()
        assertEquals("cover.jpg", harness.documents.added.single().cover)
        assertEquals("the pages are drawn in order, and no further than the first printed one", listOf(0, 1, 2), raster.rendered.toList())
    }

    @Test
    fun aBookWhoseFirstPagesAreAllBlankKeepsItsFirstPageAsCover() {
        val file = TestPdfs.article(context, temp.newFile("a.pdf"), pages = 2)
        val raster = FakeRaster(pages = 40, blank = (0 until 40).toSet())
        val harness = Harness(context, raster = raster)
        harness.run(harness.importer.importUri(uri(file))).done()
        assertEquals("cover.jpg", harness.documents.added.single().cover)
        assertEquals("only the first five pages are looked at", listOf(0, 1, 2, 3, 4), raster.rendered.toList())
    }

    @Test
    fun aPageThatCannotBeDrawnAfterABlankFirstPageLeavesTheFirstPageAsCover() {
        val file = TestPdfs.article(context, temp.newFile("a.pdf"), pages = 2)
        // The book opens on an empty page, and its second page is damaged: the first page is a cover all the same.
        val raster = FakeRaster(pages = 8, blank = setOf(0), broken = setOf(1))
        val harness = Harness(context, raster = raster)
        harness.run(harness.importer.importUri(uri(file))).done()
        assertEquals("cover.jpg", harness.documents.added.single().cover)
        assertEquals(listOf(0, 1), raster.rendered.toList())

        // A first page that cannot be drawn is still no cover, and no failure of the import.
        val second = Harness(context, raster = FakeRaster(pages = 8, broken = setOf(0)))
        second.run(second.importer.importUri(uri(TestPdfs.article(context, temp.newFile("b.pdf"), pages = 2)))).done()
        assertNull(second.documents.added.single().cover)
    }

    @Test
    fun aPdfThatCannotBeDrawnStillImportsWithoutACover() {
        val file = TestPdfs.article(context, temp.newFile("a.pdf"), pages = 1)
        val harness = Harness(context, raster = FakeRaster(failOpen = true))
        harness.run(harness.importer.importUri(uri(file))).done()
        assertNull(harness.documents.added.single().cover)
    }

    @Test
    fun aJunkTitleInTheMetadataIsNotUsed() {
        val file =
            TestPdfs.create(context, temp.newFile("junk.pdf")) { document ->
                TestPdfs.page(document, listOf(Line("Le vrai titre", TestPdfs.bold, 20f, 72f, 700f), Line("Du texte courant pour la page.", TestPdfs.body, 11f, 72f, 670f)))
                document.documentInformation.title = "Microsoft Word - brouillon.docx"
            }
        val harness = Harness(context)
        val info = harness.run(harness.importer.importUri(uri(file))).done()
        assertNull(harness.parsers.pdfCalls.single().title)
        // With no title from the file or the parser, the name of the file is used.
        assertEquals("Junk", info.title)
    }

    @Test
    fun aPasswordProtectedPdfIsRefused() {
        val file = TestPdfs.withPassword(context, temp.newFile("secret.pdf"), userPassword = "secret", ownerPassword = "owner")
        val harness = Harness(context)
        assertEquals(ImportError.PASSWORD_PROTECTED, harness.run(harness.importer.importUri(uri(file))).failed().error)
        assertTrue(harness.documents.added.isEmpty())
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun aDamagedPdfIsCorrupted() {
        val file = temp.newFile("damaged.pdf").also { it.writeText("%PDF-1.4\nnothing that a reader could use\n") }
        val harness = Harness(context)
        assertEquals(ImportError.CORRUPTED, harness.run(harness.importer.importUri(uri(file))).failed().error)
        assertTrue(harness.leftovers().isEmpty())
    }

    // --- Scans ---------------------------------------------------------------------------------------------------------------------

    @Test
    fun aScannedPdfIsReadByOcr() {
        val file = TestPdfs.scan(context, temp.newFile("scan.pdf"), pages = 4)
        val ocr = FakeOcr(recognised)
        val raster = FakeRaster(pages = 4)
        val harness = Harness(context, parsers = FakeParsers(), raster = raster, ocr = ocr)
        val events = harness.run(harness.importer.importUri(uri(file)))

        val info = events.done()
        assertEquals(DocFormat.PDF_SCANNED, info.format)
        assertTrue(info.warnings.contains(ImportWarning.OCR_USED))
        assertFalse(info.warnings.contains(ImportWarning.OCR_LOW_QUALITY))
        assertFalse(info.warnings.contains(ImportWarning.TRUNCATED))
        assertEquals(1, ocr.created)
        assertEquals("the engine is closed", 1, ocr.closed)
        assertEquals(listOf(1, 2, 3, 4), ocr.recognized.toList())
        // Pages are drawn at 300 dpi, but never beyond 2600 pixels on the longest side: 2600 / 792 for a letter page.
        assertEquals(2600f / 792f, raster.scales.first(), 0.01f)

        val pages = harness.parsers.pdfCalls.single().pages
        assertEquals(4, pages.size)
        val factor = 612f / (612 * raster.scales.first()).roundToInt()
        val (first, second) = pages[0].lines
        assertEquals("Texte reconnu de la page 1", first.text)
        assertEquals(100f * factor, first.x, 0.01f)
        assertEquals(200f * factor, first.y, 0.01f)
        assertEquals(400f * factor, first.width, 0.01f)
        assertEquals(40f * factor, first.height, 0.01f)
        assertEquals(612f, pages[0].width, 0.01f)
        assertEquals(792f, pages[0].height, 0.01f)
        // Lines of the same height get the same size of type, which comes from that height.
        assertEquals(first.fontSize, second.fontSize, 0.001f)
        assertEquals(40f * factor / 0.95f, first.fontSize, 0.6f)
        assertFalse(first.bold || first.italic)

        val stages = events.workingStages()
        assertTrue(stages.containsAll(listOf(ImportStage.EXTRACTING_TEXT, ImportStage.OCR, ImportStage.ANALYZING, ImportStage.SAVING)))
        val ocrProgress = events.filterIsInstance<ImportProgress.Working>().filter { it.stage == ImportStage.OCR }.mapNotNull { it.fraction }
        assertEquals(1f, ocrProgress.last(), 0.001f)
        assertTrue(ocrProgress.zipWithNext().all { (a, b) -> a <= b })
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun aLowConfidenceBringsAWarning() {
        val file = TestPdfs.scan(context, temp.newFile("blurred.pdf"), pages = 3)
        val blurred = fakeOcr { page -> listOf(OcrLine("Texte flou de la page $page", 100, 200, 500, 240, 55f), OcrLine("Autre ligne floue", 100, 260, 520, 300, 60f)) }
        val harness = Harness(context, raster = FakeRaster(pages = 3), ocr = blurred)
        val info = harness.run(harness.importer.importUri(uri(file))).done()
        assertEquals(DocFormat.PDF_SCANNED, info.format)
        assertTrue(info.warnings.containsAll(listOf(ImportWarning.OCR_USED, ImportWarning.OCR_LOW_QUALITY)))
    }

    @Test
    fun theWarningIsForConfidenceBelowSeventy() {
        val file = TestPdfs.scan(context, temp.newFile("limit.pdf"), pages = 2)
        val limit = fakeOcr { page -> listOf(OcrLine("Texte à la limite page $page", 100, 200, 500, 240, 70f)) }
        val harness = Harness(context, raster = FakeRaster(pages = 2), ocr = limit)
        assertFalse(harness.run(harness.importer.importUri(uri(file))).done().warnings.contains(ImportWarning.OCR_LOW_QUALITY))
    }

    @Test
    fun marksTheEngineFindsInTheMarginsAreNotText() {
        val file = TestPdfs.scan(context, temp.newFile("marks.pdf"), pages = 2)
        val marks =
            fakeOcr { page ->
                listOf(
                    OcrLine("|", 10, 10, 14, 700, 80f),
                    OcrLine("~ ,", 20, 30, 60, 60, 90f),
                    OcrLine("ab", 5, 90, 30, 110, 12f),
                    OcrLine("Une vraie ligne de la page $page", 100, 200, 500, 240, 85f),
                )
            }
        val harness = Harness(context, raster = FakeRaster(pages = 2), ocr = marks)
        harness.run(harness.importer.importUri(uri(file))).done()
        assertEquals(listOf("Une vraie ligne de la page 1"), harness.parsers.pdfCalls.single().pages[0].lines.map { it.text })
    }

    @Test
    fun aTextPdfWithAFewScannedPagesHasThemReadTooAndStaysADocumentOfText() {
        val file = mixed("tttttttsts")
        val ocr = FakeOcr(recognised)
        val raster = FakeRaster(pages = 10)
        val harness = Harness(context, raster = raster, ocr = ocr)
        val info = harness.run(harness.importer.importUri(uri(file))).done()
        assertEquals(DocFormat.PDF, info.format)
        assertTrue(info.warnings.contains(ImportWarning.OCR_USED))
        assertFalse(info.warnings.contains(ImportWarning.OCR_LOW_QUALITY))
        assertEquals(1, ocr.created)
        assertEquals("the engine is closed", 1, ocr.closed)
        // Only the two scanned pages (8 and 10) are drawn for recognition, then page 1 for the cover.
        assertEquals(listOf(7, 9, 0), raster.rendered.toList())
        val pages = harness.parsers.pdfCalls.single().pages
        assertEquals(10, pages.size)
        assertEquals("Page de texte numéro 1 avec assez de caractères.", pages[0].lines.single().text)
        assertEquals("Texte reconnu de la page 1", pages[7].lines[0].text)
        assertEquals("Page de texte numéro 9 avec assez de caractères.", pages[8].lines.single().text)
        assertEquals("Texte reconnu de la page 2", pages[9].lines[0].text)
        // What the engine read is of a piece with the rest: its lines take the size of the text of the other pages, 11 points
        // here, whatever the height of their boxes says (about 13).
        assertEquals(11f, pages[0].lines.single().fontSize, 0.3f)
        assertTrue(pages[7].lines.all { it.fontSize == 11f })
        assertTrue(pages[9].lines.all { it.fontSize == 11f })
    }

    @Test
    fun aFewDoubtfulPagesInADocumentOfTextDoNotMakeItsTextDoubtful() {
        val file = mixed("tttttttttsttttttt")
        val blurred = fakeOcr { page -> listOf(OcrLine("Texte flou de la page $page", 100, 200, 500, 240, 40f)) }
        val harness = Harness(context, raster = FakeRaster(pages = 17), ocr = blurred)
        val info = harness.run(harness.importer.importUri(uri(file))).done()
        assertTrue(info.warnings.contains(ImportWarning.OCR_USED))
        assertFalse(info.warnings.contains(ImportWarning.OCR_LOW_QUALITY))
    }

    @Test
    fun withoutTheEngineAFewScannedPagesDoNotStopTheImportAndStayPictures() {
        val file = mixed("tttttttsts")
        val harness = Harness(context, raster = FakeRaster(pages = 10))
        val info = harness.run(harness.importer.importUri(uri(file))).done()
        assertEquals(DocFormat.PDF, info.format)
        assertFalse(info.warnings.contains(ImportWarning.OCR_USED))
        val pages = harness.parsers.pdfCalls.single().pages
        assertEquals(10, pages.size)
        // The scanned page has no text, and still says what it draws: that is what lets it be shown as a picture.
        assertTrue(pages[7].lines.isEmpty())
        assertEquals(1, pages[7].shapes.size)
        assertEquals(PdfShapes.PICTURE, pages[7].shapes.kinds[0])
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun aRendererThatCannotOpenThePdfDoesNotStopADocumentOfTextEither() {
        val file = mixed("tttttttsts")
        val ocr = FakeOcr(recognised)
        val harness = Harness(context, raster = FakeRaster(pages = 10, failOpen = true), ocr = ocr)
        val info = harness.run(harness.importer.importUri(uri(file))).done()
        assertEquals(DocFormat.PDF, info.format)
        assertFalse(info.warnings.contains(ImportWarning.OCR_USED))
        assertEquals("the engine is closed", 1, ocr.closed)
        assertTrue(ocr.recognized.isEmpty())
    }

    @Test
    fun aLineReadAcrossTwoColumnsIsCutAtTheBlankAndTheWideBlanksOfALineAreNoted() {
        val file = TestPdfs.scan(context, temp.newFile("columns.pdf"), pages = 2)
        // The engine gave "Total 42", printed far to the right, on one line with the sentence beside it, and where the words stand.
        val columns =
            fakeOcr { _ ->
                listOf(
                    OcrLine("Une ligne du texte Total 42", 100, 200, 1500, 240, 90f, intArrayOf(100, 180, 200, 300, 320, 380, 400, 520, 1200, 1320, 1340, 1500)),
                    OcrLine("Des mots un peu espacés ici", 100, 260, 700, 300, 90f, intArrayOf(100, 180, 200, 300, 340, 380, 400, 470, 490, 620, 640, 700)),
                    // Places that do not match the words say nothing: the line is taken whole.
                    OcrLine("Une ligne sans places sûres", 100, 320, 700, 360, 90f, intArrayOf(100, 180, 900, 1000)),
                )
            }
        val raster = FakeRaster(pages = 2)
        val harness = Harness(context, raster = raster, ocr = columns)
        harness.run(harness.importer.importUri(uri(file))).done()
        val factor = 612f / (612 * raster.scales.first()).roundToInt()
        val lines = harness.parsers.pdfCalls.single().pages[0].lines
        assertEquals(listOf("Une ligne du texte", "Total 42", "Des mots un peu espacés ici", "Une ligne sans places sûres"), lines.map { it.text })
        // Each piece has the box of its own words, on the line they share.
        assertEquals(100f * factor, lines[0].x, 0.01f)
        assertEquals(420f * factor, lines[0].width, 0.01f)
        assertEquals(1200f * factor, lines[1].x, 0.01f)
        assertEquals(300f * factor, lines[1].width, 0.01f)
        assertEquals(lines[0].y, lines[1].y, 0.001f)
        assertTrue(lines[0].gaps.isEmpty() && lines[1].gaps.isEmpty())
        // A blank wider than a space between words, and not wide enough to part two columns, is noted where the text goes on.
        val gap = lines[2].gaps.single()
        assertEquals("Des mots ".length, gap.at)
        assertEquals(300f * factor, gap.left, 0.01f)
        assertEquals(340f * factor, gap.right, 0.01f)
        assertEquals(100f * factor, lines[3].x, 0.01f)
        assertEquals(600f * factor, lines[3].width, 0.01f)
        assertTrue(lines[3].gaps.isEmpty())
    }

    @Test
    fun aScannedPageIsLookedAtForWhatItPrintsBesidesItsText() {
        val file = TestPdfs.scan(context, temp.newFile("figures.pdf"), pages = 2)
        val parsers = FakeParsers()
        // The picture of the page shows a plot under its text: one more picture on the page.
        parsers.pictures = { page, _, _, _ ->
            val old = page.shapes
            PdfPage(page.number, page.width, page.height, page.lines, PdfShapes(old.boxes + floatArrayOf(100f, 300f, 200f, 150f), old.tones + byteArrayOf(100), old.kinds + byteArrayOf(PdfShapes.PICTURE)))
        }
        val raster = FakeRaster(pages = 2)
        val harness = Harness(context, parsers = parsers, raster = raster, ocr = FakeOcr(recognised))
        harness.run(harness.importer.importUri(uri(file))).done()

        // Each page is looked at once, from the picture drawn for the recognition, reduced to two pixels a point.
        assertEquals(listOf(0, 1, 0), raster.rendered.toList())
        assertEquals(2, parsers.pictureCalls.size)
        val call = parsers.pictureCalls[0]
        assertTrue("width ${call.width}", call.width in 1223..1224)
        assertEquals(call.width * call.height, call.pixels)
        // What is looked at is the page with the text just read and the one picture it is.
        assertEquals(listOf("Texte reconnu de la page 1", "Seconde ligne reconnue ici"), call.page.lines.map { it.text })
        assertTrue(call.page.shapes.coversPage(612f, 792f))

        val page = parsers.pdfCalls.single().pages[0]
        assertEquals(2, page.shapes.size)
        assertTrue(page.shapes.coversPage(612f, 792f))
        assertEquals(100f, page.shapes.x(1), 0.01f)
        assertEquals(150f, page.shapes.height(1), 0.01f)
        assertEquals("Texte reconnu de la page 1", page.lines[0].text)
    }

    @Test
    fun aPageOfTextThatIsAPictureOfItselfIsDrawnAndLookedAtToo() {
        // A scanned book that came with a layer of text: every page has its text and one picture that covers it.
        val file =
            TestPdfs.create(context, temp.newFile("layered.pdf")) { document ->
                TestPdfs.page(document, listOf(Line("Une page numérisée avec sa couche de texte bien lisible.", TestPdfs.body, 11f, 72f, 700f)), wholePage = true)
                TestPdfs.page(document, listOf(Line("Une page née numérique, sans image de la page entière.", TestPdfs.body, 11f, 72f, 700f)), picture = true)
                TestPdfs.page(document, listOf(Line("Une autre page numérisée avec sa couche de texte.", TestPdfs.body, 11f, 72f, 700f)), wholePage = true)
            }
        val parsers = FakeParsers()
        val raster = FakeRaster(pages = 3)
        val ocr = FakeOcr(recognised)
        val harness = Harness(context, parsers = parsers, raster = raster, ocr = ocr)
        val info = harness.run(harness.importer.importUri(uri(file))).done()

        assertEquals(DocFormat.PDF, info.format)
        assertEquals("no page needs the engine", 0, ocr.created)
        // Pages 1 and 3 are drawn two pixels a point (what laying a page out from its picture takes); page 2 says by itself what
        // it draws. Then the cover.
        assertEquals(listOf(0, 2, 0), raster.rendered.toList())
        assertEquals(2f, raster.scales[0], 0.001f)
        assertEquals(listOf(1, 3), parsers.pictureCalls.map { it.page.number })
        assertTrue(parsers.pictureCalls.all { it.width in 1223..1224 && it.page.lines.size == 1 })
        // The words of the lines come with their places: laying the page out needs them.
        assertTrue(parsers.pictureCalls.all { call -> call.page.lines.single().let { it.words.size == 2 * it.text.split(' ').size } })
        assertEquals(3, parsers.pdfCalls.single().pages.size)
    }

    @Test
    fun aPageLaidOutFromItsPictureKeepsThatLayout() {
        // A book with its layer of text: page 1 comes back laid out from its picture, page 2 with that layout set aside.
        val file =
            TestPdfs.create(context, temp.newFile("laid.pdf")) { document ->
                TestPdfs.page(document, listOf(Line("Une page numérisée avec sa couche de texte bien lisible.", TestPdfs.body, 11f, 72f, 700f)), wholePage = true)
                TestPdfs.page(document, listOf(Line("Une autre page numérisée avec sa couche de texte.", TestPdfs.body, 11f, 72f, 700f)), wholePage = true)
            }
        val piece = PageClip(1, 72f, 80f, 200f, 30f, 10f)
        val again = listOf(PdfTextLine("\uFFFC", 72f, 80f, 200f, 30f, 10f, clips = listOf(piece), opens = true, apart = true))
        val parsers = FakeParsers()
        parsers.pictures = { page, _, _, _ ->
            if (page.number == 1) {
                PdfPage(page.number, page.width, page.height, again, page.shapes, laidOut = true)
            } else {
                PdfPage(page.number, page.width, page.height, page.lines, page.shapes, relaid = again)
            }
        }
        val harness = Harness(context, parsers = parsers, raster = FakeRaster(pages = 2), ocr = FakeOcr(recognised))
        harness.run(harness.importer.importUri(uri(file))).done()
        val pages = parsers.pdfCalls.single().pages
        assertTrue(pages[0].laidOut)
        assertEquals(again, pages[0].lines)
        assertFalse(pages[1].laidOut)
        assertEquals(again, pages[1].relaid)
        assertEquals("Une autre page numérisée avec sa couche de texte.", pages[1].lines.single().text)
    }

    @Test
    fun aScannedPageLaidOutFromItsPictureKeepsThatLayoutAndTheSizeOfItsPieces() {
        // A scan from end to end, read by the engine: page 1 comes back laid out, page 2 with its layout set aside.
        val file = TestPdfs.scan(context, temp.newFile("laid-scan.pdf"), pages = 2)
        val parsers = FakeParsers()
        parsers.pictures = { page, _, _, _ ->
            val text = page.lines.first()
            val piece = PageClip(page.number, 30f, 100f, 200f, 30f, 9f)
            val again =
                listOf(
                    text.copy(opens = true),
                    PdfTextLine("\uFFFC", 30f, 100f, 200f, 30f, 9f, clips = listOf(piece), opens = true, apart = true),
                )
            if (page.number == 1) {
                PdfPage(page.number, page.width, page.height, again, page.shapes, laidOut = true)
            } else {
                PdfPage(page.number, page.width, page.height, page.lines, page.shapes, relaid = again)
            }
        }
        val harness = Harness(context, parsers = parsers, raster = FakeRaster(pages = 2), ocr = FakeOcr(recognised))
        harness.run(harness.importer.importUri(uri(file))).done()
        val pages = parsers.pdfCalls.single().pages
        // The lines the engine read came to the layout with their baseline, which stands above the bottom of their box.
        val seen = parsers.pictureCalls[0].page.lines[0]
        assertTrue(seen.baseline < seen.height)
        assertTrue(pages[0].laidOut)
        assertEquals(2, pages[0].lines.size)
        assertEquals("Texte reconnu de la page 1", pages[0].lines[0].text)
        assertTrue(pages[0].lines[0].opens)
        // The piece of the page keeps the size its page is printed in, whatever size the text of the document is given.
        assertEquals(9f, pages[0].lines[1].clips.single().textSize, 0.001f)
        assertEquals(9f, pages[0].lines[1].fontSize, 0.001f)
        assertFalse(pages[1].laidOut)
        assertEquals(listOf("Texte reconnu de la page 2", "Seconde ligne reconnue ici"), pages[1].lines.map { it.text })
        assertEquals(2, pages[1].relaid?.size)
        assertEquals(pages[1].lines[0].fontSize, pages[1].relaid!![0].fontSize, 0.001f)
    }

    @Test
    fun lookingAtThePicturesNeverStopsAnImport() {
        val file =
            TestPdfs.create(context, temp.newFile("layered-broken.pdf")) { document ->
                TestPdfs.page(document, listOf(Line("Une page numérisée avec sa couche de texte bien lisible.", TestPdfs.body, 11f, 72f, 700f)), wholePage = true)
            }
        val parsers = FakeParsers()
        parsers.pictures = { _, _, _, _ -> throw IllegalStateException("cannot look") }
        val harness = Harness(context, parsers = parsers, raster = FakeRaster(pages = 1))
        val info = harness.run(harness.importer.importUri(uri(file))).done()
        assertEquals(DocFormat.PDF, info.format)
        assertEquals(1, parsers.pdfCalls.single().pages.single().lines.size)

        // And when the pages cannot be drawn at all, nothing is looked at.
        val blind = FakeParsers()
        val second = Harness(context, parsers = blind, raster = FakeRaster(pages = 1, failOpen = true))
        second.run(second.importer.importUri(uri(file))).done()
        assertTrue(blind.pictureCalls.isEmpty())
    }

    @Test
    fun whenMostPagesAreScansOnlyThoseAreRecognisedAndTheTextPagesKeepTheirText() {
        val file = mixed("sssttttsss")
        val ocr = FakeOcr(recognised)
        val raster = FakeRaster(pages = 10)
        val harness = Harness(context, raster = raster, ocr = ocr)
        val info = harness.run(harness.importer.importUri(uri(file))).done()
        assertEquals(DocFormat.PDF_SCANNED, info.format)
        assertTrue(info.warnings.contains(ImportWarning.OCR_USED))
        assertEquals(6, ocr.recognized.size)
        // Only the six scanned pages are drawn for recognition (pages 1, 2, 3, 8, 9, 10), then page 1 again for the cover.
        assertEquals(listOf(0, 1, 2, 7, 8, 9, 0), raster.rendered.toList())
        val pages = harness.parsers.pdfCalls.single().pages
        assertEquals("Texte reconnu de la page 1", pages[0].lines[0].text)
        assertEquals("Page de texte numéro 4 avec assez de caractères.", pages[3].lines.single().text)
        // Page 8 of the file is the fourth page the recogniser was given.
        assertEquals("Texte reconnu de la page 4", pages[7].lines[0].text)
    }

    @Test
    fun ocrStopsAtTheCapAndSaysSo() {
        val file = TestPdfs.scan(context, temp.newFile("long-scan.pdf"), pages = 8)
        val ocr = FakeOcr(recognised)
        val harness = Harness(context, ImporterConfig(maxOcrPages = 3), raster = FakeRaster(pages = 8), ocr = ocr)
        val info = harness.run(harness.importer.importUri(uri(file))).done()
        assertEquals(3, ocr.recognized.size)
        assertTrue(info.warnings.containsAll(listOf(ImportWarning.OCR_USED, ImportWarning.TRUNCATED)))
        assertEquals(8, info.pageCount)
        val pages = harness.parsers.pdfCalls.single().pages
        assertEquals(8, pages.size)
        assertTrue(pages[3].lines.isEmpty())
    }

    @Test
    fun aTextPdfIsTruncatedPastThePageCap() {
        val file = TestPdfs.article(context, temp.newFile("many.pdf"), pages = 6)
        val harness = Harness(context, ImporterConfig(maxPdfPages = 4))
        val info = harness.run(harness.importer.importUri(uri(file))).done()
        assertTrue(info.warnings.contains(ImportWarning.TRUNCATED))
        assertEquals(6, info.pageCount)
        assertEquals(4, harness.parsers.pdfCalls.single().pages.size)
    }

    @Test
    fun aMissingRecogniserIsAnOcrFailureNotACrash() {
        val file = TestPdfs.scan(context, temp.newFile("nolib.pdf"), pages = 3)
        val harness = Harness(context, raster = FakeRaster(pages = 3), ocr = OcrEngineFactory { throw UnsatisfiedLinkError("libtesseract.so is missing") })
        val failed = harness.run(harness.importer.importUri(uri(file))).failed()
        assertEquals(ImportError.OCR_FAILED, failed.error)
        assertNotNull(failed.detail)
        assertTrue(harness.documents.added.isEmpty())
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun missingLanguageDataIsAnOcrFailure() {
        val file = TestPdfs.scan(context, temp.newFile("nodata.pdf"), pages = 3)
        val harness = Harness(context, raster = FakeRaster(pages = 3), ocr = OcrEngineFactory { throw java.io.IOException("no tessdata") })
        assertEquals(ImportError.OCR_FAILED, harness.run(harness.importer.importUri(uri(file))).failed().error)
    }

    @Test
    fun theRealTesseractFailsSoftlyWhereItsNativeCodeCannotLoad() {
        // On the JVM of the unit tests the native libraries are not there: exactly what an unusual phone would look like.
        val file = TestPdfs.scan(context, temp.newFile("real.pdf"), pages = 3)
        val importer = LectioImporter(context, FakeParsers(), FakeAnalyzer(), FakeDocuments(), okhttp3.OkHttpClient(), ImporterConfig(), TesseractOcrFactory(context), FakeRaster(pages = 3))
        val events = Harness(context).run(importer.importUri(uri(file)))
        assertEquals(ImportError.OCR_FAILED, events.failed().error)
    }

    @Test
    fun aRendererThatCannotOpenThePdfIsAnOcrFailure() {
        val file = TestPdfs.scan(context, temp.newFile("norender.pdf"), pages = 3)
        val ocr = FakeOcr(recognised)
        val harness = Harness(context, raster = FakeRaster(pages = 3, failOpen = true), ocr = ocr)
        assertEquals(ImportError.OCR_FAILED, harness.run(harness.importer.importUri(uri(file))).failed().error)
        assertEquals("the engine is closed even then", 1, ocr.closed)
    }

    @Test
    fun cancellingBetweenPagesStopsTheOcrAndCleansUp() {
        val file = TestPdfs.scan(context, temp.newFile("cancel.pdf"), pages = 6)
        val holder = AtomicReference<Job?>(null)
        val ocr = FakeOcr(recognised) { page -> if (page == 2) holder.get()?.cancel() }
        val harness = Harness(context, raster = FakeRaster(pages = 6), ocr = ocr)
        val events = CopyOnWriteArrayList<ImportProgress>()
        blocking {
            val job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) { harness.importer.importUri(uri(file)).collect { events.add(it) } }
            holder.set(job)
            job.start()
            job.join()
        }
        assertEquals("the engine is closed", 1, ocr.closed)
        assertTrue("stopped between pages: ${ocr.recognized}", ocr.recognized.size in 2..3)
        assertTrue(events.none { it is ImportProgress.Done || it is ImportProgress.Failed })
        assertTrue(harness.documents.added.isEmpty())
        assertTrue(harness.leftovers().isEmpty())
        assertTrue(file.isFile)
    }

    @Test
    fun theSourceKindGivenByTheCallerIsKept() {
        val file = TestPdfs.article(context, temp.newFile("shared.pdf"), pages = 1)
        val harness = Harness(context)
        val info = harness.run(harness.importer.importUri(uri(file), SourceKind.SHARED)).done()
        assertEquals(SourceKind.SHARED, info.source)
        assertEquals(DocFormat.PDF, info.format)
    }
}
