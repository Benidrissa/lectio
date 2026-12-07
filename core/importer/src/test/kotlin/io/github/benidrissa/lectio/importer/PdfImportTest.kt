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
    fun aTextPdfWithAFewScannedPagesKeepsItsTextAndSkipsOcr() {
        val file = mixed("tttttttsts")
        val ocr = FakeOcr(recognised)
        val harness = Harness(context, raster = FakeRaster(pages = 10), ocr = ocr)
        val info = harness.run(harness.importer.importUri(uri(file))).done()
        assertEquals(DocFormat.PDF, info.format)
        assertFalse(info.warnings.contains(ImportWarning.OCR_USED))
        assertEquals(0, ocr.created)
        assertEquals(10, harness.parsers.pdfCalls.single().pages.size)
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
