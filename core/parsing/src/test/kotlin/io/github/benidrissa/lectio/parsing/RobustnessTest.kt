package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentParseException
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.PdfOutlineEntry
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfTextLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Odd input a phone will meet: the contract says every method throws only [DocumentParseException], and never takes long on big
 * input. Each test either gets a document or the right error value.
 */
class RobustnessTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val parsers = LectioParsers()

    /** Runs [block]; the only acceptable failure is a [DocumentParseException]. */
    private fun <T> contract(block: () -> T): T? =
        try {
            block()
        } catch (e: DocumentParseException) {
            assertTrue("French message expected", !e.message.isNullOrBlank())
            null
        }

    private fun expectError(error: ImportError, block: () -> Unit) {
        try {
            block()
            fail("expected $error")
        } catch (e: DocumentParseException) {
            assertEquals(error, e.error)
        }
    }

    // ---- EPUB ----

    @Test
    fun aMissingEpubIsNotFound() {
        expectError(ImportError.NOT_FOUND) { parsers.parseEpub(File(temp.root, "absent.epub"), File(temp.root, "img")) }
    }

    @Test
    fun aDirectoryAnEmptyFileAndATruncatedZipAreCorrupted() {
        val dir = temp.newFolder("adir")
        expectError(ImportError.CORRUPTED) { parsers.parseEpub(dir, File(temp.root, "img")) }
        val empty = temp.newFile("empty.epub")
        expectError(ImportError.CORRUPTED) { parsers.parseEpub(empty, File(temp.root, "img")) }
        val good = EpubBuilder().add("META-INF/container.xml", EpubBuilder.CONTAINER).write(File(temp.root, "good.epub"))
        val cut = File(temp.root, "cut.epub")
        cut.writeBytes(good.readBytes().copyOf(good.length().toInt() / 2))
        expectError(ImportError.CORRUPTED) { parsers.parseEpub(cut, File(temp.root, "img")) }
    }

    @Test
    fun anImagesDirectoryThatIsAFileDoesNotCrash() {
        val blocked = temp.newFile("images")
        val opf =
            """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>T</dc:title></metadata>
<manifest><item id="c" href="c.xhtml" media-type="application/xhtml+xml"/><item id="i" href="i.png" media-type="image/png"/></manifest><spine><itemref idref="c"/></spine></package>"""
        val file =
            EpubBuilder().add("META-INF/container.xml", EpubBuilder.CONTAINER).add("OEBPS/content.opf", opf)
                .add("OEBPS/c.xhtml", xhtml("<p>Un texte assez long pour être lu par la personne qui ouvre ce livre.</p><img src=\"i.png\" alt=\"Une figure\"/>"))
                .addBytes("OEBPS/i.png", EpubBuilder.PNG).write(File(temp.root, "b.epub"))
        val doc = contract { parsers.parseEpub(file, blocked) }
        assertNotNull(doc)
        assertTrue(doc!!.blocks.none { it.kind == BlockKind.IMAGE && it.image != null })
    }

    @Test
    fun aSpineWithOnlyMissingFilesIsCorruptedOrEmptyNeverACrash() {
        val opf =
            """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="2.0"><metadata/><manifest><item id="c" href="gone.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c"/></spine></package>"""
        val file = EpubBuilder().add("META-INF/container.xml", EpubBuilder.CONTAINER).add("OEBPS/content.opf", opf).write(File(temp.root, "m.epub"))
        assertTrue(contract { parsers.parseEpub(file, File(temp.root, "img")) } == null)
    }

    @Test
    fun anEntryWhoseDeclaredSizeLiesIsStillCapped() {
        // A 40 MB XHTML entry (compressed it is tiny): above the 24 MB cap it is skipped, the rest of the book is kept.
        val opf =
            """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="2.0"><metadata/><manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/><item id="b" href="b.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="a"/><itemref idref="b"/></spine></package>"""
        val target = File(temp.root, "bomb.epub")
        ZipOutputStream(target.outputStream()).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            put("META-INF/container.xml", EpubBuilder.CONTAINER.toByteArray())
            put("OEBPS/content.opf", opf.toByteArray())
            put("OEBPS/b.xhtml", xhtml("<p>Un paragraphe de texte normal qui reste lisible malgré le reste du livre.</p>").toByteArray())
            zip.putNextEntry(ZipEntry("OEBPS/a.xhtml"))
            val chunk = ByteArray(1 shl 20) { 'x'.code.toByte() }
            zip.write("<html><body><p>".toByteArray())
            repeat(40) { zip.write(chunk) }
            zip.write("</p></body></html>".toByteArray())
            zip.closeEntry()
        }
        val started = System.currentTimeMillis()
        val doc = contract { parsers.parseEpub(target, File(temp.root, "img")) }
        assertTrue("took too long", System.currentTimeMillis() - started < 20_000)
        if (doc != null) assertTrue(doc.texts.any { it.contains("paragraphe de texte normal") })
    }

    @Test
    fun anEpubReadTwiceIntoTheSameDirectoryGivesTheSameNames() {
        val opf =
            """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>T</dc:title></metadata>
<manifest><item id="c" href="c.xhtml" media-type="application/xhtml+xml"/><item id="i" href="i.png" media-type="image/png"/></manifest><spine><itemref idref="c"/></spine></package>"""
        val file =
            EpubBuilder().add("META-INF/container.xml", EpubBuilder.CONTAINER).add("OEBPS/content.opf", opf)
                .add("OEBPS/c.xhtml", xhtml("<p>Un texte assez long pour être lu par la personne qui ouvre ce livre.</p><img src=\"i.png\" alt=\"Une figure\"/>"))
                .addBytes("OEBPS/i.png", EpubBuilder.PNG).write(File(temp.root, "b.epub"))
        val a = parsers.parseEpub(file, File(temp.root, "img"))
        val b = parsers.parseEpub(file, File(temp.root, "img"))
        assertEquals(a.blocks, b.blocks)
    }

    private fun simpleEpub(name: String, chapter: ByteArray): File {
        val opf =
            """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="2.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>T</dc:title></metadata>
<manifest><item id="c" href="c.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c"/></spine></package>"""
        return EpubBuilder().add("META-INF/container.xml", EpubBuilder.CONTAINER).add("OEBPS/content.opf", opf).addBytes("OEBPS/c.xhtml", chapter)
            .write(File(temp.root, name))
    }

    @Test
    fun htmlEntitiesInXhtmlAreDecoded() {
        val body = "<?xml version=\"1.0\"?><!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.1//EN\" \"http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd\">" +
            "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>caf&eacute; &laquo;&nbsp;noir&nbsp;&raquo; &amp; blanc &#233; &hellip; &mdash; fin</p></body></html>"
        val doc = parsers.parseEpub(simpleEpub("ent.epub", body.toByteArray()), File(temp.root, "img"))
        val text = doc.blocks.first { it.kind == BlockKind.PARAGRAPH }.text
        assertTrue(text, text.startsWith("caf\u00e9 \u00ab"))
        assertTrue(text, text.contains("& blanc \u00e9 \u2026 \u2014 fin"))
    }

    @Test
    fun aLatin1XhtmlDocumentIsDecodedWithItsDeclaredEncoding() {
        val body = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>L'\u00e9t\u00e9 \u00e0 la mer est tr\u00e8s agr\u00e9able pour tout le monde.</p></body></html>"
        val doc = parsers.parseEpub(simpleEpub("latin.epub", body.toByteArray(Charsets.ISO_8859_1)), File(temp.root, "img"))
        assertTrue(doc.texts.any { it.contains("L'\u00e9t\u00e9 \u00e0 la mer est tr\u00e8s agr\u00e9able") })
    }

    // ---- HTML ----

    @Test
    fun oddHtmlNeverEscapesWithAnotherException() {
        val inputs =
            listOf(
                "", " ", "<", "<html", "<p>", "\u0000\u0000", "<body>" + "<div>".repeat(5000) + "texte" + "</div>".repeat(5000) + "</body>",
                "<html><body><article></article></body></html>", "<h1>Seulement un titre</h1>", "<script>var a=1</script>",
                "<img src='http://[bad/x.png'>", "<a href='http://[bad'>lien</a><p>Un paragraphe assez long pour compter comme du texte à lire ici.</p>",
            )
        for (html in inputs) {
            for (base in listOf(null, "", "not a url", "http://[bad", "content://x/y", "https://exemple.fr/a b")) {
                contract { parsers.parseHtml(html, base) }
                parsers.scholarlyMeta(html, base)
            }
        }
    }

    @Test
    fun aVeryLargePageIsParsedInSeconds() {
        val sb = StringBuilder("<html><head><title>Gros</title></head><body><article>")
        repeat(20_000) { sb.append("<p>Paragraphe numéro $it avec assez de mots pour être un vrai paragraphe de lecture, <a href=\"/x$it\">et un lien</a>.</p>") }
        sb.append("</article></body></html>")
        val started = System.currentTimeMillis()
        val doc = parsers.parseHtml(sb.toString(), "https://exemple.fr/")
        val elapsed = System.currentTimeMillis() - started
        assertTrue("took $elapsed ms", elapsed < 15_000)
        assertTrue(doc.blocks.size > 10_000)
    }

    @Test
    fun aDeepAndWideTablePageIsParsedInSeconds() {
        val sb = StringBuilder("<html><body><main><p>Intro de la page qui contient un grand tableau de données pour tester les performances de lecture.</p><table>")
        repeat(3000) { r -> sb.append("<tr>"); repeat(8) { c -> sb.append("<td>$r-$c</td>") }; sb.append("</tr>") }
        sb.append("</table></main></body></html>")
        val started = System.currentTimeMillis()
        parsers.parseHtml(sb.toString(), null)
        assertTrue(System.currentTimeMillis() - started < 15_000)
    }

    // ---- text ----

    @Test
    fun aFiveMegabyteTextIsParsedInSeconds() {
        val sb = StringBuilder()
        var i = 0
        while (sb.length < 5_000_000) {
            sb.append("Phrase numéro ").append(i++).append(" qui est assez longue pour remplir une ligne de texte, avec exem-\nple de césure et suite.\n")
            if (i % 7 == 0) sb.append('\n')
        }
        val started = System.currentTimeMillis()
        val doc = parsers.parseText(sb.toString(), "gros.txt")
        val elapsed = System.currentTimeMillis() - started
        assertTrue("took $elapsed ms", elapsed < 20_000)
        assertTrue(doc.blocks.isNotEmpty())
    }

    @Test
    fun aFiveMegabyteMarkdownIsParsedInSeconds() {
        val sb = StringBuilder("# Titre\n\n")
        var i = 0
        while (sb.length < 5_000_000) {
            sb.append("## Section ").append(i++).append("\n\nUn paragraphe avec du **gras**, de l'*italique* et un [lien](http://x.fr/").append(i).append(").\n\n- un\n- deux\n\n")
        }
        val started = System.currentTimeMillis()
        val doc = parsers.parseText(sb.toString(), "gros.md")
        val elapsed = System.currentTimeMillis() - started
        assertTrue("took $elapsed ms", elapsed < 20_000)
        assertTrue(doc.blocks.size > 1000)
    }

    @Test
    fun oneHugeLineOfTextDoesNotHang() {
        val line = "mot ".repeat(500_000)
        val started = System.currentTimeMillis()
        parsers.parseText(line, null)
        contract { parsers.parseText("# " + line, "x.md") } // a heading alone is an empty document
        parsers.parseText("*".repeat(200_000) + "a", "x.md")
        parsers.parseText("[".repeat(100_000), "x.md")
        contract { parsers.parseText("`".repeat(100_000), "x.md") } // an empty code fence is an empty document
        parsers.parseText("_a ".repeat(100_000), "x.md")
        assertTrue(System.currentTimeMillis() - started < 20_000)
    }

    @Test
    fun controlCharactersOnlyTextIsEmptyNotACrash() {
        expectError(ImportError.EMPTY_DOCUMENT) { parsers.parseText("\u0000\u0001\u0002 \n\n​", null) }
        expectError(ImportError.EMPTY_DOCUMENT) { parsers.parseText("   \n\t\n", "a.md") }
        expectError(ImportError.EMPTY_DOCUMENT) { parsers.parseText("---\ntitle: x\n---\n", "a.md") }
    }

    // ---- PDF ----

    private fun line(text: String, x: Float = 72f, y: Float = 100f, size: Float = 11f) = PdfTextLine(text, x, y, text.length * size * 0.5f, size * 1.2f, size)

    @Test
    fun degeneratePdfInputGivesADocumentOrAnErrorValue() {
        val nan = Float.NaN
        val inf = Float.POSITIVE_INFINITY
        val cases =
            listOf<List<PdfPage>>(
                emptyList(),
                listOf(PdfPage(1, 0f, 0f, emptyList())),
                listOf(PdfPage(1, 595f, 842f, listOf(line("")))),
                listOf(PdfPage(1, 595f, 842f, listOf(line("   ")))),
                listOf(PdfPage(1, 595f, 842f, listOf(line("Un seul mot assez long")))),
                listOf(PdfPage(1, nan, nan, listOf(PdfTextLine("Texte avec NaN partout dans la ligne", nan, nan, nan, nan, nan)))),
                listOf(PdfPage(-3, inf, -inf, listOf(PdfTextLine("Texte avec infinis partout dans la ligne", inf, -inf, inf, -inf, inf)))),
                listOf(PdfPage(1, 595f, 842f, listOf(PdfTextLine("Taille zéro pour le texte de cette ligne", 72f, 100f, 100f, 0f, 0f)))),
                listOf(PdfPage(1, 595f, 842f, listOf(PdfTextLine("Taille négative pour le texte de cette ligne", 72f, 100f, -5f, -3f, -9f)))),
                listOf(PdfPage(7, 595f, 842f, (0 until 30).map { line("Ligne numéro $it du document de test pour les pages dupliquées", y = 50f + it * 14f) }),
                    PdfPage(7, 595f, 842f, (0 until 30).map { line("Autre ligne numéro $it du même numéro de page répété ici", y = 50f + it * 14f) })),
            )
        for (pages in cases) {
            contract { parsers.structurePdf(pages, null, null) }
            contract { parsers.structurePdf(pages, "x", "y", listOf(PdfOutlineEntry("Titre", 1, 1), PdfOutlineEntry("", 0, 0), PdfOutlineEntry("Hors", 9, 99, Float.NaN))) }
        }
    }

    @Test
    fun anOutlineWithBadEntriesIsTolerated() {
        val lines = (0 until 40).map { line("Ligne numéro $it du texte de ce document assez long pour être lue normalement.", y = 80f + it * 14f) }
        val pages = listOf(PdfPage(1, 595f, 842f, lines), PdfPage(2, 595f, 842f, lines))
        val outline =
            listOf(
                PdfOutlineEntry("A", -4, -1), PdfOutlineEntry("B", 99, 0), PdfOutlineEntry("Ligne numéro 3 du texte", 1, 1, -50f),
                PdfOutlineEntry("Ligne numéro 3 du texte", 2, 1, Float.POSITIVE_INFINITY), PdfOutlineEntry("Fin", 1, Int.MAX_VALUE),
                PdfOutlineEntry("Début", 1, Int.MIN_VALUE),
            )
        val doc = parsers.structurePdf(pages, null, null, outline)
        assertTrue(doc.blocks.all { it.level in 0..6 })
        assertTrue(doc.blocks.filter { it.kind == BlockKind.HEADING }.all { it.level in 1..6 })
    }

    @Test
    fun aHundredThousandLinesAreStructuredInSeconds() {
        val pages =
            (1..1400).map { n ->
                PdfPage(n, 595f, 842f, (0 until 57).map { k -> line("Ligne $k de la page $n avec du texte courant pour la lecture, mot ${n * 57 + k}.", y = 60f + k * 12.5f, size = 10f) })
            }
        val started = System.currentTimeMillis()
        val outline = (1..1400 step 10).map { PdfOutlineEntry("Chapitre $it", 1, it) }
        val doc = parsers.structurePdf(pages, null, null, outline)
        val elapsed = System.currentTimeMillis() - started
        assertTrue("took $elapsed ms", elapsed < 30_000)
        assertFalse(doc.blocks.isEmpty())
    }

    @Test
    fun sniffNeverThrows() {
        val heads = listOf(ByteArray(0), ByteArray(1), ByteArray(3) { 0x50 }, ByteArray(70) { 0 }, ByteArray(5000) { 0xFF.toByte() }, "PK\u0003\u0004".toByteArray(), ByteArray(29) { 'P'.code.toByte() })
        for (head in heads) {
            for (name in listOf(null, "", ".", "a.", "a.epub", "x/y.PDF")) for (mime in listOf(null, "", "text/plain; charset=utf-8", "application/pdf")) {
                parsers.sniff(head, name, mime)
            }
        }
    }
}
