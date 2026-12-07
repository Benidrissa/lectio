package io.github.benidrissa.lectio.importer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.SourceKind
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TextImportTest {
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

    private fun harness() = Harness(context, ImporterConfig(upgradeHttp = false, doiBase = server.url("/doi/").toString()))

    private val shared = "Le premier paragraphe du texte partagé explique pourquoi la lecture active aide la mémoire.\n\nUn second paragraphe."

    @Test
    fun sharedTextIsKeptAsATextDocument() {
        val harness = harness()
        val info = harness.run(harness.importer.importText("Un message intéressant", shared)).done()
        assertEquals(DocFormat.TEXT, info.format)
        assertEquals(SourceKind.SHARED, info.source)
        assertEquals("Un message intéressant", info.title)
        assertNull(info.sourceLabel)
        assertEquals(2, harness.documents.added.single().content.blocks.size)
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun withoutATitleTheFirstLineIsUsed() {
        val harness = harness()
        // The first line is long: the title stops at a word, near 80 characters.
        assertEquals(
            "Le premier paragraphe du texte partagé explique pourquoi la lecture active aide…",
            harness.run(harness.importer.importText(null, shared)).done().title,
        )
        assertEquals("Un court message", harness.run(harness.importer.importText(null, "Un court message\n\nEt la suite du texte.")).done().title)
        assertEquals("Le titre du fichier", harness.run(harness.importer.importText("  ", "# Le titre du fichier\n\n$shared")).done().title)
    }

    @Test
    fun aBlankTextIsEmpty() {
        val harness = harness()
        assertEquals(ImportError.EMPTY_DOCUMENT, harness.run(harness.importer.importText("Titre", "   \n  ")).failed().error)
    }

    @Test
    fun aTextThatIsOnlyALinkIsOpenedAsALink() {
        routes.serve("/a.pdf", TestPdfs.article(context, temp.newFile(), pages = 1).readBytes(), "application/pdf")
        val harness = harness()
        val info = harness.run(harness.importer.importText("Lien partagé", "  ${server.url("/a.pdf")}\n")).done()
        assertEquals(SourceKind.URL, info.source)
        assertEquals(DocFormat.PDF, info.format)
    }

    @Test
    fun aTextThatIsOnlyADoiIsLookedUp() {
        routes.serve("/doi/10.1000/xyz", "<html><body><p>Page sans rien.</p></body></html>", "text/html")
        val harness = harness()
        val failed = harness.run(harness.importer.importText(null, "doi:10.1000/xyz")).failed()
        assertEquals(ImportError.NO_OPEN_ACCESS, failed.error)
        assertEquals(1, routes.requested("/doi/10.1000/xyz").size)
    }

    @Test
    fun aTextWithALinkInsideIsJustText() {
        val harness = harness()
        val info = harness.run(harness.importer.importText("Note", "Regardez cet article très intéressant : ${server.url("/a")} et dites-moi.")).done()
        assertEquals(SourceKind.SHARED, info.source)
        assertTrue(routes.requests.isEmpty())
    }
}
