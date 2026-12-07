package io.github.benidrissa.lectio.lab

import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.Question

/** Why a question is not tied to its passage, or null when the quote is exactly the text at the passage. */
internal fun passageProblem(content: DocumentContent, question: Question): String? {
    val passage = question.passage
    val block = content.blocks.getOrNull(passage.block) ?: return "block ${passage.block} does not exist"
    if (passage.start < 0 || passage.end > block.text.length || passage.start >= passage.end) {
        return "range ${passage.start}..${passage.end} outside block ${passage.block} (${block.text.length} characters)"
    }
    val there = block.text.substring(passage.start, passage.end)
    return if (there == question.quote) null else "quote differs from the text at the passage"
}
