package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.DocumentParseException
import io.github.benidrissa.lectio.model.ImportError

/*
 * Source note: characters that cannot be told apart on screen (no-break spaces, soft hyphen, zero-width characters, ligature glyphs)
 * are written as numeric code points in this module, never as literals.
 */

/** Small text helpers shared by every reader. */
internal object TextUtil {
    const val NBSP: Char = 0x00A0.toChar()
    const val NARROW_NBSP: Char = 0x202F.toChar()
    const val SOFT_HYPHEN: Char = 0x00AD.toChar()
    const val UNICODE_HYPHEN: Char = 0x2010.toChar()
    const val NB_HYPHEN: Char = 0x2011.toChar()
    const val REPLACEMENT: Char = 0xFFFD.toChar()

    /** Stands in the text where a piece of the original page is shown (see `PageClip`). */
    const val CLIP: Char = io.github.benidrissa.lectio.model.CLIP_CHAR

    fun stripClips(s: String): String = if (s.indexOf(CLIP) < 0) s else collapse(s.replace(CLIP, ' '))

    /**
     * The blanks around each clip of a line, set as they are around a word: one on each side, none after an opening bracket and none
     * before the punctuation that closes ("the mean ([clip]) is", "the term [clip], then"). Where it stands on the page does not
     * say it: a formula is drawn with air of its own around it.
     */
    fun spaceClips(s: String): String {
        if (s.indexOf(CLIP) < 0) return s
        val sb = StringBuilder(s.length + 4)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != CLIP) {
                sb.append(c)
                i++
                continue
            }
            while (sb.isNotEmpty() && sb.last() == ' ') sb.setLength(sb.length - 1)
            if (sb.isNotEmpty() && sb.last() !in CLIP_OPENERS) sb.append(' ')
            sb.append(CLIP)
            i++
            while (i < s.length && s[i] == ' ') i++
            if (i < s.length && s[i] !in CLIP_CLOSERS) sb.append(' ')
        }
        return sb.toString()
    }

    private const val CLIP_OPENERS = "([{«“‘"
    private const val CLIP_CLOSERS = ".,;:!?)]}»”’%"

    private val ligatures =
        mapOf(
            0xFB00 to "ff",
            0xFB01 to "fi",
            0xFB02 to "fl",
            0xFB03 to "ffi",
            0xFB04 to "ffl",
            0xFB05 to "st",
            0xFB06 to "st",
        )
    private val cidArtifact = Regex("""\(cid:\d+\)""")

    /** Characters that behave as a plain space for layout (everything that is not a no-break space). */
    fun isPlainSpace(c: Char): Boolean {
        val x = c.code
        return x == 0x20 || x in 0x09..0x0D || x == 0x85 || x == 0x1680 || (x in 0x2000..0x200A && x != 0x2007) ||
            x == 0x2028 || x == 0x2029 || x == 0x205F || x == 0x3000
    }

    /** No-break spaces: kept in the text (French typography relies on them) but never at the ends of a block. */
    fun isNoBreakSpace(c: Char): Boolean {
        val x = c.code
        return x == 0xA0 || x == 0x202F || x == 0x2007
    }

    /** Zero-width and invisible characters that carry no text. */
    fun isInvisible(c: Char): Boolean {
        val x = c.code
        return x == 0xAD || x == 0x200B || x == 0xFEFF || x == 0x2060 || x == 0x200E || x == 0x200F
    }

    fun isBlankText(s: CharSequence): Boolean = s.all { isPlainSpace(it) || isNoBreakSpace(it) || isInvisible(it) }

    private fun isTrimmable(c: Char): Boolean = isPlainSpace(c) || isNoBreakSpace(c) || isInvisible(c)

    fun trimAll(s: String): String {
        var start = 0
        var end = s.length
        while (start < end && isTrimmable(s[start])) start++
        while (end > start && isTrimmable(s[end - 1])) end--
        return s.substring(start, end)
    }

    /** Collapses every run of plain whitespace into one space and trims; invisible characters are dropped, no-break spaces kept. */
    fun collapse(s: String): String {
        val sb = StringBuilder(s.length)
        var pendingSpace = false
        for (c in s) {
            when {
                isInvisible(c) -> Unit
                isPlainSpace(c) -> pendingSpace = sb.isNotEmpty()
                else -> {
                    if (pendingSpace && !isNoBreakSpace(sb.last()) && !isNoBreakSpace(c)) sb.append(' ')
                    pendingSpace = false
                    sb.append(c)
                }
            }
        }
        return trimAll(sb.toString())
    }

    /** Ligature glyphs and `(cid:NN)` leftovers that PDF extraction produces, control characters dropped, spaces collapsed. */
    fun cleanPdfText(s: String): String {
        var out = s
        if (out.indexOf("(cid:") >= 0) out = cidArtifact.replace(out, "")
        val sb = StringBuilder(out.length + 4)
        for (c in out) {
            val ligature = ligatures[c.code]
            when {
                ligature != null -> sb.append(ligature)
                c == REPLACEMENT -> Unit
                c.isISOControl() && !isPlainSpace(c) -> Unit
                else -> sb.append(c)
            }
        }
        return collapse(sb.toString())
    }

    /** The same for a line of program code, where a run of spaces means something: the runs are kept, only the ends are trimmed. */
    fun cleanPdfCode(s: String): String {
        var out = s
        if (out.indexOf("(cid:") >= 0) out = cidArtifact.replace(out, "")
        val sb = StringBuilder(out.length)
        for (c in out) {
            when {
                c == REPLACEMENT || isInvisible(c) -> Unit
                isPlainSpace(c) -> sb.append(' ')
                c.isISOControl() -> Unit
                else -> sb.append(c)
            }
        }
        return sb.toString().trim()
    }

    private val TERMINALS = setOf('.', '!', '?', '…', ':', ';')
    private val CLOSERS = setOf(')', ']', '»', '"', '”', '’', '\'', NARROW_NBSP, NBSP)

    fun endsWithTerminal(s: String): Boolean {
        val t = s.trimEnd()
        if (t.isEmpty()) return false
        var i = t.length - 1
        while (i > 0 && t[i] in CLOSERS) i--
        return t[i] in TERMINALS
    }

    private val OPENERS = setOf('«', '"', '“', '(', '[', '‘', '\'', '•', '–', '—', '-', '¿', '¡')

    fun startsUpper(s: String): Boolean {
        for (c in s) {
            if (c.isLetter()) return c.isUpperCase()
            if (c.isDigit()) return true
            // A formula taken from the page says nothing about the sentence it opens: the first word after it does.
            if (c in OPENERS || isNoBreakSpace(c) || isPlainSpace(c) || c == CLIP) continue
            return false
        }
        return false
    }

    fun startsLower(s: String): Boolean {
        for (c in s) {
            if (c.isLetter()) return c.isLowerCase()
            // A formula taken from the page says nothing about the sentence it opens: the first word after it does.
            if (c in OPENERS || isNoBreakSpace(c) || isPlainSpace(c) || c == CLIP) continue
            return false
        }
        return false
    }

    fun letterCount(s: String): Int = s.count { it.isLetter() }

    fun wordCount(s: String): Int = io.github.benidrissa.lectio.model.countWords(s)

    /** Lower case, accents removed: for comparing headings and labels. */
    fun fold(s: String): String = io.github.benidrissa.lectio.text.Words.fold(s)

    /** An ISO 639-1 code from whatever a file declares: "fr-FR", "fra", "French". Null when it cannot be told. */
    fun normalizeLanguage(tag: String?): String? {
        val raw = tag?.trim()?.lowercase().orEmpty()
        if (raw.isEmpty() || raw == "und" || raw == "zxx") return null
        val primary = raw.split('-', '_').first()
        if (primary.length == 2 && primary.all { it in 'a'..'z' }) return primary
        return when (primary) {
            "fra", "fre", "french", "français", "francais" -> "fr"
            "eng", "english", "anglais" -> "en"
            "deu", "ger", "german", "deutsch", "allemand" -> "de"
            "spa", "spanish", "español", "espagnol" -> "es"
            "ita", "italian", "italiano", "italien" -> "it"
            "por", "portuguese", "português", "portugais" -> "pt"
            "nld", "dut", "dutch", "néerlandais" -> "nl"
            "ara", "arabic", "arabe" -> "ar"
            "rus", "russian", "russe" -> "ru"
            "zho", "chi", "chinese", "chinois" -> "zh"
            "jpn", "japanese", "japonais" -> "ja"
            else -> null
        }
    }

    fun fail(error: ImportError, message: String, cause: Throwable? = null): Nothing = throw DocumentParseException(error, message, cause)
}

/**
 * Joins the two halves of a word cut at the end of a line ("exem-" + "ple") while keeping the hyphens that belong to the word
 * ("peut-" + "être"). It learns from the document itself: a word seen elsewhere in one form decides how the cut one is written.
 */
internal class Dehyphenator(corpus: Iterable<String>) {
    private val words = HashSet<String>()
    private val hyphenated = HashSet<String>()

    init {
        for (line in corpus) {
            for (m in TOKEN.findAll(line)) {
                val token = m.value.lowercase()
                if (token.indexOf('-') >= 0) {
                    hyphenated.add(token)
                    token.split('-').forEach { if (it.length > 1) words.add(it) }
                } else {
                    words.add(token)
                }
            }
        }
    }

    /** True when [text] ends with a hyphen that may be a line-end cut. */
    fun endsWithHyphen(text: String): Boolean {
        val t = text.trimEnd()
        if (t.length < 2) return false
        val last = t.last()
        if (last == TextUtil.SOFT_HYPHEN) return true
        if (last != '-' && last != TextUtil.UNICODE_HYPHEN && last != TextUtil.NB_HYPHEN) return false
        return t[t.length - 2].isLetterOrDigit()
    }

    /** [head] ends with a hyphen (see [endsWithHyphen]); returns the text with [tail] attached, with or without the hyphen. */
    fun join(head: String, tail: String): String {
        val h = head.trimEnd()
        val t = tail.trimStart()
        if (t.isEmpty()) return h
        val last = h.last()
        if (last == TextUtil.SOFT_HYPHEN) return h.dropLast(1) + t
        val before = h.dropLast(1)
        val a = trailingWord(before)
        val b = leadingWord(t)
        if (a.isEmpty() || !before.last().isLetter()) {
            // A number or a symbol before the hyphen ("COVID-" "19", "1990-" "2000"): the hyphen stays and nothing is inserted.
            return h + t
        }
        return if (keepsHyphen(a, b, t)) before + "-" + t else before + t
    }

    private fun keepsHyphen(a: String, b: String, tail: String): Boolean {
        if (b.isEmpty()) return true
        val la = a.lowercase()
        val lb = b.lowercase()
        if (la.length == 1) return true
        if (tail.first().isUpperCase()) return true
        if ("$la-$lb" in hyphenated) return true
        if (la + lb in words) return false
        if (lb in SUFFIXES) return true
        val stem = la.substringAfterLast('\'').substringAfterLast('’')
        return la in PREFIXES || stem in PREFIXES
    }

    private fun trailingWord(s: String): String {
        var i = s.length
        while (i > 0 && (s[i - 1].isLetter() || ((s[i - 1] == '\'' || s[i - 1] == '’') && i > 1 && s[i - 2].isLetter()))) i--
        return s.substring(i)
    }

    private fun leadingWord(s: String): String {
        var i = 0
        while (i < s.length && s[i].isLetter()) i++
        return s.substring(0, i)
    }

    companion object {
        private val TOKEN = Regex("""\p{L}[\p{L}'’]*(?:-\p{L}[\p{L}'’]*)*""")

        // Parts that make a compound with a hyphen when they begin one.
        private val PREFIXES =
            setOf(
                "peut", "est", "après", "apres", "demi", "grand", "grande", "vice", "ex", "non", "quasi", "semi", "mi", "porte", "chef", "tout",
                "arrière", "arriere", "avant", "belle", "beau", "petit", "petite", "self", "well", "cross", "high", "low", "long", "short",
                "state", "real", "full", "half", "pseudo",
            )

        // Pronouns and particles that follow a hyphen in French inversions and compounds ("dit-il", "est-ce", "celui-ci", "peut-être").
        private val SUFFIXES =
            setOf(
                "il", "ils", "elle", "elles", "on", "nous", "vous", "je", "tu", "ce", "t", "y", "en", "moi", "toi", "lui", "leur", "ci", "là", "la", "le",
                "les", "même", "mêmes", "être", "midi", "dire", "à", "of", "the", "to", "based", "driven", "free", "like", "wide", "specific", "related",
            )
    }
}
