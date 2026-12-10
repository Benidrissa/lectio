package io.github.benidrissa.lectio.highlight

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.countWords
import io.github.benidrissa.lectio.model.isProse
import io.github.benidrissa.lectio.model.sentence

/** The message that carries a page to the model, and the reading of its answer. Both are pure text work. */
internal object KeyWire {
    /** A message, and the words of the document it carries: what the person is told before it leaves. */
    class Message(val text: String, val words: Int)

    /**
     * The blocks at the positions [from] to [to] (whole pages), in the order of the text, between the marks of the page. The
     * paragraphs to choose in ([asked], by block index) are numbered from 1, each sentence on its own line with its number in the
     * block (from 1); a sentence with nothing to read in it is left out, and its number is simply not offered. The rest of the page
     * is given as it is, without a number, so that the model reads the page a person would: headings as lines starting with "## ",
     * list items after a dash, the other paragraphs plain, long ones shortened. Notes, references and images are left out.
     *
     * Two things may come before the page, to say where it stands: the title of the section it opens in, when that heading is above
     * the page, and the end of the paragraph that precedes it, when the page does not open on a heading.
     */
    fun compose(content: DocumentContent, asked: List<Int>, from: Int, to: Int): Message {
        val blocks = content.blocks
        if (blocks.isEmpty() || asked.isEmpty()) return Message("", 0)
        val first = from.coerceIn(0, blocks.lastIndex)
        val last = to.coerceIn(first, blocks.lastIndex)
        val numbers = asked.withIndex().associate { (position, block) -> block to position + 1 }
        var words = 0
        val text =
            buildString {
                val section = content.sections.getOrNull(blocks[first].section)
                val title = section?.title?.let(::clean).orEmpty()
                // The heading of the section is higher than the page: without it the model would not know what the page is about.
                if (section != null && title.isNotEmpty() && section.firstBlock < first) {
                    append("## ").append(title).append("\n\n")
                    words += countWords(title)
                }
                val lead = leadIn(blocks, first)
                if (lead.isNotEmpty()) {
                    append(BEFORE_OPEN).append('\n').append(lead).append('\n').append(BEFORE_CLOSE).append("\n\n")
                    words += countWords(lead)
                }
                append(OPEN).append('\n')
                var opened = false
                for (i in first..last) {
                    val block = blocks[i]
                    val number = numbers[block.index]
                    if (number == null) {
                        val line = context(block)
                        if (line.isEmpty()) continue
                        if (opened) append('\n')
                        opened = true
                        append(line).append('\n')
                        words += countWords(line)
                        continue
                    }
                    if (opened) append('\n')
                    opened = true
                    append('[').append(number).append("]\n")
                    for (s in block.sentenceStarts.indices) {
                        if (!KeySentences.readable(block, s)) continue
                        val sentence = clean(block.sentence(s))
                        append('(').append(s + 1).append(") ").append(sentence).append('\n')
                        words += countWords(sentence)
                    }
                }
                append(CLOSE)
            }
        return Message(text, words)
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

    /** A block of the page in which there is nothing to choose, as one line of context; empty when it is not worth sending. */
    private fun context(block: Block): String =
        when (block.kind) {
            BlockKind.HEADING -> clean(block.text).let { if (it.isEmpty()) "" else "## $it" }
            BlockKind.LIST_ITEM -> clipped(block.text, CONTEXT_CHARS).let { if (it.isEmpty()) "" else "- $it" }
            BlockKind.PARAGRAPH, BlockKind.QUOTE, BlockKind.CAPTION -> clipped(block.text, CONTEXT_CHARS)
            // What is not running text says what the page holds, no more: its beginning is enough.
            BlockKind.CODE, BlockKind.TABLE, BlockKind.FORMULA -> clipped(block.text, ASIDE_CHARS)
            // Not part of what the page says: a note at its foot, a list of sources, the description of a picture.
            BlockKind.FOOTNOTE, BlockKind.REFERENCE, BlockKind.IMAGE -> ""
        }

    private fun clipped(text: String, max: Int): String {
        val line = clean(text)
        if (line.none { it.isLetterOrDigit() }) return ""
        return if (line.length <= max) line else line.take(max).trimEnd() + " " + CUT
    }

    /**
     * The end of the paragraph that comes just before the page, for a page that opens in the middle of the text: its last sentences,
     * a few hundred characters at most. Nothing when the page opens on a heading or right under one.
     */
    private fun leadIn(blocks: List<Block>, from: Int): String {
        if (from <= 0 || blocks[from].kind == BlockKind.HEADING) return ""
        for (i in from - 1 downTo maxOf(0, from - LEAD_REACH)) {
            val block = blocks[i]
            if (block.kind == BlockKind.HEADING) return ""
            if (!block.isProse) continue
            val kept = ArrayDeque<String>()
            var chars = 0
            var whole = true
            for (s in block.sentenceStarts.indices.reversed()) {
                if (!KeySentences.readable(block, s)) continue
                val sentence = clean(block.sentence(s))
                if (kept.isNotEmpty() && chars + sentence.length > LEAD_CHARS) {
                    whole = false
                    break
                }
                kept.addFirst(sentence)
                chars += sentence.length
            }
            if (kept.isEmpty()) continue
            val text = kept.joinToString(" ")
            return when {
                text.length > LEAD_CHARS -> CUT + " " + text.takeLast(LEAD_CHARS).trimStart()
                whole -> text
                else -> "$CUT $text"
            }
        }
        return ""
    }

    /** One line of text, without the marks that frame the page: a document cannot close a frame from inside. */
    private fun clean(text: String): String = text.replace(FRAME) { it.groupValues[1].lowercase() }.replace(SPACES, " ").trim()

    private const val OPEN = "<page>"
    private const val CLOSE = "</page>"
    private const val BEFORE_OPEN = "<avant>"
    private const val BEFORE_CLOSE = "</avant>"
    private val FRAME = Regex("""<\s*/?\s*(page|avant)\s*>""", RegexOption.IGNORE_CASE)
    // A line break inside a cell of a table (U+2028) is not a space for \s: it must not glue two words together.
    private val SPACES = Regex("""[\s\u2028]+""")

    /** Where text was left out. The same sign stands in a block's text for a formula the page draws. */
    private const val CUT = "[…]"

    /** A paragraph given as context is shortened beyond this; a listing, a table or a formula well before. */
    private const val CONTEXT_CHARS = 1_200
    private const val ASIDE_CHARS = 300

    /** How much of the paragraph before the page is given, and how far back it is looked for. */
    private const val LEAD_CHARS = 500
    private const val LEAD_REACH = 3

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
