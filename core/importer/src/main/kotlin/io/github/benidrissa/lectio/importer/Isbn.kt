package io.github.benidrissa.lectio.importer

/**
 * Finding the ISBN a book prints about itself, usually on the page behind its title. Only numbers whose check digit is right are
 * kept, each written as the 13 digits a catalogue is asked with.
 */
internal object Isbn {
    // What may stand between two digits of an ISBN: a hyphen or a dash of any length, a space (plain, non-breaking or narrow).
    // Never the end of a line: the number printed under a bar code is followed, on the next line, by another number.
    private const val GAP = "[-\\u2010-\\u2015 \\u00A0\\u202F]"

    // "ISBN", "ISBN-13:", "ISBN 10 :" ... then ten or thirteen digits, written with or without hyphens or spaces.
    private val labelled = Regex("(?i)ISBN(?:$GAP?1[03])?\\s*:?\\s*((?:97[89]$GAP?)?(?:\\d$GAP?){9}[\\dXx])(?!$GAP?\\d)")

    // A number that starts like the ISBN of a book (978, 979) and has its thirteen digits, without the word in front of it.
    private val bare = Regex("(?<![\\d\\u2010-\\u2015-])97[89](?:$GAP?\\d){10}(?!$GAP?\\d)")

    /**
     * The ISBNs found in [text], without repeats: first those that follow the word "ISBN", in the order of the text, then the
     * thirteen-digit numbers that are ISBNs by their shape and their check digit. A book lists several (bound, paperback,
     * electronic): the first is most often the one in hand.
     */
    fun findAll(text: String): List<String> {
        val found = LinkedHashSet<String>()
        labelled.findAll(text).forEach { match -> normalize(match.groupValues[1])?.let(found::add) }
        bare.findAll(text).forEach { match -> normalize(match.value)?.let(found::add) }
        return found.toList()
    }

    /** [raw] as 13 digits when it is a valid ISBN-13 or ISBN-10 once its hyphens and spaces are removed; null otherwise. */
    fun normalize(raw: String): String? {
        val compact = raw.filter { it.isDigit() || it == 'X' || it == 'x' }.uppercase()
        return when {
            compact.length == 13 && compact.all { it.isDigit() } && (compact.startsWith("978") || compact.startsWith("979")) ->
                compact.takeIf { check13(it.substring(0, 12)) == it[12] }
            compact.length == 10 && compact.substring(0, 9).all { it.isDigit() } ->
                if (check10(compact.substring(0, 9)) == compact[9]) ("978" + compact.substring(0, 9)).let { it + check13(it) } else null
            else -> null
        }
    }

    /** The thirteenth digit: the first twelve weighted 1, 3, 1, 3..., and what is missing to reach a multiple of ten. */
    private fun check13(first12: String): Char {
        val sum = first12.withIndex().sumOf { (index, digit) -> (digit - '0') * if (index % 2 == 0) 1 else 3 }
        return '0' + (10 - sum % 10) % 10
    }

    /** The tenth character of the older form: the first nine weighted 10 down to 2, modulo eleven, X standing for ten. */
    private fun check10(first9: String): Char {
        val sum = first9.withIndex().sumOf { (index, digit) -> (digit - '0') * (10 - index) }
        val check = (11 - sum % 11) % 11
        return if (check == 10) 'X' else '0' + check
    }
}
