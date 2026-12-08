package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.OtherMeaning
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.WordMeaning

/** Reads the answer of the model to a word lookup. */
internal object WordHelp {
    /** Reads the labelled lines of the answer. Tolerant of bold labels and lower case; null when no usable translation came. */
    fun parse(reply: LlmReply, direction: TranslationDirection): WordMeaning? {
        var translation: String? = null
        var sense: String? = null
        val others = ArrayList<OtherMeaning>()
        for (raw in reply.text.lines()) {
            val line = raw.trim().removePrefix("**").removeSuffix("**").trim()
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val value = line.substring(colon + 1).trim().trim('*').trim()
            when (line.substring(0, colon).trim().trim('*').uppercase()) {
                "TRANSLATION" -> if (translation == null) translation = value
                "SENSE" -> if (sense == null) sense = value.ifBlank { null }
                "OTHER" ->
                    if (others.size < 2 && value.isNotBlank()) {
                        val parts = value.split(" — ", " - ", " – ", limit = 2)
                        others.add(OtherMeaning(Typography.normalize(parts[0].trim(), direction.target), parts.getOrNull(1)?.trim()?.ifBlank { null }?.let { Typography.normalize(it, "fr") }))
                    }
            }
        }
        val best = translation?.takeIf { it.isNotBlank() && it.length <= 120 } ?: return null
        // The sense and the glosses are written in French, whatever the direction: the interface is.
        return WordMeaning(Typography.normalize(best, direction.target), sense?.trimEnd('.', ' ')?.takeIf { it.isNotBlank() }?.let { Typography.normalize(it, "fr") }, others, reply.engine, reply.model)
    }
}
