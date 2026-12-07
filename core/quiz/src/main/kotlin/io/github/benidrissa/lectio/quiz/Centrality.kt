package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.text.Words
import kotlin.math.sqrt

/** A sentence with how telling it is within its section. */
internal class Scored(val sent: Sent, val score: Double, val usable: Boolean, val comparison: Boolean, val definition: Boolean)

/**
 * Picks the sentences that carry a section: those made of the section's own words, that a writer stressed with a cue phrase, that
 * compare, define or give figures, and that open a paragraph.
 */
internal object Centrality {
    private val digit = Regex("\\d")

    /** A sentence a question can be built on: complete, readable, not leaning on the previous sentence. */
    fun usable(sentence: Sent, lex: Lexicon, maxWords: Int): Boolean {
        val text = sentence.text
        if (sentence.words < 8 || sentence.words > maxWords) return false
        if (Printed.printedQuestion(text, lex) || Printed.isTermList(text)) return false
        if (text.contains("http", ignoreCase = true) || text.contains("www.", ignoreCase = true) || text.contains("doi.org", ignoreCase = true)) return false
        if (sentence.stems.size < 3) return false
        val letters = text.count { it.isLetter() }
        if (letters < text.length * 0.6) return false
        return !lex.dangling(text, soft = false)
    }

    fun scoreAll(section: SectionText, index: DocIndex, maxWords: Int): List<Scored> {
        val lex = index.lex
        val raw =
            section.sentences.map { sentence ->
                val stems = sentence.stems.distinct()
                if (stems.isEmpty()) 0.0 else stems.sumOf { index.weight(it, section.pos) } / sqrt(stems.size.coerceAtLeast(4).toDouble())
            }
        val mean = raw.average().let { if (it.isNaN()) 0.0 else it }
        val deviation =
            sqrt(raw.sumOf { (it - mean) * (it - mean) } / raw.size.coerceAtLeast(1)).let { if (it < 1e-6) 1.0 else it }
        return section.sentences.mapIndexed { i, sentence ->
            // A sentence no question can be built on is never chosen: its patterns are not worth looking for.
            val usable = usable(sentence, lex, maxWords)
            if (!usable) return@mapIndexed Scored(sentence, Double.NEGATIVE_INFINITY, false, false, false)
            val folded = " " + Words.fold(sentence.text) + " "
            val cue = lex.cuePhrases.any { folded.contains(" $it ") }
            val comparison = lex.patterns.comparison(sentence.text) != null
            val definition = lex.patterns.definition(sentence.text) != null
            var score = (raw[i] - mean) / deviation
            if (cue) score += 1.4
            if (comparison) score += 0.8
            if (definition) score += 0.8
            if (digit.containsMatchIn(sentence.text)) score += 0.5
            if (sentence.firstInBlock) score += 0.9
            if (sentence.lastInBlock) score += 0.3
            if (sentence.words in 12..30) score += 0.4
            if (lex.dangling(sentence.text, soft = true)) score -= 1.5
            Scored(sentence, score, true, comparison, definition)
        }
    }
}
