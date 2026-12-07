package io.github.benidrissa.lectio.importer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.util.Matrix
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.parsing.LectioParsers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PdfTextExtractorTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @get:Rule
    val temp = TemporaryFolder()

    private val extractor by lazy { PdfTextExtractor(context, Messages(context)) }

    private fun extract(file: File, maxPages: Int = 3000, seen: MutableList<Int> = ArrayList()): PdfExtraction =
        blocking(timeoutMs = 120_000) { extractor.extract(file, temp.newFolder(), maxPages, 20) { page, _ -> seen.add(page) } }

    private fun failure(file: File): ImportFailure = assertThrows(ImportFailure::class.java) { extract(file) }

    @Test
    fun linesCarryTheirTextPlaceSizeAndStyle() {
        val file =
            TestPdfs.create(context, temp.newFile("style.pdf")) { document ->
                TestPdfs.page(
                    document,
                    listOf(
                        Line("Titre du chapitre", TestPdfs.bold, 20f, 72f, 700f),
                        Line("Un premier paragraphe en caractères normaux.", TestPdfs.body, 11f, 72f, 660f),
                        Line("Une ligne en italique pour l'exemple.", TestPdfs.italic, 11f, 72f, 640f),
                    ),
                )
            }
        val result = extract(file)

        assertEquals(1, result.pageCount)
        assertFalse(result.truncated)
        val page = result.pages.single()
        assertEquals(612f, page.width, 0.5f)
        assertEquals(792f, page.height, 0.5f)
        assertEquals(
            listOf("Titre du chapitre", "Un premier paragraphe en caractères normaux.", "Une ligne en italique pour l'exemple."),
            page.lines.map { it.text },
        )
        val (heading, body, italic) = page.lines
        assertEquals(20f, heading.fontSize, 0.6f)
        assertTrue(heading.bold)
        assertFalse(heading.italic)
        assertEquals(11f, body.fontSize, 0.6f)
        assertFalse(body.bold)
        assertFalse(body.italic)
        assertTrue(italic.italic)
        assertFalse(italic.bold)
        // Origin at the top left, y is the top of the line: the title is above the paragraph, 40 points higher on the page.
        assertTrue("title above body: ${heading.y} < ${body.y}", heading.y < body.y)
        assertTrue(body.y < italic.y)
        assertEquals(792f - 700f, heading.y + heading.height, 3f)
        assertEquals(72f, heading.x, 1.5f)
        assertTrue(heading.width > 80f && heading.height > 5f)
    }

    @Test
    fun aListingInAFixedWidthFontKeepsItsSpacingAndIsMeasuredFromItsFirstVisibleCharacter() {
        val courier = PDType1Font.COURIER
        // Courier at 9 points: 5.4 points a character.
        val file =
            TestPdfs.create(context, temp.newFile("code.pdf")) { document ->
                TestPdfs.page(
                    document,
                    listOf(
                        Line("Une moyenne se calcule en divisant une somme par un nombre de valeurs.", TestPdfs.body, 11f, 72f, 614f),
                        Line("Voici la fonction qui le fait, écrite en Python, avec numpy.mean en tête :", TestPdfs.body, 11f, 72f, 600f),
                        Line("def moyenne(notes):", courier, 9f, 90f, 580f),
                        // The indentation drawn as four spaces, and a comment set apart by three...
                        Line("    total = sum(notes)   # somme", courier, 9f, 90f, 569f),
                        // ...or the indentation skipped over, as most typesetters do.
                        Line("return total / len(notes)", courier, 9f, 90f + 4 * 5.4f, 558f),
                        Line("La bibliothèque numpy fait la même chose avec une seule fonction, plus rapide.", TestPdfs.body, 11f, 72f, 530f),
                        Line("Elle accepte aussi les tableaux à plusieurs dimensions et les valeurs manquantes.", TestPdfs.body, 11f, 72f, 516f),
                    ),
                )
            }
        val lines = extract(file).pages.single().lines

        assertEquals(listOf(false, false, true, true, true, false, false), lines.map { it.monospace })
        val (first, second, third) = lines.filter { it.monospace }
        assertEquals(listOf("def moyenne(notes):", "total = sum(notes)   # somme", "return total / len(notes)"), listOf(first.text, second.text, third.text))
        assertEquals(90f, first.x, 0.5f)
        assertEquals(90f + 4 * 5.4f, second.x, 0.5f)
        assertEquals(second.x, third.x, 0.5f)
        assertEquals(19 * 5.4f, first.width, 1f)

        // The same lines, given to the structurer the way the import does: one block of code, indented as on the page.
        val document = LectioParsers().structurePdf(extract(file).pages, null, null)
        assertEquals(
            listOf("def moyenne(notes):\n    total = sum(notes)   # somme\n    return total / len(notes)"),
            document.blocks.filter { it.kind == BlockKind.CODE }.map { it.text },
        )
        assertEquals(2, document.blocks.count { it.kind == BlockKind.PARAGRAPH })
    }

    @Test
    fun columnsKeepTheOrderOfTheContentStream() {
        val file =
            TestPdfs.create(context, temp.newFile("columns.pdf")) { document ->
                TestPdfs.page(
                    document,
                    listOf(
                        Line("Gauche un", TestPdfs.body, 11f, 72f, 700f),
                        Line("Gauche deux", TestPdfs.body, 11f, 72f, 680f),
                        Line("Gauche trois", TestPdfs.body, 11f, 72f, 660f),
                        Line("Droite un", TestPdfs.body, 11f, 320f, 700f),
                        Line("Droite deux", TestPdfs.body, 11f, 320f, 680f),
                        Line("Droite trois", TestPdfs.body, 11f, 320f, 660f),
                    ),
                )
            }
        val lines = extract(file).pages.single().lines
        assertEquals(
            listOf("Gauche un", "Gauche deux", "Gauche trois", "Droite un", "Droite deux", "Droite trois"),
            lines.map { it.text },
        )
        assertTrue(lines[3].x > lines[0].x + 100f)
    }

    @Test
    fun textRunningUpTheMarginIsLeftOut() {
        val file =
            TestPdfs.create(context, temp.newFile("stamp.pdf")) { document ->
                val page = TestPdfs.page(document, listOf(Line("Texte normal de la page.", TestPdfs.body, 11f, 72f, 700f)))
                PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND, true).use { stream ->
                    stream.beginText()
                    stream.setFont(TestPdfs.body, 9f)
                    stream.setTextMatrix(Matrix.getRotateInstance(Math.PI / 2, 30f, 300f))
                    stream.showText("Filigrane vertical sur la marge")
                    stream.endText()
                }
            }
        assertEquals(listOf("Texte normal de la page."), extract(file).pages.single().lines.map { it.text })
    }

    @Test
    fun progressIsReportedPageByPage() {
        val file = TestPdfs.article(context, temp.newFile("five.pdf"), pages = 5)
        val seen = ArrayList<Int>()
        val result = extract(file, seen = seen)
        assertEquals(listOf(1, 2, 3, 4, 5), seen)
        assertEquals(listOf(1, 2, 3, 4, 5), result.pages.map { it.number })
        assertTrue(result.pages[4].lines.first().text.contains("Chapitre 5"))
    }

    @Test
    fun theNumberOfPagesIsCapped() {
        val file = TestPdfs.article(context, temp.newFile("eight.pdf"), pages = 8)
        val result = extract(file, maxPages = 5)
        assertEquals(5, result.pages.size)
        assertEquals(8, result.pageCount)
        assertTrue(result.truncated)
    }

    @Test
    fun theOutlineIsReadWithLevelsPagesAndOffsetsFromTheTop() {
        val file =
            TestPdfs.create(context, temp.newFile("outline.pdf")) { document ->
                val pages = (1..6).map { TestPdfs.page(document, listOf(Line("Page $it", TestPdfs.body, 11f, 72f, 700f))) }
                val outline = TestPdfs.outlineOf(document)
                val part = TestPdfs.bookmark("Partie 1", TestPdfs.destination(pages[0], null))
                val chapterA = TestPdfs.bookmark("Chapitre A", TestPdfs.destination(pages[1], 650))
                val chapterB = TestPdfs.bookmarkByAction("Chapitre   B", TestPdfs.destination(pages[3], 500))
                val annex = TestPdfs.bookmark("Annexes", TestPdfs.destination(pages[5], null))
                outline.addLast(part)
                part.addLast(chapterA)
                part.addLast(chapterB)
                outline.addLast(annex)
            }
        val outline = extract(file).outline
        assertEquals(listOf("Partie 1", "Chapitre A", "Chapitre B", "Annexes"), outline.map { it.title })
        assertEquals(listOf(1, 2, 2, 1), outline.map { it.level })
        assertEquals(listOf(1, 2, 4, 6), outline.map { it.page })
        assertNull(outline[0].top)
        assertEquals(792f - 650f, outline[1].top ?: -1f, 0.5f)
        assertEquals(792f - 500f, outline[2].top ?: -1f, 0.5f)
        assertNull(outline[3].top)
    }

    @Test
    fun bookmarksThatPointNowhereAreSkippedAndAMissingOutlineIsEmpty() {
        val plain = TestPdfs.article(context, temp.newFile("plain.pdf"), pages = 2)
        assertTrue(extract(plain).outline.isEmpty())

        val file =
            TestPdfs.create(context, temp.newFile("broken-outline.pdf")) { document ->
                val page = TestPdfs.page(document, listOf(Line("Une page", TestPdfs.body, 11f, 72f, 700f)))
                val outline = TestPdfs.outlineOf(document)
                outline.addLast(com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem().also { it.title = "Sans destination" })
                outline.addLast(TestPdfs.bookmark("Avec destination", TestPdfs.destination(page, null)))
            }
        assertEquals(listOf("Avec destination"), extract(file).outline.map { it.title })
    }

    @Test
    fun aBigBookIsReadQuicklyWithItsOutline() {
        val chapters = 65
        val pagesInBook = 650
        val file =
            TestPdfs.create(context, temp.newFile("book.pdf")) { document ->
                val outline = TestPdfs.outlineOf(document)
                var chapter: com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem? = null
                for (number in 1..pagesInBook) {
                    val lines = ArrayList<Line>()
                    lines.add(Line("Page $number du manuel", TestPdfs.bold, 16f, 72f, 720f))
                    for (row in 0 until 8) lines.add(Line("Ligne $row de la page $number avec un peu de texte courant.", TestPdfs.body, 11f, 72f, 690f - row * 15f))
                    val page = TestPdfs.page(document, lines)
                    if ((number - 1) % 10 == 0) {
                        val item = TestPdfs.bookmark("Chapitre ${(number - 1) / 10 + 1}", TestPdfs.destination(page, 720))
                        outline.addLast(item)
                        chapter = item
                    } else if (number % 5 == 0) {
                        chapter?.addLast(TestPdfs.bookmark("Section $number", TestPdfs.destination(page, 700)))
                    }
                }
            }
        val seen = ArrayList<Int>()
        val started = System.nanoTime()
        val result = extract(file, seen = seen)
        val seconds = (System.nanoTime() - started) / 1e9
        println("PDF of $pagesInBook pages: ${"%.1f".format(seconds)} s, ${result.outline.size} bookmarks, file ${file.length() / 1024} KB")

        assertEquals(pagesInBook, result.pages.size)
        assertEquals((1..pagesInBook).toList(), seen)
        assertFalse(result.truncated)
        assertEquals(9, result.pages[0].lines.size)
        assertTrue(result.pages[649].lines.first().text.contains("Page 650"))
        assertEquals(chapters, result.outline.count { it.level == 1 })
        // 65 chapters, and a section on every fifth page (none of which opens a chapter).
        assertEquals(chapters + pagesInBook / 5, result.outline.size)
        assertEquals(pagesInBook / 5, result.outline.count { it.level == 2 })
        assertTrue(result.outline.all { it.page in 1..pagesInBook })
        assertEquals(1, result.outline.first().page)
        assertEquals(641, result.outline.last { it.level == 1 }.page)
        assertTrue("took $seconds s", seconds < 90)
    }

    @Test
    fun scansAreToldFromTextPagesAndBlankPages() {
        val file =
            TestPdfs.create(context, temp.newFile("mixed.pdf")) { document ->
                TestPdfs.page(document, listOf(Line("Une page de texte courant avec de quoi lire.", TestPdfs.body, 11f, 72f, 700f)))
                TestPdfs.page(document, emptyList(), picture = true)
                TestPdfs.page(document, emptyList())
                TestPdfs.page(document, listOf(Line("Une figure accompagnée d'une légende assez longue.", TestPdfs.body, 11f, 72f, 700f)), picture = true)
            }
        val result = extract(file)
        assertEquals(listOf(2), result.scanPages)
        assertEquals(4, result.pages.size)
        assertTrue(result.pages[1].lines.isEmpty())
    }

    @Test
    fun theDocumentInformationIsReported() {
        val file =
            TestPdfs.create(context, temp.newFile("info.pdf")) { document ->
                TestPdfs.page(document, listOf(Line("Texte", TestPdfs.body, 11f, 72f, 700f)))
                document.documentInformation.title = "L'attention en classe"
                document.documentInformation.author = "Camille Martin"
                document.documentCatalog.language = "fr-FR"
            }
        val result = extract(file)
        assertEquals("L'attention en classe", result.title)
        assertEquals("Camille Martin", result.author)
        assertEquals("fr-FR", result.language)
    }

    @Test
    fun aPasswordProtectedFileIsRefused() {
        val file = TestPdfs.withPassword(context, temp.newFile("secret.pdf"), userPassword = "secret", ownerPassword = "owner")
        assertEquals(ImportError.PASSWORD_PROTECTED, failure(file).error)
    }

    @Test
    fun aFileWhoseOwnerForbidsExtractingTheTextIsNotForced() {
        val locked = AccessPermission().also {
            it.setCanExtractContent(false)
            it.setCanExtractForAccessibility(false)
        }
        val file = TestPdfs.withPassword(context, temp.newFile("locked.pdf"), userPassword = "", ownerPassword = "owner", permission = locked)
        assertEquals(ImportError.DRM_PROTECTED, failure(file).error)
    }

    @Test
    fun aFileThatAllowsReadingAloudIsRead() {
        val accessible = AccessPermission().also {
            it.setCanExtractContent(false)
            it.setCanExtractForAccessibility(true)
        }
        val file = TestPdfs.withPassword(context, temp.newFile("accessible.pdf"), userPassword = "", ownerPassword = "owner", permission = accessible)
        assertEquals("Texte confidentiel de la page un.", extract(file).pages.single().lines.single().text)
    }

    @Test
    fun aFileThatIsNotAPdfIsCorrupted() {
        val file = temp.newFile("broken.pdf").also { it.writeText("%PDF-1.4\nthis is not really a document\n%%EOF") }
        assertEquals(ImportError.CORRUPTED, failure(file).error)
    }
}
