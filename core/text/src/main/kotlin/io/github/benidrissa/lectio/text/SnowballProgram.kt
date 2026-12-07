package io.github.benidrissa.lectio.text

/** One suffix (or prefix) of a Snowball "among" table and the number of the action attached to it. */
internal class Among(@JvmField val s: String, @JvmField val result: Int)

/**
 * The small runtime that Snowball stemmers are written against: a word being edited, a cursor, and the slice `[bra, ket)` to replace.
 * The French and English stemmers of this package are line-by-line translations of the published Snowball algorithms and use it as is,
 * so that their results can be compared with the reference implementation.
 */
internal abstract class SnowballProgram {
    protected val current = StringBuilder()
    protected var cursor = 0
    protected var limit = 0
    protected var limitBackward = 0
    protected var bra = 0
    protected var ket = 0

    protected fun setCurrent(word: String) {
        current.setLength(0)
        current.append(word)
        cursor = 0
        limit = current.length
        limitBackward = 0
        bra = cursor
        ket = limit
    }

    protected fun inGrouping(group: String): Boolean {
        if (cursor >= limit || current[cursor] !in group) return false
        cursor++
        return true
    }

    /** Moves over the characters of [group]; true when it stopped at one that is not (false at the end of the word). */
    protected fun goInGrouping(group: String): Boolean {
        while (cursor < limit) {
            if (current[cursor] !in group) return true
            cursor++
        }
        return false
    }

    protected fun inGroupingB(group: String): Boolean {
        if (cursor <= limitBackward || current[cursor - 1] !in group) return false
        cursor--
        return true
    }

    protected fun outGrouping(group: String): Boolean {
        if (cursor >= limit || current[cursor] in group) return false
        cursor++
        return true
    }

    /** Moves over the characters that are not in [group]; true when it stopped at one that is. */
    protected fun goOutGrouping(group: String): Boolean {
        while (cursor < limit) {
            if (current[cursor] in group) return true
            cursor++
        }
        return false
    }

    protected fun outGroupingB(group: String): Boolean {
        if (cursor <= limitBackward || current[cursor - 1] in group) return false
        cursor--
        return true
    }

    protected fun eqS(s: String): Boolean {
        if (limit - cursor < s.length) return false
        for (k in s.indices) if (current[cursor + k] != s[k]) return false
        cursor += s.length
        return true
    }

    protected fun eqSB(s: String): Boolean {
        if (cursor - limitBackward < s.length) return false
        val from = cursor - s.length
        for (k in s.indices) if (current[from + k] != s[k]) return false
        cursor = from
        return true
    }

    /** The longest entry of [table] found at the cursor, moving the cursor past it; 0 when there is none. */
    protected fun findAmong(table: Array<Among>): Int {
        var best: Among? = null
        for (entry in table) {
            if (best != null && entry.s.length <= best.s.length) continue
            if (limit - cursor < entry.s.length) continue
            var same = true
            for (k in entry.s.indices) {
                if (current[cursor + k] != entry.s[k]) {
                    same = false
                    break
                }
            }
            if (same) best = entry
        }
        if (best == null) return 0
        cursor += best.s.length
        return best.result
    }

    /** The longest entry of [table] ending at the cursor (not going before [limitBackward]), moving the cursor before it; 0 if none. */
    protected fun findAmongB(table: Array<Among>): Int {
        var best: Among? = null
        for (entry in table) {
            if (best != null && entry.s.length <= best.s.length) continue
            if (cursor - limitBackward < entry.s.length) continue
            val from = cursor - entry.s.length
            var same = true
            for (k in entry.s.indices) {
                if (current[from + k] != entry.s[k]) {
                    same = false
                    break
                }
            }
            if (same) best = entry
        }
        if (best == null) return 0
        cursor -= best.s.length
        return best.result
    }

    private fun replaceS(from: Int, to: Int, s: String) {
        val adjustment = s.length - (to - from)
        current.replace(from, to, s)
        limit += adjustment
        if (cursor >= to) cursor += adjustment else if (cursor > from) cursor = from
    }

    protected fun sliceFrom(s: String) {
        replaceS(bra, ket, s)
    }

    protected fun sliceDel() {
        replaceS(bra, ket, "")
    }

    /** Inserts [s] at the cursor, keeping the slice markers in step (Snowball's `insert`). The cursor ends after the insertion. */
    protected fun insertAtCursor(s: String) {
        val at = cursor
        replaceS(at, at, s)
        if (at <= bra) bra += s.length
        if (at <= ket) ket += s.length
    }
}
