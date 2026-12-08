package io.github.benidrissa.lectio.ui.zoom

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/** What the viewer is willing to hold in memory for one picture. */
object PictureLimits {
    /** 12 million pixels: 48 MB as ARGB_8888, about what a 4000 x 3000 photograph needs. */
    const val MAX_PIXELS: Int = 12_000_000

    /**
     * The longest side the viewer decodes. The graphics card's texture limit varies from one phone to another (4096 is the
     * smallest one still found); a bigger bitmap could not be drawn at all.
     */
    const val MAX_SIDE: Int = 4096

    /** The decoded picture is kept at least this many viewport widths wide (when the file is that large), so that the first zoom is sharp. */
    const val VIEWPORT_WIDTHS: Int = 2
}

/**
 * The `inSampleSize` for a picture of [width] x [height] pixels shown in a view [viewportWidthPx] wide: the largest power of two that
 * still keeps the decoded picture at least [PictureLimits.VIEWPORT_WIDTHS] viewports wide, then raised, if need be, until the
 * decoded picture has at most [maxPixels] pixels and no side longer than [maxSide]. The limits win over sharpness: a picture that
 * is too big is always reduced. A view whose width is not known yet (0 or less) asks for no reduction of its own. A power of two
 * because the decoder rounds down to one anyway. Pure arithmetic, tested on the JVM.
 */
fun viewerSampleSize(
    width: Int,
    height: Int,
    viewportWidthPx: Int,
    maxPixels: Int = PictureLimits.MAX_PIXELS,
    maxSide: Int = PictureLimits.MAX_SIDE,
): Int {
    if (width <= 0 || height <= 0) return 1
    // A view of unknown width asks for no reduction by itself: only the limits apply.
    val wanted = if (viewportWidthPx <= 0) Long.MAX_VALUE else PictureLimits.VIEWPORT_WIDTHS.toLong() * viewportWidthPx
    var sample = 1
    while (sample < MAX_SAMPLE && width / (sample * 2L) >= wanted) sample *= 2
    // The decoder rounds the size up: ceil(width / sample).
    while (sample < MAX_SAMPLE) {
        val w = (width + sample - 1L) / sample
        val h = (height + sample - 1L) / sample
        if (w * h <= maxPixels && max(w, h) <= maxSide) break
        sample *= 2
    }
    return sample
}

private const val MAX_SAMPLE = 1 shl 12

/**
 * Reads the picture file off the main thread, with the size rules of [viewerSampleSize]. Null when the file is missing or cannot be
 * decoded (or does not fit in memory even reduced once more). Never throws, except to pass on the cancellation of the coroutine.
 */
internal suspend fun decodePictureForViewer(path: String, viewportWidthPx: Int): Bitmap? =
    withContext(Dispatchers.IO) {
        val file = File(path)
        if (!file.isFile) return@withContext null
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
            val sample = viewerSampleSize(bounds.outWidth, bounds.outHeight, viewportWidthPx)
            ensureActive()
            val bitmap = decodeWithRetry(path, sample)
            if (bitmap != null && !isActive) {
                bitmap.recycle() // the viewer went away while the file was being read
                return@withContext null
            }
            bitmap
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

/** One more reduction if the first decode runs out of memory: a smaller picture is better than none. */
private fun decodeWithRetry(path: String, sample: Int): Bitmap? {
    var current = sample
    repeat(2) {
        try {
            return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = current })
        } catch (e: OutOfMemoryError) {
            current *= 2
        }
    }
    return null
}

/**
 * Frees the pixels of a bitmap whose picture has left the screen. The free is delayed by a second: the last frame that drew it may
 * still be on its way to the screen, and a bitmap freed under it would flash or crash.
 */
internal fun releaseBitmapLater(bitmap: Bitmap) {
    Handler(Looper.getMainLooper()).postDelayed({ if (!bitmap.isRecycled) bitmap.recycle() }, 1000)
}
