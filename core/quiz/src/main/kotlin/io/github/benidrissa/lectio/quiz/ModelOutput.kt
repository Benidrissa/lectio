package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.QuestionKind

/** One block of a model's answer, as written: nothing is checked yet. */
internal data class ModelBlock(
    /** The question or the idea. */
    val head: String?,
    val answer: String?,
    val citation: String?,
    val type: String?,
)

/**
 * Reads what a small model answers. The prompts ask for blocks of `Q:` / `R:` / `CITATION:` / `TYPE:` lines, and small models drift:
 * numbering, Markdown bold, extra spaces, English labels, quotes around the citation, a missing TYPE, lines cut in two.
 */
internal object ModelOutput {
    private enum class Slot { HEAD, ANSWER, CITATION, TYPE }

    private val keyLine =
        Regex(
            """^\s*(question|quest|q|idée|idee|idea|point|réponse|reponse|rép|rep|answer|ans|a|r|citation|source|passage|extrait|quote|type|catégorie|categorie|kind)\s*(?:n?°?\s*\d+)?\s*[:：]\s*(.*)$""",
            RegexOption.IGNORE_CASE,
        )
    private val qualifiedKey =
        Regex(
            """^\s*(question|idée|idee|idea|réponse|reponse|answer|citation|source|passage|extrait|quote|type|catégorie|categorie)(?:\s+\p{L}+){1,2}\s*[:：]\s*(.*)$""",
            RegexOption.IGNORE_CASE,
        )
    private val bullet = Regex("""^\s*(?:[-*•–—]+|#+|\d+\s*[.)\]]|\(\d+\))\s+""")
    private val leadingStars = Regex("""^\s*\*+\s*""")

    private fun slotOf(key: String): Slot =
        when (key.lowercase()) {
            "question", "quest", "q", "idée", "idee", "idea", "point" -> Slot.HEAD
            "réponse", "reponse", "rép", "rep", "answer", "ans", "a", "r" -> Slot.ANSWER
            "citation", "source", "passage", "extrait", "quote" -> Slot.CITATION
            else -> Slot.TYPE
        }

    private class Builder {
        var head: String? = null
        var answer: String? = null
        var citation: String? = null
        var type: String? = null
        var current: Slot? = null

        fun isEmpty(): Boolean = head == null && answer == null && citation == null && type == null

        fun has(slot: Slot): Boolean = get(slot) != null

        fun get(slot: Slot): String? =
            when (slot) {
                Slot.HEAD -> head
                Slot.ANSWER -> answer
                Slot.CITATION -> citation
                Slot.TYPE -> type
            }

        fun set(slot: Slot, value: String) {
            when (slot) {
                Slot.HEAD -> head = value
                Slot.ANSWER -> answer = value
                Slot.CITATION -> citation = value
                Slot.TYPE -> type = value
            }
            current = slot
        }

        fun append(value: String) {
            val slot = current ?: return
            set(slot, listOfNotNull(get(slot), value).joinToString(" "))
        }

        fun build() = ModelBlock(head?.trim()?.ifBlank { null }, answer?.trim()?.ifBlank { null }, citation?.trim()?.ifBlank { null }, type?.trim()?.ifBlank { null })
    }

    /** Splits the reply into blocks. Never throws; text that follows no known label is ignored. */
    fun blocks(reply: String): List<ModelBlock> {
        val out = ArrayList<ModelBlock>()
        var builder = Builder()
        fun flush() {
            if (!builder.isEmpty()) out.add(builder.build())
            builder = Builder()
        }
        for (rawLine in reply.lines()) {
            val line = clean(rawLine)
            if (line.isBlank()) {
                builder.current = null
                continue
            }
            val match = keyLine.matchEntire(line) ?: qualifiedKey.matchEntire(line)
            if (match == null) {
                // A continuation of the previous value (the model wrapped a long sentence).
                builder.append(line.trim())
                continue
            }
            val slot = slotOf(match.groupValues[1])
            val value = match.groupValues[2].trim()
            // A new question, or a label met twice, starts a new block.
            if (builder.has(slot) || (slot == Slot.HEAD && !builder.isEmpty())) flush()
            builder.set(slot, value)
        }
        flush()
        return out
    }

    private fun clean(line: String): String {
        var text = line.replace("**", "").replace("__", "").replace("`", "").replace('\u00A0', ' ')
        text = leadingStars.replace(text, "")
        text = bullet.replace(text, "")
        text = leadingStars.replace(text, "")
        return text.trimEnd()
    }

    private val quoteChars = "\"“”„«»'‘’`‹› \u00A0\u202F"

    /** A citation without the quotation marks, the ellipses and the brackets models add around it. */
    fun cleanCitation(raw: String): String {
        var text = raw.trim()
        var previous: String
        do {
            previous = text
            text = text.trim { it in quoteChars }
            text = text.removePrefix("[...]").removePrefix("[…]").removePrefix("...").removePrefix("…").trim()
            text = text.removeSuffix("[...]").removeSuffix("[…]").removeSuffix("...").removeSuffix("…").trim()
        } while (text != previous)
        // "avant ... après": keep the longest piece, which is the part that can be looked up.
        val pieces = text.split(Regex("""\[\s*(?:\.\.\.|…)\s*]|\.\.\.|…""")).map { it.trim() }.filter { it.isNotEmpty() }
        return pieces.maxByOrNull { it.length } ?: text
    }

    /** The kind a model named, tolerant of French and English words; null when it named none we know. */
    fun kindOf(label: String?): QuestionKind? {
        val text = label?.lowercase().orEmpty()
        return when {
            text.isBlank() -> null
            text.contains("compar") || text.contains("contrast") -> QuestionKind.COMPARISON
            text.contains("concept") -> QuestionKind.CONCEPTUAL
            text.contains("fact") -> QuestionKind.FACTUAL
            text.contains("clo") || text.contains("blank") || text.contains("trou") -> QuestionKind.CLOZE
            else -> null
        }
    }

    /** When the model gave no type, guesses it from the question. */
    fun inferKind(question: String, french: Boolean): QuestionKind {
        val text = question.lowercase()
        val comparison =
            if (french) {
                listOf("différence", "compar", "contrairement", "plus que", "moins que", "par rapport", "distingue", "oppose", "entre ")
            } else {
                listOf("difference", "compar", "contrast", "more than", "less than", "versus", "distinguish", "between ")
            }
        val concept =
            if (french) listOf("pourquoi", "comment", "expliqu", "quelle idée", "quel rôle", "à quoi sert", "en quoi") else listOf("why", "how ", "explain", "what role", "in what way")
        return when {
            comparison.any { text.contains(it) } -> QuestionKind.COMPARISON
            concept.any { text.contains(it) } -> QuestionKind.CONCEPTUAL
            else -> QuestionKind.FACTUAL
        }
    }

    private val numberReply = Regex("""^\d+(?:\s*(?:,|;|/|\bet\b|\band\b|\s)\s*\d+)*$""", RegexOption.IGNORE_CASE)
    private val replyPrefix = Regex("""^(?:réponse|reponse|answer|numéros?|numeros?|numbers?|idées|idees|ideas)\s*[:：]\s*""", RegexOption.IGNORE_CASE)
    private val nothing = Regex("""^(?:aucune?|none|nothing|rien|0|-|–)$""", RegexOption.IGNORE_CASE)

    /**
     * Strict reading of "which ideas are present": a list of numbers in `1..max`, or "none". Anything else (an explanation, a number out
     * of range, several lines) returns null, and the caller falls back to the rules.
     */
    fun numbers(reply: String, max: Int): List<Int>? {
        val lines = reply.trim().lines().filter { it.isNotBlank() }
        if (lines.size != 1) return null
        var text = lines[0].replace("**", "").trim().trimEnd('.', '。', ' ').trim()
        text = replyPrefix.replace(text, "").trim()
        if (text.startsWith("[") && text.endsWith("]")) text = text.substring(1, text.length - 1).trim()
        if (text.startsWith("(") && text.endsWith(")")) text = text.substring(1, text.length - 1).trim()
        if (nothing.matches(text)) return emptyList()
        if (!numberReply.matches(text)) return null
        val parsed = Regex("""\d+""").findAll(text).map { it.value.toIntOrNull() }.toList()
        if (parsed.any { it == null }) return null
        val numbers = parsed.filterNotNull()
        if (numbers.isEmpty() || numbers.any { it < 1 || it > max }) return null
        return numbers.distinct().sorted()
    }
}
