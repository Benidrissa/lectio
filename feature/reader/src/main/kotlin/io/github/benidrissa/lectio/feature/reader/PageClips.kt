package io.github.benidrissa.lectio.feature.reader

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.benidrissa.lectio.model.PageClip
import io.github.benidrissa.lectio.model.TextSpan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Draws pieces of the pages of the original PDF: the formulas that a book prints as shapes, shown where they stand in the text.
 * The seam that lets the screen be tested without the system's PDF renderer.
 */
internal interface ClipSource {
    /** The piece already drawn [widthPx] wide, if it is at hand: asked while composing, so that a known formula never blinks. */
    fun cached(clip: PageClip, widthPx: Int): Bitmap?

    /**
     * The ink of [clip], [widthPx] by [heightPx]: white where the page has ink, see-through elsewhere, so that the screen can give
     * it the colour of its text in any theme. Null when it cannot be drawn.
     */
    suspend fun ink(clip: PageClip, widthPx: Int, heightPx: Int): Bitmap?

    /** The figure already drawn [widthPx] wide, in its own colours, if it is at hand: asked while composing, like [cached]. */
    fun cachedPicture(clip: PageClip, widthPx: Int): Bitmap?

    /**
     * The piece [clip] as the page prints it, [widthPx] by [heightPx], on white paper. With [keep] the bitmap stays in a cache of the
     * source, and nobody else may recycle it; without it the bitmap is a fresh one that the caller owns and frees (the viewer does).
     * Null when it cannot be drawn.
     */
    suspend fun picture(clip: PageClip, widthPx: Int, heightPx: Int, keep: Boolean = true): Bitmap?
}

/**
 * The stored PDF, drawn by the system's [PdfRenderer], which opens one page at a time and is not thread-safe: every call goes through
 * one lock. The page drawn last stays open, because the formulas of one paragraph are on one page. Nothing here throws.
 */
internal class PdfClipSource(private val file: File) : ClipSource, AutoCloseable {
    private data class Key(val clip: PageClip, val widthPx: Int)

    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cache =
        object : LruCache<Key, Bitmap>(CACHE_KILOBYTES) {
            override fun sizeOf(key: Key, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
        }
    // Figures are large and few: they have a cache of their own, so that they never push out a page full of formulas.
    private val pictures =
        object : LruCache<Key, Bitmap>(PICTURE_CACHE_KILOBYTES) {
            override fun sizeOf(key: Key, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
        }
    private var descriptor: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var page: PdfRenderer.Page? = null
    private var pageIndex = -1
    private var failed = false
    private var closed = false

    override fun cached(clip: PageClip, widthPx: Int): Bitmap? = cache.get(Key(clip, widthPx))

    override suspend fun ink(clip: PageClip, widthPx: Int, heightPx: Int): Bitmap? {
        if (widthPx <= 0 || heightPx <= 0 || clip.width <= 0f || clip.height <= 0f) return null
        val key = Key(clip, widthPx)
        cache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            lock.withLock {
                cache.get(key) ?: draw(clip, widthPx, heightPx)?.also { cache.put(key, it) }
            }
        }
    }

    override fun cachedPicture(clip: PageClip, widthPx: Int): Bitmap? = pictures.get(Key(clip, widthPx))

    override suspend fun picture(clip: PageClip, widthPx: Int, heightPx: Int, keep: Boolean): Bitmap? {
        if (widthPx <= 0 || heightPx <= 0 || clip.width <= 0f || clip.height <= 0f) return null
        val key = Key(clip, widthPx)
        if (keep) pictures.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            lock.withLock {
                if (keep) {
                    pictures.get(key) ?: render(clip, widthPx, heightPx)?.also { pictures.put(key, it) }
                } else {
                    render(clip, widthPx, heightPx)
                }
            }
        }
    }

    private fun draw(clip: PageClip, widthPx: Int, heightPx: Int): Bitmap? {
        val bitmap = render(clip, widthPx, heightPx) ?: return null
        try {
            val pixels = IntArray(widthPx * heightPx)
            bitmap.getPixels(pixels, 0, widthPx, 0, 0, widthPx, heightPx)
            inkOf(pixels, widthPx, heightPx)
            bitmap.setHasAlpha(true)
            bitmap.setPixels(pixels, 0, widthPx, 0, 0, widthPx, heightPx)
            return bitmap
        } catch (e: Exception) {
            return null
        } catch (e: OutOfMemoryError) {
            return null
        }
    }

    /** The piece as the page prints it, on white. */
    private fun render(clip: PageClip, widthPx: Int, heightPx: Int): Bitmap? {
        if (closed || failed) return null
        try {
            val pdf = renderer ?: open() ?: return null
            val index = clip.page - 1
            if (index !in 0 until pdf.pageCount) return null
            if (pageIndex != index) {
                page?.close()
                page = null
                pageIndex = -1
                page = pdf.openPage(index)
                pageIndex = index
            }
            val opened = page ?: return null
            val scaleX = widthPx / clip.width
            val scaleY = heightPx / clip.height
            val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(AndroidColor.WHITE)
            // The page is laid on the bitmap so that the top left corner of the piece falls on its corner.
            val transform = Matrix().apply {
                setScale(scaleX, scaleY)
                postTranslate(-clip.x * scaleX, -clip.y * scaleY)
            }
            opened.render(bitmap, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bitmap
        } catch (e: Exception) {
            return null
        } catch (e: OutOfMemoryError) {
            return null
        } catch (e: LinkageError) {
            return null
        }
    }

    private fun open(): PdfRenderer? {
        if (!file.isFile) {
            failed = true
            return null
        }
        return try {
            val opened = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            descriptor = opened
            PdfRenderer(opened).also { renderer = it }
        } catch (e: Exception) {
            failed = true
            try {
                descriptor?.close()
            } catch (ignored: Exception) {
                // Nothing left to release.
            }
            descriptor = null
            null
        }
    }

    /** Releases the file once the piece being drawn is done. */
    override fun close() {
        scope.launch {
            lock.withLock {
                if (closed) return@withLock
                closed = true
                try {
                    page?.close()
                } catch (e: Exception) {
                    // Already closed.
                }
                page = null
                try {
                    renderer?.close()
                } catch (e: Exception) {
                    // Already closed.
                }
                renderer = null
                try {
                    descriptor?.close()
                } catch (e: Exception) {
                    // Already closed.
                }
                descriptor = null
                cache.evictAll()
                pictures.evictAll()
            }
        }
    }

    private companion object {
        /** About a hundred formulas of a phone's width: the ones on screen and the ones just left. */
        const val CACHE_KILOBYTES = 24 * 1024

        /** A few figures of a page or two, drawn at the size of the screen: about six of 4 million pixels. */
        const val PICTURE_CACHE_KILOBYTES = 96 * 1024
    }
}

/**
 * Turns the picture of a piece of a page into its ink alone, in place: each pixel becomes white, as opaque as it differs from the
 * paper. The paper is the tone most of the border has (a formula may stand in a tinted box); the darkest ink of the piece counts
 * as full ink, so that a formula printed in grey is as readable as one printed in black; what differs only a little from the paper
 * (the edge of the tinted box, the grain of a scan) is not ink.
 */
internal fun inkOf(pixels: IntArray, width: Int, height: Int) {
    if (width <= 0 || height <= 0 || pixels.size < width * height) return
    val histogram = IntArray(256)
    var border = 0
    for (x in 0 until width) {
        histogram[lightness(pixels[x])]++
        histogram[lightness(pixels[(height - 1) * width + x])]++
        border += 2
    }
    for (y in 0 until height) {
        histogram[lightness(pixels[y * width])]++
        histogram[lightness(pixels[y * width + width - 1])]++
        border += 2
    }
    var paper = 255
    var seen = 0
    for (tone in 0..255) {
        seen += histogram[tone]
        if (seen * 2 >= border) {
            paper = tone
            break
        }
    }
    var range = 0
    for (i in 0 until width * height) {
        val difference = abs(lightness(pixels[i]) - paper)
        if (difference > range) range = difference
    }
    // Nothing stands out from the paper: an empty piece.
    if (range < MIN_INK_RANGE) {
        java.util.Arrays.fill(pixels, 0, width * height, 0)
        return
    }
    val floor = range * INK_FLOOR_PERCENT / 100
    val span = (range - floor).coerceAtLeast(1)
    for (i in 0 until width * height) {
        val difference = abs(lightness(pixels[i]) - paper)
        val alpha = ((difference - floor) * 255 / span).coerceIn(0, 255)
        pixels[i] = (alpha shl 24) or 0x00FFFFFF
    }
}

private fun lightness(pixel: Int): Int = (((pixel shr 16) and 0xFF) * 299 + ((pixel shr 8) and 0xFF) * 587 + (pixel and 0xFF) * 114) / 1000

private const val MIN_INK_RANGE = 40
private const val INK_FLOOR_PERCENT = 12

/** The size a clip takes in text of a given size. Lengths are in sp, like the text, so that they follow the phone's font size. */
internal data class ClipSize(
    val width: Float,
    val height: Float,
    /** The part that stands on the baseline: the rest, [height] minus this, hangs under it. */
    val rise: Float,
)

/**
 * How large [clip] is drawn in text of [fontSp]: at the scale that makes the text printed around it the size of the reader's text,
 * and no wider than [maxWidthSp]. A piece wider than the column is reduced to fit it, down to [minScale] of that size; a display
 * formula that is still too wide then scrolls sideways.
 */
internal fun clipSize(clip: PageClip, fontSp: Float, maxWidthSp: Float, minScale: Float = 0f): ClipSize {
    val natural = fontSp / clip.textSize.coerceIn(4f, 72f)
    var scale = natural
    if (maxWidthSp > 0f && clip.width * scale > maxWidthSp) scale = maxOf(maxWidthSp / clip.width, natural * minScale)
    val height = clip.height * scale
    val under = (clip.descent * scale).coerceIn(0f, height)
    return ClipSize(clip.width * scale, height, height - under)
}

/** The width of the page of a spread, when the block is on one; unspecified in the scrolling list, where the screen's column counts. */
internal val LocalPageColumn = compositionLocalOf { Dp.Unspecified }

/** The file's own pieces, opened for as long as the reader shows this document. Null for a document without its original. */
@Composable
internal fun rememberClipSource(originalPath: String?): ClipSource? {
    val source = remember(originalPath) { originalPath?.let { PdfClipSource(File(it)) } }
    DisposableEffect(source) {
        onDispose { source?.close() }
    }
    return source
}

/** The inline content of a clip in running text: it stands on the baseline, and what it has under the baseline hangs under it. */
internal fun clipInlineContent(span: TextSpan, clip: PageClip, size: ClipSize, tint: Color, source: ClipSource?, tag: String): InlineTextContent =
    InlineTextContent(Placeholder(size.width.sp, size.rise.coerceAtLeast(0.1f).sp, PlaceholderVerticalAlign.AboveBaseline)) {
        ClipPicture(clip, size, tint, source, Modifier.fillMaxSize().testTag(tag))
    }

/** What stands in the text for a place without a clip (a translation that kept the sign but not its picture): nothing. */
internal val EmptyInlineContent = InlineTextContent(Placeholder(0.01.sp, 0.01.sp, PlaceholderVerticalAlign.AboveBaseline)) { }

/**
 * A piece of the original page in the colour [tint]. It keeps the place of its full size from the start, so that the text does not
 * move when the piece arrives; a piece that cannot be drawn leaves a thin frame, so that the reader sees that something is missing.
 */
@Composable
internal fun ClipPicture(clip: PageClip, size: ClipSize, tint: Color, source: ClipSource?, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val widthPx = with(density) { size.width.sp.toPx() }.roundToInt().coerceAtLeast(1)
    val heightPx = with(density) { size.height.sp.toPx() }.roundToInt().coerceAtLeast(1)
    // Never more pixels than a large screen: a formula enlarged four times is drawn from fewer, and stretched.
    val reduction = maxOf(1f, kotlin.math.sqrt(widthPx.toFloat() * heightPx / MAX_CLIP_PIXELS))
    val drawWidth = (widthPx / reduction).roundToInt().coerceAtLeast(1)
    val drawHeight = (heightPx / reduction).roundToInt().coerceAtLeast(1)
    var bitmap by remember(clip, drawWidth, source) { mutableStateOf(source?.cached(clip, drawWidth)) }
    var missing by remember(clip, drawWidth, source) { mutableStateOf(source == null) }
    LaunchedEffect(clip, drawWidth, source) {
        if (bitmap == null && source != null) {
            val drawn = source.ink(clip, drawWidth, drawHeight)
            bitmap = drawn
            missing = drawn == null
        }
    }
    val description = stringResource(R.string.reader_formula_description)
    val image = remember(bitmap) { bitmap?.asImageBitmap() }
    val described = modifier.semantics { contentDescription = description }
    if (image == null && missing) {
        Box(described.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(3.dp)))
        return
    }
    val filter = remember(tint) { ColorFilter.tint(tint) }
    Canvas(described) {
        // Drawn from the top at its full height: in a line of text the box ends at the baseline, and the rest goes under it.
        if (image != null) {
            drawImage(image, dstOffset = IntOffset.Zero, dstSize = IntSize(widthPx, heightPx), colorFilter = filter, filterQuality = FilterQuality.Medium)
        }
    }
}

/** A box of the full size of a clip, for a formula that has a line to itself. */
@Composable
internal fun ClipBox(clip: PageClip, size: ClipSize, tint: Color, source: ClipSource?, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val width = with(density) { size.width.sp.toDp() }
    val height = with(density) { size.height.sp.toDp() }
    ClipPicture(clip, size, tint, source, modifier.size(width, height))
}

private const val MAX_CLIP_PIXELS = 3_000_000f
