package io.github.benidrissa.lectio.feature.feed

import java.text.Normalizer
import java.util.Locale

/** A piece of the source sentence; [marked] pieces are the key words the answer had right. */
internal data class SourcePart(val text: String, val marked: Boolean)

private val WordPattern = Regex("[\\p{L}\\p{N}]+")
private val Accents = Regex("\\p{M}+")

private fun fold(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD).replace(Accents, "").lowercase(Locale.ROOT)

/**
 * Cuts [sentence] into pieces and marks the words that [matched] names, without regard to accents or case. The judge may hand over
 * whole words or the start of a word (a stem), so a word is marked when it equals a matched piece or starts with one of four
 * letters or more. The pieces put end to end give the sentence back unchanged.
 */
internal fun markMatched(sentence: String, matched: List<String>): List<SourcePart> {
    val keys = matched.flatMap { WordPattern.findAll(fold(it)).map { m -> m.value }.toList() }.toSet()
    if (keys.isEmpty()) return listOf(SourcePart(sentence, marked = false))
    val parts = ArrayList<SourcePart>()
    var last = 0
    for (word in WordPattern.findAll(sentence)) {
        val folded = fold(word.value)
        val hit = folded in keys || keys.any { it.length >= 4 && folded.startsWith(it) }
        if (hit) {
            if (word.range.first > last) parts.add(SourcePart(sentence.substring(last, word.range.first), marked = false))
            parts.add(SourcePart(word.value, marked = true))
            last = word.range.last + 1
        }
    }
    if (last < sentence.length) parts.add(SourcePart(sentence.substring(last), marked = false))
    return parts
}
