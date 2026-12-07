package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocStats
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.isProse
import io.github.benidrissa.lectio.text.Words

/** One clue that pushed the detection toward [type], with the reason in French. */
data class TypeClue(val type: DocType, val points: Int, val reason: String)

/** How the type of a document was found: the winner, every score, and the clues that explain them. */
data class TypeAnalysis(val type: DocType, val scores: Map<DocType, Int>, val clues: List<TypeClue>)

/**
 * Works out the kind of document from simple clues (design 2.4): every type is scored, and the best one wins only when its score is
 * high enough and clearly ahead of the second. Otherwise the answer is [DocType.UNKNOWN] and the interface says "Texte informatif".
 *
 * The work is linear in the size of the document: headings and block openings are looked at once, and the word-level clues (argumentative
 * connectors, verbs of narration...) are counted on a sample spread evenly over at most [SAMPLE_CHARS] characters, and the labels and DOIs
 * in at most about [SAMPLE_BLOCKS] blocks, so a book of 700 000 words costs about as much as an article. Small documents are read in full.
 */
internal object TypeDetector {
    /** A type needs at least this many points... */
    const val MIN_SCORE = 6

    /** ...and this many more than the runner-up. */
    const val MIN_LEAD = 3

    /** Text recognised by OCR often garbles headings, so its clues have to be stronger. */
    private const val OCR_EXTRA = 2

    private const val SAMPLE_CHARS = 120_000

    /** Labels, DOIs and the like are looked for in at most about this many blocks, spread over the document. */
    private const val SAMPLE_BLOCKS = 8_000

    private val doi = Regex("""\b10\.\d{4,9}/[^\s"<>]+""")
    private val doiWord = Regex("""(?i)\bdoi\s*[:/]""")
    private val authorYearPattern =
        Regex("""\((?:[A-ZÀ-ÖØ-Þ][\p{L}'’-]+)(?:,? (?:et|and|&) [A-ZÀ-ÖØ-Þ][\p{L}'’-]+|,? et al\.?)?,? (?:1[89]|20)\d{2}[a-z]?\)""")
    private val numberedCitation = Regex("""\[\d{1,3}(?:\s*[,–-]\s*\d{1,3})*]""")
    private val etAl = Regex("""\bet al\b""")
    private val chapterHeading =
        Regex(
            """(?i)^\s*(chapitre|chapter|le[cç]on|lesson|unit[ée]|unit|module|s[ée]quence)\s+(\d+|[ivxlc]+|un|deux|trois|quatre|cinq|six|sept|huit|neuf|dix|one|two|three|four|five|seven|eight|nine|ten)\b""",
        )
    private val topNumbered = Regex("""^\s*\d{1,3}[.)]?\s+\p{L}""")
    private val subNumbered = Regex("""^\s*\d{1,3}\.\d{1,3}(\.\d{1,3})*[.)]?\s+\p{L}""")

    /** Headings of the front or back of a research article. Each counts once, however often it appears. */
    private val scientificHeadings =
        listOf(
            "mots cles", "keywords", "key words", "remerciements", "acknowledgements", "acknowledgments", "conflit d interets", "conflicts of interest",
            "conflict of interest", "financement", "funding", "revue de litterature", "literature review", "cadre theorique", "theoretical framework",
            "hypotheses", "hypothesis", "participants", "echantillon", "sample", "analyse statistique", "statistical analysis", "disponibilite des donnees",
            "data availability", "contributions des auteurs", "author contributions",
        )
    private val reportHeadings =
        listOf(
            "perimetre", "scope", "objectifs", "enjeux", "diagnostic", "constats", "key findings", "plan d action", "action plan", "feuille de route",
            "roadmap", "calendrier", "budget", "risques", "risks", "livrables", "deliverables", "parties prenantes", "stakeholders", "prochaines etapes",
            "next steps", "decisions", "mission", "gouvernance", "indicateurs", "pilotage",
        )
    private val reportTitleWords =
        listOf("rapport", "report", "bilan", "audit", "livre blanc", "white paper", "note de synthese", "cahier des charges", "compte rendu", "proces verbal", "etude de")

    /**
     * Headings that a course repeats in every chapter, in English and in French. One of them alone proves nothing (an article has one
     * "Summary"); the same one in several chapters is the mark of a textbook.
     */
    private val courseHeadings =
        listOf(
            "learning objectives", "objectifs d apprentissage", "objectifs pedagogiques", "objectifs du chapitre", "key terms", "key concepts", "key takeaways",
            "termes cles", "mots cles", "points cles", "chapter summary", "chapter review", "resume du chapitre", "synthese du chapitre", "summary", "resume",
            "review questions", "critical thinking questions", "questions de revision", "questions de reflexion", "check your understanding",
            "self check", "test yourself", "exercices", "exercises", "practice problems", "glossary", "glossaire", "in this chapter",
            "dans ce chapitre", "pour aller plus loin", "further reading", "lectures complementaires",
        )

    /** The headings that mark exercises and review questions. */
    private val exerciseHeadings =
        listOf(
            "exercices", "exercises", "review questions", "critical thinking questions", "questions de revision", "questions de reflexion",
            "practice problems", "problemes", "problems", "check your understanding", "self check", "test yourself", "travaux diriges",
        )

    /** Labels that open a definition or a worked example in a textbook. */
    private val definitionStart = Regex("""^(definition|definitions|theoreme|propriete|proposition|lemme|corollaire|axiome|exemple|exemples|example|theorem|lemma|corollary|key terms|termes cles)\b""")

    /** Labels of the boxed notes of a course. */
    private val boxedStart =
        Regex("""^(a retenir|retenir|remarque|a noter|a savoir|astuce|rappel|attention|pour aller plus loin|objectifs d apprentissage|learning objectives|by the end of this|key point|key points|remember|tip|warning|note)\b""")
    private val exerciseStart = Regex("""^(exercice|exercices|exercise|exercises)\b""")

    private val argumentativeWords =
        setOf(
            "cependant", "pourtant", "toutefois", "neanmoins", "certes", "ainsi", "donc", "however", "therefore", "moreover", "thus", "nevertheless", "indeed",
            "furthermore", "consequently", "whereas", "paradoxe", "argument", "arguments", "soutenir", "soutiens", "these",
        )
    private val argumentativePhrases =
        listOf(
            " en effet ", " par consequent ", " autrement dit ", " d ailleurs ", " en revanche ", " par ailleurs ", " de plus ", " en outre ", " il faut ",
            " il convient ", " force est ", " au fond ", " en definitive ", " a mon avis ", " selon moi ", " il me semble ", " nous verrons ", " in other words ",
            " on the contrary ", " on the other hand ",
        )
    private val narrativeWords =
        setOf(
            "dit", "fit", "prit", "mit", "vit", "partit", "sortit", "entra", "regarda", "ouvrit", "ferma", "repondit", "sourit", "soupira", "murmura", "demanda",
            "repliqua", "ecria", "tourna", "traversa", "disparut", "revint", "alla", "arriva", "resta", "monta", "descendit", "courut", "tomba", "leva", "assit",
            "saisit", "posa", "lanca", "haussa", "hocha", "referma", "rouvrit", "jeta", "attendit", "comprit", "reconnut", "devint", "vint", "parla", "sentit",
            "entendit", "apercut", "regarderent", "entrerent", "said", "asked", "replied", "whispered", "looked", "walked", "turned", "smiled", "nodded",
            "shouted", "sighed", "answered", "opened", "closed",
        )
    private val dialogueVerbs =
        setOf("dit", "demanda", "repondit", "murmura", "ecria", "repliqua", "lanca", "souffla", "ajouta", "reprit", "cria", "chuchota", "exclama", "said", "asked", "replied", "whispered", "shouted", "muttered", "cried", "answered", "exclaimed")

    fun analyze(content: DocumentContent, stats: DocStats, format: DocFormat): TypeAnalysis {
        val clues = ArrayList<TypeClue>()
        fun add(type: DocType, points: Int, reason: String) {
            if (points != 0) clues.add(TypeClue(type, points, reason))
        }

        val blocks = content.blocks
        val roles = SectionRoles(content)
        val roleSet = roles.effective.toSet()
        val headings = blocks.filter { it.kind == BlockKind.HEADING }
        // " titre plié " so that a phrase is looked for as whole words.
        val paddedHeadings = headings.map { " ${Words.fold(it.text)} " }
        fun headingMatches(list: List<String>) = list.count { phrase -> paddedHeadings.any { it.contains(" $phrase ") } }
        fun headingOccurrences(phrase: String) = paddedHeadings.count { it.contains(" $phrase ") }
        val words = stats.wordCount
        val sectionsWithText = content.sections.count { it.wordCount > 0 }.coerceAtLeast(1)

        val lexical = lexicalCounts(blocks)
        val startMarkers = startMarkers(blocks)
        val chapterCount = headings.count { chapterHeading.containsMatchIn(it.text) }
        val deepHeadings = headings.count { it.level >= 3 }
        val density = stats.headingsPer1000Words

        // ---- Scientific article
        val abstractAtStart =
            content.sections.withIndex().any { (position, section) ->
                val title = Words.fold(section.title)
                roles.effective[position] == SectionRole.ABSTRACT && section.firstBlock <= maxOf(10, blocks.size / 4) &&
                    !title.startsWith("en resume") && !title.contains("chapitre") && !title.contains("chapter") && !title.contains("executif") && !title.contains("executive")
            } || blocks.any { SectionRoles.isLabelledAbstract(it) }
        val scientificHeadingHits = headingMatches(scientificHeadings)
        val researchSections = listOf(SectionRole.METHODS, SectionRole.RESULTS, SectionRole.DISCUSSION).count { it in roleSet }
        // What makes an article is its research structure. A bibliography, citations and a "Methods" heading alone prove nothing: an
        // encyclopaedia article, a report or an essay has them too. So the supporting clues only count once a core clue is there.
        val scientificCore = abstractAtStart || lexical.doiInOpening > 0 || researchSections >= 2 || scientificHeadingHits >= 2
        if (abstractAtStart) add(DocType.SCIENTIFIC_ARTICLE, 3, "un résumé (abstract) en début de document")
        if (lexical.doiInOpening > 0) add(DocType.SCIENTIFIC_ARTICLE, 3, "un DOI dans les premières lignes")
        if (SectionRole.METHODS in roleSet) add(DocType.SCIENTIFIC_ARTICLE, 3, "une section Méthode")
        if (SectionRole.RESULTS in roleSet) add(DocType.SCIENTIFIC_ARTICLE, 3, "une section Résultats")
        if (SectionRole.DISCUSSION in roleSet) add(DocType.SCIENTIFIC_ARTICLE, 2, "une section Discussion")
        if (scientificCore) {
            if (lexical.doiTotal >= 3) add(DocType.SCIENTIFIC_ARTICLE, 1, "plusieurs DOI dans le texte")
            if (SectionRole.INTRODUCTION in roleSet) add(DocType.SCIENTIFIC_ARTICLE, 1, "une introduction")
            if (SectionRole.REFERENCES in roleSet || stats.hasReferences) add(DocType.SCIENTIFIC_ARTICLE, 2, "une bibliographie")
            val citations = lexical.authorYearCitations + lexical.numberedCitations
            if (citations >= 5) add(DocType.SCIENTIFIC_ARTICLE, 2, "des citations d'auteurs dans le texte")
            if (lexical.etAl >= 3) add(DocType.SCIENTIFIC_ARTICLE, 1, "des mentions « et al. »")
        }
        if (scientificHeadingHits >= 2) add(DocType.SCIENTIFIC_ARTICLE, if (scientificHeadingHits >= 4) 3 else 2, "des intertitres propres aux articles (mots-clés, remerciements, hypothèses...)")

        // ---- Textbook
        // Chapters alone say little: essays and novels have them too. The rubrics below are what make a course.
        if (chapterCount >= 2) add(DocType.TEXTBOOK, if (chapterCount >= 5) 3 else 2, "des chapitres numérotés")
        val exerciseSections = maxOf(roles.effective.count { it == SectionRole.EXERCISES }, exerciseHeadings.sumOf { headingOccurrences(it) })
        if (exerciseSections > 0) {
            add(DocType.TEXTBOOK, if (exerciseSections >= 3) 4 else 3, "des sections d'exercices ou de questions de révision")
        } else if (startMarkers.exercises >= 2) {
            add(DocType.TEXTBOOK, 2, "des exercices dans le texte")
        }
        val repeated = courseHeadings.count { headingOccurrences(it) >= 2 }
        val courseHits = courseHeadings.sumOf { headingOccurrences(it) }
        when {
            repeated >= 4 -> add(DocType.TEXTBOOK, 4, "les mêmes rubriques dans chaque chapitre (objectifs, mots-clés, résumé, questions...)")
            repeated >= 2 -> add(DocType.TEXTBOOK, 3, "les mêmes rubriques dans plusieurs chapitres (objectifs, mots-clés, résumé, questions...)")
            repeated == 1 -> add(DocType.TEXTBOOK, 2, "une rubrique de cours répétée de chapitre en chapitre")
            courseHits >= 3 -> add(DocType.TEXTBOOK, 1, "des rubriques de cours (objectifs, mots-clés, résumé...)")
        }
        if (startMarkers.definitions >= 2) add(DocType.TEXTBOOK, if (startMarkers.definitions >= 5) 3 else 2, "des définitions et des exemples numérotés")
        if (startMarkers.boxed >= 1) add(DocType.TEXTBOOK, if (startMarkers.boxed >= 3) 2 else 1, "des encadrés (« à retenir », « remarque », objectifs...)")
        val numberedTop = headings.count { it.level <= 2 && topNumbered.containsMatchIn(it.text) && !subNumbered.containsMatchIn(it.text) }
        val numberedSub = headings.count { subNumbered.containsMatchIn(it.text) }
        if (numberedSub >= 8 && numberedTop + chapterCount >= 3) add(DocType.TEXTBOOK, 2, "une numérotation de manuel (3, 3.1, 3.2...)")
        val summaryStarts = content.sections.withIndex().filter { (position, _) -> roles.effective[position] == SectionRole.SUMMARY }.map { it.value.firstBlock }
        if (summaryStarts.size >= 3) add(DocType.TEXTBOOK, 2, "un résumé à la fin de plusieurs chapitres")

        // ---- Report
        val summaryAtStart =
            summaryStarts.size in 1..2 && summaryStarts.any { it <= maxOf(10, blocks.size / 4) } ||
                content.sections.any { Words.fold(it.title).let { title -> title.contains("executif") || title.contains("executive") } }
        if (summaryAtStart) add(DocType.REPORT, 3, "une synthèse ou un résumé exécutif en tête")
        if (SectionRole.RECOMMENDATIONS in roleSet) add(DocType.REPORT, 3, "des recommandations")
        if (SectionRole.APPENDIX in roleSet) add(DocType.REPORT, 2, "des annexes")
        val reportHits = headingMatches(reportHeadings)
        if (reportHits >= 2) add(DocType.REPORT, if (reportHits >= 4) 3 else 2, "des intertitres de document professionnel (périmètre, enjeux, calendrier...)")
        val firstTitle = paddedHeadings.firstOrNull().orEmpty()
        if (reportTitleWords.any { firstTitle.contains(" $it ") }) add(DocType.REPORT, 2, "un titre de rapport, de bilan ou d'audit")
        val tableCount = blocks.count { it.kind == BlockKind.TABLE }
        val listShare = blocks.count { it.kind == BlockKind.LIST_ITEM }.toFloat() / maxOf(1, blocks.count { it.isProse })
        if (tableCount >= 2 || listShare >= 0.2f) add(DocType.REPORT, 1, "des tableaux ou des listes à puces nombreux")

        // ---- Essay
        val averageSectionWords = words / sectionsWithText
        val chapterBased = chapterCount >= 3 && averageSectionWords >= 1_500 && density <= 3f
        val sparse = !chapterBased && headings.size >= 2 && density > 0f && density <= 3f && words >= 2_000 && deepHeadings * 10 <= headings.size * 3
        when {
            chapterBased -> add(DocType.ESSAY, 4, "des chapitres longs, presque sans intertitres")
            sparse -> add(DocType.ESSAY, 2, "peu d'intertitres pour un texte long")
        }
        val argumentativeRate = lexical.rate(lexical.argumentative)
        when {
            argumentativeRate >= 5f -> add(DocType.ESSAY, 3, "une prose très argumentative (cependant, en effet, ainsi...)")
            argumentativeRate >= 3f -> add(DocType.ESSAY, 2, "une prose argumentative")
            argumentativeRate >= 1.5f -> add(DocType.ESSAY, 1, "quelques articulations argumentatives")
        }
        val scientificStructure = SectionRole.METHODS in roleSet || SectionRole.RESULTS in roleSet || abstractAtStart
        if (SectionRole.INTRODUCTION in roleSet && SectionRole.CONCLUSION in roleSet && !scientificStructure) add(DocType.ESSAY, 1, "une introduction et une conclusion sans plan d'article")
        if (blocks.count { it.kind == BlockKind.FOOTNOTE } >= 3) add(DocType.ESSAY, 1, "des notes de bas de page")
        if (stats.dialogueShare >= 0.15f) add(DocType.ESSAY, -3, "beaucoup de dialogues, ce qui est rare dans un essai")

        // ---- Narrative
        when {
            stats.dialogueShare >= 0.30f -> add(DocType.NARRATIVE, 5, "une majorité de répliques de dialogue")
            stats.dialogueShare >= 0.15f -> add(DocType.NARRATIVE, 4, "beaucoup de dialogues")
            stats.dialogueShare >= 0.08f -> add(DocType.NARRATIVE, 2, "des dialogues")
            stats.dialogueShare >= 0.03f -> add(DocType.NARRATIVE, 1, "quelques dialogues")
        }
        val dialogueVerbRate = lexical.rate(lexical.dialogueVerbs)
        when {
            dialogueVerbRate >= 8f -> add(DocType.NARRATIVE, 3, "des verbes de parole (dit, demanda, répondit...)")
            dialogueVerbRate >= 3f -> add(DocType.NARRATIVE, 2, "des verbes de parole (dit, demanda, répondit...)")
        }
        val narrativeRate = lexical.rate(lexical.narrativeVerbs)
        when {
            narrativeRate >= 4f -> add(DocType.NARRATIVE, 2, "des verbes d'action au passé typiques de la narration")
            narrativeRate >= 1.5f -> add(DocType.NARRATIVE, 1, "des verbes d'action au passé typiques de la narration")
        }
        val narrativeSignal = clues.any { it.type == DocType.NARRATIVE && it.points > 0 }
        if (narrativeSignal && (chapterCount >= 2 || density < 1.5f)) add(DocType.NARRATIVE, 1, "peu de structure : pas de schéma « titre puis paragraphe d'idée »")
        if (abstractAtStart) add(DocType.NARRATIVE, -3, "un résumé de type article")
        if (SectionRole.METHODS in roleSet || SectionRole.RESULTS in roleSet) add(DocType.NARRATIVE, -3, "des sections Méthode ou Résultats")
        if (stats.hasReferences) add(DocType.NARRATIVE, -2, "une bibliographie")
        if (lexical.doiTotal > 0) add(DocType.NARRATIVE, -2, "des DOI")
        if (density >= 6f) add(DocType.NARRATIVE, -2, "de très nombreux intertitres")

        val scores = DocType.entries.filter { it != DocType.UNKNOWN }.associateWith { type -> clues.filter { it.type == type }.sumOf { it.points }.coerceAtLeast(0) }
        val ranked = scores.entries.sortedWith(compareByDescending<Map.Entry<DocType, Int>> { it.value }.thenBy { it.key.ordinal })
        val best = ranked.first()
        val second = ranked.getOrNull(1)?.value ?: 0
        val minScore = MIN_SCORE + if (format == DocFormat.PDF_SCANNED) OCR_EXTRA else 0
        val type = if (best.value >= minScore && best.value - second >= MIN_LEAD) best.key else DocType.UNKNOWN
        return TypeAnalysis(type, scores + (DocType.UNKNOWN to 0), clues)
    }

    private class Lexical(
        val sampleWords: Int,
        val doiInOpening: Int,
        val doiTotal: Int,
        val authorYearCitations: Int,
        val numberedCitations: Int,
        val etAl: Int,
        val argumentative: Int,
        val narrativeVerbs: Int,
        val dialogueVerbs: Int,
    ) {
        /** Occurrences for every 1000 words of the sample. */
        fun rate(count: Int): Float = if (sampleWords >= 200) count * 1000f / sampleWords else 0f
    }

    private fun lexicalCounts(blocks: List<Block>): Lexical {
        // A sample spread over the whole document rather than its first pages: a book opens with a preface and a table of contents.
        var proseChars = 0L
        for (block in blocks) if (block.isProse) proseChars += block.text.length
        val stride = maxOf(1L, (proseChars + SAMPLE_CHARS - 1) / SAMPLE_CHARS).toInt()

        val blockStride = maxOf(1, blocks.size / SAMPLE_BLOCKS)
        var proseIndex = 0
        var sampleWords = 0
        var doiOpening = 0
        var doiTotal = 0
        var authorYearCount = 0
        var numbered = 0
        var etAlCount = 0
        var argumentative = 0
        var narrative = 0
        var dialogue = 0
        for ((position, block) in blocks.withIndex()) {
            val text = block.text
            if ((position < 12 || position % blockStride == 0) && mayHoldDoi(text)) {
                val hits = maxOf(doi.findAll(text).count(), doiWord.findAll(text).count())
                if (hits > 0) {
                    doiTotal += hits
                    if (position < 12) doiOpening += hits
                }
            }
            if (!block.isProse) continue
            if (proseIndex++ % stride != 0) continue
            if (text.indexOf('(') >= 0) authorYearCount += authorYearPattern.findAll(text).count()
            if (text.indexOf('[') >= 0) numbered += numberedCitation.findAll(text).count()
            if (text.indexOf("et al") >= 0) etAlCount += etAl.findAll(text).count()
            val folded = Words.fold(text)
            if (folded.isEmpty()) continue
            val tokens = folded.split(' ')
            sampleWords += tokens.size
            for (token in tokens) {
                if (token in argumentativeWords) argumentative++
                if (token in narrativeWords) narrative++
                if (token in dialogueVerbs) dialogue++
            }
            val padded = " $folded "
            for (phrase in argumentativePhrases) {
                var from = padded.indexOf(phrase)
                while (from >= 0) {
                    argumentative++
                    from = padded.indexOf(phrase, from + phrase.length - 1)
                }
            }
        }
        return Lexical(sampleWords, doiOpening, doiTotal, authorYearCount, numbered, etAlCount, argumentative, narrative, dialogue)
    }

    private class StartMarkers(val definitions: Int, val boxed: Int, val exercises: Int)

    /** Counts the blocks that open with a label such as "Définition 2.1", "À retenir" or "Exercice 3". */
    private fun startMarkers(blocks: List<Block>): StartMarkers {
        var definitions = 0
        var boxed = 0
        var exercises = 0
        val stride = maxOf(1, blocks.size / SAMPLE_BLOCKS)
        for ((position, block) in blocks.withIndex()) {
            if (block.kind != BlockKind.PARAGRAPH && block.kind != BlockKind.HEADING && block.kind != BlockKind.QUOTE && block.kind != BlockKind.CAPTION) continue
            // Headings are few and all looked at; of the paragraphs, a sample is enough to tell a course from a novel.
            if (block.kind != BlockKind.HEADING && position % stride != 0) continue
            // Only the opening matters, and a label is short: no need to look at more than its first words.
            val head = opening(block.text)
            if (head.isEmpty()) continue
            when {
                definitionStart.containsMatchIn(head) -> definitions++
                boxedStart.containsMatchIn(head) -> boxed++
                exerciseStart.containsMatchIn(head) -> exercises++
            }
        }
        return StartMarkers(definitions, boxed, exercises)
    }

    private fun mayHoldDoi(text: String): Boolean = text.indexOf("10.") >= 0 || text.indexOf("doi") >= 0 || text.indexOf("DOI") >= 0 || text.indexOf("Doi") >= 0

    /**
     * The first characters of [text] in the form the marker patterns expect: lower case, French accents removed, every run of
     * punctuation or spaces turned into one space ("À retenir : x" gives "a retenir x"). Much cheaper than a full normalisation, which
     * matters when a book has tens of thousands of blocks.
     */
    private fun opening(text: String, maxChars: Int = 48): String {
        val out = StringBuilder(maxChars)
        var space = true
        var i = 0
        while (i < text.length && out.length < maxChars) {
            val c = text[i++]
            if (c.isLetterOrDigit()) {
                out.append(plain(c.lowercaseChar()))
                space = false
            } else if (!space) {
                out.append(' ')
                space = true
            }
        }
        return out.toString().trimEnd()
    }

    private fun plain(c: Char): Char =
        when (c) {
            'à', 'â', 'ä' -> 'a'
            'é', 'è', 'ê', 'ë' -> 'e'
            'î', 'ï' -> 'i'
            'ô', 'ö' -> 'o'
            'ù', 'û', 'ü' -> 'u'
            'ç' -> 'c'
            else -> c
        }
}
