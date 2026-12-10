package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.CELL_BREAK
import io.github.benidrissa.lectio.text.Words

/**
 * Whether a segment is mostly something that a translation leaves as it is: names, titles of works kept in their language,
 * quotations, code, or a title set on its own line. Such a segment cannot be judged by the language it is in, nor by whether it
 * changed: the model was told to keep them. The test is cheap and has no opinion on the quality of anything.
 */
internal object Names {
    /** The share of the letters, or of the words, from which a segment counts as "mostly". */
    private const val MOSTLY = 0.6

    /** Quoted words up to this many are a name, a title or a term; more is a quotation, which is translated. */
    private const val QUOTED_NAME_WORDS = 7

    /** A segment of up to this many words, with no mark of the end of a sentence, is a title or a label. */
    private const val LABEL_WORDS = 12

    private val quoted = Regex("""«[^»]*»|“[^”]*”|"[^"]*"|„[^“”]*[“”]""")

    // A closing quote, bracket or space may follow the last mark of a sentence.
    private const val CLOSERS = "»”’\")]   "
    private const val TERMINAL = ".!?…:;"

    /** Tokens that are code: a call, a path, an operator, an identifier with an underscore or a camel hump. */
    private val codeLike = Regex("""\w+\(.*\)|[\w.]+::\w+|\w+(?:\.\w+)+\(|\S*[_=<>{}]\S*|\w*[a-z][A-Z]\w*|-->?|=>""")

    fun mostly(text: String, kind: BlockKind): Boolean {
        val letters = text.count { it.isLetter() }
        if (letters == 0) return false
        // A few quoted words are a name or a title; a quoted sentence is a sentence, and it is to be translated like the others.
        val inQuotes = quoted.findAll(text).filter { m -> Words.spans(m.value).size <= QUOTED_NAME_WORDS }.sumOf { m -> m.value.count { it.isLetter() } }
        if (inQuotes.toDouble() / letters >= 0.5) return true
        // The line break of a cell of a table is not a space for \s: two lines of a cell must not be glued into one token.
        val tokens = text.replace(CELL_BREAK, ' ').split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (tokens.size >= 2 && tokens.count { codeLike.matches(it) }.toDouble() / tokens.size >= 0.5) return true
        val spans = Words.spans(text)
        if (spans.isEmpty()) return false
        // A short segment with no mark of the end of a sentence is a title or a label, not a sentence the model skipped. The items of a
        // list are not: they are sentences cut short, and a list returned as it came is a list that was not translated.
        if (spans.size <= LABEL_WORDS && !endsLikeASentence(text) && kind != BlockKind.TABLE && kind != BlockKind.LIST_ITEM) return true
        return titleShare(text, spans) >= MOSTLY
    }

    private fun endsLikeASentence(text: String): Boolean {
        val last = text.trimEnd().trimEnd(*CLOSERS.toCharArray())
        return last.isNotEmpty() && last.last() in TERMINAL
    }

    /**
     * The share of the words that belong to a run that looks like a name or the title of a work: it starts with a capital that does not
     * merely begin a sentence ("Surveiller et punir", "Histoire de la folie à l'âge classique", "The Lord of the Rings") and goes on
     * through capitalised words and small words, with one plain word allowed after a small one. A comma, a stop or a bracket ends it.
     */
    private fun titleShare(text: String, spans: List<io.github.benidrissa.lectio.text.WordSpan>): Double {
        val n = spans.size
        val upper = BooleanArray(n) { text[spans[it].start].isUpperCase() }
        val small = BooleanArray(n) { k -> isSmall(text, spans, k) }
        val initial = BooleanArray(n) { k -> k == 0 || text.substring(spans[k - 1].end, spans[k].start).any { it in ".!?…\n" } }
        val inRun = BooleanArray(n)
        var k = 0
        while (k < n) {
            val seed = upper[k] && (!initial[k] || (k + 1 < n && upper[k + 1]))
            if (!seed || inRun[k]) {
                k++
                continue
            }
            inRun[k] = true
            var j = k + 1
            var afterSmall = small[k]
            while (j < n) {
                if (text.substring(spans[j - 1].end, spans[j].start).any { it in ",;.:!?()[]«»" }) break
                if (upper[j]) {
                    afterSmall = small[j]
                } else if (small[j]) {
                    afterSmall = true
                } else if (afterSmall) {
                    // The one plain word that a small word brings in: "choses" in "Les Mots et les choses".
                    afterSmall = false
                } else {
                    break
                }
                inRun[j] = true
                j++
            }
            k = j
        }
        return inRun.count { it }.toDouble() / n
    }

    private val linkers =
        setOf(
            "de", "du", "des", "d", "la", "le", "les", "l", "et", "à", "au", "aux", "en", "un", "une", "sur", "sous", "dans", "pour", "par", "avec", "sans", "ou",
            "of", "the", "and", "in", "on", "for", "to", "a", "an", "at", "by", "with", "from", "or",
        )

    /** A small word that holds a title together ("de", "la", "et", "of", "the"), or an elided one ("l'", "d'"). */
    private fun isSmall(text: String, spans: List<io.github.benidrissa.lectio.text.WordSpan>, k: Int): Boolean = spans[k].word in linkers
}
