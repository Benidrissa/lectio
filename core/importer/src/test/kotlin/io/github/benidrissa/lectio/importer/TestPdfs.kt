package io.github.benidrissa.lectio.importer

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import java.io.ByteArrayInputStream
import java.io.File

/** One line to draw: [y] counts from the bottom of the page, as PDF does. */
internal class Line(val text: String, val font: PDFont, val size: Float, val x: Float, val y: Float)

/** Small PDFs written with PdfBox-Android itself, the same library that reads them back. */
internal object TestPdfs {
    val body: PDFont get() = PDType1Font.HELVETICA
    val bold: PDFont get() = PDType1Font.HELVETICA_BOLD
    val italic: PDFont get() = PDType1Font.HELVETICA_OBLIQUE

    fun create(context: Context, file: File, block: (PDDocument) -> Unit): File {
        PDFBoxResourceLoader.init(context)
        PDDocument().use { document ->
            block(document)
            document.save(file)
        }
        return file
    }

    /** [picture] draws a small picture on the page; [wholePage] one that covers it, as in a scan that came with a layer of text. */
    fun page(document: PDDocument, lines: List<Line>, picture: Boolean = false, wholePage: Boolean = false): PDPage {
        val page = PDPage(PDRectangle.LETTER)
        document.addPage(page)
        PDPageContentStream(document, page).use { stream ->
            if (wholePage) stream.drawImage(grayPicture(document), 0f, 0f, PDRectangle.LETTER.width, PDRectangle.LETTER.height)
            if (picture) stream.drawImage(grayPicture(document), 100f, 100f)
            for (line in lines) {
                stream.beginText()
                stream.setFont(line.font, line.size)
                stream.newLineAtOffset(line.x, line.y)
                stream.showText(line.text)
                stream.endText()
            }
        }
        return page
    }

    /** A 4 by 4 gray picture: it only has to be an image XObject on the page. */
    fun grayPicture(document: PDDocument): PDImageXObject =
        PDImageXObject(document, ByteArrayInputStream(ByteArray(16) { (it * 16).toByte() }), null, 4, 4, 8, PDDeviceGray.INSTANCE)

    /** A page of running text: a bold title and a few lines. */
    fun article(context: Context, file: File, pages: Int = 1): File =
        create(context, file) { document ->
            for (number in 1..pages) {
                page(
                    document,
                    listOf(
                        Line("Chapitre $number", bold, 20f, 72f, 700f),
                        Line("Le premier paragraphe explique pourquoi la lecture active aide la mémoire.", body, 11f, 72f, 670f),
                        Line("Le second paragraphe donne un exemple concret sur la page $number.", body, 11f, 72f, 655f),
                    ),
                )
            }
        }

    /** A PDF whose pages are all pictures with no text: a scan. */
    fun scan(context: Context, file: File, pages: Int): File =
        create(context, file) { document -> repeat(pages) { page(document, emptyList(), picture = true) } }

    fun withPassword(context: Context, file: File, userPassword: String, ownerPassword: String, permission: AccessPermission = AccessPermission()): File =
        create(context, file) { document ->
            page(document, listOf(Line("Texte confidentiel de la page un.", body, 12f, 72f, 700f)))
            val policy = StandardProtectionPolicy(ownerPassword, userPassword, permission)
            policy.encryptionKeyLength = 128
            document.protect(policy)
        }

    /** Writes a destination that points at [page], [top] points below its upper edge when given. */
    fun destination(page: PDPage, top: Int?): PDPageXYZDestination =
        PDPageXYZDestination().also {
            it.setPage(page)
            if (top != null) it.setTop(top)
        }

    fun outlineOf(document: PDDocument): PDDocumentOutline = PDDocumentOutline().also { document.documentCatalog.documentOutline = it }

    fun bookmark(title: String, destination: PDPageXYZDestination): PDOutlineItem =
        PDOutlineItem().also {
            it.title = title
            it.setDestination(destination)
        }

    fun bookmarkByAction(title: String, destination: PDPageXYZDestination): PDOutlineItem =
        PDOutlineItem().also {
            it.title = title
            val action = PDActionGoTo()
            action.setDestination(destination)
            it.setAction(action)
        }
}
