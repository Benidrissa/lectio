package io.github.benidrissa.lectio.ui.zoom

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FitScreen
import androidx.compose.material.icons.filled.Image as ImageIcon
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.ui.R
import kotlinx.coroutines.launch
import net.engawapg.lib.zoomable.rememberZoomState
import net.engawapg.lib.zoomable.zoomable

/** Test tags of [PictureViewer]. */
object PictureViewerTags {
    const val ROOT = "picture_viewer"
    const val CLOSE = "picture_viewer_close"
    const val ZOOM_IN = "picture_viewer_zoom_in"
    const val ZOOM_OUT = "picture_viewer_zoom_out"
    const val FIT = "picture_viewer_fit"
    const val IMAGE = "picture_viewer_image"
    const val CAPTION = "picture_viewer_caption"
    const val ERROR = "picture_viewer_error"
    const val LOADING = "picture_viewer_loading"
}

private sealed interface ViewerImage {
    data object Loading : ViewerImage

    data object Failed : ViewerImage

    class Ready(val bitmap: Bitmap) : ViewerImage
}

/**
 * The content of a full-screen picture view: a top bar (close, title, smaller, larger, whole picture), the picture, and the caption
 * in a strip. The caller shows it over the reader (inside its own `Box`, so that the theme and the window stay the same), and
 * closes it with the system back too (it registers its own back handler: the caller needs none).
 *
 * The picture is read off the main thread from [path] with the size rules of [viewerSampleSize] and freed when the viewer goes.
 * Pinch, two-finger pan, one-finger pan when enlarged, fling, double tap and Ctrl + wheel are those of the `zoomable` library; the
 * three buttons are the single-finger alternative. The picture is cut at the edges of its area, so that an enlarged picture never
 * covers the bar or the caption. A file that is missing or cannot be decoded gives a quiet message instead.
 *
 * [title] is read by the screen reader as the picture's description when there is no [caption].
 */
@Composable
fun PictureViewer(path: String, title: String, caption: String?, onClose: () -> Unit, modifier: Modifier = Modifier) {
    // The system's back closes the viewer: it is part of what the viewer is, so that a screen that shows it cannot forget it.
    BackHandler(onBack = onClose)
    // One state per picture: another picture never starts at the zoom of the one before.
    key(path) { PictureViewerContent(path, title, caption, onClose, modifier, release = ::releaseBitmapLater) { width -> decodePictureForViewer(path, width) } }
}

/**
 * The same view for a picture that is not a file: [key] says which picture it is (another key starts again at the whole picture),
 * and [load] makes the bitmap once the width of the view is known, in pixels. The viewer owns the bitmap it is given and frees it
 * when it goes, so [load] must hand over a bitmap that nothing else keeps; null shows the quiet message of a picture that is missing.
 */
@Composable
fun PictureViewer(key: Any, title: String, caption: String?, onClose: () -> Unit, modifier: Modifier = Modifier, load: suspend (areaWidthPx: Int) -> Bitmap?) {
    BackHandler(onBack = onClose)
    key(key) { PictureViewerContent(key, title, caption, onClose, modifier, release = ::releaseBitmapLater, load = load) }
}

/** [PictureViewer] with the freeing of the bitmap passed in, so that a test can see that it happens when the viewer goes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PictureViewerContent(
    path: Any,
    title: String,
    caption: String?,
    onClose: () -> Unit,
    modifier: Modifier,
    release: (Bitmap) -> Unit,
    load: suspend (areaWidthPx: Int) -> Bitmap?,
) {
    var area by remember { mutableStateOf(IntSize.Zero) }
    var image by remember(path) { mutableStateOf<ViewerImage>(ViewerImage.Loading) }
    val scope = rememberCoroutineScope()

    // Decoded once the size of the view is known (the sample size depends on it); a rotation decodes again.
    LaunchedEffect(path, area.width) {
        if (area.width <= 0) return@LaunchedEffect
        val bitmap = load(area.width)
        image = if (bitmap != null) ViewerImage.Ready(bitmap) else ViewerImage.Failed
    }
    val ready = image as? ViewerImage.Ready
    DisposableEffect(ready?.bitmap) {
        val bitmap = ready?.bitmap
        onDispose { if (bitmap != null) release(bitmap) }
    }

    val maxScale =
        if (ready != null && area.width > 0 && area.height > 0) {
            ViewerZoom.maxUsefulZoom(ready.bitmap.width.toFloat(), ready.bitmap.height.toFloat(), area.width.toFloat(), area.height.toFloat())
        } else {
            ViewerZoom.MAX_ZOOM_FLOOR
        }
    val contentSize = if (ready != null) Size(ready.bitmap.width.toFloat(), ready.bitmap.height.toFloat()) else Size.Zero
    val zoomState = rememberZoomState(maxScale = maxScale, contentSize = contentSize)
    val centre = Offset(area.width / 2f, area.height / 2f)
    val zoom = zoomState.scale

    Surface(modifier.fillMaxSize().testTag(PictureViewerTags.ROOT), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onClose, modifier = Modifier.size(48.dp).testTag(PictureViewerTags.CLOSE)) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.ui_zoom_viewer_close))
                    }
                },
                actions = {
                    IconButton(
                        onClick = { scope.launch { zoomState.changeScale(ViewerZoom.stepOut(zoomState.scale), centre) } },
                        enabled = ready != null && zoom > ViewerZoom.WHOLE_TOLERANCE,
                        modifier = Modifier.size(48.dp).testTag(PictureViewerTags.ZOOM_OUT),
                    ) {
                        Icon(Icons.Filled.ZoomOut, contentDescription = stringResource(R.string.ui_zoom_viewer_zoom_out))
                    }
                    IconButton(
                        onClick = { scope.launch { zoomState.changeScale(ViewerZoom.stepIn(zoomState.scale, zoomState.maxScale), centre) } },
                        enabled = ready != null && zoom < maxScale - 0.01f,
                        modifier = Modifier.size(48.dp).testTag(PictureViewerTags.ZOOM_IN),
                    ) {
                        Icon(Icons.Filled.ZoomIn, contentDescription = stringResource(R.string.ui_zoom_viewer_zoom_in))
                    }
                    IconButton(
                        onClick = { scope.launch { zoomState.changeScale(1f, centre) } },
                        enabled = ready != null && zoom > 1f,
                        modifier = Modifier.size(48.dp).testTag(PictureViewerTags.FIT),
                    ) {
                        Icon(Icons.Filled.FitScreen, contentDescription = stringResource(R.string.ui_zoom_viewer_fit))
                    }
                },
            )
            // Clipped: an enlarged picture is cut at the edges of its area, and must neither draw over the bar and the caption nor
            // catch the touches meant for their buttons.
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().onSizeChanged { area = it }, contentAlignment = Alignment.Center) {
                when (val current = image) {
                    ViewerImage.Loading -> Placeholder(Icons.Filled.ImageIcon, stringResource(R.string.ui_zoom_viewer_loading), PictureViewerTags.LOADING, message = null)
                    ViewerImage.Failed ->
                        Placeholder(Icons.Filled.BrokenImage, null, PictureViewerTags.ERROR, message = stringResource(R.string.ui_zoom_viewer_error))
                    is ViewerImage.Ready -> {
                        val bitmap = current.bitmap
                        val description = caption?.takeIf { it.isNotBlank() } ?: title
                        val state =
                            if (zoom > ViewerZoom.WHOLE_TOLERANCE) {
                                stringResource(R.string.ui_zoom_viewer_state, ViewerZoom.percent(zoom))
                            } else {
                                ""
                            }
                        val fill = ViewerZoom.fillZoom(area.width.toFloat(), area.height.toFloat(), bitmap.width.toFloat(), bitmap.height.toFloat())
                        Box(
                            Modifier
                                .fillMaxSize()
                                .zoomable(
                                    zoomState,
                                    onDoubleTap = { position ->
                                        zoomState.changeScale(ViewerZoom.doubleTapTarget(zoomState.scale, fill, zoomState.maxScale), position)
                                    },
                                )
                                .testTag(PictureViewerTags.IMAGE)
                                .semantics {
                                    role = Role.Image
                                    contentDescription = description
                                    if (state.isNotEmpty()) stateDescription = state
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            // The picture sits on a white card when it has transparency: a diagram drawn for white paper is
                            // unreadable on the dark theme otherwise. The card has the picture's own shape and zooms with it.
                            val ratio = bitmap.width.toFloat() / bitmap.height.toFloat()
                            Image(
                                bitmap = remember(bitmap) { bitmap.asImageBitmap() },
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                filterQuality = FilterQuality.Medium,
                                modifier =
                                    Modifier
                                        .then(if (ratio.isFinite() && ratio > 0f) Modifier.aspectRatio(ratio) else Modifier)
                                        .then(if (bitmap.hasAlpha()) Modifier.background(Color.White) else Modifier),
                            )
                        }
                    }
                }
            }
            CaptionStrip(caption = caption, showHint = ready != null && zoom <= ViewerZoom.WHOLE_TOLERANCE)
        }
    }
}

@Composable
private fun Placeholder(icon: ImageVector, description: String?, tag: String, message: String?) {
    Column(
        Modifier.padding(24.dp).testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            icon,
            contentDescription = description,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(48.dp),
        )
        if (message != null) {
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** The caption, and under it, while the picture is shown entire, one line that says what the fingers can do. */
@Composable
private fun CaptionStrip(caption: String?, showHint: Boolean) {
    val text = caption?.trim().orEmpty()
    if (text.isEmpty() && !showHint) {
        // Nothing to say under the picture: the picture still stops above the system's navigation bar.
        Spacer(Modifier.fillMaxWidth().windowInsetsBottomHeight(WindowInsets.navigationBars))
        return
    }
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (text.isNotEmpty()) {
                Text(
                    text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.heightIn(max = 140.dp).verticalScroll(rememberScrollState()).testTag(PictureViewerTags.CAPTION),
                )
            }
            if (showHint) {
                Text(
                    stringResource(R.string.ui_zoom_viewer_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
