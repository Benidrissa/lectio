package io.github.benidrissa.lectio.text

/**
 * Cuts text into sentences, for French and English prose.
 *
 * A boundary is a sentence terminator (`. ! ? …`), followed by closing quotes or brackets, then white space, then something that can
 * open a sentence (a capital letter, a digit, an opening quote, a dialogue dash). Everything else in this file is about the cases
 * where a full stop does not end a sentence: abbreviations, initials, list numbers, decimals, URLs, bracketed references.
 */
object Sentences {
    /** Abbreviations that never end a sentence, whatever follows: titles, bibliographic marks, and the like. */
    private val hardAbbreviations =
        setOf(
            "m", "mm", "mme", "mmes", "mlle", "mlles", "dr", "drs", "pr", "prof", "profs", "st", "ste", "sts", "stes", "mr", "mrs", "ms", "messrs",
            "mgr", "cf", "vs", "env", "approx", "ex", "ibid", "op", "cit", "loc", "sq", "sqq", "ss", "suiv", "éd", "eds", "ed", "trad", "coll",
            "capt", "lt", "sgt", "rev", "hon", "sen", "gov", "mt", "jr", "sr", "janv", "févr", "fevr", "avr", "juil", "sept", "oct", "nov", "déc",
            "jan", "feb", "aug", "bd", "pres", "prés",
        )

    /** Abbreviations that are abbreviations only before a number or a numeral ("Fig. 3", "p. 12"); otherwise they may end a sentence. */
    private val numberAbbreviations =
        setOf(
            "no", "nos", "art", "arts", "vol", "vols", "fig", "figs", "tab", "tabs", "chap", "chaps", "sect", "sec", "eq", "eqs", "ref", "refs",
            "réf", "p", "pp", "min", "max", "tel", "tél", "fax", "ca", "ch", "av", "apr", "col", "n",
        )

    /** Abbreviations that sometimes end a sentence: they split only when a function word follows ("et al. The results..."). */
    private val ambiguousAbbreviations = setOf("al", "cie", "co", "inc", "ltd", "corp", "sa", "sarl")

    /** Words that, written in front of a single capital letter, make it a name or a label ("vitamine C.", "plan B."), not an initial. */
    private val labelWords =
        setOf(
            "vitamine", "vitamin", "type", "plan", "groupe", "group", "classe", "class", "hépatite", "hepatitis", "option", "annexe", "appendix",
            "figure", "fig", "table", "tableau", "section", "chapitre", "chapter", "part", "partie", "version", "étape", "step", "phase", "lettre",
            "letter", "grade", "stade", "stage", "série", "series", "catégorie", "category", "niveau", "level", "article", "exemple", "example",
            "équation", "equation", "exercice", "exercise", "question", "page", "volume", "tome", "acte", "scène", "scene", "livre", "book",
        )

    /** Words that open a sentence and are also commonly found after an ambiguous abbreviation. */
    private val sentenceOpeners =
        setOf(
            "ensuite", "puis", "enfin", "cependant", "toutefois", "pourtant", "ainsi", "donc", "alors", "d'abord", "notamment", "également",
            "however", "therefore", "thus", "finally", "then", "moreover", "also", "furthermore", "meanwhile", "indeed", "overall", "first",
            "second", "third", "premièrement", "deuxièmement", "troisièmement", "aujourd", "hier", "demain", "peut", "maybe", "perhaps",
        )

    /** The longest stretch looked at around a stop: no word, number or address of real prose is longer, and it keeps the cost linear. */
    private const val MAX_TOKEN = 120

    private const val openers = "«“\"‘'([{¡¿—–-•*·▪◦‣●#"
    private const val closers = ")]}»”’\"'›"

    /**
     * Offsets in [text] where each sentence starts: ascending, each pointing at a character that is not white space. Empty for blank
     * text. The first is the first non-blank character, so 0 for text that is trimmed (which is what blocks hold).
     */
    fun starts(text: String, language: String): List<Int> {
        val n = text.length
        var first = 0
        while (first < n && isSpace(text[first])) first++
        if (first >= n) return emptyList()
        val out = ArrayList<Int>()
        out.add(first)
        var sentenceStart = first
        var i = first

        fun add(at: Int) {
            if (at > out[out.size - 1] && at < n) {
                out.add(at)
                sentenceStart = at
            }
        }

        while (i < n) {
            val c = text[i]
            if (isNewline(c)) {
                var p = i
                var lineBreaks = 0
                while (p < n && isSpace(text[p])) {
                    // A Windows line end (CR LF) is one break, not two.
                    if (isNewline(text[p]) && !(text[p] == '\r' && p + 1 < n && text[p + 1] == '\n')) lineBreaks++
                    p++
                }
                if (p >= n) break
                if (lineBreaks >= 2 || isListMarkerAt(text, p)) add(p)
                i = p
            } else if (isTerminator(c)) {
                var runEnd = i + 1
                while (runEnd < n && isTerminator(text[runEnd])) runEnd++
                // "[...]" and "(…)" mark an omission inside a quotation, not the end of a sentence.
                if (i > 0 && (text[i - 1] == '[' || text[i - 1] == '(') && runEnd < n && (text[runEnd] == ']' || text[runEnd] == ')')) {
                    i = runEnd + 1
                    continue
                }
                var end = runEnd
                while (end < n) {
                    val ch = text[end]
                    val marker = citationMarkerEnd(text, end)
                    if (marker > end) {
                        end = marker
                    } else if (ch in closers) {
                        end++
                    } else if (isSpace(ch) && !isNewline(ch)) {
                        // French typography puts a space before the closing guillemet: "« Viens. »".
                        var q = end
                        while (q < n && isSpace(text[q]) && !isNewline(text[q])) q++
                        if (q < n && (text[q] == '»' || text[q] == '›')) end = q + 1 else break
                    } else {
                        break
                    }
                }
                if (end >= n) break
                var next = end
                while (next < n && isSpace(text[next])) next++
                if (next >= n) break
                val singleDot = text[i] == '.' && runEnd == i + 1
                if (next == end) {
                    // No space at all after the stop: only the plain "fin.Début" glitch of badly joined text is cut.
                    if (end == runEnd && isGluedBoundary(text, i, runEnd, sentenceStart)) add(runEnd)
                    i = maxOf(end, i + 1)
                    continue
                }
                var candidate = next
                while (true) {
                    val marker = citationMarkerEnd(text, candidate)
                    if (marker <= candidate) break
                    candidate = marker
                    while (candidate < n && isSpace(text[candidate])) candidate++
                }
                if (candidate >= n) break
                val opens = startsSentence(text, candidate)
                val ends = opens && (!singleDot || dotEndsSentence(text, i, sentenceStart, candidate))
                if (ends) {
                    add(candidate)
                    i = candidate
                } else {
                    i = maxOf(end, i + 1)
                }
            } else {
                i++
            }
        }
        return out
    }

    /** The sentences of [text], trimmed, in order. Never empty strings. */
    fun split(text: String, language: String): List<String> {
        val starts = starts(text, language)
        val out = ArrayList<String>(starts.size)
        for (index in starts.indices) {
            val end = if (index + 1 < starts.size) starts[index + 1] else text.length
            val piece = text.substring(starts[index], end).trim { isSpace(it) }
            if (piece.isNotEmpty()) out.add(piece)
        }
        return out
    }

    // ---- character classes -------------------------------------------------------------------------------------------------

    private fun isSpace(c: Char): Boolean = c.isWhitespace() || c == '​' || c == '﻿' || c == ' ' || c == ' '

    private fun isNewline(c: Char): Boolean = c == '\n' || c == '\r' || c == ' ' || c == ' ' || c == '\u0085'

    private fun isTerminator(c: Char): Boolean = c == '.' || c == '!' || c == '?' || c == '…' || c == '‼' || c == '⁇' || c == '⁈' || c == '⁉'

    /** True when a sentence may begin at [at]: a capital letter, a digit or a letter without case, after any opening quotes or dashes. */
    private fun startsSentence(text: String, at: Int): Boolean {
        val n = text.length
        var p = at
        while (p < n && text[p] in openers) {
            p++
            while (p < n && isSpace(text[p]) && !isNewline(text[p])) p++
        }
        if (p >= n) return false
        val c = text[p]
        return c.isDigit() || (c.isLetter() && !c.isLowerCase())
    }

    /** A bullet, a dash, "1." or "a)" opening a line of its own. */
    private fun isListMarkerAt(text: String, at: Int): Boolean {
        val n = text.length
        val c = text[at]
        if (c in "•·▪◦‣●*-–—") return at + 1 < n && isSpace(text[at + 1])
        if (c.isDigit()) {
            var p = at
            while (p < n && p - at < 3 && text[p].isDigit()) p++
            return p + 1 < n && (text[p] == '.' || text[p] == ')') && isSpace(text[p + 1])
        }
        return c.isLetter() && at + 2 < n && text[at + 1] == ')' && isSpace(text[at + 2])
    }

    // ---- bracketed references ------------------------------------------------------------------------------------------------

    /** If a bibliographic call such as "[12]" or "[3–5, 9]" starts at [at], the offset after it, else [at]. */
    private fun citationMarkerEnd(text: String, at: Int): Int {
        val n = text.length
        if (at >= n || text[at] != '[') return at
        var p = at + 1
        var digits = 0
        while (p < n) {
            val c = text[p]
            when {
                c.isDigit() -> digits++
                c == ',' || c == ';' || c == '-' || c == '–' || c == ' ' || c == ' ' -> Unit
                c == ']' -> return if (digits > 0) p + 1 else at
                else -> return at
            }
            p++
            if (p - at > 24) return at
        }
        return at
    }

    // ---- full stops --------------------------------------------------------------------------------------------------------

    /** The run of letters ending just before [end]. */
    private fun wordBefore(text: String, end: Int): Int {
        var j = end
        val floor = maxOf(0, end - MAX_TOKEN)
        while (j > floor && text[j - 1].isLetter()) j--
        return j
    }

    private fun skipOpeners(text: String, from: Int): Int {
        var p = from
        while (p < text.length && text[p] in openers) {
            p++
            while (p < text.length && isSpace(text[p]) && !isNewline(text[p])) p++
        }
        return p
    }

    private fun atLineStart(text: String, from: Int): Boolean {
        var p = from
        while (p > 0 && (text[p - 1] == ' ' || text[p - 1] == '\t')) p--
        return p > 0 && isNewline(text[p - 1])
    }

    private fun wordAt(text: String, at: Int): String {
        var p = skipOpeners(text, at)
        val start = p
        while (p < text.length && (text[p].isLetter() || (p > start && (text[p] == '\'' || text[p] == '’') && p + 1 < text.length && text[p + 1].isLetter()))) p++
        return text.substring(start, p).lowercase()
    }

    private fun nextIsFunctionWord(text: String, candidate: Int): Boolean {
        val word = wordAt(text, candidate)
        if (word.isEmpty()) return false
        val bare = word.substringBefore('\'').substringBefore('’')
        return StopWords.isStopword(word) || StopWords.isStopword(bare) || word in sentenceOpeners || bare in sentenceOpeners
    }

    private fun nextLooksNumeric(text: String, candidate: Int): Boolean {
        val p = skipOpeners(text, candidate)
        if (p >= text.length) return false
        val c = text[p]
        if (c.isDigit() || c == '§' || c == '°') return true
        var q = p
        while (q < text.length && text[q].isLetter()) q++
        val token = text.substring(p, q)
        return token.length == 1 && c.isUpperCase() || isRoman(token)
    }

    private fun isRoman(token: String): Boolean {
        if (token.isEmpty() || token.length > 6) return false
        if (!token.all { it == 'I' || it == 'V' || it == 'X' || it == 'L' || it == 'C' }) return false
        return romanPattern.matches(token)
    }

    private val romanPattern = Regex("^(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})$")

    /** Decides whether the full stop at [dot] ends a sentence, given the abbreviation and numbering conventions. */
    private fun dotEndsSentence(text: String, dot: Int, sentenceStart: Int, candidate: Int): Boolean {
        val firstToken = skipOpeners(text, sentenceStart)
        val wordStart = wordBefore(text, dot)
        if (wordStart == dot) {
            // No letters before the stop: a number ("2.1.", "12.") or punctuation.
            if (dot == 0 || !text[dot - 1].isDigit()) return true
            var k = dot
            val numberFloor = maxOf(0, dot - MAX_TOKEN)
            while (k > numberFloor && (text[k - 1].isDigit() || text[k - 1] == '.')) k--
            val token = text.substring(k, dot)
            val shortNumbering = token.split('.').filter { it.isNotEmpty() }.let { parts -> parts.isNotEmpty() && parts.all { it.length <= 3 } }
            if (!shortNumbering) return true
            if (k == firstToken || atLineStart(text, k)) return false
            // "Figure 1. Évolution": a caption opens with its label and number.
            val labelStart = wordBefore(text, trimSpaceBack(text, k))
            val label = text.substring(labelStart, trimSpaceBack(text, k)).lowercase()
            if (label.isNotEmpty() && labelStart == firstToken && label in labelWords) return false
            return true
        }
        val word = text.substring(wordStart, dot)
        val lower = word.lowercase()
        if (looksLikeAddress(text, dot)) return true

        // Dotted abbreviations: "e.g.", "i.e.", "U.S.", "J.-C.", "Ph.D.", "c.-à-d."
        var chunkStart = wordStart
        val chunkFloor = maxOf(0, dot - MAX_TOKEN)
        while (chunkStart > chunkFloor && (text[chunkStart - 1].isLetter() || text[chunkStart - 1] == '.' || text[chunkStart - 1] == '-')) chunkStart--
        while (chunkStart < wordStart && (text[chunkStart] == '.' || text[chunkStart] == '-')) chunkStart++
        val chunk = text.substring(chunkStart, dot)
        val segments = chunk.split('.', '-').filter { it.isNotEmpty() }
        if (chunk.contains('.') && segments.size >= 2 && segments.all { it.length <= 2 }) {
            return if (chunk.none { it.isUpperCase() }) false else nextIsFunctionWord(text, candidate)
        }
        if (chunk.contains('-') && segments.size >= 3 && segments.all { it.length <= 2 }) return false

        if (lower in hardAbbreviations) return false
        if (lower in numberAbbreviations) return !nextLooksNumeric(text, candidate)
        if (lower in ambiguousAbbreviations) return nextIsFunctionWord(text, candidate)

        if (word.length == 1) {
            // List markers at the start of a sentence: "A. Première option", "a. ..."
            if (wordStart == firstToken || atLineStart(text, wordStart)) return false
            if (!word[0].isUpperCase()) return true
            // A unit or a scale ("20 °C.", "300 K.") closes the sentence; an initial after a number is rarer than that.
            val beforeLetter = trimSpaceBack(text, wordStart)
            val previousChar = if (beforeLetter > 0) text[beforeLetter - 1] else ' '
            if (previousChar == '\u00B0' || previousChar == '\u00BA' || previousChar == '\u02DA') return true
            if (previousChar.isDigit() && nextIsFunctionWord(text, candidate)) return true
            // Another initial or a bracket follows: "J. M. Dupont", "Smith, J. (2010)".
            val after = skipOpeners(text, candidate)
            if (candidate < text.length && text[candidate] == '(') return false
            if (after + 1 < text.length && text[after].isUpperCase() && text[after + 1] == '.') return false
            val before = trimSpaceBack(text, wordStart)
            val previous = text.substring(wordBefore(text, before), before)
            if (previous.lowercase() in labelWords) return true
            return previous.isNotEmpty() && previous[0].isLowerCase() && nextIsFunctionWord(text, candidate)
        }
        // A roman numeral opening the sentence is a list marker: "II. Méthodes".
        if (wordStart == firstToken && isRoman(word)) return false
        return true
    }

    /** True when the stop closes a web or e-mail address, whose own dots must not be read as abbreviation marks. */
    private fun looksLikeAddress(text: String, dot: Int): Boolean {
        var ts = dot
        val floor = maxOf(0, dot - MAX_TOKEN)
        while (ts > floor && !isSpace(text[ts - 1])) ts--
        val token = text.substring(ts, dot)
        return token.contains('@') || token.contains("://") || token.startsWith("www.", ignoreCase = true)
    }

    private fun trimSpaceBack(text: String, from: Int): Int {
        var p = from
        while (p > 0 && isSpace(text[p - 1]) && !isNewline(text[p - 1])) p--
        return p
    }

    /** "fin.Début": a stop, with no space, between a lower-case word and a capitalised one. URLs, e-mails and file names are left alone. */
    private fun isGluedBoundary(text: String, stop: Int, after: Int, sentenceStart: Int): Boolean {
        val n = text.length
        if (after + 1 >= n) return false
        if (!text[after].isUpperCase() || !text[after + 1].isLowerCase()) return false
        if (stop == 0 || !text[stop - 1].isLowerCase()) return false
        if (wordBefore(text, stop) > stop - 2) return false
        var ts = stop
        val floor = maxOf(0, stop - MAX_TOKEN)
        while (ts > floor && !isSpace(text[ts - 1])) ts--
        var te = after
        val ceiling = minOf(n, after + MAX_TOKEN)
        while (te < ceiling && !isSpace(text[te])) te++
        val token = text.substring(ts, te)
        if (token.contains('@') || token.contains("://") || token.startsWith("www.", ignoreCase = true)) return false
        if (token.count { it == '.' } > 1 && !token.endsWith('.')) return false
        if (text[stop] == '.' && after == stop + 1) return dotEndsSentence(text, stop, sentenceStart, after)
        return text[stop] != '.'
    }
}
