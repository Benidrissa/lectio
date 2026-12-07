package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.SpanKind
import io.github.benidrissa.lectio.model.TextSpan

/**
 * The inline part of Markdown: `**bold**`, `*italic*`, `` `code` ``, `[links](url)`, with the markup removed and the formatting
 * kept as spans over the text that is left. Images are dropped; footnote markers (`[^1]`) are dropped too.
 */
internal class MarkdownInline(private val references: Map<String, String>) {
    class Rendered(val text: String, val spans: List<TextSpan>)

    fun render(source: String): Rendered {
        // The scans for a closing mark are not linear on a paragraph full of unmatched marks: a text this long is kept as it is.
        if (source.length > MAX_INLINE) return Rendered(TextUtil.collapse(source), emptyList())
        val out = StringBuilder(source.length)
        val spans = ArrayList<TextSpan>()
        renderInto(source, out, spans, 0)
        val raw = out.toString()
        // Whitespace is collapsed after the fact; spans follow the characters that survive.
        val map = IntArray(raw.length + 1)
        val clean = StringBuilder(raw.length)
        var pending = false
        for (i in raw.indices) {
            val c = raw[i]
            map[i] = clean.length
            if (TextUtil.isPlainSpace(c)) {
                pending = clean.isNotEmpty()
            } else {
                if (pending) {
                    map[i] = clean.length + 1
                    clean.append(' ')
                    pending = false
                }
                clean.append(c)
            }
        }
        map[raw.length] = clean.length
        val text = clean.toString()
        val fixed = ArrayList<TextSpan>(spans.size)
        for (s in spans) {
            var start = map[s.start.coerceIn(0, raw.length)]
            var end = map[s.end.coerceIn(0, raw.length)]
            while (start < end && start < text.length && text[start] == ' ') start++
            while (end > start && end <= text.length && text[end - 1] == ' ') end--
            end = min(end, text.length)
            if (start < end) fixed.add(TextSpan(start, end, s.kind, s.href))
        }
        fixed.sortWith(compareBy<TextSpan> { it.start }.thenByDescending { it.end })
        return Rendered(text, fixed)
    }

    private fun min(a: Int, b: Int): Int = if (a < b) a else b

    private fun renderInto(s: String, out: StringBuilder, spans: MutableList<TextSpan>, depth: Int) {
        if (depth > 8) {
            out.append(s)
            return
        }
        var i = 0
        val n = s.length
        while (i < n) {
            val c = s[i]
            when {
                c == '\\' && i + 1 < n && s[i + 1] in ESCAPABLE -> {
                    out.append(s[i + 1])
                    i += 2
                }
                c == '`' -> i = codeSpan(s, i, out, spans)
                c == '!' && i + 1 < n && s[i + 1] == '[' -> i = image(s, i, out)
                c == '[' -> i = link(s, i, out, spans, depth)
                c == '<' -> i = angle(s, i, out, spans)
                (c == '*' || c == '_') -> i = emphasis(s, i, out, spans, depth)
                c == '~' && i + 1 < n && s[i + 1] == '~' -> {
                    val close = s.indexOf("~~", i + 2)
                    if (close > i + 2) {
                        renderInto(s.substring(i + 2, close), out, spans, depth + 1)
                        i = close + 2
                    } else {
                        out.append("~~")
                        i += 2
                    }
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
    }

    private fun codeSpan(s: String, from: Int, out: StringBuilder, spans: MutableList<TextSpan>): Int {
        var k = 0
        while (from + k < s.length && s[from + k] == '`') k++
        val fence = "`".repeat(k)
        val close = s.indexOf(fence, from + k)
        if (close < 0) {
            out.append(fence)
            return from + k
        }
        val code = s.substring(from + k, close).trim()
        if (code.isNotEmpty()) {
            val start = out.length
            out.append(code)
            spans.add(TextSpan(start, out.length, SpanKind.CODE))
        }
        return close + k
    }

    /** The index just after the `]` that closes the `[` at [open], or -1. */
    private fun matchBracket(s: String, open: Int): Int {
        var depth = 0
        var i = open
        while (i < s.length) {
            when (s[i]) {
                '\\' -> i++
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) return i + 1
                }
            }
            i++
        }
        return -1
    }

    /** The index just after the `)` that closes the `(` at [open], or -1. Parentheses inside the address may balance. */
    private fun matchParen(s: String, open: Int): Int {
        var depth = 0
        var i = open
        while (i < s.length) {
            when (s[i]) {
                '\\' -> i++
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return i + 1
                }
                '\n' -> return -1
            }
            i++
        }
        return -1
    }

    private fun image(s: String, from: Int, out: StringBuilder): Int {
        val end = matchBracket(s, from + 1)
        if (end < 0) {
            out.append('!')
            return from + 1
        }
        if (end < s.length && s[end] == '(') {
            val close = matchParen(s, end)
            if (close > 0) return close
        }
        if (end < s.length && s[end] == '[') {
            val close = matchBracket(s, end)
            if (close > 0) return close
        }
        return end
    }

    private fun link(s: String, from: Int, out: StringBuilder, spans: MutableList<TextSpan>, depth: Int): Int {
        val end = matchBracket(s, from)
        if (end < 0) {
            out.append('[')
            return from + 1
        }
        val label = s.substring(from + 1, end - 1)
        if (label.startsWith("^")) return end
        var href: String? = null
        var next = end
        if (end < s.length && s[end] == '(') {
            val close = matchParen(s, end)
            if (close > 0) {
                href = s.substring(end + 1, close - 1).trim().substringBefore(' ').trim('<', '>')
                next = close
            }
        } else if (end < s.length && s[end] == '[') {
            val close = matchBracket(s, end)
            if (close > 0) {
                val id = s.substring(end + 1, close - 1).ifEmpty { label }
                href = references[id.lowercase()]
                next = close
            }
        } else {
            href = references[label.lowercase()]
            if (href == null) {
                // Not a link: the brackets are text.
                out.append('[')
                renderInto(label, out, spans, depth + 1)
                out.append(']')
                return end
            }
        }
        val start = out.length
        renderInto(label, out, spans, depth + 1)
        if (href != null && href.isNotEmpty() && out.length > start) spans.add(TextSpan(start, out.length, SpanKind.LINK, href))
        return next
    }

    private fun angle(s: String, from: Int, out: StringBuilder, spans: MutableList<TextSpan>): Int {
        val close = s.indexOf('>', from + 1)
        if (close < 0) {
            out.append('<')
            return from + 1
        }
        val inner = s.substring(from + 1, close)
        if (inner.isNotEmpty() && inner.none { it.isWhitespace() } && (inner.startsWith("http://") || inner.startsWith("https://") || inner.contains('@') && !inner.contains('<'))) {
            val start = out.length
            out.append(inner)
            spans.add(TextSpan(start, out.length, SpanKind.LINK, if (inner.contains("://")) inner else "mailto:$inner"))
            return close + 1
        }
        if (TAG.matches(s.substring(from, close + 1))) {
            // An HTML tag: a line break becomes a space, anything else disappears.
            if (inner.trimStart('/').lowercase().startsWith("br")) out.append(' ')
            return close + 1
        }
        out.append('<')
        return from + 1
    }

    private fun emphasis(s: String, from: Int, out: StringBuilder, spans: MutableList<TextSpan>, depth: Int): Int {
        val c = s[from]
        var k = 0
        while (from + k < s.length && s[from + k] == c) k++
        val before = if (from > 0) s[from - 1] else ' '
        val afterIndex = from + k
        val after = if (afterIndex < s.length) s[afterIndex] else ' '
        val opens = !after.isWhitespace() && !(c == '_' && before.isLetterOrDigit())
        if (!opens) {
            out.append(c.toString().repeat(k))
            return afterIndex
        }
        val use = if (k >= 3) 3 else k
        val close = findClose(s, from + use, c, use)
        if (close < 0 || close == from + use) {
            out.append(c.toString().repeat(k))
            return afterIndex
        }
        // Delimiters left over beyond the three that count are literal.
        if (k > use) out.append(c.toString().repeat(k - use))
        val start = out.length
        renderInto(s.substring(from + use, close), out, spans, depth + 1)
        if (out.length > start) {
            if (use >= 2) spans.add(TextSpan(start, out.length, SpanKind.BOLD))
            if (use == 1 || use == 3) spans.add(TextSpan(start, out.length, SpanKind.ITALIC))
        }
        return close + use
    }

    /** Where the delimiter run of [k] characters [c] that closes an emphasis opened before [from] starts, or -1. */
    private fun findClose(s: String, from: Int, c: Char, k: Int): Int {
        var j = from
        while (j < s.length) {
            val ch = s[j]
            when {
                ch == '\\' -> j += 2
                ch == '`' -> {
                    var run = 0
                    while (j + run < s.length && s[j + run] == '`') run++
                    val close = s.indexOf("`".repeat(run), j + run)
                    j = if (close < 0) j + run else close + run
                }
                ch == c -> {
                    var m = 0
                    while (j + m < s.length && s[j + m] == c) m++
                    val prev = if (j > 0) s[j - 1] else ' '
                    val next = if (j + m < s.length) s[j + m] else ' '
                    val closes = !prev.isWhitespace() && m >= k && !(c == '_' && next.isLetterOrDigit())
                    if (closes) return j
                    val opensNested = (prev.isWhitespace() || prev in "([{\"'") && !next.isWhitespace()
                    if (k < m && opensNested || k == 1 && m >= 2 && opensNested) {
                        val inner = findClose(s, j + m, c, m)
                        j = if (inner < 0) j + m else inner + m
                    } else {
                        j += m
                    }
                }
                else -> j++
            }
        }
        return -1
    }

    companion object {
        private const val MAX_INLINE = 20_000
        private const val ESCAPABLE = "\\`*_{}[]()#+-.!|<>~\""
        private val TAG = Regex("^</?[a-zA-Z][a-zA-Z0-9-]*(\\s[^<>]*)?/?>$")
    }
}
