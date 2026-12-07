package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocumentParseException
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportWarning
import io.github.benidrissa.lectio.model.SpanKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HtmlTest {
    private val parsers = LectioParsers()

    private val newsPage =
        """<!DOCTYPE html>
<html lang="fr-FR"><head>
<title>La mémoire des lecteurs progresse | Le Quotidien</title>
<meta property="og:title" content="La mémoire des lecteurs progresse">
<meta property="og:site_name" content="Le Quotidien">
<meta name="author" content="Sophie Bernard">
<meta name="description" content="Résumé court de la page.">
<script>window.dataLayer = [];</script>
<style>.x { color: red }</style>
</head><body class="home page-template">
<div id="cookie-banner" class="cookie-consent">Nous utilisons des cookies. <button>Tout accepter</button></div>
<header class="site-header"><a href="/">Le Quotidien</a><nav><ul><li><a href="/a">Actualités</a></li><li><a href="/b">Sport</a></li><li><a href="/c">Culture</a></li></ul></nav></header>
<div class="layout">
<aside class="sidebar"><h3>Les plus lus</h3><ul><li><a href="/1">Un autre article</a></li><li><a href="/2">Encore un</a></li></ul></aside>
<article class="post">
  <h1>La mémoire des lecteurs progresse</h1>
  <p class="byline">Par Sophie Bernard</p>
  <div class="share-bar"><a href="#">Partager sur Facebook</a> <a href="#">Tweeter</a></div>
  <p>Une étude publiée cette semaine montre que les lecteurs qui testent leur mémoire retiennent davantage, même après plusieurs jours, que ceux qui relisent simplement.</p>
  <figure><img src="/images/etude.jpg" alt="Des étudiants dans une bibliothèque" width="800" height="400"><figcaption>Des étudiants lors de l'expérience.</figcaption></figure>
  <p>Les chercheurs ont suivi <strong>trois cents étudiants</strong> pendant un semestre, en comparant plusieurs méthodes de révision et en mesurant les résultats à intervalles réguliers.</p>
  <h2>Ce que disent les chiffres</h2>
  <p>Le gain moyen est modeste mais constant, et il persiste lorsque l'on tient compte du temps passé sur chaque texte étudié par les participants.</p>
  <ul><li>Premier constat : le rappel actif aide.</li><li>Second constat : relire ne suffit pas.</li></ul>
  <blockquote><p>La relecture donne une illusion de maîtrise.</p></blockquote>
  <img src="/pixel.gif" width="1" height="1" alt="">
  <img src="data:image/gif;base64,R0lGODlhAQABAAAAACw=" alt="">
  <div class="related-posts"><h3>À lire aussi</h3><ul><li><a href="/x">Lire plus vite ?</a></li><li><a href="/y">Le sommeil</a></li></ul></div>
  <div class="newsletter">Abonnez-vous à notre lettre d'information <input type="email"></div>
</article>
<div id="comments" class="comments-area"><h3>Commentaires</h3><p>Premier ! Super article, merci beaucoup.</p></div>
</div>
<footer><p>© 2024 Le Quotidien. Tous droits réservés.</p><a href="/cgu">Conditions</a></footer>
<script src="/app.js"></script>
</body></html>"""

    @Test
    fun anArticleIsKeptAndTheClutterIsRemoved() {
        val doc = parsers.parseHtml(newsPage, "https://www.lequotidien.example/2024/memoire")
        val joined = doc.texts.joinToString("\n")
        assertEquals(DocFormat.WEB, doc.format)
        assertTrue(joined.contains("Une étude publiée cette semaine"))
        assertTrue(joined.contains("trois cents étudiants"))
        assertTrue(joined.contains("Le gain moyen est modeste"))
        for (clutter in listOf("cookies", "Actualités", "Les plus lus", "Un autre article", "Partager sur Facebook", "À lire aussi", "Lire plus vite", "Abonnez-vous", "Premier ! Super", "Commentaires", "Tous droits réservés", "dataLayer", "Par Sophie")) {
            assertFalse("should not contain: $clutter in\n$joined", joined.contains(clutter))
        }
    }

    @Test
    fun structureAndMetadataOfTheArticle() {
        val doc = parsers.parseHtml(newsPage, "https://www.lequotidien.example/2024/memoire")
        assertEquals("La mémoire des lecteurs progresse", doc.title)
        assertEquals("Sophie Bernard", doc.author)
        assertEquals("fr", doc.language)
        assertEquals(listOf(1 to "La mémoire des lecteurs progresse", 2 to "Ce que disent les chiffres"), doc.headings())
        assertEquals(BlockKind.HEADING, doc.blocks.first().kind)
        assertEquals(listOf("Premier constat : le rappel actif aide.", "Second constat : relire ne suffit pas."), doc.of(BlockKind.LIST_ITEM).map { it.text })
        assertEquals("La relecture donne une illusion de maîtrise.", doc.of(BlockKind.QUOTE).single().text)
        assertEquals("Des étudiants lors de l'expérience.", doc.of(BlockKind.CAPTION).single().text)
        assertTrue(doc.warnings.isEmpty())
    }

    @Test
    fun picturesCarryAbsoluteUrlsAndTrackersAreSkipped() {
        val doc = parsers.parseHtml(newsPage, "https://www.lequotidien.example/2024/memoire")
        val pictures = doc.of(BlockKind.IMAGE)
        assertEquals(listOf("https://www.lequotidien.example/images/etude.jpg"), pictures.map { it.image })
        assertEquals("Des étudiants dans une bibliothèque", pictures.single().text)
    }

    @Test
    fun inlineFormattingBecomesSpans() {
        val doc = parsers.parseHtml(newsPage, "https://www.lequotidien.example/")
        val block = doc.of(BlockKind.PARAGRAPH).first { it.text.startsWith("Les chercheurs") }
        val bold = block.spans.single { it.kind == SpanKind.BOLD }
        assertEquals("trois cents étudiants", block.text.substring(bold.start, bold.end))
    }

    private val blogPage =
        """<html lang="en"><head><title>How I learned to read slowly - Maria's Notes</title></head><body>
<div id="page"><div id="masthead"><h2 class="site-title">Maria's Notes</h2></div>
<div id="primary"><div class="entry-content">
<p>Last winter I decided to stop skimming everything. It was harder than it sounds, because the internet trains us to scan, to jump, and to leave early.</p>
<h2>The experiment</h2>
<p>For thirty days I read one long article each morning, with a pen and no phone. I wrote three sentences about each piece afterwards, and I kept the notes in a small book.</p>
<pre><code>day 1: 2 pages
day 2: 4 pages</code></pre>
<p>By the end I could recall more of what I had read, and I enjoyed it more; see <a href="/notes/method">my method</a> and <a href="https://example.org/study">the study</a>.</p>
<table><tr><th>Week</th><th>Pages</th></tr><tr><td>1</td><td>12</td></tr><tr><td>2</td><td>20</td></tr></table>
</div></div>
<div id="sidebar" class="widget-area"><h2>Archives</h2><ul><li><a href="/2023">2023</a></li><li><a href="/2022">2022</a></li></ul></div>
<div class="comments"><p>Great post!</p></div></div>
</body></html>"""

    @Test
    fun aBlogPostKeepsCodeTablesAndLinks() {
        val doc = parsers.parseHtml(blogPage, "https://blog.example/post")
        assertEquals("How I learned to read slowly", doc.title)
        assertEquals("en", doc.language)
        assertEquals(listOf(1 to "How I learned to read slowly", 2 to "The experiment"), doc.headings())
        assertEquals("day 1: 2 pages\nday 2: 4 pages", doc.of(BlockKind.CODE).single().text)
        assertEquals("Week\tPages\n1\t12\n2\t20", doc.of(BlockKind.TABLE).single().text)
        val last = doc.of(BlockKind.PARAGRAPH).first { it.text.startsWith("By the end") }
        val links = last.spans.filter { it.kind == SpanKind.LINK }
        assertEquals(listOf("my method", "the study"), links.map { last.text.substring(it.start, it.end) })
        assertEquals(listOf("https://blog.example/notes/method", "https://example.org/study"), links.map { it.href })
        val joined = doc.texts.joinToString("\n")
        assertFalse(joined.contains("Archives"))
        assertFalse(joined.contains("Great post"))
    }

    private val landingPage =
        """<html lang="en"><head><title>Deep reading and memory | Journal of Learning</title>
<meta name="citation_title" content="Deep reading and memory: a controlled study">
<meta name="citation_author" content="Roe, Jane">
<meta name="citation_author" content="Doe, John">
<meta name="citation_journal_title" content="Journal of Learning">
<meta name="citation_doi" content="10.1234/jol.2020.55">
<meta name="citation_pdf_url" content="/doi/pdf/10.1234/jol.2020.55">
<meta name="citation_abstract" content="&lt;p&gt;Readers who test themselves after reading remember more than readers who study again, and the advantage grows over several days. We report three experiments with adult learners and discuss why retrieval strengthens memory.&lt;/p&gt;">
<meta name="citation_publication_date" content="2020/05/12">
<meta property="og:description" content="Short blurb.">
</head><body><header><nav><a href="/">Home</a><a href="/browse">Browse</a></nav></header>
<main><h1>Deep reading and memory: a controlled study</h1><p class="authors">Jane Roe, John Doe</p>
<div class="access"><p>Access through your institution</p><p>Buy this article</p></div></main>
<footer>Publisher terms</footer></body></html>"""

    @Test
    fun aLandingPageGivesItsAbstractUnderAResumeHeading() {
        val doc = parsers.parseHtml(landingPage, "https://journal.example/doi/10.1234/jol.2020.55")
        assertTrue(doc.warnings.contains(ImportWarning.ABSTRACT_ONLY))
        assertEquals(2, doc.blocks.size)
        assertEquals("Résumé", doc.blocks[0].text)
        assertEquals(BlockKind.HEADING, doc.blocks[0].kind)
        assertTrue(doc.blocks[1].text.startsWith("Readers who test themselves after reading remember more"))
        assertFalse(doc.blocks[1].text.contains("<p>"))
        assertEquals("Deep reading and memory: a controlled study", doc.title)
        assertEquals("Roe, Jane; Doe, John", doc.author)
    }

    @Test
    fun scholarlyMetaHelpsFindTheFullText() {
        val meta = parsers.scholarlyMeta(landingPage, "https://journal.example/doi/10.1234/jol.2020.55")
        assertEquals("https://journal.example/doi/pdf/10.1234/jol.2020.55", meta["citation_pdf_url"])
        assertEquals("10.1234/jol.2020.55", meta["citation_doi"])
        assertEquals("10.1234/jol.2020.55", meta["doi"])
        assertEquals("Deep reading and memory: a controlled study", meta["citation_title"])
        assertEquals("Roe, Jane; Doe, John", meta["citation_author"])
        assertEquals("Journal of Learning", meta["citation_journal_title"])
        assertNull(meta["og:description"])
        assertTrue(parsers.scholarlyMeta("<html><body>rien</body></html>", null).isEmpty())
    }

    @Test
    fun aScholarlyPageWithAFullBodyIsNotReducedToItsAbstract() {
        val paragraph = "This paragraph belongs to the full text of the article and it discusses the design of the experiments, the participants, the procedure and the analysis in some detail. "
        val body = (1..6).joinToString("") { "<p>Part $it. ${paragraph.repeat(3)}</p>" }
        val html =
            """<html lang="en"><head><title>Full paper</title><meta name="citation_title" content="Full paper"><meta name="citation_doi" content="10.1/x">
<meta name="citation_abstract" content="A short abstract of the paper that explains in a couple of sentences what was done and found by the authors of the study."></head>
<body><article><h1>Full paper</h1>$body</article></body></html>"""
        val doc = parsers.parseHtml(html, "https://journal.example/full")
        assertFalse(doc.warnings.contains(ImportWarning.ABSTRACT_ONLY))
        assertTrue(doc.of(BlockKind.PARAGRAPH).size >= 6)
    }

    @Test
    fun theTitleFallsBackToTheMainHeadingThenToTheTitleTagWithoutTheSiteName() {
        val h1 = parsers.parseHtml("<html><head><title>Ignored | Site</title></head><body><article><h1>Le vrai titre</h1><p>${"Un texte assez long pour être retenu comme contenu principal de la page. ".repeat(4)}</p></article></body></html>", "https://exemple.fr/a")
        assertEquals("Le vrai titre", h1.title)
        val tag = parsers.parseHtml("<html><head><title>Un titre de page très descriptif - Monsite</title></head><body><article><p>${"Un texte assez long pour être retenu comme contenu principal de la page. ".repeat(4)}</p></article></body></html>", "https://www.monsite.fr/a")
        assertEquals("Un titre de page très descriptif", tag.title)
    }

    @Test
    fun theMainContentIsFoundByScoringWhenThereIsNoSemanticMarkup() {
        val text = "Voici un long paragraphe de contenu, avec des virgules, des idées, et assez de matière pour que le score de ce bloc dépasse celui des menus et des pieds de page. "
        val html =
            """<html><body>
<div class="menu"><a href="/1">Un</a> <a href="/2">Deux</a> <a href="/3">Trois</a> <a href="/4">Quatre</a></div>
<div class="wrapper"><div class="inner"><p>Premier. ${text.repeat(2)}</p><p>Deuxième. ${text.repeat(2)}</p><p>Troisième. ${text.repeat(2)}</p></div></div>
<div class="bottom"><a href="/a">A</a> | <a href="/b">B</a> | <a href="/c">C</a></div>
</body></html>"""
        val doc = parsers.parseHtml(html, null)
        assertEquals(3, doc.of(BlockKind.PARAGRAPH).size)
        assertFalse(doc.texts.any { it == "Un Deux Trois Quatre" })
    }

    @Test
    fun aPageWithoutTextIsEmpty() {
        try {
            parsers.parseHtml("<html><head><title>x</title></head><body><script>var a=1;</script><div></div></body></html>", null)
            fail("expected EMPTY_DOCUMENT")
        } catch (e: DocumentParseException) {
            assertEquals(ImportError.EMPTY_DOCUMENT, e.error)
        }
    }

    @Test
    fun lazyLoadedPicturesUseTheRealSource() {
        val html =
            """<html><body><article><h1>Titre</h1><p>${"Texte de l'article assez long pour être retenu par l'extraction. ".repeat(4)}</p>
<figure><img src="data:image/gif;base64,AAAA" data-src="/media/grande.jpg" srcset="/media/p.jpg 300w, /media/g.jpg 900w" alt="Une photo"></figure>
<p><img src="/media/logo-icon.png" width="40" height="40" alt="logo"></p></article></body></html>"""
        val doc = parsers.parseHtml(html, "https://exemple.fr/billet")
        assertEquals(listOf("https://exemple.fr/media/grande.jpg"), doc.of(BlockKind.IMAGE).map { it.image })
    }

    @Test
    fun aPageBuiltByScriptsFallsBackToItsStructuredData() {
        val sentence = "Une phrase du corps de l'article qui est assez longue pour compter dans le total. "
        val body = (1..4).joinToString("\n\n") { "Paragraphe $it. " + sentence.repeat(10) }
        val html =
            """<html lang="fr"><head><title>Page dynamique</title><script type="application/ld+json">{"@context":"https://schema.org","@type":"NewsArticle","headline":"Page dynamique","articleBody":"${body.replace("\n", "\\n")}"}</script></head><body><div id="root"></div><script src="app.js"></script></body></html>"""
        val doc = parsers.parseHtml(html, "https://exemple.fr/dyn")
        val paragraphs = doc.of(BlockKind.PARAGRAPH)
        assertEquals(4, paragraphs.size)
        assertTrue(paragraphs.first().text.startsWith("Paragraphe 1."))
    }
}
