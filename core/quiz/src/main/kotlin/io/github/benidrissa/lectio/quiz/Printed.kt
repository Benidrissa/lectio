package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.text.Words

/**
 * What a textbook prints that is not running text to build a question on: exercises and review questions, key-term lists, learning
 * objectives, captions. Questions are never made from these (a question already printed in the book is not a pre-question), and a
 * model is never shown them. Everything is French and English, and conservative: a block is dropped only on clear signs.
 */
internal object Printed {
    // Headings (folded: lower case, no accents, no punctuation).

    private const val QUALIFIERS =
        "(?:(?:end of chapter|chapter|section|unit|selected|additional|more|extra|practice|review|further|suggested|recommended|key|" +
            "fin de chapitre|chapitre|fin de section) )*"

    /** Headings that name this kind of content as a whole ("Glossary", "Key terms"): the title must be nothing more. */
    private val wholeHeading =
        Regex(
            "^$QUALIFIERS(?:glossary|glossaire|lexique|key terms?|termes? cles?|mots? cles?|key words|keywords|vocabulary|vocabulaire|" +
                "key concepts?|concepts? cles?|references?|bibliographie|bibliography|webographie|further reading|suggested readings?|" +
                "lectures? complementaires|pour aller plus loin|answers|answer key|corriges?|quiz|qcm|activities|activites|homework|devoirs|" +
                "problems?|problemes?|questions|multiple choice|vrai ou faux|true or false|critical thinking|self test|self check|self assessment|" +
                "formulaire|autoevaluation)(?: \\d+)?$",
        )

    /** Headings that open with the name of exercises, review questions, answers or a summary of formulas. */
    private val startHeading =
        Regex(
            "^$QUALIFIERS(?:exercices?|exercises?|problems? set|problems? and exercises|review questions?|discussion questions?|study questions?|" +
                "practice questions?|comprehension questions?|critical thinking questions?|questions? de (?:revision|reflexion|comprehension|synthese)|" +
                "test yourself|check your understanding|verifiez vos connaissances|travaux diriges|travaux pratiques|" +
                "answers? to|reponses? (?:aux|des|a)|solutions? (?:to|of|des|aux|du)|" +
                "(?:summary|resume|recapitulatif) (?:of|des?|du) (?:the )?(?:formulas?|formules?|equations?)|formulas? (?:summary|sheet)|" +
                "key (?:formulas?|equations?)|formules? cles?|equations? cles?)\\b",
        )

    /** True when the heading names exercises, review questions, key terms, a glossary, references or a summary of formulas. */
    fun headingSkipped(title: String): Boolean {
        val words = Words.fold(title)
        if (words.isBlank()) return false
        // "Chapitre 3 : Exercices", "3.2 Review questions": numbering first.
        val tokens = words.split(' ')
        var from = 0
        // "Chapitre 3 : Exercices", "Section 2.1 Review questions": the label and its number come first.
        if (tokens.size > 2 && tokens[0] in labels && (tokens[1].all { it.isDigit() } || tokens[1] in numerals || tokens[1].length == 1)) from = 2
        while (from < tokens.size && (tokens[from].all { it.isDigit() } || tokens[from] in numerals)) from++
        val bare = tokens.drop(from).joinToString(" ")
        if (bare.isBlank() || bare.split(' ').size > 8) return false
        return wholeHeading.containsMatchIn(bare) || startHeading.containsMatchIn(bare)
    }

    private val labels = setOf("chapitre", "chapter", "section", "partie", "part", "unite", "unit", "annexe", "appendix")

    private val numerals = setOf("i", "ii", "iii", "iv", "v", "vi", "vii", "viii", "ix", "x", "xi", "xii")

    // Blocks.

    private val captionStart =
        Regex(
            """^(?i:figure|fig|table|tableau|graphique|graph|chart|schema|schéma|encadré|encadre|box|exhibit|photo|illustration|image|diagramme|diagram|planche|carte|map)""" +
                """\s*\.?\s*(?:\d+|[A-Z](?![\p{L}]))(?:[.\-–][\dA-Za-z]+)*""",
        )
    private val captionSeparator = Regex("""^\s*[:.–—\-]\s""")

    /** "Figure 3.2: ..." or a short unfinished line "Figure 3.2 Memory consolidation": a caption that a parser left as a paragraph. */
    fun isCaption(text: String): Boolean {
        val trimmed = text.trim()
        val match = captionStart.find(trimmed) ?: return false
        val rest = trimmed.substring(match.range.last + 1)
        if (rest.isEmpty()) return true
        // "Figure 3 shows that ..." is a sentence; "Figure 3: ..." and "Figure 3. ..." are captions.
        if (captionSeparator.containsMatchIn(rest) || rest.startsWith(":")) return true
        val words = trimmed.split(Regex("\\s+")).size
        return words <= 25 && !trimmed.last().let { it == '.' || it == '!' || it == '?' }
    }

    private val exerciseNumber =
        Regex(
            "^(?:exercices?|exercises?|problems?|problemes?|questions?|activity|activite|task|tache|ex|q)\\s*\\.?\\s*\\d+(?:[.\\-]\\d+)*\\s*(?:[:.)\\-]|\\s|$)",
        )
    /** The label that opens a box, folded and without its colon: "Key terms: ...", "Objectifs d'apprentissage". */
    private val boxLabel =
        Regex(
            "^(?:key terms?|termes? cles?|mots? cles?|keywords?|key words|vocabulary|vocabulaire|learning objectives?|learning outcomes|" +
                "objectifs? d apprentissage|objectifs? pedagogiques|review questions?|questions? de revision|exercises?|exercices?|" +
                "check your understanding|think about it|pour reflechir|self test|test yourself|further reading|pour aller plus loin|see also|voir aussi|" +
                "lectures? complementaires|chapter outline|plan du chapitre|discussion questions?|questions? de reflexion|try it|essayez)$",
        )

    private fun opensWithBoxLabel(text: String): Boolean {
        val cut = text.take(60).indexOfAny(charArrayOf(':', '.', '\n', '\u2014'))
        val label = if (cut in 3..50) text.substring(0, cut) else if (text.length <= 50) text else return false
        return boxLabel.containsMatchIn(Words.fold(label))
    }
    private val objectivesIntro =
        Regex(
            "^(?:by the end of this (?:chapter|section|unit)|after (?:reading|studying|completing|working through) this (?:chapter|section|unit)|" +
                "in this (?:chapter|section|unit),? you will|a la fin de (?:ce|cette) (?:chapitre|section|unite)|" +
                "apres (?:la lecture|avoir etudie|avoir lu) (?:de )?(?:ce|cette) (?:chapitre|section)|dans (?:ce|cette) (?:chapitre|section),? vous)",
        )

    /** The folded words of the first sentence, for the markers above. */
    private fun folded(text: String): String = Words.fold(text.take(120))

    /** A block that is an exercise, a printed question, a box label or an objectives list, not text to read. */
    fun isExerciseBlock(text: String, sentences: List<String>, lex: Lexicon): Boolean {
        val head = folded(text)
        if (exerciseNumber.containsMatchIn(head) || opensWithBoxLabel(text.trim()) || objectivesIntro.containsMatchIn(head)) return true
        if (sentences.isEmpty()) return false
        return sentences.all { printedQuestion(it, lex) }
    }

    // Sentences.

    private val enumerator = Regex("""^\(?(?:[a-zA-Z]|\d{1,2}|[ivxIVX]{1,4})[.)]\s+""")

    /** A question as the book prints it: ends with a question mark, or opens with the imperative of an exercise. */
    fun printedQuestion(sentence: String, lex: Lexicon): Boolean {
        val text = sentence.trim()
        if (text.endsWith("?") || text.endsWith("? ") || text.endsWith(" ?")) return true
        val body = enumerator.replaceFirst(text, "")
        val first = Words.tokens(body.take(40)).firstOrNull() ?: return false
        return Words.fold(first) in lex.imperatives
    }

    /** "mémoire, sommeil, hippocampe, cortex, rappel": a list of terms, not a sentence. */
    fun isTermList(text: String): Boolean {
        val tabs = text.count { it == '\t' }
        if (tabs >= 2) return true
        val pieces = text.split(Regex("""[,;•·|]""")).map { it.trim() }.filter { it.isNotEmpty() }
        if (pieces.size < 5) return false
        val average = pieces.sumOf { piece -> piece.split(Regex("\\s+")).size }.toDouble() / pieces.size
        return average <= 2.6
    }
}
