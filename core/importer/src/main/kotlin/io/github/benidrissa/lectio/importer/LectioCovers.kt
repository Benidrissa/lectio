package io.github.benidrissa.lectio.importer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import io.github.benidrissa.lectio.model.CoverCandidate
import io.github.benidrissa.lectio.model.CoverPages
import io.github.benidrissa.lectio.model.CoverSearch
import io.github.benidrissa.lectio.model.CoverService
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import kotlin.math.roundToInt

/** The shape every cover is stored in, whoever made it: a JPEG at most this wide and this high, as the import has always made them. */
internal object CoverFormat {
    const val WIDTH = 600f
    const val MAX_HEIGHT = 1000f
    const val QUALITY = 85
}

/**
 * Changes the cover of a document: a page of its stored original, a picture of the phone, or a cover found in the catalogue of
 * Open Library. Whatever it comes from, the cover is stored the way the import stores one (see [CoverFormat]), on white paper
 * and upright. All of it runs on the IO dispatcher, and nothing throws: what cannot be done answers false, and the cover stays
 * what it was.
 *
 * Only [search], [candidatePicture], [useCandidate] and [fetchByIsbn] use the network, and what they send is an ISBN, or a title
 * and an author, or the number of a cover: never a text of the document, nor anything about the person.
 */
class LectioCovers internal constructor(
    private val context: Context,
    private val documents: DocumentRepository,
    private val rasterFactory: PdfRasterizerFactory,
    http: OkHttpClient,
    private val config: ImporterConfig,
) : CoverService {
    constructor(context: Context, documents: DocumentRepository, http: OkHttpClient = LectioImporter.defaultHttpClient()) :
        this(context.applicationContext, documents, AndroidPdfRasterizerFactory(), http, ImporterConfig())

    private val catalogue = OpenLibrary(HttpFetcher(http, lectioUserAgent(context), config, SpaceGuard(config), Messages(context)), config)

    // The platform's renderer draws one page at a time, and two covers made at once would only compete for memory.
    private val drawing = Mutex()

    override suspend fun pages(documentId: String, firstPage: Int, count: Int, widthPx: Int): CoverPages =
        withContext(Dispatchers.IO) {
            val none = CoverPages(0, firstPage, emptyList())
            val original = originalOf(documentId) ?: return@withContext none
            drawing.withLock {
                guarded(none) {
                    rasterFactory.open(original).use { raster ->
                        val total = raster.pageCount
                        val from = firstPage.coerceAtLeast(1)
                        val to = minOf(total, from - 1 + count.coerceIn(0, MAX_PAGES_AT_ONCE))
                        val width = widthPx.coerceIn(MIN_SMALL_WIDTH, MAX_SMALL_WIDTH).toFloat()
                        val pictures =
                            (from..to).map { page ->
                                ensureActive()
                                // One page that cannot be drawn does not hide the others.
                                guarded<ByteArray?>(null) {
                                    val drawn = raster.render(page - 1) { pageWidth, _ -> width / pageWidth }.bitmap
                                    try {
                                        jpeg(drawn, SMALL_QUALITY)
                                    } finally {
                                        drawn.recycle()
                                    }
                                }
                            }
                        CoverPages(total, from, pictures)
                    }
                }
            }
        }

    override suspend fun usePage(documentId: String, page: Int): Boolean =
        withContext(Dispatchers.IO) {
            val original = originalOf(documentId) ?: return@withContext false
            val drawn =
                drawing.withLock {
                    guarded<Bitmap?>(null) {
                        rasterFactory.open(original).use { raster ->
                            if (page !in 1..raster.pageCount) {
                                null
                            } else {
                                raster.render(page - 1) { width, height -> minOf(CoverFormat.WIDTH / width, CoverFormat.MAX_HEIGHT / height) }.bitmap
                            }
                        }
                    }
                } ?: return@withContext false
            store(documentId, drawn)
        }

    override suspend fun usePicture(documentId: String, uri: String): Boolean =
        withContext(Dispatchers.IO) {
            if (guarded<DocumentInfo?>(null) { documents.get(documentId) } == null) return@withContext false
            val picked = guarded<File?>(null) { File.createTempFile("picked", ".img", workDirectory()) } ?: return@withContext false
            try {
                val copied =
                    guarded(false) {
                        context.contentResolver.openInputStream(Uri.parse(uri))?.use { copyBounded(it, picked) } ?: false
                    }
                if (!copied) return@withContext false
                val fitted = guarded<Bitmap?>(null) { decodeFitted(picked) } ?: return@withContext false
                store(documentId, fitted)
            } finally {
                picked.delete()
            }
        }

    override suspend fun useOriginal(documentId: String) = guarded(Unit) { documents.resetCover(documentId) }

    override suspend fun search(documentId: String): CoverSearch =
        withContext(Dispatchers.IO) {
            val document = guarded<DocumentInfo?>(null) { documents.get(documentId) } ?: return@withContext CoverSearch.NoneFound
            // The ISBN names one book. Several are often printed (bound, paperback, electronic): the first the catalogue knows wins.
            for (isbn in isbnsOf(documentId).take(MAX_ISBNS_TRIED)) {
                when (val answer = catalogue.byIsbn(isbn)) {
                    is CatalogueAnswer.Found -> return@withContext CoverSearch.Found(answer.candidates, byIsbn = true)
                    // Without an answer there is no point in asking the same catalogue again by the title.
                    CatalogueAnswer.Unreachable -> return@withContext CoverSearch.Unreachable
                    CatalogueAnswer.NoneFound -> Unit
                }
            }
            // No ISBN in the book, or none the catalogue knows: the title is what is left to ask with. The note shown before the
            // first search says both cases.
            val title = searchableTitle(document.title) ?: return@withContext CoverSearch.NoneFound
            val author = document.author?.trim()?.take(MAX_QUERY)?.takeIf { it.isNotEmpty() }
            var answer = catalogue.byTitle(title, author)
            // The author a file names is often not the author (the name of who made the file): the title alone is tried next.
            if (answer is CatalogueAnswer.NoneFound && author != null) answer = catalogue.byTitle(title, null)
            when (answer) {
                is CatalogueAnswer.Found -> CoverSearch.Found(answer.candidates, byIsbn = false)
                CatalogueAnswer.NoneFound -> CoverSearch.NoneFound
                CatalogueAnswer.Unreachable -> CoverSearch.Unreachable
            }
        }

    override suspend fun candidatePicture(candidate: CoverCandidate): ByteArray? =
        withContext(Dispatchers.IO) { guarded<ByteArray?>(null) { catalogue.picture(candidate.id, large = false) } }

    override suspend fun useCandidate(documentId: String, candidate: CoverCandidate): Boolean =
        withContext(Dispatchers.IO) { fetchAndStore(documentId, candidate, minWidth = 1, replaceChosen = true) }

    override suspend fun fetchByIsbn(documentId: String): Boolean =
        withContext(Dispatchers.IO) {
            val document = guarded<DocumentInfo?>(null) { documents.get(documentId) } ?: return@withContext false
            // Nobody is there to say "that is not my book": only a book is looked up, only by its ISBN, and never over a cover the
            // person chose.
            if (document.coverChosen || !isBook(document)) return@withContext false
            for (isbn in isbnsOf(documentId).take(MAX_ISBNS_TRIED)) {
                when (val answer = catalogue.byIsbn(isbn)) {
                    is CatalogueAnswer.Found ->
                        return@withContext fetchAndStore(documentId, answer.candidates.first(), minWidth = MIN_AUTOMATIC_WIDTH, replaceChosen = false)
                    CatalogueAnswer.Unreachable -> return@withContext false
                    CatalogueAnswer.NoneFound -> Unit
                }
            }
            false
        }

    /**
     * Fetches the picture of [candidate] and makes it the cover. A picture narrower than [minWidth] is left: enlarged, it would
     * be worse than the page it replaces. With [replaceChosen] false, a cover the person chose in the meantime is not touched.
     */
    private suspend fun fetchAndStore(documentId: String, candidate: CoverCandidate, minWidth: Int, replaceChosen: Boolean): Boolean {
        val bytes = guarded<ByteArray?>(null) { catalogue.picture(candidate.id, large = true) } ?: return false
        val fetched = guarded<File?>(null) { File.createTempFile("fetched", ".img", workDirectory()).apply { writeBytes(bytes) } } ?: return false
        val decoded: Bitmap? =
            try {
                guarded<Bitmap?>(null) { decodeFitted(fetched) }
            } finally {
                fetched.delete()
            }
        val fitted = decoded ?: return false
        if (fitted.width < minWidth || (!replaceChosen && guarded(true) { documents.get(documentId)?.coverChosen != false })) {
            fitted.recycle()
            return false
        }
        return store(documentId, fitted)
    }

    /**
     * The ISBNs the document prints about itself, the first first. Only its beginning is read: that is where a book says its
     * own ISBN, while further on (notes, references) the ISBNs are those of other books.
     */
    private suspend fun isbnsOf(documentId: String): List<String> =
        guarded(emptyList()) {
            val blocks = documents.content(documentId).blocks
            val paged = blocks.any { it.page != null }
            val text = StringBuilder()
            for (block in blocks) {
                if (text.length >= MAX_ISBN_TEXT) break
                val page = block.page
                if (if (paged) page != null && page > ISBN_PAGES else block.index >= ISBN_BLOCKS) break
                text.append(block.text).append('\n')
            }
            Isbn.findAll(text.toString())
        }

    /** Long enough to be a book: an article, a web page or a few sheets are not looked up by themselves. */
    private fun isBook(document: DocumentInfo): Boolean = (document.pageCount ?: 0) >= BOOK_PAGES || document.stats.wordCount >= BOOK_WORDS

    /** The title as it can be asked for: a file name loses its extension and its underscores. Null when nothing is left to search. */
    private fun searchableTitle(title: String): String? =
        title
            .replace(Regex("(?i)\\.(pdf|epub|txt|md|html?)$"), "")
            .replace('_', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(MAX_QUERY)
            .takeIf { it.count(Char::isLetter) >= MIN_TITLE_LETTERS }

    /** The stored original of the document, when it keeps one that is still there. */
    private suspend fun originalOf(documentId: String): File? =
        guarded<File?>(null) { documents.get(documentId)?.originalPath?.let(::File)?.takeIf { it.isFile } }

    /** Writes [picture] as a cover file and hands it to the library, which copies it. The bitmap is recycled here. */
    private suspend fun store(documentId: String, picture: Bitmap): Boolean {
        val written: File? =
            try {
                guarded<File?>(null) {
                    val target = File.createTempFile("cover", ".jpg", workDirectory())
                    val saved = FileOutputStream(target).use { picture.compress(Bitmap.CompressFormat.JPEG, CoverFormat.QUALITY, it) }
                    if (saved) {
                        target
                    } else {
                        target.delete()
                        null
                    }
                }
            } finally {
                picture.recycle()
            }
        val file = written ?: return false
        return try {
            guarded(false) { documents.setCover(documentId, file) }
        } finally {
            file.delete()
        }
    }

    private fun workDirectory(): File = File(context.cacheDir, WORK_DIRECTORY).apply { mkdirs() }

    /** Copies what the picker gave, and gives up on something far too large to be a picture of a cover. */
    private fun copyBounded(input: InputStream, target: File): Boolean {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        FileOutputStream(target).use { output ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_PICTURE_BYTES) return false
                output.write(buffer, 0, read)
            }
        }
        return total > 0
    }

    /**
     * The picture in [file] as a cover: upright (a photograph says how it was held), on white where it is transparent, and no
     * larger than a cover is stored. Null when the file is not a picture.
     */
    private fun decodeFitted(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val fullWidth = bounds.outWidth
        val fullHeight = bounds.outHeight
        if (fullWidth <= 0 || fullHeight <= 0) return null
        // Read at half, a quarter... of its size while that still leaves more than a cover needs.
        var sample = 1
        while (fullWidth / (sample * 2) >= CoverFormat.WIDTH && fullHeight / (sample * 2) >= CoverFormat.WIDTH) sample *= 2
        while (fullWidth.toLong() / sample * (fullHeight.toLong() / sample) > MAX_DECODED_PIXELS) sample *= 2
        val decoded = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        try {
            val turn = turnOf(file)
            val sideways = turn.quarterTurns % 2 != 0
            val uprightWidth = if (sideways) decoded.height else decoded.width
            val uprightHeight = if (sideways) decoded.width else decoded.height
            val scale = minOf(1f, CoverFormat.WIDTH / uprightWidth, CoverFormat.MAX_HEIGHT / uprightHeight)
            val width = (uprightWidth * scale).roundToInt().coerceAtLeast(1)
            val height = (uprightHeight * scale).roundToInt().coerceAtLeast(1)
            val matrix =
                Matrix().apply {
                    // About its own centre first, then to the centre of the cover.
                    postTranslate(-decoded.width / 2f, -decoded.height / 2f)
                    if (turn.mirrored) postScale(-1f, 1f)
                    postRotate(90f * turn.quarterTurns)
                    postScale(scale, scale)
                    postTranslate(width / 2f, height / 2f)
                }
            val cover = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            cover.eraseColor(Color.WHITE)
            Canvas(cover).drawBitmap(decoded, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            return cover
        } finally {
            decoded.recycle()
        }
    }

    /**
     * How a picture must be changed to stand upright, as its file says (photographs are stored as the sensor saw them): mirrored
     * left to right first when [mirrored], then turned clockwise by [quarterTurns] quarters.
     */
    private class Turn(val quarterTurns: Int, val mirrored: Boolean)

    private fun turnOf(file: File): Turn =
        when (guarded(ExifInterface.ORIENTATION_NORMAL) { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }) {
            ExifInterface.ORIENTATION_ROTATE_90 -> Turn(1, false)
            ExifInterface.ORIENTATION_ROTATE_180 -> Turn(2, false)
            ExifInterface.ORIENTATION_ROTATE_270 -> Turn(3, false)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> Turn(0, true)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> Turn(2, true)
            ExifInterface.ORIENTATION_TRANSPOSE -> Turn(3, true)
            ExifInterface.ORIENTATION_TRANSVERSE -> Turn(1, true)
            else -> Turn(0, false)
        }

    private fun jpeg(bitmap: Bitmap, quality: Int): ByteArray? {
        val bytes = ByteArrayOutputStream(32 * 1024)
        return if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, bytes)) bytes.toByteArray() else null
    }

    /**
     * [block], or [fallback] when it cannot be done: a damaged file, a picture that is none, a provider that refuses, no memory
     * left for a page. A cancellation is never swallowed.
     */
    private inline fun <T> guarded(fallback: T, block: () -> T): T =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fallback
        } catch (e: LinkageError) {
            fallback
        } catch (e: OutOfMemoryError) {
            fallback
        }

    private companion object {
        const val WORK_DIRECTORY = "covers"

        /** Pages drawn small to choose among: never more than this in one request. */
        const val MAX_PAGES_AT_ONCE = 24
        const val MIN_SMALL_WIDTH = 80
        const val MAX_SMALL_WIDTH = 480
        const val SMALL_QUALITY = 80

        /** A picture of the phone larger than this is not copied: no cover needs it, and the cache is not the place for it. */
        const val MAX_PICTURE_BYTES = 40L * 1024 * 1024

        /** What a picture may weigh once read, before it is brought down to the size of a cover. */
        const val MAX_DECODED_PIXELS = 12_000_000L

        /** A book prints several ISBNs; the catalogue is asked for the first ones only. */
        const val MAX_ISBNS_TRIED = 3

        /** Where a book says its own ISBN: its first pages when it has pages, else its first blocks. */
        const val ISBN_PAGES = 12
        const val ISBN_BLOCKS = 250
        const val MAX_ISBN_TEXT = 200_000
        const val MAX_QUERY = 150
        const val MIN_TITLE_LETTERS = 3

        /** What is looked up without being asked: a document of the length of a book. */
        const val BOOK_PAGES = 40
        const val BOOK_WORDS = 20_000

        /** A cover fetched without being asked must be at least this wide, or the page of the import is the better cover. */
        const val MIN_AUTOMATIC_WIDTH = 200
    }
}
