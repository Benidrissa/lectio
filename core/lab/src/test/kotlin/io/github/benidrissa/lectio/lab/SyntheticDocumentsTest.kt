package io.github.benidrissa.lectio.lab

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.suggestedPart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The small test that always runs, with no outside file: three documents written here (an EPUB, a text PDF with headings, an outline,
 * running headers and page numbers, and an HTML article) go through the same real pipeline as the owner's books, and the essentials
 * are asserted. A failure here means the whole chain is broken, whatever the real documents say.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SyntheticDocumentsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var pipeline: LabPipeline

    @Before
    fun setUp() {
        pipeline = LabPipeline(context, temp.newFolder("data"))
    }

    @After
    fun tearDown() {
        // Nothing to close: the database lives in memory and the folders belong to the rule.
    }

    private fun <T> run(block: suspend () -> T): T = runBlocking { withTimeout(240_000) { block() } }

    private fun importOk(file: File): Pair<DocumentInfo, DocumentContent> {
        val outcome = run { pipeline.import(file) }
        val info = assertNotNull("import failed: ${outcome.error} ${outcome.detail}", outcome.info).let { outcome.info!! }
        return info to run { pipeline.data.documents.content(info.id) }
    }

    private fun assertQuestionsTied(content: DocumentContent, info: DocumentInfo, plan: ReadingPlan, max: Int) {
        val (progress, questions) = run { pipeline.questionsFor(info.id, plan, max) }
        assertTrue("generation ended with $progress", progress is GenerationProgress.Done)
        assertTrue("some questions were written", questions.isNotEmpty())
        assertTrue("no more than asked: ${questions.size}", questions.size <= max)
        for (q in questions) {
            assertNull("question « ${q.text} »", passageProblem(content, q))
            assertTrue("inside the part", plan.covers(q.passage.block))
            assertFalse("answer is not empty", q.answer.isBlank())
        }
    }

    // --- EPUB --------------------------------------------------------------------------------------------------------------------------

    private val chapterSentences =
        listOf(
            "La lecture active consiste à se poser des questions avant d'aborder un texte et à chercher les réponses pendant la lecture.",
            "Les chercheurs ont montré que se tester améliore la mémoire à long terme davantage que relire plusieurs fois le même passage.",
            "Un survol rapide du plan et des titres permet de repérer les idées principales avant de lire en détail.",
            "Le rappel libre se définit comme l'effort de retrouver ce que l'on a lu sans regarder le texte.",
            "Les révisions espacées sont plus efficaces que les révisions regroupées en une seule séance.",
            "Contrairement à une idée répandue, relire un chapitre trois fois de suite n'apporte presque aucun bénéfice durable.",
        )

    private fun paragraph(seed: Int): String = (0 until 5).joinToString(" ") { chapterSentences[(seed + it) % chapterSentences.size] }

    private fun epub(file: File): File {
        fun xhtml(title: String, paragraphs: List<String>) =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xml:lang=\"fr\"><head><title>$title</title></head><body><h1>$title</h1>" +
                paragraphs.joinToString("") { "<p>$it</p>" } + "</body></html>"
        ZipOutputStream(file.outputStream()).use { zip ->
            fun put(name: String, text: String, stored: Boolean = false) {
                val entry = ZipEntry(name)
                if (stored) {
                    val bytes = text.toByteArray()
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = bytes.size.toLong()
                    entry.crc = java.util.zip.CRC32().also { it.update(bytes) }.value
                }
                zip.putNextEntry(entry)
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            put("mimetype", "application/epub+zip", stored = true)
            put("META-INF/container.xml", "<?xml version=\"1.0\"?><container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>")
            put(
                "OEBPS/content.opf",
                "<?xml version=\"1.0\"?><package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"id\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">" +
                    "<dc:identifier id=\"id\">lab-1</dc:identifier><dc:title>Apprendre à apprendre</dc:title><dc:creator>Camille Martin</dc:creator><dc:language>fr</dc:language></metadata>" +
                    "<manifest><item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>" +
                    "<item id=\"c1\" href=\"c1.xhtml\" media-type=\"application/xhtml+xml\"/><item id=\"c2\" href=\"c2.xhtml\" media-type=\"application/xhtml+xml\"/><item id=\"c3\" href=\"c3.xhtml\" media-type=\"application/xhtml+xml\"/></manifest>" +
                    "<spine><itemref idref=\"c1\"/><itemref idref=\"c2\"/><itemref idref=\"c3\"/></spine></package>",
            )
            put(
                "OEBPS/nav.xhtml",
                "<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><body><nav epub:type=\"toc\"><ol><li><a href=\"c1.xhtml\">Chapitre 1 : Poser des questions</a></li><li><a href=\"c2.xhtml\">Chapitre 2 : Se tester</a></li><li><a href=\"c3.xhtml\">Chapitre 3 : Réviser dans le temps</a></li></ol></nav></body></html>",
            )
            put("OEBPS/c1.xhtml", xhtml("Chapitre 1 : Poser des questions", List(4) { paragraph(it) }))
            put("OEBPS/c2.xhtml", xhtml("Chapitre 2 : Se tester", List(4) { paragraph(it + 1) }))
            put("OEBPS/c3.xhtml", xhtml("Chapitre 3 : Réviser dans le temps", List(4) { paragraph(it + 2) }))
        }
        return file
    }

    @Test
    fun anEpubKeepsItsTitleChaptersAndQuestions() {
        val (info, content) = importOk(epub(temp.newFile("livre.epub")))
        assertEquals("Apprendre à apprendre", info.title)
        assertEquals("Camille Martin", info.author)
        assertEquals("fr", info.language)
        assertEquals(DocFormat.EPUB, info.format)
        val headings = content.blocks.filter { it.kind == BlockKind.HEADING }.map { it.text }
        assertTrue("three chapter headings in $headings", headings.count { it.startsWith("Chapitre") } == 3)
        assertTrue("running text counted", info.stats.wordCount > 400)
        assertQuestionsTied(content, info, ReadingPlan(), 6)
    }

    // --- PDF ---------------------------------------------------------------------------------------------------------------------------

    private val pdfBody get() = PDType1Font.TIMES_ROMAN
    private val pdfBold get() = PDType1Font.HELVETICA_BOLD

    /** Words of the sentences, cut into lines of about 11 words, so that a paragraph fills several lines. */
    private fun wrap(text: String, perLine: Int = 11): List<String> = text.split(' ').chunked(perLine).map { it.joinToString(" ") }

    /** A book: a title page, [chapters] chapters of one page each with a numbered heading, a running header, a page number. */
    private fun pdfBook(file: File, chapters: Int, paragraphsPerPage: Int): File {
        PDFBoxResourceLoader.init(context)
        PDDocument().use { doc ->
            val outline = PDDocumentOutline().also { doc.documentCatalog.documentOutline = it }
            val pages = ArrayList<PDPage>()
            for (chapter in 1..chapters) {
                val page = PDPage(PDRectangle.LETTER)
                doc.addPage(page)
                pages.add(page)
                PDPageContentStream(doc, page).use { s ->
                    fun text(font: com.tom_roush.pdfbox.pdmodel.font.PDFont, size: Float, x: Float, y: Float, t: String) {
                        s.beginText()
                        s.setFont(font, size)
                        s.newLineAtOffset(x, y)
                        s.showText(t)
                        s.endText()
                    }
                    text(PDType1Font.HELVETICA, 9f, 72f, 760f, "Apprendre à apprendre - manuel de cours")
                    text(pdfBold, 20f, 72f, 700f, "Chapitre $chapter : Technique numéro $chapter")
                    var y = 670f
                    for (p in 0 until paragraphsPerPage) {
                        for (line in wrap(paragraph(chapter + p))) {
                            if (y < 70f) break
                            text(pdfBody, 11f, 72f, y, line)
                            y -= 13f
                        }
                        y -= 7f
                    }
                    text(PDType1Font.HELVETICA, 9f, 300f, 40f, "$chapter")
                }
            }
            for ((i, page) in pages.withIndex()) {
                val item = PDOutlineItem()
                item.title = "Chapitre ${i + 1} : Technique numéro ${i + 1}"
                item.setDestination(PDPageXYZDestination().also { it.setPage(page); it.setTop(700) })
                outline.addLast(item)
            }
            doc.documentInformation.title = "Apprendre à apprendre"
            doc.documentInformation.author = "Camille Martin"
            doc.save(file)
        }
        return file
    }

    @Test
    fun aTextPdfLosesItsPageNumbersAndRunningHeaderAndKeepsItsHeadings() {
        val (info, content) = importOk(pdfBook(temp.newFile("manuel.pdf"), chapters = 4, paragraphsPerPage = 3))
        assertEquals(DocFormat.PDF, info.format)
        assertEquals(4, info.pageCount)
        assertEquals("Apprendre à apprendre", info.title)
        assertEquals("fr", info.language)
        val headings = content.blocks.filter { it.kind == BlockKind.HEADING }.map { it.text }
        for (chapter in 1..4) assertTrue("chapter $chapter among $headings", headings.any { it.contains("Technique numéro $chapter") })
        val prose = content.blocks.filter { it.kind != BlockKind.HEADING }
        assertTrue("no block is only a page number", prose.none { it.text.trim().matches(Regex("\\d{1,4}")) })
        assertTrue("running header removed", content.blocks.none { it.text.contains("manuel de cours") && it.kind != BlockKind.HEADING })
        assertTrue("paragraphs are whole: no line break left inside", prose.none { it.text.contains('\n') })
        assertTrue("paragraphs are joined, not one block per line", prose.count { it.text.length > 300 } >= 4)
        assertQuestionsTied(content, info, ReadingPlan(), 6)
    }

    @Test
    fun aLongerPdfGetsAChapterAsThePartProposed() {
        // 28 chapters of about 360 words: over the 9 000 words that make a document too long for one sitting.
        val (info, content) = importOk(pdfBook(temp.newFile("long.pdf"), chapters = 28, paragraphsPerPage = 4))
        assertTrue("words ${info.stats.wordCount}", info.stats.wordCount > PART_WORDS)
        val part = content.suggestedPart(content.blocks.size / 2, PART_WORDS)
        assertNotNull("a part is proposed for a long document", part)
        part!!
        assertTrue("the part fits one sitting: ${part.wordCount} words", part.wordCount in 1..PART_WORDS)
        assertTrue("the part starts at a heading: « ${part.title} »", part.title.startsWith("Chapitre"))
        assertTrue(content.blocks[part.firstBlock].kind == BlockKind.HEADING)
        val plan = ReadingPlan(firstBlock = part.firstBlock, lastBlock = part.lastBlock, focus = PlanFocus.WHOLE_DOCUMENT)
        assertQuestionsTied(content, info, plan, 6)
        val suggestion = pipeline.coach.suggest(info, part, io.github.benidrissa.lectio.model.Goal.RETAIN, 30, emptyList(), 230)
        assertEquals(part.firstBlock, suggestion.plan.firstBlock)
        assertEquals(part.lastBlock, suggestion.plan.lastBlock)
    }

    // --- HTML --------------------------------------------------------------------------------------------------------------------------

    @Test
    fun anHtmlArticleLosesItsMenusAndKeepsItsTitle() {
        val html =
            "<html lang=\"fr\"><head><title>Lire mieux | Mon site</title><meta property=\"og:title\" content=\"Lire mieux et retenir plus\"></head><body>" +
                "<nav><a href=\"/\">Accueil</a> <a href=\"/blog\">Blog</a> <a href=\"/contact\">Contact</a></nav><article><h1>Lire mieux et retenir plus</h1>" +
                "<h2>Poser des questions</h2>" + List(3) { "<p>${paragraph(it)}</p>" }.joinToString("") +
                "<h2>Se tester</h2>" + List(3) { "<p>${paragraph(it + 2)}</p>" }.joinToString("") +
                "</article><footer>Copyright Mon site, tous droits réservés. Abonnez-vous à la lettre d'information.</footer></body></html>"
        val (info, content) = importOk(temp.newFile("article.html").also { it.writeText(html) })
        assertEquals("Lire mieux et retenir plus", info.title)
        assertEquals("fr", info.language)
        assertTrue("menus and footer gone", content.blocks.none { it.text.contains("Accueil") || it.text.contains("Abonnez-vous") })
        val headings = content.blocks.filter { it.kind == BlockKind.HEADING }.map { it.text }
        assertTrue("headings $headings", headings.contains("Poser des questions") && headings.contains("Se tester"))
        assertQuestionsTied(content, info, ReadingPlan(), 6)
    }
}
