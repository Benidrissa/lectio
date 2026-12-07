package io.github.benidrissa.lectio.lab

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.StringWriter

/**
 * A lab tool, not a check: when an import fails with a message that hides its cause, `LECTIO_DIAG_PDF` (one file) and
 * `LECTIO_DIAG_PAGES` (`first-last`, default 1-3) make this test run PdfBox's own text extraction page by page and write the full
 * stack trace of whatever it throws to `build/real-documents/diagnose.txt`. Skipped otherwise.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class DiagnoseTest {
    @Test
    fun diagnose() {
        val path = System.getenv("LECTIO_DIAG_PDF")?.trim()?.takeIf { it.isNotEmpty() }
        assumeTrue("set LECTIO_DIAG_PDF to diagnose one PDF", path != null)
        val range = (System.getenv("LECTIO_DIAG_PAGES") ?: "1-3").split('-')
        val first = range[0].toInt()
        val last = range.getOrElse(1) { range[0] }.toInt()
        val context = ApplicationProvider.getApplicationContext<Context>()
        PDFBoxResourceLoader.init(context)
        val out = StringBuilder()
        PDDocument.load(File(path!!)).use { document ->
            for (page in first..minOf(last, document.numberOfPages)) {
                try {
                    val stripper = PDFTextStripper()
                    stripper.startPage = page
                    stripper.endPage = page
                    val text = stripper.getText(document)
                    out.append("page $page: ${text.length} characters\n")
                    // What the importer does next to find out whether a page without text is a picture: ask the resources.
                    val resources = document.getPage(page - 1).resources
                    val names = resources?.xObjectNames?.toList().orEmpty().take(5)
                    for (name in names) {
                        val isImage = resources?.isImageXObject(name) == true
                        out.append("   xobject ${name.name}: image=$isImage\n")
                    }
                } catch (e: Throwable) {
                    val trace = StringWriter()
                    e.printStackTrace(java.io.PrintWriter(trace))
                    out.append("page $page: ").append(trace.toString().take(3500)).append('\n')
                }
            }
        }
        File(System.getProperty("user.dir"), "build/real-documents/diagnose.txt").apply { parentFile.mkdirs() }.writeText(out.toString())
    }
}
