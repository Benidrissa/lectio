package io.github.benidrissa.lectio.feature.document

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentPart
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.partOf
import io.github.benidrissa.lectio.model.suggestedPart
import java.text.Normalizer
import java.util.Locale

/* Pure rules of "Partie à travailler": nobody reads a 700 000-word textbook in one sitting, so a session works on one chapter. */

/** A document whose full reading would take more than this many minutes (at the person's speed) is worked on part by part. */
internal const val LongDocumentMinutes = 60

/** The part proposed by default can be read at least this many times over in the time chosen (a part that can at least be skimmed). */
internal const val PartSkimFactor = 3

internal fun isLongDocument(words: Int, wordsPerMinute: Int): Boolean = words.toLong() > LongDocumentMinutes.toLong() * wordsPerMinute.coerceAtLeast(60)

/** The most words a default part may hold for [minutes] of work at [wordsPerMinute]. */
internal fun partWordBudget(minutes: Int, wordsPerMinute: Int): Int =
    (minutes.toLong() * wordsPerMinute.coerceAtLeast(60) * PartSkimFactor).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()

/** What the person chose for the part: nothing yet (follow the proposal), the whole document, or one section with its sub-sections. */
internal sealed interface PartPick {
    data object Auto : PartPick

    data object Whole : PartPick

    data class Section(val index: Int) : PartPick
}

/** One line of the table of contents shown to choose a part. */
internal data class OutlineRow(val section: Int, val title: String, val level: Int, val part: DocumentPart)

/**
 * The structure of a long document, kept small: the text of 50 000 blocks stays in the repository. [content] has the real sections
 * and light stand-in blocks, which is all that [DocumentContent.partOf] and [DocumentContent.suggestedPart] look at.
 */
internal class DocumentOutline(
    val content: DocumentContent,
    val rows: List<OutlineRow>,
    val totalWords: Int,
) {
    private val lastBlock: Int get() = content.blocks.lastIndex

    /** The smallest level of any row, so that the tree is indented from its own top and not from "level 1". */
    val topLevel: Int = rows.minOfOrNull { it.level } ?: 1

    fun part(section: Int): DocumentPart? = if (section in content.sections.indices) normalise(content.partOf(section)) else null

    fun suggested(block: Int, maxWords: Int): DocumentPart? = content.suggestedPart(block, maxWords)?.let(::normalise)

    /** A part that is the whole document is no part at all, so that sessions on it compare equal to whole-document ones. */
    private fun normalise(part: DocumentPart): DocumentPart? = if (part.firstBlock <= 0 && part.lastBlock >= lastBlock) null else part
}

/** Block stand-ins that cost an int each: only the section of a block is ever read. */
private class SectionOfBlock(private val sections: IntArray) : AbstractList<Block>() {
    override val size: Int get() = sections.size

    override fun get(index: Int): Block = Block(index = index, kind = BlockKind.PARAGRAPH, text = "", section = sections[index])
}

/** The outline of [content], or null when it has no headings to divide it. Runs off the main thread: it walks every block. */
internal fun buildOutline(content: DocumentContent): DocumentOutline? {
    if (content.sections.size < 2 || content.blocks.isEmpty()) return null
    val light = DocumentContent(SectionOfBlock(IntArray(content.blocks.size) { content.blocks[it].section }), content.sections)
    val rows =
        content.sections.mapNotNull { section ->
            if (section.title.isBlank() || section.level <= 0) return@mapNotNull null
            val part = light.partOf(section.index)
            if (part.wordCount <= 0) null else OutlineRow(section.index, section.title.trim(), section.level, part)
        }
    if (rows.isEmpty()) return null
    return DocumentOutline(light, rows, content.sections.sumOf { it.wordCount })
}

/** The part that [pick] means for this document, time and speed. Null for the whole document. */
internal fun resolvePart(
    pick: PartPick,
    outline: DocumentOutline?,
    document: DocumentInfo,
    minutes: Int,
    wordsPerMinute: Int,
): DocumentPart? {
    if (outline == null) return null
    return when (pick) {
        PartPick.Whole -> null
        is PartPick.Section -> outline.part(pick.index)
        PartPick.Auto -> outline.suggested(document.lastBlock, partWordBudget(minutes, wordsPerMinute))
    }
}

/** True when a session works on exactly [part] (null: the whole document). */
internal fun ReadingPlan.isAbout(part: DocumentPart?): Boolean =
    if (part == null) !hasPart else firstBlock == part.firstBlock && lastBlock == part.lastBlock

/** This plan on [part] (null: the whole document). */
internal fun ReadingPlan.over(part: DocumentPart?): ReadingPlan = copy(firstBlock = part?.firstBlock, lastBlock = part?.lastBlock)

private val combiningMarks = Regex("\\p{M}+")

/** Lower case without accents, so that "chapitre" finds "Chapitre" and "ecole" finds "École". */
internal fun foldForSearch(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(combiningMarks, "").lowercase(Locale.ROOT)

/** The rows whose title holds every word typed in [query]. All rows for an empty query. */
internal fun List<OutlineRow>.matching(query: String): List<OutlineRow> {
    val words = foldForSearch(query).split(' ', ' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) return this
    return filter { row ->
        val title = foldForSearch(row.title)
        words.all { title.contains(it) }
    }
}
