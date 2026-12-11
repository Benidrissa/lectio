package io.github.benidrissa.lectio.speech.embedded

/**
 * Prepares a sentence for Kyutai Pocket TTS the way Kyutai's own code does (`prepare_text_prompt` in pocket_tts 4.0.1, with the
 * rules of the French model as its archive's `pocket.json` lists them). sherpa-onnx does not read `pocket.json`, so without this
 * the model gets quotes, brackets and colons it was not trained on, and a sentence without final punctuation, whose last word it
 * then tends to mispronounce or repeat.
 */
internal object PocketText {
    /** `replace_characters` of the French model: quotes and brackets go, a colon or an en dash becomes a comma. */
    private val replacements =
        mapOf(
            '"' to "", '“' to "", '”' to "", '„' to "", '«' to "", '»' to "", '’' to "'", '‘' to "'", ':' to ",",
            '(' to "", ')' to "", '[' to "", ']' to "", '–' to ",",
        )

    private const val TERMINAL = ".!?…"
    private const val WEAK = ",;:-–—"
    private const val CLOSERS = "\"'”’)]»"

    private val whitespace = Regex("\\s+")

    /** A sentence mark followed by a stray comma, as quote removal leaves it ("Hi?", she said). */
    private val markThenComma = Regex("([.!?…])\\s*[,;:]")

    /** The text to give the model, or an empty string when nothing speakable is left. */
    fun prepare(text: String): String {
        val replaced = buildString(text.length) { for (c in text) append(replacements[c] ?: c) }
        var t = replaced.replace(whitespace, " ").trim()
        t = markThenComma.replace(t, "$1")
        t = t.replace(';', ',')
        if (t.none { it.isLetterOrDigit() }) return ""
        if (!t[0].isUpperCase()) t = t[0].uppercaseChar() + t.substring(1)
        return withTerminalPunctuation(t)
    }

    private fun withTerminalPunctuation(text: String): String {
        val core = text.trimEnd { it in CLOSERS || it == ' ' }
        val closers = text.substring(core.length).trim()
        if (core.isEmpty() || core.last() in TERMINAL) return text
        if (core.last() in WEAK) return core.trimEnd { it in WEAK || it == ' ' } + "." + closers
        return "$text."
    }
}
