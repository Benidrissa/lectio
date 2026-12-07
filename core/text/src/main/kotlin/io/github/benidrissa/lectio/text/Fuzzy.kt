package io.github.benidrissa.lectio.text

import java.text.Normalizer

/**
 * Finding one text inside another when the wording is not letter for letter the same. This is the guard against invented questions:
 * a quote that the model claims to take from the document must really be in it.
 */
object Fuzzy {
    /**
     * Finds [quote] in [text]: exactly, or ignoring case, accents, punctuation, spacing, typographic quotes and hyphenation, or as the
     * best run of words when at least [minShare] of the quote's words are there, in order, with a few of them changed, added or missing.
     * Returns the character range in [text], or null when it is not there. Quotes shorter than three words must match whole, and a short quote must not sit inside a longer word.
     */
    fun locate(quote: String, text: String, minShare: Float = 0.8f): IntRange? {
        val needle = quote.trim()
        if (needle.isEmpty() || text.isEmpty()) return null
        val exact = findLiteral(text, needle, ignoreCase = false)
        if (exact >= 0) return exact until exact + needle.length
        val insensitive = findLiteral(text, needle, ignoreCase = true)
        if (insensitive >= 0) return insensitive until insensitive + needle.length

        val wanted = fold(needle)
        if (wanted.text.isEmpty()) return null
        val haystack = foldedCached(text)
        wholeWords(haystack, wanted.text)?.let { return it }
        compact(haystack, wanted.text)?.let { return it }

        val wantedWords = wanted.text.split(' ')
        if (wantedWords.size < 3) return null
        return alignWords(haystack, wantedWords, minShare.coerceIn(0.5f, 1f))
    }

    /** A literal match; a short one must not sit inside a longer word ("ses" is not in "dépenses"). */
    private fun findLiteral(text: String, needle: String, ignoreCase: Boolean): Int {
        var at = text.indexOf(needle, 0, ignoreCase)
        while (at >= 0) {
            if (needle.length >= LONG_LITERAL || onWordEdges(text, at, at + needle.length)) return at
            at = text.indexOf(needle, at + 1, ignoreCase)
        }
        return -1
    }

    private const val LONG_LITERAL = 12

    private fun onWordEdges(text: String, start: Int, end: Int): Boolean {
        val startsClean = start == 0 || !text[start - 1].isLetterOrDigit() || !text[start].isLetterOrDigit()
        val endsClean = end >= text.length || !text[end].isLetterOrDigit() || !text[end - 1].isLetterOrDigit()
        return startsClean && endsClean
    }

    /** How much of the content of [reference] is found in [candidate], 0..1, by shared stems. */
    fun coverage(reference: String, candidate: String, language: String): Float {
        val wanted = Words.stems(reference, language).toSet()
        if (wanted.isEmpty()) return 0f
        val have = Words.stems(candidate, language).toSet()
        return wanted.count { it in have }.toFloat() / wanted.size
    }

    // ---- folding with a map back to the original text -------------------------------------------------------------------------

    /** [text] folded to lower-case letters and digits with single spaces, and for each of its characters the range it came from. */
    private class Folded(val text: String, val from: IntArray, val to: IntArray)

    /** The last text folded, with the text itself: one object, so that two threads can never pair a text with another one's fold. */
    private class Cache(val source: String, val folded: Folded)

    // Soft: a folded textbook weighs tens of megabytes, which the system may take back when it needs them.
    @Volatile private var cache: java.lang.ref.SoftReference<Cache>? = null

    private fun foldedCached(text: String): Folded {
        val cached = cache?.get()
        if (cached != null && cached.source === text) return cached.folded
        val folded = fold(text)
        cache = java.lang.ref.SoftReference(Cache(text, folded))
        return folded
    }

    private val decompositions = HashMap<Char, String>()

    private fun plain(c: Char): String {
        if (c.code < 128) return c.lowercaseChar().toString()
        synchronized(decompositions) {
            decompositions[c]?.let { return it }
            val lower = c.lowercase()
            val out = StringBuilder()
            for (d in Normalizer.normalize(lower, Normalizer.Form.NFD)) {
                val type = Character.getType(d)
                if (type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt()) continue
                out.append(Words.letterAlias(d) ?: d.toString())
            }
            val result = out.toString()
            decompositions[c] = result
            return result
        }
    }

    private fun fold(text: String): Folded {
        val out = StringBuilder(text.length)
        var from = IntArray(text.length + 16)
        var to = IntArray(text.length + 16)
        var length = 0
        var space = true
        var i = 0
        val n = text.length

        fun put(c: Char, start: Int, end: Int) {
            if (length >= from.size) {
                from = from.copyOf(from.size * 2)
                to = to.copyOf(to.size * 2)
            }
            out.append(c)
            from[length] = start
            to[length] = end
            length++
        }

        while (i < n) {
            val c = text[i]
            when {
                c == '\u00AD' || c == '\u200B' || c == '\u200C' || c == '\u200D' || c == '\u2060' || c == '\uFEFF' -> i++
                c.isLetterOrDigit() -> {
                    for (d in plain(c)) {
                        if (d.isLetterOrDigit()) {
                            put(d, i, i + 1)
                            space = false
                        }
                    }
                    i++
                }
                else -> {
                    // A hyphen at the end of a line, inside a word, is not a word break: "inter-\nnational".
                    if ((c == '-' || c == '\u2010' || c == '\u2011') && out.isNotEmpty() && out.last() != ' ') {
                        var p = i + 1
                        while (p < n && (text[p] == ' ' || text[p] == '\t')) p++
                        if (p < n && (text[p] == '\n' || text[p] == '\r')) {
                            while (p < n && text[p].isWhitespace()) p++
                            if (p < n && text[p].isLowerCase()) {
                                i = p
                                continue
                            }
                        }
                    }
                    if (!space) {
                        put(' ', i, i + 1)
                        space = true
                    }
                    i++
                }
            }
        }
        var size = out.length
        if (size > 0 && out[size - 1] == ' ') size--
        return Folded(out.substring(0, size), from.copyOf(size), to.copyOf(size))
    }

    private fun range(folded: Folded, start: Int, endExclusive: Int): IntRange = folded.from[start] until folded.to[endExclusive - 1]

    /** The folded quote as a run of whole words of the folded text. */
    private fun wholeWords(haystack: Folded, wanted: String): IntRange? {
        val text = haystack.text
        var at = text.indexOf(wanted)
        while (at >= 0) {
            val end = at + wanted.length
            val startsWord = at == 0 || text[at - 1] == ' '
            val endsWord = end == text.length || text[end] == ' '
            if (startsWord && endsWord) return range(haystack, at, end)
            at = text.indexOf(wanted, at + 1)
        }
        return null
    }

    /** The same, ignoring where the words were cut: "inter national" for "international". Only for quotes long enough to be safe. */
    private fun compact(haystack: Folded, wanted: String): IntRange? {
        val needle = wanted.replace(" ", "")
        if (needle.length < 12 || !wanted.contains(' ') && !haystack.text.contains(' ')) return null
        val text = haystack.text
        val squashed = StringBuilder(text.length)
        val origin = IntArray(text.length)
        for (k in text.indices) {
            if (text[k] != ' ') {
                origin[squashed.length] = k
                squashed.append(text[k])
            }
        }
        var at = squashed.indexOf(needle)
        while (at >= 0) {
            val first = origin[at]
            val last = origin[at + needle.length - 1]
            val startsWord = first == 0 || text[first - 1] == ' '
            val endsWord = last == text.length - 1 || text[last + 1] == ' '
            if (startsWord && endsWord) return range(haystack, first, last + 1)
            at = squashed.indexOf(needle, at + 1)
        }
        return null
    }

    // ---- approximate search by words -----------------------------------------------------------------------------------------

    private fun wordSimilarity(a: String, b: String): Float {
        if (a == b) return 1f
        val longest = maxOf(a.length, b.length)
        if (longest < 4) return 0f
        var common = 0
        while (common < minOf(a.length, b.length) && a[common] == b[common]) common++
        // Same beginning: "retient" and "retenu" differ, "études" and "étude" do not.
        return if (common >= 4 && common >= longest * 0.7) 0.6f else 0f
    }

    /**
     * Aligns the words of the quote with a run of the text allowing words to be changed, added or missing (Sellers' algorithm on words:
     * edit distance with a free start and a free end in the text). Accepts the best run whose cost leaves at least [minShare] of the
     * quote's words matched, and only if the content words of the quote are really there.
     */
    private fun alignWords(haystack: Folded, wanted: List<String>, minShare: Float): IntRange? {
        val text = haystack.text
        val words = ArrayList<String>()
        val wordFrom = ArrayList<Int>()
        val wordTo = ArrayList<Int>()
        var s = 0
        while (s < text.length) {
            var e = s
            while (e < text.length && text[e] != ' ') e++
            if (e > s) {
                words.add(text.substring(s, e))
                wordFrom.add(s)
                wordTo.add(e)
            }
            s = e + 1
        }
        val m = wanted.size
        val n = words.size
        if (n == 0) return null
        val budget = m * (1f - minShare)

        // cost[i] is the best cost of aligning the first i quote words ending at the current text word; origin[i] where it started.
        var cost = FloatArray(m + 1) { it.toFloat() }
        var origin = IntArray(m + 1)
        var nextCost = FloatArray(m + 1)
        var nextOrigin = IntArray(m + 1)
        var bestCost = Float.MAX_VALUE
        var bestStart = -1
        var bestEnd = -1
        for (j in 0 until n) {
            nextCost[0] = 0f
            nextOrigin[0] = j + 1
            for (i in 1..m) {
                val similarity = wordSimilarity(wanted[i - 1], words[j])
                val substitute = cost[i - 1] + (1f - similarity)
                val skipText = cost[i] + 1f
                val skipQuote = nextCost[i - 1] + 1f
                var best = substitute
                var from = origin[i - 1]
                if (skipText < best) {
                    best = skipText
                    from = origin[i]
                }
                if (skipQuote < best) {
                    best = skipQuote
                    from = nextOrigin[i - 1]
                }
                nextCost[i] = best
                nextOrigin[i] = from
            }
            if (nextCost[m] < bestCost) {
                bestCost = nextCost[m]
                bestStart = nextOrigin[m]
                bestEnd = j
            }
            val swapCost = cost
            cost = nextCost
            nextCost = swapCost
            val swapOrigin = origin
            origin = nextOrigin
            nextOrigin = swapOrigin
        }
        if (bestStart < 0 || bestStart > bestEnd || bestCost > budget) return null

        // The words of the quote that carry meaning must be there: a run of function words in the right order is not a quotation.
        val window = words.subList(bestStart, bestEnd + 1).toSet()
        val content = wanted.filter { it.length > 2 && !StopWords.isStopword(it) }
        if (content.isNotEmpty()) {
            val found = content.count { word -> word in window || window.any { wordSimilarity(word, it) > 0f } }
            if (found.toFloat() / content.size < minOf(minShare, 0.75f)) return null
        }
        return range(haystack, wordFrom[bestStart], wordTo[bestEnd])
    }
}
