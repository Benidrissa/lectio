package io.github.benidrissa.lectio.highlight

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent

/** A stretch of the document that is sent whole: the positions of its first and last block, both inclusive. */
internal class KeyPage(val first: Int, val last: Int)

/**
 * The pages of a document, for the choice of sentences: what the model reads at once to judge each paragraph in its context.
 *
 * A PDF keeps the pages of the book. Any other document is cut into passages of about a printed page, at a heading when there is
 * one. The cut depends on the document alone, never on the screen: the same page is found again at every visit, so it is sent once.
 */
internal object KeyPages {
    /** About a printed page of running text, for a document that has no pages of its own. */
    const val PASSAGE_CHARS = 3_000

    /** A page with less text than this (a title, a figure, a slide) goes with the one that follows. */
    const val MIN_CHARS = 600

    /** The pages of [content], in order, covering every block. None is longer than [maxChars] unless a single block is. */
    fun of(content: DocumentContent, maxChars: Int): List<KeyPage> {
        val blocks = content.blocks
        if (blocks.isEmpty()) return emptyList()
        val paged = blocks.any { it.page != null }
        val full = if (paged) maxChars else minOf(PASSAGE_CHARS, maxChars)
        val pages = ArrayList<KeyPage>()
        var start = 0
        var chars = 0
        var page: Int? = null
        for (i in blocks.indices) {
            val block = blocks[i]
            if (i > start) {
                // The page of the book turns; or, without pages, a heading comes. A heading that follows a heading (the title of a
                // chapter, then of its first part) does not open a passage by itself: the two stay together.
                val turns =
                    if (paged) {
                        block.page != null && page != null && block.page != page
                    } else {
                        block.kind == BlockKind.HEADING && blocks[i - 1].kind != BlockKind.HEADING
                    }
                var cut = -1
                if (turns && chars >= MIN_CHARS) {
                    cut = i
                } else if (chars + block.text.length > full) {
                    cut = i
                    // A heading is not left alone at the foot of a passage: it goes with what it announces.
                    if (!paged) while (cut - 1 > start && blocks[cut - 1].kind == BlockKind.HEADING) cut--
                }
                if (cut > start) {
                    pages.add(KeyPage(start, cut - 1))
                    start = cut
                    chars = (cut until i).sumOf { blocks[it].text.length }
                }
            }
            chars += block.text.length
            if (block.page != null) page = block.page
        }
        pages.add(KeyPage(start, blocks.lastIndex))
        return pages
    }

    /** The place in [pages] of the page that holds the block at [position]; the nearest one when the position is outside the document. */
    fun holding(pages: List<KeyPage>, position: Int): Int {
        var low = 0
        var high = pages.lastIndex
        while (low < high) {
            val middle = (low + high) / 2
            if (pages[middle].last < position) low = middle + 1 else high = middle
        }
        return low
    }
}
