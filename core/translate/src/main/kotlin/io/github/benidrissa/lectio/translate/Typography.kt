package io.github.benidrissa.lectio.translate

/**
 * Puts a translation in the typography of its language, whatever the model did. The prompts ask for it; this makes it certain, and
 * makes the small model's output as tidy as the large one's. Idempotent: normalising twice changes nothing more.
 *
 * French spaces that must not break are always the ordinary no-break space U+00A0: the narrow U+202F and the thin space U+2009 are
 * turned into it (every font and the voice engines know U+00A0, and it is what the rest of the app writes). English has no
 * no-break space at all.
 *
 * Conservative on purpose: anything that could be a URL, a time (12:30), a ratio or an unbalanced quotation is left alone.
 */
internal object Typography {
    /** U+00A0. */
    private const val NB = ' '

    /** U+202F, the narrow no-break space, and U+2009, the thin space: both become [NB] in French and a plain space in English. */
    private const val NNB = ' '
    private const val THIN = ' '

    /** What the regexes below mean by "a space that is not a line break": a plain space, [NB], [NNB] or [THIN]. */
    private const val SP = "    "

    fun normalize(text: String, language: String): String = normalized(Masked.of(text), language, 0, false).first

    /**
     * The segments of one block, in order, as one text cut in pieces: a quotation opened in one segment and closed in a later one (a
     * dialogue, a long quotation) keeps its depth from segment to segment, so that the marks inside it are not taken for the outer ones
     * («Presque, dit Ben. ⟨next segment⟩ “L’auteur …” ⟨next⟩ … » must not become « … « … » … »). When the segments do not balance as a
     * whole (a segment is missing, the model forgot a mark), each is put right on its own, and an unbalanced one is left alone.
     */
    fun normalizeUnits(texts: List<String>, language: String): List<String> {
        if (texts.size < 2) return texts.map { normalize(it, language) }
        val masked = texts.map { Masked.of(it) }
        var depth = 0
        for (m in masked) {
            for (q in markKinds(m.text)) {
                depth += if (q == Q.OPEN) 1 else -1
                if (depth < 0) return texts.map { normalize(it, language) }
            }
        }
        if (depth != 0) return texts.map { normalize(it, language) }
        depth = 0
        return masked.map { m ->
            val (out, next) = normalized(m, language, depth, true)
            depth = next
            out
        }
    }

    private fun normalized(masked: Masked, language: String, depth: Int, allowOpen: Boolean): Pair<String, Int> {
        val (out, end) = if (language == "fr") french(masked.text, depth, allowOpen) else english(masked.text, depth, allowOpen)
        return masked.restore(out) to end
    }

    private fun isSpace(c: Char) = c == ' ' || c == NB || c == NNB || c == THIN

    // ---- what is not prose ---------------------------------------------------------------------------------------------------

    /**
     * Code, commands and links are not text of a language: `print("hello")` must not get guillemets, `...` in `foo(...)` must stay three
     * dots, and `--lr=0.001` must keep its sign. Before the typography is put right, each such stretch is replaced by a word made of
     * rare letters (so that it counts as a word for the rules around it), and put back afterwards.
     *
     * Protected: what is between backticks, and the pieces of text between spaces that are a link, an e-mail address, a call
     * (`name(...)`), an assignment or an option (`a=1`, `--lr=1`), an index (`a[0]`), or have an operator (`==`, `->`, `::`, `&&`).
     */
    private class Masked(val text: String, private val originals: List<String>) {
        fun restore(normalised: String): String =
            if (originals.isEmpty()) normalised else mark.replace(normalised) { m -> originals.getOrElse(decode(m.groupValues[1])) { m.value } }

        companion object {
            /** The letters of the Runic block, 41 of them (ᚠ to ᛈ): none is in any text of ours, and none is the opening or closing letter. */
            private const val FIRST = 'ᚠ'
            private const val BASE = 41
            private const val OPEN = 'ᛉ'
            private const val CLOSE = 'ᛊ'
            private val mark = Regex("$OPEN([ᚠ-ᛈ]+)$CLOSE")
            private val backtick = Regex("`[^`\n]+`")
            private val callSpan = Regex("""[\w.]+\([^()\n]*\)""")
            /** A piece of text between spaces, the no-break ones included (a no-break space does not belong to a link). */
            private val piece = Regex("""[^\s\u00A0\u202F\u2009]+""")
            private val codeLike =
                Regex(
                    """^(?:https?://|www\.).*|[\w.+-]+@[\w-]+\.[\w.-]+|.*\w\(.*\).*|.*\w=["'(\[\w].*|.*(?:==|!=|=>|->|::|&&|\|\|).*|.*\w\[["'\w].*\].*|^--?\w[\w-]*.*""",
                )

            private fun encode(index: Int): String {
                var n = index
                val out = StringBuilder()
                do {
                    out.append(FIRST + n % BASE)
                    n /= BASE
                } while (n > 0)
                return "$OPEN$out$CLOSE"
            }

            private fun decode(letters: String): Int = letters.foldRight(0) { c, acc -> acc * BASE + (c - FIRST) }

            fun of(text: String): Masked {
                if (text.indexOf(OPEN) >= 0 || text.none { it == '`' || it == '(' || it == '=' || it == '[' || it == '-' || it == ':' || it == '@' || it == '/' || it == '&' || it == '|' || it == '>' }) {
                    return Masked(text, emptyList())
                }
                val originals = ArrayList<String>()

                fun hide(value: String): String {
                    // A stretch may contain one that was hidden before it (a call around a code span): it is put back inside it now, so
                    // that one pass of [Masked.restore] gives everything back.
                    originals.add(mark.replace(value) { m -> originals.getOrElse(decode(m.groupValues[1])) { m.value } })
                    return encode(originals.lastIndex)
                }
                val withoutSpans = callSpan.replace(backtick.replace(text) { hide(it.value) }) { hide(it.value) }
                val masked =
                    piece.replace(withoutSpans) { m ->
                        // A mask made above is already hidden; a bit of prose that ends a piece (a full stop, a comma) stays prose.
                        val value = m.value
                        if (value.contains(OPEN)) {
                            value
                        } else {
                            val core = value.trimEnd('.', ',', ';', ':', '!', '?', '»', '”', '’')
                            if (core.isNotEmpty() && codeLike.matches(core)) hide(core) + value.substring(core.length) else value
                        }
                    }
                return Masked(masked, originals)
            }
        }
    }

    // ---- French ------------------------------------------------------------------------------------------------------------

    private val percent = Regex("""(\d)[$SP]*%""")

    /** "12 345" and "1 000" in French: a group of three digits after one to three digits takes a no-break space, never a breaking one. */
    private val thousands = Regex("""(?<![\d.,])(\d{1,3}) (?=\d{3}(?!\d))""")

    private val civilities = Regex("""\b(Dr|Mme|Mlle|Mmes|Mlles)\.(?= \p{Lu})""")

    /**
     * A number and what it counts must not be parted by the end of a line: "12,50 $", "8 €", "10 h 30", "1 h 15", "20 min", "5 km".
     * The list of units is short on purpose (no guessing): money, time, and the commonest lengths, weights and sizes.
     */
    private val numberAndUnit = Regex("""(\d) (?=(?:[€£$]|h|min|s|ms|km|m|cm|mm|kg|g|mg|ko|Mo|Go|°C)(?![\p{L}\d]))""")
    private val hourAndMinutes = Regex("""(\d[$NB]h) (?=\d{1,2}(?!\d))""")

    /** Words that take the ligature in French and that models sometimes write without it (the list is short on purpose: no guessing). */
    private val ligatures = Regex("""\b(?:[Cc]oeur|[Oo]euvre|[Ss]oeur|[Bb]oeuf|[Oo]euf|[Oo]eil|[Vv]oeu|[Nn]oeud|[Cc]hoeur|[Mm]anoeuvre)\w*""")

    private val firstOrdinal = Regex("""\b1(?:ère|ere)(s?)\b""")
    private val otherOrdinal = Regex("""\b(\d+|[IVXL]+)(?:ème|ieme|ième)(s?)\b""")

    private val spaceBeforeHigh = Regex("""[$SP]+(?=[?!;:](?:\s|$|["”’)\]]))""")
    private val spaceBeforePercent = Regex("""(\d)[$SP]+%""")
    private val doubleSpace = Regex("""(?<=\S)[ ]{2,}(?=\S)""")
    private val spaceBeforeStop = Regex("""(?<=\S)[ ]+([.,])(?=\s|$)""")
    private val apostrophe = Regex("""(?<=\p{L})['‘`](?=\p{L})""")

    private fun french(input: String, depth: Int, allowOpen: Boolean): Pair<String, Int> {
        var text = commonMarks(input.replace(NNB, NB).replace(THIN, NB))
        val (quoted, end) = quotes(text, french = true, depth, allowOpen)
        text = quoted
        text = highPunctuation(text)
        text = percent.replace(text) { "${it.groupValues[1]}$NB%" }
        text = frenchOrdinals(text)
        text = thousands.replace(text) { "${it.groupValues[1]}$NB" }
        text = numberAndUnit.replace(text) { "${it.groupValues[1]}$NB" }
        text = hourAndMinutes.replace(text) { "${it.groupValues[1]}$NB" }
        text = civilities.replace(text) { it.groupValues[1] }
        text = ligatures.replace(text) { ligatured(it.value) }
        return text to end
    }

    private fun english(input: String, depth: Int, allowOpen: Boolean): Pair<String, Int> {
        // No no-break space of any kind in English: the French spacing that leaks through becomes an ordinary space.
        var text = commonMarks(input.replace(NB, ' ').replace(NNB, ' ').replace(THIN, ' '))
        val (quoted, end) = quotes(text, french = false, depth, allowOpen)
        text = quoted
        // No space before : ; ? ! in English.
        text = spaceBeforeHigh.replace(text, "")
        text = spaceBeforePercent.replace(text) { "${it.groupValues[1]}%" }
        return text to end
    }

    private fun ligatured(word: String): String = if (word.startsWith("Oe")) "Œ" + word.drop(2) else word.replaceFirst("oe", "œ")

    /** 2ème, 3ème, 1ère: not French. The ordinals are 1er, 1re, 2e, 3e, and the same for Roman numerals (XIXe). */
    private fun frenchOrdinals(text: String): String {
        val first = firstOrdinal.replace(text) { "1re${it.groupValues[1]}" }
        return otherOrdinal.replace(first) { "${it.groupValues[1]}e${it.groupValues[2]}" }
    }

    /** The ellipsis, the apostrophe, doubled spaces and a space before a comma or a full stop: the same in both languages. */
    private fun commonMarks(text: String): String {
        var out = text.replace("...", "…")
        out = apostrophe.replace(out, "’")
        // Doubled spaces inside a line (a tab, a line break or an indentation is left as it is).
        out = doubleSpace.replace(out, " ")
        return spaceBeforeStop.replace(out) { it.groupValues[1] }
    }

    private fun highPunctuation(text: String): String {
        val out = StringBuilder(text.length + 8)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val next = text.getOrNull(i + 1)
            val closes = next == null || next.isWhitespace() || next == '»' || next == NB || next == ')' || next == '”' || next == '"' || next == '?' || next == '!'
            if ((c == '?' || c == '!' || c == ';' || c == ':') && closes) {
                // Look at what precedes, past the spaces already there.
                var end = out.length
                while (end > 0 && isSpace(out[end - 1])) end--
                val before = if (end > 0) out[end - 1] else null
                val inTime = c == ':' && before != null && before.isDigit() && next != null && next.isDigit()
                val stackedMarks = before != null && before in "?!;:"
                if (before != null && !inTime && !stackedMarks && (before.isLetterOrDigit() || before in ")»”’\"%…" || end < out.length)) {
                    out.setLength(end)
                    out.append(NB)
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    // ---- quotation marks ---------------------------------------------------------------------------------------------------

    private enum class Q { OPEN, CLOSE }

    /** The quotation marks of [text] in order, opening or closing. A straight quote opens after a space or an opening bracket or dash. */
    private fun markKinds(text: String): List<Q> = marks(text).map { it.second }

    private fun marks(text: String): List<Pair<Int, Q>> {
        val marks = ArrayList<Pair<Int, Q>>()
        for ((i, c) in text.withIndex()) {
            when (c) {
                '«', '“', '„' -> marks.add(i to Q.OPEN)
                '»', '”' -> marks.add(i to Q.CLOSE)
                '"' -> {
                    val before = text.getOrNull(i - 1)
                    val opening = before == null || before.isWhitespace() || before in "([«“—–-" || before == NB
                    marks.add(i to if (opening) Q.OPEN else Q.CLOSE)
                }
            }
        }
        return marks
    }

    /**
     * Rebuilds the quotation marks as « » (nested “ ”) for French, or “ ” (nested ‘ ’) for English, starting [start] quotations deep.
     * Returns the text and the depth it ends at. A text that does not balance on its own is left alone, unless [allowOpen] says that it
     * is one segment of a block that does balance as a whole.
     */
    private fun quotes(text: String, french: Boolean, start: Int, allowOpen: Boolean): Pair<String, Int> {
        val marks = marks(text)
        if (marks.isEmpty()) return text to start
        var depth = start
        for ((_, q) in marks) {
            depth += if (q == Q.OPEN) 1 else -1
            if (depth < 0) return text to start
        }
        if (depth != 0 && !allowOpen) return text to start
        val end = depth
        val replaced = HashMap<Int, String>()
        depth = start
        for ((i, q) in marks) {
            if (q == Q.OPEN) {
                replaced[i] = if (depth == 0) (if (french) "«$NB" else "“") else (if (french) "“" else "‘")
                depth++
            } else {
                depth--
                replaced[i] = if (depth == 0) (if (french) "$NB»" else "”") else (if (french) "”" else "’")
            }
        }
        val out = StringBuilder(text.length + 8)
        for ((i, c) in text.withIndex()) out.append(replaced[i] ?: c.toString())
        var result = out.toString()
        // One no-break space inside French guillemets, none inside English quotation marks.
        result =
            if (french) {
                result.replace(Regex("""«[$SP]*"""), "«$NB").replace(Regex("""[$SP]*»"""), "$NB»")
            } else {
                result.replace(Regex("""[“‘][$SP]+""")) { it.value.take(1) }.replace(Regex("""[$SP]+[”’]""")) { it.value.takeLast(1) }
            }
        return result to end
    }
}
