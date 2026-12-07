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
import io.github.benidrissa.lectio.model.PdfPage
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
        // A text PDF with a few scanned pages keeps its text: OCR is for the documents that are scans from end to end.
        if (extraction.scanPages.size * 2 > extraction.pages.size) {
            val ocr = recognize(pdf, extraction, progress)
            pages = ocr.pages
            format = DocFormat.PDF_SCANNED
            warnings.add(ImportWarning.OCR_USED)
            if (ocr.meanConfidence < config.ocrLowConfidence) warnings.add(ImportWarning.OCR_LOW_QUALITY)
            if (ocr.truncated) warnings.add(ImportWarning.TRUNCATED)
        }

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

    private class OcrOutcome(val pages: List<PdfPage>, val meanConfidence: Float, val truncated: Boolean)

    private class ScaledLine(val text: String, val x: Float, val y: Float, val width: Float, val height: Float, val confidence: Float)

    private class ScaledPage(val number: Int, val width: Float, val height: Float, val lines: List<ScaledLine>)

    /** Reads the scanned pages with the OCR engine. Pages that already have text are left as they are. */
    private suspend fun recognize(pdf: File, extraction: PdfExtraction, progress: Progress): OcrOutcome {
        val targets = extraction.scanPages.take(config.maxOcrPages)
        val truncated = extraction.scanPages.size > config.maxOcrPages
        progress.report(ImportStage.OCR, 0f)

        val engine =
            try {
                ocrFactory.create()
            } catch (e: LinkageError) {
                throw ImportFailure(ImportError.OCR_FAILED, messages.ocrUnavailable(), e)
            } catch (e: IOException) {
                throw ImportFailure(ImportError.OCR_FAILED, messages.ocrData(), e)
            } catch (e: Exception) {
                throw ImportFailure(ImportError.OCR_FAILED, messages.ocrUnavailable(), e)
            }
        val scaled = ArrayList<ScaledPage>(targets.size)
        engine.use { ocr ->
            val raster =
                try {
                    rasterFactory.open(pdf)
                } catch (e: Exception) {
                    throw ImportFailure(ImportError.OCR_FAILED, messages.renderFailed(), e)
                } catch (e: LinkageError) {
                    throw ImportFailure(ImportError.OCR_FAILED, messages.renderFailed(), e)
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
                        throw ImportFailure(ImportError.OCR_FAILED, messages.ocrUnavailable(), e)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ImportFailure) {
                        throw e
                    } catch (e: Exception) {
                        failures++
                    } catch (e: OutOfMemoryError) {
                        failures++
                    }
                    progress.report(ImportStage.OCR, (position + 1).toFloat() / targets.size)
                }
                if (scaled.isEmpty() && failures > 0) throw ImportFailure(ImportError.OCR_FAILED, messages.renderFailed())
            }
        }

        val heights = scaled.flatMap { page -> page.lines.map { it.height } }.sorted()
        val median = if (heights.isEmpty()) 0f else heights[heights.size / 2]
        var weighted = 0.0
        var characters = 0L
        val replaced = HashMap<Int, PdfPage>()
        for (page in scaled) {
            val lines =
                page.lines.map { line ->
                    weighted += line.confidence.toDouble() * line.text.length
                    characters += line.text.length
                    PdfTextLine(line.text, line.x, line.y, line.width, line.height, fontSizeFor(line.height, median))
                }
            replaced[page.number] = PdfPage(page.number, page.width, page.height, lines)
        }
        val mean = if (characters == 0L) 0f else (weighted / characters).toFloat()
        return OcrOutcome(extraction.pages.map { replaced[it.number] ?: it }, mean, truncated)
    }

    /** Pixel boxes back to points, text cleaned, and the stray marks the engine finds in a scan's margins left out. */
    private fun scalePage(number: Int, rendered: RenderedPage, lines: List<OcrLine>): ScaledPage {
        val factor = rendered.widthPoints / rendered.bitmap.width.coerceAtLeast(1)
        val kept = ArrayList<ScaledLine>(lines.size)
        for (line in lines) {
            val text = LineText.clean(line.text)
            val letters = text.count { it.isLetterOrDigit() }
            if (letters == 0 || (line.confidence < 25f && letters < 4)) continue
            kept.add(
                ScaledLine(
                    text,
                    line.left * factor,
                    line.top * factor,
                    (line.right - line.left).coerceAtLeast(0) * factor,
                    (line.bottom - line.top).coerceAtLeast(0) * factor,
                    line.confidence,
                ),
            )
        }
        return ScaledPage(number, rendered.widthPoints, rendered.heightPoints, kept)
    }

    /**
     * The size of the type from the height of the line's box. Lines of about the usual height all get the same size, so that the
     * body text of a scan is one size and not a jitter that depends on which letters a line happens to hold; taller lines keep their own.
     */
    private fun fontSizeFor(height: Float, median: Float): Float {
        val reference = if (median > 0f && abs(height - median) <= 0.3f * median) median else height
        return (Math.round(reference / 0.95f * 2f) / 2f).coerceIn(4f, 200f)
    }

    /** A picture of the first page, about [COVER_WIDTH] pixels wide, saved as JPEG next to the other pictures. Null when it cannot be drawn. */
    private fun renderCover(pdf: File, imagesDir: File): String? =
        try {
            rasterFactory.open(pdf).use { raster ->
                if (raster.pageCount <= 0) {
                    null
                } else {
                    val page = raster.render(0) { width, height -> minOf(COVER_WIDTH / width, COVER_MAX_HEIGHT / height) }
                    try {
                        imagesDir.mkdirs()
                        val target = File(imagesDir, "cover.jpg")
                        val saved = FileOutputStream(target).use { page.bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                        if (saved) {
                            "cover.jpg"
                        } else {
                            target.delete()
                            null
                        }
                    } finally {
                        page.bitmap.recycle()
                    }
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

    private companion object {
        const val OCR_SCALE = 300f / 72f
        const val MAX_OCR_SIDE = 2600f
        const val COVER_WIDTH = 600f
        const val COVER_MAX_HEIGHT = 1000f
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
