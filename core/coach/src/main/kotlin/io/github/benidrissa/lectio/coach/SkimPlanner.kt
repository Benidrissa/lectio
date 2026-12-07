package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.SkimLevel
import io.github.benidrissa.lectio.model.Skeleton
import io.github.benidrissa.lectio.model.TimeBudget
import io.github.benidrissa.lectio.model.countWords
import io.github.benidrissa.lectio.model.sentence

/** Module A: what the skim shows of each block, and how a time budget is spread over the sections. */
internal object SkimPlanner {
    /** Sections that sum the document up: shown in full, whatever their length. */
    private val keyRoles = setOf(SectionRole.ABSTRACT, SectionRole.SUMMARY, SectionRole.CONCLUSION, SectionRole.RECOMMENDATIONS)

    /** Seconds of glance counted for a picture or a formula that stays visible: about the time it takes to look at it. */
    private const val GLANCE_WORDS = 12

    /** No section gets less than this many seconds, as long as the total allows it. */
    private const val FLOOR_SECONDS = 5

    fun skeleton(content: DocumentContent): Skeleton {
        val roles = SectionRoles(content)
        val size = (content.blocks.maxOfOrNull { it.index } ?: -1) + 1
        val levels = MutableList(size) { SkimLevel.FIRST_SENTENCE }
        for (block in content.blocks) {
            if (block.index in levels.indices) levels[block.index] = levelOf(block, roles)
        }
        return Skeleton(levels)
    }

    private fun levelOf(block: Block, roles: SectionRoles): SkimLevel {
        val role = roles.of(block)
        val key = role in keyRoles
        return when (block.kind) {
            BlockKind.HEADING, BlockKind.IMAGE, BlockKind.CAPTION -> SkimLevel.FULL
            BlockKind.FOOTNOTE, BlockKind.REFERENCE, BlockKind.CODE, BlockKind.TABLE -> SkimLevel.DIMMED
            BlockKind.FORMULA -> if (key) SkimLevel.FULL else SkimLevel.DIMMED
            BlockKind.PARAGRAPH, BlockKind.LIST_ITEM, BlockKind.QUOTE ->
                when {
                    key || SectionRoles.isLabelledAbstract(block) -> SkimLevel.FULL
                    // Appendix material and bibliography entries that a parser left as ordinary paragraphs.
                    role == SectionRole.APPENDIX || role == SectionRole.REFERENCES -> SkimLevel.DIMMED
                    else -> SkimLevel.FIRST_SENTENCE
                }
        }
    }

    /**
     * Spreads [minutes] over the sections in proportion to what the skeleton leaves to read (the whole text when it is null). Every section
     * gets a small floor, and the parts add up to the total to the second. With [firstBlock] and [lastBlock] (a plan on one part of the
     * document) only the sections that overlap that range share the time, and only their blocks inside it count: the others get 0.
     */
    fun timeBudget(content: DocumentContent, skeleton: Skeleton?, minutes: Int, firstBlock: Int?, lastBlock: Int?): TimeBudget {
        val total = (minutes.coerceAtLeast(0).toLong() * 60).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val sections = content.sections
        if (sections.isEmpty()) return TimeBudget(total, emptyList())

        val from = firstBlock ?: Int.MIN_VALUE
        val to = lastBlock ?: Int.MAX_VALUE
        var inside = sections.map { it.lastBlock >= from && it.firstBlock <= to }
        // A range that touches no section would leave nobody to give the time to: fall back on the whole document.
        val bounded = firstBlock != null && lastBlock != null && inside.any { it }
        if (!bounded) inside = sections.map { true }
        val rangeFrom = if (bounded) from else Int.MIN_VALUE
        val rangeTo = if (bounded) to else Int.MAX_VALUE

        val bySection = content.blocks.groupBy { it.section }
        val weights =
            sections.mapIndexed { position, section ->
                if (!inside[position]) {
                    0.0
                } else {
                    (bySection[section.index] ?: emptyList()).sumOf { if (it.index in rangeFrom..rangeTo) weight(it, skeleton) else 0.0 }
                }
            }
        val insideCount = inside.count { it }

        val floor = minOf(FLOOR_SECONDS, total / insideCount)
        val remaining = total - floor * insideCount
        val shares = IntArray(sections.size)
        val weightSum = weights.sum()
        if (remaining > 0) {
            if (weightSum <= 0.0) {
                val members = inside.indices.filter { inside[it] }
                for (i in members) shares[i] = remaining / insideCount
                for (k in 0 until remaining % insideCount) shares[members[k]]++
            } else {
                val fractions = DoubleArray(sections.size)
                for (i in shares.indices) {
                    val exact = remaining * weights[i] / weightSum
                    shares[i] = exact.toInt()
                    fractions[i] = exact - shares[i]
                }
                // Largest remainder: the seconds left over go to the sections that lost the most when rounding down.
                val order = shares.indices.filter { inside[it] && weights[it] > 0.0 }.sortedWith(compareByDescending<Int> { fractions[it] }.thenBy { it })
                var left = remaining - shares.sum()
                var turn = 0
                while (left > 0) {
                    shares[order[turn % order.size]]++
                    turn++
                    left--
                }
            }
        }
        return TimeBudget(total, shares.mapIndexed { i, share -> if (inside[i]) share + floor else 0 })
    }

    /** Words the reader still has to read in [block] under [skeleton]. */
    private fun weight(block: Block, skeleton: Skeleton?): Double {
        val level = skeleton?.level(block.index) ?: SkimLevel.FULL
        if (level == SkimLevel.DIMMED) return 0.0
        return when (block.kind) {
            BlockKind.HEADING, BlockKind.CAPTION -> countWords(block.text).toDouble()
            BlockKind.PARAGRAPH, BlockKind.LIST_ITEM, BlockKind.QUOTE ->
                if (level == SkimLevel.FIRST_SENTENCE && block.sentenceStarts.isNotEmpty()) {
                    countWords(block.sentence(0)).toDouble()
                } else {
                    countWords(block.text).toDouble()
                }
            BlockKind.IMAGE -> GLANCE_WORDS.toDouble()
            // Without a skeleton the formulas are not counted: a whole-text budget is about words to read.
            BlockKind.FORMULA -> if (skeleton == null) 0.0 else GLANCE_WORDS.toDouble()
            BlockKind.FOOTNOTE, BlockKind.REFERENCE, BlockKind.CODE, BlockKind.TABLE -> 0.0
        }
    }
}
