package io.github.benidrissa.lectio.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Documents made by the tests themselves, so that nothing is downloaded and nothing is checked in: a small EPUB written with
 * `java.util.zip`, a PDF with a real text layer, and a PDF that holds only a picture of text (a scan).
 */
internal object TestDocuments {
    const val EPUB_TITLE = "Petit traité de la lecture"

    private val chapterOne =
        listOf(
            "Lire pour comprendre demande autre chose que de faire passer les yeux sur les lignes. Les études sur la mémoire montrent que se poser des questions avant de lire aide à retenir ce sur quoi elles portent.",
            "Se rappeler de mémoire ce que l'on vient de lire est l'une des techniques les plus efficaces. Relire est beaucoup moins utile, même si l'on a l'impression de mieux connaître le texte.",
            "Le survol convient pour saisir l'idée générale d'un document, mais il ne retient pas les détails. Il faut donc choisir la méthode selon ce que l'on veut garder.",
        )

    private val chapterTwo =
        listOf(
            "Les révisions espacées prolongent l'effet de l'apprentissage. Une première révision le lendemain, une deuxième après une semaine, une troisième après un mois suffisent souvent pour garder l'essentiel.",
            "Un lecteur qui prépare sa lecture avec des questions, lit avec attention puis se rappelle les idées principales retient davantage qu'un lecteur qui relit trois fois le même chapitre.",
            "Aucune de ces techniques ne promet de lire mille mots par minute. Elles visent à réduire le temps total nécessaire pour maîtriser un document, ce qui est la mesure qui compte.",
        )

    fun writeEpub(file: File) {
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            // The first entry must be "mimetype", stored without compression.
            val mime = "application/epub+zip".toByteArray()
            val entry =
                ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = mime.size.toLong()
                    compressedSize = mime.size.toLong()
                    crc = CRC32().also { it.update(mime) }.value
                }
            zip.putNextEntry(entry)
            zip.write(mime)
            zip.closeEntry()
            zip.add(
                "META-INF/container.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>""",
            )
            zip.add(
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id" xml:lang="fr">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:identifier id="id">urn:uuid:6f1d3c52-2a1e-4a7e-9c55-0d1a2b3c4d5e</dc:identifier>
                    <dc:title>$EPUB_TITLE</dc:title>
                    <dc:language>fr</dc:language>
                    <dc:creator>Camille Exemple</dc:creator>
                    <meta property="dcterms:modified">2026-01-01T00:00:00Z</meta>
                  </metadata>
                  <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="c1" href="chapitre1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c2" href="chapitre2.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine><itemref idref="c1"/><itemref idref="c2"/></spine>
                </package>""",
            )
            zip.add(
                "OEBPS/nav.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="fr">
                  <head><title>Sommaire</title></head>
                  <body><nav epub:type="toc"><ol>
                    <li><a href="chapitre1.xhtml">Comprendre en lisant</a></li>
                    <li><a href="chapitre2.xhtml">Retenir dans la durée</a></li>
                  </ol></nav></body>
                </html>""",
            )
            zip.add("OEBPS/chapitre1.xhtml", chapter("Comprendre en lisant", chapterOne))
            zip.add("OEBPS/chapitre2.xhtml", chapter("Retenir dans la durée", chapterTwo))
        }
    }

    private fun chapter(title: String, paragraphs: List<String>): String =
        """<?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml" xml:lang="fr">
          <head><title>$title</title></head>
          <body><h1>$title</h1>${paragraphs.joinToString("") { "<p>$it</p>" }}</body>
        </html>"""

    private fun ZipOutputStream.add(name: String, content: String) {
        putNextEntry(ZipEntry(name))
        write(content.trimIndent().toByteArray())
        closeEntry()
    }

    /** A PDF whose pages carry real text (the text layer is what the extraction reads). */
    fun writeTextPdf(file: File, pages: Int = 3) {
        val document = PdfDocument()
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f; color = Color.BLACK }
        val heading = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 20f; isFakeBoldText = true; color = Color.BLACK }
        val paragraphs = chapterOne + chapterTwo
        for (index in 0 until pages) {
            val page = document.startPage(PdfDocument.PageInfo.Builder(595, 842, index + 1).create())
            val canvas = page.canvas
            var y = 80f
            if (index == 0) {
                canvas.drawText("La lecture active", 56f, y, heading)
                y += 40f
            }
            for (paragraph in paragraphs.drop(index).take(3) + paragraphs.take(2)) {
                for (line in wrap(paragraph, body, 480f)) {
                    canvas.drawText(line, 56f, y, body)
                    y += 17f
                }
                y += 14f
            }
            document.finishPage(page)
        }
        FileOutputStream(file).use { document.writeTo(it) }
        document.close()
    }

    /** The words that the scan holds, written without accents so that the recognition has the easiest time. */
    val scannedKeywords = listOf("lecture", "questions", "memoire", "texte", "retient")

    /** A PDF made of one picture of text: no text layer, so the import has to recognise the letters. */
    fun writeScannedPdf(file: File) {
        val width = 1240
        val height = 1754
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 46f; color = Color.BLACK }
        val text =
            "La lecture active demande un effort. Poser des questions avant de lire aide la memoire. " +
                "Se rappeler le texte apres la lecture fixe les idees. Un lecteur qui retient les idees principales " +
                "n a pas besoin de relire trois fois le meme chapitre. Les revisions espacees gardent l essentiel."
        var y = 160f
        repeat(3) {
            for (line in wrap(text, paint, 1040f)) {
                canvas.drawText(line, 100f, y, paint)
                y += 66f
            }
            y += 40f
        }
        val document = PdfDocument()
        val page = document.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
        page.canvas.drawBitmap(bitmap, null, Rect(0, 0, 595, 842), Paint(Paint.FILTER_BITMAP_FLAG))
        document.finishPage(page)
        FileOutputStream(file).use { document.writeTo(it) }
        document.close()
        bitmap.recycle()
    }

    private fun wrap(text: String, paint: Paint, width: Float): List<String> {
        val lines = mutableListOf<String>()
        var line = ""
        for (word in text.split(' ')) {
            val candidate = if (line.isEmpty()) word else "$line $word"
            if (paint.measureText(candidate) <= width) {
                line = candidate
            } else {
                lines += line
                line = word
            }
        }
        if (line.isNotEmpty()) lines += line
        return lines
    }
}
