package io.github.benidrissa.lectio.importer

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.Splitter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import io.github.benidrissa.lectio.model.ChapterPages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * The pages of a chapter as a PDF of their own, cut out of the stored original: what the Socratic tutor is given so that it sees
 * the figures and the formulas as the book prints them. Nothing is drawn again: the pages are the file's own, with their fonts
 * and their pictures. A link that points outside these pages loses its target, so that the rest of the book is not carried along
 * with them. What the file says about itself (its title, its author, the tool that made it) is left out, and so is what a
 * person added to their copy (notes, highlights, attached files).
 *
 * A PDF that is locked in any way is left alone: its pages are not cut, and the tutor works from the text. Everything runs on the
 * IO dispatcher and nothing throws: what cannot be cut answers null.
 */
class LectioChapterPages internal constructor(
    private val context: Context,
    private val io: CoroutineDispatcher,
    private val clock: () -> Long = System::currentTimeMillis,
) : ChapterPages {
    constructor(context: Context) : this(context.applicationContext ?: context, Dispatchers.IO)

    override suspend fun cut(originalPath: String, first: Int, last: Int): File? =
        withContext(io) {
            val original = File(originalPath)
            if (first < 1 || last < first || last - first >= MAX_PAGES || !original.isFile) return@withContext null
            val scratch = File(context.cacheDir, DIRECTORY)
            if (!scratch.isDirectory && !scratch.mkdirs()) return@withContext null
            // What an earlier cut left behind, when the app was stopped in the middle of it.
            scratch.listFiles()?.forEach { if (clock() - it.lastModified() > STALE_MILLIS) it.delete() }
            val target = File(scratch, "pages-${UUID.randomUUID()}.pdf")
            try {
                PDFBoxResourceLoader.init(context)
                // The book stays on the disk: a scanned one is far larger than the memory an app is given.
                val memory = MemoryUsageSetting.setupTempFileOnly().setTempDir(scratch)
                val written =
                    PDDocument.load(original, memory).use { source ->
                        if (source.isEncrypted || last > source.numberOfPages) return@use false
                        val splitter =
                            Splitter().apply {
                                setStartPage(first)
                                setEndPage(last)
                                // One document for the whole stretch.
                                setSplitAtPage(last - first + 1)
                                memoryUsageSetting = memory
                            }
                        val parts = splitter.split(source)
                        try {
                            val part = parts.singleOrNull() ?: return@use false
                            // The pages, and nothing the file says about itself: who wrote it, who scanned it, with what.
                            part.documentInformation = PDDocumentInformation()
                            part.documentCatalog.cosObject.removeItem(COSName.METADATA)
                            for (page in part.pages) {
                                page.cosObject.removeItem(COSName.METADATA)
                                page.cosObject.removeItem(COSName.PIECE_INFO)
                                // Nor what a person added to their copy: notes, highlights, drawings, attached files. The links of the
                                // book stay. Notes that cannot be read cannot be sorted either: the page then goes without any.
                                val links =
                                    try {
                                        page.annotations.filterIsInstance<PDAnnotationLink>()
                                    } catch (_: Exception) {
                                        emptyList()
                                    }
                                page.annotations = links
                            }
                            part.save(target)
                            true
                        } finally {
                            for (part in parts) {
                                try {
                                    part.close()
                                } catch (_: Exception) {
                                    // Already closed, or its scratch file is gone: nothing left to release.
                                }
                            }
                        }
                    }
                if (written && target.isFile && target.length() > 0) {
                    target
                } else {
                    target.delete()
                    null
                }
            } catch (e: CancellationException) {
                target.delete()
                throw e
            } catch (_: Exception) {
                // A password, a damaged file, a full disk: the pages cannot be given, and the caller does without them.
                target.delete()
                null
            } catch (_: OutOfMemoryError) {
                target.delete()
                null
            }
        }

    private companion object {
        const val DIRECTORY = "chapter-pages"

        /** Far above what the tutor is ever given at once: a request for more than this is a mistake. */
        const val MAX_PAGES = 200
        const val STALE_MILLIS = 60L * 60 * 1000
    }
}
