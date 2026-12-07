package io.github.benidrissa.lectio.testing

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocStats
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.QuestionKind
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.Section
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.SourceKind
import io.github.benidrissa.lectio.model.countWords

/** Small, realistic documents in French for tests, previews and screenshots. */
object Samples {
    const val ARTICLE_ID: String = "doc-article"
    const val NOVEL_ID: String = "doc-roman"
    const val REPORT_ID: String = "doc-rapport"

    private val articleSource: List<Triple<BlockKind, Int, String>> =
        listOf(
            Triple(BlockKind.HEADING, 1, "Survoler un texte : ce que montrent les expériences"),
            Triple(BlockKind.HEADING, 2, "Résumé"),
            Triple(
                BlockKind.PARAGRAPH,
                0,
                "Le survol consiste à parcourir un texte plus vite qu'en lecture normale en ne lisant qu'une partie des phrases. " +
                    "Nous résumons trois expériences menées auprès d'étudiants. Le survol améliore la mémoire des idées importantes, " +
                    "mais pas celle des détails.",
            ),
            Triple(BlockKind.HEADING, 2, "Introduction"),
            Triple(
                BlockKind.PARAGRAPH,
                0,
                "Lire coûte du temps, et les lecteurs pressés cherchent des raccourcis. La lecture accélérée mot par mot promet des vitesses " +
                    "spectaculaires. Les revues de la littérature montrent pourtant que la compréhension baisse quand la vitesse augmente.",
            ),
            Triple(
                BlockKind.PARAGRAPH,
                0,
                "Le survol est une stratégie différente. Le lecteur choisit ce qu'il lit et accepte de laisser le reste de côté. " +
                    "La question est de savoir ce qu'il retient vraiment.",
            ),
            Triple(BlockKind.HEADING, 2, "Méthode"),
            Triple(
                BlockKind.PARAGRAPH,
                0,
                "Environ trente-deux étudiants ont participé à chaque expérience. Ils lisaient deux textes de vulgarisation d'environ " +
                    "3 000 mots, sur écran, avec un temps imposé. Un groupe survolait le texte et un autre en lisait seulement la moitié.",
            ),
            Triple(BlockKind.IMAGE, 0, ""),
            Triple(BlockKind.CAPTION, 0, "Figure 1. Temps passé sur chaque paragraphe selon la condition."),
            Triple(BlockKind.HEADING, 2, "Résultats"),
            Triple(
                BlockKind.PARAGRAPH,
                0,
                "Dans la première expérience, le survol a amélioré la mémoire des idées importantes. Dans la deuxième, il n'a montré aucune " +
                    "différence avec la lecture de la moitié de chaque paragraphe. L'avantage vient peut-être d'une couverture plus étalée du texte.",
            ),
            Triple(
                BlockKind.PARAGRAPH,
                0,
                "Les lecteurs qui survolaient répondaient aussi « vrai » plus souvent. Ce biais de réponse invite à la prudence [12].",
            ),
            Triple(BlockKind.HEADING, 2, "Conclusion"),
            Triple(
                BlockKind.PARAGRAPH,
                0,
                "Lire la première phrase de chaque paragraphe est un conseil défendable. Il aide à retenir l'essentiel, pas les détails. " +
                    "Le bénéfice tient à la couverture de tout le texte.",
            ),
            Triple(BlockKind.HEADING, 2, "Références"),
            Triple(BlockKind.REFERENCE, 0, "Duggan, G. B., et Payne, S. J. (2009). Text skimming. Journal of Experimental Psychology: Applied, 15(3), 228–242."),
            Triple(BlockKind.REFERENCE, 0, "Rayner, K. et al. (2016). So much to read, so little time. Psychological Science in the Public Interest, 17(1)."),
        )

    /** A short scientific article with an abstract, a method, results, a figure, a conclusion and references. */
    fun articleContent(): DocumentContent = build(articleSource)

    fun article(): DocumentInfo = info(ARTICLE_ID, "Survoler un texte : ce que montrent les expériences", "G. Duggan, S. Payne", DocType.SCIENTIFIC_ARTICLE, DocFormat.PDF, articleContent())

    fun novelContent(): DocumentContent =
        build(
            listOf(
                Triple(BlockKind.HEADING, 1, "Chapitre premier"),
                Triple(BlockKind.PARAGRAPH, 0, "La pluie tombait depuis le matin sur les toits du village. Marie regardait la route sans rien dire."),
                Triple(BlockKind.PARAGRAPH, 0, "— Tu crois qu'il viendra ? demanda son frère."),
                Triple(BlockKind.PARAGRAPH, 0, "— Il a promis, répondit-elle. Et il tient toujours parole."),
                Triple(BlockKind.PARAGRAPH, 0, "Le soir vint, puis la nuit. Personne ne frappa à la porte."),
            ),
        )

    fun novel(): DocumentInfo = info(NOVEL_ID, "La Route sous la pluie", "A. Lemaire", DocType.NARRATIVE, DocFormat.EPUB, novelContent())

    fun report(): DocumentInfo =
        info(REPORT_ID, "Rapport annuel sur la qualité de l'air", "Observatoire régional", DocType.REPORT, DocFormat.WEB, articleContent())
            .copy(source = SourceKind.WEB_PAGE, sourceLabel = "https://exemple.org/rapport")

    fun contentOf(id: String): DocumentContent = if (id == NOVEL_ID) novelContent() else articleContent()

    /** Three verified questions on the sample article. */
    fun questions(documentId: String = ARTICLE_ID): List<Question> {
        val content = articleContent()
        fun q(id: Long, kind: QuestionKind, text: String, answer: String, quote: String): Question {
            val block = content.blocks.first { it.text.contains(quote) }
            val start = block.text.indexOf(quote)
            return Question(
                id = id,
                documentId = documentId,
                section = block.section,
                kind = kind,
                origin = AiEngineKind.RULES,
                text = text,
                answer = answer,
                passage = Passage(block.index, start, start + quote.length),
                quote = quote,
                createdAt = 1_700_000_000_000,
            )
        }
        return listOf(
            q(
                1,
                QuestionKind.CONCEPTUAL,
                "Que retient-on mieux après un survol : les idées importantes ou les détails ?",
                "Les idées importantes, pas les détails.",
                "Le survol améliore la mémoire des idées importantes, mais pas celle des détails.",
            ),
            q(
                2,
                QuestionKind.COMPARISON,
                "Dans la deuxième expérience, quelle différence entre le survol et la lecture de la moitié de chaque paragraphe ?",
                "Aucune différence.",
                "Dans la deuxième, il n'a montré aucune différence avec la lecture de la moitié de chaque paragraphe.",
            ),
            q(
                3,
                QuestionKind.CLOZE,
                "Complétez : « Environ ______ étudiants ont participé à chaque expérience. »",
                "trente-deux",
                "Environ trente-deux étudiants ont participé à chaque expérience.",
            ),
        )
    }

    private fun info(id: String, title: String, author: String, type: DocType, format: DocFormat, content: DocumentContent): DocumentInfo {
        val words = content.sections.sumOf { it.wordCount }
        return DocumentInfo(
            id = id,
            title = title,
            author = author,
            language = "fr",
            format = format,
            source = SourceKind.FILE,
            sourceLabel = "$id.${format.name.lowercase()}",
            docType = type,
            detectedType = type,
            stats =
                DocStats(
                    wordCount = words,
                    sectionCount = content.sections.size,
                    headingCount = content.blocks.count { it.kind == BlockKind.HEADING },
                    paragraphCount = content.blocks.count { it.kind == BlockKind.PARAGRAPH },
                    figureCount = content.blocks.count { it.kind == BlockKind.IMAGE },
                    headingsPer1000Words = if (words == 0) 0f else content.blocks.count { it.kind == BlockKind.HEADING } * 1000f / words,
                    hasAbstract = content.sections.any { it.role == SectionRole.ABSTRACT },
                    hasConclusion = content.sections.any { it.role == SectionRole.CONCLUSION },
                    hasReferences = content.sections.any { it.role == SectionRole.REFERENCES },
                ),
            pageCount = if (format == DocFormat.PDF) 12 else null,
            addedAt = 1_700_000_000_000,
        )
    }

    private fun build(source: List<Triple<BlockKind, Int, String>>): DocumentContent {
        val blocks = ArrayList<Block>()
        val sections = ArrayList<Section>()
        var title = ""
        var level = 0
        var first = 0
        var words = 0

        fun close(last: Int) {
            if (last < first) return
            sections.add(Section(sections.size, title, level, roleOf(title), first, last, words))
        }
        for ((kind, headingLevel, text) in source) {
            val index = blocks.size
            if (kind == BlockKind.HEADING) {
                close(index - 1)
                title = text
                level = headingLevel
                first = index
                words = 0
            }
            if (kind == BlockKind.PARAGRAPH) words += countWords(text)
            blocks.add(
                Block(
                    index = index,
                    kind = kind,
                    text = text,
                    sentenceStarts = sentenceStarts(kind, text),
                    level = headingLevel,
                    section = sections.size,
                    image = if (kind == BlockKind.IMAGE) "figure1.png" else null,
                    page = 1 + index / 6,
                ),
            )
        }
        close(blocks.size - 1)
        return DocumentContent(blocks, sections)
    }

    private fun sentenceStarts(kind: BlockKind, text: String): List<Int> {
        if (text.isEmpty()) return emptyList()
        if (kind != BlockKind.PARAGRAPH) return listOf(0)
        val starts = arrayListOf(0)
        var i = text.indexOf(". ")
        while (i >= 0 && i + 2 < text.length) {
            if (text[i + 2].isUpperCase() || text[i + 2] == '—') starts.add(i + 2)
            i = text.indexOf(". ", i + 2)
        }
        return starts
    }

    private fun roleOf(title: String): SectionRole =
        when (title) {
            "Résumé" -> SectionRole.ABSTRACT
            "Introduction" -> SectionRole.INTRODUCTION
            "Méthode" -> SectionRole.METHODS
            "Résultats" -> SectionRole.RESULTS
            "Conclusion" -> SectionRole.CONCLUSION
            "Références" -> SectionRole.REFERENCES
            "" -> SectionRole.FRONT_MATTER
            else -> SectionRole.BODY
        }
}
