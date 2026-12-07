package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.text.Words
import kotlin.math.ceil

/** A main idea of the document: a real passage of it, with its words. */
internal class Idea(
    val text: String,
    val passage: Passage,
    val section: SectionText,
    /** Content stems of [text]. */
    val stems: List<String>,
)

/** Chooses the main ideas of a document (module C): five to ten sentences, one or two per section, abstract and conclusion first. */
internal class IdeaPicker(private val index: DocIndex) {
    private val language = index.language

    /** How many ideas to ask the person to recall, from the length of what is in scope. */
    fun target(scope: List<SectionText>): Int {
        val words = scope.sumOf { it.words }
        val wanted = (MIN_IDEAS + (words - 600).coerceAtLeast(0) / 1200).coerceAtMost(MAX_IDEAS)
        val available = scope.sumOf { section -> section.sentences.count { Centrality.usable(it, index.lex, MAX_WORDS) } }
        return wanted.coerceAtMost(available)
    }

    /** Ideas per section: at least one while the target lasts, the sections that sum the document up first, then the longest. */
    fun allocate(scope: List<SectionText>, target: Int): IntArray {
        val weights = scope.map { it.words }
        val priority = scope.map { it.words + if (Scope.isKey(it.role)) 1_000_000 else 0 }
        val cap = maxOf(2, ceil(target / scope.size.coerceAtLeast(1).toDouble()).toInt())
        return distribute(target, weights, cap, priority)
    }

    /** Up to [count] central sentences of [section] that do not repeat the ideas [already] chosen. */
    fun fromRules(section: SectionText, count: Int, already: List<Idea>): List<Idea> {
        if (count <= 0) return emptyList()
        val keyBonus = if (Scope.isKey(section.role)) 1.0 else 0.0
        val pool = Centrality.scoreAll(section, index, MAX_WORDS).filter { it.usable }.toMutableList()
        val chosen = ArrayList<Idea>()
        while (chosen.size < count && pool.isNotEmpty()) {
            val best =
                pool.maxWithOrNull(
                    compareBy<Scored> { item ->
                        item.score + keyBonus - 1.0 * (chosen + already).count { it.passage.block == item.sent.block }
                    }.thenByDescending { -it.sent.start - 100_000 * it.sent.block },
                ) ?: break
            pool.remove(best)
            val idea = ideaOf(best.sent, section)
            if ((chosen + already).any { similar(it.stems, idea.stems) }) continue
            chosen.add(idea)
        }
        return chosen
    }

    fun ideaOf(sentence: Sent, section: SectionText): Idea = Idea(sentence.text, sentence.passage, section, sentence.stems.distinct())

    /** A verified citation as an idea: the whole sentence when the citation lies within one, else the words found. */
    fun ideaOf(found: Found, section: SectionText): Idea {
        val sentence =
            section.sentences.firstOrNull { it.block == found.passage.block && found.passage.start >= it.start && found.passage.end <= it.end }
        if (sentence != null) return ideaOf(sentence, section)
        return Idea(found.quote, found.passage, section, Words.stems(found.quote, language).distinct())
    }

    fun similar(a: List<String>, b: List<String>): Boolean {
        val x = a.toSet()
        val y = b.toSet()
        if (x.isEmpty() || y.isEmpty()) return false
        val shared = x.count { it in y }
        return shared.toDouble() / (x.size + y.size - shared) >= 0.6
    }

    companion object {
        const val MIN_IDEAS = 5
        const val MAX_IDEAS = 10
        const val MAX_WORDS = 45
    }
}

/**
 * Decides whether a recall holds an idea, by rules: the weighted share of the idea's key stems that the recall contains, whatever
 * their order and inflection. Paraphrases that keep the key words count; text that shares only the topic's common words does not.
 */
internal class RecallMatcher(private val index: DocIndex) {
    private val language = index.language

    fun judge(ideas: List<Idea>, recall: String): List<Boolean> {
        val said = Words.stems(Passages.normalizeNumbers(recall), language).distinct()
        if (said.isEmpty()) return ideas.map { false }
        return ideas.map { holds(it, said) }
    }

    private fun holds(idea: Idea, said: List<String>): Boolean {
        val keys =
            Words.stems(Passages.normalizeNumbers(idea.text), language)
                .distinct()
                .map { it to weightOf(it, idea) }
                .sortedByDescending { it.second }
                .take(MAX_KEYS)
        if (keys.isEmpty()) return false
        var total = 0.0
        var found = 0.0
        var count = 0
        for ((stem, weight) in keys) {
            total += weight
            if (said.any { StemMatch.close(stem, it) }) {
                found += weight
                count++
            }
        }
        return count >= minOf(2, keys.size) && found / total >= THRESHOLD
    }

    private fun weightOf(stem: String, idea: Idea): Double {
        val base = index.weight(stem, idea.section.pos)
        return if (stem.first().isDigit() && stem.length >= 2) base * 1.5 else base
    }

    private companion object {
        const val MAX_KEYS = 10
        const val THRESHOLD = 0.45
    }
}
