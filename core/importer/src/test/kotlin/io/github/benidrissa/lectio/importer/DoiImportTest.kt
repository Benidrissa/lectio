package io.github.benidrissa.lectio.importer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportWarning
import io.github.benidrissa.lectio.model.SourceKind
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class DoiImportTest {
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

    private fun config() =
        ImporterConfig(
            upgradeHttp = false,
            fullTextMinWords = 30,
            doiBase = url("/doi/"),
            arxivBase = url("/arxiv/"),
            openAlexBase = url("/openalex/"),
            semanticScholarBase = url("/s2/"),
            europePmcBase = url("/epmc/"),
            crossrefBase = url("/crossref/"),
        )

    private fun harness() = Harness(context, config())

    private fun pdf(): ByteArray = TestPdfs.article(context, temp.newFile(), pages = 2).readBytes()

    private val abstractText =
        "Cette étude examine l'effet de la lecture active sur la mémoire à long terme chez des étudiants. " +
            "Les résultats montrent que le rappel après la lecture améliore nettement la rétention des idées principales, " +
            "mais les auteurs soulignent plusieurs limites importantes de leur protocole."

    private val fullText =
        "<html lang=\"fr\"><head><title>Un article | Revue</title>" +
            "<meta name=\"citation_title\" content=\"Un article en libre accès\">" +
            "<meta name=\"citation_author\" content=\"Martin, Camille\"><meta name=\"citation_author\" content=\"Louis Durand\"></head><body>" +
            "<h1>Un article en libre accès</h1>" +
            "<p>Le premier paragraphe du texte intégral explique le contexte de la recherche et ses objectifs principaux pour les lecteurs de la revue.</p>" +
            "<p>Le second paragraphe détaille la méthode suivie par les auteurs pendant toute l'étude, avec des exemples concrets et des chiffres précis.</p>" +
            "<img src=\"/figures/f1.png\"></body></html>"

    private fun landingWithoutFullText(extra: String = "") =
        "<html><head><title>Notice</title>$extra</head><body><h1>Notice</h1><p>Accès réservé aux abonnés.</p></body></html>"

    private fun openAlex(vararg locations: String, abstract: String? = null, title: String = "Un article ouvert"): String {
        val index =
            abstract?.split(' ')?.withIndex()?.groupBy({ it.value }, { it.index })
                ?.entries?.joinToString(",") { (word, positions) -> "\"${word.replace("\"", "")}\":[${positions.joinToString(",")}]" }
        return """{"title":"$title","open_access":{"is_oa":true},"locations":[${locations.joinToString(",")}]${if (index != null) ",\"abstract_inverted_index\":{$index}" else ""}}"""
    }

    private fun location(pdf: String?, page: String? = null) =
        """{"is_oa":true,"pdf_url":${pdf?.let { "\"$it\"" } ?: "null"},"landing_page_url":${page?.let { "\"$it\"" } ?: "null"}}"""

    @Test
    fun anArxivDoiGoesStraightToThePdf() {
        routes.serve("/arxiv/pdf/1706.03762", pdf(), "application/pdf")
        val harness = harness()
        val events = harness.run(harness.importer.importUrl("10.48550/arXiv.1706.03762"))

        val info = events.done()
        assertEquals(SourceKind.DOI, info.source)
        assertEquals("10.48550/arXiv.1706.03762", info.sourceLabel)
        assertEquals(DocFormat.PDF, info.format)
        assertTrue("nothing else was asked once the PDF was found", routes.requests.size == 1)
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun theLandingPageTellsWhereThePdfIs() {
        routes.serve(
            "/doi/10.1000/open1",
            landingWithoutFullText(
                "<meta name=\"citation_title\" content=\"Titre officiel\"><meta name=\"citation_author\" content=\"Martin, Camille\">" +
                    "<meta name=\"citation_pdf_url\" content=\"/files/paper.pdf\">",
            ),
            "text/html",
        )
        routes.serve("/files/paper.pdf", pdf(), "application/pdf")
        val harness = harness()
        // The same DOI in the forms a person may type it.
        for (typed in listOf("10.1000/open1", "doi:10.1000/open1", "https://doi.org/10.1000/open1")) {
            val info = harness.run(harness.importer.importUrl(typed)).done()
            assertEquals(typed, SourceKind.DOI, info.source)
            assertEquals("10.1000/open1", info.sourceLabel)
            assertEquals(DocFormat.PDF, info.format)
            assertEquals("Titre officiel", info.title)
            assertEquals("Camille Martin", info.author)
        }
        assertEquals("the PDF of a landing page needs no look-up service", 0, routes.requests.count { it.path.orEmpty().startsWith("/openalex") })
        assertEquals("Titre officiel", harness.parsers.pdfCalls.first().title)
    }

    @Test
    fun aLandingPageThatIsTheWholeArticleIsSavedAsAWebArticle() {
        routes.serve("/doi/10.1000/open2", fullText, "text/html")
        routes.serve("/figures/f1.png", fakeImage(PNG_MAGIC), "image/png")
        val harness = harness()
        val info = harness.run(harness.importer.importUrl("https://doi.org/10.1000/open2")).done()
        assertEquals(DocFormat.WEB, info.format)
        assertEquals(SourceKind.DOI, info.source)
        assertEquals("10.1000/open2", info.sourceLabel)
        assertEquals("Un article en libre accès", info.title)
        assertEquals("Camille Martin, Louis Durand", harness.documents.added.single().author)
        assertEquals(listOf(listOf("web_001.png")), harness.documents.imageNames.toList())
        assertFalse(harness.documents.added.single().warnings.contains(ImportWarning.ABSTRACT_ONLY))
    }

    @Test
    fun whenThePublisherBlocksTheLookUpServicesAreAsked() {
        routes.status("/doi/10.1000/open3", 403)
        routes.serve("/openalex/works/doi:10.1000/open3", openAlex(location(url("/files/oa.pdf"), url("/landing/oa"))), "application/json")
        routes.serve("/files/oa.pdf", pdf(), "application/pdf")
        val harness = harness()
        val info = harness.run(harness.importer.importUrl("10.1000/open3")).done()
        assertEquals(DocFormat.PDF, info.format)
        assertEquals("Un article ouvert", info.title)
        // Nothing but the DOI went out: no key, no e-mail address, no cookie, no identity.
        for (request in routes.requests) {
            val address = request.requestUrl.toString().lowercase()
            assertFalse(address, address.contains("mailto") || address.contains("email") || address.contains("@"))
            assertTrue(request.getHeader("Authorization") == null && request.getHeader("Cookie") == null && request.getHeader("Referer") == null)
            assertTrue(request.getHeader("User-Agent").orEmpty().startsWith("Lectio/"))
        }
        val asked = routes.requests.first { it.path.orEmpty().startsWith("/openalex") }.requestUrl.toString()
        assertTrue(asked, asked.contains("select="))
    }

    @Test
    fun aRepositoryPageThatOnlyPointsToThePdfIsFollowed() {
        routes.status("/doi/10.1000/open4", 403)
        routes.serve("/openalex/works/doi:10.1000/open4", openAlex(location(null, url("/repo/handle/1"))), "application/json")
        routes.serve("/repo/handle/1", landingWithoutFullText("<meta name=\"citation_pdf_url\" content=\"${url("/repo/bitstream/1.pdf")}\">"), "text/html")
        routes.serve("/repo/bitstream/1.pdf", pdf(), "application/pdf")
        val harness = harness()
        assertEquals(DocFormat.PDF, harness.run(harness.importer.importUrl("10.1000/open4")).done().format)
    }

    @Test
    fun semanticScholarIsTheNextToTry() {
        routes.status("/doi/10.1000/open5", 403)
        routes.status("/openalex/works/doi:10.1000/open5", 404)
        routes.serve(
            "/s2/paper/DOI:10.1000/open5",
            """{"title":"Via Semantic Scholar","isOpenAccess":true,"openAccessPdf":{"url":"${url("/files/s2.pdf")}","status":"GREEN"}}""",
            "application/json",
        )
        routes.serve("/files/s2.pdf", pdf(), "application/pdf")
        val harness = harness()
        val info = harness.run(harness.importer.importUrl("10.1000/open5")).done()
        assertEquals("Via Semantic Scholar", info.title)
        assertEquals(DocFormat.PDF, info.format)
    }

    @Test
    fun europePmcGivesTheFullTextOfAnOpenAccessPaper() {
        routes.status("/doi/10.1000/open6", 403)
        routes.status("/openalex/works/doi:10.1000/open6", 404)
        routes.status("/s2/paper/DOI:10.1000/open6", 404)
        routes.serve(
            "/epmc/search",
            """{"resultList":{"result":[{"pmcid":"PMC1817752","isOpenAccess":"Y","inEPMC":"Y","title":"Une étude en libre accès.","authorString":"Doe J, Roe R."}]}}""",
            "application/json",
        )
        routes.serve(
            "/epmc/PMC1817752/fullTextXML",
            """<?xml version="1.0"?><article><front><article-meta><title-group><article-title>Une étude en libre accès</article-title></title-group>
               <abstract><p>Un résumé court mais utile.</p></abstract></article-meta></front>
               <body><sec><title>Introduction</title>
               <p>Le premier paragraphe du texte intégral explique le contexte de la recherche<xref ref-type="bibr" rid="B1">1</xref> et ses objectifs principaux pour les lecteurs de cette revue scientifique ouverte à tous.</p></sec>
               <sec><title>Méthode</title><p>Le second paragraphe détaille la méthode suivie par les auteurs pendant toute l'étude, avec des exemples concrets, des chiffres précis et une discussion des limites rencontrées au cours du travail.</p></sec></body></article>""",
            "application/xml",
        )
        val harness = harness()
        val info = harness.run(harness.importer.importUrl("10.1000/open6")).done()
        assertEquals(DocFormat.WEB, info.format)
        assertEquals(SourceKind.DOI, info.source)
        assertEquals("Une étude en libre accès", info.title)
        assertEquals("Doe J, Roe R", harness.documents.added.single().author)
        val texts = harness.documents.added.single().content.blocks.map { it.text }
        assertTrue(texts.toString(), texts.any { it.startsWith("Le premier paragraphe") && !it.contains("1 et") })
        assertTrue(texts.contains("Introduction") && texts.contains("Méthode") && texts.contains("Résumé"))
    }

    @Test
    fun crossrefLinksAreTheLastResort() {
        routes.status("/doi/10.1000/open7", 403)
        routes.status("/openalex/works/doi:10.1000/open7", 404)
        routes.status("/s2/paper/DOI:10.1000/open7", 404)
        routes.serve("/epmc/search", """{"resultList":{"result":[]}}""", "application/json")
        routes.serve(
            "/crossref/works/10.1000/open7",
            """{"message":{"title":["Via Crossref"],"author":[{"given":"Jane","family":"Doe"}],"link":[
               {"URL":"https://api.elsevier.com/content/article/PII:1?httpAccept=text/xml","content-type":"application/pdf"},
               {"URL":"${url("/files/cr.pdf")}","content-type":"application/pdf"}]}}""",
            "application/json",
        )
        routes.serve("/files/cr.pdf", pdf(), "application/pdf")
        val harness = harness()
        val info = harness.run(harness.importer.importUrl("10.1000/open7")).done()
        assertEquals("Via Crossref", info.title)
        assertEquals("Jane Doe", info.author)
    }

    @Test
    fun whenNothingIsOpenTheAbstractOfTheLandingPageIsKept() {
        routes.serve(
            "/doi/10.1000/closed1",
            landingWithoutFullText(
                "<meta name=\"citation_title\" content=\"Un article fermé\"><meta name=\"citation_author\" content=\"Martin, Camille\">" +
                    "<meta name=\"description\" content=\"$abstractText\">",
            ),
            "text/html",
        )
        val harness = harness()
        val info = harness.run(harness.importer.importUrl("10.1000/closed1")).done()
        assertTrue(info.warnings.contains(ImportWarning.ABSTRACT_ONLY))
        assertEquals(SourceKind.DOI, info.source)
        assertEquals("10.1000/closed1", info.sourceLabel)
        assertEquals("Un article fermé", info.title)
        assertEquals("Camille Martin", info.author)
        assertEquals(DocFormat.WEB, info.format)
        val blocks = harness.documents.added.single().content.blocks
        assertEquals(listOf("Un article fermé", "Résumé"), blocks.take(2).map { it.text })
        assertEquals(abstractText, blocks[2].text)
        assertTrue(harness.documents.added.single().content.sections.any { it.role == io.github.benidrissa.lectio.model.SectionRole.ABSTRACT })
    }

    @Test
    fun theAbstractCanComeFromALookUpServiceWhenThePublisherIsBlocked() {
        routes.status("/doi/10.1000/closed2", 403)
        routes.serve("/openalex/works/doi:10.1000/closed2", openAlex(abstract = abstractText.replace(",", "").replace(".", ""), title = "Fermé mais résumé"), "application/json")
        val harness = harness()
        val info = harness.run(harness.importer.importUrl("10.1000/closed2")).done()
        assertTrue(info.warnings.contains(ImportWarning.ABSTRACT_ONLY))
        assertEquals("Fermé mais résumé", info.title)
        assertTrue(harness.documents.added.single().content.blocks[2].text.startsWith("Cette étude examine"))
    }

    @Test
    fun aClosedPaperWithNoAbstractHasNoOpenAccess() {
        routes.serve("/doi/10.1000/closed3", landingWithoutFullText(), "text/html")
        routes.serve("/openalex/works/doi:10.1000/closed3", """{"title":"Fermé","open_access":{"is_oa":false},"locations":[{"is_oa":false,"pdf_url":null}]}""", "application/json")
        routes.serve("/s2/paper/DOI:10.1000/closed3", """{"title":"Fermé","isOpenAccess":false,"openAccessPdf":{"url":"","status":"CLOSED"}}""", "application/json")
        routes.serve("/epmc/search", """{"resultList":{"result":[]}}""", "application/json")
        routes.serve("/crossref/works/10.1000/closed3", """{"message":{"title":["Fermé"]}}""", "application/json")
        val harness = harness()
        assertEquals(ImportError.NO_OPEN_ACCESS, harness.run(harness.importer.importUrl("10.1000/closed3")).failed().error)
        assertTrue(harness.documents.added.isEmpty())
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun aDoiThatDoesNotExistIsNotFound() {
        val harness = harness()
        assertEquals(ImportError.NOT_FOUND, harness.run(harness.importer.importUrl("10.1000/nothing")).failed().error)
    }

    @Test
    fun noConnectionIsANetworkError() {
        val config = config()
        server.shutdown()
        val harness = Harness(context, config)
        assertEquals(ImportError.NETWORK, harness.run(harness.importer.importUrl("10.1000/open1")).failed().error)
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun aSlowOrBrokenServiceDoesNotStopTheSearch() {
        routes.status("/doi/10.1000/open8", 403)
        routes.serve("/openalex/works/doi:10.1000/open8", "this is not json at all", "application/json")
        routes.status("/s2/paper/DOI:10.1000/open8", 429)
        routes.serve("/epmc/search", """{"resultList":{"result":[{"pmcid":"PMC9","isOpenAccess":"N"}]}}""", "application/json")
        routes.serve("/crossref/works/10.1000/open8", """{"message":{"link":[{"URL":"${url("/files/late.pdf")}","content-type":"application/pdf"}]}}""", "application/json")
        routes.serve("/files/late.pdf", pdf(), "application/pdf")
        val harness = harness()
        assertEquals(DocFormat.PDF, harness.run(harness.importer.importUrl("10.1000/open8")).done().format)
        assertNotNull(routes.requested("/s2/paper/DOI:10.1000/open8").firstOrNull())
    }
}
