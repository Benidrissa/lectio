package io.github.benidrissa.lectio.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.ImportWarning
import io.github.benidrissa.lectio.model.countWords
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Real imports through the real graph, on a real device: they prove that the parsers, PdfBox and Tesseract run there. Each document is
 * made by the test itself.
 */
@RunWith(AndroidJUnit4::class)
class RealImportTest {
    private lateinit var directory: File
    private val created = mutableListOf<String>()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Outside the app's private data: the importer refuses a file:// address that points into it, by design.
        directory = File(context.externalCacheDir ?: context.cacheDir, "app-test-documents").apply { deleteRecursively(); mkdirs() }
    }

    @After
    fun tearDown() {
        // The library of the emulator is left as it was found.
        runBlocking { created.forEach { runCatching { realGraph.documents.delete(it) } } }
        directory.deleteRecursively()
    }

    private fun done(progress: ImportProgress): ImportProgress.Done {
        assertTrue("The import ended with $progress", progress is ImportProgress.Done)
        return (progress as ImportProgress.Done).also { created += it.document.id }
    }

    private fun textOf(documentId: String): String = runBlocking { realGraph.documents.content(documentId).blocks.joinToString("\n") { it.text } }

    @Test
    fun anEpubIsImported() {
        val file = File(directory, "traite.epub").also(TestDocuments::writeEpub)
        val document = done(realGraph.importer.importFile(file)).document
        assertEquals(DocFormat.EPUB, document.format)
        assertEquals(TestDocuments.EPUB_TITLE, document.title)
        val text = textOf(document.id)
        assertTrue("Text of the EPUB: ${text.take(200)}", text.contains("mémoire"))
        assertTrue(countWords(text) > 100)
        assertTrue(runBlocking { realGraph.documents.content(document.id) }.sections.size >= 2)
    }

    @Test
    fun aTextPdfIsImportedWithoutOcr() {
        val file = File(directory, "texte.pdf").also { TestDocuments.writeTextPdf(it) }
        val document = done(realGraph.importer.importFile(file)).document
        assertEquals(DocFormat.PDF, document.format)
        assertFalse(ImportWarning.OCR_USED in document.warnings)
        val text = textOf(document.id)
        assertTrue("Text of the PDF: ${text.take(200)}", text.contains("lecture", ignoreCase = true))
        assertTrue(countWords(text) > 150)
    }

    @Test
    fun aScannedPdfIsReadByOcr() {
        val file = File(directory, "scan.pdf").also(TestDocuments::writeScannedPdf)
        val document = done(realGraph.importer.importFile(file, timeoutMs = 10 * 60_000L)).document
        assertEquals(DocFormat.PDF_SCANNED, document.format)
        assertTrue("OCR_USED expected, warnings: ${document.warnings}", ImportWarning.OCR_USED in document.warnings)
        val text = textOf(document.id).lowercase()
        val found = TestDocuments.scannedKeywords.filter { it in text }
        assertTrue("The OCR text should hold at least two of ${TestDocuments.scannedKeywords}, it was: ${text.take(300)}", found.size >= 2)
    }
}
