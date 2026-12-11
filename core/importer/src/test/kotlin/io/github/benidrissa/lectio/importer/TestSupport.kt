package io.github.benidrissa.lectio.importer

import android.content.Context
import android.graphics.Bitmap
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocStats
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentAnalyzer
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentParsers
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.NewDocument
import io.github.benidrissa.lectio.model.ParsedDocument
import io.github.benidrissa.lectio.model.PdfOutlineEntry
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.SniffedFormat
import io.github.benidrissa.lectio.model.countWords
import io.github.benidrissa.lectio.model.isProse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.roundToInt

/** Runs [block] to the end on the test thread, with a limit so that a hang fails the test instead of the build. */
internal fun <T> blocking(timeoutMs: Long = 90_000, block: suspend CoroutineScope.() -> T): T = runBlocking { withTimeout(timeoutMs) { block() } }

internal fun List<ImportProgress>.terminal(): ImportProgress {
    val ends = filter { it is ImportProgress.Done || it is ImportProgress.Failed }
    assertEquals("exactly one terminal event in $this", 1, ends.size)
    assertTrue("the terminal event comes last in $this", last() === ends[0])
    return ends[0]
}

internal fun List<ImportProgress>.done(): DocumentInfo =
    when (val end = terminal()) {
        is ImportProgress.Done -> end.document
        else -> throw AssertionError("expected Done but got $end")
    }

internal fun List<ImportProgress>.failed(): ImportProgress.Failed =
    when (val end = terminal()) {
        is ImportProgress.Failed -> end
        else -> throw AssertionError("expected Failed but got $end")
    }

internal fun List<ImportProgress>.workingStages() = filterIsInstance<ImportProgress.Working>().map { it.stage }

/** A body of `size` bytes that starts with [magic]: enough for the importer, which only looks at the first bytes of a picture. */
internal fun fakeImage(magic: ByteArray, size: Int = 500): ByteArray = magic + ByteArray(size - magic.size)

internal val PNG_MAGIC = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
internal val JPEG_MAGIC = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())

/** Stand-in for `:core:parsing`: just enough to turn small test inputs into blocks, every part replaceable by a test. */
internal class FakeParsers : DocumentParsers {
    val sniffCalls = CopyOnWriteArrayList<Triple<Int, String?, String?>>()
    var sniffer: (ByteArray, String?, String?) -> SniffedFormat = { head, _, _ -> defaultSniff(head) }
    var epub: (File, File) -> ParsedDocument = { _, _ ->
        ParsedDocument("Un livre", "Auteur", "fr", DocFormat.EPUB, listOf(RawBlock(BlockKind.PARAGRAPH, "Il était une fois un lecteur patient et curieux.")))
    }
    var html: (String, String?) -> ParsedDocument = { page, base -> defaultHtml(page, base) }
    var text: (String, String?) -> ParsedDocument = { content, name -> defaultText(content, name) }
    var pdf: (List<PdfPage>, String?, String?, List<PdfOutlineEntry>) -> ParsedDocument = { pages, title, author, outline -> defaultPdf(pages, title, author, outline) }
    val pdfCalls = CopyOnWriteArrayList<PdfCall>()

    /** What looking at the picture of a page answers; by default nothing is found. */
    var pictures: (PdfPage, IntArray, Int, Int) -> PdfPage = { page, _, _, _ -> page }
    val pictureCalls = CopyOnWriteArrayList<PictureCall>()

    class PictureCall(val page: PdfPage, val pixels: Int, val width: Int, val height: Int)

    class PdfCall(val pages: List<PdfPage>, val title: String?, val author: String?, val outline: List<PdfOutlineEntry>)

    override fun sniff(head: ByteArray, fileName: String?, mimeType: String?): SniffedFormat {
        sniffCalls.add(Triple(head.size, fileName, mimeType))
        return sniffer(head, fileName, mimeType)
    }

    override fun parseEpub(file: File, imagesDir: File): ParsedDocument = epub(file, imagesDir)

    override fun parseHtml(html: String, baseUrl: String?): ParsedDocument = this.html(html, baseUrl)

    override fun parseText(text: String, fileName: String?): ParsedDocument = this.text(text, fileName)

    override fun structurePdf(pages: List<PdfPage>, title: String?, author: String?): ParsedDocument = structurePdf(pages, title, author, emptyList())

    override fun structurePdf(pages: List<PdfPage>, title: String?, author: String?, outline: List<PdfOutlineEntry>): ParsedDocument {
        pdfCalls.add(PdfCall(pages, title, author, outline))
        return pdf(pages, title, author, outline)
    }

    override fun findPictures(page: PdfPage, pixels: IntArray, width: Int, height: Int): PdfPage {
        pictureCalls.add(PictureCall(page, pixels.size, width, height))
        return pictures(page, pixels, width, height)
    }

    companion object {
        fun defaultSniff(head: ByteArray): SniffedFormat {
            val ascii = String(head, Charsets.ISO_8859_1)
            return when {
                ascii.contains("%PDF-") -> SniffedFormat.PDF
                head.size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() && head[2] == 3.toByte() -> SniffedFormat.EPUB
                ascii.contains("ADEPT-LOCK") -> SniffedFormat.DRM_EBOOK
                ascii.trimStart().startsWith("<!doctype html", ignoreCase = true) || ascii.contains("<html", ignoreCase = true) -> SniffedFormat.HTML
                head.all { (it.toInt() and 0xFF).let { b -> b >= 32 || b == 9 || b == 10 || b == 13 } } -> SniffedFormat.TEXT
                else -> SniffedFormat.UNKNOWN
            }
        }

        private val token = Regex("<(h1|h2|p)>(.*?)</\\1>|<img[^>]*src=[\"']([^\"']+)[\"'][^>]*>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

        fun defaultHtml(html: String, baseUrl: String?): ParsedDocument {
            val title = Regex("<title>(.*?)</title>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).find(html)?.groupValues?.get(1)?.trim()
            val language = Regex("<html[^>]*lang=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)
            val blocks = ArrayList<RawBlock>()
            for (match in token.findAll(html)) {
                val tag = match.groupValues[1].lowercase()
                val body = match.groupValues[2].replace(Regex("<[^>]+>"), "").trim()
                when {
                    tag == "h1" -> blocks.add(RawBlock(BlockKind.HEADING, body, level = 1))
                    tag == "h2" -> blocks.add(RawBlock(BlockKind.HEADING, body, level = 2))
                    tag == "p" -> blocks.add(RawBlock(BlockKind.PARAGRAPH, body))
                    match.groupValues[3].isNotEmpty() -> {
                        val source = baseUrl?.toHttpUrlOrNull()?.resolve(match.groupValues[3])?.toString() ?: match.groupValues[3]
                        blocks.add(RawBlock(BlockKind.IMAGE, "", image = source))
                    }
                }
            }
            return ParsedDocument(title, null, language, DocFormat.WEB, blocks)
        }

        fun defaultText(text: String, fileName: String?): ParsedDocument {
            val title = text.lineSequence().firstOrNull { it.startsWith("# ") }?.removePrefix("# ")?.trim()
            val blocks = text.split(Regex("\\n\\s*\\n")).filter { it.isNotBlank() }.map { RawBlock(BlockKind.PARAGRAPH, it.trim()) }
            return ParsedDocument(title, null, null, DocFormat.TEXT, blocks)
        }

        fun defaultPdf(pages: List<PdfPage>, title: String?, author: String?, outline: List<PdfOutlineEntry>): ParsedDocument {
            val blocks = ArrayList<RawBlock>()
            for (page in pages) {
                for (line in page.lines) {
                    blocks.add(RawBlock(if (line.fontSize >= 15f) BlockKind.HEADING else BlockKind.PARAGRAPH, line.text, level = 1, page = page.number))
                }
            }
            return ParsedDocument(title, author, null, DocFormat.PDF, blocks, pageCount = pages.size)
        }
    }
}

internal class FakeAnalyzer : DocumentAnalyzer {
    override fun stats(content: DocumentContent): DocStats =
        DocStats(
            wordCount = content.blocks.filter { it.isProse }.sumOf { countWords(it.text) },
            sectionCount = content.sections.size,
            headingCount = content.blocks.count { it.kind == BlockKind.HEADING },
            paragraphCount = content.blocks.count { it.kind == BlockKind.PARAGRAPH },
        )

    override fun detectType(content: DocumentContent, stats: DocStats, format: DocFormat): DocType =
        if (format == DocFormat.TEXT) DocType.ESSAY else DocType.REPORT
}

/** A library that remembers what it was given, and what the files looked like at that very moment (the importer deletes them after). */
internal class FakeDocuments : DocumentRepository {
    val added = CopyOnWriteArrayList<NewDocument>()
    val imageNames = CopyOnWriteArrayList<List<String>>()
    val originalNames = CopyOnWriteArrayList<String?>()
    val originalLengths = CopyOnWriteArrayList<Long>()
    @Volatile var failure: Throwable? = null

    override suspend fun add(document: NewDocument): DocumentInfo {
        failure?.let { throw it }
        added.add(document)
        imageNames.add(document.imagesDir?.list()?.sorted().orEmpty())
        originalNames.add(document.original?.name)
        originalLengths.add(document.original?.takeIf { it.isFile }?.length() ?: -1L)
        return DocumentInfo(
            id = "doc-${added.size}",
            title = document.title,
            author = document.author,
            language = document.language,
            format = document.format,
            source = document.source,
            sourceLabel = document.sourceLabel,
            docType = document.detectedType,
            detectedType = document.detectedType,
            stats = document.stats,
            pageCount = document.pageCount,
            addedAt = 0L,
            warnings = document.warnings,
        )
    }

    override fun observeAll() = unused()

    override fun observe(id: String) = unused()

    override suspend fun get(id: String) = unused()

    override suspend fun content(id: String) = unused()

    override fun imagePath(id: String, relative: String) = unused()

    override suspend fun setPosition(id: String, block: Int) = unused()

    override suspend fun markSeen(id: String, blocks: Collection<Int>) = unused()

    override suspend fun seenBlocks(id: String) = unused()

    override suspend fun setDocType(id: String, type: DocType?) = unused()

    override suspend fun setLanguage(id: String, language: String) = unused()

    override suspend fun setFinished(id: String, finished: Boolean) = unused()

    override suspend fun rename(id: String, title: String) = unused()

    override suspend fun delete(id: String) = unused()

    private fun unused(): Nothing = throw UnsupportedOperationException("not used by the importer")
}

/**
 * Draws pages of letter size without a PDF renderer, so that the OCR path and the choice of the cover can be followed. Each page
 * is white paper with a dark band across it, as a printed page is to the eye of the importer; the pages listed in [blank]
 * (0 based) are paper only.
 */
internal class FakeRaster(
    private val pages: Int = 1,
    private val failOpen: Boolean = false,
    private val blank: Set<Int> = emptySet(),
    /** Pages (0 based) that cannot be drawn: asking for one throws, as a damaged page does. */
    private val broken: Set<Int> = emptySet(),
) : PdfRasterizerFactory {
    val rendered = CopyOnWriteArrayList<Int>()
    val scales = CopyOnWriteArrayList<Float>()
    @Volatile var openCount = 0

    override fun open(file: File): PdfRasterizer {
        openCount++
        if (failOpen) throw java.io.IOException("cannot open")
        return object : PdfRasterizer {
            override val pageCount: Int = pages

            override fun render(index: Int, scale: (Float, Float) -> Float): RenderedPage {
                rendered.add(index)
                if (index in broken) throw java.io.IOException("page $index cannot be drawn")
                val factor = scale(612f, 792f)
                scales.add(factor)
                val bitmap = Bitmap.createBitmap((612 * factor).roundToInt(), (792 * factor).roundToInt(), Bitmap.Config.ARGB_8888)
                val paper = IntArray(bitmap.width * bitmap.height) { android.graphics.Color.WHITE }
                if (index !in blank) {
                    // A band of "print" a tenth of the page high, a third of the way down.
                    val from = bitmap.height / 3 * bitmap.width
                    java.util.Arrays.fill(paper, from, from + bitmap.height / 10 * bitmap.width, android.graphics.Color.BLACK)
                }
                bitmap.setPixels(paper, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                return RenderedPage(bitmap, 612f, 792f)
            }

            override fun close() = Unit
        }
    }
}

/** A recogniser that returns what it is told for every page and remembers how it was used. */
internal class FakeOcr(private val perPage: (Int) -> List<OcrLine>, private val onPage: (Int) -> Unit = {}) : OcrEngineFactory {
    @Volatile var created = 0
    @Volatile var closed = 0
    val recognized = CopyOnWriteArrayList<Int>()

    override fun create(): OcrEngine {
        created++
        return object : OcrEngine {
            override fun recognize(bitmap: Bitmap): List<OcrLine> {
                val page = recognized.size + 1
                recognized.add(page)
                onPage(page)
                return perPage(page)
            }

            override fun close() {
                closed++
            }
        }
    }
}

/** A recogniser that answers [perPage] for the n-th page it is given. */
internal fun fakeOcr(perPage: (Int) -> List<OcrLine>): FakeOcr = FakeOcr(perPage)

internal val NO_OCR = OcrEngineFactory { throw UnsatisfiedLinkError("no OCR in this test") }

/** The importer under test with every outside part replaced, and the helpers to run it. */
internal class Harness(
    val context: Context,
    val config: ImporterConfig = ImporterConfig(),
    val parsers: FakeParsers = FakeParsers(),
    val documents: FakeDocuments = FakeDocuments(),
    val raster: FakeRaster = FakeRaster(),
    val ocr: OcrEngineFactory = NO_OCR,
    http: OkHttpClient = OkHttpClient(),
) {
    val importer = LectioImporter(context, parsers, FakeAnalyzer(), documents, http, config, ocr, raster)

    fun run(flow: Flow<ImportProgress>): List<ImportProgress> = blocking { flow.toList() }

    /** What is left of the temporary workspaces: must be nothing once an import has ended. */
    fun leftovers(): List<String> = File(context.cacheDir, "import").list()?.toList().orEmpty()
}

/** A web server whose answers are decided path by path. */
internal class Routes : Dispatcher() {
    val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val handlers = java.util.concurrent.ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()

    fun on(path: String, handler: (RecordedRequest) -> MockResponse) {
        handlers[path] = handler
    }

    fun serve(path: String, body: ByteArray, contentType: String, code: Int = 200) = on(path) { reply(body, contentType, code) }

    fun serve(path: String, body: String, contentType: String, code: Int = 200) = on(path) { reply(body.toByteArray(), contentType, code) }

    fun status(path: String, code: Int) = on(path) { MockResponse().setResponseCode(code) }

    override fun dispatch(request: RecordedRequest): MockResponse {
        requests.add(request)
        val path = request.path.orEmpty().substringBefore('?')
        return handlers[path]?.invoke(request) ?: MockResponse().setResponseCode(404)
    }

    fun requested(path: String): List<RecordedRequest> = requests.filter { it.path.orEmpty().substringBefore('?') == path }

    companion object {
        fun reply(body: ByteArray, contentType: String, code: Int = 200): MockResponse =
            MockResponse().setResponseCode(code).setHeader("Content-Type", contentType).setBody(Buffer().write(body))
    }
}

