package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.CELL_BREAK
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.SpanKind
import io.github.benidrissa.lectio.model.TextSpan
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

/** What the walker needs from its caller: how pictures and links are named. */
internal class WalkOptions(
    /** The name to put in [RawBlock.image] for an `img` (or SVG `image`) element, or null to skip the picture. */
    val imageFor: (Element) -> String?,
    /** The `href` to keep on a link span, or null when the link is not worth keeping (internal anchors, scripts). */
    val linkFor: (String) -> String?,
    /** The size of the file of an `img`, in bytes, when it is known without fetching it (a book that holds its pictures). */
    val bytesOf: (Element) -> Long? = { null },
)

internal class TakenRun(val text: String, val spans: List<TextSpan>, val linkChars: Int)

/**
 * The text of one block under construction: whitespace collapsed as it goes, inline formatting recorded as spans whose offsets
 * are those of the final text.
 */
internal class InlineRun {
    private val sb = StringBuilder()

    private class Open(val kind: SpanKind, val href: String?, var start: Int)

    private val open = ArrayList<Open>()
    private val done = ArrayList<TextSpan>()
    private var linkChars = 0
    var linkDepth = 0
    var lastWasBreak = false
        private set

    val length: Int get() = sb.length

    fun isBlank(): Boolean = TextUtil.isBlankText(sb)

    fun text(raw: String) {
        for (c in raw) {
            when {
                TextUtil.isInvisible(c) -> Unit
                TextUtil.isPlainSpace(c) -> {
                    if (sb.isNotEmpty()) {
                        val last = sb[sb.length - 1]
                        if (last != ' ' && last != '\n' && !TextUtil.isNoBreakSpace(last)) sb.append(' ')
                    }
                }
                TextUtil.isNoBreakSpace(c) -> if (sb.isNotEmpty()) {
                    if (sb[sb.length - 1] == ' ') sb.setLength(sb.length - 1)
                    sb.append(c)
                }
                c.isISOControl() -> Unit
                else -> {
                    sb.append(c)
                    lastWasBreak = false
                    if (linkDepth > 0) linkChars++
                }
            }
        }
    }

    fun space() {
        if (sb.isNotEmpty() && sb[sb.length - 1] != ' ' && sb[sb.length - 1] != '\n') sb.append(' ')
    }

    /** A `<br>`: a line break after a short line (verse, addresses), a plain space after a long one. */
    fun lineBreak() {
        if (sb.isEmpty()) return
        while (sb.isNotEmpty() && sb[sb.length - 1] == ' ') sb.setLength(sb.length - 1)
        if (sb.isEmpty() || sb[sb.length - 1] == '\n') return
        val lineStart = sb.lastIndexOf("\n") + 1
        if (sb.length - lineStart <= 80) sb.append('\n') else sb.append(' ')
        lastWasBreak = true
    }

    fun open(kind: SpanKind, href: String? = null) {
        open.add(Open(kind, href, sb.length))
    }

    fun close() {
        if (open.isEmpty()) return
        val o = open.removeAt(open.size - 1)
        if (sb.length > o.start) done.add(TextSpan(o.start, sb.length, o.kind, o.href))
    }

    /** The finished block, or null when it holds no text. The run starts over, with the spans still open re-opened at 0. */
    fun take(): TakenRun? {
        var end = sb.length
        while (end > 0 && (TextUtil.isPlainSpace(sb[end - 1]) || TextUtil.isNoBreakSpace(sb[end - 1]))) end--
        val text = sb.substring(0, end)
        val spans = ArrayList<TextSpan>()
        for (s in done) addSpan(spans, text, s.start, s.end, s.kind, s.href)
        for (o in open) addSpan(spans, text, o.start, end, o.kind, o.href)
        val links = linkChars
        sb.setLength(0)
        done.clear()
        for (o in open) o.start = 0
        linkChars = 0
        lastWasBreak = false
        if (TextUtil.isBlankText(text)) return null
        spans.sortWith(compareBy<TextSpan> { it.start }.thenByDescending { it.end })
        return TakenRun(text, spans, links)
    }

    private fun addSpan(out: MutableList<TextSpan>, text: String, from: Int, to: Int, kind: SpanKind, href: String?) {
        var start = from.coerceAtLeast(0)
        var end = to.coerceAtMost(text.length)
        while (start < end && (TextUtil.isPlainSpace(text[start]) || TextUtil.isNoBreakSpace(text[start]))) start++
        while (end > start && (TextUtil.isPlainSpace(text[end - 1]) || TextUtil.isNoBreakSpace(text[end - 1]))) end--
        if (start < end) out.add(TextSpan(start, end, kind, href))
    }
}

/**
 * Turns the DOM of an XHTML or HTML document into [RawBlock]s in reading order. Shared by the EPUB reader and the web page reader.
 *
 * Inline content is gathered into a run; a block-level element flushes the run (so text sitting beside blocks, or a `div` holding
 * only text, becomes a paragraph) and starts its own. Badly nested markup (an unclosed `p`, a `br` that swallowed what follows)
 * therefore still comes out in order.
 */
internal class BlockWalker(private val options: WalkOptions) {
    val blocks = ArrayList<RawBlock>()

    /** Element id (or anchor name) to the index of the block that starts there. */
    val anchors = HashMap<String, Int>()
    var textChars = 0
        private set
    var linkChars = 0
        private set

    private data class Ctx(val kind: BlockKind, val level: Int, val listDepth: Int)

    /** Reads the children of [root] (a `body`, usually). */
    fun walk(root: Element) {
        container(root, Ctx(BlockKind.PARAGRAPH, 0, 0))
    }

    /** Reads [el] itself as well as what it holds: for a block picked out of a page, whatever its tag. */
    fun walkElement(el: Element) {
        val ctx = Ctx(BlockKind.PARAGRAPH, 0, 0)
        val run = InlineRun()
        element(el, ctx, run)
        flush(run, ctx)
    }

    private fun container(el: Element, ctx: Ctx) {
        val run = InlineRun()
        children(el, ctx, run)
        flush(run, ctx)
    }

    private fun children(el: Element, ctx: Ctx, run: InlineRun) {
        for (node in el.childNodes()) {
            when (node) {
                is TextNode -> run.text(node.wholeText)
                is Element -> element(node, ctx, run)
                else -> Unit
            }
        }
    }

    private fun flush(run: InlineRun, ctx: Ctx) {
        val taken = run.take() ?: return
        textChars += taken.text.length
        linkChars += taken.linkChars
        val level = if (ctx.kind == BlockKind.HEADING || ctx.kind == BlockKind.LIST_ITEM) ctx.level else 0
        blocks.add(RawBlock(ctx.kind, taken.text, level = level, spans = taken.spans))
    }

    private fun registerAnchor(el: Element) {
        val id = el.attr("id")
        if (id.isNotEmpty()) anchors.putIfAbsent(id, blocks.size)
        if (el.normalName() == "a") {
            val name = el.attr("name")
            if (name.isNotEmpty()) anchors.putIfAbsent(name, blocks.size)
        }
    }

    private var depth = 0

    private fun element(el: Element, ctx: Ctx, run: InlineRun) {
        // Markup nested absurdly deep is cut off rather than allowed to exhaust the stack.
        if (depth >= MAX_DEPTH) return
        depth++
        try {
            visit(el, ctx, run)
        } finally {
            depth--
        }
    }

    private fun visit(el: Element, ctx: Ctx, run: InlineRun) {
        val tag = el.normalName()
        if (tag in SKIP_TAGS || isHidden(el) || isSkippedType(el)) {
            registerAnchor(el)
            return
        }
        when {
            tag == "br" -> {
                if (ctx.kind == BlockKind.HEADING) {
                    run.space()
                } else if (run.lastWasBreak && !run.isBlank()) {
                    flush(run, ctx)
                } else {
                    run.lineBreak()
                }
                // An unclosed `<br>` in sloppy markup swallows what follows: keep reading its children as siblings.
                if (el.childNodeSize() > 0) children(el, ctx, run)
            }
            tag == "hr" -> {
                flush(run, ctx)
                if (el.childNodeSize() > 0) children(el, ctx, run)
            }
            tag == "wbr" -> Unit
            tag == "img" -> image(el, ctx, run)
            tag == "svg" -> svg(el, ctx, run)
            tag == "math" -> math(el, ctx, run)
            tag == "table" -> table(el, ctx, run)
            tag == "pre" -> pre(el, ctx, run)
            tag in BLOCK_TAGS -> block(el, tag, ctx, run)
            else -> inline(el, tag, ctx, run)
        }
    }

    private fun block(el: Element, tag: String, ctx: Ctx, run: InlineRun) {
        flush(run, ctx)
        registerAnchor(el)
        container(el, childContext(el, tag, ctx))
    }

    private fun childContext(el: Element, tag: String, ctx: Ctx): Ctx {
        val footnote = ctx.kind != BlockKind.HEADING && (tag == "aside" || hasType(el, FOOTNOTE_TYPES))
        return when {
            tag.length == 2 && tag[0] == 'h' && tag[1] in '1'..'6' -> Ctx(BlockKind.HEADING, tag[1] - '0', ctx.listDepth)
            tag == "ul" || tag == "ol" || tag == "menu" || tag == "dir" || tag == "dl" ->
                Ctx(if (footnote) BlockKind.FOOTNOTE else ctx.kind, ctx.level, ctx.listDepth + 1)
            tag == "li" || tag == "dt" ->
                when {
                    footnote || ctx.kind == BlockKind.FOOTNOTE -> Ctx(BlockKind.FOOTNOTE, 0, ctx.listDepth)
                    ctx.kind == BlockKind.HEADING || ctx.kind == BlockKind.CAPTION -> ctx
                    else -> Ctx(BlockKind.LIST_ITEM, (ctx.listDepth - 1).coerceAtLeast(0), ctx.listDepth)
                }
            tag == "dd" ->
                when {
                    footnote || ctx.kind == BlockKind.FOOTNOTE -> Ctx(BlockKind.FOOTNOTE, 0, ctx.listDepth)
                    ctx.kind == BlockKind.HEADING || ctx.kind == BlockKind.CAPTION -> ctx
                    else -> Ctx(BlockKind.LIST_ITEM, ctx.listDepth.coerceAtLeast(0), ctx.listDepth)
                }
            tag == "blockquote" ->
                if (footnote) Ctx(BlockKind.FOOTNOTE, 0, ctx.listDepth)
                else if (ctx.kind == BlockKind.PARAGRAPH || ctx.kind == BlockKind.LIST_ITEM || ctx.kind == BlockKind.QUOTE) Ctx(BlockKind.QUOTE, 0, ctx.listDepth)
                else ctx
            tag == "figcaption" || tag == "caption" -> if (footnote) Ctx(BlockKind.FOOTNOTE, 0, ctx.listDepth) else Ctx(BlockKind.CAPTION, 0, ctx.listDepth)
            footnote -> Ctx(BlockKind.FOOTNOTE, 0, ctx.listDepth)
            else -> ctx
        }
    }

    private fun inline(el: Element, tag: String, ctx: Ctx, run: InlineRun) {
        registerAnchor(el)
        val isLink = tag == "a" && el.hasAttr("href")
        if (tag == "a" && ctx.kind == BlockKind.FOOTNOTE && isBacklink(el)) return
        var kind: SpanKind? = null
        var href: String? = null
        when {
            tag == "a" && hasType(el, NOTEREF_TYPES) -> kind = SpanKind.SUPERSCRIPT
            tag == "a" -> {
                href = if (isLink) options.linkFor(el.attr("href")) else null
                if (href != null) kind = SpanKind.LINK
            }
            else -> kind = spanKindOf(el, tag)
        }
        if (kind != null) run.open(kind, href)
        if (isLink) run.linkDepth++
        children(el, ctx, run)
        if (isLink) run.linkDepth--
        if (kind != null) run.close()
    }

    private fun spanKindOf(el: Element, tag: String): SpanKind? =
        when (tag) {
            "b", "strong" -> SpanKind.BOLD
            "i", "em", "cite", "dfn", "var" -> SpanKind.ITALIC
            "sup" -> SpanKind.SUPERSCRIPT
            "sub" -> SpanKind.SUBSCRIPT
            "code", "kbd", "samp", "tt" -> SpanKind.CODE
            "span", "font", "u", "small", "mark", "abbr", "q", "time", "label", "bdi", "bdo", "data", "s", "strike", "del", "ins" -> styleKind(el)
            else -> null
        }

    private fun styleKind(el: Element): SpanKind? {
        val style = el.attr("style")
        if (style.isEmpty()) return null
        val s = style.lowercase().replace(" ", "")
        return when {
            "font-weight:bold" in s || "font-weight:700" in s || "font-weight:800" in s || "font-weight:900" in s -> SpanKind.BOLD
            "font-style:italic" in s || "font-style:oblique" in s -> SpanKind.ITALIC
            else -> null
        }
    }

    private fun isBacklink(el: Element): Boolean {
        if (hasType(el, BACKLINK_TYPES)) return true
        // Variation selectors (text or emoji presentation of the arrow) are invisible and not part of the label.
        val label = TextUtil.collapse(el.text()).filter { it.code != 0xFE0E && it.code != 0xFE0F }
        return label in BACKLINK_LABELS
    }

    // --- pictures, formulas, tables, code ---

    private fun image(el: Element, ctx: Ctx, run: InlineRun) {
        val alt = altOf(el.attr("alt"))
        val formula = FORMULA_IMAGE_CLASS.containsMatchIn(el.attr("class").lowercase())
        // A formula kept as a picture with no words to stand for it is shown as the picture it is: left out, the sentence would
        // read "the value of is positive" and the equation between two paragraphs would vanish.
        if (isSmallImage(el) && !(formula && alt.isEmpty())) {
            // A drop-cap, a glyph or an inline formula picture: its alternative text belongs to the sentence.
            if (alt.isNotEmpty() && ctx.kind != BlockKind.HEADING) run.text(alt)
            return
        }
        // A picture set in a title beside its words (an arrow, a pictogram) is an ornament of the title, not a figure: known by
        // its file, a few hundred bytes. An illustration set in a title is a picture like any other.
        if (ctx.kind == BlockKind.HEADING && !formula && titleHasWords(el) && (options.bytesOf(el) ?: Long.MAX_VALUE) <= ORNAMENT_BYTES) return
        flush(run, ctx)
        registerAnchor(el)
        val name = options.imageFor(el) ?: return
        blocks.add(RawBlock(BlockKind.IMAGE, alt, image = name))
    }

    /**
     * The words that stand for a picture, when someone wrote some. "image", "Figure", "Images": what a tool puts there when nobody
     * described the picture says nothing, and is not text of the book.
     */
    private fun altOf(raw: String): String {
        val alt = TextUtil.collapse(raw)
        return if (TextUtil.fold(alt).trim('.', ' ', ':') in GENERIC_ALT) "" else alt
    }

    /** True when the title [el] stands in has words of its own besides the picture. */
    private fun titleHasWords(el: Element): Boolean {
        var p = el.parent()
        while (p != null) {
            val tag = p.normalName()
            if (tag.length == 2 && tag[0] == 'h' && tag[1] in '1'..'6') return !TextUtil.isBlankText(p.text())
            p = p.parent()
        }
        return false
    }

    private fun svg(el: Element, ctx: Ctx, run: InlineRun) {
        var flushed = false
        for (candidate in el.allElements) {
            if (candidate.normalName().substringAfter(':') != "image") continue
            if (!flushed) {
                flush(run, ctx)
                flushed = true
            }
            val name = options.imageFor(candidate) ?: continue
            val alt = altOf(candidate.attr("alt").ifEmpty { el.attr("aria-label") })
            blocks.add(RawBlock(BlockKind.IMAGE, alt, image = name))
        }
        registerAnchor(el)
    }

    private fun isSmallImage(el: Element): Boolean {
        val w = dimension(el.attr("width"))
        val h = dimension(el.attr("height"))
        if ((w != null && w <= 48) || (h != null && h <= 48)) return true
        val cls = el.attr("class").lowercase()
        return INLINE_IMAGE_CLASS.containsMatchIn(cls)
    }

    private fun dimension(value: String): Int? {
        if (value.isBlank() || value.contains('%')) return null
        return Regex("""^\s*(\d+)""").find(value)?.groupValues?.get(1)?.toIntOrNull()
    }

    private fun math(el: Element, ctx: Ctx, run: InlineRun) {
        val text = mathText(el)
        if (text.isEmpty()) return
        val display = el.attr("display").equals("block", ignoreCase = true) || (run.isBlank() && standsAlone(el))
        if (display) {
            flush(run, ctx)
            registerAnchor(el)
            blocks.add(RawBlock(BlockKind.FORMULA, text))
        } else {
            run.text(text)
        }
    }

    /** True when nothing with text follows [el] before the next block: a formula alone on its line is displayed, not part of a sentence. */
    private fun standsAlone(el: Element): Boolean {
        var node = el.nextSibling()
        while (node != null) {
            if (node is TextNode) {
                if (!node.isBlank) return false
            } else if (node is Element) {
                if (node.normalName() in BLOCK_TAGS) return true
                if (node.normalName() != "br" && !TextUtil.isBlankText(node.text())) return false
            }
            node = node.nextSibling()
        }
        return true
    }

    private fun mathText(el: Element): String {
        val alt = TextUtil.collapse(el.attr("alttext"))
        if (alt.isNotEmpty()) return alt
        val sb = StringBuilder()
        collectMath(el, sb)
        return TextUtil.collapse(sb.toString())
    }

    private fun collectMath(el: Element, sb: StringBuilder) {
        for (node in el.childNodes()) {
            when (node) {
                is TextNode -> sb.append(node.wholeText)
                is Element -> {
                    val name = node.normalName()
                    if (name == "annotation" || name == "annotation-xml") continue
                    collectMath(node, sb)
                }
                else -> Unit
            }
        }
    }

    private fun pre(el: Element, ctx: Ctx, run: InlineRun) {
        flush(run, ctx)
        registerAnchor(el)
        val sb = StringBuilder()
        collectPre(el, sb)
        val lines = sb.toString().replace("\r\n", "\n").replace('\r', '\n').split('\n').map { it.trimEnd() }
        val text = lines.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }.joinToString("\n")
        if (text.isBlank()) return
        blocks.add(RawBlock(if (ctx.kind == BlockKind.FOOTNOTE) BlockKind.FOOTNOTE else BlockKind.CODE, text))
    }

    private fun collectPre(el: Element, sb: StringBuilder) {
        for (node in el.childNodes()) {
            when (node) {
                is TextNode -> sb.append(node.wholeText)
                is Element -> if (node.normalName() == "br") sb.append('\n') else if (node.normalName() !in SKIP_TAGS) collectPre(node, sb)
                else -> Unit
            }
        }
    }

    private fun table(el: Element, ctx: Ctx, run: InlineRun) {
        flush(run, ctx)
        registerAnchor(el)
        if (!isDataTable(el)) {
            // Layout tables (a page laid out in cells) are walked like any container.
            container(el, ctx)
            return
        }
        val caption = el.children().firstOrNull { it.normalName() == "caption" }
        if (caption != null) {
            val text = TextUtil.collapse(caption.text())
            if (text.isNotEmpty()) blocks.add(RawBlock(BlockKind.CAPTION, text))
        }
        val grid = tableGrid(el)
        if (grid != null) blocks.add(RawBlock(BlockKind.TABLE, grid.text, level = grid.headerRows))
        // The pictures of its cells (a curve beside its row, a diagram in a cell) cannot stand in a table of text: they follow
        // it, in their order. Not the small mark repeated down a column (a rating drawn as dots): that is the table's own print.
        val pictures = el.getElementsByTag("img").filter { nearestTable(it) === el && !isSmallImage(it) }
        if (pictures.isEmpty()) return
        val uses = pictures.groupingBy { it.attr("src") }.eachCount()
        var kept = 0
        for (picture in pictures) {
            if ((uses[picture.attr("src")] ?: 0) > MAX_SAME_PICTURE || kept >= MAX_TABLE_PICTURES) continue
            val name = options.imageFor(picture) ?: continue
            blocks.add(RawBlock(BlockKind.IMAGE, altOf(picture.attr("alt")), image = name))
            kept++
        }
    }

    /** A table as the model holds it: the text of its rows and cells, and how many rows at the top name the columns. */
    private class Grid(val text: String, val headerRows: Int)

    /** One row of the grid under construction: its cells, and what says it is a header. */
    private class GridRow(val cells: Array<String?>, val inHead: Boolean, val allTh: Boolean, val allBold: Boolean)

    /**
     * Lays the cells of a table on a rectangular grid. A cell goes to the first free column of its row; a merged cell keeps its text
     * in its top left corner and leaves the rest of its area empty. Spans that are not numbers, or that run beyond their group of rows, are cut.
     */
    private fun tableGrid(table: Element): Grid? {
        val rows = rowsOf(table)
        val n = rows.size
        if (n == 0) return null
        if (n > MAX_TABLE_ROWS || rows.any { cellsOf(it).size > MAX_TABLE_COLUMNS }) {
            // A table of thousands of rows, or wider than the grid, is laid out without its merged cells: nothing of it is cut,
            // and the grid would cost more memory than it is worth.
            val lines = rows.map { row -> cellsOf(row).joinToString("\t") { TextUtil.collapse(it.text()) } }.filter { line -> line.any { it != '\t' && !TextUtil.isBlankText(it.toString()) } }
            return if (lines.isEmpty()) null else Grid(lines.joinToString("\n"), 0)
        }
        val cells = Array(n) { arrayOfNulls<String>(MAX_TABLE_COLUMNS) }
        val th = Array(n) { BooleanArray(MAX_TABLE_COLUMNS) }
        val bold = Array(n) { BooleanArray(MAX_TABLE_COLUMNS) }
        val filled = Array(n) { BooleanArray(MAX_TABLE_COLUMNS) }
        for ((r, row) in rows.withIndex()) {
            var col = 0
            // A cell spans rows of its own group only (the head, one body, the foot): a span of the head stops where the body starts.
            val group = row.parent()
            var remaining = 1
            while (r + remaining < n && rows[r + remaining].parent() === group) remaining++
            for (cell in cellsOf(row)) {
                while (col < MAX_TABLE_COLUMNS && cells[r][col] != null) col++
                if (col >= MAX_TABLE_COLUMNS) break
                val colspan = minOf(spanOf(cell, "colspan", 1), MAX_TABLE_COLUMNS - col)
                val rowspan = spanOf(cell, "rowspan", remaining).coerceAtMost(remaining)
                val text = cellLines(cell).joinToString(CELL_BREAK.toString())
                for (rr in r until r + rowspan) {
                    for (cc in col until col + colspan) {
                        // A cell never takes a place another one has taken: the first to claim it keeps it.
                        if (cells[rr][cc] != null) continue
                        cells[rr][cc] = ""
                    }
                }
                cells[r][col] = text
                filled[r][col] = text.isNotEmpty()
                th[r][col] = cell.normalName() == "th"
                bold[r][col] = text.isNotEmpty() && isWhollyBold(cell)
                col += colspan
            }
        }
        val kept = (0 until n).filter { r -> (0 until MAX_TABLE_COLUMNS).any { filled[r][it] } }
        if (kept.isEmpty()) return null
        val width = (0 until MAX_TABLE_COLUMNS).lastOrNull { c -> kept.any { filled[it][c] } }?.plus(1) ?: return null
        val gridRows =
            kept.map { r ->
                val used = (0 until width).filter { filled[r][it] }
                GridRow(
                    Array(width) { cells[r][it] ?: "" },
                    inHead = rows[r].parent()?.normalName() == "thead",
                    allTh = used.all { th[r][it] },
                    allBold = used.all { bold[r][it] },
                )
            }
        val text = gridRows.joinToString("\n") { it.cells.joinToString("\t") }
        return Grid(text, headerRowsOf(gridRows))
    }

    /** How many rows at the top name the columns, or -1 when nothing says so; never every row of the table. */
    private fun headerRowsOf(rows: List<GridRow>): Int {
        var count = rows.takeWhile { it.inHead }.size
        if (count == 0) count = rows.takeWhile { it.allTh }.size
        if (count == 0 && rows.first().allBold) count = 1
        count = minOf(count, rows.size - 1)
        return if (count >= 1) count else -1
    }

    private fun spanOf(cell: Element, name: String, whenZero: Int): Int {
        val value = cell.attr(name).trim().toIntOrNull() ?: return 1
        return if (value == 0) whenZero.takeIf { name == "rowspan" } ?: 1 else if (value < 0) 1 else value
    }

    /** Every piece of text of the cell sits inside a bold element of that cell. */
    private fun isWhollyBold(cell: Element): Boolean {
        fun check(node: org.jsoup.nodes.Node, inBold: Boolean): Boolean {
            return when (node) {
                is TextNode -> inBold || TextUtil.isBlankText(node.wholeText)
                is Element ->
                    node.normalName() in SKIP_TAGS ||
                        node.childNodes().all { check(it, inBold || node.normalName() == "b" || node.normalName() == "strong") }
                else -> true
            }
        }
        return cell.childNodes().all { check(it, false) }
    }

    /** The lines of a cell: a line break or a block part them; empty lines are dropped and a list item of a bulleted list starts with a bullet. */
    private fun cellLines(cell: Element): List<String> {
        val lines = ArrayList<String>()
        val line = StringBuilder()

        fun endLine() {
            val text = TextUtil.collapse(line.toString())
            if (text.isNotEmpty()) lines.add(text)
            line.setLength(0)
        }

        fun walk(node: org.jsoup.nodes.Node, depth: Int) {
            if (depth >= MAX_DEPTH) return
            when (node) {
                is TextNode -> line.append(node.wholeText)
                is Element -> {
                    val tag = node.normalName()
                    when {
                        tag in SKIP_TAGS || isHidden(node) -> Unit
                        tag == "br" -> endLine()
                        // Its cells are parted by a space: the text of two neighbouring cells would otherwise run together. Each of
                        // its own cells is read like this one, with the tables it holds in turn: nothing is taken twice.
                        tag == "table" -> {
                            line.append(' ')
                            for (inner in node.select("td, th")) {
                                if (nearestTable(inner) !== node || hiddenUnder(inner, node)) continue
                                inner.childNodes().forEach { walk(it, depth + 1) }
                                line.append(' ')
                            }
                        }
                        tag in CELL_LINE_BLOCKS -> {
                            endLine()
                            if (tag == "li" && node.parent()?.normalName() == "ul") line.append("\u2022 ")
                            node.childNodes().forEach { walk(it, depth + 1) }
                            endLine()
                        }
                        else -> node.childNodes().forEach { walk(it, depth + 1) }
                    }
                }
                else -> Unit
            }
        }
        cell.childNodes().forEach { walk(it, 0) }
        endLine()
        // A bullet with nothing after it is no line.
        return lines.filter { it != "\u2022" }
    }

    /** The element, or one of those that hold it below [top], is hidden. */
    private fun hiddenUnder(el: Element, top: Element): Boolean {
        var p: Element? = el
        while (p != null && p !== top) {
            if (isHidden(p)) return true
            p = p.parent()
        }
        return false
    }

    private fun rowsOf(table: Element): List<Element> = table.getElementsByTag("tr").filter { nearestTable(it) === table }

    private fun cellsOf(row: Element): List<Element> = row.children().filter { it.normalName() == "td" || it.normalName() == "th" }

    private fun nearestTable(el: Element): Element? {
        var p = el.parent()
        while (p != null) {
            if (p.normalName() == "table") return p
            p = p.parent()
        }
        return null
    }

    private fun isDataTable(table: Element): Boolean {
        val rows = rowsOf(table)
        if (rows.isEmpty()) return false
        val cells = rows.flatMap { cellsOf(it) }
        if (cells.size < 2) return false
        if (rows.maxOf { cellsOf(it).size } < 2) return false
        for (cell in cells) {
            val blocky = cell.getAllElements().any { it !== cell && it.normalName() in CELL_BLOCKS }
            if (blocky && cell.text().length > 160) return false
        }
        if (rows.size == 1 && cells.all { it.text().length > 120 }) return false
        return true
    }

    companion object {
        private const val MAX_DEPTH = 250
        private val SKIP_TAGS =
            setOf(
                "script", "style", "head", "title", "meta", "link", "noscript", "template", "iframe", "object", "embed", "canvas", "audio", "video", "source",
                "track", "map", "area", "rt", "rp", "input", "select", "option", "textarea", "button", "dialog", "base", "param", "datalist", "optgroup",
                "annotation", "annotation-xml", "nav", "colgroup", "col",
            )
        private val BLOCK_TAGS =
            setOf(
                "p", "div", "section", "article", "main", "header", "footer", "aside", "blockquote", "ul", "ol", "li", "dl", "dt", "dd", "figure", "figcaption",
                "address", "details", "summary", "hgroup", "fieldset", "legend", "form", "body", "html", "center", "menu", "dir", "caption", "thead", "tbody",
                "tfoot", "tr", "td", "th", "h1", "h2", "h3", "h4", "h5", "h6", "nav", "noframes", "frameset", "frame", "dialog",
            )
        private val CELL_LINE_BLOCKS =
            setOf("p", "div", "li", "ul", "ol", "dl", "dt", "dd", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "pre", "section", "article", "figure", "figcaption", "address")

        /** The widest table taken in; what lies beyond is cut. Past [MAX_TABLE_ROWS] rows, merged cells are not laid out. */
        private const val MAX_TABLE_COLUMNS = 64
        private const val MAX_TABLE_ROWS = 4000
        private val CELL_BLOCKS = setOf("p", "div", "ul", "ol", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "table", "pre")
        private val FOOTNOTE_TYPES = setOf("footnote", "endnote", "rearnote", "footnotes", "endnotes", "rearnotes", "note", "doc-footnote", "doc-endnote", "doc-footnotes", "doc-endnotes")
        private val NOTEREF_TYPES = setOf("noteref", "doc-noteref")
        private val BACKLINK_TYPES = setOf("backlink", "doc-backlink")
        private val SKIPPED_TYPES = setOf("toc", "landmarks", "page-list", "doc-toc", "doc-pagelist", "pagebreak", "doc-pagebreak", "lot", "loi", "lov", "navigation")
        private val BACKLINK_LABELS = setOf("↩", "⏎", "↑", "^", "↵", "↖", "Retour", "retour", "Back", "back", "Return", "[retour]", "[back]")
        private val INLINE_IMAGE_CLASS = Regex("""(^|[\s_-])(inline|emoji|icon|glyph|math|formula|equation|symbol|dropcap|drop-cap|smiley|char)([\s_-]|$)""")

        /** The file of an ornament weighs no more than this: an arrow, a bullet, a small pictogram. */
        private const val ORNAMENT_BYTES = 4096L

        /** The class of a picture that holds a formula. */
        private val FORMULA_IMAGE_CLASS = Regex("""(^|[\s_-])(math|formula|equation)([\s_-]|$)""")

        /** What stands for a picture when nobody described it. */
        private val GENERIC_ALT = setOf("image", "images", "img", "figure", "fig", "picture", "pic", "photo", "graphic", "illustration", "logo", "icon", "icone", "untitled")

        /** A picture printed more often than this in one table is a mark of the table; the most pictures taken out of one table. */
        private const val MAX_SAME_PICTURE = 2
        private const val MAX_TABLE_PICTURES = 24

        private fun types(el: Element): Set<String> {
            val raw = (el.attr("epub:type") + " " + el.attr("role")).trim().lowercase()
            if (raw.isEmpty()) return emptySet()
            return raw.split(Regex("\\s+")).toSet()
        }

        private fun hasType(el: Element, wanted: Set<String>): Boolean {
            if (!el.hasAttr("epub:type") && !el.hasAttr("role")) return false
            return types(el).any { it in wanted }
        }

        private fun isSkippedType(el: Element): Boolean = hasType(el, SKIPPED_TYPES)

        private fun isHidden(el: Element): Boolean {
            if (el.hasAttr("hidden")) return true
            val style = el.attr("style")
            if (style.isEmpty()) return false
            val s = style.lowercase().replace(" ", "")
            return "display:none" in s || "visibility:hidden" in s
        }
    }
}
