package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocStats
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.Section
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.countWords
import io.github.benidrissa.lectio.model.isProse

/**
 * Roles of the sections as the reading techniques need them. The sections of a document are flat (one per heading), so a "Conclusion"
 * followed by its own sub-headings leaves those sub-sections as plain body text: here they inherit the role of the heading above them.
 */
internal class SectionRoles(content: DocumentContent) {
    private val byIndex: Map<Int, SectionRole>
    val effective: List<SectionRole>

    init {
        val roles = ArrayList<SectionRole>(content.sections.size)
        val stack = ArrayList<Pair<Int, SectionRole>>()
        for (section in content.sections) {
            while (stack.isNotEmpty() && stack.last().first >= section.level) stack.removeAt(stack.lastIndex)
            val inherited = stack.lastOrNull()?.second
            val role = if (section.role == SectionRole.BODY && inherited != null && inherited in INHERITED) inherited else section.role
            roles.add(role)
            if (section.level > 0) stack.add(section.level to role)
        }
        effective = roles
        byIndex = content.sections.withIndex().associate { (position, section) -> section.index to roles[position] }
    }

    /** The role of the section the block belongs to. */
    fun of(block: Block): SectionRole = byIndex[block.section] ?: SectionRole.BODY

    fun of(section: Section): SectionRole = byIndex[section.index] ?: section.role

    companion object {
        private val INHERITED = setOf(SectionRole.ABSTRACT, SectionRole.SUMMARY, SectionRole.CONCLUSION, SectionRole.RECOMMENDATIONS, SectionRole.REFERENCES, SectionRole.APPENDIX)

        private val labelled = Regex("""^(?i)(résumé|resume|abstract|summary|synthèse|synthese)\s*[:.—–-]\s*\S""")

        /** A paragraph of the opening pages that starts with "Résumé :" or "Abstract." even though no heading marks it. */
        fun isLabelledAbstract(block: Block): Boolean = block.kind == BlockKind.PARAGRAPH && block.index < 25 && labelled.containsMatchIn(block.text.trimStart())
    }
}

/** The figures of a document, computed once at import. */
internal object DocumentAnalysis {
    /** Characters that open a line of dialogue: a dash (French novels) or an opening quotation mark. */
    private val dialogueOpeners = charArrayOf('—', '–', '―', '‒', '«', '“', '"', '-')

    fun opensDialogue(text: String): Boolean {
        val first = text.firstOrNull { !it.isWhitespace() } ?: return false
        return first in dialogueOpeners
    }

    fun stats(content: DocumentContent): DocStats {
        val blocks = content.blocks
        val roles = SectionRoles(content)
        var words = 0
        var headings = 0
        var paragraphs = 0
        var dialogue = 0
        var images = 0
        var standaloneCaptions = 0
        var hasReferenceBlock = false
        var labelledAbstract = false

        for ((position, block) in blocks.withIndex()) {
            val role = roles.of(block)
            when (block.kind) {
                BlockKind.HEADING -> headings++
                BlockKind.PARAGRAPH -> {
                    paragraphs++
                    if (opensDialogue(block.text)) dialogue++
                    if (SectionRoles.isLabelledAbstract(block)) labelledAbstract = true
                }
                BlockKind.IMAGE -> images++
                BlockKind.CAPTION -> {
                    val pairedWithImage = blocks.getOrNull(position - 1)?.kind == BlockKind.IMAGE || blocks.getOrNull(position + 1)?.kind == BlockKind.IMAGE
                    if (!pairedWithImage) standaloneCaptions++
                }
                BlockKind.REFERENCE -> hasReferenceBlock = true
                else -> Unit
            }
            // The bibliography is not text to read, even when a parser left its entries as ordinary paragraphs.
            if (block.isProse && role != SectionRole.REFERENCES) words += countWords(block.text)
        }

        val sections = content.sections
        fun hasBody(section: Section) = section.lastBlock > section.firstBlock
        val hasAbstract = labelledAbstract || sections.any { hasBody(it) && roles.of(it).let { r -> r == SectionRole.ABSTRACT || r == SectionRole.SUMMARY } }
        val hasConclusion = sections.any { hasBody(it) && roles.of(it).let { r -> r == SectionRole.CONCLUSION || r == SectionRole.RECOMMENDATIONS } }
        val hasReferences = hasReferenceBlock || sections.any { roles.of(it) == SectionRole.REFERENCES }

        return DocStats(
            wordCount = words,
            sectionCount = sections.size,
            headingCount = headings,
            paragraphCount = paragraphs,
            figureCount = images + standaloneCaptions,
            headingsPer1000Words = if (words > 0) headings * 1000f / words else 0f,
            hasAbstract = hasAbstract,
            hasConclusion = hasConclusion,
            hasReferences = hasReferences,
            dialogueShare = if (paragraphs > 0) dialogue.toFloat() / paragraphs else 0f,
        )
    }
}
