package io.github.benidrissa.lectio.text

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.Section
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.countWords

/**
 * Turns what a parser found into the document the app works on: blocks numbered in reading order, sentences marked, sections built from
 * the headings, and each section given its role (abstract, method, conclusion...).
 */
object ContentBuilder {
    fun build(raw: List<RawBlock>, language: String): DocumentContent {
        val kept = raw.filter { it.kind == BlockKind.IMAGE || it.text.isNotBlank() }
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
            if (rawBlock.kind == BlockKind.HEADING) {
                closeSection(index - 1)
                sectionTitle = rawBlock.text.trim()
                sectionLevel = rawBlock.level.coerceIn(1, 6)
                sectionFirst = index
                sectionWords = 0
            }
            val text = rawBlock.text.trim()
            val starts =
                when (rawBlock.kind) {
                    BlockKind.IMAGE, BlockKind.CODE, BlockKind.TABLE, BlockKind.FORMULA -> if (text.isEmpty()) emptyList() else listOf(0)
                    BlockKind.HEADING -> listOf(0)
                    else -> Sentences.starts(text, language)
                }
            if (rawBlock.kind == BlockKind.PARAGRAPH || rawBlock.kind == BlockKind.LIST_ITEM || rawBlock.kind == BlockKind.QUOTE) {
                sectionWords += countWords(text)
            }
            // Text that comes before any heading belongs to an untitled opening section; a section count of 0 means index 0 either way.
            blocks.add(
                Block(
                    index = index,
                    kind = rawBlock.kind,
                    text = text,
                    sentenceStarts = starts,
                    level = if (rawBlock.kind == BlockKind.HEADING) rawBlock.level.coerceIn(1, 6) else rawBlock.level,
                    section = sections.size,
                    image = rawBlock.image,
                    page = rawBlock.page,
                    spans = rawBlock.spans,
                ),
            )
        }
        closeSection(blocks.size - 1)
        if (sections.isEmpty()) sections.add(Section(0, "", 0, SectionRole.BODY, 0, maxOf(0, blocks.size - 1), 0))
        // A document without any heading is body text, not front matter.
        if (sections.size == 1 && sections[0].title.isEmpty()) sections[0] = sections[0].copy(role = SectionRole.BODY)
        return DocumentContent(blocks, sections)
    }

    /** The role of a section, from the words of its heading, in French or English. */
    fun roleOf(heading: String): SectionRole {
        val title = Words.fold(heading).replace(Regex("""^[\divxlc]+(\s[\divxlc]+)*\s"""), "")
        fun has(vararg words: String) = words.any { title == it || title.startsWith("$it ") || title.endsWith(" $it") || title.contains(" $it ") }
        return when {
            has("resume", "abstract") -> SectionRole.ABSTRACT
            has("synthese", "sommaire executif", "executive summary", "summary", "en bref", "points cles", "key points", "highlights") -> SectionRole.SUMMARY
            has("introduction", "contexte", "background", "avant propos", "preambule") -> SectionRole.INTRODUCTION
            has("methode", "methodes", "methodologie", "materiel et methodes", "method", "methods", "methodology", "materials and methods") -> SectionRole.METHODS
            has("resultats", "results", "findings") -> SectionRole.RESULTS
            has("discussion") -> SectionRole.DISCUSSION
            has("conclusion", "conclusions", "en conclusion", "perspectives", "concluding remarks") -> SectionRole.CONCLUSION
            has("recommandations", "recommandation", "recommendations", "preconisations") -> SectionRole.RECOMMENDATIONS
            has("exercices", "exercice", "exercises", "questions de revision", "problemes", "travaux diriges") -> SectionRole.EXERCISES
            has("references", "bibliographie", "bibliography", "sources", "works cited", "ouvrages cites") -> SectionRole.REFERENCES
            has("annexe", "annexes", "appendix", "appendices") -> SectionRole.APPENDIX
            else -> SectionRole.BODY
        }
    }
}
