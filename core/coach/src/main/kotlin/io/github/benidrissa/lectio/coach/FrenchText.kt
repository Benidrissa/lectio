package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.DocType

/** Small helpers that keep every sentence of the coach in correct French typography. */
internal object FrenchText {
    /** Non-breaking space: goes before `:` `;` `?` `!` and inside « guillemets ». */
    const val NBSP: Char = '\u00A0'

    /** Narrow non-breaking space: separates the thousands of a number. */
    const val NNBSP: Char = '\u202F'

    private val beforeMark = Regex("""(?<=\S) +([:;?!»])""")
    private val afterOpening = Regex("""« +""")

    /** Puts non-breaking spaces where French typography wants them, so that a mark never starts a line. */
    fun typography(text: String): String = afterOpening.replace(beforeMark.replace(text) { "$NBSP${it.groupValues[1]}" }, "«$NBSP")

    /** "9 000": thousands separated by a narrow no-break space. */
    fun count(n: Int): String {
        val digits = Math.abs(n.toLong()).toString()
        val grouped = StringBuilder()
        for ((i, c) in digits.withIndex()) {
            if (i > 0 && (digits.length - i) % 3 == 0) grouped.append(NNBSP)
            grouped.append(c)
        }
        return if (n < 0) "-$grouped" else grouped.toString()
    }

    /** "9 000 mots", "1 mot". */
    fun words(n: Int): String = "${count(n)} ${if (n > 1) "mots" else "mot"}"

    /** "5 minutes", "1 minute", "1 heure", "1 h 30". */
    fun duration(minutes: Int): String {
        val m = minutes.coerceAtLeast(0)
        if (m < 60) return "$m ${if (m > 1) "minutes" else "minute"}"
        val hours = m / 60
        val rest = m % 60
        return if (rest == 0) "$hours ${if (hours > 1) "heures" else "heure"}" else "$hours h ${rest.toString().padStart(2, '0')}"
    }

    /** "1 session", "3 sessions". */
    fun sessions(n: Int): String = "$n ${if (n > 1) "sessions" else "session"}"

    /** "a", "a et b", "a, b et c". */
    fun joinAnd(items: List<String>): String =
        when (items.size) {
            0 -> ""
            1 -> items[0]
            else -> items.dropLast(1).joinToString(", ") + " et " + items.last()
        }

    fun capitalize(text: String): String = if (text.isEmpty()) text else text.substring(0, 1).uppercase() + text.substring(1)

    /** The type of document as a subject: "Cet article scientifique". */
    fun subject(type: DocType): String =
        when (type) {
            DocType.SCIENTIFIC_ARTICLE -> "Cet article scientifique"
            DocType.TEXTBOOK -> "Ce manuel"
            DocType.REPORT -> "Ce rapport"
            DocType.ESSAY -> "Cet essai"
            DocType.NARRATIVE -> "Ce récit"
            DocType.UNKNOWN -> "Ce texte informatif"
        }
}
