package io.github.benidrissa.lectio.importer

import android.graphics.Bitmap
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocumentAnalyzer
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentParseException
import io.github.benidrissa.lectio.model.DocumentParsers
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportStage
import io.github.benidrissa.lectio.model.ImportWarning
import io.github.benidrissa.lectio.model.NewDocument
import io.github.benidrissa.lectio.model.ParsedDocument
import io.github.benidrissa.lectio.model.PdfGap
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfShapes
import io.github.benidrissa.lectio.model.PdfTextLine
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.SniffedFormat
import io.github.benidrissa.lectio.model.SourceKind
import io.github.benidrissa.lectio.model.countWords
import io.github.benidrissa.lectio.model.isProse
import io.github.benidrissa.lectio.text.ContentBuilder
import io.github.benidrissa.lectio.text.Lang
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs

/** Where a document came from and what is known about it before its file is read. */
internal data class Origin(
    val source: SourceKind,
    /** The source recorded when the file turns out to be a web page (a typed link says [SourceKind.WEB_PAGE], a DOI stays a DOI). */
    val htmlSource: SourceKind = source,
    val sourceLabel: String?,
    /** For the format sniffer and for a title of last resort. */
    val fileName: String?,
    val mimeType: String?,
    /** Address that relative links of a web page are resolved against. */
    val baseUrl: String? = null,
    /** A title that wins over the one found in the file (the subject of shared text, the title the publisher registered for a DOI). */
    val titleOverride: String? = null,
    /** The title when neither the file nor its name gives one. */
    val titleFallback: String? = null,
    val authorHint: String? = null,
)

/**
 * From a file in the private workspace to a document in the library: sniff, parse, language, content, analysis, title, cover, save.
 * Every kind of source ends here.
 */
internal class ImportPipeline(
    private val parsers: DocumentParsers,
    private val analyzer: DocumentAnalyzer,
    private val documents: DocumentRepository,
    private val config: ImporterConfig,
    private val messages: Messages,
    private val pdfText: PdfTextExtractor,
    private val webImages: WebImages,
    private val rasterFactory: PdfRasterizerFactory,
    private val ocrFactory: OcrEngineFactory,
) {
    /** What the format sniffer says decides everything else: nothing is taken from the file name or the declared type alone. */
    suspend fun importFile(workspace: Workspace, file: File, origin: Origin, progress: Progress): DocumentInfo {
        progress.report(ImportStage.READING, null)
        if (file.length() == 0L) throw ImportFailure(ImportError.EMPTY_DOCUMENT)
        return when (parsers.sniff(readHead(file), origin.fileName, origin.mimeType)) {
            SniffedFormat.DRM_EBOOK -> throw ImportFailure(ImportError.DRM_PROTECTED)
            SniffedFormat.UNKNOWN -> throw ImportFailure(ImportError.UNSUPPORTED_FORMAT)
            SniffedFormat.EPUB -> importEpub(workspace, file, origin, progress)
            SniffedFormat.PDF -> importPdf(workspace, file, origin, progress)
            SniffedFormat.HTML -> importHtml(workspace, file, origin, progress)
            SniffedFormat.TEXT -> importPlainText(workspace, file, origin, progress)
        }
    }

    /** A full-text article that a DOI look-up already parsed. */
    suspend fun importArticle(workspace: Workspace, parsed: ParsedDocument, origin: Origin, progress: Progress): DocumentInfo =
        finishWeb(workspace, parsed, origin, progress)

    /** Text handed over by another app. */
    suspend fun importSharedText(workspace: Workspace, text: String, origin: Origin, progress: Progress): DocumentInfo {
        progress.report(ImportStage.READING, null)
        val parsed = parsing { parsers.parseText(text, null) }
        return finish(workspace, origin, Finish(parsed, parsed.blocks, DocFormat.TEXT, origin.source, emptySet(), null, null, null), progress)
    }

    /** Only the abstract of a paper could be found: a small document made of its title and its abstract. */
    suspend fun importAbstract(workspace: Workspace, summary: String, origin: Origin, progress: Progress): DocumentInfo {
        val title = origin.titleOverride ?: origin.titleFallback ?: messages.untitled()
        val blocks = ArrayList<RawBlock>()
        blocks.add(RawBlock(BlockKind.HEADING, title, level = 1))
        blocks.add(RawBlock(BlockKind.HEADING, messages.abstractHeading(), level = 2))
        for (paragraph in summary.split(Regex("\\n\\s*\\n|\\n"))) {
            if (paragraph.isNotBlank()) blocks.add(RawBlock(BlockKind.PARAGRAPH, paragraph.trim()))
        }
        val parsed = ParsedDocument(title, origin.authorHint, null, DocFormat.WEB, blocks)
        return finish(
            workspace,
            origin,
            Finish(parsed, blocks, DocFormat.WEB, origin.htmlSource, setOf(ImportWarning.ABSTRACT_ONLY), null, null, null),
            progress,
        )
    }

    // --- Formats -----------------------------------------------------------------------------------------------------------------------

    private suspend fun importEpub(workspace: Workspace, file: File, origin: Origin, progress: Progress): DocumentInfo {
        workspace.images.mkdirs()
        val parsed = parsing { parsers.parseEpub(file, workspace.images) }
        return finish(workspace, origin, Finish(parsed, parsed.blocks, DocFormat.EPUB, origin.source, emptySet(), parsed.pageCount, null, parsed.cover), progress)
    }

    private suspend fun importPlainText(workspace: Workspace, file: File, origin: Origin, progress: Progress): DocumentInfo {
        val text = TextDecoding.readFile(file, config.maxTextBytes, origin.mimeType, messages)
        val parsed = parsing { parsers.parseText(text, origin.fileName) }
        return finish(workspace, origin, Finish(parsed, parsed.blocks, DocFormat.TEXT, origin.source, emptySet(), null, null, null), progress)
    }

    private suspend fun importHtml(workspace: Workspace, file: File, origin: Origin, progress: Progress): DocumentInfo {
        val html = TextDecoding.readFile(file, config.maxTextBytes, origin.mimeType, messages)
        val parsed = parsing { parsers.parseHtml(html, origin.baseUrl) }
        return finishWeb(workspace, parsed, origin, progress)
    }

    private suspend fun finishWeb(workspace: Workspace, parsed: ParsedDocument, origin: Origin, progress: Progress): DocumentInfo {
        val blocks = webImages.localize(parsed.blocks, workspace.images, progress)
        return finish(workspace, origin, Finish(parsed, blocks, DocFormat.WEB, origin.htmlSource, emptySet(), null, null, parsed.cover), progress)
    }

    // --- PDF ---------------------------------------------------------------------------------------------------------------------------

    private suspend fun importPdf(workspace: Workspace, file: File, origin: Origin, progress: Progress): DocumentInfo {
        // The library keeps this very file as the original for the page view: give it a name that says what it is.
        val pdf = File(workspace.root, "original.pdf").let { if (file.renameTo(it)) it else file }

        progress.report(ImportStage.EXTRACTING_TEXT, 0f)
        val extraction =
            pdfText.extract(pdf, workspace.scratch, config.maxPdfPages, config.ocrMinCharsPerPage) { page, total ->
                progress.report(ImportStage.EXTRACTING_TEXT, page.toFloat() / total)
            }
        val title = origin.titleOverride ?: Titles.cleanMetadata(extraction.title)
        val author = origin.authorHint ?: extraction.author

        var pages = extraction.pages
        var format = DocFormat.PDF
        val warnings = LinkedHashSet<ImportWarning>()
        if (extraction.truncated) warnings.add(ImportWarning.TRUNCATED)
        // A scan from end to end is read by the OCR engine, or the import fails. A document of text that holds pages which are
        // only pictures of themselves (scanned pages bound into it) has those pages read too, so that they are not lost; when the
        // engine cannot be had the import goes on all the same, and those pages are shown as pictures.
        val scanned = extraction.scanPages.size * 2 > extraction.pages.size
        var recognised: Set<Int> = emptySet()
        if (extraction.scanPages.isNotEmpty()) {
            val ocr = recognize(pdf, extraction, progress, required = scanned)
            if (ocr != null) {
                pages = ocr.pages
                recognised = ocr.recognised
                if (scanned) format = DocFormat.PDF_SCANNED
                warnings.add(ImportWarning.OCR_USED)
                // The warning speaks of the document: a few doubtful pages in a book of text do not make its text doubtful.
                if (ocr.meanConfidence < config.ocrLowConfidence && ocr.recognised.size * 4 >= extraction.pages.size) warnings.add(ImportWarning.OCR_LOW_QUALITY)
                if (ocr.truncated) warnings.add(ImportWarning.TRUNCATED)
            }
        }
        pages = lookAtPagePictures(pdf, pages, recognised, progress)

        progress.report(ImportStage.READING, null)
        val parsed = parsing { parsers.structurePdf(pages, title, author, extraction.outline) }
        val cover = renderCover(pdf, workspace.images)
        return finish(
            workspace,
            origin,
            Finish(parsed, parsed.blocks, format, origin.source, warnings, extraction.pageCount, pdf, cover, parsed.language ?: extraction.language),
            progress,
        )
    }

    private class OcrOutcome(val pages: List<PdfPage>, val meanConfidence: Float, val truncated: Boolean, val recognised: Set<Int>)

    /** A line as the OCR engine read it, in points. [edges] are the left and right edges of its words, two numbers a word; empty when unknown. */
    private class ScaledLine(val text: String, val x: Float, val y: Float, val width: Float, val height: Float, val confidence: Float, val edges: FloatArray)

    /**
     * [drawn] is what the page prints besides its text, found in its picture (see [picturesOf]); [laidOut] the page as that
     * picture laid it out again ([PdfPage.laidOut]), or with that layout set aside ([PdfPage.relaid]).
     */
    private class ScaledPage(val number: Int, val width: Float, val height: Float, val lines: List<ScaledLine>, val drawn: PdfShapes, val laidOut: PdfPage?)

    /**
     * Reads the scanned pages with the OCR engine. Pages that already have text are left as they are. When the scanned pages are
     * only some pages of a document of text ([required] false), a missing engine or renderer is not a failure of the import: the
     * answer is then null, and those pages stay what they are, pictures.
     */
    private suspend fun recognize(pdf: File, extraction: PdfExtraction, progress: Progress, required: Boolean): OcrOutcome? {
        val targets = extraction.scanPages.take(config.maxOcrPages)
        val truncated = extraction.scanPages.size > config.maxOcrPages
        progress.report(ImportStage.OCR, 0f)

        val engine =
            try {
                ocrFactory.create()
            } catch (e: LinkageError) {
                if (!required) return null
                throw ImportFailure(ImportError.OCR_FAILED, messages.ocrUnavailable(), e)
            } catch (e: IOException) {
                if (!required) return null
                throw ImportFailure(ImportError.OCR_FAILED, messages.ocrData(), e)
            } catch (e: Exception) {
                if (!required) return null
                throw ImportFailure(ImportError.OCR_FAILED, messages.ocrUnavailable(), e)
            }
        val scaled = ArrayList<ScaledPage>(targets.size)
        var unavailable = false
        engine.use { ocr ->
            val raster =
                try {
                    rasterFactory.open(pdf)
                } catch (e: Exception) {
                    if (required) throw ImportFailure(ImportError.OCR_FAILED, messages.renderFailed(), e)
                    null
                } catch (e: LinkageError) {
                    if (required) throw ImportFailure(ImportError.OCR_FAILED, messages.renderFailed(), e)
                    null
                }
            if (raster == null) {
                unavailable = true
                return@use
            }
            raster.use { pages ->
                var failures = 0
                for ((position, number) in targets.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    try {
                        if (number - 1 >= pages.pageCount) throw IOException("Page $number is missing")
                        val rendered = pages.render(number - 1) { width, height -> minOf(OCR_SCALE, MAX_OCR_SIDE / maxOf(width, height)) }
                        try {
                            scaled.add(scalePage(number, rendered, ocr.recognize(rendered.bitmap)))
                        } finally {
                            rendered.bitmap.recycle()
                        }
                    } catch (e: LinkageError) {
                        if (required) throw ImportFailure(ImportError.OCR_FAILED, messages.ocrUnavailable(), e)
                        unavailable = true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ImportFailure) {
                        throw e
                    } catch (e: Exception) {
                        failures++
                    } catch (e: OutOfMemoryError) {
                        failures++
                    }
                    if (unavailable) break
                    progress.report(ImportStage.OCR, (position + 1).toFloat() / targets.size)
                }
                if (required && scaled.isEmpty() && failures > 0) throw ImportFailure(ImportError.OCR_FAILED, messages.renderFailed())
            }
        }
        if (!required && scaled.isEmpty()) return null

        val heights = scaled.flatMap { page -> page.lines.map { it.height } }.sorted()
        val median = if (heights.isEmpty()) 0f else heights[heights.size / 2]
        // In a document of text, what the engine read must be of a piece with the rest: its usual line gets the size of the
        // running text of the pages that have their own text. Left at its own scale, a page read by OCR would be taken for a
        // page of titles (larger than the text) or of notes (smaller).
        val read = scaled.mapTo(HashSet()) { it.number }
        val textSize = sizeOfText(extraction.pages, read)
        val usual = fontSizeFor(median, median)
        val scale = if (textSize != null && median > 0f && usual > 0f) textSize / usual else 1f
        var weighted = 0.0
        var characters = 0L
        val replaced = HashMap<Int, PdfPage>()
        for (page in scaled) {
            fun sizeOf(height: Float): Float {
                val own = fontSizeFor(height, median)
                return if (scale == 1f) own else (Math.round(own * scale * 2f) / 2f).coerceIn(4f, 200f)
            }
            for (line in page.lines) {
                weighted += line.confidence.toDouble() * line.text.length
                characters += line.text.length
            }
            // A page laid out from its picture: its lines of text get the size of the document like the others; the pieces of
            // the page keep theirs, which is the size the page is printed in.
            fun sized(lines: List<PdfTextLine>): List<PdfTextLine> =
                lines.map { line -> if (line.apart || line.figure != null) line else line.copy(fontSize = sizeOf(line.height)) }
            val again = page.laidOut
            if (again != null && again.laidOut) {
                replaced[page.number] = PdfPage(page.number, page.width, page.height, sized(again.lines), again.shapes, laidOut = true)
                continue
            }
            val lines =
                page.lines.map { line ->
                    val size = sizeOf(line.height)
                    PdfTextLine(line.text, line.x, line.y, line.width, line.height, size, gaps = gapsOf(line, size), words = line.edges, hidden = true)
                }
            replaced[page.number] = PdfPage(page.number, page.width, page.height, lines, page.drawn, relaid = again?.relaid?.let { sized(it) })
        }
        val mean = if (characters == 0L) 0f else (weighted / characters).toFloat()
        return OcrOutcome(extraction.pages.map { replaced[it.number] ?: it }, mean, truncated, replaced.keys)
    }

    /**
     * The size most of the text of the pages that have their own text is set in, to the half point; null when those pages hold too
     * little text to say (a scan from end to end). Pages in [read] were read by OCR and say nothing.
     */
    private fun sizeOfText(pages: List<PdfPage>, read: Set<Int>): Float? {
        val chars = HashMap<Int, Long>()
        var total = 0L
        for (page in pages) {
            if (page.number in read) continue
            for (line in page.lines) {
                if (!line.fontSize.isFinite() || line.fontSize <= 0f) continue
                chars.merge(Math.round(line.fontSize * 2f), line.text.length.toLong(), Long::plus)
                total += line.text.length
            }
        }
        if (total < MIN_TEXT_FOR_SIZE) return null
        val best = chars.maxWithOrNull(compareBy<Map.Entry<Int, Long>> { it.value }.thenBy { it.key })?.key ?: return null
        return (best / 2f).coerceIn(4f, 72f)
    }

    /**
     * Pixel boxes back to points, text cleaned, and the stray marks the engine finds in a scan's margins left out. A line in which
     * a blank several letters wide parts two runs of words is cut there: the engine read two columns (a label of a drawing and the
     * paragraph beside it, two cells of a table) as one line. The picture of the page is then looked at for what it prints
     * besides this text.
     */
    private fun scalePage(number: Int, rendered: RenderedPage, lines: List<OcrLine>): ScaledPage {
        val factor = rendered.widthPoints / rendered.bitmap.width.coerceAtLeast(1)
        val kept = ArrayList<ScaledLine>(lines.size)
        for (line in lines) {
            for (piece in piecesOf(line)) {
                val text = LineText.clean(piece.text)
                val letters = text.count { it.isLetterOrDigit() }
                if (letters == 0 || (line.confidence < 25f && letters < 4)) continue
                // The places of the words are of use only while they still match the words of the cleaned text, one for one.
                val edges = if (piece.words.size == 2 * text.split(' ').size) FloatArray(piece.words.size) { piece.words[it] * factor } else NO_EDGES
                kept.add(
                    ScaledLine(
                        text,
                        piece.left * factor,
                        line.top * factor,
                        (piece.right - piece.left).coerceAtLeast(0) * factor,
                        (line.bottom - line.top).coerceAtLeast(0) * factor,
                        line.confidence,
                        edges,
                    ),
                )
            }
        }
        val looked = picturesOf(number, rendered, kept)
        return ScaledPage(number, rendered.widthPoints, rendered.heightPoints, kept, looked.shapes, looked.takeIf { it.laidOut || it.relaid != null })
    }

    /**
     * Where the baseline of a line read by OCR stands under its top: its box holds the tails of its letters, which hang under
     * the baseline by about a fifth of its height.
     */
    private fun baselineOf(height: Float): Float = 0.8f * height

    private class Piece(val text: String, val left: Int, val right: Int, val words: IntArray)

    /** [line] whole, or cut where a blank of [COLUMN_BLANK] line heights and more stands between two of its words. */
    private fun piecesOf(line: OcrLine): List<Piece> {
        val tokens = line.text.trim().split(WHITESPACE).filter { it.isNotEmpty() }
        val words = line.words
        var usable = tokens.size >= 1 && words.size == 2 * tokens.size
        // The words must run from left to right, as the text does.
        if (usable) for (k in 1 until tokens.size) if (words[2 * k] < words[2 * k - 2]) usable = false
        if (!usable) return listOf(Piece(line.text, line.left, line.right, OcrLine.NO_WORDS))
        val blank = COLUMN_BLANK * maxOf(line.bottom - line.top, MIN_LINE_PIXELS)
        val out = ArrayList<Piece>(1)
        var from = 0
        for (k in tokens.indices) {
            val last = k == tokens.size - 1
            if (!last && words[2 * (k + 1)] - words[2 * k + 1] < blank) continue
            out.add(Piece(tokens.subList(from, k + 1).joinToString(" "), words[2 * from], words[2 * k + 1], words.copyOfRange(2 * from, 2 * k + 2)))
            from = k + 1
        }
        // A line that stays whole keeps the box the engine gave it.
        return if (out.size == 1) listOf(Piece(line.text, line.left, line.right, words)) else out
    }

    /** The wide blanks between the words of a line read by OCR: what the reader of a text PDF notes from the places of its characters. */
    private fun gapsOf(line: ScaledLine, size: Float): List<PdfGap> {
        val edges = line.edges
        if (edges.size < 4) return emptyList()
        var out: ArrayList<PdfGap>? = null
        var at = 0
        var word = 0
        while (word < edges.size / 2 - 1) {
            // The text goes on after the blank at the start of the next word.
            at = line.text.indexOf(' ', at) + 1
            if (at <= 0) return emptyList()
            val left = edges[2 * word + 1]
            val right = edges[2 * word + 2]
            if (right - left >= GAP_EMS * size) (out ?: ArrayList<PdfGap>().also { out = it }).add(PdfGap(at, left, right))
            word++
        }
        return out ?: emptyList()
    }

    /**
     * What a scanned page prints besides its text: its plots, its photographs. The file says nothing of them (the page is one
     * picture), so the picture itself is looked at, reduced to a few hundred pixels: that is enough to tell drawn matter from
     * paper. Nothing found, or anything going wrong, leaves the page with the one picture it is. The page that comes back may
     * have been laid out again from its picture ([PdfPage.laidOut]): its lines are then the ones to keep.
     */
    private fun picturesOf(number: Int, rendered: RenderedPage, lines: List<ScaledLine>): PdfPage {
        val whole = PdfShapes.wholePage(rendered.widthPoints, rendered.heightPoints)
        val plain = PdfPage(number, rendered.widthPoints, rendered.heightPoints, emptyList(), whole)
        return try {
            val heights = lines.map { it.height }.sorted()
            val median = if (heights.isEmpty()) 0f else heights[heights.size / 2]
            val page =
                PdfPage(
                    number,
                    rendered.widthPoints,
                    rendered.heightPoints,
                    // (For the layout: the baseline where it is, and the mark of text that was read, not printed.)
                    lines.map {
                        PdfTextLine(it.text, it.x, it.y, it.width, it.height, fontSizeFor(it.height, median), baseline = baselineOf(it.height), words = it.edges, hidden = true)
                    },
                    whole,
                )
            lookAt(page, rendered.bitmap)
        } catch (e: Exception) {
            plain
        } catch (e: OutOfMemoryError) {
            plain
        }
    }

    /** [page] with what its picture [bitmap] shows besides its text. The bitmap is not kept, and not recycled here. */
    private fun lookAt(page: PdfPage, bitmap: Bitmap): PdfPage {
        val factor = minOf(1f, pictureScale(page.width, page.height) * page.width / bitmap.width.coerceAtLeast(1))
        val width = (bitmap.width * factor).toInt().coerceAtLeast(1)
        val height = (bitmap.height * factor).toInt().coerceAtLeast(1)
        val small = if (width == bitmap.width && height == bitmap.height) bitmap else Bitmap.createScaledBitmap(bitmap, width, height, true)
        try {
            val pixels = IntArray(width * height)
            small.getPixels(pixels, 0, width, 0, 0, width, height)
            return parsers.findPictures(page, pixels, width, height)
        } finally {
            if (small !== bitmap) small.recycle()
        }
    }

    /**
     * Pages that have text and are, for the rest, one picture of themselves (a scanned book that came with a layer of text read by
     * a machine): their figures are in that picture, sometimes nowhere else. Each such page is drawn small and looked at. Pages in
     * [done] were looked at when they were read by OCR. Whatever goes wrong, the pages are returned as they were: the figures the
     * file names are still found.
     */
    private suspend fun lookAtPagePictures(pdf: File, pages: List<PdfPage>, done: Set<Int>, progress: Progress): List<PdfPage> {
        val targets = pages.indices.filter { i -> pages[i].number !in done && pages[i].lines.isNotEmpty() && pages[i].shapes.coversPage(pages[i].width, pages[i].height) }
        if (targets.isEmpty()) return pages
        val raster =
            try {
                rasterFactory.open(pdf)
            } catch (e: Exception) {
                return pages
            } catch (e: LinkageError) {
                return pages
            }
        val out = ArrayList(pages)
        raster.use { drawer ->
            for ((position, index) in targets.withIndex()) {
                currentCoroutineContext().ensureActive()
                val page = pages[index]
                try {
                    if (page.number - 1 < drawer.pageCount) {
                        val rendered = drawer.render(page.number - 1) { width, height -> pictureScale(width, height) }
                        try {
                            out[index] = lookAt(page, rendered.bitmap)
                        } finally {
                            rendered.bitmap.recycle()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // This page keeps what the file said of it.
                } catch (e: OutOfMemoryError) {
                    // The same.
                } catch (e: LinkageError) {
                    return out
                }
                progress.report(ImportStage.READING, (position + 1).toFloat() / targets.size)
            }
        }
        return out
    }

    /**
     * The width, in pixels, at which a page [widthPoints] wide is looked at: two pixels a point, which is what telling the blank
     * between two lines from the lines takes, within what a phone draws and keeps at ease.
     */
    private fun pictureWidth(widthPoints: Float): Float =
        if (widthPoints > 0f) (PICTURE_SCALE * widthPoints).coerceIn(PICTURE_WIDTH, MAX_PICTURE_WIDTH) else PICTURE_WIDTH

    /**
     * Pixels a point at which a page of [widthPoints] by [heightPoints] is looked at: [pictureWidth] across, and no more pixels
     * in all than [MAX_PICTURE_PIXELS] (a sheet many times higher than wide is drawn smaller).
     */
    private fun pictureScale(widthPoints: Float, heightPoints: Float): Float {
        if (!(widthPoints > 0f) || !(heightPoints > 0f)) return 1f
        val scale = pictureWidth(widthPoints) / widthPoints
        val most = kotlin.math.sqrt(MAX_PICTURE_PIXELS / (widthPoints * heightPoints))
        return minOf(scale, most)
    }

    /**
     * The size of the type from the height of the line's box. Lines of about the usual height all get the same size, so that the
     * body text of a scan is one size and not a jitter that depends on which letters a line happens to hold; taller lines keep their own.
     */
    private fun fontSizeFor(height: Float, median: Float): Float {
        val reference = if (median > 0f && abs(height - median) <= 0.3f * median) median else height
        return (Math.round(reference / 0.95f * 2f) / 2f).coerceIn(4f, 200f)
    }

    /**
     * A picture of the first page that is not blank, in the shape of every cover ([CoverFormat]), saved next to the other pictures.
     * Only the first [COVER_PAGES_TRIED] pages are looked at; when all of them are blank the first one is the cover all the same.
     * Null when it cannot be drawn.
     */
    private fun renderCover(pdf: File, imagesDir: File): String? =
        try {
            rasterFactory.open(pdf).use { raster ->
                var chosen: RenderedPage? = null
                try {
                    for (index in 0 until minOf(raster.pageCount, COVER_PAGES_TRIED)) {
                        val page =
                            try {
                                raster.render(index) { width, height -> minOf(CoverFormat.WIDTH / width, CoverFormat.MAX_HEIGHT / height) }
                            } catch (e: Exception) {
                                // A later page that cannot be drawn ends the search: the first page, already drawn, is the cover.
                                if (chosen == null) throw e else break
                            } catch (e: OutOfMemoryError) {
                                if (chosen == null) throw e else break
                            }
                        if (!isBlank(page.bitmap)) {
                            chosen?.bitmap?.recycle()
                            chosen = page
                            break
                        }
                        // The first page is kept in case every page tried is blank.
                        if (chosen == null) chosen = page else page.bitmap.recycle()
                    }
                    val page = chosen
                    if (page == null) {
                        null
                    } else {
                        imagesDir.mkdirs()
                        val target = File(imagesDir, "cover.jpg")
                        val saved = FileOutputStream(target).use { page.bitmap.compress(Bitmap.CompressFormat.JPEG, CoverFormat.QUALITY, it) }
                        if (saved) {
                            "cover.jpg"
                        } else {
                            target.delete()
                            null
                        }
                    }
                } finally {
                    chosen?.bitmap?.recycle()
                }
            }
        } catch (e: Exception) {
            null
        } catch (e: LinkageError) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }

    // --- The common end ----------------------------------------------------------------------------------------------------------------

    private class Finish(
        val parsed: ParsedDocument,
        val blocks: List<RawBlock>,
        val format: DocFormat,
        val source: SourceKind,
        val warnings: Set<ImportWarning>,
        val pageCount: Int?,
        val original: File?,
        val cover: String?,
        val language: String? = parsed.language,
    )

    private suspend fun finish(workspace: Workspace, origin: Origin, f: Finish, progress: Progress): DocumentInfo {
        progress.report(ImportStage.ANALYZING, null)
        currentCoroutineContext().ensureActive()

        val language = normalizeLanguage(f.language) ?: Lang.detect(sampleOf(f.blocks))
        val content = ContentBuilder.build(f.blocks, language)
        if (content.blocks.none { it.isProse && countWords(it.text) > 0 }) throw ImportFailure(ImportError.EMPTY_DOCUMENT)
        val stats = analyzer.stats(content)
        val type = analyzer.detectType(content, stats, f.format)

        val images = workspace.images.takeIf { it.isDirectory && !it.list().isNullOrEmpty() }
        val cover = f.cover?.takeIf { images != null && isInside(images, it) }
        val newDocument =
            NewDocument(
                title = titleOf(f.parsed.title, origin),
                author = f.parsed.author?.trim()?.takeIf { it.isNotEmpty() } ?: origin.authorHint?.trim()?.takeIf { it.isNotEmpty() },
                language = language,
                format = f.format,
                source = f.source,
                sourceLabel = origin.sourceLabel,
                detectedType = type,
                stats = stats,
                pageCount = f.pageCount ?: f.parsed.pageCount,
                content = content,
                warnings = f.warnings + f.parsed.warnings,
                imagesDir = images,
                cover = cover,
                original = f.original,
            )
        progress.report(ImportStage.SAVING, null)
        // Once the library has begun to store the document, let it finish: a half-written document is worse than one the person did
        // not wait for.
        return withContext(NonCancellable) { documents.add(newDocument) }
    }

    private fun titleOf(parsed: String?, origin: Origin): String {
        fun tidy(value: String?): String? = value?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() }?.take(300)
        return tidy(origin.titleOverride)
            ?: tidy(parsed)
            ?: Titles.fromFileName(origin.fileName)
            ?: tidy(origin.titleFallback)
            ?: messages.untitled()
    }

    /** A cover is accepted only when it is a plain file inside the images directory. */
    private fun isInside(directory: File, name: String): Boolean =
        try {
            val file = File(directory, name)
            file.isFile && file.canonicalPath.startsWith(directory.canonicalPath + File.separator)
        } catch (e: IOException) {
            false
        }

    private fun sampleOf(blocks: List<RawBlock>): String {
        val sample = StringBuilder()
        for (block in blocks) {
            if (block.kind != BlockKind.PARAGRAPH && block.kind != BlockKind.LIST_ITEM && block.kind != BlockKind.QUOTE) continue
            sample.append(block.text).append(' ')
            if (sample.length >= 20_000) break
        }
        return sample.toString()
    }

    /** A parser that fails in some way of its own is a file that cannot be read, not a crash. */
    private inline fun <T> parsing(block: () -> T): T =
        try {
            block()
        } catch (e: DocumentParseException) {
            throw e
        } catch (e: ImportFailure) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ImportFailure(ImportError.CORRUPTED, messages.unreadable(), e)
        }

    private fun isBlank(bitmap: Bitmap): Boolean {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return PageInk.isBlank(pixels, bitmap.width, bitmap.height)
    }

    private companion object {
        const val OCR_SCALE = 300f / 72f
        const val MAX_OCR_SIDE = 2600f
        /** How many pages from the start are looked at for a cover: the blank pages a book opens on are few. */
        const val COVER_PAGES_TRIED = 5

        /** The least width, in pixels, at which a page is looked at for its figures: two points of the page to a cell of the search. */
        const val PICTURE_WIDTH = 640f

        /** Pixels a point at which a page is looked at to be laid out from its picture, and the most pixels of width it is drawn with. */
        const val PICTURE_SCALE = 2f
        const val MAX_PICTURE_WIDTH = 1400f

        /** The most pixels a page is looked at with: an A4 sheet at two pixels a point is two million. */
        const val MAX_PICTURE_PIXELS = 4_000_000f

        /** A blank this many line heights wide inside a line read by OCR parts two columns. */
        const val COLUMN_BLANK = 2.5f
        const val MIN_LINE_PIXELS = 8

        /** The least text, in characters, from which the pages that have their own say what size the document is set in. */
        const val MIN_TEXT_FOR_SIZE = 200L

        /** As in a text PDF: a blank this wide, in sizes of the type, is more than the space between two words. */
        const val GAP_EMS = 0.8f
        val WHITESPACE = Regex("\\s+")
        val NO_EDGES = FloatArray(0)
    }
}

/** The two-letter code of a language as a file declares it ("fr-FR", "fre", "EN"), or null when it says nothing usable. */
internal fun normalizeLanguage(code: String?): String? {
    val base = code?.trim()?.lowercase()?.substringBefore('-')?.substringBefore('_') ?: return null
    if (base.length == 2 && base.all { it in 'a'..'z' }) return base
    return when (base) {
        "fra", "fre" -> "fr"
        "eng" -> "en"
        "deu", "ger" -> "de"
        "spa" -> "es"
        "ita" -> "it"
        "por" -> "pt"
        "nld", "dut" -> "nl"
        else -> null
    }
}
