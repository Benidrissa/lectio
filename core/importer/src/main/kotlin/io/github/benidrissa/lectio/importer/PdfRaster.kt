package io.github.benidrissa.lectio.importer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.File
import kotlin.math.roundToInt

/** A page drawn on a white bitmap, with the size of the page itself in points (1/72 inch). */
internal class RenderedPage(val bitmap: Bitmap, val widthPoints: Float, val heightPoints: Float)

/** Draws the pages of a PDF. The Android one is [AndroidPdfRasterizer]; tests give their own. */
internal interface PdfRasterizer : Closeable {
    val pageCount: Int

    /** Draws page [index] (0 based). [scale] says how many pixels one point becomes, given the page size in points. */
    fun render(index: Int, scale: (widthPoints: Float, heightPoints: Float) -> Float): RenderedPage
}

internal fun interface PdfRasterizerFactory {
    /** Throws when the file cannot be opened (damaged, password-protected). */
    fun open(file: File): PdfRasterizer
}

internal class AndroidPdfRasterizerFactory : PdfRasterizerFactory {
    override fun open(file: File): PdfRasterizer = AndroidPdfRasterizer(file)
}

/** [PdfRenderer] from the platform: it needs a seekable file descriptor and draws one page at a time. */
internal class AndroidPdfRasterizer(file: File) : PdfRasterizer {
    private val descriptor: ParcelFileDescriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer: PdfRenderer =
        try {
            PdfRenderer(descriptor)
        } catch (e: Throwable) {
            descriptor.close()
            throw e
        }

    override val pageCount: Int get() = renderer.pageCount

    override fun render(index: Int, scale: (Float, Float) -> Float): RenderedPage {
        val page = renderer.openPage(index)
        try {
            val width = page.width.toFloat()
            val height = page.height.toFloat()
            val factor = scale(width, height).coerceIn(0.05f, 20f)
            val bitmap =
                Bitmap.createBitmap(
                    (width * factor).roundToInt().coerceAtLeast(1),
                    (height * factor).roundToInt().coerceAtLeast(1),
                    Bitmap.Config.ARGB_8888,
                )
            try {
                // PdfRenderer leaves transparent pixels where the page has no paint: recognition and JPEG both want white paper.
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            } catch (e: Throwable) {
                bitmap.recycle()
                throw e
            }
            return RenderedPage(bitmap, width, height)
        } finally {
            page.close()
        }
    }

    override fun close() {
        try {
            renderer.close()
        } finally {
            descriptor.close()
        }
    }
}
