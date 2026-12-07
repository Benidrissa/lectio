package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.QuestionKind
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.text.Words

/** A question ready to be stored, before ids, dates and origin are added. */
internal data class Draft(
    val kind: QuestionKind,
    val text: String,
    val answer: String,
    val passage: Passage,
    /** The words of the passage, as found in the document. */
    val quote: String,
)

/** The families of question the rules write. Used to vary them from one section to the next. */
internal enum class Subtype(val bias: Double) {
    HEADING(0.9),
    DEFINITION(1.0),
    COMPARE_PAIR(1.2),
    COMPARE_CLOZE(0.6),
    CLOZE(0.0),
}

/** How often each family was used so far in a run, so that the next section prefers another one. */
internal class Variety {
    private val counts = IntArray(Subtype.entries.size)

    fun count(subtype: Subtype): Int = counts[subtype.ordinal]

    fun add(subtype: Subtype) {
        counts[subtype.ordinal]++
    }
}

/**
 * Engine 2: questions written by rules from the text itself. No model, no network.
 * The passage of every question is the sentence it was built from, so it exists by construction.
 */
internal class RuleQuestionWriter(private val index: DocIndex) {
    private val lex = index.lex
    private val cloze = ClozeBuilder(index)

    private class Candidate(val scored: Scored, val subtype: Subtype, val draft: Draft, val base: Double)

    fun write(section: SectionText, quota: Int, variety: Variety, taken: MutableSet<String>): List<Draft> {
        if (quota <= 0) return emptyList()
        val scored = Centrality.scoreAll(section, index, MAX_WORDS)
        val usable = scored.filter { it.usable }
        // A long section has hundreds of sentences: only the most telling ones are worth turning into candidates (a blank is not cheap).
        val pool = usable.sortedByDescending { it.score }.take(maxOf(CANDIDATE_POOL, quota * 8))
        val candidates = ArrayList<Candidate>()
        for (item in pool) {
            sentenceCandidates(item, section, candidates)
        }
        headingCandidate(section, usable)?.let { candidates.add(it) }

        val chosen = ArrayList<Candidate>()
        val inSection = IntArray(Subtype.entries.size)
        val open = candidates.toMutableList()
        while (chosen.size < quota && open.isNotEmpty()) {
            val best =
                open.maxWithOrNull(
                    compareBy<Candidate> { it.base - 0.7 * variety.count(it.subtype) - 1.2 * inSection[it.subtype.ordinal] }
                        .thenByDescending { -it.scored.sent.start - 100_000 * it.scored.sent.block },
                ) ?: break
            open.removeAll { it.scored.sent.block == best.scored.sent.block && it.scored.sent.start == best.scored.sent.start }
            val key = Words.fold(best.draft.text)
            if (!taken.add(key)) continue
            chosen.add(best)
            variety.add(best.subtype)
            inSection[best.subtype.ordinal]++
        }
        return chosen.map { it.draft }.sortedWith(compareBy({ it.passage.block }, { it.passage.start }))
    }

    private fun sentenceCandidates(item: Scored, section: SectionText, out: MutableList<Candidate>) {
        val sent = item.sent
        val patterns = lex.patterns
        val quote = sent.text
        // "Contrairement à la sieste courte, elle contient ..." cannot be answered without the sentence before it.
        val hanging = if (lex.hangingPronoun(quote)) HANGING_PENALTY else 0.0

        patterns.definition(quote, index::spelledLower)?.let { definition ->
            out.add(candidate(item, Subtype.DEFINITION, QuestionKind.CONCEPTUAL, lex.definitionQuestion(definition.term, definition.plural), quote))
        }

        val cue = patterns.comparison(quote)
        if (cue != null) {
            patterns.comparedPair(quote, index::spelledLower)?.let { pair ->
                out.add(candidate(item, Subtype.COMPARE_PAIR, QuestionKind.COMPARISON, pair.question, quote))
            }
            if (sent.words <= MAX_CLOZE_WORDS) {
                val boundary = if (cue.boundedByComma) quote.indexOfAny(charArrayOf(',', ';', ':', ')'), cue.end).let { if (it < 0) quote.length else it } else quote.length
                val result = cloze.build(sent, section, cue.end, boundary) ?: cloze.build(sent, section, cue.end, quote.length)
                if (result != null) {
                    out.add(candidate(item, Subtype.COMPARE_CLOZE, QuestionKind.COMPARISON, result.question, result.answer, hanging))
                }
            }
        }

        if (sent.words <= MAX_CLOZE_WORDS) {
            cloze.build(sent, section)?.let { result ->
                out.add(candidate(item, Subtype.CLOZE, QuestionKind.CLOZE, result.question, result.answer, hanging))
            }
        }
    }

    private fun candidate(item: Scored, subtype: Subtype, kind: QuestionKind, text: String, answer: String, penalty: Double = 0.0): Candidate {
        val sent = item.sent
        // A definition or a comparison is answered by the whole sentence; a cloze by the removed words.
        val draft = Draft(kind, text, answer, sent.passage, sent.text)
        return Candidate(item, subtype, draft, item.score + subtype.bias - penalty)
    }

    /** « Selon vous, que va montrer la partie « … » ? » answered by the key sentence of the section, when its heading says something. */
    private fun headingCandidate(section: SectionText, usable: List<Scored>): Candidate? {
        if (section.role != SectionRole.BODY) return null
        val title = informativeHeading(section.title) ?: return null
        val key = usable.maxByOrNull { it.score } ?: return null
        val draft = Draft(QuestionKind.CONCEPTUAL, lex.headingQuestion(title), key.sent.text, key.sent.passage, key.sent.text)
        return Candidate(key, Subtype.HEADING, draft, key.score + Subtype.HEADING.bias)
    }

    /** The heading without its numbering, or null when it would not help a reader guess anything. */
    fun informativeHeading(heading: String): String? {
        var title = heading.trim()
        title = title.replace(Regex("""^(?:chapitre|chapter|partie|part|section)\s+[\divxlcIVXLC]+\s*[:.\-–—]?\s*""", RegexOption.IGNORE_CASE), "")
        title = title.replace(Regex("""^[\divxlcIVXLC]+(?:\.\d+)*\s*[.)\-–—:]\s*"""), "")
        title = title.replace(Regex("""^\d+(?:\.\d+)*\s+"""), "")
        title = title.trim().trimEnd('.', ':', ' ')
        if (title.isBlank() || title.length > 120) return null
        val tokens = Words.tokens(title)
        val content = tokens.filter { !lex.isStop(it) && it.length >= 3 && !it.all { c -> c.isDigit() } }
        if (content.isEmpty()) return null
        if (content.all { Words.fold(it) in lex.genericHeadingWords }) return null
        if (tokens.size < 2 && content.first().length < 7) return null
        return title
    }

    private companion object {
        const val MAX_WORDS = 45
        const val MAX_CLOZE_WORDS = 40
        const val HANGING_PENALTY = 3.5
        const val CANDIDATE_POOL = 24
    }
}
