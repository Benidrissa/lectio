package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ParsedDocument
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.text.Lang

/** Plain text and Markdown. */
internal object TextReader {
    private val markdownNames = setOf("md", "markdown", "mdown", "mkd")
    private val BOM = 0xFEFF.toChar().toString()

    fun parse(text: String, fileName: String?): ParsedDocument {
        var source = text.removePrefix(BOM)
        source = source.replace("\r\n", "\n").replace('\r', '\n').replace('\u000C', '\n')
        source = stripControls(source)
        if (source.isBlank()) TextUtil.fail(ImportError.EMPTY_DOCUMENT, "Le texte est vide")
        val extension = fileName?.substringAfterLast('.', "")?.lowercase().orEmpty()
        val markdown = extension in markdownNames || looksLikeMarkdown(source)
        val result = if (markdown) MarkdownReader(source).read() else PlainReader(source).read()
        // A title with nothing under it is not a document (same rule as for web pages).
        if (result.blocks.none { it.kind != BlockKind.HEADING && it.text.isNotBlank() }) TextUtil.fail(ImportError.EMPTY_DOCUMENT, "Le texte est vide")
        val sample = result.blocks.filter { it.kind == BlockKind.PARAGRAPH }.take(100).joinToString(" ") { it.text }.take(20_000)
        val language = result.language ?: Lang.detect(sample.ifBlank { source.take(20_000) }).takeIf { it != "und" }
        return ParsedDocument(
            title = result.title,
            author = result.author,
            language = language,
            format = DocFormat.TEXT,
            blocks = result.blocks,
            cover = null,
            pageCount = null,
        )
    }

    /** Control characters and zero-width marks are no text: without them a file of junk bytes is empty, not a one-line document. */
    private fun stripControls(text: String): String {
        fun junk(c: Char) = (c.isISOControl() && c != '\n' && c != '\t') || c.code == 0x200B || c.code == 0xFEFF || c.code == 0x2060
        if (text.none { junk(it) }) return text
        val sb = StringBuilder(text.length)
        for (c in text) if (!junk(c)) sb.append(c)
        return sb.toString()
    }

    class Result(val title: String?, val author: String?, val language: String?, val blocks: List<RawBlock>)

    private val atx = Regex("(?m)^ {0,3}#{1,6}\\s+\\S")
    private val fence = Regex("(?m)^ {0,3}(```|~~~)")
    private val bullets = Regex("(?m)^\\s*[-*+]\\s+\\S")
    private val inlineLink = Regex("\\[[^\\]\\n]+]\\([^)\\n]+\\)")
    private val boldMark = Regex("\\*\\*[^*\\n]+\\*\\*")
    private val tableSeparator = Regex("(?m)^\\s*\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)+\\|?\\s*$")

    fun looksLikeMarkdown(text: String): Boolean {
        val sample = text.take(30_000)
        val headings = atx.findAll(sample).count()
        val fences = fence.findAll(sample).count()
        val links = inlineLink.findAll(sample).count()
        val bold = boldMark.findAll(sample).count()
        val bulletCount = bullets.findAll(sample).count()
        val tables = tableSeparator.findAll(sample).count()
        return headings >= 2 ||
            (headings >= 1 && (fences >= 1 || links >= 1 || bold >= 1 || bulletCount >= 2)) ||
            fences >= 2 || links >= 3 || bold >= 3 || tables >= 1 ||
            (bulletCount >= 3 && (links >= 1 || bold >= 1))
    }

    /** Finds the page cuts that are hard wraps: most lines of a multi-line paragraph stop near the same width. */
    fun isHardWrapped(paragraphs: List<List<String>>): Boolean {
        val widths = ArrayList<Int>()
        var endsOpen = 0
        var total = 0
        for (p in paragraphs) {
            if (p.size < 2) continue
            for (i in 0 until p.size - 1) {
                val line = p[i].trim()
                widths.add(line.length)
                total++
                if (!TextUtil.endsWithTerminal(line)) endsOpen++
            }
        }
        if (total == 0) return false
        val sorted = widths.sorted()
        val max = sorted[(sorted.size * 0.9f).toInt().coerceAtMost(sorted.size - 1)]
        if (total >= 5 && max >= 40) {
            val near = widths.count { it >= (0.78f * max).toInt() }
            if (near * 100 >= total * 60) return true
        }
        return endsOpen * 100 >= total * 70
    }

    // ---------------------------------------------------------------------------------------------------------------------------------

    private class PlainReader(private val source: String) {
        private val bulletLine = Regex("^(\\s*)([-*•+–—]|\\d{1,3}[.)])\\s+(\\S.*)$")
        private val numberedHeading = Regex("^\\d{1,2}(?:\\.\\d{1,2}){0,3}[.)]?\\s+\\p{Lu}.*$")
        private val chapterHeading =
            Regex("^(?:chapitre|chapter|partie|part|livre|book|section|annexe|appendix|préface|preface|prologue|épilogue|epilogue)\\b.{0,60}$", RegexOption.IGNORE_CASE)
        private val underline = Regex("^\\s*(={3,}|-{3,})\\s*$")

        fun read(): Result {
            val lines = source.split('\n').map { it.trimEnd().replace("\t", "    ") }
            val paragraphs = ArrayList<List<String>>()
            var current = ArrayList<String>()
            for (line in lines) {
                if (line.isBlank()) {
                    if (current.isNotEmpty()) {
                        paragraphs.add(current)
                        current = ArrayList()
                    }
                } else {
                    current.add(line)
                }
            }
            if (current.isNotEmpty()) paragraphs.add(current)
            val hardWrapped = isHardWrapped(paragraphs)
            val dehyphenator = Dehyphenator(lines.asIterable())
            val blocks = ArrayList<RawBlock>()
            var title: String? = null

            val titleIndex = if (paragraphs.size >= 2 && paragraphs[0].size == 1 && isTitleLine(paragraphs[0][0])) 0 else -1
            if (titleIndex == 0) {
                title = TextUtil.collapse(paragraphs[0][0])
                blocks.add(RawBlock(BlockKind.HEADING, title, level = 1))
            }
            val base = if (titleIndex == 0) 1 else 0
            for ((index, paragraph) in paragraphs.withIndex()) {
                if (index == titleIndex) continue
                val next = paragraphs.getOrNull(index + 1)
                val previous = paragraphs.getOrNull(index - 1)
                emit(paragraph, previous, next, hardWrapped, dehyphenator, base, blocks)
            }
            return Result(title, null, null, blocks)
        }

        private fun isTitleLine(line: String): Boolean {
            val t = line.trim()
            if (t.length < 3 || t.length > 100 || TextUtil.wordCount(t) > 14) return false
            if (t.last() in ".,;:") return false
            if (bulletLine.matches(t) && !numberedHeading.matches(t)) return false
            return t.any { it.isLetter() }
        }

        private fun emit(
            lines: List<String>,
            previous: List<String>?,
            next: List<String>?,
            hardWrapped: Boolean,
            dehyphenator: Dehyphenator,
            base: Int,
            out: MutableList<RawBlock>,
        ) {
            if (lines.size == 2 && underline.matches(lines[1]) && lines[0].isNotBlank() && lines[0].trim().length <= 120) {
                out.add(RawBlock(BlockKind.HEADING, TextUtil.collapse(lines[0]), level = (base + if (lines[1].trim().startsWith("=")) 1 else 2).coerceAtMost(6)))
                return
            }
            if (lines.size == 1 && next != null) {
                val headingLevel = headingLevelOf(lines[0], previous, next, base)
                if (headingLevel > 0) {
                    out.add(RawBlock(BlockKind.HEADING, TextUtil.collapse(lines[0]), level = headingLevel.coerceAtMost(6)))
                    return
                }
            }
            val listShare = lines.count { bulletLine.matches(it) }
            if (listShare > 0 && listShare * 2 >= lines.size && bulletLine.matches(lines[0])) {
                emitList(lines, out)
                return
            }
            if (hardWrapped) {
                val text = joinLines(lines, dehyphenator)
                if (text.isNotBlank()) out.add(RawBlock(BlockKind.PARAGRAPH, text))
                return
            }
            // Not hard-wrapped: a line that ends a sentence ends the paragraph too; the others run into the next line.
            var buffer = ArrayList<String>()
            for (line in lines) {
                buffer.add(line)
                if (TextUtil.endsWithTerminal(line) || line.length < 25) {
                    val text = joinLines(buffer, dehyphenator)
                    if (text.isNotBlank()) out.add(RawBlock(BlockKind.PARAGRAPH, text))
                    buffer = ArrayList()
                }
            }
            if (buffer.isNotEmpty()) {
                val text = joinLines(buffer, dehyphenator)
                if (text.isNotBlank()) out.add(RawBlock(BlockKind.PARAGRAPH, text))
            }
        }

        private fun headingLevelOf(line: String, previous: List<String>?, next: List<String>, base: Int): Int {
            val t = line.trim()
            if (t.length < 3 || t.length > 90 || TextUtil.wordCount(t) > 12) return 0
            if (t.last() in ".,;!") return 0
            if (PdfRules.isSectionName(t)) return base + 1
            if (chapterHeading.matches(t)) return base + if (t.lowercase().startsWith("part") || t.lowercase().startsWith("livre") || t.lowercase().startsWith("book")) 1 else 1
            if (numberedHeading.matches(t)) {
                // Two numbered one-liners in a row are a list, not two headings.
                val neighbours = listOfNotNull(previous, next).count { it.size == 1 && numberedHeading.matches(it[0].trim()) }
                if (neighbours > 0) return 0
                val depth = Regex("^\\d{1,2}(\\.\\d{1,2})*").find(t)?.value?.count { it == '.' }?.plus(1) ?: 1
                return base + depth
            }
            if (PdfRules.isAllCaps(t) && t.count { it.isLetter() } >= 4) return base + 1
            return 0
        }

        private fun emitList(lines: List<String>, out: MutableList<RawBlock>) {
            class Item(val indent: Int, val text: StringBuilder)
            val items = ArrayList<Item>()
            for (line in lines) {
                val m = bulletLine.matchEntire(line)
                if (m != null) {
                    items.add(Item(m.groupValues[1].length, StringBuilder(m.groupValues[3].trim())))
                } else if (items.isNotEmpty()) {
                    items.last().text.append(' ').append(line.trim())
                } else {
                    items.add(Item(0, StringBuilder(line.trim())))
                }
            }
            val indents = items.map { it.indent }.distinct().sorted()
            for (item in items) {
                val text = TextUtil.collapse(item.text.toString())
                if (text.isNotEmpty()) out.add(RawBlock(BlockKind.LIST_ITEM, text, level = indents.indexOf(item.indent).coerceAtLeast(0)))
            }
        }

        private fun joinLines(lines: List<String>, dehyphenator: Dehyphenator): String {
            val sb = StringBuilder()
            for (raw in lines) {
                val line = TextUtil.collapse(raw)
                if (line.isEmpty()) continue
                if (sb.isEmpty()) {
                    sb.append(line)
                    continue
                }
                val tailStart = maxOf(0, sb.length - 48)
                val tail = sb.substring(tailStart)
                if (dehyphenator.endsWithHyphen(tail)) {
                    val joined = dehyphenator.join(tail, line)
                    sb.setLength(tailStart)
                    sb.append(joined)
                } else {
                    sb.append(' ').append(line)
                }
            }
            return sb.toString()
        }
    }

    // ---------------------------------------------------------------------------------------------------------------------------------

    private class MarkdownReader(source: String) {
        private val out = ArrayList<RawBlock>()
        private var title: String? = null
        private var author: String? = null
        private var language: String? = null
        private val lines: List<String>
        private val references = HashMap<String, String>()
        private lateinit var inline: MarkdownInline

        private val atxHeading = Regex("^ {0,3}(#{1,6})\\s+(.*?)(?:\\s+#+)?\\s*$")
        private val atxEmpty = Regex("^ {0,3}#{1,6}\\s*$")
        private val setext = Regex("^ {0,3}(=+|-+)\\s*$")
        private val rule = Regex("^ {0,3}([-*_])(?:\\s*\\1){2,}\\s*$")
        private val listLine = Regex("^(\\s*)([-*+]|\\d{1,3}[.)])\\s+(.*)$")
        private val quoteLine = Regex("^ {0,3}>\\s?(.*)$")
        private val fenceOpen = Regex("^ {0,3}(`{3,}|~{3,})\\s*([\\w+#.-]*)\\s*$")
        private val tableRule = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")
        private val footnoteDefinition = Regex("^\\[\\^([^\\]]+)]:\\s*(.*)$")
        private val referenceDefinition = Regex("^ {0,3}\\[([^\\]^][^\\]]*)]:\\s*(\\S+)(?:\\s+(?:\"[^\"]*\"|'[^']*'|\\([^)]*\\)))?\\s*$")
        private val imageOnly = Regex("^\\s*!\\[[^\\]]*]\\([^)]*\\)\\s*$")
        private val htmlOnly = Regex("^\\s*</?[a-zA-Z][^>]*>\\s*$")

        init {
            val all = source.split('\n').map { it.trimEnd().replace("\t", "    ") }
            lines = frontMatter(all)
        }

        /** A YAML header between `---` lines gives the title, the author and the language; it is not text. */
        private fun frontMatter(all: List<String>): List<String> {
            if (all.isEmpty() || all[0].trim() != "---") return all
            val end = (1 until minOf(all.size, 60)).firstOrNull { all[it].trim() == "---" || all[it].trim() == "..." } ?: return all
            for (i in 1 until end) {
                val m = Regex("^([A-Za-z_-]+)\\s*:\\s*(.+)$").matchEntire(all[i].trim()) ?: continue
                val value = m.groupValues[2].trim().trim('"', '\'')
                when (m.groupValues[1].lowercase()) {
                    "title" -> title = value
                    "author", "authors" -> author = value.removePrefix("[").removeSuffix("]").trim('"', '\'')
                    "lang", "language" -> language = TextUtil.normalizeLanguage(value)
                }
            }
            return all.subList(end + 1, all.size)
        }

        fun read(): Result {
            for (line in lines) referenceDefinition.matchEntire(line)?.let { references[it.groupValues[1].lowercase()] = it.groupValues[2].trim('<', '>') }
            inline = MarkdownInline(references)
            var i = 0
            val paragraph = ArrayList<String>()

            fun flushParagraph() {
                if (paragraph.isEmpty()) return
                val rendered = inline.render(paragraph.joinToString(" ") { it.trim() })
                paragraph.clear()
                if (rendered.text.isNotBlank()) out.add(RawBlock(BlockKind.PARAGRAPH, rendered.text, spans = rendered.spans))
            }

            while (i < lines.size) {
                val line = lines[i]
                if (line.isBlank()) {
                    flushParagraph()
                    i++
                    continue
                }
                val fenceMatch = fenceOpen.matchEntire(line)
                if (fenceMatch != null) {
                    flushParagraph()
                    i = readFence(i, fenceMatch.groupValues[1])
                    continue
                }
                if (referenceDefinition.matches(line)) {
                    i++
                    continue
                }
                if (line.trim().startsWith("<!--")) {
                    flushParagraph()
                    while (i < lines.size && !lines[i].contains("-->")) i++
                    i++
                    continue
                }
                val heading = atxHeading.matchEntire(line)
                if (heading != null && !atxEmpty.matches(line)) {
                    flushParagraph()
                    addHeading(heading.groupValues[1].length, heading.groupValues[2])
                    i++
                    continue
                }
                if (paragraph.isNotEmpty() && paragraph.size == 1 && setext.matches(line) && !listLine.matches(paragraph[0])) {
                    val level = if (line.trim().startsWith("=")) 1 else 2
                    val text = paragraph[0]
                    paragraph.clear()
                    addHeading(level, text)
                    i++
                    continue
                }
                if (line.length <= 200 && rule.matches(line)) {
                    flushParagraph()
                    i++
                    continue
                }
                if (line.trim().startsWith("$$")) {
                    flushParagraph()
                    i = readMath(i)
                    continue
                }
                if (quoteLine.matches(line)) {
                    flushParagraph()
                    i = readQuote(i)
                    continue
                }
                if (isTableStart(i)) {
                    flushParagraph()
                    i = readTable(i)
                    continue
                }
                val footnote = footnoteDefinition.matchEntire(line)
                if (footnote != null) {
                    flushParagraph()
                    i = readFootnote(i, footnote.groupValues[2])
                    continue
                }
                if (listLine.matches(line) && !(paragraph.isNotEmpty() && listLine.matchEntire(line)?.groupValues?.get(2)?.let { it.length > 1 && it[0].isDigit() && it[0] != '1' } == true && paragraph.isNotEmpty())) {
                    flushParagraph()
                    i = readList(i)
                    continue
                }
                if (paragraph.isEmpty() && (line.startsWith("    ")) && !listLine.matches(line)) {
                    i = readIndentedCode(i)
                    continue
                }
                if (imageOnly.matches(line)) {
                    flushParagraph()
                    i++
                    continue
                }
                if (htmlOnly.matches(line) && paragraph.isEmpty()) {
                    i++
                    continue
                }
                paragraph.add(line)
                i++
            }
            flushParagraph()

            var first = title
            if (first == null) first = out.firstOrNull { it.kind == BlockKind.HEADING && it.level == 1 }?.text
            val blocks = if (title != null && out.none { it.kind == BlockKind.HEADING && TextUtil.fold(it.text) == TextUtil.fold(title.orEmpty()) }) {
                listOf(RawBlock(BlockKind.HEADING, title.orEmpty(), level = 1)) + out
            } else {
                out
            }
            return Result(first, author, language, blocks)
        }

        private fun addHeading(level: Int, raw: String) {
            val rendered = inline.render(raw.trim())
            if (rendered.text.isBlank()) return
            out.add(RawBlock(BlockKind.HEADING, rendered.text, level = level, spans = rendered.spans))
        }

        private fun readFence(start: Int, marker: String): Int {
            var i = start + 1
            val body = ArrayList<String>()
            val closing = Regex("^ {0,3}" + Regex.escape(marker.take(1)) + "{" + marker.length + ",}\\s*$")
            while (i < lines.size && !closing.matches(lines[i])) {
                body.add(lines[i])
                i++
            }
            val text = body.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }.joinToString("\n")
            if (text.isNotBlank()) out.add(RawBlock(BlockKind.CODE, text))
            return i + 1
        }

        private fun readIndentedCode(start: Int): Int {
            var i = start
            val body = ArrayList<String>()
            while (i < lines.size && (lines[i].startsWith("    ") || lines[i].isBlank())) {
                body.add(lines[i].removePrefix("    "))
                i++
            }
            val text = body.dropLastWhile { it.isBlank() }.joinToString("\n")
            if (text.isNotBlank()) out.add(RawBlock(BlockKind.CODE, text))
            return i
        }

        private fun readMath(start: Int): Int {
            val first = lines[start].trim()
            if (first.length > 2 && first.endsWith("$$") && first.length > 4) {
                out.add(RawBlock(BlockKind.FORMULA, first.removePrefix("$$").removeSuffix("$$").trim()))
                return start + 1
            }
            var i = start + 1
            val body = ArrayList<String>()
            if (first.length > 2) body.add(first.removePrefix("$$"))
            while (i < lines.size && !lines[i].trim().endsWith("$$")) {
                body.add(lines[i].trim())
                i++
            }
            if (i < lines.size) body.add(lines[i].trim().removeSuffix("$$"))
            val text = TextUtil.collapse(body.joinToString(" "))
            if (text.isNotEmpty()) out.add(RawBlock(BlockKind.FORMULA, text))
            return i + 1
        }

        private fun readQuote(start: Int): Int {
            var i = start
            val paragraph = ArrayList<String>()
            fun flush() {
                if (paragraph.isEmpty()) return
                val rendered = inline.render(paragraph.joinToString(" ") { it.trim() })
                paragraph.clear()
                if (rendered.text.isNotBlank()) out.add(RawBlock(BlockKind.QUOTE, rendered.text, spans = rendered.spans))
            }
            while (i < lines.size) {
                var line = lines[i]
                if (line.isBlank()) break
                if (!quoteLine.matches(line)) {
                    // A lazy continuation line belongs to the quote unless it opens another block.
                    if (listLine.matches(line) || atxHeading.matches(line) || fenceOpen.matches(line)) break
                    paragraph.add(line)
                    i++
                    continue
                }
                while (quoteLine.matches(line)) line = quoteLine.matchEntire(line)?.groupValues?.get(1).orEmpty()
                if (line.isBlank()) flush() else paragraph.add(line)
                i++
            }
            flush()
            return i
        }

        private fun readList(start: Int): Int {
            var i = start
            val indents = ArrayList<Int>()
            var text: StringBuilder? = null
            var level = 0

            fun flush() {
                val t = text ?: return
                text = null
                val rendered = inline.render(t.toString().replace(Regex("^\\[[ xX]]\\s+"), ""))
                if (rendered.text.isNotBlank()) out.add(RawBlock(BlockKind.LIST_ITEM, rendered.text, level = level, spans = rendered.spans))
            }
            while (i < lines.size) {
                val line = lines[i]
                if (line.isBlank()) {
                    // A blank line inside a list: it goes on when the next line is another item or an indented continuation.
                    val next = lines.getOrNull(i + 1)
                    if (next != null && (listLine.matches(next) || next.startsWith("  "))) {
                        i++
                        continue
                    }
                    break
                }
                val m = listLine.matchEntire(line)
                if (m != null) {
                    flush()
                    val indent = m.groupValues[1].length
                    while (indents.isNotEmpty() && indents.last() > indent) indents.removeAt(indents.size - 1)
                    if (indents.isEmpty() || indents.last() < indent) indents.add(indent)
                    level = indents.size - 1
                    text = StringBuilder(m.groupValues[3].trim())
                    i++
                    continue
                }
                if (text == null) break
                // Anything that opens another block ends the list; plain lines continue the current item.
                if (atxHeading.matches(line) || fenceOpen.matches(line) || quoteLine.matches(line) || (line.length <= 200 && rule.matches(line))) break
                if (!line.startsWith(" ") && lines[i - 1].isBlank()) break
                text?.append(' ')?.append(line.trim())
                i++
            }
            flush()
            return i
        }

        private fun isTableStart(i: Int): Boolean {
            val line = lines[i]
            if (!line.contains('|')) return false
            val next = lines.getOrNull(i + 1) ?: return false
            return next.contains('-') && tableRule.matches(next) && next.contains('|') || (next.contains('|') && tableRule.matches(next) && next.trim().startsWith("|"))
        }

        private fun readTable(start: Int): Int {
            var i = start
            val rows = ArrayList<String>()
            while (i < lines.size && lines[i].contains('|') && lines[i].isNotBlank()) {
                if (!tableRule.matches(lines[i])) {
                    val cells = splitRow(lines[i]).map { inline.render(it).text }
                    rows.add(cells.joinToString("\t"))
                }
                i++
            }
            if (rows.isNotEmpty()) out.add(RawBlock(BlockKind.TABLE, rows.joinToString("\n")))
            return i
        }

        private fun splitRow(line: String): List<String> {
            var t = line.trim()
            if (t.startsWith("|")) t = t.substring(1)
            if (t.endsWith("|") && !t.endsWith("\\|")) t = t.dropLast(1)
            val cells = ArrayList<String>()
            val cell = StringBuilder()
            var k = 0
            while (k < t.length) {
                if (t[k] == '\\' && k + 1 < t.length && t[k + 1] == '|') {
                    cell.append('|')
                    k += 2
                } else if (t[k] == '|') {
                    cells.add(cell.toString().trim())
                    cell.setLength(0)
                    k++
                } else {
                    cell.append(t[k])
                    k++
                }
            }
            cells.add(cell.toString().trim())
            return cells
        }

        private fun readFootnote(start: Int, first: String): Int {
            var i = start + 1
            val body = StringBuilder(first)
            while (i < lines.size && (lines[i].startsWith("    ") || (lines[i].isNotBlank() && !lines[i - 1].isBlank() && !footnoteDefinition.matches(lines[i]) && !atxHeading.matches(lines[i])))) {
                body.append(' ').append(lines[i].trim())
                i++
            }
            val rendered = inline.render(body.toString())
            if (rendered.text.isNotBlank()) out.add(RawBlock(BlockKind.FOOTNOTE, rendered.text, spans = rendered.spans))
            return i
        }
    }
}
