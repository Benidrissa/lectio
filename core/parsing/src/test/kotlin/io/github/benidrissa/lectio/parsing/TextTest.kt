package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocumentParseException
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.SpanKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TextTest {
    private val parsers = LectioParsers()

    private fun RawBlock.slice(kind: SpanKind): List<String> = spans.filter { it.kind == kind }.map { text.substring(it.start, it.end) }

    // ---- plain text ----

    @Test
    fun plainTextParagraphsAreSplitOnBlankLinesAndHardWrapsAreJoined() {
        val text =
            """L'art de la lecture

La lecture attentive demande du temps et de la patience, car
l'esprit doit relier chaque idée à ce que l'on sait déjà sur le
sujet, et cela ne se fait pas en un instant.

Le second paragraphe est lui aussi coupé à une largeur fixe pour
ressembler à un courrier électronique de la fin des années quatre-vingt-dix,
avec des lignes presque pleines et une dernière ligne courte.
"""
        val doc = parsers.parseText(text, "lecture.txt")
        assertEquals(DocFormat.TEXT, doc.format)
        assertEquals("L'art de la lecture", doc.title)
        assertEquals("fr", doc.language)
        val paragraphs = doc.of(BlockKind.PARAGRAPH).map { it.text }
        assertEquals(2, paragraphs.size)
        assertEquals(
            "La lecture attentive demande du temps et de la patience, car l'esprit doit relier chaque idée à ce que l'on sait déjà sur le sujet, et cela ne se fait pas en un instant.",
            paragraphs[0],
        )
        assertTrue(paragraphs[1].contains("pour ressembler à un courrier"))
        assertEquals(BlockKind.HEADING, doc.blocks.first().kind)
        assertEquals(1, doc.blocks.first().level)
    }

    @Test
    fun hyphenatedLineEndsAreRejoinedInPlainText() {
        val text =
            """Titre du document

Ce texte contient un exem-
ple de mot coupé et un autre cas, peut-
être plus délicat, ainsi qu'une ligne finale qui complète le para-
graphe proprement dit.
"""
        val paragraph = parsers.parseText(text, "t.txt").of(BlockKind.PARAGRAPH).single().text
        assertTrue(paragraph, paragraph.contains("un exemple de mot coupé"))
        assertTrue(paragraph, paragraph.contains("peut-être plus délicat"))
        assertTrue(paragraph, paragraph.contains("le paragraphe proprement"))
    }

    @Test
    fun aTextWithoutShortFirstLineHasNoTitle() {
        val doc = parsers.parseText("Ceci est une longue première ligne qui est en réalité une phrase complète avec un point final.\n\nEt un autre paragraphe.", null)
        assertNull(doc.title)
        assertEquals(2, doc.of(BlockKind.PARAGRAPH).size)
    }

    @Test
    fun chaptersAndNumberedHeadingsAreFoundInPlainText() {
        val text =
            """Un roman sans titre court mais très long à écrire pour ne pas être pris pour un titre de document ici présent.

CHAPITRE PREMIER

Il était une fois un lecteur qui ne finissait jamais ses livres, parce qu'il les relisait sans cesse.

2.1 Une section

Texte de la section avec une phrase complète. Puis une autre phrase qui suit.
"""
        val doc = parsers.parseText(text, "roman.txt")
        assertEquals(listOf("CHAPITRE PREMIER", "2.1 Une section"), doc.headings().map { it.second })
    }

    @Test
    fun plainTextListsBecomeListItems() {
        val doc = parsers.parseText("Courses\n\n- du pain\n- du lait, entier\n  ou demi-écrémé\n- des œufs\n", "liste.txt")
        assertEquals(listOf("du pain", "du lait, entier ou demi-écrémé", "des œufs"), doc.of(BlockKind.LIST_ITEM).map { it.text })
    }

    @Test
    fun lineSeparatedParagraphsStayApartWhenTheTextIsNotHardWrapped() {
        val doc = parsers.parseText("Notes\n\nPremière idée.\nDeuxième idée.\nTroisième idée.\n", "notes.txt")
        assertEquals(listOf("Première idée.", "Deuxième idée.", "Troisième idée."), doc.of(BlockKind.PARAGRAPH).map { it.text })
    }

    @Test
    fun emptyTextIsRefused() {
        try {
            parsers.parseText("  \n\n \t", "vide.txt")
            fail("expected EMPTY_DOCUMENT")
        } catch (e: DocumentParseException) {
            assertEquals(ImportError.EMPTY_DOCUMENT, e.error)
        }
    }

    // ---- Markdown ----

    private val markdown =
        """---
title: "Guide de lecture"
author: Claire Martin
lang: fr
---

# Guide de lecture

Un paragraphe avec du **gras**, de l'*italique*, du `code` et un [lien](https://exemple.org/page "titre") qui continue
sur une seconde ligne, plus ***les deux***.

## Listes

- premier
- deuxième avec **gras**
  - sous-élément
- troisième

1. un
2. deux

> Une citation sur
> deux lignes.
>
> Un second paragraphe de citation.

```kotlin
fun main() {
    println("bonjour")
}
```

| Nom | Score |
|-----|:-----:|
| Alice | **12** |
| Bob | 9 |

![une image](img.png)

Une phrase[^1] avec note.

[^1]: La note de bas de page.

---

Fin avec un <span>HTML</span> inline et une URL <https://exemple.org> automatique.
"""

    @Test
    fun markdownHeadingsListsQuotesAndCodeBecomeBlocks() {
        val doc = parsers.parseText(markdown, "guide.md")
        assertEquals("Guide de lecture", doc.title)
        assertEquals("Claire Martin", doc.author)
        assertEquals("fr", doc.language)
        assertEquals(listOf(1 to "Guide de lecture", 2 to "Listes"), doc.headings())
        assertEquals(1, doc.blocks.count { it.kind == BlockKind.HEADING && it.text == "Guide de lecture" })
        val items = doc.of(BlockKind.LIST_ITEM)
        assertEquals(listOf("premier", "deuxième avec gras", "sous-élément", "troisième", "un", "deux"), items.map { it.text })
        assertEquals(listOf(0, 0, 1, 0, 0, 0), items.map { it.level })
        assertEquals(listOf("Une citation sur deux lignes.", "Un second paragraphe de citation."), doc.of(BlockKind.QUOTE).map { it.text })
        assertEquals("fun main() {\n    println(\"bonjour\")\n}", doc.of(BlockKind.CODE).single().text)
        assertEquals("Nom\tScore\nAlice\t12\nBob\t9", doc.of(BlockKind.TABLE).single().text)
        assertEquals("La note de bas de page.", doc.of(BlockKind.FOOTNOTE).single().text)
    }

    @Test
    fun markdownInlineMarkupIsRemovedAndKeptAsSpans() {
        val doc = parsers.parseText(markdown, "guide.md")
        val paragraph = doc.of(BlockKind.PARAGRAPH).first { it.text.startsWith("Un paragraphe") }
        assertEquals("Un paragraphe avec du gras, de l'italique, du code et un lien qui continue sur une seconde ligne, plus les deux.", paragraph.text)
        assertEquals(listOf("gras", "les deux"), paragraph.slice(SpanKind.BOLD))
        assertEquals(listOf("italique", "les deux"), paragraph.slice(SpanKind.ITALIC))
        assertEquals(listOf("code"), paragraph.slice(SpanKind.CODE))
        val link = paragraph.spans.single { it.kind == SpanKind.LINK }
        assertEquals("lien", paragraph.text.substring(link.start, link.end))
        assertEquals("https://exemple.org/page", link.href)
        assertFalse(paragraph.text.contains("*"))
        assertFalse(paragraph.text.contains("["))
    }

    @Test
    fun markdownImagesAndRulesAreSkippedAndHtmlIsStripped() {
        val doc = parsers.parseText(markdown, "guide.md")
        assertTrue(doc.of(BlockKind.IMAGE).isEmpty())
        assertFalse(doc.texts.any { it.contains("img.png") || it == "---" })
        val last = doc.of(BlockKind.PARAGRAPH).last()
        assertEquals("Fin avec un HTML inline et une URL https://exemple.org automatique.", last.text)
        assertEquals("Une phrase avec note.", doc.of(BlockKind.PARAGRAPH).first { it.text.startsWith("Une phrase") }.text)
    }

    @Test
    fun markdownIsDetectedWithoutAnMdExtension() {
        val doc = parsers.parseText("# Titre\n\nUn texte avec **gras** et une liste :\n\n- a\n- b\n", "notes.txt")
        assertEquals(listOf(1 to "Titre"), doc.headings())
        assertEquals(2, doc.of(BlockKind.LIST_ITEM).size)
    }

    @Test
    fun setextHeadingsAndReferenceLinksWork() {
        val doc = parsers.parseText("Titre principal\n===============\n\nSous-titre\n----------\n\nVoir [la page][1] et [autre].\n\n[1]: https://a.example\n[autre]: https://b.example\n", "x.md")
        assertEquals(listOf(1 to "Titre principal", 2 to "Sous-titre"), doc.headings())
        val p = doc.of(BlockKind.PARAGRAPH).single()
        assertEquals("Voir la page et autre.", p.text)
        assertEquals(listOf("https://a.example", "https://b.example"), p.spans.filter { it.kind == SpanKind.LINK }.map { it.href })
    }

    @Test
    fun emphasisDoesNotEatSnakeCaseOrStrayStars() {
        val doc = parsers.parseText("# T\n\nLe fichier mon_fichier_final contient 2 * 3 = 6 et *un mot en italique avec **gras** dedans*.\n", "x.md")
        val p = doc.of(BlockKind.PARAGRAPH).single()
        assertEquals("Le fichier mon_fichier_final contient 2 * 3 = 6 et un mot en italique avec gras dedans.", p.text)
        assertEquals(listOf("un mot en italique avec gras dedans"), p.slice(SpanKind.ITALIC))
        assertEquals(listOf("gras"), p.slice(SpanKind.BOLD))
    }
}
