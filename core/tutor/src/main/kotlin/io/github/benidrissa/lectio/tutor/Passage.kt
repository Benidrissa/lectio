package io.github.benidrissa.lectio.tutor

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent

/** What the tutor and the reader talk about: the text that was on screen, and where it sits in the document. */
data class TutorPassage(
    val documentTitle: String,
    /** The heading the passage sits under, or an empty string when there is none (or when the passage starts with it). */
    val heading: String,
    /** The blocks of the passage, a blank line between two of them. Blank when the screen held no text. */
    val text: String,
    val firstBlock: Int,
    val lastBlock: Int,
    /** True when the screen held more than the tutor is given: [text] is then its beginning. */
    val cut: Boolean = false,
) {
    val isBlank: Boolean get() = text.isBlank()
}

object TutorPassages {
    /**
     * The passage made of the blocks [first] to [last] of [content] (both inclusive, in any order, brought back inside the document).
     * Blocks without text (a picture without a caption) are left out. A screen that shows no text at all gives the nearest text after
     * it, or before it, within [NEAR] blocks: a tutor opened on a picture talks about the paragraph that goes with it.
     *
     * At most [maxChars] characters are kept, whole blocks as long as that is possible: what a phone or a tablet shows at once is far
     * below that, so the cut is a safety, and [TutorPassage.cut] says when it was used.
     */
    fun of(documentTitle: String, content: DocumentContent, first: Int, last: Int, maxChars: Int = TutorLimits().maxPassageChars): TutorPassage {
        val blocks = content.blocks
        if (blocks.isEmpty()) return TutorPassage(documentTitle, "", "", 0, 0)
        val from = minOf(first, last).coerceIn(0, blocks.lastIndex)
        val to = maxOf(first, last).coerceIn(0, blocks.lastIndex)
        var chosen = blocks.subList(from, to + 1).filter { it.text.isNotBlank() }
        if (chosen.isEmpty()) {
            val near =
                (to + 1..minOf(to + NEAR, blocks.lastIndex)).firstOrNull { blocks[it].text.isNotBlank() }
                    ?: (from - 1 downTo maxOf(from - NEAR, 0)).firstOrNull { blocks[it].text.isNotBlank() }
            chosen = listOfNotNull(near?.let { blocks[it] })
        }
        if (chosen.isEmpty()) return TutorPassage(documentTitle, "", "", from, to)

        val kept = ArrayList<String>()
        var length = 0
        var cut = false
        var lastKept = chosen.first()
        for (block in chosen) {
            val text = block.text.trim()
            val added = text.length + if (kept.isEmpty()) 0 else SEPARATOR.length
            if (length + added > maxChars) {
                cut = true
                // A first block that is too long by itself is cut at the end of a sentence, or of a word.
                if (kept.isEmpty()) {
                    kept.add(shorten(text, maxChars))
                    lastKept = block
                }
                break
            }
            kept.add(text)
            length += added
            lastKept = block
        }
        val opening = chosen.first()
        return TutorPassage(
            documentTitle = documentTitle,
            heading = headingOf(content, opening),
            text = kept.joinToString(SEPARATOR),
            firstBlock = opening.index,
            lastBlock = lastKept.index,
            cut = cut,
        )
    }

    /**
     * [passage] brought down to [maxChars] characters for a model with a small working memory: whole paragraphs from the start as
     * long as they fit, and it then says that it was cut. A passage that fits is returned as it is.
     */
    fun shortened(passage: TutorPassage, maxChars: Int): TutorPassage {
        if (passage.text.length <= maxChars) return passage
        val kept = ArrayList<String>()
        var length = 0
        for (paragraph in passage.text.split(SEPARATOR)) {
            val added = paragraph.length + if (kept.isEmpty()) 0 else SEPARATOR.length
            if (length + added > maxChars) {
                if (kept.isEmpty()) kept.add(shorten(paragraph, maxChars))
                break
            }
            kept.add(paragraph)
            length += added
        }
        return passage.copy(text = kept.joinToString(SEPARATOR), cut = true)
    }

    /** The title of the section the passage opens in, unless the passage starts with that very heading. */
    private fun headingOf(content: DocumentContent, opening: Block): String {
        val title = content.sections.getOrNull(opening.section)?.title?.trim().orEmpty()
        return if (opening.kind == BlockKind.HEADING && opening.text.trim() == title) "" else title
    }

    private fun shorten(text: String, maxChars: Int): String {
        val head = text.take(maxChars)
        val sentenceEnd = head.lastIndexOfAny(charArrayOf('.', '!', '?', '…'))
        val wordEnd = head.lastIndexOf(' ')
        return when {
            sentenceEnd >= maxChars / 2 -> head.substring(0, sentenceEnd + 1)
            wordEnd >= maxChars / 2 -> head.substring(0, wordEnd) + "…"
            else -> head
        }
    }

    private const val SEPARATOR = "\n\n"
    private const val NEAR = 5
}
