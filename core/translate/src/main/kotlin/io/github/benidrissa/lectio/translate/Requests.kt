package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.EnglishVariant
import io.github.benidrissa.lectio.model.LlmEffort
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LlmRoute
import io.github.benidrissa.lectio.model.LookupRequest
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.countWords

/**
 * The requests that leave this module, built in one place: the engine sends them, and the evaluation kit writes them to files to be
 * run by hand, so both see the same bytes.
 */
internal object Requests {
    /** The ceiling asked of the cloud model. Thinking shares it with the answer; the cloud client never goes below 16 000 anyway. */
    const val CLOUD_MAX_OUTPUT = 16_000

    /** Asking for terminology lines costs output tokens (about 120 a time): only a request big enough to settle terms is worth it. */
    private const val TERMS_MIN_WORDS = 150

    /** And only until the glossary holds enough for the context to be useful: more would only make every request longer. */
    private const val TERMS_MAX_GLOSSARY = 120

    fun askTerms(words: Int, glossarySize: Int): Boolean = words >= TERMS_MIN_WORDS && glossarySize < TERMS_MAX_GLOSSARY

    /**
     * A translation request for the cloud model. The system prompt is the cached prefix, the same bytes for every request of one
     * direction; [careful] (a translation the reader asked to be done again) uses a higher effort and does not cache: it is rare, and
     * a change of effort would lose the cache of the others.
     *
     * The effort is chosen by direction, from two runs of the evaluation set judged blind by AI agents (2026-12-07, through stand-ins for the API, so
     * an indication and not a measure): into English the lowest effort was as good as the next one, which used two to three times
     * the output tokens; into French the next one was preferred four times as often and used about half as many tokens again.
     */
    fun cloud(
        direction: TranslationDirection,
        english: EnglishVariant,
        context: ContextInfo,
        blocks: List<ReqBlock>,
        id: String,
        askTerms: Boolean,
        careful: Boolean,
    ): LlmRequest =
        LlmRequest(
            system = PromptBook.cloudSystem(direction, english),
            prompt = Wire.render(direction, context, blocks, id, askTerms, careful),
            maxOutputTokens = CLOUD_MAX_OUTPUT,
            temperature = 0.1f,
            route = LlmRoute.CLOUD,
            effort = effort(direction, careful),
            cacheSystem = !careful,
        )

    /** See [cloud]: one step more than usual for a translation asked for again. */
    fun effort(direction: TranslationDirection, careful: Boolean): LlmEffort =
        when (direction) {
            TranslationDirection.FR_TO_EN -> if (careful) LlmEffort.MEDIUM else LlmEffort.LOW
            TranslationDirection.EN_TO_FR -> if (careful) LlmEffort.HIGH else LlmEffort.MEDIUM
        }

    /** A translation request for the model on the phone: one block as plain text, nothing around it. */
    fun local(direction: TranslationDirection, english: EnglishVariant, text: String, headingLevel: Int?, id: String): LlmRequest =
        LlmRequest(
            system = PromptBook.localSystem(direction, english),
            prompt = PromptBook.localUser(Wire.clean(text), headingLevel, id),
            maxOutputTokens = (countWords(text) * 4 + 120).coerceIn(64, 4096),
            temperature = 0.1f,
            route = LlmRoute.LOCAL,
        )

    /** The meaning of a word in its sentence: one short request, the lowest effort, nothing cached (a long press is rare). */
    fun lookup(request: LookupRequest, engine: AiEngineKind, id: String): LlmRequest =
        LlmRequest(
            system = PromptBook.lookupSystem(request.direction),
            prompt = PromptBook.lookupUser(Wire.clean(request.selection.trim()), Wire.clean(request.sentence.trim()), request.section?.let { Wire.clean(it.trim()) }, id),
            maxOutputTokens = 600,
            temperature = 0.1f,
            route = if (engine == AiEngineKind.CLOUD) LlmRoute.CLOUD else LlmRoute.LOCAL,
            effort = LlmEffort.LOW,
        )
}
