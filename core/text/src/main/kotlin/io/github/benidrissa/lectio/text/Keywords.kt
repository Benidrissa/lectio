package io.github.benidrissa.lectio.text

import kotlin.math.ln

/** The words that tell one text from the others: TF-IDF over stems. */
object Keywords {
    /**
     * TF-IDF weights of stems for a list of texts, each given as its stems (repeats kept). The weight of a stem in a text is its
     * share of the text's stems times the smoothed inverse document frequency `ln((1 + N) / (1 + df)) + 1`, so that a stem found in
     * every text still weighs something, but less than one found in a few. Texts without stems give an empty map.
     */
    fun weights(documents: List<List<String>>): List<Map<String, Float>> {
        val total = documents.size
        val frequency = HashMap<String, Int>()
        for (stems in documents) for (stem in stems.toSet()) frequency[stem] = (frequency[stem] ?: 0) + 1
        return documents.map { stems ->
            if (stems.isEmpty()) {
                emptyMap()
            } else {
                val counts = LinkedHashMap<String, Int>()
                for (stem in stems) counts[stem] = (counts[stem] ?: 0) + 1
                val out = LinkedHashMap<String, Float>()
                for ((stem, count) in counts) {
                    val inverse = ln((1.0 + total) / (1.0 + (frequency[stem] ?: 1))) + 1.0
                    out[stem] = (count.toDouble() / stems.size * inverse).toFloat()
                }
                out
            }
        }
    }

    /**
     * The [count] most telling words of [text], as they appear in it (first spelling met, lower case as in the text kept), most telling
     * first. A word weighs more when it is frequent in the text and rare in language: the text is cut into sentences, which stand for the
     * documents of the TF-IDF, so that a word repeated in one place does not beat a word that carries through the whole text.
     */
    fun top(text: String, language: String, count: Int): List<String> {
        if (count <= 0 || text.isBlank()) return emptyList()
        val pieces = Sentences.split(text, language).ifEmpty { listOf(text) }
        // The spelling shown is the first lower-case one met ("skimming", not the "Skimming" of a sentence start); a word that is only ever
        // met capitalised (a name, an acronym) is kept as written.
        val lowerSpelling = HashMap<String, String>()
        val anySpelling = HashMap<String, String>()
        val documents =
            pieces.map { piece ->
                Words.spans(piece)
                    .filter { it.word.length > 2 && it.word.any { c -> c.isLetter() } && !Words.isStopword(it.word, language) }
                    .map { span ->
                        val stem = Words.stem(span.word, language)
                        val original = piece.substring(span.start, span.end)
                        anySpelling.getOrPut(stem) { original }
                        if (original[0].isLowerCase()) lowerSpelling.getOrPut(stem) { original }
                        stem
                    }
            }
        val perSentence = weights(documents)
        val score = HashMap<String, Float>()
        val frequency = HashMap<String, Int>()
        for (stems in documents) for (stem in stems) frequency[stem] = (frequency[stem] ?: 0) + 1
        for (weights in perSentence) for ((stem, weight) in weights) score[stem] = (score[stem] ?: 0f) + weight
        // A word seen once is rarely a key word of a long text; in a very short text, take what there is.
        val minimum = if (documents.sumOf { it.size } > 40) 2 else 1
        return score.entries
            .filter { (frequency[it.key] ?: 0) >= minimum }
            .sortedWith(compareByDescending<Map.Entry<String, Float>> { it.value }.thenBy { it.key })
            .take(count)
            .mapNotNull { lowerSpelling[it.key] ?: anySpelling[it.key] }
    }
}
