package io.github.benidrissa.lectio.feature.reader

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.LectioTopBar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/** A rendered page of the original PDF and its height over its width. */
internal class RenderedPage(val bitmap: Bitmap, val aspect: Float)

/**
 * The stored PDF, drawn by the system's [PdfRenderer]. The renderer opens one page at a time and is not thread-safe, so every call goes
 * through one lock. Nothing here throws: a file that cannot be read gives null, and the screen says so.
 */
internal class PdfPages private constructor(
    private val descriptor: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    val pageCount: Int,
) : AutoCloseable {
    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var closed = false

    /** Draws page [index] (0 based) [widthPx] wide on a white sheet. Null when it cannot be drawn. */
    suspend fun render(index: Int, widthPx: Int): RenderedPage? =
        withContext(Dispatchers.IO) {
            lock.withLock {
                if (closed || index !in 0 until pageCount || widthPx <= 0) return@withLock null
                try {
                    renderer.openPage(index).use { page ->
                        val aspect = if (page.width > 0) page.height.toFloat() / page.width else DEFAULT_ASPECT
                        val height = (widthPx * aspect).roundToInt().coerceIn(1, MAX_PAGE_PIXELS / widthPx.coerceAtLeast(1))
                        val bitmap = Bitmap.createBitmap(widthPx, height, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(AndroidColor.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        RenderedPage(bitmap, aspect)
                    }
                } catch (e: Exception) {
                    null
                } catch (e: OutOfMemoryError) {
                    null
                } catch (e: LinkageError) {
                    null
                }
            }
        }

    /** Releases the file once the pages being drawn are done. */
    override fun close() {
        scope.launch {
            lock.withLock {
                if (closed) return@withLock
                closed = true
                try {
                    renderer.close()
                    descriptor.close()
                } catch (e: Exception) {
                    // Closing a file that is already gone is not worth reporting.
                }
            }
            scope.cancel()
        }
    }

    companion object {
        const val DEFAULT_ASPECT = 1.414f
        private const val MAX_PAGE_PIXELS = 12_000_000

        /**
         * Opens the file and gives it to [holder] from inside the IO block: if the screen is left while the file opens, the coroutine is
         * cancelled and its result thrown away, so the hand-over cannot wait for the return. Returns false when the file cannot be read.
         */
        suspend fun open(path: String, holder: ResourceHolder<PdfPages>): Boolean = withContext(Dispatchers.IO) {
            val opened = openBlocking(path)
            if (opened != null) holder.offer(opened)
            opened != null
        }

        private fun openBlocking(path: String): PdfPages? =
            run {
                val file = File(path)
                if (!file.isFile) return@run null
                var descriptor: ParcelFileDescriptor? = null
                try {
                    descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    val renderer = PdfRenderer(descriptor)
                    if (renderer.pageCount <= 0) {
                        renderer.close()
                        descriptor.closeQuietly()
                        null
                    } else {
                        PdfPages(descriptor, renderer, renderer.pageCount)
                    }
                } catch (e: Exception) {
                    descriptor.closeQuietly()
                    null
                } catch (e: OutOfMemoryError) {
                    descriptor.closeQuietly()
                    null
                } catch (e: LinkageError) {
                    descriptor.closeQuietly()
                    null
                }
            }
    }
}

private fun ParcelFileDescriptor?.closeQuietly() {
    try {
        this?.close()
    } catch (e: java.io.IOException) {
        // Nothing more can be done with a descriptor that will not close.
    }
}

/**
 * Owns the opened file for the screen. A file that arrives after the screen was left is closed on arrival, so that neither the
 * descriptor nor the native renderer is ever left open.
 */
internal class ResourceHolder<T : AutoCloseable> {
    private var closed = false

    var value by mutableStateOf<T?>(null)
        private set

    @Synchronized
    fun offer(opened: T) {
        if (closed) opened.close() else value = opened
    }

    @Synchronized
    fun close() {
        closed = true
        value?.close()
        value = null
    }
}

/** Holds the bitmap of one page while the page is in the list, and frees it as soon as the page leaves. */
private class PageBitmap {
    var image by mutableStateOf<ImageBitmap?>(null)
    var aspect by mutableFloatStateOf(PdfPages.DEFAULT_ASPECT)
    private var bitmap: Bitmap? = null

    fun set(page: RenderedPage?) {
        if (page == null) return
        bitmap = page.bitmap
        aspect = page.aspect
        image = page.bitmap.asImageBitmap()
    }

    fun release() {
        image = null
        val held = bitmap
        bitmap = null
        if (held != null) releaseBitmapLater(held)
    }
}

private const val MAX_ZOOM = 4f
private const val MAX_RENDER_WIDTH_PX = 2400

/** Pixels to draw a page with: the screen width times the zoom in half steps, so a pinch does not redraw it at every pixel, and bounded. */
internal fun renderWidthPx(viewportPx: Int, zoom: Float): Int =
    min((viewportPx * ceil(zoom.coerceAtLeast(1f) * 2f) / 2f).roundToInt(), MAX_RENDER_WIDTH_PX).coerceAtLeast(1)

/**
 * The pages of the original PDF, drawn for real: for the figures, tables and formulas that the extracted text cannot show. One list,
 * zoomed with a pinch or the two buttons, opened at [initialPage] (1 based, from the block being read).
 */
@Composable
internal fun OriginalPagesView(path: String, initialPage: Int?, onClose: () -> Unit, modifier: Modifier = Modifier) {
    BackHandler(onBack = onClose)
    val holder = remember(path) { ResourceHolder<PdfPages>() }
    var failed by remember(path) { mutableStateOf(false) }
    var zoom by remember(path) { mutableFloatStateOf(1f) }
    LaunchedEffect(holder) {
        if (!PdfPages.open(path, holder)) failed = true
    }
    DisposableEffect(holder) { onDispose { holder.close() } }
    val pages = holder.value

    Surface(modifier.fillMaxSize().testTag("reader_original"), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            LectioTopBar(
                title = stringResource(R.string.reader_original_title),
                onBack = onClose,
                actions = {
                    IconButton(onClick = { zoom = (zoom - 0.5f).coerceAtLeast(1f) }, enabled = pages != null && zoom > 1f, modifier = Modifier.touchTarget().testTag("reader_original_zoom_out")) {
                        Icon(Icons.Filled.ZoomOut, contentDescription = stringResource(R.string.reader_original_zoom_out))
                    }
                    IconButton(onClick = { zoom = (zoom + 0.5f).coerceAtMost(MAX_ZOOM) }, enabled = pages != null && zoom < MAX_ZOOM, modifier = Modifier.touchTarget().testTag("reader_original_zoom_in")) {
                        Icon(Icons.Filled.ZoomIn, contentDescription = stringResource(R.string.reader_original_zoom_in))
                    }
                },
            )
            val opened = pages
            val loading = stringResource(R.string.reader_original_loading)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    failed -> InfoNote(stringResource(R.string.reader_original_error), Modifier.padding(16.dp).testTag("reader_original_error"))
                    opened == null ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.semantics { contentDescription = loading })
                        }
                    else -> PageList(opened, ((initialPage ?: 1) - 1).coerceIn(0, opened.pageCount - 1), zoom) { zoom = it }
                }
            }
        }
    }
}

@Composable
private fun PageList(pages: PdfPages, initialIndex: Int, zoom: Float, onZoom: (Float) -> Unit) {
    val density = LocalDensity.current
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val horizontal = rememberScrollState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val viewportWidth = maxWidth
        val viewportPx = with(density) { maxWidth.roundToPx() }
        val renderWidth = renderWidthPx(viewportPx, zoom)
        val currentZoom by rememberUpdatedState(zoom)
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.size >= 2) {
                                val change = event.calculateZoom()
                                if (change != 1f) {
                                    onZoom((currentZoom * change).coerceIn(1f, MAX_ZOOM))
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
                .horizontalScroll(horizontal),
        ) {
            LazyColumn(
                Modifier.width(viewportWidth * zoom).fillMaxHeight(),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(pages.pageCount, key = { it }) { index -> PageItem(pages, index, renderWidth) }
            }
        }
        val visiblePage by remember { derivedStateOf { listState.firstVisibleItemIndex + 1 } }
        Surface(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 12.dp),
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
        ) {
            Text(
                stringResource(R.string.reader_original_page, visiblePage, pages.pageCount),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp).testTag("reader_original_page"),
            )
        }
    }
}

@Composable
private fun PageItem(pages: PdfPages, index: Int, renderWidth: Int) {
    val holder = remember(index, renderWidth) { PageBitmap() }
    DisposableEffect(holder) { onDispose { holder.release() } }
    LaunchedEffect(holder) { holder.set(pages.render(index, renderWidth)) }
    val image = holder.image
    val description = stringResource(R.string.reader_original_page, index + 1, pages.pageCount)
    val shape = Modifier.fillMaxWidth().aspectRatio(1f / holder.aspect)
    if (image != null) {
        Image(image, contentDescription = description, contentScale = ContentScale.FillWidth, modifier = shape)
    } else {
        Box(shape.background(MaterialTheme.colorScheme.surfaceVariant).semantics { contentDescription = description })
    }
}
