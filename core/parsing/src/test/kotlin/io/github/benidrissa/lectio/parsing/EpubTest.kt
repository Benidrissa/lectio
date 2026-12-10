package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocumentParseException
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.SpanKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EpubTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val parsers = LectioParsers()

    private fun images(): File = File(temp.root, "images")

    private fun parse(builder: EpubBuilder, name: String = "book.epub") = parsers.parseEpub(builder.write(File(temp.root, name)), images())

    private fun expectError(error: ImportError, block: () -> Unit) {
        try {
            block()
            fail("expected $error")
        } catch (e: DocumentParseException) {
            assertEquals(error, e.error)
        }
    }

    // ---- EPUB 3 ----

    private fun epub3(): EpubBuilder {
        val opf =
            """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="id">urn:uuid:1234</dc:identifier>
    <dc:title>Le Petit Livre de la lecture</dc:title>
    <dc:creator>Claire Martin</dc:creator>
    <dc:creator>Paul Durand</dc:creator>
    <dc:language>fr-FR</dc:language>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="cover" href="images/cover.png" media-type="image/png" properties="cover-image"/>
    <item id="coverpage" href="cover.xhtml" media-type="application/xhtml+xml"/>
    <item id="c1" href="chapter1.xhtml" media-type="application/xhtml+xml"/>
    <item id="c2" href="text/chapter2.xhtml" media-type="application/xhtml+xml"/>
    <item id="c3" href="chapter3.xhtml" media-type="application/xhtml+xml"/>
    <item id="fig" href="images/figure%201.png" media-type="image/png"/>
  </manifest>
  <spine>
    <itemref idref="coverpage"/>
    <itemref idref="nav" linear="no"/>
    <itemref idref="c1"/>
    <itemref idref="c2"/>
    <itemref idref="c3"/>
  </spine>
</package>"""
        val nav =
            xhtml(
                """<nav epub:type="toc" id="toc"><h1>Sommaire</h1><ol>
  <li><a href="chapter1.xhtml">Chapitre un</a></li>
  <li><a href="text/chapter2.xhtml">Chapitre deux</a>
    <ol><li><a href="text/chapter2.xhtml#s21">Une section</a></li></ol></li>
  <li><a href="chapter3.xhtml">Chapitre trois</a></li>
</ol></nav>""",
            )
        val coverPage = xhtml("""<div><img src="images/cover.png" alt=""/></div>""")
        val chapter1 =
            xhtml(
                """<h1>Chapitre un</h1>
<p>Le <b>gras</b> et l'<i>italique</i> se mélangent avec <a href="https://exemple.org/page">un lien</a>, du <code>code</code> et x<sup>2</sup>.</p>
<p>Un deuxième paragraphe&nbsp;: avec une entité &amp; des espaces
    multiples   et une phrase assez longue pour dépasser quatre-vingts caractères sur une seule ligne<br/>puis la suite.</p>
<p>Rose<br/>Violette</p>
<div>Un div qui ne contient que du texte.</div>
<ul><li>Premier point<ul><li>Sous-point</li></ul></li><li>Second point</li></ul>
<blockquote><p>Une citation célèbre.</p></blockquote>
<figure><img src="images/figure%201.png" alt="Schéma du cerveau"/><figcaption>Figure 1. Le cerveau</figcaption></figure>
<table><caption>Résultats</caption><tr><th>Nom</th><th>Score</th></tr><tr><td>Alice</td><td>12</td></tr></table>
<pre>ligne 1
  ligne 2</pre>
<p>Voici une note<a epub:type="noteref" href="#n1">1</a> dans le texte.</p>
<math alttext="x^2 + y^2 = z^2"><mi>x</mi></math>
<aside epub:type="footnote" id="n1"><p>1 Texte de la note.</p></aside>
<nav epub:type="landmarks"><ol><li><a href="chapter1.xhtml">Début</a></li></ol></nav>""",
            )
        val chapter2 =
            xhtml(
                """<p>Ce chapitre n'a aucun titre dans le fichier, seulement dans la table des matières.</p>
<p id="s21">Texte de la section vingt et un qui suit sans titre non plus.</p>""",
            )
        val chapter3 = xhtml("""<h2 id="top">Chapitre trois</h2><p>Texte du troisième chapitre.</p>""")
        return EpubBuilder()
            .add("META-INF/container.xml", EpubBuilder.CONTAINER)
            .add("OEBPS/content.opf", opf)
            .add("OEBPS/nav.xhtml", nav)
            .add("OEBPS/cover.xhtml", coverPage)
            .add("OEBPS/chapter1.xhtml", chapter1)
            .add("OEBPS/text/chapter2.xhtml", chapter2)
            .add("OEBPS/chapter3.xhtml", chapter3)
            .addBytes("OEBPS/images/cover.png", EpubBuilder.PNG)
            .addBytes("OEBPS/images/figure 1.png", EpubBuilder.PNG)
    }

    @Test
    fun epub3MetadataIsRead() {
        val doc = parse(epub3())
        assertEquals("Le Petit Livre de la lecture", doc.title)
        assertEquals("Claire Martin, Paul Durand", doc.author)
        assertEquals("fr", doc.language)
        assertEquals(DocFormat.EPUB, doc.format)
        assertNotNull(doc.cover)
        assertTrue(File(images(), doc.cover!!).isFile)
    }

    @Test
    fun navigationAndCoverPagesAreDropped() {
        val doc = parse(epub3())
        assertFalse(doc.texts.any { it.contains("Sommaire") || it.contains("Début") })
        assertEquals(0, doc.of(BlockKind.IMAGE).count { it.text.isEmpty() })
        assertEquals(BlockKind.HEADING, doc.blocks.first().kind)
        assertEquals("Chapitre un", doc.blocks.first().text)
    }

    @Test
    fun blocksFollowTheMarkup() {
        val doc = parse(epub3())
        val paragraphs = doc.of(BlockKind.PARAGRAPH).map { it.text }
        assertTrue(paragraphs.toString(), paragraphs.contains("Un deuxième paragraphe : avec une entité & des espaces multiples et une phrase assez longue pour dépasser quatre-vingts caractères sur une seule ligne puis la suite."))
        assertTrue("a short line followed by a br keeps its line break", paragraphs.contains("Rose\nViolette"))
        assertTrue("a div holding only text is a paragraph", paragraphs.contains("Un div qui ne contient que du texte."))
        val items = doc.of(BlockKind.LIST_ITEM)
        assertEquals(listOf("Premier point" to 0, "Sous-point" to 1, "Second point" to 0), items.map { it.text to it.level })
        assertEquals("Une citation célèbre.", doc.of(BlockKind.QUOTE).single().text)
        assertEquals("Figure 1. Le cerveau", doc.of(BlockKind.CAPTION).first { it.text.startsWith("Figure") }.text)
        assertEquals("Nom\tScore\nAlice\t12", doc.of(BlockKind.TABLE).single().text)
        assertEquals("ligne 1\n  ligne 2", doc.of(BlockKind.CODE).single().text)
        assertEquals("x^2 + y^2 = z^2", doc.of(BlockKind.FORMULA).single().text)
        assertEquals("1 Texte de la note.", doc.of(BlockKind.FOOTNOTE).single().text)
    }

    @Test
    fun inlineFormattingBecomesSpansAtTheRightOffsets() {
        val doc = parse(epub3())
        val block = doc.of(BlockKind.PARAGRAPH).first { it.text.startsWith("Le gras") }
        assertEquals("Le gras et l'italique se mélangent avec un lien, du code et x2.", block.text)
        fun slice(kind: SpanKind) = block.spans.filter { it.kind == kind }.map { block.text.substring(it.start, it.end) }
        assertEquals(listOf("gras"), slice(SpanKind.BOLD))
        assertEquals(listOf("italique"), slice(SpanKind.ITALIC))
        assertEquals(listOf("code"), slice(SpanKind.CODE))
        assertEquals(listOf("2"), slice(SpanKind.SUPERSCRIPT))
        val link = block.spans.single { it.kind == SpanKind.LINK }
        assertEquals("un lien", block.text.substring(link.start, link.end))
        assertEquals("https://exemple.org/page", link.href)
        assertTrue(block.spans.all { it.start in 0 until it.end && it.end <= block.text.length })
    }

    @Test
    fun picturesAreCopiedUnderSafeNamesAndAltTextIsKept() {
        val doc = parse(epub3())
        val picture = doc.of(BlockKind.IMAGE).single()
        assertEquals("Schéma du cerveau", picture.text)
        val name = picture.image!!
        assertTrue(name.matches(Regex("[A-Za-z0-9_.-]+")))
        assertTrue(File(images(), name).isFile)
        assertTrue(File(images(), name).length() > 0)
    }

    @Test
    fun headingsComeFromTheTableOfContentsWhenTheFileHasNone() {
        val doc = parse(epub3())
        assertEquals(
            listOf(1 to "Chapitre un", 1 to "Chapitre deux", 2 to "Une section", 1 to "Chapitre trois"),
            doc.headings(),
        )
        val index = doc.blocks.indexOfFirst { it.text == "Chapitre deux" }
        assertTrue(doc.blocks[index + 1].text.startsWith("Ce chapitre n'a aucun titre"))
        val section = doc.blocks.indexOfFirst { it.text == "Une section" }
        assertTrue(doc.blocks[section + 1].text.startsWith("Texte de la section vingt et un"))
    }

    @Test
    fun anExistingHeadingIsNotDuplicatedAndKeepsTheLevelOfTheContents() {
        val doc = parse(epub3())
        // "Chapitre trois" is an h2 in its file but a top-level entry in the contents.
        assertEquals(1, doc.blocks.count { it.text == "Chapitre trois" })
        assertEquals(1, doc.blocks.first { it.text == "Chapitre trois" }.level)
    }

    // ---- EPUB 2 ----

    private fun epub2(): EpubBuilder {
        val opf =
            """<?xml version="1.0"?>
<package version="2.0" xmlns="http://www.idpf.org/2007/opf" unique-identifier="bookid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">
    <dc:title>Old Book</dc:title>
    <dc:creator opf:role="aut">Jane Roe</dc:creator>
    <dc:creator opf:role="trl">Someone Else</dc:creator>
    <dc:language>eng</dc:language>
    <meta name="cover" content="cover-img"/>
  </metadata>
  <manifest>
    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
    <item id="cover-img" href="cover.jpg" media-type="image/jpeg"/>
    <item id="p1" href="part1.html" media-type="application/xhtml+xml"/>
    <item id="p2" href="part2.html" media-type="application/xhtml+xml"/>
  </manifest>
  <spine toc="ncx"><itemref idref="p1"/><itemref idref="p2"/></spine>
  <guide><reference type="cover" href="cover.jpg" title="Cover"/></guide>
</package>"""
        val ncx =
            """<?xml version="1.0"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
  <navMap>
    <navPoint id="a" playOrder="1"><navLabel><text>Part One</text></navLabel><content src="part1.html"/>
      <navPoint id="b" playOrder="2"><navLabel><text>The Middle</text></navLabel><content src="part1.html#mid"/></navPoint>
    </navPoint>
    <navPoint id="c" playOrder="3"><navLabel><text>Part Two</text></navLabel><content src="part2.html"/></navPoint>
  </navMap>
</ncx>"""
        return EpubBuilder()
            .add("META-INF/container.xml", EpubBuilder.CONTAINER)
            .add("OEBPS/content.opf", opf)
            .add("OEBPS/toc.ncx", ncx)
            .add("OEBPS/part1.html", xhtml("<p>The story begins here and goes on for a while.</p><a id=\"mid\"/><p>Halfway through the part.</p>", "en"))
            .add("OEBPS/part2.html", xhtml("<h3>Part Two</h3><p>The end of the story.</p>", "en"))
            .addBytes("OEBPS/cover.jpg", EpubBuilder.PNG)
    }

    @Test
    fun epub2WithNcxAndGuideIsRead() {
        val doc = parse(epub2(), "old.epub")
        assertEquals("Old Book", doc.title)
        assertEquals("Jane Roe", doc.author)
        assertEquals("en", doc.language)
        assertNotNull(doc.cover)
        assertEquals(listOf(1 to "Part One", 2 to "The Middle", 1 to "Part Two"), doc.headings())
        assertEquals(
            listOf("Part One", "The story begins here and goes on for a while.", "The Middle", "Halfway through the part.", "Part Two", "The end of the story."),
            doc.texts,
        )
    }

    // ---- protection ----

    private fun withEncryption(xml: String): EpubBuilder = epub3().add("META-INF/encryption.xml", xml)

    @Test
    fun adobeAndOtherEncryptionIsRefused() {
        val locked =
            """<encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container" xmlns:enc="http://www.w3.org/2001/04/xmlenc#">
<enc:EncryptedData><enc:EncryptionMethod Algorithm="http://www.w3.org/2001/04/xmlenc#aes128-cbc"/><enc:CipherData><enc:CipherReference URI="OEBPS/chapter1.xhtml"/></enc:CipherData></enc:EncryptedData>
</encryption>"""
        expectError(ImportError.DRM_PROTECTED) { parse(withEncryption(locked), "locked.epub") }
    }

    @Test
    fun fontObfuscationIsNotDrm() {
        val fonts =
            """<encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container" xmlns:enc="http://www.w3.org/2001/04/xmlenc#">
<enc:EncryptedData><enc:EncryptionMethod Algorithm="http://www.idpf.org/2008/embedding"/><enc:CipherData><enc:CipherReference URI="fonts/a.otf"/></enc:CipherData></enc:EncryptedData>
<enc:EncryptedData><enc:EncryptionMethod Algorithm="http://ns.adobe.com/pdf/enc#RC"/><enc:CipherData><enc:CipherReference URI="fonts/b.otf"/></enc:CipherData></enc:EncryptedData>
</encryption>"""
        val doc = parse(withEncryption(fonts), "fonts.epub")
        assertEquals("Le Petit Livre de la lecture", doc.title)
    }

    @Test
    fun rightsAndLicenceFilesAreRefused() {
        expectError(ImportError.DRM_PROTECTED) { parse(epub3().add("META-INF/rights.xml", "<rights/>"), "r.epub") }
        expectError(ImportError.DRM_PROTECTED) { parse(epub3().add("META-INF/license.lcpl", "{}"), "l.epub") }
    }

    // ---- damage ----

    @Test
    fun aFileThatIsNotAZipIsCorrupted() {
        val file = temp.newFile("junk.epub")
        file.writeText("this is not a zip archive at all, just text")
        expectError(ImportError.CORRUPTED) { parsers.parseEpub(file, images()) }
    }

    @Test
    fun anArchiveWithoutPackageDocumentIsCorrupted() {
        expectError(ImportError.CORRUPTED) { parse(EpubBuilder().add("hello.txt", "bonjour"), "empty.epub") }
    }

    @Test
    fun aBookWithoutTextIsEmpty() {
        val opf =
            """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Vide</dc:title></metadata>
<manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="a"/></spine></package>"""
        val builder = EpubBuilder().add("META-INF/container.xml", EpubBuilder.CONTAINER).add("OEBPS/content.opf", opf).add("OEBPS/a.xhtml", xhtml("<p>   </p><div>&nbsp;</div>"))
        expectError(ImportError.EMPTY_DOCUMENT) { parse(builder, "vide.epub") }
    }

    @Test
    fun missingMimetypeAndBrokenXmlAreTolerated() {
        val opf =
            """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Cassé</dc:title></metadata>
<manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="a"/></spine></package>"""
        // Unclosed tags, a stray ampersand and an unquoted attribute.
        val broken = "<html><body><h1>Titre</h1><p>Premier <b>paragraphe sans fermeture<p>Second paragraphe & fin<br><p class=x>Troisième</body>"
        val builder = EpubBuilder().add("META-INF/container.xml", EpubBuilder.CONTAINER).add("OEBPS/content.opf", opf).add("OEBPS/a.xhtml", broken)
        val doc = parsers.parseEpub(builder.write(File(temp.root, "broken.epub"), withMimetype = false), images())
        assertEquals("Titre", doc.blocks.first().text)
        val text = doc.texts.joinToString(" | ")
        assertTrue(text, text.contains("Premier") && text.contains("Second paragraphe & fin") && text.contains("Troisième"))
    }

    @Test
    fun zipSlipEntriesCannotWriteOutsideTheImagesDirectory() {
        val opf =
            """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Evil</dc:title></metadata>
<manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="a"/></spine></package>"""
        val builder =
            EpubBuilder().add("META-INF/container.xml", EpubBuilder.CONTAINER).add("OEBPS/content.opf", opf)
                .add("OEBPS/a.xhtml", xhtml("<p>Texte</p><p><img src=\"../../../../evil.png\" alt=\"x\"/></p><div><img src=\"evil2.png\" alt=\"y\"/></div>"))
                .addBytes("../../evil.png", EpubBuilder.PNG)
                .addBytes("OEBPS/../../evil2.png", EpubBuilder.PNG)
        val doc = parse(builder, "slip.epub")
        assertTrue(doc.texts.contains("Texte"))
        val outside = temp.root.walkTopDown().filter { it.isFile && it.extension == "png" && it.parentFile.canonicalPath != images().canonicalPath }.toList()
        assertEquals(emptyList<File>(), outside)
        images().listFiles().orEmpty().forEach { assertTrue(it.name, it.name.matches(Regex("img_[0-9a-f]{12}\\.png"))) }
    }

    @Test
    fun hugePicturesAreSkipped() {
        val opf =
            """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Gros</dc:title></metadata>
<manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="a"/></spine></package>"""
        val big = ByteArray(11 * 1024 * 1024)
        val builder =
            EpubBuilder().add("META-INF/container.xml", EpubBuilder.CONTAINER).add("OEBPS/content.opf", opf)
                .add("OEBPS/a.xhtml", xhtml("<p>Texte avant</p><div><img src=\"big.png\" alt=\"énorme\"/></div><div><img src=\"small.png\" alt=\"petite\"/></div>"))
                .addBytes("OEBPS/big.png", big)
                .addBytes("OEBPS/small.png", EpubBuilder.PNG)
        val doc = parse(builder, "big.epub")
        val pictures = doc.of(BlockKind.IMAGE)
        assertEquals(listOf("petite"), pictures.map { it.text })
        assertNull(pictures.firstOrNull { it.text == "énorme" })
    }

    @Test
    fun aTocPageWithoutNavIsSkipped() {
        val opf =
            """<package xmlns="http://www.idpf.org/2007/opf" version="2.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Livre</dc:title></metadata>
<manifest><item id="t" href="toc.xhtml" media-type="application/xhtml+xml"/><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest>
<spine><itemref idref="t"/><itemref idref="a"/></spine><guide><reference type="toc" href="toc.xhtml"/></guide></package>"""
        val builder =
            EpubBuilder().add("META-INF/container.xml", EpubBuilder.CONTAINER).add("OEBPS/content.opf", opf)
                .add("OEBPS/toc.xhtml", xhtml("<h1>Table des matières</h1><p><a href=\"a.xhtml\">Premier chapitre</a></p><p><a href=\"a.xhtml#b\">Second</a></p><p><a href=\"a.xhtml#c\">Troisième</a></p>"))
                .add("OEBPS/a.xhtml", xhtml("<h1>Premier chapitre</h1><p>Contenu réel du livre qui doit rester.</p>"))
        val doc = parse(builder, "toc.epub")
        assertEquals(listOf("Premier chapitre", "Contenu réel du livre qui doit rester."), doc.texts)
    }

    private fun singleChapter(body: String): EpubBuilder {
        val opf =
            """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Un chapitre</dc:title></metadata>
<manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="a"/></spine></package>"""
        return EpubBuilder().add("META-INF/container.xml", EpubBuilder.CONTAINER).add("OEBPS/content.opf", opf).add("OEBPS/a.xhtml", xhtml(body))
    }

    @Test
    fun footnoteListsLoseTheirBacklinksAndPageBreaksDisappear() {
        val doc =
            parse(
                singleChapter(
                    """<h1>Titre</h1><p>Texte avec une note<a epub:type="noteref" href="#fn1" role="doc-noteref"><sup>1</sup></a>.<span epub:type="pagebreak" role="doc-pagebreak" id="p5" title="5">5</span> Suite du texte.</p>
<section epub:type="footnotes"><h2>Notes</h2><ol><li id="fn1" epub:type="footnote"><p>La première note. <a href="#r1" role="doc-backlink">↩</a></p></li><li id="fn2" epub:type="footnote"><p>La seconde. <a href="#r2" epub:type="backlink">retour</a></p></li></ol></section>""",
                ),
                "notes.epub",
            )
        assertEquals("Texte avec une note1. Suite du texte.", doc.of(BlockKind.PARAGRAPH).single().text)
        assertEquals(listOf("La première note.", "La seconde."), doc.of(BlockKind.FOOTNOTE).map { it.text })
        assertEquals(listOf(1 to "Titre", 2 to "Notes"), doc.headings())
    }

    @Test
    fun definitionListsAndNestedQuotesKeepTheirOrder() {
        val doc =
            parse(
                singleChapter("""<h1>Glossaire</h1><dl><dt>Mémoire</dt><dd>Capacité à retenir.</dd><dt>Oubli</dt><dd>Perte d'information.</dd></dl><blockquote><blockquote><p>Citation imbriquée.</p></blockquote></blockquote><p>Fin.</p>"""),
                "dl.epub",
            )
        assertEquals(listOf("Glossaire", "Mémoire", "Capacité à retenir.", "Oubli", "Perte d'information.", "Citation imbriquée.", "Fin."), doc.texts)
        assertEquals(BlockKind.QUOTE, doc.blocks[5].kind)
    }

    // ---- pictures that are, or are not, figures ----

    private fun withPictures(body: String, vararg names: String): EpubBuilder {
        var builder = singleChapter(body)
        for (name in names) builder = builder.addBytes("OEBPS/$name", EpubBuilder.PNG)
        return builder
    }

    @Test
    fun aFormulaKeptAsAPictureWithoutWordsIsShownNotDropped() {
        // An editor stores each formula as a picture, with no alternative text: between two paragraphs and inside a sentence.
        val doc =
            parse(
                withPictures(
                    """<p>On appelle cela la standardisation :</p><p><img class="fm-editor-equation" src="eq1.png"/></p><p>Dans cette formule, <img class="fm-editor-equation" src="eq2.png" width="20" height="18"/> est la moyenne.</p><p>Avec des mots : <img class="equation" src="eq3.png" alt="x + 1"/> suffit.</p>""",
                    "eq1.png", "eq2.png", "eq3.png",
                ),
                "formulas.epub",
            )
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.PARAGRAPH, BlockKind.PARAGRAPH), doc.blocks.map { it.kind })
        assertEquals("Dans cette formule,", doc.blocks[2].text)
        assertEquals("est la moyenne.", doc.blocks[4].text)
        // A formula that someone put into words stays in its sentence, as words.
        assertEquals("Avec des mots : x + 1 suffit.", doc.blocks[5].text)
        assertTrue(doc.of(BlockKind.IMAGE).all { File(images(), it.image!!).isFile })
    }

    @Test
    fun aPictureSetInATitleBesideItsWordsIsAnOrnament() {
        val doc =
            parse(
                withPictures(
                    """<h2><a href="#x"><img alt="Images" src="arrow.png"/> <span>Observer avant de juger</span></a></h2><p>Le texte de la section.</p><h2><img src="title.png" alt="Le titre dessiné"/></h2><p>La suite.</p>""",
                    "arrow.png", "title.png",
                ),
                "titles.epub",
            )
        assertEquals(listOf(BlockKind.HEADING, BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.PARAGRAPH), doc.blocks.map { it.kind })
        assertEquals("Observer avant de juger", doc.blocks[0].text)
        // A title that is nothing but a picture keeps it.
        assertEquals("Le titre dessiné", doc.blocks[2].text)
    }

    @Test
    fun anIllustrationSetInATitleIsKept() {
        // Not an ornament: a picture of some weight, which the title happens to hold.
        val doc =
            parse(
                singleChapter("""<h2>Le plan du site <img src="plan.png"/></h2><p>Le texte de la section.</p>""").addBytes("OEBPS/plan.png", EpubBuilder.PNG + ByteArray(6000)),
                "plan.epub",
            )
        assertEquals(listOf(BlockKind.HEADING, BlockKind.IMAGE, BlockKind.PARAGRAPH), doc.blocks.map { it.kind })
        assertEquals("Le plan du site", doc.blocks[0].text)
    }

    @Test
    fun wordsThatDescribeNothingAreNotTextOfTheBook() {
        // "image", "Figure": what a tool writes for a picture nobody described. Neither a sentence nor the name of a figure.
        val doc =
            parse(
                withPictures(
                    """<p>Avant <img class="icon" src="a.png" alt="image"/> après.</p><p><img src="b.png" alt="Figure"/></p><p><img src="c.png" alt="Courbe des ventes"/></p>""",
                    "a.png", "b.png", "c.png",
                ),
                "alts.epub",
            )
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.IMAGE), doc.blocks.map { it.kind })
        assertEquals("Avant après.", doc.blocks[0].text)
        assertEquals("", doc.blocks[1].text)
        assertEquals("Courbe des ventes", doc.blocks[2].text)
    }

    @Test
    fun thePicturesOfATableFollowItAndItsRepeatedMarksDoNot() {
        // A curve in a cell is a figure of the book; the dot printed five times to draw a rating is the table's own print.
        val dots = (1..5).joinToString("") { """<img src="dot.png"/>""" }
        val doc =
            parse(
                withPictures(
                    """<p>Avant le tableau.</p><table><tr><th>Loi</th><th>Courbe</th><th>Note</th></tr><tr><td>Normale</td><td><img src="curve.png" alt="Courbe en cloche"/></td><td>$dots</td></tr><tr><td>Uniforme</td><td><img src="flat.png"/></td><td>$dots</td></tr></table><p>Après le tableau.</p>""",
                    "curve.png", "flat.png", "dot.png",
                ),
                "table.epub",
            )
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.TABLE, BlockKind.IMAGE, BlockKind.IMAGE, BlockKind.PARAGRAPH), doc.blocks.map { it.kind })
        assertEquals("Courbe en cloche", doc.blocks[2].text)
        assertTrue(doc.blocks[1].text.contains("Normale"))
    }

    @Test
    fun svgWrappedPicturesAreCopiedToo() {
        val opf =
            """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Svg</dc:title></metadata>
<manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="a"/></spine></package>"""
        val builder =
            EpubBuilder().add("META-INF/container.xml", EpubBuilder.CONTAINER).add("OEBPS/content.opf", opf)
                .add("OEBPS/a.xhtml", xhtml("""<p>Avant</p><div><svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 10 10"><image width="10" height="10" xlink:href="pic.png"/></svg></div><p>Après</p>"""))
                .addBytes("OEBPS/pic.png", EpubBuilder.PNG)
        val doc = parse(builder, "svg.epub")
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.PARAGRAPH), doc.blocks.map { it.kind })
        assertTrue(File(images(), doc.blocks[1].image!!).isFile)
    }

    // ---- scale ----

    @Test
    fun aBookOfThreeHundredDocumentsAndABigChapterParseInSeconds() {
        val manifest = StringBuilder()
        val spine = StringBuilder()
        val builder = EpubBuilder().add("META-INF/container.xml", EpubBuilder.CONTAINER)
        val sentence = "Une phrase ordinaire de remplissage qui parle de lecture, de mémoire et de compréhension des textes. "
        for (i in 0 until 300) {
            manifest.append("""<item id="c$i" href="c$i.xhtml" media-type="application/xhtml+xml"/>""")
            spine.append("""<itemref idref="c$i"/>""")
            builder.add("OEBPS/c$i.xhtml", xhtml("<h1>Chapitre $i</h1>" + "<p>${sentence.repeat(4)}</p>".repeat(5)))
        }
        // One chapter of about 2 MB.
        manifest.append("""<item id="big" href="big.xhtml" media-type="application/xhtml+xml"/>""")
        spine.append("""<itemref idref="big"/>""")
        builder.add("OEBPS/big.xhtml", xhtml("<h1>Le grand chapitre</h1>" + "<p><b>Début</b> ${sentence.repeat(10)}</p>".repeat(1800)))
        val opf =
            """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Gros livre</dc:title></metadata>
<manifest>$manifest</manifest><spine>$spine</spine></package>"""
        builder.add("OEBPS/content.opf", opf)
        val file = builder.write(File(temp.root, "large.epub"))
        val started = System.nanoTime()
        val doc = parsers.parseEpub(file, images())
        val seconds = (System.nanoTime() - started) / 1e9
        assertTrue("took $seconds s", seconds < 20)
        assertEquals(301, doc.of(BlockKind.HEADING).size)
        assertTrue(doc.blocks.size > 3000)
    }
}
