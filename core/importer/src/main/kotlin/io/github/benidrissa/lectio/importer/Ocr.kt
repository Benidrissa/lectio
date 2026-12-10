package io.github.benidrissa.lectio.importer

import android.content.Context
import android.graphics.Bitmap
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** One line of recognised text with its box in pixels (origin top left) and the engine's confidence, 0 to 100. */
internal class OcrLine(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val confidence: Float,
    /**
     * The left and right edges of its words, in pixels: two numbers for each word, in the order of the text. Empty when the
     * engine does not say where the words are: the line is then taken whole.
     */
    val words: IntArray = NO_WORDS,
) {
    companion object {
        val NO_WORDS = IntArray(0)
    }
}

/** The text recogniser, hidden so that the import pipeline can be tested with a fake. One engine serves every page of a document. */
internal interface OcrEngine : Closeable {
    /** Lines in reading order. Does not keep the bitmap. */
    fun recognize(bitmap: Bitmap): List<OcrLine>
}

internal fun interface OcrEngineFactory {
    /** Throws [LinkageError] when the native code cannot be loaded, [IOException] when the language data is missing. */
    fun create(): OcrEngine
}

internal class TesseractOcrFactory(private val context: Context) : OcrEngineFactory {
    override fun create(): OcrEngine = TesseractOcrEngine(TessdataInstaller.install(context), LANGUAGES)

    companion object {
        const val LANGUAGES = "fra+eng"
    }
}

/** Tesseract (LSTM engine) through Tesseract4Android. Everything native stays in this class. */
internal class TesseractOcrEngine(dataRoot: File, languages: String) : OcrEngine {
    private val api = TessBaseAPI()

    init {
        val ready =
            try {
                api.init(dataRoot.absolutePath, languages, TessBaseAPI.OEM_LSTM_ONLY)
            } catch (e: Throwable) {
                api.recycle()
                throw e
            }
        if (!ready) {
            api.recycle()
            throw IOException("Tesseract could not load $languages")
        }
        api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
        // A rendered page has no resolution of its own: say what it is, or Tesseract guesses and complains.
        api.setVariable("user_defined_dpi", "300")
    }

    override fun recognize(bitmap: Bitmap): List<OcrLine> {
        val lines = ArrayList<OcrLine>()
        try {
            api.setImage(bitmap)
            // Reading the text is what runs the recognition; the iterator below only walks its result.
            api.getUTF8Text()
            val iterator = api.getResultIterator() ?: return lines
            try {
                iterator.begin()
                do {
                    val text = iterator.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)
                    val box = iterator.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)
                    val confidence = iterator.confidence(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)
                    if (!text.isNullOrBlank() && box != null) {
                        lines.add(OcrLine(text.trim(), box.left, box.top, box.right, box.bottom, confidence))
                    }
                } while (iterator.next(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE))
            } finally {
                iterator.delete()
            }
            return withWords(lines)
        } finally {
            api.clear()
        }
    }

    /**
     * The same lines, each with the places of its words. The engine sometimes reads as one line what the page prints in two
     * columns (a label of a drawing and the paragraph beside it): the blank between their words is what tells. A second walk over
     * the result, word by word; each word goes to the line whose box holds its centre. Whatever goes wrong here, the lines are
     * returned as they were.
     */
    private fun withWords(lines: List<OcrLine>): List<OcrLine> {
        if (lines.isEmpty()) return lines
        return try {
            val edges = arrayOfNulls<ArrayList<Int>>(lines.size)
            val iterator = api.getResultIterator() ?: return lines
            try {
                iterator.begin()
                do {
                    val box = iterator.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_WORD) ?: continue
                    val text = iterator.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                    if (text.isNullOrBlank()) continue
                    val x = (box.left + box.right) / 2
                    val y = (box.top + box.bottom) / 2
                    var best = -1
                    for ((k, line) in lines.withIndex()) {
                        if (x < line.left || x > line.right || y < line.top || y > line.bottom) continue
                        if (best < 0 || line.bottom - line.top < lines[best].bottom - lines[best].top) best = k
                    }
                    if (best >= 0) {
                        val list = edges[best] ?: ArrayList<Int>().also { edges[best] = it }
                        list.add(box.left)
                        list.add(box.right)
                    }
                } while (iterator.next(TessBaseAPI.PageIteratorLevel.RIL_WORD))
            } finally {
                iterator.delete()
            }
            lines.mapIndexed { k, line ->
                val found = edges[k]
                if (found == null) line else OcrLine(line.text, line.left, line.top, line.right, line.bottom, line.confidence, found.toIntArray())
            }
        } catch (e: Exception) {
            lines
        }
    }

    override fun close() {
        api.recycle()
    }
}

/** Puts the language data that ships inside the APK where Tesseract wants it: `filesDir/tesseract/tessdata/`. Works with no network. */
internal object TessdataInstaller {
    private val languages = listOf("fra", "eng")

    /** Returns the directory to hand to Tesseract (the parent of `tessdata`). */
    @Synchronized
    fun install(context: Context): File {
        val root = File(context.filesDir, "tesseract")
        val directory = File(root, "tessdata")
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) throw IOException("Cannot create $directory")
        for (language in languages) {
            val name = "$language.traineddata"
            val target = File(directory, name)
            val expected = assetLength(context, "tessdata/$name")
            if (target.isFile && target.length() == expected) continue
            val partial = File(directory, "$name.part")
            context.assets.open("tessdata/$name").use { input -> FileOutputStream(partial).use { input.copyTo(it) } }
            if (partial.length() != expected) {
                partial.delete()
                throw IOException("Incomplete copy of $name")
            }
            target.delete()
            if (!partial.renameTo(target)) {
                partial.delete()
                throw IOException("Cannot install $name")
            }
        }
        return root
    }

    private fun assetLength(context: Context, path: String): Long =
        context.assets.open(path).use { input ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
            }
            total
        }
}
