package io.github.benidrissa.lectio.text

import java.text.Normalizer

/** A word of a text and where it sits: `[start, end)` in the original string. [word] is lower case. */
data class WordSpan(val word: String, val start: Int, val end: Int)

/** Words, stop words and stems, for matching text against text. */
object Words {
    /** Elided forms of French ("l'idée", "qu'il", "jusqu'à"): the apostrophe ends the little word, the rest is a word of its own. */
    private val clitics = setOf("l", "d", "j", "m", "t", "s", "n", "c", "qu", "jusqu", "lorsqu", "puisqu", "quoiqu")

    private fun isInvisible(c: Char): Boolean = c == '­' || c == '​' || c == '‌' || c == '‍' || c == '⁠' || c == '﻿'

    private fun isMark(c: Char): Boolean {
        val type = Character.getType(c)
        return type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt()
    }

    private fun isApostrophe(c: Char): Boolean = c == '\'' || c == '’' || c == 'ʼ' || c == '‘' || c == '`'

    /**
     * The words of [text] with their positions. Letters and digits make words; numbers keep their separators ("3.5", "0,54", "1.000");
     * a French elision is cut at the apostrophe ("l'idée" gives "l" and "idée") while "aujourd'hui" and English "don't" stay whole;
     * a hyphen separates ("peut-être" gives "peut" and "être") unless it only marks a line break inside a word ("inter-\nnational").
     */
    fun spans(text: String): List<WordSpan> {
        val out = ArrayList<WordSpan>()
        val n = text.length
        val word = StringBuilder()
        var start = -1
        var i = 0

        fun flush(end: Int) {
            if (word.isNotEmpty()) out.add(WordSpan(word.toString(), start, end))
            word.setLength(0)
            start = -1
        }

        while (i < n) {
            val c = text[i]
            when {
                isInvisible(c) -> i++
                c.isLetterOrDigit() -> {
                    if (word.isEmpty()) start = i
                    val ligature = if (c.code >= 0xFB00 && c.code <= 0xFB06) letterAlias(c) else null
                    if (ligature != null) word.append(ligature) else word.append(c.lowercaseChar())
                    i++
                }
                isMark(c) && word.isNotEmpty() -> {
                    word.append(c)
                    i++
                }
                isApostrophe(c) && word.isNotEmpty() && i + 1 < n && text[i + 1].isLetter() -> {
                    if (word.toString() in clitics) {
                        flush(i)
                    } else {
                        word.append('\'')
                    }
                    i++
                }
                (c == '.' || c == ',') && word.isNotEmpty() && word.last().isDigit() && i + 1 < n && text[i + 1].isDigit() -> {
                    word.append(c)
                    i++
                }
                (c == ' ' || c == ' ') && word.isNotEmpty() && word.last().isDigit() && isThousandsGroup(text, i + 1) -> i++
                (c == '-' || c == '‐' || c == '‑') && word.isNotEmpty() && word.last().isLetter() -> {
                    val resume = lineBreakHyphenEnd(text, i)
                    if (resume > 0) {
                        i = resume
                    } else {
                        flush(i)
                        i++
                    }
                }
                else -> {
                    flush(i)
                    i++
                }
            }
        }
        flush(n)
        return out
    }

    /** Three digits not followed by a fourth: a group of thousands after a non-breaking space ("9 000"). */
    private fun isThousandsGroup(text: String, from: Int): Boolean {
        if (from + 3 > text.length) return false
        for (k in 0 until 3) if (!text[from + k].isDigit()) return false
        return from + 3 >= text.length || !text[from + 3].isDigit()
    }

    /** For a hyphen at [at] ending a line inside a word, the offset where the word goes on; 0 when it is an ordinary hyphen. */
    private fun lineBreakHyphenEnd(text: String, at: Int): Int {
        var p = at + 1
        while (p < text.length && (text[p] == ' ' || text[p] == '\t')) p++
        if (p >= text.length || (text[p] != '\n' && text[p] != '\r')) return 0
        while (p < text.length && text[p].isWhitespace()) p++
        return if (p < text.length && text[p].isLowerCase()) p else 0
    }

    /** Lower-cased words of [text], in order, with elisions and hyphens split (see [spans]). */
    fun tokens(text: String): List<String> = spans(text).map { it.word }

    fun isStopword(token: String, language: String): Boolean =
        when (Lang.base(language)) {
            "fr" -> token in StopWords.french
            "en" -> token in StopWords.english
            else -> StopWords.isStopword(token)
        }

    /**
     * A light stem: Snowball for French and English (so that "études" and "étude" meet), then a few harmonisations of French verb
     * endings (see [FrenchHarmony]), then accents removed. Other languages are only folded. Tokens with digits are kept as they are.
     */
    fun stem(token: String, language: String): String {
        val code = Lang.base(language)
        val cache = if (code == "fr") frenchStems else if (code == "en") englishStems else null
        if (cache == null || token.length > 40) return computeStem(token, code)
        cache[token]?.let { return it }
        val stem = computeStem(token, code)
        // Real text repeats its words a great deal: a bounded memory of recent stems spares most of the work on a book.
        if (cache.size >= STEM_CACHE_LIMIT) cache.clear()
        cache[token] = stem
        return stem
    }

    private const val STEM_CACHE_LIMIT = 50_000
    private val frenchStems = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val englishStems = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun computeStem(token: String, code: String): String {
        val word = token.lowercase().replace('’', '\'').replace('ʼ', '\'')
        if (word.none { it.isLetter() }) return word
        if (word.any { it.isDigit() }) return stripAccents(word)
        val folded = fold(word)
        if (folded.length <= 3) return folded
        return when (code) {
            "fr" -> fold(FrenchHarmony.apply(FrenchStemmer.stem(word.replace("'", ""))))
            "en" -> fold(EnglishStemmer.stem(word).replace("'", ""))
            else -> folded.replace(" ", "")
        }
    }

    /** Stems of the content words of [text] (stop words and one-letter tokens dropped), in order, repeats kept. */
    fun stems(text: String, language: String): List<String> =
        tokens(text).filter { it.length > 1 && !isStopword(it, language) }.map { stem(it, language) }

    private fun stripAccents(text: String): String {
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
        val out = StringBuilder(decomposed.length)
        for (c in decomposed) if (!isMark(c)) out.append(letterAlias(c) ?: c.toString())
        return out.toString()
    }

    /** Letters that accent stripping alone does not reach ("œuvre" and "oeuvre" are the same word). */
    internal fun letterAlias(c: Char): String? =
        when (c) {
            'œ' -> "oe"
            'æ' -> "ae"
            'ß' -> "ss"
            'ø' -> "o"
            'đ' -> "d"
            'ł' -> "l"
            // Ligatures that PDF text is full of ("ﬁnal" for "final").
            '\uFB00' -> "ff"
            '\uFB01' -> "fi"
            '\uFB02' -> "fl"
            '\uFB03' -> "ffi"
            '\uFB04' -> "ffl"
            '\uFB05', '\uFB06' -> "st"
            else -> null
        }

    /** Lower case, accents removed, anything that is not a letter or digit turned into single spaces. */
    fun fold(text: String): String {
        val decomposed = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
        val out = StringBuilder(decomposed.length)
        var space = true
        for (c in decomposed) {
            when {
                isMark(c) || isInvisible(c) -> Unit
                c.isLetterOrDigit() -> {
                    val alias = letterAlias(c)
                    if (alias != null) out.append(alias) else out.append(c)
                    space = false
                }
                !space -> {
                    out.append(' ')
                    space = true
                }
            }
        }
        return out.toString().trim()
    }
}

/**
 * Harmonises the endings that Snowball leaves apart in French, so that the forms of one verb or participle land close together:
 * "retient", "retenir" and "retenu" all end as "reten", "étudié" and "étude" both as "étud". Applied on top of the faithful stemmer.
 */
internal object FrenchHarmony {
    private val tenirEndings = listOf("iennent", "ienn", "ient", "ien")

    fun apply(stem: String): String {
        var word = stem
        // tenir, venir and their compounds: retient, retiennent, retienne -> reten
        for (ending in tenirEndings) {
            if (word.length >= ending.length + 2 && word.endsWith(ending) && word[word.length - ending.length - 1].let { it == 't' || it == 'v' }) {
                word = word.dropLast(ending.length) + "en"
                break
            }
        }
        // a participle, or a stem that kept its vowel: étudié -> étudi -> étud, retenu -> reten
        val last = word.lastOrNull()
        val minimum = if (last == 'u') 4 else 5
        if ((last == 'i' || last == 'u') && word.length >= minimum && word[word.length - 2] !in "aeiouyàâéèêëîïôùû") {
            word = word.dropLast(1)
        }
        return word
    }
}
