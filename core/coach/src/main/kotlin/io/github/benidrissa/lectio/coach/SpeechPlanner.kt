package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.PronunciationEntry
import io.github.benidrissa.lectio.model.SkimLevel
import io.github.benidrissa.lectio.model.Skeleton
import io.github.benidrissa.lectio.model.SpanKind
import io.github.benidrissa.lectio.model.SpeechItem
import io.github.benidrissa.lectio.model.SpeechKind
import io.github.benidrissa.lectio.text.Sentences
import io.github.benidrissa.lectio.text.SpeechText

/** What the voice says (design 2.6, functions 5 and 7, and module A.5): one item per sentence, cleaned, in order. */
internal object SpeechPlanner {
    /** The digits, commas and brackets of a footnote call such as "3", "1,2" or "[4]". */
    private val markBody = Regex("""[\s\d,;.*†‡§()\[\]–-]*\d[\s\d,;.*†‡§()\[\]–-]*""")

    /** Superscript digits that a parser kept as plain characters. ² and ³ stay: they are squares and cubes ("m²"). */
    private val unicodeMarks = Regex("""[⁰¹⁴-⁹]+""")

    private fun isEnglish(language: String) = language.lowercase().startsWith("en")

    /**
     * Whether a cleaned text is worth speaking: the toolkit refuses page numbers, lone digits and decorative lines. A long text with letters
     * in it is never one of those, so the toolkit is only asked about the short ones.
     */
    fun isSpeakable(text: String): Boolean {
        if (text.length >= LONG_ENOUGH_TO_SPEAK) {
            var letters = 0
            for (c in text) if (c.isLetter() && ++letters == 2) return true
        }
        return SpeechText.isSpeakable(text)
    }

    private const val LONG_ENOUGH_TO_SPEAK = 30

    /** One sentence to clean: the text still to be cleaned, and what the screen needs to find it again. */
    private class Candidate(val sentence: Int, val kind: SpeechKind, val raw: String)

    /** One block's share of the speech: a fixed notice, or the candidates `[from, to)` (the skim keeps the first one that can be spoken). */
    private class Entry(val block: Block, val notice: SpeechItem?, val firstOnly: Boolean, val from: Int, val to: Int)

    /** When the skim wants only the first sentence, a few are prepared in case the first is only a number or a symbol. */
    private const val FIRST_ONLY_CANDIDATES = 3

    /**
     * The speech is planned in three steps so that the toolkit's cleaning, which has a fixed cost for every call, is called once for
     * hundreds of sentences instead of once for each: the blocks are turned into sentences to clean, those are cleaned in batches, and
     * the items are put together, with the cues of the skim.
     */
    fun speech(
        content: DocumentContent,
        language: String,
        skimOnly: Boolean,
        dictionary: List<PronunciationEntry>,
        fromBlock: Int,
        skeleton: Skeleton?,
        toBlock: Int = Int.MAX_VALUE,
    ): List<SpeechItem> {
        val candidates = ArrayList<Candidate>()
        val entries = ArrayList<Entry>()
        for (block in content.blocks) {
            if (block.index < fromBlock) continue
            if (block.index > toBlock) continue
            val level = skeleton?.level(block.index) ?: SkimLevel.FULL
            plan(block, level, skimOnly, language, candidates, entries)
        }
        val cleaned = cleanAll(candidates, language, dictionary)

        val items = ArrayList<SpeechItem>(candidates.size + entries.size / 8)
        var lastSection: Int? = null
        for (entry in entries) {
            val first = items.size
            val block = entry.block
            if (entry.notice != null) {
                items.add(entry.notice)
            } else {
                for (k in entry.from until entry.to) {
                    val text = cleaned[k]
                    if (!isSpeakable(text)) continue
                    items.add(SpeechItem(block.index, candidates[k].sentence, text, candidates[k].kind))
                    if (entry.firstOnly) break
                }
            }
            if (items.size == first) continue
            // The cue marks the move from one section to the next, never the very start.
            if (skimOnly && lastSection != null && lastSection != block.section) items.add(first, SpeechItem(block.index, -1, "", SpeechKind.SECTION_CUE))
            lastSection = block.section
        }
        return items
    }

    private fun plan(block: Block, level: SkimLevel, skimOnly: Boolean, language: String, candidates: MutableList<Candidate>, entries: MutableList<Entry>) {
        val from = candidates.size
        when (block.kind) {
            BlockKind.HEADING -> {
                if (block.text.isNotBlank()) candidates.add(Candidate(0, SpeechKind.HEADING, withoutMarks(block, 0, block.text.length, footnoteMarks(block))))
                entries.add(Entry(block, null, false, from, candidates.size))
            }
            BlockKind.CAPTION -> {
                addSentences(block, SpeechKind.CAPTION, false, language, candidates)
                entries.add(Entry(block, null, false, from, candidates.size))
            }
            BlockKind.PARAGRAPH, BlockKind.LIST_ITEM, BlockKind.QUOTE ->
                when {
                    !skimOnly || level == SkimLevel.FULL -> {
                        addSentences(block, SpeechKind.TEXT, false, language, candidates)
                        entries.add(Entry(block, null, false, from, candidates.size))
                    }
                    level == SkimLevel.FIRST_SENTENCE -> {
                        addSentences(block, SpeechKind.TEXT, true, language, candidates)
                        entries.add(Entry(block, null, true, from, candidates.size))
                    }
                    else -> Unit
                }
            // A formula, a table or code cannot be read aloud: the voice says so, and the screen shows it.
            BlockKind.FORMULA, BlockKind.TABLE, BlockKind.CODE ->
                if (!skimOnly || level == SkimLevel.FULL) {
                    entries.add(Entry(block, SpeechItem(block.index, -1, notice(block.kind, language), SpeechKind.NOTICE), false, from, from))
                }
            // Footnotes and references are skipped, and so are pictures: their caption is a block of its own.
            BlockKind.FOOTNOTE, BlockKind.REFERENCE, BlockKind.IMAGE -> Unit
        }
    }

    private fun notice(kind: BlockKind, language: String): String {
        val english = isEnglish(language)
        return when (kind) {
            BlockKind.FORMULA -> if (english) "Formula, see the screen." else "Formule, voir l'écran."
            BlockKind.TABLE -> if (english) "Table, see the screen." else "Tableau, voir l'écran."
            else -> if (english) "Code, see the screen." else "Code, voir l'écran."
        }
    }

    private fun addSentences(block: Block, kind: SpeechKind, firstOnly: Boolean, language: String, candidates: MutableList<Candidate>) {
        if (block.text.isBlank()) return
        val starts = block.sentenceStarts.ifEmpty { Sentences.starts(block.text, language) }
        val marks = footnoteMarks(block)
        var added = 0
        for (i in starts.indices) {
            val from = starts[i].coerceIn(0, block.text.length)
            val to = if (i + 1 < starts.size) starts[i + 1].coerceIn(from, block.text.length) else block.text.length
            val raw = withoutMarks(block, from, to, marks)
            candidates.add(Candidate(i, kind, raw))
            added++
            // The skim wants the first sentence that can be spoken: the next ones are prepared only if this one is only a number or a symbol.
            if (firstOnly && (raw.any { it.isLetter() } || added >= FIRST_ONLY_CANDIDATES)) break
        }
    }

    /** The text of `[from, to)` of the block without its footnote calls (and without superscript digits kept as plain characters). */
    private fun withoutMarks(block: Block, from: Int, to: Int, marks: BooleanArray?): String {
        val raw =
            if (marks == null) {
                block.text.substring(from, to)
            } else {
                val kept = StringBuilder(to - from)
                for (i in from until to) if (!marks[i]) kept.append(block.text[i])
                kept.toString()
            }
        return if (raw.any { it in '\u2070'..'\u2079' || it == '\u00B9' }) unicodeMarks.replace(raw, "") else raw
    }

    /** A space that a removed "[3]" leaves before a full stop or a comma. */
    private val strayBeforePunctuation = Regex("""\s+([.,])""")

    /**
     * A word that no text contains, to tell the sentences of a batch apart once they are cleaned together. It begins with a capital: for
     * the toolkit, an abbreviation such as "etc." that is followed by a capital ends its sentence, as it does at the end of the text.
     */
    private const val SEPARATOR_WORD = "Zqxbreakzqx"
    private const val SEPARATOR = " $SEPARATOR_WORD "
    private const val BATCH_SENTENCES = 400
    private const val BATCH_CHARS = 24_000

    /** A last word at least this long cannot end an abbreviation: the toolkit's abbreviations are all shorter. */
    private const val LONGEST_ABBREVIATION = 8

    /** How many words at the end of a plain sentence the toolkit still looks at (the longest dotted abbreviation, "et al.", has two). */
    private const val TAIL_WORDS = 2

    /** Words up to this long are asked about one by one: the toolkit's abbreviations written without a dot ("Dr", "Mme", "vs") are short. */
    private const val SHORT_WORD = 4

    /** How many sentences are cleaned both ways to check that skipping the toolkit changes nothing. */
    private const val SELF_CHECK = 24

    /**
     * A sentence cut into what the toolkit has no reason to touch ([prefix], already tidy) and what it must clean ([input], possibly empty).
     * The toolkit does a great deal (dotted abbreviations, references, symbols, links, quotes, dashes, repeated punctuation, the words of the
     * dictionary), at a cost for each character, and a book has millions. A plain sentence is made only of letters, digits, spaces and the
     * marks `, ; : ! ? '`, in an order that gives the toolkit nothing to do, with no word of the dictionary and no short word that the
     * toolkit itself would spell out ("Dr", "Mme", "vs": it is asked, not assumed). Of such a sentence, only the last words, where a final dot
     * may close an abbreviation ("etc.", "et al."), are given to the toolkit.
     */
    private class Cut(val prefix: String, val input: String)

    private class Screen(dictionary: List<PronunciationEntry>, private val language: String) {
        /** First word of every dictionary entry that applies, lower case. When an entry has no word to look for, nothing is plain. */
        private val guards = HashSet<String>()
        private val everythingIsGuarded: Boolean
        private val shortWords = HashMap<String, Boolean>()

        init {
            var unguarded = false
            for (entry in dictionary) {
                if (entry.written.isBlank() || (entry.language != null && entry.language != language)) continue
                val word = firstWord(entry.written)
                if (word.isEmpty()) unguarded = true else guards.add(word)
            }
            everythingIsGuarded = unguarded
        }

        private fun firstWord(text: String): String {
            val start = text.indexOfFirst { it.isLetterOrDigit() }
            if (start < 0) return ""
            var end = start
            while (end < text.length && text[end].isLetterOrDigit()) end++
            return text.substring(start, end).lowercase()
        }

        /** True when the toolkit would change a sentence that holds [word] (asked once for each word, in the places an abbreviation can stand). */
        private fun isSpelledOut(word: String): Boolean =
            shortWords.getOrPut(word) {
                val probe = "Voir $word Dupont et $word 12 puis $word est là."
                SpeechText.spoken(probe, language, emptyList()) != probe
            }

        private fun isRisky(word: String): Boolean =
            (guards.isNotEmpty() && guards.contains(word.lowercase())) ||
                (word.length <= SHORT_WORD && !word.all { it.isDigit() } && isSpelledOut(word))

        fun cut(raw: String): Cut {
            val whole = Cut("", raw)
            if (everythingIsGuarded) return whole
            val text = raw.trimEnd()
            if (text.isEmpty() || !text[0].isLetterOrDigit()) return whole
            var previous = ' '
            // The last mark of punctuation, forgotten when a letter or a digit comes (spaces do not forget it): two marks in a row are
            // "repeated punctuation" to the toolkit.
            var lastMark = ' '
            var wordStart = -1
            for (i in text.indices) {
                val c = text[i]
                if (c.isLetterOrDigit()) {
                    if (wordStart < 0) wordStart = i
                    lastMark = ' '
                    previous = c
                    continue
                }
                if (wordStart >= 0) {
                    if (isRisky(text.substring(wordStart, i))) return whole
                    wordStart = -1
                }
                when (c) {
                    ' ', '\t', '\n', '\r' -> Unit
                    ',', ';', '.', '!', '?', ':' -> {
                        if (lastMark != ' ') return whole
                        // The toolkit closes up a space before a comma, a semicolon or a full stop.
                        if ((c == ',' || c == ';' || c == '.') && previous.isWhitespace()) return whole
                        // Only the very last character may be a full stop: any other is an abbreviation, a decimal, an address...
                        if (c == '.' && i != text.length - 1) return whole
                        if (c == ':' && (previous.isDigit() || (i + 1 < text.length && text[i + 1].isDigit()))) return whole
                        lastMark = c
                    }
                    '\'' -> Unit
                    else -> return whole
                }
                previous = c
            }
            if (wordStart >= 0 && isRisky(text.substring(wordStart))) return whole

            // Nothing before a final dot can be an abbreviation unless the last word is short.
            if (text.last() != '.') return Cut(collapse(raw), "")
            val dot = text.length - 1
            var lastWordLength = 0
            while (dot - 1 - lastWordLength >= 0 && text[dot - 1 - lastWordLength].isLetterOrDigit()) lastWordLength++
            if (lastWordLength >= LONGEST_ABBREVIATION) return Cut(collapse(raw), "")
            // The tail: the last words, from the space that precedes them.
            var spaces = 0
            var cut = text.length
            while (cut > 0 && spaces < TAIL_WORDS) {
                cut--
                if (text[cut] == ' ') spaces++
            }
            return if (cut <= 0) whole else Cut(collapse(text.substring(0, cut)), text.substring(cut + 1))
        }

        /** Runs of white space become one space, as the toolkit does. */
        private fun collapse(text: String): String {
            var plain = true
            for (i in text.indices) {
                if (text[i] != ' ' && Character.isWhitespace(text[i]) || (text[i] == ' ' && i + 1 < text.length && text[i + 1] == ' ')) {
                    plain = false
                    break
                }
            }
            return if (plain) text.trim() else text.trim().replace(Regex("""\s+"""), " ")
        }
    }

    /** How the last call went, for the tests: how many sentences were cleaned, and how many of them needed the toolkit at all. */
    internal class Report(val sentences: Int, val shortcut: Boolean, val toolkitSentences: Int)

    @Volatile
    internal var lastReport: Report = Report(0, true, 0)

    private fun cleanAll(candidates: List<Candidate>, language: String, dictionary: List<PronunciationEntry>): Array<String> {
        val screen = Screen(dictionary, language)
        val cuts = Array(candidates.size) { screen.cut(candidates[it].raw) }
        // The shortcut is checked against the toolkit on a few sentences; if it ever disagrees, every sentence goes through the toolkit.
        var shortcut = true
        var checked = 0
        for (k in cuts.indices) {
            if (checked >= SELF_CHECK) break
            if (cuts[k].input.length == candidates[k].raw.length) continue
            checked++
            val viaToolkit = tidy(SpeechText.spoken(candidates[k].raw, language, dictionary))
            val viaShortcut = tidy(cuts[k].prefix + " " + (if (cuts[k].input.isEmpty()) "" else SpeechText.spoken(cuts[k].input, language, dictionary)))
            if (viaToolkit != viaShortcut) {
                shortcut = false
                break
            }
        }
        val inputs = Array(candidates.size) { if (shortcut) cuts[it].input else candidates[it].raw }
        lastReport = Report(candidates.size, shortcut, inputs.count { it.isNotBlank() })
        val cleanedInputs = cleanInBatches(inputs, language, dictionary)
        return Array(candidates.size) { k ->
            if (shortcut && cuts[k].prefix.isNotEmpty()) tidy(cuts[k].prefix + " " + cleanedInputs[k]) else tidy(cleanedInputs[k])
        }
    }

    /**
     * Cleans every text, hundreds at a time: the toolkit pays a fixed price for each call. A text that does not begin with a letter or a
     * digit is cleaned alone, because the toolkit treats the start of a text in its own way (a leading dash, a bullet), which a text in
     * the middle of a batch would not get.
     */
    private fun cleanInBatches(inputs: Array<String>, language: String, dictionary: List<PronunciationEntry>): Array<String> {
        val cleaned = Array(inputs.size) { "" }
        var from = 0
        while (from < inputs.size) {
            var to = from
            var chars = 0
            val members = ArrayList<Int>()
            while (to < inputs.size && members.size < BATCH_SENTENCES && (chars < BATCH_CHARS || members.isEmpty())) {
                val input = inputs[to]
                if (input.isNotBlank()) {
                    if (input.trimStart().first().isLetterOrDigit()) {
                        members.add(to)
                        chars += input.length
                    } else {
                        cleaned[to] = SpeechText.spoken(input, language, dictionary)
                    }
                }
                to++
            }
            cleanBatch(inputs, members, language, dictionary, cleaned)
            from = to
        }
        return cleaned
    }

    private fun cleanBatch(inputs: Array<String>, members: List<Int>, language: String, dictionary: List<PronunciationEntry>, cleaned: Array<String>) {
        if (members.isEmpty()) return
        if (members.size > 1 && members.none { inputs[it].contains(SEPARATOR_WORD) }) {
            val pieces = SpeechText.spoken(members.joinToString(SEPARATOR) { inputs[it] }, language, dictionary).split(SEPARATOR_WORD)
            // The toolkit must have kept every separator; if it did not, clean the sentences one by one.
            if (pieces.size == members.size) {
                for ((n, k) in members.withIndex()) cleaned[k] = pieces[n].trim()
                return
            }
        }
        for (k in members) cleaned[k] = SpeechText.spoken(inputs[k], language, dictionary)
    }

    private fun tidy(text: String): String {
        val trimmed = text.trim()
        return if (trimmed.indexOf(" .") < 0 && trimmed.indexOf(" ,") < 0) trimmed else strayBeforePunctuation.replace(trimmed, "$1")
    }

    /** Marks the characters of the superscript digits that are footnote calls. A superscript right after a digit or a unit ("m2", "10^6") is an exponent. */
    private fun footnoteMarks(block: Block): BooleanArray? {
        if (block.spans.isEmpty()) return null
        val text = block.text
        var marks: BooleanArray? = null
        for (span in block.spans) {
            if (span.kind != SpanKind.SUPERSCRIPT) continue
            val start = span.start.coerceIn(0, text.length)
            val end = span.end.coerceIn(start, text.length)
            if (end == start || !markBody.matches(text.substring(start, end))) continue
            if (start > 0 && text[start - 1].isDigit()) continue
            if (looksLikeExponent(text, start, end)) continue
            val flags = marks ?: BooleanArray(text.length).also { marks = it }
            for (i in start until end) flags[i] = true
        }
        return marks
    }

    /** One or two small digits after a one- or two-letter lowercase ASCII word: "m2", "km2", "cm3". */
    private fun looksLikeExponent(text: String, start: Int, end: Int): Boolean {
        if (end - start > 2) return false
        var letters = 0
        var i = start - 1
        while (i >= 0 && text[i] in 'a'..'z') {
            letters++
            i--
        }
        val wordStartsHere = i < 0 || !text[i].isLetterOrDigit()
        return letters in 1..2 && wordStartsHere
    }
}
