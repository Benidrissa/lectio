package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.DocumentParseException
import io.github.benidrissa.lectio.model.DocumentParsers
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ParsedDocument
import io.github.benidrissa.lectio.model.PdfOutlineEntry
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.SniffedFormat
import java.io.File

/**
 * The format readers of Lectio, free of Android: EPUB 2 and 3, web pages, plain text and Markdown, and the structure of a PDF
 * whose lines another module has extracted. Every method either returns a document or throws [DocumentParseException] with the
 * reason in French; nothing else escapes.
 */
class LectioParsers : DocumentParsers {
    override fun sniff(head: ByteArray, fileName: String?, mimeType: String?): SniffedFormat =
        try {
            FormatSniffer.sniff(head, fileName, mimeType)
        } catch (e: RuntimeException) {
            SniffedFormat.UNKNOWN
        }

    override fun parseEpub(file: File, imagesDir: File): ParsedDocument = guarded { EpubReader.parse(file, imagesDir) }

    override fun parseHtml(html: String, baseUrl: String?): ParsedDocument = guarded { ArticleExtractor.parse(html, baseUrl) }

    override fun parseText(text: String, fileName: String?): ParsedDocument = guarded { TextReader.parse(text, fileName) }

    override fun structurePdf(pages: List<PdfPage>, title: String?, author: String?): ParsedDocument =
        structurePdf(pages, title, author, emptyList())

    override fun structurePdf(pages: List<PdfPage>, title: String?, author: String?, outline: List<PdfOutlineEntry>): ParsedDocument =
        guarded { PdfStructurer(PdfScans.level(PageCut.settle(pages)), title, author, outline).run() }

    override fun findPictures(page: PdfPage, pixels: IntArray, width: Int, height: Int): PdfPage {
        val seen =
            try {
                PagePictures.find(page, pixels, width, height)
            } catch (e: RuntimeException) {
                page
            } catch (e: OutOfMemoryError) {
                page
            }
        // A page whose text cannot be shown as a machine read it is laid out again from its picture. Whatever goes wrong
        // there, the page keeps the pictures just found.
        return try {
            PageCut.find(seen, pixels, width, height)
        } catch (e: RuntimeException) {
            seen
        } catch (e: OutOfMemoryError) {
            seen
        } catch (e: StackOverflowError) {
            seen
        }
    }

    /** Meta tags useful to find the full text of a scholarly page: citation_pdf_url, citation_doi, citation_title... */
    fun scholarlyMeta(html: String, baseUrl: String?): Map<String, String> =
        try {
            ArticleExtractor.scholarlyMeta(html, baseUrl)
        } catch (e: RuntimeException) {
            emptyMap()
        } catch (e: StackOverflowError) {
            emptyMap()
        } catch (e: OutOfMemoryError) {
            emptyMap()
        }

    private inline fun <T> guarded(block: () -> T): T =
        try {
            block()
        } catch (e: DocumentParseException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw DocumentParseException(ImportError.TOO_LARGE, "Document trop volumineux pour la mémoire du téléphone", e)
        } catch (e: StackOverflowError) {
            throw DocumentParseException(ImportError.CORRUPTED, "Structure du document trop profonde", e)
        } catch (e: java.io.IOException) {
            throw DocumentParseException(ImportError.CORRUPTED, "Document illisible", e)
        } catch (e: RuntimeException) {
            throw DocumentParseException(ImportError.CORRUPTED, "Document illisible", e)
        } catch (e: InternalError) {
            // Some zip implementations throw it on a damaged archive.
            throw DocumentParseException(ImportError.CORRUPTED, "Document illisible", e)
        } catch (e: LinkageError) {
            throw DocumentParseException(ImportError.CORRUPTED, "Document illisible", e)
        }
}
