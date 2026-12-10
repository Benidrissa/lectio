package io.github.benidrissa.lectio.text

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.Section
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.TextSpan
import io.github.benidrissa.lectio.model.countWords

/**
 * Turns what a parser found into the document the app works on: blocks numbered in reading order, sentences marked, sections built from
 * the headings, and each section given its role (abstract, method, conclusion...).
 *
 * Linear in the size of the document: 50 000 blocks are a matter of a second.
 */
object ContentBuilder {
    fun build(raw: List<RawBlock>, language: String): DocumentContent {
        // An image with neither a file, nor a piece of a page, nor a caption has nothing to show; every other block needs text.
        val kept = raw.filter { if (it.kind == BlockKind.IMAGE) !it.image.isNullOrBlank() || it.clip != null || it.text.isNotBlank() else it.text.isNotBlank() }
        val blocks = ArrayList<Block>(kept.size)
        val sections = ArrayList<Section>()

        var sectionTitle = ""
        var sectionLevel = 0
        var sectionFirst = 0
        var sectionWords = 0

        fun closeSection(lastBlock: Int) {
            if (lastBlock < sectionFirst) return
            val role = if (sectionTitle.isEmpty()) SectionRole.FRONT_MATTER else roleOf(sectionTitle)
            sections.add(Section(sections.size, sectionTitle, sectionLevel, role, sectionFirst, lastBlock, sectionWords))
        }

        for (rawBlock in kept) {
            val index = blocks.size
            // The first line of a listing keeps its indentation: in code, the indentation is part of the meaning.
            // The first row of a table keeps its tabs: an empty first cell (the corner of a grid) is a cell all the same.
            val text = if (rawBlock.kind == BlockKind.CODE || rawBlock.kind == BlockKind.TABLE) rawBlock.text.trimEnd().trimStart('\n', '\r') else rawBlock.text.trim()
            // The spans were measured on the text as the parser gave it: they move with what trimming took off the front.
            val trimmedAtFront = rawBlock.text.trimEnd().length - text.length
            val level =
                if (rawBlock.kind == BlockKind.HEADING) {
                    // A parser that could not tell the level gives 0: the numbering of the heading then says it.
                    if (rawBlock.level >= 1) rawBlock.level.coerceAtMost(6) else headingLevel(text).coerceIn(1, 6)
                } else {
                    rawBlock.level
                }
            if (rawBlock.kind == BlockKind.HEADING) {
                closeSection(index - 1)
                // A heading wrapped over two lines in the file is one title.
                sectionTitle = whitespaceRun.replace(text, " ")
                sectionLevel = level
                sectionFirst = index
                sectionWords = 0
            }
            val starts =
                when (rawBlock.kind) {
                    BlockKind.IMAGE, BlockKind.CODE, BlockKind.TABLE, BlockKind.FORMULA -> if (text.isEmpty()) emptyList() else listOf(0)
                    BlockKind.HEADING -> listOf(0)
                    else -> Sentences.starts(text, language)
                }
            if (rawBlock.kind == BlockKind.PARAGRAPH || rawBlock.kind == BlockKind.LIST_ITEM || rawBlock.kind == BlockKind.QUOTE) {
                sectionWords += countWords(text)
            }
            // Text that comes before any heading belongs to an untitled opening section, whose index is 0 like the first titled one.
            blocks.add(
                Block(
                    index = index,
                    kind = rawBlock.kind,
                    text = text,
                    sentenceStarts = starts,
                    level = level,
                    section = sections.size,
                    image = rawBlock.image,
                    page = rawBlock.page,
                    spans = if (trimmedAtFront == 0 && rawBlock.spans.all { it.start >= 0 && it.end <= text.length && it.start < it.end }) rawBlock.spans else shiftSpans(rawBlock, trimmedAtFront, text.length),
                    clip = if (rawBlock.kind == BlockKind.IMAGE || rawBlock.kind == BlockKind.TABLE) rawBlock.clip else null,
                ),
            )
        }
        closeSection(blocks.size - 1)
        if (sections.isEmpty()) sections.add(Section(0, "", 0, SectionRole.BODY, 0, maxOf(0, blocks.size - 1), 0))
        // A document without any heading is body text, not front matter.
        if (sections.size == 1 && sections[0].title.isEmpty()) sections[0] = sections[0].copy(role = SectionRole.BODY)
        return DocumentContent(blocks, sections)
    }

    private val whitespaceRun = Regex("""\s+""")

    private fun shiftSpans(rawBlock: RawBlock, shift: Int, length: Int): List<TextSpan> =
        rawBlock.spans.mapNotNull { span ->
            val start = (span.start - shift).coerceIn(0, length)
            val end = (span.end - shift).coerceIn(0, length)
            if (start < end) span.copy(start = start, end = end) else null
        }

    // ---- headings ---------------------------------------------------------------------------------------------------------------

    private val chapterLabels =
        setOf("chapitre", "chapter", "partie", "part", "unite", "unit", "module", "lecon", "lesson", "section", "annexe", "appendix", "appendice", "theme", "topic")

    private val appendixLabels = setOf("annexe", "appendix", "appendice")

    /** Words that may stand in front of a key word without changing what the section is: "General discussion", "Materials and methods". */
    private val qualifiers =
        setOf(
            "general", "generale", "final", "finale", "overall", "global", "globale", "executive", "executif", "chapter", "chapitre", "structured",
            "structure", "structuree", "graphical", "graphique", "supplementary", "supplemental", "supplementaire", "further", "additional",
            "complementaires", "brief", "short", "main", "principaux", "key", "study", "etude", "review", "critical", "thinking", "discussion",
            "and", "et", "de", "du", "des", "la", "le", "les", "of", "the", "des", "d", "l", "en", "in", "pour", "for", "to", "a", "au", "aux",
            "materials", "materiel", "materiels", "data", "donnees", "patients", "participants", "subjects", "sujets", "patient", "population",
            "practice", "pratique", "end", "fin", "self", "auto", "test", "quiz", "comprehension", "reflexion", "problem", "check", "concluding",
            "remarks", "closing", "future", "numerical", "experimental", "experimentale", "theoretical", "theorique", "clinical", "clinique",
        )

    private fun phrases(role: SectionRole, vararg list: String): List<Pair<SectionRole, List<String>>> = list.map { role to it.split(' ') }

    /** Folded key phrases of each role. The longest phrase found in a heading decides, so "Résumé du chapitre" is a summary, not an abstract. */
    private val rolePhrases: List<Pair<SectionRole, List<String>>> =
        phrases(
            SectionRole.EXERCISES,
            "exercices", "exercice", "exercises", "exercise", "questions de revision", "questions de reflexion", "questions de comprehension",
            "review questions", "critical thinking questions", "discussion questions", "study questions", "practice questions",
            "comprehension questions", "questions", "problemes", "problems", "problem set", "problems and exercises", "travaux diriges",
            "travaux pratiques", "homework", "devoirs", "quiz", "test yourself", "teste toi", "self check", "check your understanding",
            "verifiez vos connaissances", "autoevaluation", "auto evaluation", "practice problems", "practice", "activities", "activites",
            "exercices corriges", "questions a choix multiples", "multiple choice", "visual connection questions", "interactive link questions",
            "application questions", "conceptual questions", "short answer", "short answer questions", "free response", "true false", "test prep",
            "end of chapter questions", "end of chapter exercises", "questions de synthese", "exercices d application", "exercices de revision",
            "answer key", "corriges", "corrige", "reponses aux exercices", "solutions des exercices", "chapter problems", "end of chapter problems",
        ) +
            phrases(
                SectionRole.REFERENCES,
                "references", "reference list", "bibliographie", "bibliography", "sources", "works cited", "ouvrages cites", "glossary", "glossaire",
                "index", "further reading", "suggested reading", "suggested readings", "lectures complementaires", "pour aller plus loin",
                "references et notes", "notes", "endnotes", "footnotes", "notes de fin", "key terms", "mots cles", "keywords", "key words",
                "vocabulary", "vocabulaire", "termes cles", "photo credits", "credits", "sources des illustrations", "references bibliographiques",
                "webographie", "liens utiles", "useful links",
            ) +
            phrases(
                SectionRole.SUMMARY,
                "resume du chapitre", "resume de chapitre", "chapter summary", "summary of the chapter", "chapter review", "revision du chapitre",
                "synthese", "synthese du chapitre", "sommaire executif", "resume executif", "executive summary", "summary", "en bref", "in brief",
                "points cles", "key points", "key takeaways", "takeaways", "highlights", "a retenir", "recapitulatif", "recap", "bilan du chapitre",
                "summary and conclusions", "section summary", "resume de la section", "en resume", "in summary", "in a nutshell",
            ) +
            phrases(SectionRole.ABSTRACT, "resume", "abstract", "resume structure", "structured abstract", "graphical abstract", "resume graphique") +
            phrases(
                SectionRole.INTRODUCTION,
                "introduction", "contexte", "background", "objectifs d apprentissage", "learning objectives", "objectifs", "objectives",
                "objectifs pedagogiques", "plan du chapitre", "chapter outline", "chapter overview", "overview", "apercu", "problematique",
                "learning outcomes", "resultats d apprentissage", "resultats attendus", "ce que vous allez apprendre", "what you will learn", "what you ll learn", "in this chapter", "dans ce chapitre",
            ) +
            phrases(
                SectionRole.METHODS,
                "methode", "methodes", "methodologie", "materiel et methodes", "materials and methods", "method", "methods", "methodology",
                "procedure", "experimental", "experimental section", "participants", "protocole", "patients et methodes", "donnees et methodes",
                "data and methods",
            ) +
            phrases(SectionRole.RESULTS, "resultats", "resultat", "results", "result", "findings") +
            phrases(SectionRole.DISCUSSION, "discussion", "discussion generale", "general discussion") +
            phrases(
                SectionRole.CONCLUSION,
                "conclusion", "conclusions", "en conclusion", "concluding remarks", "remarques finales", "conclusion generale", "perspectives",
                "future work", "future directions", "outlook", "pour conclure", "to conclude", "closing remarks", "final thoughts",
            ) +
            phrases(
                SectionRole.RECOMMENDATIONS,
                "recommandations", "recommandation", "recommendations", "recommendation", "preconisations", "pistes d action", "next steps",
                "prochaines etapes", "action points",
            ) +
            phrases(
                SectionRole.APPENDIX,
                "annexe", "annexes", "appendix", "appendices", "appendice", "supplementary material", "supplementary materials",
                "supplemental material", "supporting information", "materiel supplementaire",
            ) +
            phrases(
                SectionRole.FRONT_MATTER,
                "table of contents", "contents", "table des matieres", "sommaire", "preface", "foreword", "avant propos", "acknowledgments",
                "acknowledgements", "remerciements", "dedication", "dedicace", "copyright", "about the author", "about the authors",
                "a propos de l auteur", "a propos des auteurs", "list of figures", "list of tables", "liste des figures", "liste des tableaux",
                "list of abbreviations", "liste des abreviations", "abbreviations", "about this book", "preambule", "preamble",
            )

    /** Splits a heading into the label it opens with ("Chapitre 3", "Annexe B") and the folded title that follows, numbering removed. */
    private class ParsedHeading(val label: String?, val title: String)

    private fun parseHeading(heading: String): ParsedHeading {
        var text = heading.trim().trimStart { !it.isLetterOrDigit() }
        // "II. MÉTHODES", "A) Résultats": an upper-case numeral or a single letter closed by a stop or a bracket, or a numeral then a space.
        var end = 0
        while (end < text.length && text[end] in "IVXLC") end++
        if (end in 1..6 && end < text.length) {
            val next = text[end]
            val closed = next == '.' || next == ')'
            if (closed || (end >= 2 && next.isWhitespace())) text = text.substring(end + if (closed) 1 else 0)
        } else if (text.length > 2 && text[0].isLetter() && (text[1] == '.' || text[1] == ')') && text[2].isWhitespace()) {
            text = text.substring(2)
        }
        val tokens = Words.fold(text).split(' ').filter { it.isNotEmpty() }.toMutableList()
        while (tokens.isNotEmpty() && tokens[0].all { it.isDigit() }) tokens.removeAt(0)
        var label: String? = null
        if (tokens.size >= 2 && tokens[0] in chapterLabels && isNumeral(tokens[1])) {
            label = tokens[0]
            tokens.removeAt(0)
            tokens.removeAt(0)
            while (tokens.isNotEmpty() && tokens[0].all { it.isDigit() }) tokens.removeAt(0)
        } else if (tokens.size == 1 && tokens[0] in appendixLabels) {
            label = tokens[0]
            tokens.clear()
        }
        return ParsedHeading(label, tokens.joinToString(" "))
    }

    private fun isNumeral(token: String): Boolean =
        token.all { it.isDigit() } || (token.length <= 5 && token.all { it in "ivxlc" }) || (token.length == 1 && token[0].isLetter())

    /** The role of a section, from the words of its heading, in French or English. Numbering and decoration are ignored. */
    fun roleOf(heading: String): SectionRole {
        val parsed = parseHeading(heading)
        if (parsed.label in appendixLabels) return SectionRole.APPENDIX
        val tokens = parsed.title.split(' ').filter { it.isNotEmpty() }
        if (tokens.isEmpty() || tokens.size > 6) return SectionRole.BODY
        var best = SectionRole.BODY
        var bestLength = 0
        for ((role, phrase) in rolePhrases) {
            if (phrase.size <= bestLength || phrase.size > tokens.size) continue
            val last = minOf(3, tokens.size - phrase.size)
            for (at in 0..last) {
                if (matches(tokens, phrase, at) && (0 until at).all { tokens[it] in qualifiers }) {
                    best = role
                    bestLength = phrase.size
                    break
                }
            }
        }
        return best
    }

    private fun matches(tokens: List<String>, phrase: List<String>, at: Int): Boolean {
        for (k in phrase.indices) if (tokens[at + k] != phrase[k]) return false
        return true
    }

    /**
     * The level a heading has from its numbering alone, for parsers that could not tell: "3" and "Chapitre 3" are level 1, "3.1" level 2,
     * "3.1.2" level 3, "II." level 1, "A." level 2, a heading with no numbering level 1. Always 1..6.
     */
    fun headingLevel(heading: String): Int {
        val text = heading.trim().trimStart { !it.isLetterOrDigit() }
        var p = 0
        var groups = 0
        while (p < text.length && text[p].isDigit()) {
            groups++
            while (p < text.length && text[p].isDigit()) p++
            if (p + 1 < text.length && text[p] == '.' && text[p + 1].isDigit()) p++ else break
        }
        if (groups > 0) return groups.coerceIn(1, 6)
        val parsed = parseHeading(heading)
        if (parsed.label == "section") return 2
        if (parsed.label != null) return 1
        var end = 0
        while (end < text.length && text[end] in "IVXLC") end++
        if (end in 1..6 && end < text.length && (text[end] == '.' || text[end] == ')')) return 1
        if (text.length > 2 && text[0].isLetter() && (text[1] == '.' || text[1] == ')') && text[2].isWhitespace()) return 2
        return 1
    }

    private val numberedPrefix = Regex("""^(?:\d+(?:\.\d+){0,8}[.)]?|[IVXLC]{1,6}[.)]|[A-Za-z][.)])\s+""")
    private val labelPrefix =
        Regex("""^(?i:chapitre|chapter|partie|part|unité|unite|unit|module|leçon|lesson|annexe|appendix)\s+(?:\d+|[IVXLC]+|[A-Z])\b\s*[:.\-–—)]*\s*""")

    /** The heading without its numbering or chapter label: "3.2 Discussion générale" gives "Discussion générale". */
    fun cleanHeading(heading: String): String {
        var text = heading.trim().trimStart { !it.isLetterOrDigit() }
        var changed = true
        while (changed) {
            changed = false
            val numbered = numberedPrefix.find(text)
            if (numbered != null && numbered.range.last + 1 < text.length) {
                text = text.substring(numbered.range.last + 1)
                changed = true
            }
            val labelled = labelPrefix.find(text)
            if (labelled != null && labelled.range.last + 1 < text.length) {
                text = text.substring(labelled.range.last + 1)
                changed = true
            }
        }
        return text.trim().trimEnd(':', ' ', '.', ' ')
    }
}
