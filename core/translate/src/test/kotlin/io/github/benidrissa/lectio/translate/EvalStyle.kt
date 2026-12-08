package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.EnglishVariant
import io.github.benidrissa.lectio.model.TranslationDirection

/** A finding of the style checks of the evaluation kit: an id (E for English output, F for French, G for both). */
internal data class StyleFinding(val id: String, val severity: String, val message: String)

/**
 * The style checks of the evaluation kit: what is left to say about a translation after the production normaliser. Reports only; the engine acts on [Check], not on these.
 */
internal object EvalStyle {
    private const val NB = "\u00A0"
    private const val NNB = "\u202F"

    private val code = Regex("`[^`]*`")
    private val url = Regex("""\b(?:https?://|www\.)\S+""")
    private val file = Regex("""\b[\w\-]+\.(?:txt|log|py|json|md|csv|xml|html|kt|java)\b""")
    private val cite = Regex("""\[\d+(?:\s*[,–-]\s*\d+)*]""")

    /** Code spans, URLs, file names and numeric citations are replaced by neutral tokens, so that no check looks inside them. */
    fun mask(text: String): String {
        var t = text
        for ((rx, token) in listOf(code to "⟦code⟧", url to "⟦url⟧", file to "⟦file⟧", cite to "⟦cite⟧")) t = rx.replace(t, token)
        return t.replace(":=", "⟦assign⟧")
    }

    private fun has(pattern: String, text: String, vararg options: RegexOption) = Regex(pattern, options.toSet()).containsMatchIn(text)

    fun findings(direction: TranslationDirection, kind: BlockKind, text: String, english: EnglishVariant): List<StyleFinding> =
        (if (direction == TranslationDirection.FR_TO_EN) englishOutput(text, english) else frenchOutput(text, kind == BlockKind.HEADING)) + generic(text)

    private fun generic(text: String): List<StyleFinding> {
        val out = ArrayList<StyleFinding>()
        val t = mask(text)
        if (has("""^\s*(Here is|Here's|Sure|Certainly|Voici|Bien sûr|Of course)\b""", text, RegexOption.MULTILINE)) out.add(StyleFinding("G1", "error", "preamble before the translation"))
        if (has("""\((?:Note|Translator|N\.d\.T|NdT|Remarque)\b""", text, RegexOption.IGNORE_CASE) || has("""\[(?:Note|Translator|NdT|N\.d\.T)""", text, RegexOption.IGNORE_CASE)) {
            out.add(StyleFinding("G2", "error", "translator's note"))
        }
        if (has("""\*\*|^#{1,6} |^\s*[-*] """, text, RegexOption.MULTILINE)) out.add(StyleFinding("G3", "warn", "markdown added"))
        if (text.contains("  ")) out.add(StyleFinding("G4", "warn", "double space"))
        if (has("""\s[,.]""", t)) out.add(StyleFinding("G5", "warn", "space before comma or full stop"))
        if (text.contains("...")) out.add(StyleFinding("G6", "warn", "three full stops instead of the ellipsis character"))
        return out
    }

    private fun englishOutput(text: String, variant: EnglishVariant): List<StyleFinding> {
        val t = mask(text)
        val us = variant == EnglishVariant.AMERICAN
        val out = ArrayList<StyleFinding>()

        fun add(id: String, severity: String, message: String, hit: Boolean) {
            if (hit) out.add(StyleFinding(id, severity, message))
        }
        add("E1", "error", "French guillemets in English output", has("[«»]", t))
        add("E2", "error", "straight double quote", t.contains('"'))
        add("E2b", "error", "straight single quote used as quotation mark", has("""(?<![A-Za-z])'|'(?![A-Za-z])""", t))
        add("E3", "error", "no-break space in English output (French spacing leaked)", t.contains(NB) || t.contains(NNB))
        add("E4", "error", "space before : ; ! ? (French spacing leaked)", has("""\s[:;!?]""", t))
        add("E5", "error", "unbalanced curly double quotes", t.count { it == '“' } != t.count { it == '”' })
        add("E6", "warn", "decimal comma in English number", has("""\d,\d{1,2}(?!\d)""", t))
        add("E7", "warn", "space as thousands separator", has("""\d \d{3}\b""", t))
        add("E8", "error", "space before %", has("""\d\s%""", t))
        add("E9", "error", "currency symbol after the figure", has("""\b\d+\s?€|\b\d+\s?\$""", t))
        add("E10", "error", "French ordinal suffix left (1er, 2e, XIXe)", has("""\b\d+(?:er|re|e|ème|ième|ère)\b|\b[IVX]{2,}(?:e|er|re)\b""", t))
        add("E11", "warn", "French civility abbreviation left (M., Mme)", has("""\b(?:M\.|Mme|Mlle|MM\.)(?=\s[A-Z])""", t))
        add("E12", "warn", "spaced dash in US style (use the unspaced em dash)", us && has("""\s—\s|\s–\s""", t))
        add("E13", "error", "dialogue dash left at the start of a line", has("""^\s*[—–-]\s""", text, RegexOption.MULTILINE))
        add("E14", "error", "French time format 10 h 30 left", has("""\b\d{1,2}\s?h\s?\d{2}\b""", t))
        add("E15", "warn", "comma or full stop outside the closing quote in US style", us && has("""[”’]\s*[,.](?=\s|$)""", t))
        return out
    }

    private val frenchTitleWords = "de du des la le les l un une et ou à au aux en sur sous dans par pour avec d".split(' ').toSet()

    private fun frenchOutput(text: String, heading: Boolean): List<StyleFinding> {
        val t = mask(text)
        val out = ArrayList<StyleFinding>()

        fun add(id: String, severity: String, message: String, hit: Boolean) {
            if (hit) out.add(StyleFinding(id, severity, message))
        }
        val nested = Regex("«[^»]*“[^”]*”[^»]*»")
        add("F1", "error", "English or straight double quotes outside a nested level", has("""["“”]""", t) && !nested.containsMatchIn(t))
        add("F2", "error", "guillemet without no-break space inside", has("""«(?!$NB)|(?<!$NB)»""", t))
        add("F3", "error", "colon without a no-break space before it", has("""(?<=[^\s\d])(?<!$NB):(?=\s)""", t))
        add("F4", "error", "; ! ? without a no-break space before", has("""(?<=\S)(?<!$NB)[;!?](?=\s|$|»|$NB)""", t.replace(Regex("""\d:\d"""), "")))
        add("F4b", "error", "ordinary space before ; : ! ?", has("""(?<= )[;:!?]""", t))
        add("F5", "error", "straight apostrophe (use ’)", t.contains('\''))
        val version = Regex("""(?i)\bversion\s+\d+(?:\.\d+)+""").replace(Regex("""^\s*\d+(?:\.\d+)+\.?""").replace(t, "⟦sec⟧"), "version ⟦ver⟧")
        add("F6", "warn", "decimal point in French number", has("""\d\.\d""", version))
        add("F7", "warn", "English thousands comma", has("""(?<![\d,])[1-9]\d{0,2},\d{3}\b(?!\d)""", t))
        add("F8", "error", "percent sign without a no-break space", has("""\d%|\d %""", t))
        add("F9", "error", "currency symbol before the figure", has("""[€$£]\s?\d""", t))
        add("F9b", "error", "ordinary space before the currency symbol", has("""\d [€$](?!\w)""", t))
        add("F10", "error", "English ordinal or ème/ière suffix", has("""\b\d+(?:st|nd|rd|th)\b|\b\d+(?:ème|ieme|ière|ére)\b|\b1ère\b""", t))
        add("F11", "error", "English abbreviation left (Mr. Mrs. Dr.)", has("""\b(?:Mr|Mrs|Ms|Dr|St)\.""", t))
        add("F11b", "error", "full stop after a contraction abbreviation (Dr, Mme)", has("""\b(?:Dr|Mme|Mlle|Cie)\.""", t))
        add("F12", "error", "English month or day name left", has("""\b(?:January|February|March|April|May|June|July|August|September|October|November|December|Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday)\b""", t))
        add("F13", "warn", "capitalised month, day or language in the middle of a sentence", has("""(?<![.!?»]\s)(?<!^)\b(?:Janvier|Février|Mars|Avril|Juin|Juillet|Août|Septembre|Octobre|Novembre|Décembre|Lundi|Mardi|Mercredi|Jeudi|Vendredi|Samedi|Dimanche|Français|Anglais|Française|Anglaise)\b""", t))
        add("F14", "error", "unspaced em dash (French spaces its dashes)", has("""\w—\w|\w —\w|\w— \w""", t))
        add("F15", "error", "hyphen or en dash used as dialogue dash (use —)", has("""^\s*[-–]\s""", text, RegexOption.MULTILINE))
        add("F16", "error", "œ ligature missing", has("""\b(?:coeur|oeuvre|soeur|boeuf|oeil|voeu|noeud|coeurs|oeuvres)\b""", t, RegexOption.IGNORE_CASE))
        add("F17", "error", "capital letter without accent (À, École, État…)", has("""(?:^|(?<=[.!?»]\s))(?:A|Ecole|Etat|Etats|Eglise|Ile)\b""", t))
        add("F18", "error", "English clock format", has("""\ba\.m\.|\bp\.m\.|\b\d{1,2}:\d{2}\s?(?:am|pm)\b""", t, RegexOption.IGNORE_CASE))
        add("F19", "warn", "Latin abbreviation of English left (e.g., i.e.)", has("""\b(?:e\.g\.|i\.e\.)""", t))
        if (heading) {
            val words = Regex("""[A-Za-zÀ-ÿ’'-]+""").findAll(Regex("""^\s*[\d.]+\s*""").replace(t, "")).map { it.value }.toList()
            val capitals = words.drop(1).filter { it.first().isUpperCase() && it.lowercase() !in frenchTitleWords }
            add("F20", "error", "English title case in a French heading (only the first word and proper nouns take a capital)", words.size >= 3 && capitals.size >= 2)
            add("F21", "warn", "full stop at the end of a heading", t.trim().endsWith("."))
        }
        return out
    }
}
