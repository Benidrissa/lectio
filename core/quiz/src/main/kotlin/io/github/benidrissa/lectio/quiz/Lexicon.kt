package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.text.Words

/** Non-breaking space, used before French double punctuation and inside « guillemets ». */
internal const val NBSP: String = "\u00A0"

/** The blank of a cloze question. */
internal const val BLANK: String = "______"

/**
 * Everything that depends on the language of the document: word lists, cue phrases and the wording of the questions the rules write.
 * French and English only; any other code is treated as French, which is what the app's readers mostly import.
 */
internal class Lexicon private constructor(val language: String) {
    val french: Boolean = language != "en"

    private fun folded(vararg words: String): Set<String> = words.map { Words.fold(it) }.toSet()

    private val extraStops: Set<String> =
        if (french) {
            folded(
                "afin", "lors", "depuis", "pendant", "durant", "chaque", "plusieurs", "certains", "certaines", "quelques", "parmi", "dont", "donc",
                "ceux", "celles", "celui", "celle", "etc", "hors", "contre", "toutefois", "cependant", "pourtant", "lorsque", "puisque", "parce",
                "quel", "quelle", "quels", "quelles", "ici", "doit", "doivent", "pourrait", "permet", "faut", "font", "va", "vont", "tant",
                "seulement", "souvent", "toujours", "jamais", "déjà", "enfin", "environ", "ainsi", "aussi", "alors", "notamment", "également",
                "ensuite", "toutes", "tous", "beaucoup", "peu", "assez", "trop", "car", "afin", "lequel", "laquelle", "lesquels", "lesquelles",
                "maintenant", "alors", "plutôt", "surtout", "autant", "autrement", "ailleurs", "partout", "pourtant", "malgré", "selon", "lors",
            )
        } else {
            folded(
                "during", "since", "while", "whereas", "although", "though", "however", "therefore", "thus", "hence", "many", "much", "often",
                "always", "never", "already", "still", "just", "even", "around", "about", "among", "between", "through", "within", "without",
                "per", "via", "etc", "several", "various", "another", "every", "whether", "because", "whose", "ever", "also", "too", "less",
                "after", "before", "over", "under", "until", "upon", "against", "across", "along", "behind", "beyond", "near", "off", "out", "up",
                "down", "now", "then", "here", "when", "again", "once", "rather", "quite", "whatever", "whenever", "thus", "therefore", "usually",
                "often", "slightly", "more", "most", "much", "very", "really", "almost", "nearly", "mostly", "generally",
            )
        }

    /** True for a word that carries no content (a function word), whatever its accents or case. */
    fun isStop(token: String): Boolean {
        val lower = token.lowercase()
        return Words.isStopword(lower, language) || Words.fold(lower) in extraStops
    }

    /** First words that point back to the previous sentence: a question built on such a sentence cannot stand alone. */
    val hardDangling: Set<String> =
        if (french) {
            folded("il", "elle", "ils", "elles", "cela", "ceci", "ça", "celui", "celle", "ceux", "celles", "ce", "cet", "cette", "ces", "lui", "eux")
        } else {
            folded("it", "they", "he", "she", "this", "that", "these", "those", "such", "its", "their", "his", "her", "them", "him")
        }

    /** Connectives that lean on the previous sentence a little less: the sentence is avoided, not forbidden. */
    val softDangling: Set<String> =
        if (french) {
            folded(
                "mais", "car", "donc", "or", "et", "ni", "puis", "ainsi", "aussi", "toutefois", "cependant", "pourtant", "néanmoins", "enfin",
                "en effet", "de plus", "par ailleurs", "d'ailleurs", "certes", "par exemple", "en outre", "de même", "dès lors", "c'est pourquoi",
            )
        } else {
            folded(
                "but", "and", "so", "thus", "hence", "however", "therefore", "moreover", "also", "yet", "still", "then", "finally", "furthermore",
                "indeed", "nevertheless", "for example", "for instance", "in addition", "as a result",
            )
        }

    /** Words that open a noun phrase (accents removed). */
    val determiners: Set<String> =
        if (french) {
            folded(
                "le", "la", "les", "l", "un", "une", "des", "du", "de", "d", "au", "aux", "ce", "cet", "cette", "ces", "son", "sa", "ses", "leur", "leurs",
                "notre", "nos", "votre", "vos", "mon", "ma", "mes", "ton", "ta", "tes", "chaque", "plusieurs", "certains", "certaines", "quelques",
                "tout", "toute", "tous", "toutes", "sur", "dans", "par", "pour", "avec", "sans", "entre", "chez", "sous", "vers", "en",
            )
        } else {
            folded(
                "the", "a", "an", "this", "that", "these", "those", "its", "their", "his", "her", "our", "your", "my", "each", "every", "some", "any",
                "several", "of", "in", "on", "for", "with", "without", "between", "by", "from", "to", "at",
            )
        }

    /** Prepositions and conjunctions that open a phrase which is not a noun phrase ("pendant les autres saisons"). */
    val prepositions: Set<String> =
        if (french) {
            folded(
                "à", "dans", "sur", "sous", "par", "pour", "avec", "sans", "entre", "vers", "chez", "en", "pendant", "durant", "depuis", "après",
                "avant", "lors", "selon", "malgré", "contre", "parmi", "hors", "comme", "lorsque", "quand", "si", "alors", "car", "puisque",
            )
        } else {
            folded(
                "in", "on", "at", "with", "without", "for", "from", "by", "under", "over", "during", "after", "before", "since", "until", "into",
                "between", "among", "through", "within", "as", "when", "while", "if", "because", "although", "to",
            )
        }

    private val adjectiveWords: Set<String> =
        if (french) {
            setOf(
                "grand", "grande", "grands", "grandes", "petit", "petite", "petits", "petites", "long", "longue", "longs", "longues", "court", "courte",
                "courts", "courtes", "profond", "profonde", "profonds", "profondes", "complet", "complète", "complets", "complètes", "lent", "lente",
                "lents", "lentes", "bon", "bonne", "bons", "bonnes", "nouveau", "nouvelle", "nouveaux", "nouvelles", "haut", "haute", "hauts", "hautes",
                "bas", "basse", "fort", "forte", "forts", "fortes", "faible", "faibles", "ancien", "anciens", "jeune", "jeunes", "vieux", "vieille",
                "meilleur", "meilleure", "meilleurs", "pire", "pires", "premier", "première", "dernier", "dernière", "seul", "seule", "vrai", "vraie",
                "divers", "diverse", "propre", "propres", "simple", "simples", "difficile", "difficiles", "facile", "faciles", "possible", "possibles",
                "utile", "utiles", "fragile", "fragiles", "efficace", "efficaces", "rare", "rares", "dur", "dure", "libre", "libres", "large", "larges",
                "lourd", "lourde", "léger", "légère", "mauvais", "mauvaise", "stable", "stables", "grave", "graves", "net", "nette", "plein", "pleine",
                "entier", "entière", "récent", "récente", "précis", "précise", "central", "centrale", "clair", "claire", "fréquent", "fréquente",
            )
        } else {
            setOf(
                "long", "short", "large", "small", "high", "low", "big", "new", "old", "good", "bad", "early", "late", "free", "major", "minor", "main",
                "key", "basic", "deep", "shallow", "broad", "narrow", "strong", "weak", "fast", "slow", "young", "full", "empty", "whole", "different",
                "similar", "recent", "current", "previous", "final", "general", "specific", "complex", "simple", "difficult", "easy", "common", "rare",
                "public", "private", "local", "global", "human", "mental", "physical", "total", "average", "regular", "daily", "initial", "overall",
            )
        }

    private val adjectiveEndings: List<String> =
        if (french) {
            listOf("al", "ale", "aux", "aire", "aires", "able", "ables", "ible", "ibles", "ique", "iques", "if", "ifs", "ive", "ives", "eux", "euse", "euses", "ien", "ienne", "iens", "iennes", "ain", "aine", "ains", "aines", "ée", "ées", "és", "ant", "ante", "ants", "antes", "ents", "ente", "entes", "elle", "elles", "els")
        } else {
            listOf("al", "ic", "ive", "ous", "ful", "less", "able", "ible", "ary", "ish", "ical", "ular")
        }

    /**
     * A guess that a word describes a noun (an adjective), so that "souvenirs récents" is one phrase and "hippocampe rejoue" is not.
     * The rules cannot tag words; this is a cheap test on endings and a short list of common adjectives.
     */
    fun looksAdjectival(word: String): Boolean {
        val lower = word.lowercase()
        if (lower in adjectiveWords) return true
        return lower.length >= 5 && adjectiveEndings.any { lower.endsWith(it) && lower.length > it.length + 2 }
    }

    /** Numbers written in letters, as one span: "quatre-vingt-dix", "twenty five". */
    val spelledNumber: Regex =
        run {
            val units =
                if (french) {
                    "deux|trois|quatre|cinq|six|sept|huit|neuf|dix|onze|douze|treize|quatorze|quinze|seize|vingts?|trente|quarante|cinquante|soixante|cents?|mille|millions?|milliards?"
                } else {
                    "two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred|thousand|million|billion"
                }
            Regex("(?<![\\p{L}\\p{N}])(?:$units)(?:[-\\s]+(?:$units))*(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
        }

    private val pronouns: Set<String> =
        if (french) folded("il", "elle", "ils", "elles", "cela", "ceci", "celui", "celle", "ceux", "celles", "lui", "eux", "ces", "cette", "cet") else folded("it", "they", "he", "she", "them", "this", "these", "those", "its", "their", "his", "her")

    private val impersonal: Regex =
        if (french) {
            Regex("""\bil (?:est|y a|faut|convient|s agit|existe|semble|apparait|reste|suffit|vaut|importe|arrive|se peut)\b""")
        } else {
            Regex("""\bit (?:is|was|has been|seems|appears|remains|can be|may be|should be|must be|takes|will be) (?:\w+ )?(?:to|that)\b""")
        }

    /** True when the sentence refers to something it does not name ("elle contient ..."): a blank in it would be unanswerable. */
    fun hangingPronoun(sentence: String): Boolean {
        val folded = Words.fold(sentence)
        val rest = impersonal.replace(folded, " ")
        return rest.split(' ').any { it in pronouns }
    }

    /** Words that make the next one probably a verb. */
    val verbPrecursors: Set<String> =
        if (french) {
            folded("ne", "n", "se", "s", "il", "ils", "elle", "elles", "on", "nous", "vous", "je", "j", "qui", "que", "qu", "pas", "peut", "peuvent", "doit", "doivent", "va", "vont")
        } else {
            folded("to", "we", "they", "he", "she", "it", "who", "which", "that", "not", "will", "would", "can", "could", "may", "might", "must", "shall", "should", "do", "does", "did")
        }

    /** Prepositions that can sit inside a noun phrase ("mémoire de travail"). */
    val innerPrepositions: Set<String> = if (french) folded("de", "du", "des", "d") else folded("of")

    /** Articles allowed right after an inner preposition ("de la", "of the"). */
    val innerArticles: Set<String> = if (french) folded("la", "le", "les", "l") else folded("the", "a", "an")

    /** Stems of words too vague to make a good blank. */
    val genericStems: Set<String> =
        (
            if (french) {
                listOf("chose", "fois", "part", "cas", "type", "forme", "façon", "manière", "exemple", "partie", "niveau", "moment", "personne", "gens", "monde", "fait", "point", "aspect", "élément", "notion", "ensemble", "plupart", "autre", "même", "premier", "dernier", "nombre")
            } else {
                listOf("thing", "time", "part", "case", "type", "form", "way", "example", "level", "moment", "people", "world", "fact", "point", "aspect", "element", "notion", "set", "number", "kind", "lot", "other", "same", "first", "last")
            }
        ).map { Words.stem(it, language) }.toSet()

    /** Words that make a heading uninformative on their own. */
    val genericHeadingWords: Set<String> =
        folded(
            "introduction", "conclusion", "conclusions", "résumé", "contexte", "discussion", "méthode", "méthodes", "résultats", "annexe", "annexes",
            "chapitre", "partie", "section", "généralités", "présentation", "aperçu", "remarques", "notes", "suite", "compléments", "divers", "autres",
            "overview", "background", "remarks", "miscellaneous", "preface", "foreword", "remerciements", "acknowledgements", "avant", "propos", "titre",
            "abstract", "summary", "results", "methods", "part", "chapter", "untitled", "sans",
        )

    /** Phrases (accents removed, lower case) that mark a sentence a writer chose to stress. */
    val cuePhrases: List<String> =
        if (french) {
            listOf(
                "en conclusion", "en résumé", "en somme", "en bref", "pour conclure", "en définitive", "les résultats montrent", "les résultats indiquent",
                "les résultats suggèrent", "montrent que", "montre que", "démontre que", "démontrent que", "révèle que", "révèlent que", "indiquent que",
                "indique que", "il ressort", "on constate", "nous constatons", "nous montrons", "l'essentiel", "le principal", "la principale",
                "principalement", "essentiel", "essentielle", "fondamental", "fondamentale", "crucial", "cruciale", "il faut retenir", "retenir que",
                "il est recommandé", "nous recommandons", "recommande de", "il convient de", "il est important", "il est essentiel", "au total", "au final",
                "la conclusion", "se définit comme", "au cœur de",
            )
        } else {
            listOf(
                "in conclusion", "in summary", "to sum up", "overall", "in short", "results show", "results indicate", "results suggest", "show that",
                "shows that", "demonstrate that", "demonstrates that", "reveal that", "reveals that", "indicate that", "we found", "we show", "this study",
                "the key", "the main", "mainly", "essential", "crucial", "important", "it is recommended", "we recommend", "defined as", "at the heart of",
            )
        }.map { Words.fold(it) }

    /** True when the sentence begins with a word that points back to what came before. [soft] tells connectives from pronouns. */
    fun dangling(sentence: String, soft: Boolean): Boolean {
        val words = Words.tokens(sentence.take(60))
        if (words.isEmpty()) return false
        val first = Words.fold(words[0])
        if (!soft) return first in hardDangling
        val second = if (words.size > 1) first + " " + Words.fold(words[1]) else first
        return first in softDangling || second in softDangling
    }

    // Wording of the questions the rules write.

    fun clozeQuestion(sentenceWithBlank: String): String =
        if (french) "Complétez$NBSP: «$NBSP$sentenceWithBlank$NBSP»" else "Fill in the blank: “$sentenceWithBlank”"

    fun headingQuestion(title: String): String =
        if (french) "Selon vous, que va montrer la partie «$NBSP$title$NBSP»$NBSP?" else "In your view, what will the section “$title” show?"

    /** "What is X" for a term that starts with an article, a more neutral wording for a bare term. */
    fun definitionQuestion(term: String, plural: Boolean): String {
        val first = Words.tokens(term).firstOrNull()?.let { Words.fold(it) }.orEmpty()
        val hasDeterminer = first in determiners
        return if (french) {
            when {
                !hasDeterminer -> "D'après le texte, que signifie «$NBSP$term$NBSP»$NBSP?"
                plural -> "D'après le texte, que sont $term$NBSP?"
                first == "un" || first == "une" -> "D'après le texte, qu'est-ce qu'$term$NBSP?"
                else -> "D'après le texte, qu'est-ce que $term$NBSP?"
            }
        } else {
            if (plural) "According to the text, what are $term?" else "According to the text, what is $term?"
        }
    }

    fun compareQuestion(a: String, b: String): String =
        if (french) "Selon le texte, comment se comparent $a et $b$NBSP?" else "According to the text, how do $a and $b compare?"

    fun distinguishQuestion(a: String, b: String): String =
        if (french) "Selon le texte, qu'est-ce qui distingue $a ${withDe(b)}$NBSP?" else "According to the text, what distinguishes $a from $b?"

    /** "de" + [np] with the contractions of French ("de le" is "du"). */
    private fun withDe(np: String): String {
        val lower = np.lowercase()
        return when {
            !french -> np
            lower.startsWith("le ") -> "du " + np.substring(3)
            lower.startsWith("les ") -> "des " + np.substring(4)
            lower.startsWith("des ") -> "des " + np.substring(4)
            lower.startsWith("un ") -> "d'un " + np.substring(3)
            lower.startsWith("une ") -> "d'une " + np.substring(4)
            lower.startsWith("la ") || lower.startsWith("du ") -> "de $np"
            lower.startsWith("l'") || lower.startsWith("l’") -> "de $np"
            np.isNotEmpty() && "aeiouyhàâäéèêëîïôöùûüœ".contains(lower[0]) -> "d'$np"
            else -> "de $np"
        }
    }

    /**
     * Lower-cases the first letter of [np] when the word only opened a sentence ("La mémoire" → "la mémoire", "Reading comprehension" →
     * "reading comprehension"), and keeps names and acronyms as they are. [spelledLower] tells whether the document writes a word in
     * lower case somewhere, which a name never is.
     */
    fun lowerFirst(np: String, spelledLower: (String) -> Boolean = { false }): String {
        val words = np.trim().split(Regex("\\s+"))
        val first = words.firstOrNull()?.takeIf { it.isNotEmpty() } ?: return np
        if (first.length >= 2 && first.all { it.isUpperCase() || !it.isLetter() }) return np
        val common = isStop(first) || Words.fold(first) in determiners
        val followedByLowercase = words.size >= 2 && words[1].first().isLowerCase()
        return if (common || followedByLowercase || spelledLower(first.lowercase())) np.replaceFirstChar { it.lowercaseChar() } else np
    }

    /** First words (folded) of the instructions a textbook prints in its exercises: "Calculez ...", "Explain ...". */
    val imperatives: Set<String> =
        if (french) {
            folded(
                "calculez", "expliquez", "décrivez", "discutez", "définissez", "listez", "identifiez", "comparez", "déterminez", "trouvez", "montrez",
                "démontrez", "prouvez", "résolvez", "dérivez", "évaluez", "énoncez", "nommez", "donnez", "écrivez", "dessinez", "supposez", "considérez",
                "soit", "soient", "utilisez", "estimez", "justifiez", "illustrez", "résumez", "proposez", "indiquez", "citez", "sélectionnez",
                "choisissez", "associez", "complétez", "répondez", "analysez", "appliquez", "prédisez", "classez", "interprétez", "tracez", "lisez",
                "reliez", "précisez", "rappelez", "mentionnez", "pourquoi", "combien", "cochez", "commentez", "argumentez", "reformulez", "relevez",
                "dites", "pensez", "imaginez", "essayez", "vérifiez", "rédigez",
            )
        } else {
            folded(
                "calculate", "compute", "explain", "describe", "discuss", "define", "identify", "compare", "contrast", "determine", "prove",
                "solve", "derive", "evaluate", "sketch", "suppose", "consider", "let", "assume", "estimate", "justify", "illustrate", "outline",
                "summarize", "summarise", "suggest", "indicate", "cite", "select", "choose", "match", "complete", "answer", "analyze", "analyse",
                "apply", "predict", "propose", "rank", "classify", "decide", "interpret", "why", "comment", "argue", "reflect", "imagine", "try",
                "verify", "write", "draw", "name", "list", "give", "find", "show", "state", "think",
            )
        }

    val patterns: Patterns by lazy { Patterns(this) }

    companion object {
        private val fr = Lexicon("fr")
        private val en = Lexicon("en")

        fun of(language: String): Lexicon = if (language == "en") en else fr
    }
}
