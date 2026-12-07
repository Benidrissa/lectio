package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.text.Words

/** Where a comparison cue ends in a sentence. The second term of the comparison follows it. */
internal data class CompareCue(val end: Int, val boundedByComma: Boolean)

/** "X is Y": the term being defined, as it should be shown in a question. */
internal data class Definition(val term: String, val plural: Boolean)

/** The two terms of a comparison and the question that asks about them. */
internal data class ComparedPair(val question: String)

/**
 * Sentence shapes the rules recognise: comparisons and definitions, in French and English.
 * Everything is conservative: when a shape is not met cleanly the sentence simply falls back to a plain cloze.
 */
internal class Patterns(private val lex: Lexicon) {
    private val options = setOf(RegexOption.IGNORE_CASE)

    private fun word(pattern: String): Regex = Regex("(?<![\\p{L}\\p{N}])(?:$pattern)(?![\\p{L}\\p{N}])", options)

    private class CueSpec(val regex: Regex, val bounded: Boolean)

    private val cues: List<CueSpec> =
        if (lex.french) {
            listOf(
                CueSpec(word("contrairement\\s+(?:à|aux|au)"), true),
                CueSpec(word("à\\s+la\\s+différence\\s+(?:de|du|des|d['’])"), true),
                CueSpec(word("à\\s+l['’]inverse\\s+(?:de|du|des|d['’])"), true),
                CueSpec(word("alors\\s+que"), true),
                CueSpec(word("tandis\\s+que"), true),
                CueSpec(word("par\\s+rapport\\s+(?:à|aux|au)"), true),
                CueSpec(word("compar(?:é|ée|és|ées)\\s+(?:à|aux|au)"), true),
                CueSpec(word("plutôt\\s+que"), true),
                CueSpec(word("au\\s+lieu\\s+(?:de|du|des|d['’])"), true),
                CueSpec(word("(?:plus|moins|aussi|davantage|mieux)\\b[^.;:!?]{0,60}?(?:que|qu['’])"), true),
                CueSpec(word("(?:supérieur|supérieure|supérieurs|supérieures|inférieur|inférieure|inférieurs|inférieures)\\s+(?:à|aux|au)"), true),
                CueSpec(word("(?:meilleur|meilleure|meilleurs|meilleures|pire|pires)\\s+(?:que|qu['’])"), true),
                CueSpec(word("diff(?:ère|èrent)\\s+(?:de|du|des|d['’])"), true),
                CueSpec(word("en\\s+revanche"), false),
                CueSpec(word("au\\s+contraire"), false),
            )
        } else {
            listOf(
                CueSpec(word("unlike"), true),
                CueSpec(word("in\\s+contrast(?:\\s+(?:to|with))?"), true),
                CueSpec(word("by\\s+contrast"), false),
                CueSpec(word("whereas"), true),
                CueSpec(word("compared\\s+(?:to|with)"), true),
                CueSpec(word("rather\\s+than"), true),
                CueSpec(word("instead\\s+of"), true),
                CueSpec(word("(?:more|less|fewer|better|worse|higher|lower|greater|larger|smaller|faster|slower|longer|shorter|stronger|weaker)\\b[^.;:!?]{0,60}?than"), true),
                CueSpec(word("as\\s+\\p{L}+\\s+as"), true),
                CueSpec(word("(?:different\\s+from|differs?\\s+from)"), true),
                CueSpec(word("on\\s+the\\s+other\\s+hand"), false),
            )
        }

    /** The comparison cue of the sentence, if it has one. The most specific cues are listed first and win. */
    fun comparison(text: String): CompareCue? {
        for (spec in cues) {
            val match = spec.regex.find(text) ?: continue
            return CompareCue(match.range.last + 1, spec.bounded)
        }
        return null
    }

    // Definitions

    private val frIs = Regex("""^(?<term>[^,;:()«»"“”]{2,70}?)\s+(?<verb>est|sont)\s+(?<pred>\S.*)$""", options)
    private val frVerb =
        Regex(
            """^(?<term>[^,;:()«»"“”]{2,70}?)\s+(?<verb>désigne|désignent|se\s+définit|se\s+définissent|correspond|correspondent|renvoie|renvoient|signifie|signifient|consiste|consistent|se\s+caractérise|se\s+caractérisent)\s+(?<pred>\S.*)$""",
            options,
        )
    private val frCall = Regex("""^(?:On|Nous)\s+(?<verb>appelle|appelons|nomme|nommons|désigne|désignons)\s+(?<rest>\S.*)$""", options)
    private val enIs = Regex("""^(?<term>[^,;:()"“”]{2,70}?)\s+(?<verb>is|are)\s+(?<pred>\S.*)$""", options)
    private val enVerb =
        Regex(
            """^(?<term>[^,;:()"“”]{2,70}?)\s+(?<verb>refers?\s+to|means?|(?:is|are)\s+defined\s+as|(?:is|are)\s+known\s+as|(?:is|are)\s+called|denotes?)\s+(?<pred>\S.*)$""",
            options,
        )
    private val enCall = Regex("""^(?:We|One)\s+(?<verb>call|term|name)\s+(?<rest>\S.*)$""", options)

    private val frPredicateStarts = setOf("un", "une", "le", "la", "les", "l", "des", "du", "ce", "celui", "celle", "ceux", "celles", "toute", "tout", "défini", "définie", "définis", "définies", "appelé", "appelée", "appelés", "appelées").map { Words.fold(it) }.toSet()
    private val enPredicateStarts = setOf("a", "an", "the", "one", "any", "those", "all", "defined", "known", "called")
    private val genericSubjects =
        if (lex.french) {
            setOf("but", "objectif", "principe", "question", "problème", "difficulté", "point", "raison", "idée", "résultat", "conséquence", "cause", "avantage", "inconvénient", "enjeu", "risque", "fait", "cas", "rôle")
        } else {
            setOf("goal", "aim", "purpose", "principle", "question", "problem", "difficulty", "point", "reason", "idea", "result", "consequence", "cause", "advantage", "drawback", "issue", "risk", "fact", "case", "role")
        }.map { Words.fold(it) }.toSet()
    private val verbish: Set<String> =
        (
            if (lex.french) {
                listOf("est", "sont", "a", "ont", "peut", "peuvent", "doit", "doivent", "qui", "que", "dont", "où", "lorsque", "quand", "car", "puisque", "si", "ne", "pas", "était", "étaient", "sera", "seront", "fait", "font", "montre", "montrent")
            } else {
                listOf("is", "are", "was", "were", "has", "have", "had", "can", "could", "may", "might", "must", "should", "will", "would", "who", "which", "that", "when", "because", "since", "if", "not", "does", "do", "shows", "show")
            }
        ).map { Words.fold(it) }.toSet()
    private val openers =
        if (lex.french) setOf("lorsque", "quand", "si", "comme", "bien", "alors", "puisque", "parce", "pour", "dans", "selon", "en", "après", "avant") else setOf("when", "if", "as", "although", "because", "since", "in", "for", "after", "before", "according")

    /** The term a sentence defines ("La mémoire de travail est un système ..."), or null. */
    fun definition(text: String, spelledLower: (String) -> Boolean = { false }): Definition? {
        val sentence = text.trim().trimEnd('.', '!', ' ')
        if (lex.french) {
            frIs.matchEntire(sentence)?.let { m ->
                val term = m.groups["term"]?.value.orEmpty()
                val pred = m.groups["pred"]?.value.orEmpty()
                val first = Words.tokens(pred).firstOrNull()?.let { Words.fold(it) }
                val ok = first != null && first in frPredicateStarts && Words.tokens(pred).size >= 4
                if (ok && validTerm(term)) return Definition(displayTerm(term, spelledLower), plural = m.groups["verb"]?.value.equals("sont", ignoreCase = true))
            }
            frVerb.matchEntire(sentence)?.let { m ->
                val term = m.groups["term"]?.value.orEmpty()
                val verb = m.groups["verb"]?.value.orEmpty().lowercase()
                if (Words.tokens(m.groups["pred"]?.value.orEmpty()).size >= 3 && validTerm(term)) {
                    return Definition(displayTerm(term, spelledLower), plural = verb.endsWith("nt"))
                }
            }
            frCall.matchEntire(sentence)?.let { m ->
                val term = termBeforeArticle(m.groups["rest"]?.value.orEmpty())
                if (term != null && validTerm(term)) return Definition(displayTerm(term, spelledLower), plural = false)
            }
        } else {
            enIs.matchEntire(sentence)?.let { m ->
                val term = m.groups["term"]?.value.orEmpty()
                val pred = m.groups["pred"]?.value.orEmpty()
                val first = Words.tokens(pred).firstOrNull()?.lowercase()
                if (first != null && first in enPredicateStarts && Words.tokens(pred).size >= 4 && validTerm(term)) {
                    return Definition(displayTerm(term, spelledLower), plural = m.groups["verb"]?.value.equals("are", ignoreCase = true))
                }
            }
            enVerb.matchEntire(sentence)?.let { m ->
                val term = m.groups["term"]?.value.orEmpty()
                val verb = m.groups["verb"]?.value.orEmpty().lowercase()
                if (Words.tokens(m.groups["pred"]?.value.orEmpty()).size >= 3 && validTerm(term)) {
                    return Definition(displayTerm(term, spelledLower), plural = verb.startsWith("are") || verb == "refer to" || verb == "mean" || verb == "denote")
                }
            }
            enCall.matchEntire(sentence)?.let { m ->
                val term = termBeforeArticle(m.groups["rest"]?.value.orEmpty())
                if (term != null && validTerm(term)) return Definition(displayTerm(term, spelledLower), plural = false)
            }
        }
        return null
    }

    /** "effet de test le gain de mémoire ..." → "effet de test": the words before the article that starts the explanation. */
    private fun termBeforeArticle(rest: String): String? {
        val tokens = tokensWithOffsets(rest)
        val articles = if (lex.french) setOf("le", "la", "les", "l", "un", "une", "ce", "cette") else setOf("the", "a", "an")
        val prepositions = if (lex.french) setOf("de", "du", "des", "d", "à", "au", "aux", "en", "sur", "dans", "par", "pour", "avec", "sans", "sous", "entre", "vers", "chez") else setOf("of", "in", "on", "to", "for", "with", "by", "from", "at")
        for (k in 1 until minOf(tokens.size, 7)) {
            val token = tokens[k]
            if (token.first.lowercase() in articles && tokens[k - 1].first.lowercase() !in prepositions) {
                return rest.substring(0, token.second).trim().trimEnd(',', ' ')
            }
        }
        return null
    }

    private fun tokensWithOffsets(text: String): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        var i = 0
        while (i < text.length) {
            if (text[i].isLetterOrDigit()) {
                var j = i
                while (j < text.length && text[j].isLetterOrDigit()) j++
                out.add(text.substring(i, j) to i)
                i = j
            } else {
                i++
            }
        }
        return out
    }

    /** A subject worth asking about: a short noun phrase, not a pronoun, a clause or a vague word. */
    private fun validTerm(term: String): Boolean {
        val tokens = Words.tokens(term)
        if (tokens.isEmpty() || tokens.size > 7) return false
        val folded = tokens.map { Words.fold(it) }
        if (folded.first() in lex.hardDangling || folded.first() in openers) return false
        if (folded.any { it in verbish }) return false
        val content = tokens.filter { !lex.isStop(it) && it.length >= 2 && !it.all { c -> c.isDigit() } }
        if (content.isEmpty()) return false
        if (content.size <= 2 && Words.fold(content.first()) in genericSubjects) return false
        // "Cette étude", "ces résultats": the term would be meaningless out of context.
        return folded.none { it in lex.hardDangling }
    }

    private fun displayTerm(term: String, spelledLower: (String) -> Boolean): String = lex.lowerFirst(term.trim().trimEnd(',', ' '), spelledLower)

    // Comparisons with two nouns that can be named reliably

    private val frCompareNp =
        Regex(
            """^(?<a>[^,;:()«»"“”]{3,70}?)\s+(?:est|sont|reste|restent|demeure|demeurent|semble|semblent)\s+(?:(?:bien|beaucoup|nettement|légèrement|souvent|généralement|globalement)\s+)?(?:plus|moins|aussi)\s+\p{L}+(?:\s+\p{L}+)?\s+(?:que|qu['’])\s*(?<b>[^,;:()«»"“”]{3,70}?)[.!]?$""",
            options,
        )
    private val enCompareNp =
        Regex(
            """^(?<a>[^,;:()"“”]{3,70}?)\s+(?:is|are|remains?|remain|seems?|seem)\s+(?:(?:much|far|slightly|significantly|generally)\s+)?(?:(?:more|less)\s+\p{L}+|\p{L}+er)\s+than\s+(?<b>[^,;:()"“”]{3,70}?)[.!]?$""",
            options,
        )
    private val frContrast =
        Regex(
            """^(?<a>[^,;:()«»"“”]{3,70}?),\s*(?:contrairement\s+(?:à|aux|au)|à\s+la\s+différence\s+(?:de|du|des|d['’])|à\s+l['’]inverse\s+(?:de|du|des|d['’]))\s*(?<b>[^,;:()«»"“”]{3,70}?),\s+\S.*$""",
            options,
        )
    private val enContrast = Regex("""^(?<a>[^,;:()"“”]{3,70}?),\s*unlike\s+(?<b>[^,;:()"“”]{3,70}?),\s+\S.*$""", options)

    /** A question naming both terms of a comparison, when the sentence has one of the two shapes where they are found reliably. */
    fun comparedPair(text: String, spelledLower: (String) -> Boolean = { false }): ComparedPair? {
        val sentence = text.trim().trimEnd(' ')
        val compare = if (lex.french) frCompareNp else enCompareNp
        compare.matchEntire(sentence)?.let { m ->
            val a = m.groups["a"]?.value.orEmpty().trim()
            val b = m.groups["b"]?.value.orEmpty().trim().trimEnd('.', '!', ' ')
            if (validNoun(a) && validNoun(b)) return ComparedPair(lex.compareQuestion(lex.lowerFirst(a, spelledLower), lex.lowerFirst(b, spelledLower)))
        }
        val contrast = if (lex.french) frContrast else enContrast
        contrast.matchEntire(sentence)?.let { m ->
            val a = m.groups["a"]?.value.orEmpty().trim()
            val b = m.groups["b"]?.value.orEmpty().trim()
            if (validNoun(a) && validNoun(b)) return ComparedPair(lex.distinguishQuestion(lex.lowerFirst(a, spelledLower), lex.lowerFirst(b, spelledLower)))
        }
        return null
    }

    /** A noun phrase: a few words, no verb, not a pronoun, not a phrase that opens with a preposition. */
    private fun validNoun(np: String): Boolean {
        val tokens = Words.tokens(np)
        if (tokens.isEmpty() || tokens.size > 7) return false
        val folded = tokens.map { Words.fold(it) }
        if (folded.first() in lex.hardDangling || folded.first() in openers || folded.first() in lex.prepositions) return false
        if (folded.any { it in verbish }) return false
        return tokens.any { !lex.isStop(it) && it.length >= 3 }
    }
}
