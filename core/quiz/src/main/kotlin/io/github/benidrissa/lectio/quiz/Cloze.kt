package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.text.Words

/** A word of a sentence with its place in it. */
internal class Tok(
    val text: String,
    val start: Int,
    val end: Int,
    /** Lower case, accents removed. */
    val folded: String,
    val stem: String,
    val stop: Boolean,
    val capital: Boolean,
    val numeric: Boolean,
)

/** A sentence with one term replaced by a blank. */
internal class ClozeResult(val question: String, val answer: String, val start: Int, val end: Int)

/**
 * Builds « Complétez : … ______ … » from a sentence: the most telling term (a figure, a name, a key noun phrase) is blanked, once,
 * never the first word, and only if nothing in the rest of the sentence gives it away.
 */
internal class ClozeBuilder(private val index: DocIndex) {
    private val lex = index.lex

    private class Candidate(val start: Int, val end: Int, val score: Double, val stems: Set<String>, val numeric: Boolean)

    /** The best blank of [sent] inside `[from, to)` of its text, or null when no term can be blanked cleanly. */
    fun build(sent: Sent, section: SectionText, from: Int = 0, to: Int = sent.text.length): ClozeResult? {
        val text = sent.text
        val tokens = tokenize(text)
        if (tokens.size < 6) return null
        val candidates = candidates(text, tokens, section).filter { it.start >= from && it.end <= to }.sortedByDescending { it.score }
        for (candidate in candidates) {
            val widened = widenOverHyphens(text, candidate)
            if (!acceptable(widened, text, tokens)) continue
            val shown = text.substring(0, widened.start) + BLANK + text.substring(widened.end)
            return ClozeResult(lex.clozeQuestion(shown), text.substring(widened.start, widened.end), widened.start, widened.end)
        }
        return null
    }

    fun tokenize(text: String): List<Tok> {
        val numbers = numberSpans(text)
        val out = ArrayList<Tok>()
        var i = 0
        while (i < text.length) {
            if (!text[i].isLetterOrDigit()) {
                i++
                continue
            }
            var j = i
            while (j < text.length && text[j].isLetterOrDigit()) j++
            val raw = text.substring(i, j)
            val inNumber = numbers.any { i >= it.first && j <= it.second }
            val digits = raw.all { it.isDigit() }
            out.add(
                Tok(
                    text = raw,
                    start = i,
                    end = j,
                    folded = Words.fold(raw),
                    stem = if (digits) raw else Words.stem(raw, lex.language),
                    stop = lex.isStop(raw),
                    capital = raw[0].isUpperCase(),
                    numeric = digits || inNumber,
                ),
            )
            i = j
        }
        return out
    }

    private fun isContent(token: Tok): Boolean = !token.stop && !token.numeric && token.text.length >= 3

    private fun candidates(text: String, tokens: List<Tok>, section: SectionText): List<Candidate> {
        val out = ArrayList<Candidate>()
        // Figures, in digits or in letters: the most telling thing a sentence can give
        for ((start, end) in numberSpans(text)) {
            if (insideBrackets(text, start) || isCitationYear(text, start, end)) continue
            if (start > 0 && (text[start - 1].isLetter() || text[start - 1] == '-')) continue
            if (end < text.length && (text[end].isLetter() || text[end] == '-')) continue
            var stop = end
            val percent = percentSuffix.find(text, end)
            if (percent != null && percent.range.first == end) stop = percent.range.last + 1
            val covered = tokens.filter { it.start >= start && it.end <= end }.map { it.stem }.toSet()
            val inDigits = text[start].isDigit()
            out.add(Candidate(start, stop, (if (inDigits) 16.0 else 13.0) + if (stop > end) 3.0 else 0.0, covered, numeric = true))
        }
        // Names: runs of capitalised words that do not open the sentence
        var i = 1
        while (i < tokens.size) {
            val token = tokens[i]
            if (token.capital && !token.numeric && token.text.length >= 2 && !insideBrackets(text, token.start)) {
                var last = i
                while (last + 1 < tokens.size && last - i < 3) {
                    val next = tokens[last + 1]
                    val gap = text.substring(tokens[last].end, next.start)
                    if (next.capital && !next.numeric && gap.isBlank()) {
                        last++
                    } else if (next.folded in nameLinks && last + 2 < tokens.size && tokens[last + 2].capital && gap.isBlank() &&
                        text.substring(next.end, tokens[last + 2].start).isBlank()
                    ) {
                        last += 2
                    } else {
                        break
                    }
                }
                val run = tokens.subList(i, last + 1)
                val weight = run.filter { isContent(it) || it.capital }.sumOf { index.weight(it.stem, section.pos) }
                out.add(Candidate(token.start, tokens[last].end, 9.0 + weight * 1.1, run.map { it.stem }.toSet(), numeric = false))
                i = last + 1
            } else {
                i++
            }
        }
        // Key noun phrases
        i = 0
        while (i < tokens.size) {
            if (!isContent(tokens[i]) || insideBrackets(text, tokens[i].start)) {
                i++
                continue
            }
            var last = i
            while (true) {
                val next = last + 1
                if (next >= tokens.size || !linked(text, tokens[last], tokens[next])) break
                if (isContent(tokens[next])) {
                    // "souvenirs récents" is a phrase, "hippocampe rejoue" is a noun and a verb: only a describing word joins two.
                    val hyphenated = text.substring(tokens[last].end, tokens[next].start).contains('-')
                    if (!hyphenated && !lex.looksAdjectival(tokens[last].text) && !lex.looksAdjectival(tokens[next].text)) break
                    last = next
                    continue
                }
                if (tokens[next].folded in lex.innerPrepositions) {
                    var after = next + 1
                    if (after < tokens.size && linked(text, tokens[next], tokens[after]) && tokens[after].folded in lex.innerArticles) after++
                    if (after < tokens.size && linked(text, tokens[after - 1], tokens[after]) && isContent(tokens[after])) {
                        last = after
                        continue
                    }
                }
                break
            }
            for (a in i..last) {
                if (!isContent(tokens[a])) continue
                // The blank ends the phrase: "l'______ arbres" would cut "écorce des jeunes arbres" in two.
                for (b in a..last) {
                    if (b != last || !isContent(tokens[b]) || b - a + 1 > 5) continue
                    val inside = tokens.subList(a, b + 1)
                    val contents = inside.filter { isContent(it) }
                    if (contents.size > 3) continue
                    if (contents.any { it.stem in lex.genericStems }) continue
                    val sum = contents.sumOf { index.weight(it.stem, section.pos) }
                    val factor =
                        when (contents.size) {
                            1 -> 1.0
                            2 -> 1.1
                            else -> 0.75
                        }
                    var score = sum * factor
                    val previous = tokens.getOrNull(a - 1)
                    if (previous != null && previous.folded in lex.determiners) score += 1.5
                    if (previous != null && previous.folded in lex.verbPrecursors) score -= 3.0
                    out.add(Candidate(tokens[a].start, tokens[b].end, score, contents.map { it.stem }.toSet(), numeric = false))
                }
            }
            i = last + 1
        }
        return out
    }

    private fun acceptable(candidate: Candidate, text: String, tokens: List<Tok>): Boolean {
        if (candidate.start < tokens.first().end) return false // never the first word
        if (candidate.end - candidate.start > 40 || candidate.end - candidate.start < 2) return false
        val answer = text.substring(candidate.start, candidate.end)
        if (answer.contains('\n') || answer.isBlank()) return false
        val outside = tokens.filter { it.end <= candidate.start || it.start >= candidate.end }
        if (outside.count { isContent(it) } < 3) return false
        // The answer must not be visible elsewhere in the question.
        val remaining = outside.map { it.stem }.toSet()
        val inside = tokens.filter { it.start >= candidate.start && it.end <= candidate.end }
        if (inside.isEmpty()) return false
        val keys = inside.filter { isContent(it) || it.numeric }.map { it.stem }
        if (keys.isEmpty() || keys.any { it in remaining }) return false
        if (answer.lowercase() in text.substring(0, candidate.start).lowercase() + " " + text.substring(candidate.end).lowercase()) return false
        return true
    }

    /** "pré-questions" must be blanked whole, never as "pré-______". */
    private fun widenOverHyphens(text: String, candidate: Candidate): Candidate {
        var start = candidate.start
        var end = candidate.end
        while (start >= 2 && text[start - 1] == '-' && text[start - 2].isLetterOrDigit()) {
            start -= 2
            while (start > 0 && text[start - 1].isLetterOrDigit()) start--
        }
        while (end + 1 < text.length && text[end] == '-' && text[end + 1].isLetterOrDigit()) {
            end += 2
            while (end < text.length && text[end].isLetterOrDigit()) end++
        }
        return if (start == candidate.start && end == candidate.end) candidate else Candidate(start, end, candidate.score, candidate.stems, candidate.numeric)
    }

    private fun linked(text: String, a: Tok, b: Tok): Boolean {
        val gap = text.substring(a.end, b.start)
        return gap.all { it == ' ' || it == '\u00A0' || it == '\'' || it == '’' || it == '-' || it == '‑' } && gap.length <= 2
    }

    private fun insideBrackets(text: String, position: Int): Boolean {
        var depth = 0
        for (i in 0 until position.coerceAtMost(text.length)) {
            when (text[i]) {
                '(', '[' -> depth++
                ')', ']' -> if (depth > 0) depth--
            }
        }
        return depth > 0
    }

    /** "(Dupont, 2019)" is a reference, not a fact: its year is not worth a blank. */
    private fun isCitationYear(text: String, start: Int, end: Int): Boolean {
        val value = text.substring(start, end)
        if (value.length != 4 || value.toIntOrNull() !in 1800..2100) return false
        val before = text.substring(0, start)
        val open = before.lastIndexOf('(')
        return open >= 0 && before.indexOf(')', open) < 0 && before.substring(open).any { it.isLetter() }
    }

    private fun numberSpans(text: String): List<Pair<Int, Int>> {
        val digits = numberPattern.findAll(text).map { it.range.first to it.range.last + 1 }
        val letters = lex.spelledNumber.findAll(text).map { it.range.first to it.range.last + 1 }
        return (digits + letters).sortedBy { it.first }.toList()
    }

    private companion object {
        val numberPattern = Regex("""(?<![\p{L}\p{N}])(?:\d{1,3}(?:[\u00A0\u202F ]\d{3})+(?:[.,]\d+)?|\d+(?:[.,]\d+)?)""")
        val percentSuffix = Regex("""[\u00A0\u202F ]?(?:%|pour\s+cent|percent|per\s+cent)""", RegexOption.IGNORE_CASE)
        val nameLinks = setOf("de", "du", "of", "von", "van", "la", "le")
    }
}
