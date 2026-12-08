package io.github.benidrissa.lectio.feed

/** Tells an answer from memory from a copy of the source sentence. Pure functions, nothing stored. */
object AntiCopy {
    /**
     * True when [text] is not an answer from memory: it was [pasted], or more than [Thresholds.COPY_RUN_SHARE] of its runs of
     * [Thresholds.COPY_RUN_WORDS] words stand as they are in [source]. Words are folded (case, accents, punctuation and
     * elisions do not hide a copy). A text with fewer words than one run has no run, so it is never a copy of the source.
     */
    fun rejects(text: String, source: String, pasted: Boolean): Boolean =
        pasted || copiedShare(text, source) > Thresholds.COPY_RUN_SHARE.toDouble()

    /**
     * The share of the runs of [Thresholds.COPY_RUN_WORDS] words of [attempt] that stand as they are in [source], from 0 to 1.
     * An attempt too short to hold one run gives 0.
     */
    internal fun copiedShare(attempt: String, source: String): Double {
        val mine = runs(TextKit.words(attempt))
        if (mine.isEmpty()) return 0.0
        val theirs = runs(TextKit.words(source)).toHashSet()
        return mine.count { it in theirs }.toDouble() / mine.size
    }

    private fun runs(words: List<String>): List<String> {
        val n = Thresholds.COPY_RUN_WORDS
        if (words.size < n) return emptyList()
        return List(words.size - n + 1) { i -> words.subList(i, i + n).joinToString(" ") }
    }

    /**
     * How many characters one change of a text field brought in: what stands in [after] between the start and the end it shares
     * with [before]. Typing gives 1, a word chosen from the keyboard's suggestions a few, a paste as many as were pasted.
     */
    fun insertedChars(before: String, after: String): Int {
        val limit = minOf(before.length, after.length)
        var prefix = 0
        while (prefix < limit && before[prefix] == after[prefix]) prefix++
        var suffix = 0
        while (suffix < limit - prefix && before[before.length - 1 - suffix] == after[after.length - 1 - suffix]) suffix++
        return after.length - prefix - suffix
    }
}

/**
 * Keeps the largest arrival of characters while a text is typed: call [onChange] at every change of the field. A text is
 * pasted when [largest] is more than [Thresholds.PASTE_CHARS], unless it was dictated (dictation brings whole sentences).
 */
class InsertWatch {
    var largest: Int = 0
        private set

    fun onChange(before: String, after: String) {
        largest = maxOf(largest, AntiCopy.insertedChars(before, after))
    }

    /** True when one change brought in more than [Thresholds.PASTE_CHARS] characters. */
    val pasted: Boolean get() = largest > Thresholds.PASTE_CHARS
}
