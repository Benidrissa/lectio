package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.text.Words

/** The few text tools every rule of the feed shares, on top of the toolkit of the app: one way to cut words, one way to compare. */
internal object TextKit {
    private val groupedDigits = Regex("(?<=\\d)[ \\u00A0\\u202F](?=\\d{3}(?!\\d))")
    private val thousands = Regex("^\\d{1,3}(?:[.,]\\d{3})+$")

    /** "1 000" and "1 000" written as "1000": digits grouped by a space are one number. */
    fun normalizeNumbers(text: String): String = groupedDigits.replace(text, "")

    /** One number, whatever its separators: "1.000", "1,000" and "1000" are "1000"; "3,5" is "3.5". */
    fun number(token: String): String = if (thousands.matches(token)) token.replace(".", "").replace(",", "") else token.replace(',', '.')

    /** The words of [text], in order: lower case, accents removed, elisions cut ("l'idée" gives "l" and "idee"), numbers normalised. */
    fun words(text: String): List<String> =
        Words.tokens(normalizeNumbers(text)).mapNotNull { token ->
            val word = if (token.any { it.isDigit() }) number(token) else Words.fold(token).replace(" ", "")
            word.ifEmpty { null }
        }

    /**
     * The keys of [text] in [language]: the stems of its content words (stop words and single letters dropped) and its numbers
     * as they are, each once, in order of first appearance. Two texts that say the same thing share most of their keys.
     */
    fun keys(text: String, language: String): List<String> {
        val out = LinkedHashSet<String>()
        for (token in Words.tokens(normalizeNumbers(text))) {
            if (token.any { it.isDigit() }) {
                out.add(number(token))
            } else if (token.length > 1 && !Words.isStopword(token, language)) {
                out.add(Words.stem(token, language))
            }
        }
        return out.toList()
    }

    /**
     * For each key of [text] (see [keys]), in order, the forms under which the word may be typed: its stem as written, and the
     * stem of the same word without its accents. A French stem depends on the accents ("durée" gives "dur", "duree" gives
     * "dure"), so an answer typed without accents would lose its keys: a word is found when any of its forms is among the
     * forms of what was typed ([saidForms]). A number has one form.
     */
    fun keyForms(text: String, language: String): Map<String, Set<String>> {
        val out = LinkedHashMap<String, MutableSet<String>>()
        for (token in Words.tokens(normalizeNumbers(text))) {
            if (token.any { it.isDigit() }) {
                val number = number(token)
                out.getOrPut(number) { LinkedHashSet() }.add(number)
            } else if (token.length > 1 && !Words.isStopword(token, language)) {
                val key = Words.stem(token, language)
                val forms = out.getOrPut(key) { LinkedHashSet() }
                forms.add(key)
                forms.add(Words.stem(Words.fold(token).replace(" ", ""), language))
            }
        }
        return out
    }

    /** Every form of every content word and number of [text]: what an answer says, with or without its accents. */
    fun saidForms(text: String, language: String): Set<String> = keyForms(text, language).values.flatMapTo(HashSet()) { it }

    fun isNumber(key: String): Boolean = key.any { it.isDigit() }

    /** A function word ("le", "de", "the", "of"): it carries no content. */
    fun isFunctionWord(token: String, language: String): Boolean = Words.isStopword(token, language)

    /**
     * A stable number for [text], the same for two texts made of the same words in the same order (case, accents and
     * punctuation aside). 0 only for a text without words. The text itself is never stored: this is what is kept of it.
     */
    fun hash(text: String): Long {
        val words = words(text)
        if (words.isEmpty()) return 0
        // FNV-1a over the words joined by a space. The two numbers are those of the algorithm (64-bit offset basis and prime),
        // not rules of the feed: they are not in Thresholds.
        var hash = -0x340d631b7bdddcdbL
        for ((index, word) in words.withIndex()) {
            if (index > 0) hash = (hash xor ' '.code.toLong()) * 0x100000001b3L
            for (c in word) hash = (hash xor c.code.toLong()) * 0x100000001b3L
        }
        return if (hash == 0L) 1 else hash
    }

    /** Length of the longest run of words that [a] and [b] share in the same order, not necessarily side by side. */
    fun commonInOrder(a: List<String>, b: List<String>): Int {
        if (a.isEmpty() || b.isEmpty()) return 0
        var previous = IntArray(b.size + 1)
        var current = IntArray(b.size + 1)
        for (i in a.indices) {
            for (j in b.indices) current[j + 1] = if (a[i] == b[j]) previous[j] + 1 else maxOf(previous[j + 1], current[j])
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.size]
    }

    /**
     * Half up, on a product of factors: 7.5 gives 8, and a 7.4999995 that should have been 7.5 gives 8 too (the value is first
     * brought to four decimals, which is finer than any product of the factors of the rules).
     */
    fun roundHalfUp(value: Float): Int = Math.floor(Math.round(value * 10_000.0) / 10_000.0 + 0.5).toInt()
}
