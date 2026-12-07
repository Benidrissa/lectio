package io.github.benidrissa.lectio.text

import io.github.benidrissa.lectio.model.PronunciationEntry
import java.text.Normalizer

/*
 * The shared text toolkit. Other modules build against these signatures: keep every public name and parameter list stable.
 * French and English are the supported languages; any other language code falls back to neutral behaviour.
 */

/** Guesses the language of a text. */
object Lang {
    private val french = setOf("le", "la", "les", "des", "est", "et", "une", "dans", "que", "qui", "pour", "pas", "sur", "avec", "du", "au", "ce", "cette", "sont", "nous", "vous", "ils", "elle", "mais", "ou", "où", "par", "plus", "être", "ont", "aux", "ces", "leur", "comme")
    private val english = setOf("the", "of", "and", "to", "in", "is", "that", "for", "it", "with", "as", "was", "on", "are", "by", "this", "be", "from", "or", "have", "an", "not", "which", "we", "were", "their", "has", "but", "they", "at", "these", "can")

    /** Returns "fr", "en", or "und" when the text is too short or neither. */
    fun detect(text: String): String {
        var fr = 0
        var en = 0
        var seen = 0
        for (token in Words.tokens(text.take(20_000))) {
            seen++
            if (token in french) fr++
            if (token in english) en++
        }
        if (seen < 8 || (fr + en) < 3) return "und"
        return if (fr >= en) "fr" else "en"
    }
}

/** Cuts text into sentences. */
object Sentences {
    private val abbreviations =
        setOf(
            "m", "mme", "mlle", "dr", "pr", "prof", "st", "ste", "etc", "cf", "ex", "p", "pp", "vol", "no", "n", "fig", "tab", "chap", "sect", "éd", "ed",
            "al", "env", "art", "av", "apr", "j.-c", "mr", "mrs", "ms", "vs", "e.g", "i.e", "eq", "ref", "approx", "inc", "ltd", "jr", "sr", "op", "cit",
        )

    /** Offsets in [text] where each sentence starts. Empty for blank text, else the first is the offset of the first non-space character's sentence (0). */
    fun starts(text: String, language: String): List<Int> {
        if (text.isBlank()) return emptyList()
        val starts = ArrayList<Int>()
        starts.add(0)
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            if (c == '.' || c == '!' || c == '?' || c == '…') {
                var end = i + 1
                while (end < n && (text[end] == '.' || text[end] == '!' || text[end] == '?' || text[end] == '…')) end++
                while (end < n && (text[end] == '"' || text[end] == '»' || text[end] == '”' || text[end] == ')' || text[end] == '\'' || text[end] == '’')) end++
                var next = end
                while (next < n && text[next].isWhitespace()) next++
                val gap = next > end
                if (gap && next < n && startsSentence(text, next) && !(c == '.' && endsWithAbbreviation(text, i))) {
                    starts.add(next)
                }
                i = maxOf(end, i + 1)
            } else {
                i++
            }
        }
        return starts
    }

    fun split(text: String, language: String): List<String> {
        val starts = starts(text, language)
        return starts.mapIndexed { index, start ->
            val end = if (index + 1 < starts.size) starts[index + 1] else text.length
            text.substring(start, end).trim()
        }
    }

    private fun startsSentence(text: String, at: Int): Boolean {
        val c = text[at]
        return c.isUpperCase() || c.isDigit() || c == '«' || c == '"' || c == '“' || c == '(' || c == '[' || c == '—' || c == '–' || c == '-'
    }

    private fun endsWithAbbreviation(text: String, dot: Int): Boolean {
        var start = dot
        while (start > 0 && (text[start - 1].isLetter() || text[start - 1] == '.' || text[start - 1] == '-')) start--
        val word = text.substring(start, dot).lowercase()
        if (word.isEmpty()) return false
        // A single capital letter before a dot is an initial ("J. Dupont").
        if (word.length == 1 && text[start].isUpperCase()) return true
        return word in abbreviations
    }
}

/** Words, stop words and stems, for matching text against text. */
object Words {
    private val stopFr =
        setOf(
            "le", "la", "les", "l", "un", "une", "des", "du", "de", "d", "et", "ou", "où", "mais", "donc", "or", "ni", "car", "que", "qu", "qui", "quoi", "dont",
            "ce", "cet", "cette", "ces", "se", "s", "sa", "son", "ses", "leur", "leurs", "mon", "ma", "mes", "ton", "ta", "tes", "notre", "nos", "votre", "vos",
            "je", "j", "tu", "il", "elle", "on", "nous", "vous", "ils", "elles", "me", "m", "te", "t", "lui", "y", "en", "ne", "n", "pas", "plus", "moins",
            "à", "au", "aux", "dans", "par", "pour", "sur", "sous", "avec", "sans", "entre", "vers", "chez", "est", "sont", "été", "être", "a", "ont", "avoir",
            "avait", "était", "fait", "faire", "peut", "peuvent", "comme", "si", "aussi", "très", "tout", "tous", "toute", "toutes", "cela", "ça", "c", "ceci",
            "ainsi", "alors", "après", "avant", "bien", "encore", "même", "non", "oui", "puis", "quand", "selon", "tel", "telle", "tels", "telles", "autre", "autres",
        )
    private val stopEn =
        setOf(
            "the", "a", "an", "of", "and", "or", "but", "to", "in", "on", "at", "by", "for", "with", "from", "as", "is", "are", "was", "were", "be", "been", "being",
            "it", "its", "this", "that", "these", "those", "which", "who", "whom", "what", "when", "where", "why", "how", "not", "no", "nor", "so", "than", "then",
            "there", "their", "they", "them", "he", "she", "his", "her", "we", "our", "you", "your", "i", "me", "my", "do", "does", "did", "have", "has", "had",
            "can", "could", "may", "might", "will", "would", "shall", "should", "must", "if", "into", "about", "also", "such", "both", "each", "more", "most", "other",
            "some", "any", "all", "only", "very", "s", "t",
        )

    /** Lower-cased words of [text], in order, with elisions and hyphens split. */
    fun tokens(text: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        for (c in text) {
            if (c.isLetterOrDigit()) {
                current.append(c.lowercaseChar())
            } else if (current.isNotEmpty()) {
                out.add(current.toString())
                current.setLength(0)
            }
        }
        if (current.isNotEmpty()) out.add(current.toString())
        return out
    }

    fun isStopword(token: String, language: String): Boolean =
        when (language) {
            "fr" -> token in stopFr
            "en" -> token in stopEn
            else -> token in stopFr || token in stopEn
        }

    /** A light stem: enough for "études" to match "étude". Accents are removed. */
    fun stem(token: String, language: String): String {
        var word = fold(token)
        if (word.length <= 3) return word
        val suffixes =
            if (language == "en") {
                listOf("ations", "ation", "ingly", "ments", "ment", "ness", "ies", "ing", "ed", "es", "ly", "s")
            } else {
                listOf("issements", "issement", "ations", "ation", "ements", "ement", "euses", "euse", "eaux", "aux", "ives", "ive", "ifs", "if", "ées", "ée", "és", "er", "es", "e", "s", "x")
            }
        for (suffix in suffixes) {
            if (word.length - suffix.length >= 3 && word.endsWith(suffix)) {
                word = word.substring(0, word.length - suffix.length)
                break
            }
        }
        return word
    }

    /** Stems of the content words of [text] (stop words and one-letter tokens dropped), in order, repeats kept. */
    fun stems(text: String, language: String): List<String> =
        tokens(text).filter { it.length > 1 && !isStopword(it, language) }.map { stem(it, language) }

    /** Lower case, accents removed, anything that is not a letter or digit turned into single spaces. */
    fun fold(text: String): String {
        val decomposed = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
        val out = StringBuilder(decomposed.length)
        var space = true
        for (c in decomposed) {
            when {
                Character.getType(c) == Character.NON_SPACING_MARK.toInt() -> Unit
                c.isLetterOrDigit() -> {
                    out.append(c)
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

/** Finding one text inside another when the wording is not letter for letter the same. */
object Fuzzy {
    /**
     * Finds [quote] in [text]: exactly, or ignoring case, accents, punctuation and spacing, or as the best window of words when at least
     * [minShare] of the quote's words are there in order. Returns the character range in [text], or null when it is not there.
     */
    fun locate(quote: String, text: String, minShare: Float = 0.8f): IntRange? {
        val needle = quote.trim()
        if (needle.isEmpty() || text.isEmpty()) return null
        val exact = text.indexOf(needle)
        if (exact >= 0) return exact until exact + needle.length
        val insensitive = text.indexOf(needle, ignoreCase = true)
        if (insensitive >= 0) return insensitive until insensitive + needle.length

        // Word-level search: map each word of the text to its place, then look for the quote's words.
        val words = ArrayList<Triple<String, Int, Int>>()
        var start = -1
        for (i in 0..text.length) {
            val letter = i < text.length && text[i].isLetterOrDigit()
            if (letter && start < 0) start = i
            if (!letter && start >= 0) {
                words.add(Triple(Words.fold(text.substring(start, i)), start, i))
                start = -1
            }
        }
        val wanted = Words.tokens(needle).map { Words.fold(it) }.filter { it.isNotEmpty() }
        if (wanted.isEmpty() || words.isEmpty()) return null
        var best: IntRange? = null
        var bestScore = 0f
        val window = wanted.size + maxOf(2, wanted.size / 4)
        for (from in words.indices) {
            if (words[from].first != wanted[0] && words[from].first != wanted.getOrNull(1)) continue
            var matched = 0
            var cursor = from
            var last = from
            for (word in wanted) {
                var probe = cursor
                while (probe < words.size && probe < from + window && words[probe].first != word) probe++
                if (probe < words.size && probe < from + window) {
                    matched++
                    last = probe
                    cursor = probe + 1
                }
            }
            val score = matched.toFloat() / wanted.size
            if (score > bestScore) {
                bestScore = score
                best = words[from].second until words[last].third
            }
        }
        return if (bestScore >= minShare) best else null
    }

    /** How much of the content of [reference] is found in [candidate], 0..1, by shared stems. */
    fun coverage(reference: String, candidate: String, language: String): Float {
        val wanted = Words.stems(reference, language).toSet()
        if (wanted.isEmpty()) return 0f
        val have = Words.stems(candidate, language).toSet()
        return wanted.count { it in have }.toFloat() / wanted.size
    }
}

/** Prepares text for the voice. */
object SpeechText {
    private val bracketReference = Regex("""\[(?:\d+(?:\s*[-–,;]\s*\d+)*)]""")
    private val spaces = Regex("""\s+""")

    /**
     * The text as the voice should say it: bracketed references such as "[12]" dropped, abbreviations spelled out ("et al." becomes
     * "et collaborateurs", "p." becomes "page"), and the pronunciations of [dictionary] applied.
     */
    fun spoken(text: String, language: String, dictionary: List<PronunciationEntry>): String {
        var out = bracketReference.replace(text, "")
        val expansions =
            if (language == "en") {
                listOf("et al." to "and colleagues", "e.g." to "for example", "i.e." to "that is", "Fig." to "figure", "vs." to "versus")
            } else {
                listOf(
                    "et al." to "et collaborateurs",
                    "pp." to "pages",
                    "p." to "page",
                    "cf." to "voir",
                    "Fig." to "figure",
                    "fig." to "figure",
                    "etc." to "et cetera",
                    "p. ex." to "par exemple",
                    "c.-à-d." to "c'est-à-dire",
                )
            }
        for ((short, long) in expansions) out = replaceWord(out, short, long)
        for (entry in dictionary) {
            if (entry.written.isBlank()) continue
            if (entry.language != null && entry.language != language) continue
            out = replaceWord(out, entry.written, entry.spoken)
        }
        return spaces.replace(out, " ").trim()
    }

    private fun replaceWord(text: String, written: String, spoken: String): String {
        val pattern = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(written) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
        return pattern.replace(text) { spoken }
    }
}
