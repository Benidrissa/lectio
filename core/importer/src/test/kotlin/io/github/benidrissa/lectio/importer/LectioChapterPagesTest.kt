package io.github.benidrissa.lectio.importer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

/** The pages of a chapter, cut out of real PDFs written by the same library that cuts them, and read back. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LectioChapterPagesTest {
    @get:Rule val temp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val pages = LectioChapterPages(context)

    /** A book of [count] pages, each saying its number; the even ones carry a picture. */
    private fun book(count: Int, more: (PDDocument) -> Unit = {}): File =
        TestPdfs.create(context, temp.newFile()) { document ->
            for (number in 1..count) TestPdfs.page(document, listOf(Line("Page numero $number", TestPdfs.body, 12f, 72f, 700f)), picture = number % 2 == 0)
            more(document)
        }

    private fun cut(original: File, first: Int, last: Int): File? = runBlocking { pages.cut(original.path, first, last) }

    /** What each page of [file] says, in the order of the file. */
    private fun textOf(file: File): List<String> =
        PDDocument.load(file).use { document ->
            (1..document.numberOfPages).map { number ->
                val stripper = PDFTextStripper()
                stripper.startPage = number
                stripper.endPage = number
                stripper.getText(document).trim()
            }
        }

    private fun picturesOf(file: File): List<Boolean> =
        PDDocument.load(file).use { document -> document.pages.map { page -> page.resources.xObjectNames.any { page.resources.isImageXObject(it) } } }

    private fun leftBehind(): List<File> = File(context.cacheDir, "chapter-pages").listFiles().orEmpty().toList()

    @Before
    fun clear() {
        leftBehind().forEach { it.delete() }
    }

    @Test
    fun `the pages asked for come out as a PDF of their own, in their order, with their text and their pictures`() {
        val original = book(10)
        val part = cut(original, 4, 6)
        assertNotNull(part)
        part!!
        assertEquals("%PDF-", String(part.readBytes().copyOf(5), Charsets.ISO_8859_1))
        assertEquals(listOf("Page numero 4", "Page numero 5", "Page numero 6"), textOf(part))
        assertEquals(listOf(true, false, true), picturesOf(part))
        // The page keeps its size: it is the page of the book, not a drawing of it.
        PDDocument.load(part).use { document -> assertEquals(PDRectangle.LETTER.width, document.getPage(0).mediaBox.width, 0.01f) }
        // The book is as it was, and only what was asked for is left on the disk: the caller deletes it.
        assertEquals(10, textOf(original).size)
        assertEquals(listOf(part.name), leftBehind().map { it.name })
        part.delete()
    }

    @Test
    fun `a single page, the first and the last of the book are cut as well`() {
        val original = book(5)
        assertEquals(listOf("Page numero 1"), textOf(cut(original, 1, 1)!!))
        assertEquals(listOf("Page numero 5"), textOf(cut(original, 5, 5)!!))
        assertEquals(5, textOf(cut(original, 1, 5)!!).size)
    }

    @Test
    fun `what cannot be cut answers null and leaves nothing behind`() {
        val original = book(5)
        // Pages the book does not have, in whole or in part, and a stretch that is none.
        assertNull(cut(original, 4, 9))
        assertNull(cut(original, 0, 2))
        assertNull(cut(original, 3, 2))
        // More pages than the tutor is ever given: a mistake of the caller, not a request.
        assertNull(cut(book(3), 1, 400))
        // No such file, and a file that is not a PDF.
        assertNull(cut(File(temp.root, "absent.pdf"), 1, 2))
        assertNull(cut(temp.newFile().apply { writeText("Ceci n'est pas un PDF.") }, 1, 1))
        assertTrue(leftBehind().isEmpty())
    }

    @Test
    fun `a locked book is left alone, whatever its lock lets a reader do`() {
        // A password to open it, and one that only restricts what may be done with it: neither is cut.
        assertNull(cut(TestPdfs.withPassword(context, temp.newFile(), userPassword = "secret", ownerPassword = "owner"), 1, 1))
        assertNull(cut(TestPdfs.withPassword(context, temp.newFile(), userPassword = "", ownerPassword = "owner"), 1, 1))
        assertTrue(leftBehind().isEmpty())
    }

    @Test
    fun `what the file says about itself does not go with the pages`() {
        val original =
            book(4) { document ->
                document.documentInformation.title = "Mon manuel"
                document.documentInformation.author = "Une Personne"
                document.documentInformation.creator = "Scanner de Une Personne"
                document.documentInformation.producer = "Logiciel de numérisation"
                document.documentInformation.subject = "Exemplaire de Une Personne"
                document.documentInformation.keywords = "privé"
                val metadata = com.tom_roush.pdfbox.pdmodel.common.PDMetadata(document)
                metadata.importXMPMetadata("<x:xmpmeta xmlns:x='adobe:ns:meta/'><dc:creator xmlns:dc='http://purl.org/dc/elements/1.1/'>Une Personne</dc:creator></x:xmpmeta>".toByteArray())
                document.documentCatalog.metadata = metadata
            }
        assertTrue("the book names its owner", String(original.readBytes(), Charsets.ISO_8859_1).contains("Une Personne"))
        val part = cut(original, 2, 3)!!
        PDDocument.load(part).use { document ->
            val information = document.documentInformation
            assertNull(information.title)
            assertNull(information.author)
            assertNull(information.creator)
            assertNull(information.subject)
            assertNull(information.keywords)
            assertNull(document.documentCatalog.metadata)
        }
        val bytes = String(part.readBytes(), Charsets.ISO_8859_1)
        for (said in listOf("Une Personne", "Mon manuel", "Scanner", "numérisation", "privé")) assertTrue(said, !bytes.contains(said))
        // The pages themselves are all there.
        assertEquals(listOf("Page numero 2", "Page numero 3"), textOf(part))
    }

    @Test
    fun `what a person added to their copy does not go with the pages, and the links of the book stay`() {
        val original =
            book(3) { document ->
                val page = document.getPage(1)
                val note = com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText()
                note.contents = "Note de Une Personne"
                note.rectangle = PDRectangle(300f, 700f, 20f, 20f)
                val highlight = com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup(com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT)
                highlight.contents = "Passage important pour Une Personne"
                highlight.rectangle = PDRectangle(72f, 695f, 120f, 14f)
                val attachment = com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationFileAttachment()
                val file = com.tom_roush.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification()
                file.file = "brouillon.txt"
                file.embeddedFile = com.tom_roush.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile(document, ByteArrayInputStream("Brouillon joint par Une Personne".toByteArray()))
                attachment.file = file
                attachment.rectangle = PDRectangle(400f, 700f, 20f, 20f)
                val link = PDAnnotationLink()
                link.rectangle = PDRectangle(72f, 650f, 100f, 20f)
                link.destination = TestPdfs.destination(document.getPage(2), top = null)
                page.annotations = listOf(note, highlight, attachment, link)
                page.cosObject.setString(com.tom_roush.pdfbox.cos.COSName.PIECE_INFO, "Outil de Une Personne")
            }
        val before = String(original.readBytes(), Charsets.ISO_8859_1)
        for (said in listOf("Note de Une Personne", "Passage important", "Brouillon joint", "brouillon.txt", "Outil de Une Personne")) assertTrue(said, before.contains(said))

        val part = cut(original, 2, 3)!!
        val after = String(part.readBytes(), Charsets.ISO_8859_1)
        for (said in listOf("Une Personne", "Passage important", "Brouillon", "brouillon.txt")) assertTrue(said, !after.contains(said))
        PDDocument.load(part).use { document ->
            val kept = document.getPage(0).annotations
            assertEquals(1, kept.size)
            assertTrue(kept.single() is PDAnnotationLink)
            assertTrue(document.getPage(1).annotations.isEmpty())
        }
        assertEquals(listOf("Page numero 2", "Page numero 3"), textOf(part))
    }

    @Test
    fun `a link to another page of the book does not carry that page along`() {
        val original =
            book(6) { document ->
                // Page 6 is heavy: a large picture. Page 2 links to it.
                val heavy = PDImageXObject(document, ByteArrayInputStream(ByteArray(400 * 400) { (it * 31 % 251).toByte() }), null, 400, 400, 8, PDDeviceGray.INSTANCE)
                com.tom_roush.pdfbox.pdmodel.PDPageContentStream(document, document.getPage(5), com.tom_roush.pdfbox.pdmodel.PDPageContentStream.AppendMode.APPEND, false).use { it.drawImage(heavy, 50f, 50f) }
                val link = PDAnnotationLink()
                link.rectangle = PDRectangle(72f, 690f, 100f, 20f)
                link.destination = TestPdfs.destination(document.getPage(5), top = null)
                document.getPage(1).annotations = listOf(link)
            }
        assertTrue("the book holds the large picture", original.length() > 150_000)
        val part = cut(original, 2, 3)!!
        assertEquals(listOf("Page numero 2", "Page numero 3"), textOf(part))
        assertTrue("the pages weigh ${part.length()} bytes", part.length() < 50_000)
    }

    @Test
    fun `what an interrupted cut left behind is cleared by the next one`() {
        val now = 10L * 60 * 60 * 1000
        val timed = LectioChapterPages(context, kotlinx.coroutines.Dispatchers.Unconfined) { now }
        val scratch = File(context.cacheDir, "chapter-pages").apply { mkdirs() }
        val old = File(scratch, "pages-old.pdf").apply { writeText("%PDF-") }
        old.setLastModified(now - 2L * 60 * 60 * 1000)
        val recent = File(scratch, "pages-recent.pdf").apply { writeText("%PDF-") }
        recent.setLastModified(now - 60 * 1000)
        val part = runBlocking { timed.cut(book(2).path, 1, 1) }
        assertNotNull(part)
        // Only what is older than an hour goes: another cut may be running.
        assertTrue(!old.exists())
        assertTrue(recent.exists())
        recent.delete()
        part!!.delete()
    }
}
