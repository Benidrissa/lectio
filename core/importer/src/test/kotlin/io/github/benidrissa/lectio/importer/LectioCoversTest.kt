package io.github.benidrissa.lectio.importer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocStats
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.SourceKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/** Changing a cover, with real pictures: what is stored is read back and measured. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class LectioCoversTest {
    @get:Rule val temp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** A library of one PDF that kept its original and one web page that has none; it remembers the covers it was given. */
    private inner class Library : DocumentRepository by FakeDocuments() {
        val original: File = temp.newFile("original.pdf").apply { writeText("%PDF-1.4") }
        val stored = ArrayList<Pair<String, ByteArray>>()
        var reset = 0
        var refuse = false

        private fun info(id: String, format: DocFormat, originalPath: String?) =
            DocumentInfo(
                id = id,
                title = "Un manuel",
                format = format,
                source = SourceKind.FILE,
                docType = DocType.TEXTBOOK,
                detectedType = DocType.TEXTBOOK,
                stats = DocStats(),
                addedAt = 0,
                originalPath = originalPath,
            )

        override suspend fun get(id: String): DocumentInfo? =
            when (id) {
                BOOK -> info(BOOK, DocFormat.PDF, original.absolutePath)
                PAGE -> info(PAGE, DocFormat.WEB, null)
                else -> null
            }

        override suspend fun setCover(id: String, picture: File): Boolean {
            if (refuse) return false
            stored += id to picture.readBytes()
            return true
        }

        override suspend fun resetCover(id: String) {
            reset++
        }
    }

    // Made at the first use: the folder of the rule does not exist yet when the test class is built.
    private val library by lazy { Library() }

    // Nothing here goes to the network: the catalogue has its own tests (CoverCatalogueTest).
    private fun covers(raster: FakeRaster = FakeRaster(pages = 30)) = LectioCovers(context, library, raster, okhttp3.OkHttpClient(), ImporterConfig())

    private fun decode(bytes: ByteArray): Bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)!!

    /** A picture file of the phone: [width] by [height], a coloured upper half over a lower half that is [lower]. */
    private fun picture(name: String, width: Int, height: Int, format: Bitmap.CompressFormat, lower: Int = Color.WHITE): File {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(width * height) { if (it / width < height / 2) Color.rgb(20, 60, 140) else lower }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        val file = temp.newFile(name)
        FileOutputStream(file).use { bitmap.compress(format, 92, it) }
        bitmap.recycle()
        return file
    }

    private fun uri(file: File): String = Uri.fromFile(file).toString()

    private fun leftovers(): List<String> = File(context.cacheDir, "covers").list().orEmpty().toList()

    @Test
    fun `the pages of the original are offered small, a few at a time`() = runBlocking {
        val raster = FakeRaster(pages = 30)
        val first = covers(raster).pages(BOOK, firstPage = 1, count = 12, widthPx = 200)
        assertEquals(30, first.total)
        assertEquals(1, first.firstPage)
        assertEquals(12, first.pictures.size)
        assertEquals((0..11).toList(), raster.rendered.toList())
        val small = decode(first.pictures.first()!!)
        assertEquals(200, small.width)
        // A page of letter size keeps its proportions.
        assertEquals(259f, small.height.toFloat(), 2f)

        // The end of the book: what is left, no more.
        val last = covers().pages(BOOK, firstPage = 25, count = 12, widthPx = 200)
        assertEquals(6, last.pictures.size)
        assertTrue(last.pictures.all { it != null })
        // Past the end, or nothing asked: nothing.
        assertEquals(0, covers().pages(BOOK, firstPage = 31, count = 12, widthPx = 200).pictures.size)
        assertEquals(0, covers().pages(BOOK, firstPage = 1, count = 0, widthPx = 200).pictures.size)
    }

    @Test
    fun `a document without an original has no page to offer`() = runBlocking {
        assertEquals(0, covers().pages(PAGE, 1, 12, 200).total)
        assertEquals(0, covers().pages("absent", 1, 12, 200).total)
        assertFalse(covers().usePage(PAGE, 1))
        // An original that cannot be opened is no page either, and no failure.
        val broken = covers(FakeRaster(failOpen = true))
        assertEquals(0, broken.pages(BOOK, 1, 12, 200).total)
        assertFalse(broken.usePage(BOOK, 1))
        assertTrue(library.stored.isEmpty())
    }

    @Test
    fun `a page of the book becomes the cover, in the size of every cover`() = runBlocking {
        val raster = FakeRaster(pages = 30)
        assertTrue(covers(raster).usePage(BOOK, 3))
        assertEquals("the page asked, counted from one", listOf(2), raster.rendered.toList())
        val (id, bytes) = library.stored.single()
        assertEquals(BOOK, id)
        val cover = decode(bytes)
        assertEquals(600, cover.width)
        assertEquals(776f, cover.height.toFloat(), 2f)
        assertTrue("nothing is left in the cache", leftovers().isEmpty())

        // A page the book does not have.
        assertFalse(covers().usePage(BOOK, 0))
        assertFalse(covers().usePage(BOOK, 31))
        assertEquals(1, library.stored.size)
    }

    @Test
    fun `a large photograph is brought down to the size of a cover, a small picture is left as it is`() = runBlocking {
        assertTrue(covers().usePicture(BOOK, uri(picture("grande.jpg", 3000, 4000, Bitmap.CompressFormat.JPEG))))
        val large = decode(library.stored.last().second)
        assertEquals(600, large.width)
        assertEquals(800, large.height)

        // Wider than high: its width is what a cover can hold.
        assertTrue(covers().usePicture(BOOK, uri(picture("paysage.jpg", 2400, 1200, Bitmap.CompressFormat.JPEG))))
        val wide = decode(library.stored.last().second)
        assertEquals(600, wide.width)
        assertEquals(300, wide.height)

        // Very high and narrow: its height is what limits it.
        assertTrue(covers().usePicture(BOOK, uri(picture("haute.jpg", 1000, 4000, Bitmap.CompressFormat.JPEG))))
        val high = decode(library.stored.last().second)
        assertEquals(1000, high.height)
        assertEquals(250, high.width)

        assertTrue(covers().usePicture(BOOK, uri(picture("petite.png", 200, 300, Bitmap.CompressFormat.PNG))))
        val small = decode(library.stored.last().second)
        assertEquals(200, small.width)
        assertEquals(300, small.height)
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun `a photograph taken with the phone held upright is stored upright`() = runBlocking {
        // As the sensor saw it: lying on its side, 800 wide and 600 high, with the mark that says "turn me a quarter".
        val file = picture("photo.jpg", 800, 600, Bitmap.CompressFormat.JPEG)
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        assertTrue(covers().usePicture(BOOK, uri(file)))
        val cover = decode(library.stored.single().second)
        assertEquals(600, cover.width)
        assertEquals(800, cover.height)
        // What was the top of the sensor's picture (the blue half) is now on the right.
        assertTrue(Color.blue(cover.getPixel(540, 400)) > 100 && Color.red(cover.getPixel(540, 400)) < 90)
        assertTrue(Color.red(cover.getPixel(60, 400)) > 200)
    }

    @Test
    fun `a picture with see-through parts is laid on white paper`() = runBlocking {
        assertTrue(covers().usePicture(BOOK, uri(picture("logo.png", 400, 600, Bitmap.CompressFormat.PNG, lower = Color.TRANSPARENT))))
        val cover = decode(library.stored.single().second)
        val below = cover.getPixel(200, 500)
        assertTrue("white, not black", Color.red(below) > 240 && Color.green(below) > 240 && Color.blue(below) > 240)
    }

    @Test
    fun `what is not a picture changes nothing`() = runBlocking {
        val text = temp.newFile("notes.txt").apply { writeText("Ceci n'est pas une image.") }
        assertFalse(covers().usePicture(BOOK, uri(text)))
        assertFalse(covers().usePicture(BOOK, uri(temp.newFile("vide.jpg"))))
        assertFalse(covers().usePicture(BOOK, uri(File(temp.root, "absente.jpg"))))
        assertFalse(covers().usePicture(BOOK, "n'importe quoi"))
        assertFalse("a document that is gone", covers().usePicture("absent", uri(picture("a.jpg", 300, 400, Bitmap.CompressFormat.JPEG))))
        assertTrue(library.stored.isEmpty())
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun `a cover the library cannot store is reported, and nothing is left behind`() = runBlocking {
        library.refuse = true
        assertFalse(covers().usePage(BOOK, 1))
        assertFalse(covers().usePicture(BOOK, uri(picture("a.jpg", 300, 400, Bitmap.CompressFormat.JPEG))))
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun `the cover of the import is put back by the library`() = runBlocking {
        covers().useOriginal(BOOK)
        assertEquals(1, library.reset)
        assertNotNull(library.get(BOOK))
    }

    private companion object {
        const val BOOK = "livre"
        const val PAGE = "page-web"
    }
}
