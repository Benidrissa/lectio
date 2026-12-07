package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocStats
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ImportWarning
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.SessionRating
import io.github.benidrissa.lectio.model.SessionRecord
import io.github.benidrissa.lectio.model.SourceKind
import io.github.benidrissa.lectio.model.TextSpan
import io.github.benidrissa.lectio.text.ContentBuilder

/** A small way to write documents in tests: the real [ContentBuilder] numbers the blocks and finds sentences and sections. */
internal class DocBuilder(private val language: String = "fr") {
    private val raw = ArrayList<RawBlock>()

    fun h(level: Int, text: String) = add(BlockKind.HEADING, text, level)

    fun p(text: String, spans: List<TextSpan> = emptyList()) = add(BlockKind.PARAGRAPH, text, spans = spans)

    fun li(text: String) = add(BlockKind.LIST_ITEM, text)

    fun quote(text: String) = add(BlockKind.QUOTE, text)

    fun caption(text: String) = add(BlockKind.CAPTION, text)

    fun image(alt: String = "") = raw.add(RawBlock(BlockKind.IMAGE, alt, image = "img.png"))

    fun formula(text: String = "E = mc^2") = add(BlockKind.FORMULA, text)

    fun table(text: String = "a\tb\n1\t2") = add(BlockKind.TABLE, text)

    fun code(text: String = "val x = 1") = add(BlockKind.CODE, text)

    fun footnote(text: String) = add(BlockKind.FOOTNOTE, text)

    fun ref(text: String) = add(BlockKind.REFERENCE, text)

    private fun add(kind: BlockKind, text: String, level: Int = 0, spans: List<TextSpan> = emptyList()) {
        raw.add(RawBlock(kind, text, level, spans))
    }

    fun build(): DocumentContent = ContentBuilder.build(raw, language)
}

internal fun doc(language: String = "fr", block: DocBuilder.() -> Unit): DocumentContent = DocBuilder(language).apply(block).build()

private val neutralSentences =
    listOf(
        "Le groupe observe les variations du système pendant plusieurs semaines.",
        "Les mesures sont rassemblées dans un tableau commun et relues par une seconde personne.",
        "Chaque élément du panneau porte un numéro qui permet de le retrouver rapidement.",
        "La surface totale couvre environ la moitié du terrain disponible.",
        "Les équipes de terrain notent la température et l'humidité chaque matin.",
        "Une carte récente montre la répartition des zones concernées.",
        "Le matériel reste stocké dans un local fermé près de l'entrée principale.",
        "Trois sites voisins partagent la même organisation et le même calendrier.",
        "Les volumes annuels restent stables depuis le début de la période étudiée.",
        "Un responsable relit les fiches avant leur envoi au service central.",
    )

/** About [words] words of neutral text: none of the clues the type detector looks for. */
internal fun filler(words: Int, offset: Int = 0): String {
    val out = StringBuilder()
    var count = 0
    var i = offset
    while (count < words) {
        val sentence = neutralSentences[i % neutralSentences.size]
        if (out.isNotEmpty()) out.append(' ')
        out.append(sentence)
        count += sentence.split(' ').size
        i++
    }
    return out.toString()
}

internal fun DocBuilder.fillerParagraphs(count: Int, wordsEach: Int = 60, offset: Int = 0) {
    for (i in 0 until count) p(filler(wordsEach, offset + i))
}

/** A document the way the library holds it, built from figures, for the tests of the suggestions. */
internal fun info(
    type: DocType,
    words: Int,
    hasAbstract: Boolean = true,
    hasConclusion: Boolean = true,
    figures: Int = 3,
    headings: Int = 12,
    paragraphs: Int = 60,
    warnings: Set<ImportWarning> = emptySet(),
    detected: DocType = type,
) =
    DocumentInfo(
        id = "doc",
        title = "Document",
        format = DocFormat.PDF,
        source = SourceKind.FILE,
        docType = type,
        detectedType = detected,
        stats =
            DocStats(
                wordCount = words,
                sectionCount = headings,
                headingCount = headings,
                paragraphCount = paragraphs,
                figureCount = figures,
                headingsPer1000Words = if (words > 0) headings * 1000f / words else 0f,
                hasAbstract = hasAbstract,
                hasConclusion = hasConclusion,
                hasReferences = true,
            ),
        addedAt = 0,
        warnings = warnings,
    )

private var nextSessionId = 1L

internal fun session(
    type: DocType,
    goal: Goal,
    minutes: Int,
    plan: ReadingPlan,
    rating: SessionRating?,
    startedAt: Long = 1_000L * nextSessionId,
) = SessionRecord(
    id = nextSessionId++,
    documentId = "doc",
    docType = type,
    goal = goal,
    minutes = minutes,
    plan = plan,
    ruleId = null,
    startedAt = startedAt,
    rating = rating,
)

/** The words that name parts of a document: a suggestion may only use them when the document has the part. */
internal val partWords = listOf("résumé", "figure", "conclusion", "synthèse", "recommandation", "légende")

/** A course textbook of about [chapters] x [blocksPerChapter] blocks, English, with the rubrics a course repeats in every chapter. */
internal fun bigTextbook(chapters: Int, blocksPerChapter: Int): DocumentContent {
    val raw = ArrayList<RawBlock>(chapters * blocksPerChapter + 10)
    raw.add(RawBlock(BlockKind.HEADING, "Biology for Beginners", 1))
    for (c in 1..chapters) {
        raw.add(RawBlock(BlockKind.HEADING, "Chapter $c Cell Structure", 1))
        raw.add(RawBlock(BlockKind.HEADING, "Learning Objectives", 2))
        var made = 2
        var section = 1
        while (made < blocksPerChapter - 8) {
            if ((made - 2) % 120 == 0) raw.add(RawBlock(BlockKind.HEADING, "$c.$section Studying Cells ${section}", 2)).also { section++ }
            val kind = made % 25
            when {
                kind == 7 -> raw.add(RawBlock(BlockKind.IMAGE, "", image = "fig-$c-$made.png"))
                kind == 8 -> raw.add(RawBlock(BlockKind.CAPTION, "Figure $c.$section A typical cell seen under the microscope."))
                kind == 12 -> raw.add(RawBlock(BlockKind.FORMULA, "x = y + $made"))
                kind == 15 -> raw.add(RawBlock(BlockKind.LIST_ITEM, filler(12, made)))
                kind == 19 -> raw.add(RawBlock(BlockKind.FOOTNOTE, "$made. A note of the author."))
                else -> raw.add(RawBlock(BlockKind.PARAGRAPH, filler(14, made) + " " + filler(8, made + 3)))
            }
            made++
        }
        raw.add(RawBlock(BlockKind.HEADING, "Chapter Summary", 2))
        raw.add(RawBlock(BlockKind.PARAGRAPH, filler(60, c)))
        raw.add(RawBlock(BlockKind.HEADING, "Key Terms", 2))
        raw.add(RawBlock(BlockKind.LIST_ITEM, "membrane: the outer boundary of a cell."))
        raw.add(RawBlock(BlockKind.HEADING, "Review Questions", 2))
        raw.add(RawBlock(BlockKind.LIST_ITEM, "Which structure holds the genes of a cell?"))
        raw.add(RawBlock(BlockKind.HEADING, "Critical Thinking Questions", 2))
        raw.add(RawBlock(BlockKind.LIST_ITEM, "Why would a cell without a membrane not survive?"))
    }
    return ContentBuilder.build(raw, "en")
}

internal fun bigNovel(chapters: Int = 60, repeats: Int = 150): DocumentContent {
    val raw = ArrayList<RawBlock>()
    for (chapter in 1..chapters) {
        raw.add(RawBlock(BlockKind.HEADING, "Chapitre $chapter", 1))
        repeat(repeats) {
            raw.add(RawBlock(BlockKind.PARAGRAPH, "Elle ouvrit la porte et regarda la rue vide. Le vent soufflait sur les toits."))
            raw.add(RawBlock(BlockKind.PARAGRAPH, "— Tu viens ? demanda-t-il en se retournant."))
            raw.add(RawBlock(BlockKind.PARAGRAPH, "— Non, répondit-elle. Pas ce soir."))
            raw.add(RawBlock(BlockKind.PARAGRAPH, "Il haussa les épaules et disparut au coin de la rue."))
        }
    }
    return ContentBuilder.build(raw, "fr")
}

/** CPU seconds used by the calling thread while [block] runs: steady on a busy machine, unlike the wall clock. */
internal inline fun <T> cpuSeconds(block: () -> T): Pair<T, Double> {
    val threads = java.lang.management.ManagementFactory.getThreadMXBean()
    val started = threads.currentThreadCpuTime
    val result = block()
    return result to (threads.currentThreadCpuTime - started) / 1e9
}
