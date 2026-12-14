package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.CLIP_MARK
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportWarning
import io.github.benidrissa.lectio.model.PageClip
import io.github.benidrissa.lectio.model.ParsedDocument
import io.github.benidrissa.lectio.model.PdfOutlineEntry
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.SpanKind
import io.github.benidrissa.lectio.model.TextSpan
import io.github.benidrissa.lectio.text.Lang
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Turns the positioned lines of a PDF into blocks: headings (from the PDF's own outline when it has one, else from size, weight,
 * numbering and capitals), paragraphs, captions, footnotes, references, formulas and tables, in reading order.
 *
 * Every pass over the lines is linear or n log n: a 1 400-page textbook is some 80 000 lines.
 */
internal class PdfStructurer(
    private val pagesIn: List<PdfPage>,
    private val titleIn: String?,
    private val authorIn: String?,
    private val outline: List<PdfOutlineEntry>,
) {
    private enum class HeadKind { SIZE, NUMBER, CHAPTER, BOLD, CAPS, NAME, OUTLINE, TITLE }

    private class Head(val kind: HeadKind, val depth: Int)

    /** A block under construction; headings keep what is needed to give them a level once all of them are known. */
    private class PBlock(
        var kind: BlockKind,
        var text: String,
        val page: Int,
        var level: Int = 0,
        val head: Head? = null,
        val size: Float = 0f,
        val bold: Boolean = false,
        val synthetic: Boolean = false,
        /** A line of text that is all one name in the listing font (the term of a list of definitions): shown in the code style. */
        val code: Boolean = false,
        /** The pieces of the page shown in the text, one for each [TextUtil.CLIP] of it. */
        val clips: List<PageClip> = emptyList(),
        /** For a picture: the piece of the page that is the figure. */
        val figure: PageClip? = null,
    )

    private class Para(val kind: BlockKind, val first: Ln, val streamId: Int, val page: Int) {
        val sb = StringBuilder()
        var count = 0
        var last: Ln = first
        var contX: Float = first.x
        var lastShort = false
        var size: Float = first.size

        /** For a listing set in a fixed-width font: its lines as they stand on the page, to give back indentation and blank lines. */
        val code = ArrayList<CodeLine>()

        /** The pieces of the page shown in the lines read so far, in order. */
        val clips = ArrayList<PageClip>()

        /** The bottom of a figure that was met while a sentence of this paragraph was still open: the sentence may go on under it. */
        var floated = Float.NaN
    }

    /** One line of a listing. [left] is the left edge of the running text around it, or NaN when its page has none to measure from. */
    private class CodeLine(val ln: Ln, val left: Float)

    /** Where the text of a stream sits: its usual left edge, the leftmost edge (where hanging-indent entries start) and its right edge. */
    private class Geo(val left: Float, val right: Float, val margin: Float = left) {
        val width: Float get() = max(1f, right - left)
    }

    private lateinit var stats: PdfStats
    private lateinit var dehyphenator: Dehyphenator
    private val outlineLevels = IdentityHashMap<Ln, Int>()
    private var maxOutlineLevel = 0
    private var minOutlineLevel = 6
    private var titleSize = 0f
    private var titlePage = -1
    private var outlineMode = false
    private val outlineMisses = HashMap<Int, MutableList<PdfOutlineEntry>>()

    private val out = ArrayList<PBlock>()
    private val deferred = ArrayList<PBlock>()
    private var mainPara: Para? = null
    private var sidePara: Para? = null
    private var inReferences = false
    private var termList = false
    private var referencesSize = 0f
    private var formulaCount = 0
    private var tableCount = 0
    private var allPages: List<Pg> = emptyList()
    private var marginByParity: FloatArray? = null

    fun run(): ParsedDocument {
        val pages = PdfLayout.prepare(pagesIn)
        allPages = pages
        if (pages.all { it.lines.isEmpty() }) TextUtil.fail(ImportError.EMPTY_DOCUMENT, "Ce PDF ne contient pas de texte")
        val titleIndex = HashMap<Int, MutableList<String>>()
        for (entry in outline) {
            val key = PdfLayout.titleKey(entry.title)
            if (key.length >= 4) titleIndex.getOrPut(entry.page) { ArrayList() }.add(key)
        }
        PdfLayout.dropRunning(pages, titleIndex)
        stats = PdfLayout.stats(pages)
        PdfLayout.build(pages, stats)
        if (pages.all { p -> p.streams.all { s -> s.lines.isEmpty() } }) TextUtil.fail(ImportError.EMPTY_DOCUMENT, "Ce PDF ne contient pas de texte")
        dehyphenator = Dehyphenator(
            pages.asSequence().flatMap { it.lines.asSequence() }.filter { !it.dropped }.map { it.text }.asIterable(),
        )
        if (outline.isNotEmpty()) matchOutline(pages)

        findTitleSize(pages)
        for (pg in pages) {
            for (entry in outlineMisses[pg.idx].orEmpty()) {
                closeMain()
                out.add(PBlock(BlockKind.HEADING, TextUtil.collapse(entry.title), pg.number, entry.level.coerceIn(1, 6), Head(HeadKind.OUTLINE, 0)))
            }
            if (pg.listing != Listing.NONE) {
                emitListing(pg)
            } else {
                for (stream in pg.streams) processStream(pg, stream)
                closeSide()
            }
        }
        closeMain()
        closeSide()
        flushDeferred()

        assignLevels()
        val blocks = cleanUp()
        if (blocks.none { it.kind != BlockKind.IMAGE && it.text.isNotBlank() }) TextUtil.fail(ImportError.EMPTY_DOCUMENT, "Ce PDF ne contient pas de texte")

        val warnings = HashSet<ImportWarning>()
        if (pages.any { it.complex } || tableCount > 0 || formulaCount >= 6) warnings.add(ImportWarning.COMPLEX_LAYOUT)

        val title = chooseTitle(pages)
        val sample = blocks.filter { it.kind == BlockKind.PARAGRAPH }.take(200).joinToString(" ") { it.text }.take(20_000)
        return ParsedDocument(
            title = title,
            author = authorIn?.let { TextUtil.collapse(it) }?.takeIf { it.isNotEmpty() },
            language = Lang.detect(sample).takeIf { it != "und" },
            format = DocFormat.PDF,
            blocks =
                blocks.map {
                    val marked = markClips(it)
                    RawBlock(
                        it.kind,
                        marked.first,
                        level = if (it.kind == BlockKind.HEADING || it.kind == BlockKind.LIST_ITEM) it.level else 0,
                        spans = (if (it.code) listOf(TextSpan(0, marked.first.length, SpanKind.CODE)) else emptyList()) + marked.second,
                        page = it.page,
                        clip = it.figure,
                    )
                },
            cover = null,
            pageCount = pagesIn.size,
            warnings = warnings,
        )
    }

    /**
     * The text of [block] as it is stored, each place of a clip written as [CLIP_MARK], with one span for each. When the places and
     * the clips no longer agree (a rule cut the text, two lines were joined some other way), the places are taken out and no clip
     * is kept: the text is then what it was before formulas were looked for.
     */
    private fun markClips(block: PBlock): Pair<String, List<TextSpan>> {
        val text = block.text
        if (text.indexOf(TextUtil.CLIP) < 0) return text to emptyList()
        val places = text.count { it == TextUtil.CLIP }
        if (places != block.clips.size || block.kind == BlockKind.TABLE || block.kind == BlockKind.CODE) return TextUtil.stripClips(text) to emptyList()
        val sb = StringBuilder(text.length + places * CLIP_MARK.length)
        val spans = ArrayList<TextSpan>(places)
        for (c in text) {
            if (c == TextUtil.CLIP) {
                spans.add(TextSpan(sb.length, sb.length + CLIP_MARK.length, SpanKind.CLIP, clip = block.clips[spans.size]))
                sb.append(CLIP_MARK)
            } else {
                sb.append(c)
            }
        }
        return sb.toString() to spans
    }

    // --- outline ---

    private fun matchOutline(pages: List<Pg>) {
        val byNumber = HashMap<Int, Pg>()
        for (pg in pages) byNumber.putIfAbsent(pg.number, pg)
        val used = IdentityHashMap<Ln, Boolean>()
        val pageLines = HashMap<Int, List<Ln>>()
        for (entry in outline) {
            val pg = byNumber[entry.page] ?: continue
            val title = TextUtil.collapse(entry.title)
            if (title.isEmpty()) continue
            val level = entry.level.coerceIn(1, 6)
            outlineMode = true
            maxOutlineLevel = max(maxOutlineLevel, level)
            minOutlineLevel = min(minOutlineLevel, level)
            val lines = pageLines.getOrPut(pg.idx) { pg.streams.flatMap { s -> s.lines }.filter { !it.isTable && !it.dropped && it.figure == null } }
            val target = TextUtil.fold(title)
            val bare = stripNumber(target)
            var found: Ln? = null
            var best = Float.MAX_VALUE
            for (l in lines) {
                if (used.containsKey(l)) continue
                val f = TextUtil.fold(l.text)
                if (f == target || (bare.length >= 3 && stripNumber(f) == bare)) {
                    val top = entry.top
                    val distance = if (top != null) abs(l.y - top) else l.y
                    if (distance < best) {
                        best = distance
                        found = l
                    }
                }
            }
            if (found == null) found = matchTwoLines(pg, lines, used, target, bare, level)
            if (found == null) {
                // A heading-looking line that contains the title (or that the title contains): "CHAPITRE 3 Cellules" for "Cellules".
                for (l in lines) {
                    if (used.containsKey(l) || l.words > 14 || l.text.length > 120) continue
                    val styled = l.size > stats.bodySize + 1.1f || l.bold || PdfRules.isAllCaps(l.text)
                    if (!styled) continue
                    val f = TextUtil.fold(l.text)
                    if (f.length >= 4 && target.length >= 4 && (target.contains(f) && f.length * 10 >= target.length * 5 || f.contains(target) && target.length * 10 >= f.length * 5)) {
                        found = l
                        break
                    }
                }
            }
            if (found != null) {
                used[found] = true
                outlineLevels[found] = level
            } else {
                outlineMisses.getOrPut(pg.idx) { ArrayList() }.add(entry)
            }
        }
    }

    private fun matchTwoLines(pg: Pg, lines: List<Ln>, used: IdentityHashMap<Ln, Boolean>, target: String, bare: String, level: Int): Ln? {
        for (i in 0 until lines.size - 1) {
            val a = lines[i]
            val b = lines[i + 1]
            if (used.containsKey(a) || used.containsKey(b) || a.words > 12 || b.words > 12) continue
            // A chapter number set larger than its title is still one heading.
            if (abs(a.size - b.size) > max(1.1f, 0.4f * max(a.size, b.size))) continue
            val joined = TextUtil.fold(a.text + " " + b.text)
            if (joined == target || (bare.length >= 3 && stripNumber(joined) == bare)) {
                // The two lines become one heading: the second is folded into the first.
                a.text = a.text + " " + b.text
                a.clips = a.clips + b.clips
                b.dropped = true
                used[b] = true
                return a
            }
        }
        return null
    }

    private val leadingNumber = Regex("^(?:[0-9ivxlc]+ )+")
    private val BULLET_GLYPHS = "•◦▪▫‣●○■□·"
    private val RUN_IN = Regex("[.:]\\s+\\p{Lu}")

    private fun stripNumber(folded: String): String = leadingNumber.replace(folded, "").trim()

    // --- one stream of lines ---

    private fun geometry(linesIn: List<Ln>): Geo {
        // Listings have edges of their own (they are indented, and their lines are short): the text around them gives the geometry.
        val lines = linesIn.filter { !it.mono && it.figure == null }.ifEmpty { linesIn }
        val body = lines.filter { stats.isBody(it.size) && !it.isTable }
        if (body.isEmpty()) {
            val all = lines.filter { !it.isTable }
            if (all.isEmpty()) return Geo(0f, 1f)
            return Geo(all.minOf { it.x }, all.maxOf { it.right })
        }
        val counts = HashMap<Int, Int>()
        for (l in body) {
            val key = l.x.roundToInt()
            counts[key] = (counts[key] ?: 0) + 1
        }
        val left = counts.entries.maxWithOrNull(compareBy<Map.Entry<Int, Int>> { it.value }.thenBy { -it.key })?.key?.toFloat() ?: body.minOf { it.x }
        val rights = body.map { it.right }.sorted()
        val right = rights[(rights.size * 0.9f).toInt().coerceAtMost(rights.size - 1)]
        val lefts = body.map { it.x }.sorted()
        val margin = lefts[(lefts.size * 0.05f).toInt().coerceAtMost(lefts.size - 1)]
        return Geo(left, max(right, left + 10f), minOf(margin, left))
    }

    private fun processStream(pg: Pg, stream: Stream) {
        val lines = stream.lines
        if (lines.isEmpty()) return
        val geo = geometry(lines)
        val side = stream.side
        val codeLeft = if (lines.any { it.mono }) codeReference(pg, stream, geo) else Float.NaN
        var i = 0
        while (i < lines.size) {
            val l = lines[i]
            if (l.dropped) {
                i++
                continue
            }
            val prev = if (i > 0) lines[i - 1] else null
            if (l.figure != null) {
                emitFigure(l, stream)
                i++
                continue
            }
            if (l.captionOnly) {
                emitCaption(l, stream)
                i++
                continue
            }
            if (l.apart) {
                // Pieces of a scanned page set side by side (the items of an exercise, the steps of a calculation): a block of
                // their own, as the page prints them.
                closeMain()
                out.add(PBlock(BlockKind.PARAGRAPH, l.text, l.pageNo, size = l.size, clips = l.clips))
                i++
                continue
            }
            if (l.isTable) {
                tableCount++
                val table = PBlock(BlockKind.TABLE, l.tableText.orEmpty(), l.pageNo, figure = l.tableClip)
                // A table found from its grid floats on its page as a figure does: set in the middle of a sentence (at the head of
                // the page where the sentence goes on), it comes after that sentence.
                val open = mainPara
                val midSentence =
                    l.tableClip != null && open != null && !inReferences && (open.kind == BlockKind.PARAGRAPH || open.kind == BlockKind.LIST_ITEM) && open.count >= 1 &&
                        !TextUtil.endsWithTerminal(open.last.text) && open.last.words >= 4
                if (open != null && midSentence) {
                    deferred.add(table)
                    open.floated = l.bottom
                } else {
                    closeMain()
                    out.add(table)
                }
                i++
                continue
            }
            if (l.footnote) {
                addFootnoteLine(l, stream)
                i++
                continue
            }
            if (side) {
                addSideLine(l, stream, geo)
                i++
                continue
            }
            val outlineLevel = outlineLevels[l]
            if (outlineLevel != null) {
                i = emitHeading(lines, i, Head(HeadKind.OUTLINE, 0), outlineLevel)
                continue
            }
            if (l.mono && isListingLine(l, geo, stream)) {
                if (isTerm(l, nextLine(lines, i))) {
                    closeMain()
                    out.add(PBlock(BlockKind.PARAGRAPH, l.text, l.pageNo, size = l.size, code = true))
                } else {
                    addListingLine(l, stream, codeLeft)
                }
                i++
                continue
            }
            val next = nextLine(lines, i)
            // A formula on a line of its own is never a title, whatever stands around it.
            val head = if (l.display || l.joins) null else autoHeading(l, prev, next)
            if (head != null) {
                i = emitHeading(lines, i, head, 0)
                continue
            }
            addBody(l, prev, stream, geo)
            i++
        }
    }

    private fun nextLine(lines: List<Ln>, i: Int): Ln? {
        var j = i + 1
        while (j < lines.size && lines[j].dropped) j++
        return lines.getOrNull(j)
    }

    // --- headings ---

    private fun gapBefore(l: Ln, prev: Ln?): Boolean {
        if (prev == null || prev.pageIdx != l.pageIdx || prev.isTable) return true
        return l.y - prev.y > 1.25f * stats.pitchFor(max(l.size, prev.size))
    }

    private fun gapAfter(l: Ln, next: Ln?): Boolean {
        if (next == null || next.pageIdx != l.pageIdx || next.isTable) return true
        return next.y - l.y > 1.25f * stats.pitchFor(max(l.size, next.size)) || next.size < l.size - 1.2f || next.bold != l.bold
    }

    private fun autoHeading(l: Ln, prev: Ln?, next: Ln?): Head? {
        val text = l.text
        if (text.length > 220 || l.words > 32 || text.length < 2) return null
        // "9. [formula] 10. [formula]": the numbers of exercises set in columns, not the number of a section.
        if (l.clips.isNotEmpty() && text.none { it.isLetter() }) return null
        // "Figure 2.2" or "Table 2.7" alone on its line in bold is the label of a figure or of a table, not the title of a section.
        if (PdfRules.captionStart(text)?.let { it.separator || l.size <= stats.bodySize - 0.9f || l.italic || (l.bold && it.names) } == true) return null
        val last = text.last()
        val badEnd = last == ',' || last == ';'
        val alone = gapBefore(l, prev)
        val numbering = PdfRules.numbering(text)
        val body = stats.bodySize
        val big = l.size >= body * 1.1f && l.size >= body + 1.2f
        val capital = TextUtil.startsUpper(text)

        if (outlineMode) {
            // An outline leaves out the title, the abstract, the references: they stay headings.
            if (titleSize > 0f && l.pageIdx == titlePage && abs(l.size - titleSize) <= 0.6f && capital && !badEnd) return Head(HeadKind.TITLE, 0)
            if (alone && !badEnd && PdfRules.isDocumentSectionName(text)) return Head(HeadKind.NAME, 0)
        }
        if (!outlineMode && big && !badEnd && capital && !PdfRules.bulletStart(text) && !(last == '.' && l.words > 12)) {
            return Head(HeadKind.SIZE, numbering?.depth ?: 0)
        }
        if (numbering != null && !badEnd && l.words <= 14 && !(last == '.' && l.words > 8)) {
            val styled = l.bold || l.size > body * 1.04f
            val after = gapAfter(l, next)
            if (numbering.lettered) {
                if (styled && alone) return Head(HeadKind.NUMBER, numbering.depth)
            } else if (styled || (!outlineMode && alone && after && !l.laidOut && !(last == ':' && next?.mono == true))) {
                // (On a scanned page laid out from its picture every block stands alone, and a line that opens with a number is
                // the statement of an exercise far more often than the title of a section.)
                // "1. Type the three lines below, then run them:" above a listing is a step of an exercise.
                return Head(HeadKind.NUMBER, numbering.depth)
            }
        }
        if (!outlineMode && PdfRules.isChapterWord(text) && l.words <= 12 && alone && !badEnd) return Head(HeadKind.CHAPTER, 1)
        if (l.bold && l.words <= 14 && text.length <= 110 && capital && !badEnd && last != '.' && alone && gapAfter(l, next)) {
            val colon = text.indexOf(':')
            val labelWithText = colon in 1 until text.length - 1 && TextUtil.wordCount(text.substring(colon + 1)) >= 3
            // "Residual Representations. In image recognition, ..." is a paragraph that opens with a bold title.
            val runIn = RUN_IN.containsMatchIn(text)
            if (!labelWithText && !runIn && !PdfRules.bulletStart(text)) return Head(HeadKind.BOLD, 0)
        }
        if (!outlineMode && alone && !badEnd && last != '.' && PdfRules.isAllCaps(text) && l.words <= 12 && text.length <= 90 && gapAfter(l, next) && text.count { it.isLetter() } >= 4) {
            return Head(HeadKind.CAPS, 0)
        }
        if (!outlineMode && alone && PdfRules.isSectionName(text)) return Head(HeadKind.NAME, 0)
        return null
    }

    /** Emits the heading that starts at [index], folding in the lines that continue it; returns the index of the next line to read. */
    private fun emitHeading(lines: List<Ln>, index: Int, head: Head, outlineLevel: Int): Int {
        val first = lines[index]
        closeMain()
        val text = StringBuilder(first.text)
        val clips = ArrayList(first.clips)
        var i = index + 1
        var merged = 1
        val maxLines = if (head.kind == HeadKind.SIZE || head.kind == HeadKind.TITLE) 3 else if (head.kind == HeadKind.OUTLINE) 1 else 2
        while (i < lines.size && merged < maxLines) {
            val n = lines[i]
            if (n.dropped) {
                i++
                continue
            }
            if (n.isTable || n.footnote || n.display || n.figure != null || n.opens || n.apart || outlineLevels.containsKey(n)) break
            val sameStyle = abs(n.size - first.size) <= 1.1f && n.bold == first.bold
            val close = n.pageIdx == first.pageIdx && n.y - lines[i - 1].y <= 1.5f * stats.pitchFor(first.size)
            val previousText = text.toString()
            if (!sameStyle || !close || PdfRules.numbering(n.text) != null || PdfRules.captionStart(n.text) != null) break
            if (previousText.last() in ".:?!;" || text.length + n.text.length > 240) break
            if (head.kind != HeadKind.SIZE && head.kind != HeadKind.TITLE && !(n.bold || PdfRules.isAllCaps(n.text))) break
            if (head.kind == HeadKind.NAME || head.kind == HeadKind.CHAPTER && n.words > 10) break
            text.append(' ').append(n.text)
            clips.addAll(n.clips)
            merged++
            i++
        }
        var full = TextUtil.collapse(text.toString())
        if (head.kind == HeadKind.OUTLINE) {
            // "Chapter 3" set above the title that the outline names: one heading, "Chapter 3 Title".
            val before = out.lastOrNull()
            if (before != null && before.kind == BlockKind.HEADING && before.page == first.pageNo && before.text.length <= 30 && PdfRules.isChapterWord(before.text) && before.head?.kind != HeadKind.OUTLINE) {
                out.removeAt(out.size - 1)
                full = before.text + " " + full
                clips.addAll(0, before.clips)
            }
        }
        val level =
            when {
                outlineLevel > 0 -> outlineLevel
                outlineMode && head.kind == HeadKind.TITLE -> 1
                outlineMode && head.kind == HeadKind.NAME -> minOutlineLevel
                outlineMode -> min(6, max(head.depth, maxOutlineLevel + 1))
                else -> 0
            }
        if (PdfRules.isReferencesHeading(full)) {
            inReferences = true
            referencesSize = first.size
        } else if (inReferences && (PdfRules.isClosingSection(full) || (head.kind == HeadKind.SIZE && first.size >= referencesSize - 0.1f) || head.kind == HeadKind.OUTLINE)) {
            inReferences = false
        }
        termList = PdfRules.isGlossaryHeading(full)
        out.add(PBlock(BlockKind.HEADING, full, first.pageNo, level, head, first.size, first.bold, clips = clips))
        return i
    }

    // --- body text ---

    private fun geoShort(l: Ln, geo: Geo): Boolean = l.right < geo.right - 0.2f * geo.width

    private fun startPara(kind: BlockKind, l: Ln, stream: Stream, geo: Geo): Para {
        val p = Para(kind, l, stream.id, l.pageNo)
        append(p, if (kind == BlockKind.LIST_ITEM && PdfRules.bulletStart(l.text)) PdfRules.stripBullet(l.text) else l.text, l, geo)
        return p
    }

    private fun append(p: Para, text: String, l: Ln, geo: Geo) {
        val sb = p.sb
        if (sb.isEmpty()) {
            sb.append(text)
        } else if (p.kind == BlockKind.CODE) {
            sb.append('\n').append(text)
        } else {
            val tailStart = max(0, sb.length - 48)
            val tail = sb.substring(tailStart)
            if (dehyphenator.endsWithHyphen(tail)) {
                val joined = dehyphenator.join(tail, text)
                sb.setLength(tailStart)
                sb.append(joined)
            } else if (text.startsWith("//") && PdfRules.endsWithUrlScheme(tail)) {
                // An address cut after its scheme: "http:" and "//host/page" are one word.
                sb.append(text)
            } else {
                sb.append(' ').append(text)
            }
        }
        p.clips.addAll(l.clips)
        p.count++
        if (p.count == 2) p.contX = l.x
        p.last = l
        p.lastShort = geoShort(l, geo)
    }

    private fun addBody(l: Ln, prev: Ln?, stream: Stream, geo: Geo) {
        val text = l.text
        val current = mainPara
        if (l.display) {
            // A formula that the page draws on a line of its own: a block of its own, to which its number may be added.
            closeMain()
            mainPara = startPara(BlockKind.FORMULA, l, stream, geo)
            return
        }
        if (l.joins && current != null && (current.kind == BlockKind.PARAGRAPH || current.kind == BlockKind.LIST_ITEM || current.kind == BlockKind.CAPTION)) {
            // On a page laid out from its picture, the lines of one cell are one block: where they stand says nothing more
            // (the lines of a caption are centred, those of an item hang under its letter).
            append(current, text, l, geo)
            return
        }
        // Captions, formulas and list items open their own paragraph; references are entries.
        val caption = PdfRules.captionStart(text)?.takeIf { c -> isCaption(c, l, prev, current, geo) }
        if (caption != null && !inReferences) {
            closeMain()
            mainPara = startPara(BlockKind.CAPTION, l, stream, geo)
            return
        }
        if (PdfRules.isEquationNumber(text) && current != null && current.kind == BlockKind.FORMULA) {
            // The number of an equation stands on the same row as the formula, apart from it: it belongs to it.
            append(current, text, l, geo)
            return
        }
        if (!inReferences && (PdfRules.isCodeStart(text) || (current != null && current.kind == BlockKind.CODE && continuesCode(current, l, stream)))) {
            if (current != null && current.kind == BlockKind.CODE && continuesCode(current, l, stream)) {
                append(current, text, l, geo)
            } else {
                closeMain()
                mainPara = startPara(BlockKind.CODE, l, stream, geo)
            }
            return
        }
        if (!inReferences && PdfRules.isFormula(text) && (current == null || current.kind == BlockKind.FORMULA || gapBefore(l, prev) || current.last.right < geo.right - 0.1f * geo.width)) {
            if (current != null && current.kind == BlockKind.FORMULA && current.last.streamId == l.streamId && l.y - current.last.y <= 1.7f * stats.pitchFor(current.size)) {
                append(current, text, l, geo)
            } else {
                closeMain()
                mainPara = startPara(BlockKind.FORMULA, l, stream, geo)
            }
            return
        }
        if (inReferences) {
            if (current == null || !continuesReference(current, l, geo, stream)) {
                closeMain()
                mainPara = startPara(BlockKind.REFERENCE, l, stream, geo)
            } else {
                append(current, text, l, geo)
            }
            return
        }
        if (current != null && !l.opens && continues(current, l, geo, stream)) {
            append(current, text, l, geo)
            return
        }
        val kind = if (PdfRules.bulletStart(text) || unmappedBullet(l, geo)) BlockKind.LIST_ITEM else BlockKind.PARAGRAPH
        closeMain()
        mainPara = startPara(kind, l, stream, geo)
    }

    /**
     * A line that opens with "Figure 3" is a caption when it stands apart from the text (a gap above it) and says so (a separator
     * after the number, a smaller or emphasised type, or a short label of its own). In the middle of a running paragraph it is only
     * a reference ("Fig. 3), we consider...") and stays part of the paragraph.
     */
    private fun isCaption(c: PdfRules.CaptionStart, l: Ln, prev: Ln?, current: Para?, geo: Geo): Boolean {
        val styled = l.size <= stats.bodySize - 0.9f || l.italic || l.bold
        if (!gapBefore(l, prev)) {
            val flowing = current != null && current.kind != BlockKind.CAPTION && !TextUtil.endsWithTerminal(current.last.text)
            return styled && !flowing
        }
        if (c.separator || styled) return true
        return l.words <= 12 && !l.text.endsWith(".") && geoShort(l, geo) && (current == null || current.kind != BlockKind.CAPTION)
    }

    // --- listings in a fixed-width font ---

    /**
     * A line in the fixed-width font is code, except where it is running text that happens to be mostly code words: an item of a
     * bulleted list, or the next line of a sentence that has not ended.
     */
    private fun isListingLine(l: Ln, geo: Geo, stream: Stream): Boolean {
        if (inReferences) return false
        val current = mainPara
        // A title set in the listing font (the name of a function as the title of its section) is larger than the text: code never is.
        if (l.size >= stats.bodySize * 1.1f && l.size >= stats.bodySize + 1.2f) return false
        if (current != null && current.kind == BlockKind.CODE) return true
        if (l.text[0] in BULLET_GLYPHS) return false
        if (current == null || current.kind == BlockKind.FORMULA || current.kind == BlockKind.CAPTION) return true
        // A line that stops at "http:" does not end its sentence: the rest of the address follows.
        if (TextUtil.endsWithTerminal(current.last.text) && !PdfRules.endsWithUrlScheme(current.last.text)) return true
        // The sentence goes on only if this line starts where its lines start; a listing is set in from the text.
        val edge = if (current.count >= 2 || current.kind == BlockKind.LIST_ITEM) Float.MAX_VALUE else current.first.x + 3f
        return !(l.x <= edge && continues(current, l, geo, stream))
    }

    /**
     * A single name alone on its line in the listing font, with its explanation set in under it (or beside it): the term of a list
     * of definitions, not a listing. It stays a line of text, shown in the code style.
     */
    private fun isTerm(l: Ln, next: Ln?): Boolean {
        val current = mainPara
        if (current != null && current.kind == BlockKind.CODE && current.code.isNotEmpty() && followsListing(current, l)) return false
        if (next == null || next.mono || next.isTable || next.footnote || next.pageIdx != l.pageIdx) return false
        if (!PdfRules.isSingleName(l.text)) return false
        val beside = abs(next.y - l.y) <= 0.5f * l.h && next.x > l.right
        val below =
            next.y > l.y && next.y - l.y <= 1.5f * stats.pitchFor(max(l.size, next.size)) && next.x - l.x >= 1.5f * l.size && TextUtil.startsUpper(next.text)
        return beside || below
    }

    private fun addListingLine(l: Ln, stream: Stream, left: Float) {
        val current = mainPara
        if (current != null && current.kind == BlockKind.CODE && current.code.isNotEmpty() && followsListing(current, l)) {
            current.code.add(CodeLine(l, left))
            current.count++
            current.last = l
            return
        }
        closeMain()
        val p = Para(BlockKind.CODE, l, stream.id, l.pageNo)
        p.code.add(CodeLine(l, left))
        p.count = 1
        mainPara = p
    }

    /** The listing goes on over a page or a column break, and over one or two blank lines; a wider gap starts another listing. */
    private fun followsListing(p: Para, l: Ln): Boolean {
        val last = p.last
        if (last.pageIdx != l.pageIdx || last.streamId != l.streamId) return true
        return l.y - last.y <= 3.3f * stats.pitchFor(p.size)
    }

    /**
     * The left edge of the running text of [stream], from which the indentation of its listings is measured. A page that is all
     * code has no text to measure from: the edge of the pages of the same side of the book (left or right hand) stands in, since
     * the margins of a book alternate; NaN when there is none.
     */
    private fun codeReference(pg: Pg, stream: Stream, geo: Geo): Float {
        if (proseLines(stream) >= 2) return geo.left
        if (pg.streams.count { !it.side } != 1) return Float.NaN
        val margins = marginByParity ?: parityMargins().also { marginByParity = it }
        return margins[pg.number and 1]
    }

    private fun proseLines(stream: Stream): Int = stream.lines.count { !it.mono && !it.isTable && !it.dropped && stats.isBody(it.size) }

    private fun parityMargins(): FloatArray {
        val counts = arrayOf(HashMap<Int, Int>(), HashMap<Int, Int>())
        for (pg in allPages) {
            val main = pg.streams.filter { !it.side }
            if (main.size != 1 || pg.listing != Listing.NONE || proseLines(main[0]) < 3) continue
            counts[pg.number and 1].merge(geometry(main[0].lines).left.roundToInt(), 1, Int::plus)
        }
        return FloatArray(2) { side -> counts[side].maxByOrNull { it.value }?.key?.toFloat() ?: Float.NaN }
    }

    /** The text of a listing: one line of the page per line, indented as on the page, blank lines kept. */
    private fun listingText(p: Para): String {
        val lines = p.code
        // The width of one character: the narrowest reading among the lines long enough to give one (a line where the extractor
        // squeezed a run of spaces reads wider than it is).
        var unit = Float.MAX_VALUE
        for (c in lines) if (c.ln.text.length >= 6 && c.ln.w > 0f) unit = min(unit, c.ln.w / c.ln.text.length)
        unit = if (unit == Float.MAX_VALUE) 0.55f * p.size else unit.coerceIn(0.42f * p.size, 0.72f * p.size)
        // The distance between two lines of the listing: the smallest one seen, which no blank line can have widened.
        var pitch = Float.MAX_VALUE
        for (k in 1 until lines.size) {
            val a = lines[k - 1].ln
            val b = lines[k].ln
            if (a.pageIdx != b.pageIdx || a.streamId != b.streamId) continue
            val dy = b.y - a.y
            if (dy >= 0.6f * p.size && dy < pitch) pitch = dy
        }
        if (pitch == Float.MAX_VALUE || pitch > 1.6f * stats.pitchFor(p.size)) pitch = stats.pitchFor(p.size)

        // Offsets from the text's edge; a stretch on a page without such an edge is hung on the least indented line of the rest.
        var base = Float.MAX_VALUE
        for (c in lines) if (!c.left.isNaN()) base = min(base, c.ln.x - c.left)
        val offsets = FloatArray(lines.size)
        var k = 0
        while (k < lines.size) {
            var end = k
            while (end < lines.size && lines[end].ln.pageIdx == lines[k].ln.pageIdx && lines[end].ln.streamId == lines[k].ln.streamId) end++
            if (lines[k].left.isNaN()) {
                var least = Float.MAX_VALUE
                for (j in k until end) least = min(least, lines[j].ln.x)
                for (j in k until end) offsets[j] = lines[j].ln.x - least + (if (base == Float.MAX_VALUE) 0f else base)
            } else {
                for (j in k until end) offsets[j] = lines[j].ln.x - lines[j].left
            }
            k = end
        }
        val least = offsets.minOrNull() ?: 0f
        val sb = StringBuilder()
        for (j in lines.indices) {
            val l = lines[j].ln
            if (j > 0) {
                val before = lines[j - 1].ln
                val sameFlow = before.pageIdx == l.pageIdx && before.streamId == l.streamId
                val blank = if (sameFlow) ((l.y - before.y) / pitch).roundToInt() - 1 else 0
                repeat(1 + blank.coerceIn(0, 2)) { sb.append('\n') }
            }
            repeat(((offsets[j] - least) / unit).roundToInt().coerceIn(0, 60)) { sb.append(' ') }
            sb.append(l.text)
        }
        return sb.toString().trimEnd()
    }

    private fun continuesCode(p: Para, l: Ln, stream: Stream): Boolean =
        p.code.isEmpty() && p.last.streamId == l.streamId && p.last.pageIdx == l.pageIdx && l.y - p.last.y <= 1.3f * stats.pitchFor(p.size) && abs(l.x - p.first.x) <= 3.5f &&
            stats.same(l.size, p.size) && (PdfRules.isCodeStart(l.text) || l.text.startsWith("...") || l.words <= 6)

    /** An indented line that starts with a blank where a bullet should be (its glyph has no Unicode value): a list item. */
    private fun unmappedBullet(l: Ln, geo: Geo): Boolean = l.leadBlank && l.x - geo.margin >= 8f && l.x - geo.margin <= 4f * l.size

    private fun indented(l: Ln, geo: Geo): Boolean = l.x - geo.left >= max(0.7f * l.size, 5f) && l.x - geo.left <= 4f * l.size

    private fun continues(p: Para, l: Ln, geo: Geo, stream: Stream): Boolean {
        val prev = p.last
        if (p.kind == BlockKind.FORMULA || p.kind == BlockKind.CODE) return false
        if (!stats.same(l.size, p.size)) return false
        if (PdfRules.bulletStart(l.text) || unmappedBullet(l, geo)) return false
        val prevTerminal = TextUtil.endsWithTerminal(prev.text)
        if (p.sb.length > 2200 && prevTerminal && TextUtil.startsUpper(l.text)) return false
        // In a list of terms and definitions each sentence-ending line closes an entry.
        if (termList && prevTerminal && p.kind == BlockKind.PARAGRAPH) return false
        val sameFlow = prev.streamId == l.streamId && prev.pageIdx == l.pageIdx
        if (!sameFlow) {
            // A new column or page: the paragraph goes on unless it visibly ended.
            if (p.kind == BlockKind.CAPTION) return false
            return !(prevTerminal && TextUtil.startsUpper(l.text) && (indented(l, geo) || p.lastShort))
        }
        val gap = l.y - prev.y
        val pitch = stats.pitchFor(p.size)
        // A figure stood in the middle of the sentence: the blank it left is not the end of the paragraph.
        val overFigure = !p.floated.isNaN() && p.floated > prev.y && p.floated <= l.y + pitch && !prevTerminal && TextUtil.startsLower(l.text)
        if (gap > 1.3f * pitch && !overFigure) return false
        if (p.kind == BlockKind.CAPTION && p.count >= 12) return false
        if (PdfRules.enumeratorStart(l.text) && prevTerminal && p.kind != BlockKind.LIST_ITEM) return false
        val dx = l.x - prev.x
        if (p.count == 1) {
            if (dx > 3f) {
                // The first line was not indented, this one is: a list item's continuation, otherwise a new paragraph, unless the
                // sentence plainly goes on (a hanging indent after a bullet that was not extracted).
                if ((p.kind == BlockKind.LIST_ITEM || (!prevTerminal && TextUtil.startsLower(l.text))) && dx <= 4f * l.size) {
                    p.contX = l.x
                } else {
                    return false
                }
            }
        } else if (abs(l.x - p.contX) > 3f) {
            return false
        }
        if (p.lastShort && prevTerminal && TextUtil.startsUpper(l.text)) return false
        if (l.bold && !prev.bold && l.words <= 8 && (l.text.endsWith(":") || l.text.endsWith(".")) && p.kind != BlockKind.CAPTION) return false
        return true
    }

    private fun continuesReference(p: Para, l: Ln, geo: Geo, stream: Stream): Boolean {
        val prev = p.last
        val text = l.text
        if (PdfRules.referenceMarker(text)) return false
        val sameFlow = prev.streamId == l.streamId && prev.pageIdx == l.pageIdx
        if (!sameFlow) {
            // Entries run on across columns and pages unless the last one ended and the next one starts like an entry.
            return !(TextUtil.endsWithTerminal(prev.text) && (PdfRules.authorStart(text) || PdfRules.referenceMarker(text)))
        }
        val gap = l.y - prev.y
        val pitch = stats.pitchFor(p.size)
        if (gap > 1.18f * pitch) return false
        val hanging = l.x > geo.margin + 4f
        val prevHanging = prev.x > geo.margin + 4f
        if (p.count >= 1 && !hanging && prevHanging) return false
        if (p.count == 1 && !hanging && !prevHanging && PdfRules.authorStart(text) && TextUtil.endsWithTerminal(prev.text)) return false
        if (p.count == 1 && hanging && !prevHanging) return true
        if (!hanging && !prevHanging && TextUtil.endsWithTerminal(prev.text) && PdfRules.authorStart(text)) return false
        return true
    }

    // --- footnotes and margin notes ---

    private fun addFootnoteLine(l: Ln, stream: Stream) {
        val geo = Geo(l.x, l.right + 1f)
        val current = sidePara
        if (current != null && current.kind == BlockKind.FOOTNOTE && !l.footnoteStart && current.last.streamId == l.streamId) {
            append(current, l.text, l, geo)
            return
        }
        closeSide()
        sidePara = startPara(BlockKind.FOOTNOTE, l, stream, geo)
    }

    private fun addSideLine(l: Ln, stream: Stream, geo: Geo) {
        val current = sidePara
        if (current != null && current.kind == BlockKind.PARAGRAPH && current.last.streamId == l.streamId && continues(current, l, geo, stream)) {
            append(current, l.text, l, geo)
            return
        }
        closeSide()
        sidePara = startPara(BlockKind.PARAGRAPH, l, stream, geo)
    }

    // --- figures ---

    /**
     * A figure of the page becomes a picture block, with its caption right after it (or right before, when the page prints the
     * caption above). When it stands in the middle of a sentence (the page had no better place for it), the sentence is read to
     * its end first, and the figure comes after the paragraph.
     */
    private fun emitFigure(l: Ln, stream: Stream) {
        val clip = l.figure ?: return
        val image = PBlock(BlockKind.IMAGE, "", l.pageNo, figure = clip)
        val caption = captionOf(l, stream)
        val blocks = if (caption == null) listOf(image) else if (l.captionFirst) listOf(caption, image) else listOf(image, caption)
        val open = mainPara
        val midSentence =
            open != null && !inReferences && (open.kind == BlockKind.PARAGRAPH || open.kind == BlockKind.LIST_ITEM) && open.count >= 1 &&
                !TextUtil.endsWithTerminal(open.last.text) && open.last.words >= 4
        if (open != null && midSentence) {
            deferred.addAll(blocks)
            open.floated = l.bottom
        } else {
            closeMain()
            out.addAll(blocks)
        }
    }

    /** A caption whose figure is not on its page: a caption all the same, read where it stands. */
    private fun emitCaption(l: Ln, stream: Stream) {
        val caption = captionOf(l, stream) ?: return
        closeMain()
        out.add(caption)
    }

    private fun captionOf(l: Ln, stream: Stream): PBlock? {
        val parts = l.captionLines
        if (parts.isEmpty()) return null
        val first = parts[0]
        val p = Para(BlockKind.CAPTION, first, stream.id, first.pageNo)
        for (line in parts) append(p, line.text, line, Geo(line.x, line.right + 1f))
        val text = TextUtil.collapse(p.sb.toString())
        if (text.isEmpty()) return null
        return PBlock(BlockKind.CAPTION, text, first.pageNo, 0, null, first.size, first.bold, clips = p.clips)
    }

    // --- closing paragraphs ---

    private fun closeMain() {
        val p = mainPara
        if (p != null) {
            mainPara = null
            finish(p, out)
        }
        flushDeferred()
    }

    private fun closeSide() {
        val p = sidePara ?: return
        sidePara = null
        finish(p, deferred)
    }

    private fun flushDeferred() {
        if (deferred.isEmpty()) return
        out.addAll(deferred)
        deferred.clear()
    }

    private fun finish(p: Para, target: MutableList<PBlock>) {
        var text =
            when {
                p.kind == BlockKind.CODE && p.code.isNotEmpty() -> listingText(p)
                p.kind == BlockKind.CODE -> p.sb.toString().trim()
                else -> TextUtil.collapse(p.sb.toString())
            }
        if (text.isEmpty()) return
        when (p.kind) {
            // A formula shown as the page prints it is not one "that the extraction may have garbled".
            BlockKind.FORMULA -> if (p.clips.isEmpty()) formulaCount++
            BlockKind.PARAGRAPH -> {
                if (p.page <= 3 || p.first.pageIdx <= 2) {
                    val abstract = PdfRules.abstractLabel(text)
                    if (abstract != null) {
                        target.add(PBlock(BlockKind.HEADING, abstract.first, p.page, 0, null, p.first.size, true, synthetic = true))
                        text = abstract.second
                    }
                }
            }
            else -> Unit
        }
        target.add(PBlock(p.kind, text, p.page, 0, null, p.size, p.first.bold, clips = p.clips))
    }

    // --- tables of contents and indexes ---

    private fun emitListing(pg: Pg) {
        closeMain()
        val entries = ArrayList<String>()
        val buffer = StringBuilder()
        fun flushEntry() {
            val entry = PdfRules.stripPageReference(buffer.toString())
            buffer.setLength(0)
            if (entry.any { it.isLetter() }) entries.add(TextUtil.collapse(entry))
        }
        fun flushEntries() {
            if (entries.isEmpty()) return
            if (pg.listing == Listing.INDEX) {
                out.add(PBlock(BlockKind.LIST_ITEM, TextUtil.stripClips(entries.joinToString("; ")), pg.number))
            } else {
                for (e in entries) out.add(PBlock(BlockKind.LIST_ITEM, TextUtil.stripClips(e), pg.number))
            }
            entries.clear()
        }
        for (stream in pg.streams) {
            val lines = stream.lines
            for ((i, l) in lines.withIndex()) {
                if (l.dropped || l.isTable) continue
                if (l.figure != null) {
                    if (buffer.isNotBlank()) flushEntry()
                    flushEntries()
                    emitFigure(l, stream)
                    continue
                }
                if (l.captionOnly) {
                    if (buffer.isNotBlank()) flushEntry()
                    flushEntries()
                    emitCaption(l, stream)
                    continue
                }
                val matched = outlineLevels[l]
                val auto = if (matched != null || PdfRules.endsWithPageReference(l.text)) null else autoHeading(l, lines.getOrNull(i - 1), nextLine(lines, i))
                // On a page of entries only a title of the page itself is a heading; a bold chapter entry is still an entry.
                val heading = if (matched != null) Head(HeadKind.OUTLINE, 0) else if (auto != null && (auto.kind == HeadKind.SIZE || auto.kind == HeadKind.NAME || auto.kind == HeadKind.TITLE)) auto else null
                if (heading != null) {
                    if (buffer.isNotBlank()) flushEntry()
                    flushEntries()
                    out.add(PBlock(BlockKind.HEADING, l.text, l.pageNo, matched ?: 0, heading, l.size, l.bold, clips = l.clips))
                    continue
                }
                if (buffer.isNotEmpty()) buffer.append(' ')
                buffer.append(l.text)
                if (PdfRules.endsWithPageReference(l.text)) flushEntry()
            }
        }
        if (buffer.isNotBlank()) flushEntry()
        flushEntries()
    }

    // --- heading levels ---

    private data class StyleKey(val size: Int, val bold: Boolean)

    private fun assignLevels() {
        val heads = out.filter { it.kind == BlockKind.HEADING && it.head != null && it.head.kind != HeadKind.OUTLINE && it.level == 0 }
        if (outlineMode) {
            for (h in heads) h.level = min(6, max(h.head?.depth ?: 0, maxOutlineLevel + 1))
        } else if (heads.isNotEmpty()) {
            levelsFromStyles(heads)
        }
        val topLevel = out.filter { it.kind == BlockKind.HEADING && it.level > 0 }.minOfOrNull { it.level } ?: 1
        for (b in out) if (b.kind == BlockKind.HEADING && b.level == 0) b.level = topLevel
        for (b in out) if (b.kind == BlockKind.HEADING) b.level = b.level.coerceIn(1, 6)
    }

    /** A heading found only by its words or its capitals, in the body font: it has no style of its own to rank. */
    private fun isPlainStyled(h: PBlock): Boolean {
        val kind = h.head?.kind
        return (kind == HeadKind.NAME || kind == HeadKind.CAPS || kind == HeadKind.CHAPTER) && !h.bold && h.size <= stats.bodySize + 1.1f
    }

    private fun levelsFromStyles(heads: List<PBlock>) {
        fun key(b: PBlock) = StyleKey((b.size * 2f).roundToInt(), b.bold)
        val counts = HashMap<StyleKey, Int>()
        val minDepth = HashMap<StyleKey, Int>()
        val pages = HashMap<StyleKey, Int>()
        for (h in heads) {
            if (isPlainStyled(h)) continue
            val k = key(h)
            counts[k] = (counts[k] ?: 0) + 1
            pages[k] = min(pages[k] ?: Int.MAX_VALUE, h.page)
            val depth = h.head?.depth ?: 0
            if (depth > 0) minDepth[k] = min(minDepth[k] ?: Int.MAX_VALUE, depth)
        }
        val styles = counts.keys.sortedWith(compareByDescending<StyleKey> { it.size }.thenByDescending { it.bold })
        // A lone large style that occurs once or twice is the title of the document: it takes level 1 and pushes the rest down.
        var offset = 0
        val levels = HashMap<StyleKey, Int>()
        var previous = 0
        for ((rank, style) in styles.withIndex()) {
            val isTitle = rank == 0 && (counts[style] ?: 0) <= 2 && !minDepth.containsKey(style) && styles.size >= 2 && style.size >= (styles[1].size * 1.2f).toInt()
            if (isTitle) {
                levels[style] = 1
                offset = 1
                previous = 1
                continue
            }
            var level = (minDepth[style]?.plus(offset)) ?: (rank + 1)
            level = max(level, previous)
            level = min(level, previous + 1)
            levels[style] = level
            previous = level
        }
        val topLevel = levels.values.filter { it > offset }.minOrNull() ?: (offset + 1)
        for (h in heads) {
            val depth = h.head?.depth ?: 0
            val style = key(h)
            val base = levels[style]
            h.level =
                when {
                    depth > 0 -> depth + offset
                    base != null -> base
                    else -> topLevel
                }
        }
    }

    // --- title ---

    /** The size of the biggest text of the first page with text, when it clearly stands out: the title of the document. */
    private fun findTitleSize(pages: List<Pg>) {
        val first = pages.firstOrNull { p -> p.streams.any { it.lines.isNotEmpty() } } ?: return
        val lines = first.streams.flatMap { it.lines }.filter { !it.isTable && !it.footnote && it.figure == null && it.y < first.height * 0.6f }
        val biggest = lines.maxOfOrNull { it.size } ?: return
        if (biggest >= stats.bodySize * 1.3f && biggest >= stats.bodySize + 2f) {
            titleSize = biggest
            titlePage = first.idx
        }
    }

    private val fileNameLike = Regex("(?i)\\.(pdf|docx?|pptx?|xlsx?|tex|indd|odt|rtf|txt|html?|dvi|ps)$")
    private val genericTitle =
        Regex("(?i)^(untitled|sans titre|document\\s*\\d*|doc\\s*\\d*|titre|title|new document|nouveau document|slide\\s*\\d*|scan\\s*\\d*|img[_-]?\\d+|image\\s*\\d*|page\\s*\\d+|output|print|presentation\\s*\\d*|copy of .*|copie de .*|acrobat.*|adobe.*)$")

    private fun meaningful(raw: String?): Boolean {
        val s = TextUtil.collapse(raw.orEmpty())
        if (s.length < 3 || s.count { it.isLetter() } < 3) return false
        val lower = s.lowercase()
        if (lower.startsWith("microsoft word") || lower.startsWith("microsoft powerpoint") || lower.startsWith("microsoft excel") || lower.startsWith("powerpoint presentation")) return false
        if (fileNameLike.containsMatchIn(lower) || genericTitle.matches(lower)) return false
        if (!s.contains(' ') && (s.contains('_') || (s.any { it.isDigit() } && s.length > 6 && s.all { it.isLetterOrDigit() || it == '-' || it == '.' }))) return false
        if (s.contains('/') || s.contains('\\')) return false
        return true
    }

    private fun chooseTitle(pages: List<Pg>): String? {
        if (meaningful(titleIn)) return TextUtil.collapse(titleIn.orEmpty())
        val first = pages.firstOrNull { p -> p.streams.any { it.lines.isNotEmpty() } } ?: return null
        val lines = first.streams.flatMap { it.lines }.filter { !it.dropped && !it.isTable && !it.footnote && it.figure == null && it.y < first.height * 0.6f }
        if (lines.isEmpty()) return null
        val biggest = lines.maxOf { it.size }
        if (biggest < stats.bodySize * 1.2f || biggest < stats.bodySize + 1.5f) return null
        val sorted = lines.filter { it.size >= biggest - 0.6f }.sortedBy { it.y }
        val parts = ArrayList<String>()
        var previous: Ln? = null
        for (l in sorted) {
            if (previous != null && l.y - previous.y > 2f * l.size) break
            parts.add(l.text)
            previous = l
            if (parts.size >= 4) break
        }
        return TextUtil.collapse(parts.joinToString(" ")).takeIf { it.length >= 3 }
    }

    // --- final tidy-up ---

    private fun cleanUp(): List<PBlock> {
        // A "heading" that comes back again and again ("Input-Input Layer5" under every figure) is a label, not a heading.
        val repeats = HashMap<String, Int>()
        for (b in out) {
            val kind = b.head?.kind
            if (b.kind == BlockKind.HEADING && (kind == HeadKind.BOLD || kind == HeadKind.CAPS)) repeats.merge(TextUtil.fold(b.text), 1, Int::plus)
        }
        for (b in out) {
            val kind = b.head?.kind
            if (b.kind == BlockKind.HEADING && (kind == HeadKind.BOLD || kind == HeadKind.CAPS) && (repeats[TextUtil.fold(b.text)] ?: 0) >= 3) b.kind = BlockKind.PARAGRAPH
        }
        val result = ArrayList<PBlock>(out.size)
        for (b in out) {
            val text = b.text
            when (b.kind) {
                BlockKind.HEADING -> {
                    val cleaned = if (PdfRules.hasLeaderEnding(text)) PdfRules.stripPageReference(text).ifEmpty { text } else text
                    if (cleaned.none { it.isLetterOrDigit() }) continue
                    b.text = cleaned
                }
                BlockKind.TABLE, BlockKind.FORMULA, BlockKind.IMAGE, BlockKind.CODE -> Unit
                else -> {
                    val letters = text.count { it.isLetter() }
                    // A line that is nothing but a formula taken from the page has no letter and is not noise.
                    if (letters == 0 && text.length <= 8 && b.clips.isEmpty()) continue
                    // A term in the listing font may be one letter long (the "d" of a table of format codes).
                    if (text.length <= 2 && !b.code && b.clips.isEmpty()) continue
                }
            }
            result.add(b)
        }
        return result
    }
}
