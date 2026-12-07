package io.github.benidrissa.lectio.text

/**
 * Guesses the language of a text from its function words: the few hundred words every text of a language is full of. French and
 * English are the ones the app depends on; Spanish, German, Italian and Portuguese are recognised so that they are not taken for
 * either (a Spanish text is "es", not a doubtful "fr").
 */
object Lang {
    /** "fr", from "fr", "FR", "fr-CA" or "fr_FR": file metadata is not always a bare ISO 639-1 code. */
    internal fun base(code: String): String {
        if (code == "fr" || code == "en") return code
        val end = code.indexOfFirst { it == '-' || it == '_' }
        return (if (end >= 0) code.substring(0, end) else code).trim().lowercase()
    }

    private fun words(list: String): Set<String> = list.split(' ').filter { it.isNotEmpty() }.toSet()

    private val french =
        words(
            "le la les des du un une est et dans que qui pour pas sur avec au aux ce cette ces sont nous vous ils elle elles mais ou où par plus " +
                "être ont leur leurs comme fait peut très aussi sans sous entre cet son sa ses mon ma mes notre votre même tout tous toute " +
                "toutes dont donc car si ne se je tu il on lui y en à était été avait avoir après avant depuis chez vers selon lors quand " +
                "alors encore déjà jamais toujours bien moins autre autres deux trois chaque ainsi puis cela ceci celui celle ceux qu l d j " +
                "n s c m t jusqu lorsqu puisqu est-ce quel quelle quels quelles",
        )
    private val english =
        words(
            "the of and to in is that for it with as was on are by this be from or have an not which we were their has but they at these can " +
                "his her he she you your our its had been would could should will than then there when what who how all also more other " +
                "into only some such if so no do does did about over under between after before during while where those them one two " +
                "may must might shall any each both most many much very just own same through because since until against within without",
        )
    private val spanish =
        words(
            "el los las del una unos unas es y que en por con para como pero sus su al lo se más esta este esto estos estas son fue ha han " +
                "muy también sin sobre entre cuando donde porque ser está están hay tiene tienen todo todos cada otro otra otros otras ya " +
                "nos les mi tu yo ni sí así desde hasta durante según",
        )
    private val german =
        words(
            "der die das und ist in den von zu mit sich des auf für nicht ein eine einer eines einem einen als auch es an werden aus er sie wir " +
                "ihr dem im bei nach wie oder aber wird sind dass nur noch wenn zum zur über vor durch kann können haben hat war waren " +
                "diese dieser dieses man so schon sehr mehr",
        )
    private val italian =
        words(
            "il lo gli una uno di che è e in per un con non sono come più ma della del dei delle degli nel nella nei sul sulla anche se da " +
                "questo questa questi queste al alla alle ai suo sua loro essere stato stata hanno ha molto tutti tutto ogni quando dove " +
                "perché cui già ancora sempre dopo prima tra fra",
        )
    private val portuguese =
        words(
            "o os as um uma uns umas de do da dos das em no na nos nas que e é para por com não como mais mas ao aos à às se seu sua seus " +
                "suas foi são tem têm muito também já sobre entre quando onde porque ser está estão todo todos cada outro outra outros " +
                "outras só até depois antes sem mesmo",
        )

    private val profiles =
        listOf(
            "fr" to french,
            "en" to english,
            "es" to spanish,
            "de" to german,
            "it" to italian,
            "pt" to portuguese,
        )

    /** Letters that point at one language rather than another, used to break ties between the Latin-script languages. */
    private val hints =
        mapOf(
            "fr" to "çœêèùûâîôëï",
            "es" to "ñ¿¡",
            "de" to "äöüß",
            "it" to "ìò",
            "pt" to "ãõ",
        )

    /** Up to four windows spread over the text (a textbook starts with legal notices in another language), so cost does not grow with it. */
    private fun sample(text: String): String {
        val window = 5_000
        if (text.length <= window * 4) return text
        val out = StringBuilder(window * 4 + 8)
        for (k in 0 until 4) {
            val start = ((text.length - window).toLong() * k / 3).toInt()
            out.append(text, start, start + window).append('\n')
        }
        return out.toString()
    }

    /** The ISO 639-1 code of the language ("fr", "en", "es", "de", "it" or "pt"), or "und" when the text is too short or unclear. */
    fun detect(text: String): String {
        val sample = sample(text)
        val tokens = Words.tokens(sample)
        if (tokens.size < 4) return "und"
        val scores = HashMap<String, Double>()
        for ((code, vocabulary) in profiles) {
            var hits = 0
            for (token in tokens) if (token in vocabulary) hits++
            scores[code] = hits.toDouble()
        }
        val lower = sample.lowercase()
        for ((code, letters) in hints) {
            var found = 0
            for (c in lower) if (c in letters) found++
            scores[code] = (scores[code] ?: 0.0) + minOf(found, 6) * 0.35
        }
        val ranked = scores.entries.sortedByDescending { it.value }
        val best = ranked[0]
        val second = ranked[1]
        val share = best.value / tokens.size
        if (best.value < 2.0) return "und"
        if (share < 0.12 && best.value < 6.0) return "und"
        // A text split evenly between two languages is not either of them.
        if (best.value - second.value < maxOf(1.0, best.value * 0.15)) return "und"
        return best.key
    }
}
