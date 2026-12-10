package io.github.benidrissa.lectio.parsing

/**
 * The text patterns the PDF structurer relies on: what a page number, a caption, a numbered heading, a formula or a reference
 * entry looks like. Kept apart so that the structuring code reads as a sequence of decisions.
 */
internal object PdfRules {
    private val pageNumber =
        Regex(
            "^(?:page|pag\\.?|p\\.?|seite)?\\s*[-–—]?\\s*(?:\\d{1,5}|[ivxlcdm]{2,7}|[ivx])\\s*[-–—]?(?:\\s*(?:/|of|sur|de)\\s*\\d{1,5})?$",
            RegexOption.IGNORE_CASE,
        )
    private val arxivMark = Regex("^arxiv:\\d{4}\\.\\d{4,5}(v\\d+)?\\s*\\[[^\\]]+]", RegexOption.IGNORE_CASE)

    fun isPageNumber(text: String): Boolean = text.length <= 24 && pageNumber.matches(text.trim())

    fun isWatermark(text: String): Boolean = text.length < 120 && arxivMark.containsMatchIn(text)

    // In a book that a machine read from a scan, the bar comes out as "1", "l" or "I", set apart by spaces.
    private val folioWithTitle = Regex("^(?:\\d{1,4}\\s*\\|\\s*\\S.{0,90}|.{1,90}\\S\\s*\\|\\s*\\d{1,4}|\\d{1,4}\\s+[1lI]\\s+\\p{Lu}.{0,90}|\\p{Lu}.{0,90}\\S\\s+[1lI]\\s+\\d{1,4})$")

    /**
     * A page number joined to a title by a bar, the running foot of many technical books ("Sleep and Memory | 25",
     * "22 | Chapter 2: Reading Methods"). The title changes with every section, so its words seldom repeat often enough to be
     * caught as a running line: it is the shape that is counted from page to page.
     */
    fun isFolioWithTitle(text: String): Boolean = text.length <= 100 && folioWithTitle.matches(text.trim())

    private val commentStart = Regex("^(?:#|//|/\\*|--|;|%|<!--)")

    /** A piece of a line of code that opens a comment, in one language or another. */
    fun isCommentStart(text: String): Boolean = commentStart.containsMatchIn(text)

    private val urlSchemeEnd = Regex("(?:https?|ftp|file):$", RegexOption.IGNORE_CASE)

    /** A line cut right after the scheme of an address ("…available at http:"): the colon does not end a sentence. */
    fun endsWithUrlScheme(text: String): Boolean = urlSchemeEnd.containsMatchIn(text.trimEnd())

    private val term = Regex("^[A-Za-z_][\\w.]*(?:\\(\\))?$")

    /** A single name, possibly dotted or followed by empty parentheses: `TextReader`, `os.path`, `read()`. */
    fun isSingleName(text: String): Boolean = text.length <= 60 && term.matches(text)

    /** A key that stays the same when only the digits of a running header change ("Chapitre 3 · Titre" on every page of chapter 3). */
    fun runningKey(text: String): String {
        val sb = StringBuilder(text.length)
        var digits = false
        for (c in text) {
            when {
                c.isDigit() -> {
                    if (!digits) sb.append('#')
                    digits = true
                }
                c.isLetter() -> {
                    sb.append(c.lowercaseChar())
                    digits = false
                }
                else -> digits = false
            }
        }
        return sb.toString()
    }

    // --- captions ---

    private val caption =
        Regex(
            "^(?:figure|fig\\.?|table|tableau|tab\\.?|graphique|graph|sch[eé]ma|illustration|diagramme|algorithm|algorithme|photo|listing|chart|scheme|" +
                // The blank after the word is often one that does not break ("Schéma 3"); an appendix numbers its figures "A1".
                "encadr[eé]|box|planche|carte|map|exhibit|image|exemple|example)[\\s\\u00A0\\u202F]*(\\d+(?:[.\\-–]\\d+)*[a-zA-Z]?|[A-Z][.\\-]?\\d+(?:[.\\-–]\\d+)*|[IVX]{1,5})(?![\\p{L}\\d])",
            RegexOption.IGNORE_CASE,
        )
    private val captionLeadWords = setOf("exemple", "example")

    /** Labels that open a block of text rather than name a picture or a table: what follows them is read as text. */
    private val boxWords = setOf("exemple", "example", "box", "encadré", "encadre", "listing", "algorithm", "algorithme")

    /** The caption label at the start of [text] and whether a separator (":" "." "|" "-") follows the number; null when none. */
    fun captionStart(text: String): CaptionStart? {
        if (text.length < 4 || text.length > 600) return null
        val c = text[0]
        if (!c.isLetter()) return null
        val m = caption.find(text) ?: return null
        val label = text.substring(0, m.range.last + 1)
        val word = label.takeWhile { it.isLetter() }.lowercase()
        // "Exemple 3" opens many textbook boxes; it is a caption only with a separator.
        val rest = text.substring(m.range.last + 1)
        val separator = rest.isNotEmpty() && (rest[0] in ".:|-–—)" || (rest.length > 1 && rest[0] == ' ' && rest[1] in ":|–—"))
        if (word in captionLeadWords && !separator) return null
        // A Roman-numeral label needs capitals ("Table IV", not "Image i").
        val number = m.groupValues[1]
        if (number.none { it.isDigit() } && number.any { it.isLowerCase() }) return null
        return CaptionStart(label, separator, word !in boxWords)
    }

    /** [names] is true when the label names a figure or a table ("Figure 3", "Tableau 2"), and not a box of text ("Encadré 1"). */
    class CaptionStart(val label: String, val separator: Boolean, val names: Boolean = true)

    // --- headings ---

    private val numbered = Regex("^(\\d{1,2}(?:\\.\\d{1,3}){0,4})\\.?\\s+(\\p{Lu}.*)$")
    private val roman = Regex("^([IVX]{1,6})[.)]\\s+(\\p{Lu}.*)$")
    private val lettered = Regex("^([A-Z])[.)]\\s+(\\p{Lu}.*)$")
    private val chapterWord =
        Regex("^(?:chapter|chapitre|part|partie|section|annexe|appendix|titre|livre|book|unit|unité|module|lesson|leçon|lecon|cours)\\s+(?:\\d+|[IVXLC]+|[A-Z])\\b", RegexOption.IGNORE_CASE)

    class Numbering(val depth: Int, val roman: Boolean = false, val lettered: Boolean = false)

    /** "2.1 Méthode" gives depth 2, "II. RESULTS" depth 1, "A. Dataset" a lettered sub-heading; null when the line is not numbered. */
    fun numbering(text: String): Numbering? {
        if (text.length < 4 || text.length > 160) return null
        val first = text[0]
        if (!first.isLetter() && !first.isDigit()) return null
        numbered.find(text)?.let { m ->
            val rest = m.groupValues[2]
            // "20 Patients were enrolled" is a sentence: a heading is not a long run of text with a final full stop.
            if (rest.length > 110 || (rest.endsWith(".") && rest.count { it == ' ' } >= 8)) return null
            return Numbering(m.groupValues[1].count { it == '.' } + 1)
        }
        roman.find(text)?.let { return Numbering(1, roman = true) }
        lettered.find(text)?.let { m -> if (m.groupValues[2].length <= 90) return Numbering(2, lettered = true) }
        return null
    }

    fun isChapterWord(text: String): Boolean = text.length <= 120 && chapterWord.containsMatchIn(text)

    private val sectionNames =
        setOf(
            "abstract", "resume", "summary", "introduction", "conclusion", "conclusions", "references", "reference", "bibliographie", "bibliography",
            "acknowledgements", "acknowledgments", "acknowledgement", "remerciements", "appendix", "appendices", "annexe", "annexes", "methods",
            "method", "methodology", "methodes", "methode", "materials and methods", "materiel et methodes", "results", "resultats", "discussion",
            "background", "related work", "contexte", "table des matieres", "contents", "table of contents", "sommaire", "glossaire", "glossary",
            "index", "preface", "avant propos", "foreword", "key terms", "mots cles", "keywords", "key words", "exercices", "exercises", "problemes",
            "review questions", "questions de revision", "objectifs d apprentissage", "learning objectives", "points cles", "key points",
            "synthese", "executive summary", "recommandations", "recommendations", "limitations", "future work", "perspectives", "notes",
            "liste des figures", "liste des tableaux", "list of figures", "list of tables", "webographie", "references bibliographiques",
        )

    fun isSectionName(text: String): Boolean {
        if (text.length > 60) return false
        var f = TextUtil.fold(text)
        f = f.replace(Regex("^(?:[\\divxlc]+(?: [\\dabc]+)*) "), "")
        return f in sectionNames
    }

    private val documentSectionNames =
        setOf(
            "abstract", "resume", "references", "reference", "bibliographie", "bibliography", "notes et references", "acknowledgements", "acknowledgments",
            "acknowledgement", "remerciements", "appendix", "appendices", "annexe", "annexes", "glossaire", "glossary", "index", "works cited",
        )

    /** Parts that belong to the document as a whole and that an outline often leaves out: abstract, references, appendices. */
    fun isDocumentSectionName(text: String): Boolean {
        if (text.length > 40) return false
        val f = TextUtil.fold(text).replace(Regex("^(?:[\\divxlc]+(?: [\\dabc]+)*) "), "")
        return f in documentSectionNames
    }

    private val referenceNames =
        setOf(
            "references", "reference", "bibliographie", "bibliography", "works cited", "literature cited", "sources", "webographie", "reference list",
            "liste des references", "references bibliographiques", "bibliographie selective", "pour aller plus loin", "further reading", "lectures complementaires",
            "notes et references", "references et notes", "notes and references", "references and notes", "references cited", "sources et references",
        )

    fun isReferencesHeading(text: String): Boolean {
        if (text.length > 60) return false
        var f = TextUtil.fold(text)
        f = f.replace(Regex("^(?:[\\divxlc]+(?: [\\dabc]+)*) "), "")
        return f in referenceNames
    }

    private val glossaryNames =
        setOf(
            "key terms", "key term", "termes cles", "terme cle", "vocabulary", "vocabulaire", "glossary", "glossaire", "definitions", "key definitions",
            "definitions cles", "terms", "termes", "mots cles du chapitre", "key terms review", "summary of key terms", "lexique", "terminology", "terminologie",
        )

    /** Headings after which every line that ends a sentence is an entry of its own (a list of terms and definitions). */
    fun isGlossaryHeading(text: String): Boolean {
        if (text.length > 60) return false
        val f = TextUtil.fold(text).replace(Regex("^(?:[\\divxlc]+(?: [\\dabc]+)*) "), "")
        return f in glossaryNames
    }

    private val closingNames = setOf("annexe", "annexes", "appendix", "appendices", "remerciements", "acknowledgements", "acknowledgments", "index", "glossaire", "glossary")

    /** Headings that end a reference list: what follows is not a reference any more. */
    fun isClosingSection(text: String): Boolean {
        if (text.length > 60) return false
        val f = TextUtil.fold(text).replace(Regex("^(?:[\\divxlc]+(?: [\\dabc]+)*) "), "")
        return closingNames.any { f == it || f.startsWith("$it ") }
    }

    fun isAllCaps(text: String): Boolean {
        var letters = 0
        var upper = 0
        for (c in text) {
            if (c.isLetter()) {
                letters++
                if (c.isUpperCase()) upper++
            }
        }
        return letters >= 3 && upper * 100 >= letters * 85
    }

    // --- abstract label ---

    private val abstractLead = Regex("^(abstract|résumé)(?![\\p{L}\\d])\\s*[:.\\-–—]*\\s*(?=\\p{L})", RegexOption.IGNORE_CASE)

    /** The label ("Abstract" or "Résumé") and the abstract text when [text] opens with such a label followed by the abstract itself. */
    fun abstractLabel(text: String): Pair<String, String>? {
        val m = abstractLead.find(text) ?: return null
        val rest = text.substring(m.range.last + 1).trim()
        if (rest.length < 50) return null
        return (if (m.groupValues[1].equals("abstract", ignoreCase = true)) "Abstract" else "Résumé") to rest
    }

    // --- lists, footnotes, formulas ---

    private val bullet = Regex("^[•◦▪▫●○■□‣⁃∙·*]\\s+\\S")
    private val dashBullet = Regex("^[-–—]\\s+\\S")

    fun bulletStart(text: String): Boolean {
        if (text.length < 3) return false
        val c = text[0]
        if (c == '-' || c == '–' || c == '—') return dashBullet.containsMatchIn(text)
        return bullet.containsMatchIn(text)
    }

    fun stripBullet(text: String): String = text.substring(1).trimStart()

    private val enumerator = Regex("^\\(?(?:\\d{1,3}|[a-z])[.)]\\s+\\p{Lu}")

    fun enumeratorStart(text: String): Boolean = text.length > 4 && enumerator.containsMatchIn(text)

    private val footnoteMarker = Regex("^(?:\\d{1,3}|[*∗†‡§¶#]|[¹²³⁴⁵⁶⁷⁸⁹⁰]+)(?:\\s+|[.)\\]]\\s*|(?=\\p{Lu}))\\S")

    fun footnoteMarkerStart(text: String): Boolean = text.length >= 3 && footnoteMarker.containsMatchIn(text)

    /** A line of an interactive session or a shell command: code, not text. */
    fun isCodeStart(text: String): Boolean = text.startsWith(">>>") || (text.length > 3 && text.startsWith("$ ") && text[2].isLetter())

    private const val MATH_CHARS = "=+−×÷±∓⋅∑∏∫∬∮√∞≈≠≡≤≥≪≫∈∉⊂⊃⊆⊇∪∩∀∃∂∇∝∼→←↔⇒⇔⟨⟩∥⊥∠°′″‖|^_{}ℝℕℤℚℂ∅∧∨¬⊕⊗∘"

    private fun isMathChar(c: Char): Boolean = c in MATH_CHARS || c.code in 0x0370..0x03FF || c.code in 0x2200..0x22FF || c.code in 0x2190..0x21FF

    /** An isolated line made mostly of mathematical symbols, digits and one-letter variables. */
    fun isFormula(text: String): Boolean {
        val len = text.count { !it.isWhitespace() }
        if (len < 3 || len > 160) return false
        var symbols = 0
        var longWords = 0
        var tokens = 0
        var letters = 0
        val word = StringBuilder()
        fun endWord() {
            if (word.isNotEmpty()) {
                tokens++
                if (word.length >= 4) longWords++
                word.setLength(0)
            }
        }
        for (c in text) {
            when {
                isMathChar(c) -> {
                    symbols++
                    endWord()
                }
                c.isLetter() -> {
                    letters++
                    word.append(c)
                }
                else -> endWord()
            }
        }
        endWord()
        if (symbols < 2 && !(symbols == 1 && text.contains('=') && letters <= 6 && len <= 40)) return false
        if (symbols * 100 < len * 10 && !(text.contains('=') && letters <= 8)) return false
        return longWords <= maxOf(0, tokens / 6)
    }

    private val equationNumber = Regex("^\\(\\d+(?:[.\\-]\\d+)*\\)$")

    fun isEquationNumber(text: String): Boolean = text.length <= 10 && equationNumber.matches(text.trim())

    // --- references ---

    private val refMarker = Regex("^(?:\\[\\d{1,3}]|\\(\\d{1,3}\\)|\\d{1,3}[.)](?=\\s)|\\[[A-Za-z][A-Za-z\\-]*\\d{2,4}[a-z]?])")
    private val authorStart =
        Regex("^(?:\\p{Lu}[\\p{L}'’\\-]+(?:\\s(?:de|van|von|der|la|le|du|des|da|di|dos|el|al|bin)\\s\\p{Lu}[\\p{L}'’\\-]+)?,\\s+\\p{Lu}\\.?|\\p{Lu}\\.\\s?(?:\\p{Lu}\\.\\s?)*\\p{Lu}[\\p{L}'’\\-]+,)")

    fun referenceMarker(text: String): Boolean = refMarker.containsMatchIn(text)

    fun authorStart(text: String): Boolean = text.length > 8 && authorStart.containsMatchIn(text)

    // --- listings (tables of contents, indexes) ---

    private val leaderEnding = Regex("(?:[.…·_]\\s?){2,}\\s*(?:\\d{1,5}|[ivxlcdm]{1,6})$", RegexOption.IGNORE_CASE)
    private val numberEnding = Regex("\\p{L}[^\\n]*[\\s.]\\s?(\\d{1,5}|[ivxlc]{1,6})$", RegexOption.IGNORE_CASE)
    private val indexEnding = Regex(",\\s*\\d{1,5}(?:\\s?[–-]\\s?\\d{1,5})?(?:\\s*[,;]\\s*\\d{1,5}(?:\\s?[–-]\\s?\\d{1,5})?)*$")
    private val leaderTail = Regex("(?:[\\s.…·_]{2,}|\\s)(?:\\d{1,5}|[ivxlcdm]{1,6})\\s*$", RegexOption.IGNORE_CASE)
    private val leaders = Regex("(?:\\s?[.…·_]){2,}\\s*$")

    fun hasLeaderEnding(text: String): Boolean = (text.indexOf("..") >= 0 || text.indexOf(". .") >= 0 || text.indexOf('…') >= 0 || text.indexOf("··") >= 0 || text.indexOf("__") >= 0) && leaderEnding.containsMatchIn(text)

    fun hasIndexEnding(text: String): Boolean = text.last().isDigit() && text.indexOf(',') >= 0 && indexEnding.containsMatchIn(text)

    /** True when the line ends the way a table-of-contents or index entry ends: leaders and a page number, or a plain trailing number. */
    fun endsWithPageReference(text: String): Boolean {
        val n = text.length
        if (n < 4 || n > 200) return false
        val last = text[n - 1]
        if (last.isDigit()) {
            var i = n
            while (i > 0 && text[i - 1].isDigit()) i--
            if (n - i <= 5 && i > 0) {
                val before = text[i - 1]
                if ((before == ' ' || before == '.' || before == '…' || before == '·' || before == '_') && hasLetterBefore(text, i)) return true
            }
            return text.indexOf(',') >= 0 && hasIndexEnding(text)
        }
        // A Roman page number after leaders ("Préface . . . . iv").
        if (last in "ivxlcdmIVXLCDM" && (text.indexOf("..") >= 0 || text.indexOf(". .") >= 0 || text.indexOf('…') >= 0)) return hasLeaderEnding(text)
        return false
    }

    private fun hasLetterBefore(text: String, end: Int): Boolean {
        for (k in 0 until end) if (text[k].isLetter()) return true
        return false
    }

    /** The entry without its dot leaders and page number. */
    fun stripPageReference(text: String): String {
        var t = text.trim()
        t = indexEnding.replace(t, "")
        t = leaderTail.replace(t, "")
        t = leaders.replace(t, "")
        return t.trimEnd(' ', '.', '…', '·', '_', ',').trim()
    }
}
