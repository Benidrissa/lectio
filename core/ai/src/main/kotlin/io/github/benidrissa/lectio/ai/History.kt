package io.github.benidrissa.lectio.ai

import io.github.benidrissa.lectio.model.LlmRequest

/**
 * A conversation as the model on the phone can take it: one text, the earlier messages first, each under the name of who wrote
 * it, then the message to answer. A request without history is returned as it is.
 */
internal fun foldHistory(request: LlmRequest): LlmRequest {
    if (request.history.isEmpty()) return request
    val text =
        buildString {
            for (turn in request.history) {
                append(if (turn.fromModel) ASSISTANT else PERSON).append(turn.text.trim()).append("\n\n")
            }
            append(PERSON).append(request.prompt.trim()).append("\n\n").append(ASSISTANT.trimEnd())
        }
    return request.copy(prompt = text, history = emptyList())
}

private const val PERSON = "Personne : "
private const val ASSISTANT = "Assistant : "
