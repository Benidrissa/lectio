package io.github.benidrissa.lectio.feature.reader

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.Section
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.SpanKind
import io.github.benidrissa.lectio.model.TextSpan
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.runBlocking

/** A long document with a chapter heading every [sectionEvery] blocks and three-sentence paragraphs in between, [pageEvery] blocks to a page of the book. */
internal fun syntheticContent(blockCount: Int, sectionEvery: Int = 80, pageEvery: Int = 20): DocumentContent {
    val blocks = ArrayList<Block>(blockCount)
    val sections = ArrayList<Section>()
    var first = 0
    var title = ""
    var words = 0

    fun close(last: Int) {
        if (last >= first) sections.add(Section(sections.size, title, if (title.isEmpty()) 0 else 1, SectionRole.BODY, first, last, words))
    }
    for (i in 0 until blockCount) {
        val heading = i % sectionEvery == 0
        if (heading) {
            close(i - 1)
            title = "Chapitre ${i / sectionEvery + 1}"
            first = i
            words = 0
        }
        val text = if (heading) title else "Première phrase du bloc $i. Deuxième phrase du bloc $i. Troisième phrase du bloc $i."
        val starts = if (heading) listOf(0) else listOf(0, text.indexOf("Deuxième"), text.indexOf("Troisième"))
        blocks.add(
            Block(
                index = i,
                kind = if (heading) BlockKind.HEADING else BlockKind.PARAGRAPH,
                text = text,
                sentenceStarts = starts,
                level = if (heading) 1 else 0,
                section = sections.size,
                page = 1 + i / pageEvery,
            ),
        )
        if (!heading) words += 12
    }
    close(blockCount - 1)
    return DocumentContent(blocks, sections)
}

/** Adds a document with this content to the graph's library and returns it. */
internal fun FakeGraph.addDocument(id: String, content: DocumentContent, original: String? = null): DocumentInfo {
    val info =
        Samples.article().copy(
            id = id,
            title = "Manuel de cours",
            originalPath = original,
            stats = Samples.article().stats.copy(wordCount = content.sections.sumOf { it.wordCount }, sectionCount = content.sections.size),
        )
    documents.contents[id] = content
    documents.all.value = documents.all.value + info
    return info
}

/** Starts a session on the sample article with this plan and returns its id. */
internal fun FakeGraph.startSession(plan: ReadingPlan, minutes: Int = 15, documentId: String = Samples.ARTICLE_ID): Long =
    runBlocking { sessions.start(documentId, io.github.benidrissa.lectio.model.DocType.SCIENTIFIC_ARTICLE, Goal.UNDERSTAND, minutes, plan, "test").id }

/** A document with every kind of block and inline formatting, for the looks of the reader. */
internal fun richContent(): DocumentContent {
    val texts =
        listOf(
            Triple(BlockKind.HEADING, 1, "Lire pour comprendre"),
            Triple(BlockKind.PARAGRAPH, 0, "Le survol aide à retenir l'essentiel. Voir l'étude en ligne pour H2O et x2. Il garde un rythme constant, sans promesse de vitesse."),
            Triple(BlockKind.HEADING, 2, "Méthode"),
            Triple(BlockKind.LIST_ITEM, 0, "Lire le titre et le résumé."),
            Triple(BlockKind.LIST_ITEM, 1, "Repérer les mots en gras."),
            Triple(BlockKind.QUOTE, 0, "Ce mode retient l'essentiel, pas les détails."),
            Triple(BlockKind.CODE, 0, "score = bonnes_reponses / total  # un calcul très long qui dépasse la largeur de l'écran du téléphone"),
            Triple(BlockKind.TABLE, 0, "Groupe\tScore\tRemarque\nSurvol\t12\tidées principales\nLecture\t14\ttout le texte"),
            Triple(BlockKind.FORMULA, 0, "g = (M1 − M2) / SD"),
            Triple(BlockKind.CAPTION, 0, "Figure 2. Scores moyens selon la condition."),
            Triple(BlockKind.FOOTNOTE, 0, "1. Les scores sont des moyennes sur trente-deux étudiants."),
            Triple(BlockKind.REFERENCE, 0, "Duggan, G. B., et Payne, S. J. (2009). Text skimming. JEP: Applied, 15(3)."),
        )
    val blocks =
        texts.mapIndexed { i, (kind, level, text) ->
            fun at(word: String, offset: Int = 0, length: Int = word.length) = text.indexOf(word) + offset to text.indexOf(word) + offset + length
            val spans =
                if (i == 1) {
                    listOf(
                        TextSpan(at("survol").first, at("survol").second, SpanKind.BOLD),
                        TextSpan(at("retenir").first, at("retenir").second, SpanKind.ITALIC),
                        TextSpan(at("l'étude en ligne").first, at("l'étude en ligne").second, SpanKind.LINK, "https://exemple.org/etude"),
                        TextSpan(at("H2O", 1, 1).first, at("H2O", 1, 1).second, SpanKind.SUBSCRIPT),
                        TextSpan(at("x2", 1, 1).first, at("x2", 1, 1).second, SpanKind.SUPERSCRIPT),
                        TextSpan(at("rythme constant").first, at("rythme constant").second, SpanKind.CODE),
                    )
                } else {
                    emptyList()
                }
            Block(
                index = i,
                kind = kind,
                text = text,
                sentenceStarts = if (kind == BlockKind.PARAGRAPH) listOf(0, text.indexOf("Voir"), text.indexOf("Il garde")) else listOf(0),
                level = level,
                section = if (i < 2) 0 else 1,
                spans = spans,
                page = 3,
            )
        }
    return DocumentContent(
        blocks,
        listOf(
            Section(0, "Lire pour comprendre", 1, SectionRole.BODY, 0, 1, 20),
            Section(1, "Méthode", 2, SectionRole.METHODS, 2, blocks.lastIndex, 20),
        ),
    )
}

/** A page of a programming book: a paragraph, a Python listing, a paragraph, a Java listing. */
internal fun codeContent(): DocumentContent {
    val python =
        """
        from collections import Counter

        def word_counts(lines):
            # one line per title
            for line in lines:
                print(f"{line['title']}: {len(line['words'])}")
            return Counter(w["id"] for w in lines)  # by id
        """.trimIndent()
    val java =
        """
        public class Hello {
            // says hello
            public static void main(String[] args) {
                int n = 42; /* the answer */
                System.out.println("Hello, " + args[0]);
            }
        }
        """.trimIndent()
    val first = "Un programme court se lit comme une recette. Chaque ligne fait une seule chose. Voici une première fonction."
    val second = "La même idée en Java demande une classe. Le compilateur vérifie les types avant l'exécution."
    val texts =
        listOf(
            Triple(BlockKind.HEADING, 1, "Compter les mots"),
            Triple(BlockKind.PARAGRAPH, 0, first),
            Triple(BlockKind.CODE, 0, python),
            Triple(BlockKind.PARAGRAPH, 0, second),
            Triple(BlockKind.CODE, 0, java),
        )
    val blocks =
        texts.mapIndexed { i, (kind, level, text) ->
            val starts =
                when (text) {
                    first -> listOf(0, text.indexOf("Chaque ligne"), text.indexOf("Voici"))
                    second -> listOf(0, text.indexOf("Le compilateur"))
                    else -> listOf(0)
                }
            Block(index = i, kind = kind, text = text, sentenceStarts = starts, level = level, section = 0, page = 12)
        }
    return DocumentContent(blocks, listOf(Section(0, "Compter les mots", 1, SectionRole.BODY, 0, blocks.lastIndex, 40)))
}
