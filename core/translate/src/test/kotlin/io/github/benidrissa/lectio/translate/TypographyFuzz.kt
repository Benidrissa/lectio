package io.github.benidrissa.lectio.translate

import java.util.Random

/**
 * Random texts for the typography tests: words, spaces of every kind, numbers, ordinals, code and links, and quotations that balance
 * (nested, and cut across the segments of a block). Seeded, so a failure is the same every time.
 */
internal object TypographyFuzz {
    private val plain =
        listOf(
            "le", "chat", "Il", "dit", "?", "!", ";", ":", ",", "…", "...", "12", "1 000", "20 %", "http://a.b/c?d=1", "`x=1`", "f(a, b)", "--lr=0.1", "—", "–", "2ème",
            "1ère", "Dr.", "coeur", "10:30", "a=b", "[12]", " ", " ", " ", "l'étude", "d'un", "5 km", "(sic)", "fin.",
        )
    private val marks = listOf("«" to "»", "“" to "”")

    /** A flat text with no quotation mark. */
    fun plain(random: Random): String = (0 until random.nextInt(12) + 1).joinToString(" ") { plain[random.nextInt(plain.size)] }

    /** Tokens of a text whose quotations balance, nested at most twice. */
    fun quoted(random: Random, depth: Int = 0): List<String> {
        val out = ArrayList<String>()
        repeat(random.nextInt(5) + 1) {
            if (depth < 2 && random.nextInt(3) == 0) {
                val (open, close) = marks[random.nextInt(marks.size)]
                out.add(open)
                out.addAll(quoted(random, depth + 1))
                out.add(close)
            } else {
                out.add(plain[random.nextInt(plain.size)])
            }
        }
        return out
    }

    /** The segments of one block: a balanced text with quotations, cut in one to four segments anywhere. */
    fun segments(random: Random): List<String> {
        val tokens = quoted(random)
        val cuts = (0 until random.nextInt(4)).map { random.nextInt(tokens.size + 1) }.toSortedSet().toList()
        val out = ArrayList<String>()
        var from = 0
        for (cut in cuts + tokens.size) {
            if (cut > from) out.add(tokens.subList(from, cut).joinToString(" "))
            from = maxOf(from, cut)
        }
        return out.ifEmpty { listOf("") }
    }
}
