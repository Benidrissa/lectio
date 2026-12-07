package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.SniffedFormat
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SniffTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val parsers = LectioParsers()

    private fun sniff(bytes: ByteArray, name: String? = null, mime: String? = null) = parsers.sniff(bytes, name, mime)

    @Test
    fun pdfIsRecognisedFromItsSignatureEvenWithLeadingJunkAndAWrongName() {
        val bytes = "junk\n%PDF-1.7\n1 0 obj".toByteArray()
        assertEquals(SniffedFormat.PDF, sniff(bytes, "notes.txt", "text/plain"))
        assertEquals(SniffedFormat.PDF, sniff("%PDF-1.4".toByteArray(), null, null))
    }

    @Test
    fun pdfSignatureBeyondTheFirstKilobyteIsNotAPdf() {
        val bytes = ByteArray(2000) { 'a'.code.toByte() } + "%PDF-1.4".toByteArray()
        assertEquals(SniffedFormat.TEXT, sniff(bytes, "a.bin", null))
    }

    @Test
    fun epubIsRecognisedFromItsFirstEntry() {
        val file = EpubBuilder().add("META-INF/container.xml", EpubBuilder.CONTAINER).write(temp.newFile("a.dat"))
        assertEquals(SniffedFormat.EPUB, sniff(file.readBytes().copyOf(4096), "book.dat", null))
    }

    @Test
    fun aZipWithoutMimetypeIsAnEpubOnlyWhenNamedSo() {
        val file = EpubBuilder().add("META-INF/container.xml", EpubBuilder.CONTAINER).write(temp.newFile("b.zip"), withMimetype = false)
        val head = file.readBytes()
        assertEquals(SniffedFormat.EPUB, sniff(head, "livre.epub", null))
        assertEquals(SniffedFormat.EPUB, sniff(head, null, "application/epub+zip"))
        assertEquals(SniffedFormat.UNKNOWN, sniff(head, "archive.zip", "application/zip"))
    }

    @Test
    fun htmlIsRecognisedFromTheBytesTheNameOrTheMimeType() {
        assertEquals(SniffedFormat.HTML, sniff("<!DOCTYPE html><html><body>x</body></html>".toByteArray(), null, null))
        assertEquals(SniffedFormat.HTML, sniff("  \n<html lang=fr>".toByteArray(), "page.txt", null))
        assertEquals(SniffedFormat.HTML, sniff("<p>fragment</p>".toByteArray(), "page.html", null))
        assertEquals(SniffedFormat.HTML, sniff("<p>fragment</p>".toByteArray(), null, "text/html; charset=utf-8"))
    }

    @Test
    fun textIsRecognisedFromNameMimeTypeOrPlainBytes() {
        assertEquals(SniffedFormat.TEXT, sniff("Bonjour le monde, ceci est un texte avec des accents : éàü.".toByteArray(), "x.txt", null))
        assertEquals(SniffedFormat.TEXT, sniff("# Titre\n\nTexte".toByteArray(), "notes.md", null))
        assertEquals(SniffedFormat.TEXT, sniff("plain".toByteArray(), null, "text/plain"))
        assertEquals(SniffedFormat.TEXT, sniff("sans nom ni type".toByteArray(), null, null))
        assertEquals(SniffedFormat.TEXT, sniff("café en latin-1".toByteArray(Charsets.ISO_8859_1), "x.txt", null))
    }

    @Test
    fun kindleFilesAreRefusedAsDrm() {
        val head = ByteArray(200)
        "BOOKMOBI".toByteArray().copyInto(head, 60)
        assertEquals(SniffedFormat.DRM_EBOOK, sniff(head, "livre", null))
        for (name in listOf("a.azw", "a.azw3", "a.kfx", "a.mobi", "A.MOBI")) {
            assertEquals(name, SniffedFormat.DRM_EBOOK, sniff(ByteArray(64), name, null))
        }
    }

    @Test
    fun adobeTokensAndLcpLicencesAreRefusedAsDrm() {
        assertEquals(SniffedFormat.DRM_EBOOK, sniff("<?xml version=\"1.0\"?><fulfillmentToken xmlns=\"http://ns.adobe.com/adept\">".toByteArray(), "x.bin", null))
        assertEquals(SniffedFormat.DRM_EBOOK, sniff("<fulfillmentToken/>".toByteArray(), null, null))
        assertEquals(SniffedFormat.DRM_EBOOK, sniff("{}".toByteArray(), "book.acsm", null))
        assertEquals(SniffedFormat.DRM_EBOOK, sniff("{}".toByteArray(), "book.lcpl", null))
        assertEquals(SniffedFormat.DRM_EBOOK, sniff("{\"id\":\"1\",\"encryption\":{\"content_key\":{}}}".toByteArray(), null, null))
    }

    @Test
    fun binaryJunkAndOtherArchivesAreUnknown() {
        assertEquals(SniffedFormat.UNKNOWN, sniff(byteArrayOf(0, 1, 2, 3, 0, 0, 9, 8, 7), "photo.jpg", "image/jpeg"))
        assertEquals(SniffedFormat.UNKNOWN, sniff("{\\rtf1\\ansi Bonjour}".toByteArray(), "lettre.rtf", null))
    }

    @Test
    fun anEmptyHeadIsTreatedAsEmptyText() {
        assertEquals(SniffedFormat.TEXT, sniff(ByteArray(0), "vide.txt", null))
        val file: File = temp.newFile("zero.bin")
        assertEquals(SniffedFormat.TEXT, sniff(file.readBytes(), null, null))
    }
}
