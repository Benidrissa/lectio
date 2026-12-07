package io.github.benidrissa.lectio.importer

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.parsing.LectioParsers
import kotlinx.coroutines.flow.toList
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** Defects that a phone would show and the first round of tests did not: found by reading the code and by running real files. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class HardeningTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val routes = Routes()
    private val server = MockWebServer()

    @get:Rule
    val temp = TemporaryFolder()

    @Before
    fun start() {
        server.dispatcher = routes
        server.start()
    }

    @After
    fun stop() {
        runCatching { server.shutdown() }
    }

    private fun url(path: String): String = server.url(path).toString()

    private fun realImporter(documents: FakeDocuments) =
        LectioImporter(context, LectioParsers(), FakeAnalyzer(), documents, OkHttpClient(), ImporterConfig(upgradeHttp = false), NO_OCR, FakeRaster())

    @Test
    fun anAddressWrittenHttpInsideAPageIsAskedForOverHttps() {
        val asked = CopyOnWriteArrayList<String>()
        val client =
            OkHttpClient.Builder()
                .addInterceptor { chain ->
                    asked.add(chain.request().url.toString())
                    throw IOException("stop here: this test only looks at the address")
                }
                .build()
        val fetcher = HttpFetcher(client, "Lectio/1.0 (Android)", ImporterConfig(), SpaceGuard(ImporterConfig()), Messages(context))
        val failure =
            assertThrows(ImportFailure::class.java) {
                blocking { fetcher.bytes("http://cdn.example.org/figure.png", 1024, HttpFetcher.ACCEPT_IMAGE, 5) }
            }
        assertEquals(ImportError.NETWORK, failure.error)
        assertEquals(listOf("https://cdn.example.org/figure.png"), asked)
    }

    @Test
    fun aLockThatIsNotThePasswordOneIsALockedBook() {
        // The trailer names a security handler that PdfBox does not have, as Adobe's rights management does.
        val objects =
            listOf(
                "<</Type/Catalog/Pages 2 0 R>>",
                "<</Type/Pages/Kids[3 0 R]/Count 1>>",
                "<</Type/Page/Parent 2 0 R/MediaBox[0 0 612 792]>>",
                "<</Filter/EBX_HANDLER/V 4/Length 128>>",
            )
        val text = StringBuilder("%PDF-1.6\n")
        val offsets = ArrayList<Int>()
        for ((index, body) in objects.withIndex()) {
            offsets.add(text.length)
            text.append("${index + 1} 0 obj\n$body\nendobj\n")
        }
        val xref = text.length
        text.append("xref\n0 5\n0000000000 65535 f \n")
        for (offset in offsets) text.append(String.format(java.util.Locale.ROOT, "%010d 00000 n \n", offset))
        text.append("trailer\n<</Root 1 0 R/Size 5/Encrypt 4 0 R/ID[<00112233445566778899aabbccddeeff><00112233445566778899aabbccddeeff>]>>\n")
        text.append("startxref\n$xref\n%%EOF\n")
        val file = temp.newFile("drm.pdf").also { it.writeText(text.toString(), Charsets.ISO_8859_1) }
        val failure =
            assertThrows(ImportFailure::class.java) {
                blocking { PdfTextExtractor(context, Messages(context)).extract(file, temp.newFolder(), 3000, 20) { _, _ -> } }
            }
        assertEquals(ImportError.DRM_PROTECTED, failure.error)
    }

    @Test
    fun aWorkspaceInUseIsNotSweptEvenWhenItLooksOld() {
        val cache = temp.newFolder("cache")
        val running = Workspace.create(cache)
        running.root.setLastModified(System.currentTimeMillis() - 24L * 60 * 60 * 1000)
        val orphan = File(cache, "import/orphan").also { it.mkdirs() }
        File(orphan, "source.bin").writeText("left by a process that was killed")
        orphan.setLastModified(System.currentTimeMillis() - 2L * 60 * 60 * 1000)

        val next = Workspace.create(cache)
        assertTrue("an import that is running is never removed", running.root.exists())
        assertFalse("what a dead process left is", orphan.exists())
        running.delete()
        next.delete()
        assertFalse(running.root.exists())
    }

    @Test
    fun aPdfGoesThroughTheRealParsersWithItsBookmarks() {
        val sentences =
            listOf(
                listOf("La lecture active aide la mémoire parce que le lecteur se pose des questions.", "Le premier exemple concerne un élève qui prépare un examen de biologie.", "Il relit ses notes le soir et note ce qu'il croit avoir retenu."),
                listOf("Les erreurs de compréhension apparaissent quand on compare son résumé au texte.", "Une carte de ce que l'on sait déjà évite de relire ce qui est acquis.", "Cette seconde étape demande un peu de patience mais elle porte ses fruits."),
                listOf("Enfin le repos entre deux séances permet au souvenir de se consolider lentement.", "Une courte pause vaut mieux qu'une longue nuit blanche avant l'épreuve.", "Ce dernier chapitre rassemble les conseils pratiques pour la semaine entière."),
            )
        val file =
            TestPdfs.create(context, temp.newFile("livre.pdf")) { document ->
                val outline = TestPdfs.outlineOf(document)
                for (number in 1..3) {
                    val page =
                        TestPdfs.page(
                            document,
                            listOf(
                                Line("Chapitre $number", TestPdfs.bold, 20f, 72f, 700f),
                                // Different on every page, digits apart: a line that comes back on each page at the same place is a running header, and is dropped.
                                Line(sentences[number - 1][0], TestPdfs.body, 11f, 72f, 670f),
                                Line(sentences[number - 1][1], TestPdfs.body, 11f, 72f, 655f),
                                Line(sentences[number - 1][2], TestPdfs.body, 11f, 72f, 640f),
                            ),
                        )
                    outline.addLast(TestPdfs.bookmark("Chapitre $number", TestPdfs.destination(page, 72)))
                }
            }
        val documents = FakeDocuments()
        val events = blocking { realImporter(documents).importUri(Uri.fromFile(file).toString()).toList() }
        val info = events.done()
        assertEquals(DocFormat.PDF, info.format)
        assertEquals("fr", info.language)
        assertEquals(3, info.pageCount)
        val saved = documents.added.single()
        assertEquals(listOf("Chapitre 1", "Chapitre 2", "Chapitre 3"), saved.content.blocks.filter { it.kind == BlockKind.HEADING }.map { it.text })
        assertTrue(saved.content.blocks.map { "${it.kind}:${it.text.take(60)}" }.toString(), saved.content.blocks.any { it.kind == BlockKind.PARAGRAPH && "lecture active" in it.text })
        assertNotNull(saved.original)
        assertEquals("original.pdf", documents.originalNames.single())
    }

    @Test
    fun aWebPageGoesThroughTheRealParsers() {
        val paragraph = "La lecture active aide la mémoire parce que le lecteur se pose des questions pendant qu'il lit, et revient au texte. "
        routes.serve(
            "/article",
            "<html lang=\"fr\"><head><title>Lire autrement</title></head><body><article><h1>Lire autrement</h1>" +
                (1..6).joinToString("") { "<p>Paragraphe $it. $paragraph Et la suite du numéro $it, avec encore une phrase pour rester lisible.</p>" } + "</article></body></html>",
            "text/html; charset=utf-8",
        )
        val documents = FakeDocuments()
        val events = blocking { realImporter(documents).importUrl(url("/article")).toList() }
        val info = events.done()
        assertEquals(DocFormat.WEB, info.format)
        assertEquals("Lire autrement", info.title)
        assertEquals("fr", info.language)
        val blocks = documents.added.single().content.blocks
        assertTrue(blocks.map { "${it.kind}:${it.text.take(40)}" }.toString(), blocks.count { it.kind == BlockKind.PARAGRAPH } >= 6)
    }
}
