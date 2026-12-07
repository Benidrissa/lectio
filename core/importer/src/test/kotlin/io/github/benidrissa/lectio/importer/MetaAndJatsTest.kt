package io.github.benidrissa.lectio.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MetaAndJatsTest {
    @Test
    fun metaTagsAreReadWhateverTheirAttributeOrderAndQuotes() {
        val html =
            """<html><head>
               <META NAME="citation_pdf_url" CONTENT="/files/p.pdf">
               <meta content='Un titre &amp; un autre' name='citation_title'>
               <meta property=og:description content="Plus de 20 mots > 3 ?">
               <meta name="citation_author" content="Martin, Camille"><meta name="citation_author" content="Louis Durand">
               <meta http-equiv="refresh" content="2; url='/retrieve/next'">
               <meta charset="utf-8">
               </head></html>"""
        val tags = MetaTags.parse(html)
        assertEquals("/files/p.pdf", tags.first("citation_pdf_url"))
        assertEquals("Un titre & un autre", tags.first("citation_title"))
        assertEquals("Plus de 20 mots > 3 ?", tags.first("og:description"))
        assertEquals(listOf("Martin, Camille", "Louis Durand"), tags.all("citation_author"))
        assertNull(tags.first("citation_abstract"))
        assertEquals("https://example.org/retrieve/next", tags.refreshTarget("https://example.org/landing"))
    }

    @Test
    fun theFirstNonEmptyNameWins() {
        val tags = MetaTags.parse("<meta name=\"a\" content=\"\"><meta name=\"b\" content=\"deux\"><meta name=\"a\" content=\"un\">")
        assertEquals("un", tags.first("a"))
        assertEquals("deux", tags.first("zzz", "b"))
    }

    @Test
    fun relativeAddressesAreResolved() {
        assertEquals("https://example.org/files/p.pdf", MetaTags.resolve("https://example.org/a/b", "/files/p.pdf"))
        assertEquals("https://example.org/a/p.pdf", MetaTags.resolve("https://example.org/a/b", "p.pdf"))
        assertEquals("https://cdn.example.org/p.pdf", MetaTags.resolve("https://example.org/a/b", "https://cdn.example.org/p.pdf"))
        assertNull(MetaTags.resolve("https://example.org/a/b", " "))
        assertNull(MetaTags.resolve(null, "relative.pdf"))
    }

    private val article =
        """<?xml version="1.0" encoding="UTF-8"?>
           <!DOCTYPE article PUBLIC "-//NLM//DTD JATS (Z39.96) Journal Archiving and Interchange DTD v1.2 20190208//EN" "JATS-archivearticle1.dtd">
           <article><front><article-meta><title-group><article-title>Partage des données et citations</article-title></title-group>
           <abstract><sec><title>Contexte</title><p>Partager ses données est utile pour la communauté.</p></sec></abstract></article-meta></front>
           <body>
             <sec><title>Introduction</title>
               <p>Le partage des données de recherche profite à tous<xref ref-type="bibr" rid="B1">1</xref>, <xref ref-type="bibr" rid="B2">2</xref> et augmente la visibilité des travaux publiés dans les revues scientifiques du domaine.</p>
               <p>La formule <inline-formula><tex-math>x^2</tex-math></inline-formula> est écartée mais le texte autour reste lisible pour la personne qui lit cette section entière.</p>
             </sec>
             <sec><title>Méthode</title>
               <sec><title>Échantillon</title><p>Quatre-vingt-cinq essais cliniques ont été étudiés avec soin par les auteurs, un par un, pendant plusieurs mois de travail.</p></sec>
               <list list-type="bullet"><list-item><p>Premier point de la liste</p></list-item><list-item><p>Second point de la liste</p></list-item></list>
               <fig id="F1"><label>Figure 1</label><caption><title>Évolution des citations</title><p>Les citations augmentent avec le partage.</p></caption><graphic xlink:href="f1"/></fig>
               <table-wrap><caption><title>Un tableau</title></caption><table><tr><td>cellule</td></tr></table></table-wrap>
             </sec>
           </body><back><ref-list><ref id="B1"><mixed-citation>Une référence qui ne doit pas apparaître.</mixed-citation></ref></ref-list></back></article>"""

    @Test
    fun aJatsArticleBecomesAReadableWebArticle() {
        val html = Jats.toHtml(article, "Résumé")
        assertNotNull(html)
        val page = html.orEmpty()
        val order = listOf("<h1>", "Partage des données et citations", "<h2>", "Résumé", "Partager ses données", "Introduction", "Le partage des données", "Méthode", "Échantillon", "Quatre-vingt-cinq")
        var from = 0
        for (piece in order) {
            val at = page.indexOf(piece, from)
            assertTrue("'$piece' in order in: $page", at >= from)
            from = at
        }
        assertTrue(page.contains("Premier point de la liste"))
        assertTrue(page.contains("Évolution des citations"))
        // The calls to the bibliography, the formulas, the tables and the reference list are not text to read.
        assertFalse(page.contains("référence qui ne doit pas"))
        assertFalse(page.contains("x^2"))
        assertFalse(page.contains("cellule"))
        assertTrue(page, page.contains("profite à tous, et augmente"))
    }

    @Test
    fun aJatsArticleWithoutBodyTextIsNothing() {
        assertNull(Jats.toHtml("<article><front/><body><sec><title>Vide</title><p>Trop court.</p></sec></body></article>", "Résumé"))
        assertNull(Jats.toHtml("<article><front/></article>", "Résumé"))
        assertNull(Jats.toHtml("pas du XML du tout", "Résumé"))
    }

    @Test
    fun imageTypesAreToldFromTheirFirstBytes() {
        assertEquals("png", WebImages.imageExtension(PNG_MAGIC + ByteArray(20)))
        assertEquals("jpg", WebImages.imageExtension(JPEG_MAGIC + ByteArray(20)))
        assertEquals("gif", WebImages.imageExtension("GIF89a".toByteArray() + ByteArray(20)))
        assertEquals("webp", WebImages.imageExtension("RIFF".toByteArray() + ByteArray(4) + "WEBPVP8 ".toByteArray()))
        assertNull(WebImages.imageExtension("<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".toByteArray()))
        assertNull(WebImages.imageExtension("<html></html>".toByteArray()))
        assertNull(WebImages.imageExtension(ByteArray(0)))
    }
}
