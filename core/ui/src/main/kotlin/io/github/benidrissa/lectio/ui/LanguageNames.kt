package io.github.benidrissa.lectio.ui

import java.util.Locale

/*
 * The names of languages as the screens write them. The interface is in French, so the names are the French ones.
 */

/** The French name of a language, as it is written inside a sentence: "français", "anglais". Falls back to the code itself. */
fun languageNameInSentence(code: String): String {
    val tag = code.trim()
    val name = Locale.forLanguageTag(tag).getDisplayLanguage(Locale.FRENCH)
    return if (name.isBlank()) tag else name.lowercase(Locale.FRENCH)
}

/** The same name with a capital, for a title or a choice in a list: "Français", "Anglais". */
fun languageNameAsTitle(code: String): String = languageNameInSentence(code).replaceFirstChar { it.titlecase(Locale.FRENCH) }

/**
 * "en français", "en français et en anglais", "en français, en anglais et en espagnol". Saying a language with "en" needs no
 * article, so it reads right for every language. Empty for an empty list.
 */
fun inLanguages(codes: List<String>): String {
    val parts = codes.map { "en " + languageNameInSentence(it) }
    return when (parts.size) {
        0 -> ""
        1 -> parts[0]
        else -> parts.dropLast(1).joinToString(", ") + " et " + parts.last()
    }
}
