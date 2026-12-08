package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.countWords

/** What can be wrong with the translation of one stretch of text, found without asking a model. */
internal enum class Problem(val soft: Boolean, val tolerated: Boolean = false) {
    /** Nothing came back for it. */
    MISSING(false),

    /** The answer is the source text, unchanged, though the source is in the language to translate from. */
    ECHO(false),

    /** The answer is in the language it was meant to leave. */
    LANGUAGE(false),

    /** The model added a note of its own ("(Translator's note: ...)"): it is not part of the text. */
    NOTE(false),

    /** A table whose tabs or line breaks do not match the source. */
    STRUCTURE(false),

    /** The digits of the source are not the digits of the translation: something was dropped, added or altered. */
    DIGITS(true),

    /** A URL, a DOI, an e-mail address or a reference marker of the source is not in the translation. */
    PROTECTED(true),

    /** The translation is much shorter or much longer than the source can explain. */
    LENGTH(true),

    /** A convention of the source language went through untouched: "XIXe", "1er", "10 h 30", "5th", "3 p.m.", "March 5". */
    LEAK(true),

    /**
     * The check cannot tell whether the translation is right (numbers spelled out on one side only; a segment that is mostly names,
     * titles kept in the original, quotations or code, which the model rightly leaves as they are). It does not fail the answer: the
     * text is kept and flagged for the reader.
     */
    UNSURE(true, tolerated = true),
}

/**
 * The checks that every answer passes before it is kept. They are cheap and have no opinion on style; they catch what goes wrong in
 * practice: a segment dropped, a clause lost, a sentence left untranslated, a figure altered, an instruction obeyed instead of
 * translated. A "soft" problem still fails the first attempt; if it survives the last one, the text is kept and flagged for the reader.
 */
internal object Check {
    private val url = Regex("""(?:https?://|www\.)[^\s<>"']+""")
    private val doi = Regex("""\b10\.\d{4,9}/[^\s<>"']+""")
    private val email = Regex("""[\w.+-]+@[\w-]+(?:\.[\w-]+)+""")
    private val marker = Regex("""\[\d+(?:\s*[,–-]\s*\d+)*]""")
    private const val TRAILING = ".,;:)]}»”’"

    /** Strings that must reach the translation exactly as they are. */
    fun protectedTokens(text: String): List<String> {
        val links = (url.findAll(text) + doi.findAll(text) + email.findAll(text)).map { trimTrailing(it.value) }
        return (links + marker.findAll(text).map { it.value }).filter { it.isNotEmpty() }.toList()
    }

    /** A link at the end of a sentence does not own the full stop, the comma or the closing bracket that follows it. */
    private fun trimTrailing(link: String): String {
        var t = link
        while (t.isNotEmpty() && t.last() in TRAILING) {
            if (t.last() == ')' && t.count { it == '(' } >= t.count { it == ')' }) break
            t = t.dropLast(1)
        }
        return t
    }

    /** True when [text] has nothing to translate: no letter at all, or only a link, an address or a marker. */
    fun isInert(text: String): Boolean {
        if (text.none { it.isLetter() }) return true
        val stripped = protectedTokens(text).fold(text) { acc, token -> acc.replace(token, " ") }
        return stripped.none { it.isLetter() }
    }

    private fun normalize(text: String): String = text.lowercase().filter { it.isLetterOrDigit() }

    // ---- conventions of the source language that must not survive ---------------------------------------------------------

    private const val MONTHS = "January|February|March|April|May|June|July|August|September|October|November|December"

    /** Written in French, and wrong in English: ordinals, centuries in Roman numerals, the time as "10 h 30". */
    private val frenchOnly =
        listOf(
            // Not "1.5e-3" or "2e5": a number written in scientific notation is the same in both languages.
            Regex("""\b\d+(?:e|er|re|ère|ème|ieme|ième)\b(?![-+]?\d)"""),
            Regex("""\b(?:XXI|XX|XIX|XVIII|XVII|XVI|XV|XIV|XIII|XII|XI|IX|VIII|VII|VI|IV|III|II)(?:e|er|ème)\b"""),
            Regex("""\b\d{1,2}\s?h\s?\d{2}\b"""),
        )

    /** Written in English, and wrong in French: "5th", "3 p.m.", "March 5", "5 March". */
    private val englishOnly =
        listOf(
            Regex("""\b\d+(?:st|nd|rd|th)\b"""),
            Regex("""\b\d{1,2}(?::\d{2})?\s?(?:a\.m\.|p\.m\.)"""),
            Regex("""\b\d{1,2}:\d{2}\s?(?:am|pm)\b"""),
            Regex("""\b(?:$MONTHS)\s+\d{1,2}\b"""),
            Regex("""\b\d{1,2}(?:st|nd|rd|th)?\s+(?:of\s+)?(?:$MONTHS)\b"""),
        )

    /** True when a convention of the source language, found in [source], is still there word for word in [target]. */
    fun leaks(direction: TranslationDirection, source: String, target: String): Boolean {
        val patterns = if (direction == TranslationDirection.FR_TO_EN) frenchOnly else englishOnly
        return patterns.any { pattern -> pattern.findAll(source).any { target.contains(it.value) } }
    }

    private val note = Regex("""[(\[]\s*(?:note|translator|traduction|n\.d\.t|ndt|remarque|sic)\b""", RegexOption.IGNORE_CASE)

    /** The problems of [target] as a translation of [source], for a segment (or fused segments) of a block of [kind]. */
    fun unit(direction: TranslationDirection, kind: BlockKind, source: String, target: String): Set<Problem> {
        val problems = LinkedHashSet<Problem>()
        if (target.isBlank()) return setOf(Problem.MISSING)
        if (kind == BlockKind.TABLE) {
            if (source.count { it == '\t' } != target.count { it == '\t' } || source.count { it == '\n' } != target.count { it == '\n' }) {
                problems.add(Problem.STRUCTURE)
            }
        }
        // Numbers are compared by value: see Numbers. A rendering that cannot be told from a fair one is a doubt, not a failure.
        when (Numbers.compare(source, target)) {
            NumberVerdict.SAME -> Unit
            NumberVerdict.DOUBT -> problems.add(Problem.UNSURE)
            NumberVerdict.DIFFERENT -> problems.add(Problem.DIGITS)
        }
        for (token in protectedTokens(source)) if (!target.contains(token)) {
            problems.add(Problem.PROTECTED)
            break
        }
        val inert = isInert(source)
        val words = countWords(source)
        if (!inert && source.length >= 30) {
            val ratio = target.length.toDouble() / source.length
            val (low, high) = if (source.length >= 200) 0.55 to 1.9 else 0.4 to 2.6
            if (ratio < low || ratio > high) problems.add(Problem.LENGTH)
        }
        // "Plainly in the language to leave": a sentence that mixes both (a French sentence with an English quotation) is judged by neither.
        // A segment that is mostly names, titles kept in their language, quotations or code is rightly returned as it is, or nearly: the
        // model was told to keep them. It is not judged by language, and not failed: the reader is told it could not be checked.
        val unjudgeable = !inert && Names.mostly(source, kind)
        if (inSourceLanguage(direction, source, target, inert, words)) problems.add(if (unjudgeable) Problem.UNSURE else Problem.LANGUAGE)
        if (sameWords(direction, source, target, inert, words)) problems.add(if (unjudgeable) Problem.UNSURE else Problem.ECHO)
        if (!inert && leaks(direction, source, target)) problems.add(Problem.LEAK)
        if (note.containsMatchIn(target) && !note.containsMatchIn(source)) problems.add(Problem.NOTE)
        return problems
    }

    private fun inSourceLanguage(direction: TranslationDirection, source: String, target: String, inert: Boolean, words: Int): Boolean =
        !inert && words >= 8 && Languages.clearly(source, direction.source) && Languages.clearly(target, direction.source)

    private fun sameWords(direction: TranslationDirection, source: String, target: String, inert: Boolean, words: Int): Boolean =
        !inert && words >= 5 && normalize(source) == normalize(target) && Languages.clearly(source, direction.source)

    /**
     * True when [target] reads as [source] left as it was: still in the source's language, or the very same words. Whatever the segment
     * is made of: one title kept in its language is a doubt ([Problem.UNSURE]), but an answer in which most segments came back as they
     * went is an answer that did not translate (see Assess).
     */
    fun looksUntranslated(direction: TranslationDirection, source: String, target: String): Boolean {
        val inert = isInert(source)
        val words = countWords(source)
        return inSourceLanguage(direction, source, target, inert, words) || sameWords(direction, source, target, inert, words)
    }

    /** True when every problem in [problems] is one that a last attempt may leave in place, flagged. */
    fun onlySoft(problems: Set<Problem>): Boolean = problems.all { it.soft }

    /** The problems that stop an answer from being kept at once: what is left when the doubts (see [Problem.UNSURE]) are put aside. */
    fun blocking(problems: Set<Problem>): Set<Problem> = problems.filterNotTo(LinkedHashSet()) { it.tolerated }

    /** True when an answer with [problems] is kept at the repair level [level] (3 is the last: a soft problem is then tolerated, flagged). */
    fun accepts(problems: Set<Problem>, level: Int): Boolean {
        val hard = blocking(problems)
        return hard.isEmpty() || (level == 3 && onlySoft(hard))
    }
}
