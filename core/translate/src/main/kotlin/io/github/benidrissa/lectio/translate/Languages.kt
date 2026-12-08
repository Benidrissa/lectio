package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.text.Words

/**
 * Which of French and English a text is in, when it is plainly one of them. It counts the function words that only one of the two
 * languages has ("de", "dans", "il" against "the", "of", "which"); words both have ("a", "on", "or", "en" as a preposition is French
 * only) say nothing.
 *
 * It answers "plainly" or "not sure", never "probably": the app uses it to decide what is NOT sent (text already in the target
 * language), and a wrong "already English" leaves French text untranslated in the translation, which is worse than paying for a
 * paragraph that did not need it. A French paragraph with a long English quotation is not plainly English, and is sent.
 */
internal object Languages {
    /** Function words that only French has, and that only English has, in [text]. */
    fun counts(text: String): Pair<Int, Int> {
        var french = 0
        var english = 0
        for (token in Words.tokens(text.take(20_000))) {
            val fr = Words.isStopword(token, "fr")
            val en = Words.isStopword(token, "en")
            if (fr && !en) french++ else if (en && !fr) english++
        }
        return french to english
    }

    /** True when [text] is in [language] ("fr" or "en"), with at least three of its own function words and four times the other's. */
    fun clearly(text: String, language: String): Boolean {
        val (french, english) = counts(text)
        val own = if (language == "fr") french else if (language == "en") english else return false
        val other = if (language == "fr") english else french
        return own >= 3 && own >= 4 * other
    }
}
