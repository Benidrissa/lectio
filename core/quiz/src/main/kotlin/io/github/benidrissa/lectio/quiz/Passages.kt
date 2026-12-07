package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.QuestionKind
import io.github.benidrissa.lectio.model.countWords
import io.github.benidrissa.lectio.text.Fuzzy
import io.github.benidrissa.lectio.text.Words
import kotlin.math.min

/** A citation found in a section: where it is and the words actually there. */
internal class Found(val passage: Passage, val quote: String, val sentenceStart: Int, val sentenceEnd: Int)

/**
 * The guard rail of the design (2.7): a question is kept only if the passage that answers it is really in the text.
 * A model's citation is looked up block by block with [Fuzzy.locate]; the words found there, not the model's, become the quote.
 */
internal object Passages {
    /** A citation shorter than this cannot point at a passage. */
    private const val MIN_CITATION_WORDS = 4

    /** Share of the citation's content words that the located text must hold. [Fuzzy.locate] alone is lenient with short, common words. */
    private const val MIN_COVERAGE = 0.7f

    fun find(rawCitation: String, section: SectionText, language: String): Found? {
        val citation = ModelOutput.cleanCitation(rawCitation)
        if (countWords(citation) < MIN_CITATION_WORDS) return null
        var best: Found? = null
        var bestScore = -1f
        for (block in section.blocks) {
            if (block.kind != BlockKind.PARAGRAPH && block.kind != BlockKind.LIST_ITEM && block.kind != BlockKind.QUOTE) continue
            val range = Fuzzy.locate(citation, block.text) ?: continue
            val start = range.first
            val end = range.last + 1
            if (start < 0 || end > block.text.length || end <= start) continue
            val found = block.text.substring(start, end)
            val coverage = if (found.equals(citation, ignoreCase = true)) 1f else Fuzzy.coverage(citation, found, language)
            if (coverage < MIN_COVERAGE) continue
            if (coverage > bestScore) {
                bestScore = coverage
                val sentence = section.sentences.firstOrNull { it.block == block.index && start >= it.start && start < it.end }
                best = Found(Passage(block.index, start, end), found, sentence?.start ?: start, sentence?.end ?: end)
            }
        }
        return best
    }

    /**
     * Is the answer backed by the paragraph of the passage? A factual answer must be mostly there, word for word (figures included);
     * a conceptual or comparative answer, often a reformulation, only has to touch it.
     */
    fun supports(answer: String, kind: QuestionKind, paragraph: String, language: String): Boolean {
        val wanted = Words.stems(normalizeNumbers(answer), language).distinct()
        if (wanted.isEmpty()) return false
        val have = Words.stems(normalizeNumbers(paragraph), language).distinct()
        val matched = wanted.count { stem -> have.any { StemMatch.close(stem, it) } }
        val share = matched.toFloat() / wanted.size
        val figures = wanted.filter { it.first().isDigit() }
        if (kind == QuestionKind.FACTUAL || kind == QuestionKind.CLOZE) {
            if (figures.any { figure -> have.none { it == figure } }) return false
            return share >= 0.6f
        }
        return share >= 0.34f && matched >= min(2, wanted.size)
    }

    /** "3 000" and "3000" are the same figure. */
    fun normalizeNumbers(text: String): String = thousands.replace(text) { it.value.replace(separators, "") }

    /** A group of one to three digits followed by groups of three: "12 345 678", but not the "2009 100" of "en 2009 100 personnes". */
    private val thousands = Regex("""(?<![\p{N}])\d{1,3}(?:[\u00A0\u202F ]\d{3})+(?![\p{N}])""")
    private val separators = Regex("""[\u00A0\u202F ]""")
}

/** Tolerant comparison of two stems: inflection ("retenir", "retenu") and a typo do not make two words different. */
internal object StemMatch {
    fun close(a: String, b: String): Boolean {
        if (a == b) return true
        val shorter = min(a.length, b.length)
        if (shorter < 5) return false
        var prefix = 0
        while (prefix < shorter && a[prefix] == b[prefix]) prefix++
        if (prefix >= 5 && prefix >= shorter * 0.75) return true
        return shorter >= 6 && kotlin.math.abs(a.length - b.length) <= 1 && withinOneEdit(a, b)
    }

    private fun withinOneEdit(a: String, b: String): Boolean {
        if (a == b) return true
        val (long, short) = if (a.length >= b.length) a to b else b to a
        var i = 0
        while (i < short.length && long[i] == short[i]) i++
        return if (long.length == short.length) {
            long.substring(i + 1) == short.substring(i + 1)
        } else {
            long.substring(i + 1) == short.substring(i)
        }
    }
}
