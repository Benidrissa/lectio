package io.github.benidrissa.lectio.text

import io.github.benidrissa.lectio.model.CLIP_MARK
import io.github.benidrissa.lectio.model.PronunciationEntry

/**
 * Prepares text for the voice (section 2.6 of the design, "Nettoyage du texte avant lecture"): bracketed references dropped,
 * abbreviations spelled out, symbols turned into words, addresses shortened, repeated punctuation calmed, and the person's
 * pronunciation dictionary applied.
 */
object SpeechText {
    private class Abbreviation(
        val written: String,
        val spoken: String,
        /** Only when a number follows ("p. 12", "no. 3"): the same letters are ordinary words elsewhere. */
        val needsNumber: Boolean = false,
        val ignoreCase: Boolean = true,
        /** The dot may be missing ("Mme", "Dr"). */
        val optionalDot: Boolean = false,
        /** The stop may also end the sentence ("et al."): it is given back when a new sentence follows. */
        val sentenceEnd: Boolean = false,
        /** An extra condition on what comes before or after, as regex pieces. */
        val before: String = "",
        val after: String = "",
    ) {
        /** A cheap test before the regular expression: the letters the abbreviation always contains. */
        private val anchor: String = written.substringBefore(' ').trimEnd('.').lowercase()

        fun mayMatch(text: String): Boolean = text.contains(anchor, ignoreCase = true)

        val pattern: Regex =
            run {
                val body = written.split(' ').joinToString("\\s*") { Regex.escape(it) }
                val dot = if (optionalDot) "\\.?" else ""
                val lead = "(?<![\\p{L}\\p{N}_.])$before"
                val tail =
                    when {
                        needsNumber -> "(?=\\s*\\d)"
                        after.isNotEmpty() -> after
                        written.endsWith('.') -> "(?!\\p{L})"
                        else -> "(?![\\p{L}\\p{N}_])"
                    }
                val options = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
                Regex("$lead$body$dot$tail", options)
            }
    }

    private val frenchAbbreviations: List<Abbreviation> =
        listOf(
            Abbreviation("et al", "et collaborateurs", sentenceEnd = true, optionalDot = true),
            Abbreviation("et coll.", "et collaborateurs", sentenceEnd = true),
            Abbreviation("p. ex.", "par exemple"),
            Abbreviation("c.-à-d.", "c'est-à-dire"),
            Abbreviation("c-à-d", "c'est-à-dire"),
            Abbreviation("i.e.", "c'est-à-dire"),
            Abbreviation("e.g.", "par exemple"),
            Abbreviation("pp.", "pages", needsNumber = true),
            Abbreviation("p.", "page", needsNumber = true),
            Abbreviation("cf.", "voir"),
            Abbreviation("figs.", "figures"),
            Abbreviation("fig.", "figure"),
            Abbreviation("tab.", "tableau"),
            Abbreviation("tabl.", "tableau"),
            Abbreviation("chap.", "chapitre"),
            Abbreviation("ch.", "chapitre", needsNumber = true),
            Abbreviation("vol.", "volume"),
            Abbreviation("t.", "tome", needsNumber = true),
            Abbreviation("n°", "numéro", after = "(?=\\s*\\d)"),
            Abbreviation("nº", "numéro", after = "(?=\\s*\\d)"),
            Abbreviation("art.", "article", needsNumber = true),
            Abbreviation("éq.", "équation", needsNumber = true),
            Abbreviation("réf.", "référence"),
            Abbreviation("éd.", "édition"),
            Abbreviation("dir.", "sous la direction de"),
            Abbreviation("trad.", "traduction"),
            Abbreviation("coll.", "collection"),
            Abbreviation("env.", "environ", needsNumber = true),
            Abbreviation("etc.", "et cetera", sentenceEnd = true),
            Abbreviation("ibid.", "ibidem"),
            Abbreviation("op. cit.", "ouvrage cité", sentenceEnd = true),
            Abbreviation("av. J.-C.", "avant Jésus-Christ", sentenceEnd = true),
            Abbreviation("apr. J.-C.", "après Jésus-Christ", sentenceEnd = true),
            Abbreviation("vs", "contre", optionalDot = true),
            Abbreviation("MM.", "messieurs", ignoreCase = false),
            Abbreviation("M.", "monsieur", ignoreCase = false, before = "(?<!\\p{Lu}\\.\\s{0,1})", after = "(?=\\s+\\p{Lu}\\p{Ll})"),
            Abbreviation("Mmes", "mesdames", ignoreCase = false, optionalDot = true),
            Abbreviation("Mme", "madame", ignoreCase = false, optionalDot = true),
            Abbreviation("Mlle", "mademoiselle", ignoreCase = false, optionalDot = true),
            Abbreviation("Dr", "docteur", ignoreCase = false, optionalDot = true),
            Abbreviation("Pr", "professeur", ignoreCase = false, optionalDot = true, after = "(?=\\s+\\p{Lu})"),
            Abbreviation("Prof.", "professeur", ignoreCase = false),
            Abbreviation("janv.", "janvier", needsNumber = true),
            Abbreviation("févr.", "février", needsNumber = true),
            Abbreviation("avr.", "avril", needsNumber = true),
            Abbreviation("juil.", "juillet", needsNumber = true),
            Abbreviation("sept.", "septembre", needsNumber = true),
            Abbreviation("oct.", "octobre", needsNumber = true),
            Abbreviation("nov.", "novembre", needsNumber = true),
            Abbreviation("déc.", "décembre", needsNumber = true),
        ).sortedByDescending { it.written.length }

    private val englishAbbreviations: List<Abbreviation> =
        listOf(
            Abbreviation("et al", "and colleagues", sentenceEnd = true, optionalDot = true),
            Abbreviation("e.g.", "for example"),
            Abbreviation("i.e.", "that is"),
            Abbreviation("etc.", "et cetera", sentenceEnd = true),
            Abbreviation("vs", "versus", optionalDot = true),
            Abbreviation("cf.", "compare"),
            Abbreviation("figs.", "figures"),
            Abbreviation("fig.", "figure"),
            Abbreviation("tab.", "table"),
            Abbreviation("eqs.", "equations", needsNumber = true),
            Abbreviation("eq.", "equation", needsNumber = true),
            Abbreviation("chap.", "chapter"),
            Abbreviation("ch.", "chapter", needsNumber = true),
            Abbreviation("sec.", "section", needsNumber = true),
            Abbreviation("vol.", "volume"),
            Abbreviation("nos.", "numbers", needsNumber = true),
            Abbreviation("no.", "number", needsNumber = true),
            Abbreviation("pp.", "pages", needsNumber = true),
            Abbreviation("p.", "page", needsNumber = true),
            Abbreviation("eds.", "editors"),
            Abbreviation("ca.", "circa", needsNumber = true),
            Abbreviation("approx.", "approximately"),
            Abbreviation("ibid.", "ibidem"),
            Abbreviation("op. cit.", "cited work", sentenceEnd = true),
            Abbreviation("n.d.", "no date"),
            Abbreviation("Dr", "Doctor", ignoreCase = false, optionalDot = true, after = "(?=\\.?\\s+\\p{Lu})"),
            Abbreviation("Mr", "Mister", ignoreCase = false, optionalDot = true, after = "(?=\\.?\\s+\\p{Lu})"),
            Abbreviation("Mrs", "Missus", ignoreCase = false, optionalDot = true, after = "(?=\\.?\\s+\\p{Lu})"),
            Abbreviation("Ms", "Miz", ignoreCase = false, optionalDot = true, after = "(?=\\.?\\s+\\p{Lu})"),
            Abbreviation("Prof.", "Professor", ignoreCase = false),
            Abbreviation("Jr.", "Junior", ignoreCase = false),
            Abbreviation("Sr.", "Senior", ignoreCase = false),
            Abbreviation("Jan.", "January", needsNumber = true, ignoreCase = false),
            Abbreviation("Feb.", "February", needsNumber = true, ignoreCase = false),
            Abbreviation("Aug.", "August", needsNumber = true, ignoreCase = false),
            Abbreviation("Sept.", "September", needsNumber = true, ignoreCase = false),
            Abbreviation("Oct.", "October", needsNumber = true, ignoreCase = false),
            Abbreviation("Nov.", "November", needsNumber = true, ignoreCase = false),
            Abbreviation("Dec.", "December", needsNumber = true, ignoreCase = false),
        ).sortedByDescending { it.written.length }

    /** Symbols and what the voice should say for them. */

    private val frenchSymbols =
        mapOf(
            "≥" to " supérieur ou égal à ",
            "≤" to " inférieur ou égal à ",
            "≠" to " différent de ",
            "≈" to " environ égal à ",
            "±" to " plus ou moins ",
            "×" to " fois ",
            "÷" to " divisé par ",
            "→" to " mène à ",
            "⇒" to " implique ",
            "←" to " vient de ",
            "↔" to " correspond à ",
            "√" to " racine carrée de ",
            "∑" to " somme de ",
            "∞" to " infini ",
            "§§" to " paragraphes ",
            "§" to " paragraphe ",
            "©" to " copyright ",
            "%" to " pour cent ",
            "‰" to " pour mille ",
            "&" to " et ",
            "=" to " égale ",
            "@" to " arobase ",
        )

    private val englishSymbols =
        mapOf(
            "≥" to " greater than or equal to ",
            "≤" to " less than or equal to ",
            "≠" to " not equal to ",
            "≈" to " approximately equal to ",
            "±" to " plus or minus ",
            "×" to " times ",
            "÷" to " divided by ",
            "→" to " leads to ",
            "⇒" to " implies ",
            "←" to " comes from ",
            "↔" to " corresponds to ",
            "√" to " square root of ",
            "∑" to " sum of ",
            "∞" to " infinity ",
            "§§" to " sections ",
            "§" to " section ",
            "©" to " copyright ",
            "%" to " percent ",
            "‰" to " per mille ",
            "&" to " and ",
            "=" to " equals ",
            "@" to " at ",
        )

    private val bracketReference = Regex("""\s*\[\s*(?:\d+|[*†‡§])(?:\s*[-–—,;]\s*\d+){0,60}\s*]""")
    private val superscript = Regex("""(?<=[\p{L}\p{N}.,;:!?)»”])[¹²³⁴⁵⁶⁷⁸⁹⁰]+""")
    private val url = Regex("""(?i)\b(?:https?://|ftp://|www\.)[^\s<>"«»]+""")
    private val doi = Regex("""(?i)\bdoi\s*:?\s*10\.\d{4,9}/[^\s<>"«»]+""")
    private val email = Regex("""[\p{L}\p{N}._%+\-]+@[\p{L}\p{N}.\-]+\.\p{L}{2,}""")
    private val lineBreakHyphen = Regex("""(?<=\p{L})[-‐‑]\s*[\r\n]+\s*(?=\p{Ll})""")
    private val currencyPrefix = Regex("""([$£€])\s?(\d[\d\s.,]*\d|\d)""")
    private val currencySuffix = Regex("""(\d)\s?([€$£])(?![\p{L}\p{N}])""")
    private val degrees = Regex("""(\d)\s?[°º˚]\s?([CF])\b""")
    private val degreeOnly = Regex("""(\d)\s?[°˚]""")
    private val plusSign = Regex("""(?<=[\s\p{N}])\+(?=[\s\p{N}\p{L}])""")
    private val minusSign = Regex("""(?<=\s)−(?=\s?\d)|(?<=\p{N})\s−\s(?=\p{N})""")
    private val relation = Regex("""(?<=[\s\p{N}])([<>])(?=[\s\p{N}])""")
    private val decorativeRun = Regex("""[_~=*#\-–—•·▪◦■□◆◇]{3,}""")
    private val bullet = Regex("""(?m)^\s*[•·▪◦‣●*]\s+""")
    private val spaces = Regex("""[\s   ]+""")
    private val emptyBrackets = Regex("""\(\s*\)|\[\s*]""")
    private val openGap = Regex("""([(\[])\s+""")
    private val closeGap = Regex("""\s+([)\]])""")
    private val punctuationGap = Regex("""\s+([,;.])""")
    private val openingQuote = Regex("""[«“„]\s*""")
    private val closingQuote = Regex("""\s*[»”]""")
    private val leadingDash = Regex("""^\s*[—–-]+\s*""")
    private val spacedDash = Regex("""\s[—–]+\s""")
    private val letterOrDigit = Regex("""[\p{L}\p{N}]""")
    private val unspeakable = Regex("[\u00AD\u200B-\u200D\u2060\uFEFF\uE000-\uF8FF]")
    private val control = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]")
    private val pipes = Regex("""[|]+""")
    private val longEllipsis = Regex("""\.{4,}|…{2,}""")
    private val doubleDot = Regex("""(?<!\.)\.\.(?!\.)""")
    private val repeatedMarks = Regex("""[!?]{2,}""")
    private val repeatedCommas = Regex(""",{2,}""")
    private val repeatedSemicolons = Regex(""";{2,}""")
    private val repeatedColons = Regex(""":{2,}""")
    private val commaRuns = Regex("""(?:\s*,){2,}""")
    private val commaBeforeStop = Regex(""",\s*([.!?])""")
    private val leadingPunctuation = Regex("""^\s*[,;:.!?]+\s*""")

    private const val PLACEHOLDER_BASE = ''
    private const val PLACEHOLDER_LIMIT = 4096

    /**
     * The text as the voice should say it: bracketed references such as "[12]" dropped, abbreviations spelled out ("et al." becomes
     * "et collaborateurs", "p." becomes "page"), symbols and addresses turned into words, and the pronunciations of [dictionary] applied
     * on whole words (case-insensitive, longest entry first). Never returns text made only of punctuation: it returns "" then.
     */
    fun spoken(text: String, language: String, dictionary: List<PronunciationEntry>): String {
        val code = Lang.base(language)
        // Soft hyphens, zero-width marks and the private-use glyphs of icon fonts are not speech: dropped, not turned into a pause.
        var out = unspeakable.replace(text, "")
        out = control.replace(out, " ")
        out = lineBreakHyphen.replace(out, "")
        out = spaces.replace(out, " ")

        // The person's pronunciations come first and are set aside, so that nothing below touches the replacement.
        val replacements = ArrayList<String>()
        val entries =
            dictionary
                .filter { it.written.isNotBlank() && (it.language.let { entryLanguage -> entryLanguage == null || Lang.base(entryLanguage) == code }) }
                .sortedByDescending { it.written.length }
        // A plain look at the lower-cased text first: most entries of a long dictionary are not in a given sentence.
        val haystack = if (entries.isEmpty()) "" else out.lowercase().replace('\u2019', '\'')
        for (entry in entries) {
            if (replacements.size >= PLACEHOLDER_LIMIT) break
            val written = entry.written.trim()
            if (!haystack.contains(written.lowercase().replace('\u2019', '\''))) continue
            val pattern = cachedWholeWord(written)
            out =
                pattern.replace(out) {
                    replacements.add(entry.spoken)
                    (PLACEHOLDER_BASE + (replacements.size - 1)).toString()
                }
        }

        out = bracketReference.replace(out, "")
        out = speakSuperscripts(out, code)
        out = shortenAddresses(out, code)
        if (code == "fr" || code == "en") {
            out = expandAbbreviations(out, if (code == "en") englishAbbreviations else frenchAbbreviations)
            out = spellSymbols(out, code)
        }
        out = out.replace('’', '\'').replace('‘', '\'')
        // The spaces that French typography puts inside the guillemets are not wanted once they are plain quotes.
        out = openingQuote.replace(out, "\"")
        out = closingQuote.replace(out, "\"")
        out = calmPunctuation(out)
        out = spaces.replace(out, " ").trim()

        out = restore(out, replacements)
        if (!letterOrDigit.containsMatchIn(out)) return ""
        return out
    }

    /**
     * Whether a block of text is worth reading aloud: false for page numbers ("12", "Page 12", "12 / 40", "- 12 -", roman numerals),
     * lone digits, decorative lines ("* * *", "-----") and anything with fewer than two letters.
     */
    fun isSpeakable(text: String): Boolean {
        val trimmed = text.trim { it.isWhitespace() || it == ' ' || it == ' ' }
        if (trimmed.isEmpty()) return false
        if (trimmed.count { it.isLetter() } < 2) return false
        val core = trimmed.trim { !it.isLetterOrDigit() }.lowercase()
        if (pageNumber.matches(core)) return false
        if (romanNumeral.matches(core) && core.length <= 8 && core !in wordsThatLookRoman) return false
        return true
    }

    private val pageNumber = Regex("""(?:pages?|pp?\.?|folio|f°)?\s*\d+(?:\s*(?:/|sur|of|de)\s*\d+)?""")
    /** Real words made only of roman digits: a heading "Dix" or "Mix" is not a page number. */
    private val wordsThatLookRoman = setOf("dix", "mix", "mi", "di", "li", "mil", "lil")
    private val romanNumeral = Regex("""m{0,3}(cm|cd|d?c{0,3})(xc|xl|l?x{0,3})(ix|iv|v?i{0,3})""")

    private const val SUPERSCRIPT_DIGITS = "\u2070\u00B9\u00B2\u00B3\u2074\u2075\u2076\u2077\u2078\u2079"

    /**
     * A raised number after a long word, a number of four digits or a punctuation mark is a footnote call: dropped. After a short word
     * or a short number it is an exponent ("m²", "10³"): said in words, never dropped, because "E = mc" would be a lie.
     */
    private fun speakSuperscripts(text: String, language: String): String {
        if (text.none { it in SUPERSCRIPT_DIGITS }) return text
        return superscript.replace(text) { match ->
            val before = match.range.first - 1
            val previous = text[before]
            var run = before
            if (previous.isLetter()) {
                while (run >= 0 && text[run].isLetter()) run--
            } else if (previous.isDigit()) {
                while (run >= 0 && text[run].isDigit()) run--
            }
            val length = before - run
            val footnote = !(previous.isLetter() || previous.isDigit()) || (previous.isLetter() && length >= 4) || (previous.isDigit() && length >= 4)
            if (footnote) {
                ""
            } else if (language != "fr" && language != "en") {
                match.value
            } else {
                val power = match.value.map { SUPERSCRIPT_DIGITS.indexOf(it).toString() }.joinToString("")
                val english = language == "en"
                when (power) {
                    "2" -> if (english) " squared " else " au carré "
                    "3" -> if (english) " cubed " else " au cube "
                    else -> if (english) " to the power $power " else " à la puissance $power "
                }
            }
        }
    }

    private val wholeWordCache = java.util.concurrent.ConcurrentHashMap<String, Regex>()

    /** Compiled once per entry: a dictionary of a few hundred words is applied to every sentence of a book. */
    private fun cachedWholeWord(written: String): Regex {
        if (wholeWordCache.size > 2_000) wholeWordCache.clear()
        return wholeWordCache.getOrPut(written) { wholeWord(written) }
    }

    private fun wholeWord(written: String): Regex {
        val body = StringBuilder()
        for (c in written) {
            if (c == '\'' || c == '’') body.append("['’]") else body.append(Regex.escape(c.toString()))
        }
        return Regex("(?<![\\p{L}\\p{N}_])$body(?![\\p{L}\\p{N}_])", setOf(RegexOption.IGNORE_CASE))
    }

    private fun restore(text: String, replacements: List<String>): String {
        if (replacements.isEmpty()) return text
        val out = StringBuilder(text.length)
        for (c in text) {
            val index = c - PLACEHOLDER_BASE
            if (index in replacements.indices && c >= PLACEHOLDER_BASE && c < PLACEHOLDER_BASE + PLACEHOLDER_LIMIT) out.append(replacements[index]) else out.append(c)
        }
        return out.toString()
    }

    private fun shortenAddresses(text: String, language: String): String {
        val english = language == "en"
        var out = if (text.contains("10.")) doi.replace(text, "DOI") else text
        if (!out.contains("://") && !out.contains("www.", ignoreCase = true)) return if (out.contains('@')) email.replace(out, if (english) "e-mail address" else "adresse électronique") else out
        out =
            url.replace(out) { match ->
                var address = match.value
                var tail = ""
                while (address.isNotEmpty() && address.last() in ".,;:!?)]}»”'’\"") {
                    tail = address.last() + tail
                    address = address.dropLast(1)
                }
                val host = address.substringAfter("://").removePrefix("www.").substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
                val spoken =
                    when {
                        host.equals("doi.org", ignoreCase = true) || host.equals("dx.doi.org", ignoreCase = true) -> if (english) "DOI link" else "lien DOI"
                        host.isBlank() -> if (english) "web link" else "lien web"
                        english -> "link to $host"
                        else -> "lien vers $host"
                    }
                spoken + tail
            }
        return if (out.contains('@')) email.replace(out, if (english) "e-mail address" else "adresse électronique") else out
    }

    private fun expandAbbreviations(text: String, abbreviations: List<Abbreviation>): String {
        var out = text
        for (abbreviation in abbreviations) {
            if (!abbreviation.mayMatch(out)) continue
            out =
                abbreviation.pattern.replace(out) { match ->
                    var spoken = abbreviation.spoken
                    if (abbreviation.sentenceEnd && match.value.endsWith('.')) {
                        var next = match.range.last + 1
                        while (next < out.length && out[next].isWhitespace()) next++
                        val endsSentence = next >= out.length || out[next].isUpperCase() || out[next] == '"' || out[next] == '«'
                        if (endsSentence) spoken += "."
                    }
                    spoken
                }
        }
        return out
    }

    private fun spellSymbols(text: String, language: String): String {
        val english = language == "en"
        val symbols = if (english) englishSymbols else frenchSymbols
        var out = text
        out = out.replace("<=", "≤").replace(">=", "≥").replace("==", "=").replace("->", "→").replace("=>", "⇒")
        out = currencyPrefix.replace(out) { m -> "${m.groupValues[2].trim()} ${currencyName(m.groupValues[1], english)}" }
        out = currencySuffix.replace(out) { m -> "${m.groupValues[1]} ${currencyName(m.groupValues[2], english)}" }
        out =
            degrees.replace(out) { m ->
                val scale = if (m.groupValues[2] == "C") "Celsius" else "Fahrenheit"
                "${m.groupValues[1]} ${if (english) "degrees" else "degrés"} $scale"
            }
        out = degreeOnly.replace(out) { m -> "${m.groupValues[1]} ${if (english) "degrees" else "degrés"}" }
        out = plusSign.replace(out, " plus ")
        out = minusSign.replace(out, if (english) " minus " else " moins ")
        out =
            relation.replace(out) { m ->
                if (m.value == ">") (if (english) " greater than " else " supérieur à ") else (if (english) " less than " else " inférieur à ")
            }
        for (symbol in listOf("§§", "§")) out = out.replace(symbol, symbols.getValue(symbol))
        for ((symbol, spoken) in symbols) {
            if (symbol == "§§" || symbol == "§") continue
            out = out.replace(symbol, spoken)
        }
        out = out.replace("™", "").replace("®", "")
        return out
    }

    private fun currencyName(symbol: String, english: Boolean): String =
        when (symbol) {
            "€" -> "euros"
            "$" -> "dollars"
            else -> if (english) "pounds" else "livres sterling"
        }

    private fun calmPunctuation(text: String): String {
        // The sign of a formula shown as a piece of the page, like that of an omission in a quotation: nothing to say.
        var out = if (text.contains(CLIP_MARK)) text.replace(CLIP_MARK, " ") else text
        out = decorativeRun.replace(out, " ")
        out = bullet.replace(out, "")
        out = leadingDash.replace(out, "")
        out = spacedDash.replace(out, ", ")
        out = pipes.replace(out, ", ")
        out = longEllipsis.replace(out, "...").replace("…", "...")
        out = doubleDot.replace(out, ".")
        out = repeatedMarks.replace(out) { if (it.value.contains('?')) "?" else "!" }
        out = repeatedCommas.replace(out, ",")
        out = repeatedSemicolons.replace(out, ";")
        out = repeatedColons.replace(out, ":")
        out = emptyBrackets.replace(out, "")
        out = openGap.replace(out) { it.groupValues[1] }
        out = closeGap.replace(out) { it.groupValues[1] }
        out = punctuationGap.replace(out) { it.groupValues[1] }
        out = commaRuns.replace(out, ",")
        out = commaBeforeStop.replace(out, "$1")
        out = leadingPunctuation.replace(out, "")
        return out
    }
}
