package io.github.benidrissa.lectio.importer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.ImportStage
import io.github.benidrissa.lectio.model.SourceKind
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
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
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class UrlImportTest {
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

    private fun harness(config: ImporterConfig = ImporterConfig(upgradeHttp = false), http: OkHttpClient = OkHttpClient()) = Harness(context, config, http = http)

    private fun pdf(): ByteArray = TestPdfs.article(context, temp.newFile(), pages = 2).readBytes()

    private val prose = "Le premier paragraphe de l'article explique pourquoi la lecture active aide la mémoire."

    @Test
    fun aPdfIsRecognisedByItsBytesWhateverTheServerSays() {
        routes.serve("/download", pdf(), "text/html; charset=utf-8")
        val harness = harness()
        val events = harness.run(harness.importer.importUrl(url("/download?id=12")))

        val info = events.done()
        assertEquals(DocFormat.PDF, info.format)
        assertEquals(SourceKind.URL, info.source)
        assertEquals(url("/download?id=12"), info.sourceLabel)
        assertEquals(2, info.pageCount)
        val added = harness.documents.added.single()
        assertEquals("original.pdf", harness.documents.originalNames.single())
        assertTrue(harness.documents.originalLengths.single() > 500)
        assertEquals(added.original?.name, "original.pdf")
        assertEquals(ImportStage.DOWNLOADING, events.workingStages().first())
        assertTrue(events.workingStages().containsAll(listOf(ImportStage.EXTRACTING_TEXT, ImportStage.ANALYZING, ImportStage.SAVING)))
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun theRequestIsNeutral() {
        routes.serve("/a.pdf", pdf(), "application/pdf")
        val harness = harness()
        harness.run(harness.importer.importUrl(url("/a.pdf"))).done()

        val request = routes.requested("/a.pdf").single()
        val agent = request.getHeader("User-Agent").orEmpty()
        assertTrue(agent, Regex("^Lectio/\\S+ \\(Android\\)$").matches(agent))
        assertNull(request.getHeader("Cookie"))
        assertNull(request.getHeader("Referer"))
        assertNull(request.getHeader("Authorization"))
        assertNull(request.getHeader("X-Requested-With"))
    }

    @Test
    fun noCookieIsEverSentBack() {
        routes.on("/start") { MockResponse().setResponseCode(302).setHeader("Location", url("/real.pdf")).setHeader("Set-Cookie", "session=abc; Path=/") }
        routes.on("/real.pdf") { Routes.reply(pdf(), "application/pdf") }
        val jar =
            object : CookieJar {
                private val stored = CopyOnWriteArrayList<Cookie>()

                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                    stored.addAll(cookies)
                }

                override fun loadForRequest(url: HttpUrl): List<Cookie> = stored.toList()
            }
        val harness = harness(http = OkHttpClient.Builder().cookieJar(jar).build())
        harness.run(harness.importer.importUrl(url("/start"))).done()
        assertNull(routes.requested("/real.pdf").single().getHeader("Cookie"))
    }

    @Test
    fun aRedirectIsFollowed() {
        routes.on("/short") { MockResponse().setResponseCode(302).setHeader("Location", url("/files/real.pdf")) }
        routes.serve("/files/real.pdf", pdf(), "application/pdf")
        val harness = harness()
        val info = harness.run(harness.importer.importUrl(url("/short"))).done()
        assertEquals(DocFormat.PDF, info.format)
        assertEquals(url("/short"), info.sourceLabel)
    }

    @Test
    fun aWebArticleIsSavedWithItsPictures() {
        val png = fakeImage(PNG_MAGIC)
        val jpeg = fakeImage(JPEG_MAGIC, 800)
        routes.serve(
            "/article",
            """<html lang="fr"><head><title>Un bel article</title></head><body>
               <h1>Un bel article</h1><p>$prose</p>
               <img src="/img/a.png"><p>Un deuxième paragraphe, après la première image.</p>
               <img src="/img/b.jpg"><img src="/img/missing.png"><img src="/img/tiny.gif"><img src="/img/a.png">
               </body></html>""",
            "text/html",
        )
        routes.serve("/img/a.png", png, "image/png")
        routes.serve("/img/b.jpg", jpeg, "application/octet-stream")
        routes.serve("/img/tiny.gif", "GIF89a".toByteArray(), "image/gif")
        val harness = harness()
        val events = harness.run(harness.importer.importUrl(url("/article")))

        val info = events.done()
        assertEquals(DocFormat.WEB, info.format)
        assertEquals(SourceKind.WEB_PAGE, info.source)
        assertEquals(url("/article"), info.sourceLabel)
        assertEquals("Un bel article", info.title)
        assertEquals("fr", info.language)
        val added = harness.documents.added.single()
        val pictures = added.content.blocks.filter { it.kind == io.github.benidrissa.lectio.model.BlockKind.IMAGE }
        // The one that is missing and the one that is only a tracking pixel are dropped; the repeated one is saved once.
        assertEquals(listOf("web_001.png", "web_002.jpg", "web_001.png"), pictures.map { it.image })
        assertEquals(listOf(listOf("web_001.png", "web_002.jpg")), harness.documents.imageNames.toList())
        assertEquals(6, added.content.blocks.size)
        // Two pictures were really asked for once each.
        assertEquals(1, routes.requested("/img/a.png").size)
        assertEquals(1, routes.requested("/img/b.jpg").size)
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun onlyTheFirstPicturesAreSavedAndTooBigOnesAreSkipped() {
        routes.serve(
            "/many",
            """<html><head><title>T</title></head><body><h1>Titre</h1><p>$prose</p>
               <img src="/i/1.png"><img src="/i/2.png"><img src="/i/3.png"></body></html>""",
            "text/html",
        )
        routes.serve("/i/1.png", fakeImage(PNG_MAGIC, 400), "image/png")
        routes.serve("/i/2.png", fakeImage(PNG_MAGIC, 5000), "image/png")
        routes.serve("/i/3.png", fakeImage(PNG_MAGIC, 400), "image/png")
        val harness = harness(ImporterConfig(upgradeHttp = false, maxImages = 2, maxImageBytes = 1000))
        harness.run(harness.importer.importUrl(url("/many"))).done()
        val images = harness.documents.added.single().content.blocks.mapNotNull { it.image }
        // The second is too big, the third is past the limit of two pictures.
        assertEquals(listOf("web_001.png"), images)
        assertTrue(routes.requested("/i/3.png").isEmpty())
    }

    @Test
    fun aPlainTextLinkIsATextDocument() {
        routes.serve("/notes.txt", "$prose\n\nUn autre paragraphe.", "text/plain; charset=utf-8")
        val harness = harness()
        val info = harness.run(harness.importer.importUrl(url("/notes.txt"))).done()
        assertEquals(DocFormat.TEXT, info.format)
        assertEquals(SourceKind.URL, info.source)
        assertEquals("Notes", info.title)
    }

    @Test
    fun aMissingPageIsNotFound() {
        routes.status("/gone", 410)
        val harness = harness()
        assertEquals(ImportError.NOT_FOUND, harness.run(harness.importer.importUrl(url("/nothing-here"))).failed().error)
        assertEquals(ImportError.NOT_FOUND, harness.run(harness.importer.importUrl(url("/gone"))).failed().error)
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun otherServerErrorsComeWithAShortDetail() {
        routes.status("/boom", 500)
        routes.status("/denied", 403)
        val harness = harness()
        val boom = harness.run(harness.importer.importUrl(url("/boom"))).failed()
        assertEquals(ImportError.UNKNOWN, boom.error)
        assertTrue(boom.detail.orEmpty(), boom.detail.orEmpty().contains("500"))
        val denied = harness.run(harness.importer.importUrl(url("/denied"))).failed()
        assertEquals(ImportError.UNKNOWN, denied.error)
        assertNotNull(denied.detail)
    }

    @Test
    fun noConnectionIsANetworkError() {
        val address = url("/anything")
        server.shutdown()
        val harness = harness()
        assertEquals(ImportError.NETWORK, harness.run(harness.importer.importUrl(address)).failed().error)
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun aFileLargerThanTheCapIsTooLargeWhetherOrNotTheServerSaysSo() {
        routes.serve("/big.pdf", ByteArray(5000) { 'a'.code.toByte() }, "application/pdf")
        routes.on("/chunked.pdf") { MockResponse().setHeader("Content-Type", "application/pdf").setChunkedBody(Buffer().write(ByteArray(5000) { 'a'.code.toByte() }), 512) }
        val harness = harness(ImporterConfig(upgradeHttp = false, maxFileBytes = 1000))
        assertEquals(ImportError.TOO_LARGE, harness.run(harness.importer.importUrl(url("/big.pdf"))).failed().error)
        assertEquals(ImportError.TOO_LARGE, harness.run(harness.importer.importUrl(url("/chunked.pdf"))).failed().error)
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun notEnoughFreeSpaceStopsTheDownloadBeforeItStarts() {
        routes.serve("/a.pdf", pdf(), "application/pdf")
        val harness = harness(ImporterConfig(upgradeHttp = false, freeSpace = { 1_000L }))
        assertEquals(ImportError.STORAGE_FULL, harness.run(harness.importer.importUrl(url("/a.pdf"))).failed().error)
    }

    @Test
    fun aLinkThatIsNotAnAddressIsNotFound() {
        val harness = harness()
        assertEquals(ImportError.NOT_FOUND, harness.run(harness.importer.importUrl("bonjour")).failed().error)
        assertEquals(ImportError.UNSUPPORTED_FORMAT, harness.run(harness.importer.importUrl("ftp://example.org/a.pdf")).failed().error)
    }

    @Test
    fun anHttpAddressGivenAsAUriIsOpenedAsALink() {
        routes.serve("/a.pdf", pdf(), "application/pdf")
        val harness = harness()
        val info = harness.run(harness.importer.importUri(url("/a.pdf"))).done()
        assertEquals(SourceKind.URL, info.source)
    }

    @Test
    fun theFormatDecidesNotTheAddress() {
        // A page served under a name that ends in .pdf is still a page; a PDF under .html is still a PDF.
        routes.serve("/fake.pdf", "<html><head><title>Page</title></head><body><h1>Page</h1><p>$prose</p></body></html>", "application/pdf")
        routes.serve("/real.html", pdf(), "text/html")
        val harness = harness()
        assertEquals(DocFormat.WEB, harness.run(harness.importer.importUrl(url("/fake.pdf"))).done().format)
        assertEquals(DocFormat.PDF, harness.run(harness.importer.importUrl(url("/real.html"))).done().format)
    }

    @Test
    fun aPageWithoutTitleIsNamedAfterItsFileOrItsSite() {
        routes.serve("/cours/chapitre-3-la-memoire", "<html><body><p>$prose</p></body></html>", "text/html")
        routes.serve("/index.html", "<html><body><p>$prose</p></body></html>", "text/html")
        val harness = harness()
        assertEquals("Chapitre 3 la memoire", harness.run(harness.importer.importUrl(url("/cours/chapitre-3-la-memoire"))).done().title)
        assertEquals(server.url("/").host, harness.run(harness.importer.importUrl(url("/index.html"))).done().title)
    }

    @Test
    fun cancellingTheCollectorStopsTheDownloadAndCleansUp() {
        routes.on("/slow.pdf") { MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) }
        val harness = harness()
        val events = CopyOnWriteArrayList<ImportProgress>()
        blocking {
            val job = launch(Dispatchers.Default) { harness.importer.importUrl(url("/slow.pdf")).collect { events.add(it) } }
            withTimeout(20_000) { while (routes.requested("/slow.pdf").isEmpty()) delay(20) }
            // The workspace exists while the request is waiting.
            assertTrue(harness.leftovers().isNotEmpty())
            job.cancelAndJoin()
        }
        assertTrue("no terminal event after a cancellation: $events", events.none { it is ImportProgress.Done || it is ImportProgress.Failed })
        assertTrue(harness.leftovers().isEmpty())
        assertTrue(harness.documents.added.isEmpty())
    }

    @Test
    fun aCollectorThatStopsEarlyDoesNotLeaveFilesBehind() {
        routes.serve("/a.pdf", pdf(), "application/pdf")
        val harness = harness()
        blocking {
            val job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
                harness.importer.importUrl(url("/a.pdf")).collect { if (it is ImportProgress.Working && it.stage == ImportStage.EXTRACTING_TEXT) throw kotlinx.coroutines.CancellationException("enough") }
            }
            job.start()
            job.join()
        }
        assertTrue(harness.leftovers().isEmpty())
    }
}
