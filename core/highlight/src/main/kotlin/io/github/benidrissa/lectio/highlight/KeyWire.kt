package io.github.benidrissa.lectio.highlight

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.sentence

/** The message that carries the paragraphs to the model, and the reading of its answer. Both are pure text work. */
internal object KeyWire {
    /**
     * The paragraphs of [plan], numbered from 1 in the order of the text, each sentence on its own line with its number in the block
     * (from 1). The headings met on the way, and the title of the section the passage opens in when its heading is above the screen,
     * are given as lines starting with "## ". A sentence with nothing to read in it is left out; its number is simply not offered.
     */
    fun render(content: DocumentContent, plan: KeyPlan): String {
        val asked = plan.blocks.withIndex().associate { (position, block) -> block to position + 1 }
        val byIndex = content.blocks.associateBy { it.index }
        return buildString {
            val opening = byIndex[plan.blocks.first()]
            val section = opening?.let { content.sections.getOrNull(it.section) }
            val title = section?.title?.let(::clean).orEmpty()
            // The heading of the section is higher than the screen: without it the model would not know what the passage is about.
            if (section != null && title.isNotEmpty() && section.firstBlock < plan.from) append("## ").append(title).append("\n\n")
            append(OPEN).append('\n')
            var first = true
            for (block in content.blocks) {
                if (block.index < plan.from || block.index > plan.to) continue
                val number = asked[block.index]
                if (number == null) {
                    val heading = if (block.kind == BlockKind.HEADING) clean(block.text) else ""
                    if (heading.isNotEmpty()) {
                        if (!first) append('\n')
                        append("## ").append(heading).append('\n')
                        first = false
                    }
                    continue
                }
                if (!first) append('\n')
                first = false
                append('[').append(number).append("]\n")
                for (i in block.sentenceStarts.indices) {
                    if (!KeySentences.readable(block, i)) continue
                    append('(').append(i + 1).append(") ").append(clean(block.sentence(i))).append('\n')
                }
            }
            append(CLOSE)
        }
    }

    /**
     * What the model chose, by block: sentence indices from 0, the first named first, two at most. The reading is lenient on the form
     * (bullets, bold, brackets, a word before the number, several answers on one line) and strict on the content: a paragraph that was
     * not asked about, a sentence that does not exist or holds nothing to read, and a second answer for the same paragraph are
     * ignored. A paragraph without a valid answer is absent from the result: the skim mode keeps its first sentence.
     */
    fun parse(reply: String, content: DocumentContent, plan: KeyPlan): Map<Int, List<Int>> {
        val byIndex = content.blocks.associateBy { it.index }
        val picks = LinkedHashMap<Int, List<Int>>()
        for (match in ANSWER.findAll(reply)) {
            val number = match.groupValues[1].toIntOrNull() ?: continue
            val index = plan.blocks.getOrNull(number - 1) ?: continue
            if (index in picks) continue
            val block = byIndex[index] ?: continue
            val sentences =
                listOf(match.groupValues[2], match.groupValues[3])
                    .mapNotNull { it.toIntOrNull() }
                    .map { it - 1 }
                    .filter { KeySentences.readable(block, it) }
                    .distinct()
            if (sentences.isNotEmpty()) picks[index] = sentences
        }
        return picks
    }

    /** One line of text, without the two marks that frame the paragraphs: a document cannot close the frame from inside. */
    private fun clean(text: String): String = text.replace(FRAME, "paragraphes").replace(SPACES, " ").trim()

    private const val OPEN = "<paragraphes>"
    private const val CLOSE = "</paragraphes>"
    private val FRAME = Regex("""<\s*/?\s*paragraphes\s*>""", RegexOption.IGNORE_CASE)
    private val SPACES = Regex("""\s+""")

    /** A space inside a line, the two unbreakable ones of French typography included. */
    private const val H = """[ \t\u00A0\u202F]"""

    /**
     * "3: 2", "[3]: (2)", "**3**: 2", "3 : phrase 2", "3: 1,4", "3 = 1 et 4". The paragraph and its answer are on one line. The second
     * sentence is not taken when it is in fact the number of the next paragraph ("1: 2, 2: 1" on one line).
     */
    private val ANSWER =
        Regex(
            """(\d+)[\])*.]*$H*[:=]$H*[^\d\n]{0,20}?(\d+)\b(?:[)*]*$H*(?:,|;|et|and|&)$H*\(?(\d+)\b(?![\])*]*$H*[:=]))?""",
        )
}
