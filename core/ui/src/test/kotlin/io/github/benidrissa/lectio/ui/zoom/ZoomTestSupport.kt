package io.github.benidrissa.lectio.ui.zoom

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.ui.LectioTheme
import java.io.File

/** Saves the node as a PNG under build/screenshots (the helper of the project's rules). */
internal fun SemanticsNodeInteraction.saveScreenshot(name: String) {
    val directory = File(System.getProperty("user.dir"), "build/screenshots").apply { mkdirs() }
    File(directory, "$name.png").outputStream().use { captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
}

private val SENTENCES =
    listOf(
        "La lecture attentive demande un texte que l'on peut régler à sa vue, sans perdre la ligne que l'on suit.",
        "Un paragraphe court.",
        "Quand la taille des lettres change, les lignes se coupent à nouveau pour rester dans la largeur de l'écran : rien ne déborde, rien n'oblige à faire glisser la page de côté.",
        "Les mots longs, comme anticonstitutionnellement ou électroencéphalographie, doivent pouvoir se couper ou passer à la ligne sans être tronqués.",
        "On retrouve la phrase que l'on lisait là où les doigts l'avaient laissée.",
        "Une phrase de longueur moyenne, ni trop brève ni trop étirée, pour varier la hauteur des blocs de la liste.",
    )

/** Deterministic French paragraphs of very different lengths: one to six sentences, each numbered. */
internal fun harnessParagraphs(count: Int): List<String> =
    List(count) { i ->
        val sentences = 1 + (i * 5) % 6
        "§$i. " + (0 until sentences).joinToString(" ") { k -> SENTENCES[(i + k * 3) % SENTENCES.size] }
    }

internal const val HARNESS_BASE_SP = 17f

/** What the reader's style does with the zoom, reduced to the part that matters here: size and line height both follow it. */
internal fun harnessStyle(scale: Float): TextStyle =
    TextStyle(fontSize = (HARNESS_BASE_SP * scale).sp, lineHeight = (HARNESS_BASE_SP * scale * 1.5f).sp)

internal class RecordingListener : PinchListener {
    var begins = 0
    var updates = 0
    var pauses = 0
    var ends = 0
    var ratio = 1f
    var lastCentroid = Offset.Zero

    override fun onBegin(centroid: Offset) {
        begins++
        lastCentroid = centroid
    }

    override fun onUpdate(zoomChange: Float, centroid: Offset) {
        updates++
        ratio *= zoomChange
        lastCentroid = centroid
    }

    override fun onPause(centroid: Offset) {
        pauses++
    }

    override fun onEnd(centroid: Offset) {
        ends++
    }
}

/** A box that carries the pinch detector over a plain list of paragraphs: the lowest level at which the detector can be tested. */
@Composable
internal fun GestureHarness(
    paragraphs: List<String>,
    listState: LazyListState,
    listener: PinchListener,
    onClick: (Int) -> Unit = {},
    tuning: PinchTuning = PinchTuning(),
) {
    LectioTheme(ThemeMode.LIGHT) {
        Box(Modifier.fillMaxSize().testTag("harness").reflowPinch(true, listener, tuning)) {
            LazyColumn(Modifier.fillMaxSize().testTag("list"), state = listState) {
                items(paragraphs.size) { i ->
                    Text(
                        paragraphs[i],
                        style = harnessStyle(1f),
                        modifier = Modifier.fillMaxWidth().clickable { onClick(i) }.padding(16.dp).testTag("p$i"),
                    )
                }
            }
        }
    }
}

/** A list under `reflowWheel` alone: what the wheel and the touch pad hand over, and whether the list still scrolls. */
@Composable
internal fun WheelHarness(
    paragraphs: List<String>,
    listState: LazyListState,
    steps: MutableList<Int>,
    scales: MutableList<Float>,
) {
    LectioTheme(ThemeMode.LIGHT) {
        Box(Modifier.fillMaxSize().testTag("harness").reflowWheel(true, { steps += it }, { factor, _ -> scales += factor })) {
            LazyColumn(Modifier.fillMaxSize(), state = listState) {
                items(paragraphs.size) { i -> Text(paragraphs[i], style = harnessStyle(1f), modifier = Modifier.padding(16.dp)) }
            }
        }
    }
}

/**
 * What the reader does around its list, as closely as this module can imitate it: an outer box with the zoom input and a focus, a
 * lazy list with content padding for the bars, blocks that register with the controller, a style built from the committed zoom,
 * a clickable block and the badge.
 */
@Composable
internal fun ReaderHarness(
    paragraphs: List<String>,
    listState: LazyListState,
    mode: ThemeMode = ThemeMode.LIGHT,
    initialScale: Float = 1f,
    pinchEnabled: Boolean = true,
    focusRequester: FocusRequester? = null,
    persisted: MutableList<Float>? = null,
    columnCap: Boolean = false,
    /** What the style resolver believes the size is, relative to what the text really gets: 1 is right, anything else is a wrong plan. */
    resolverSkew: Float = 1f,
    /** Every n-th block is a picture-like box whose height follows the zoom (0: none). */
    pictureEvery: Int = 0,
    /** A tall area under every text, outside the registry, as the translation under the original is in the reader (false: none). */
    areaUnderText: Boolean = false,
    onClick: (Int) -> Unit = {},
    onController: (ReaderZoomController) -> Unit = {},
) {
    LectioTheme(mode) {
        val density = LocalDensity.current
        val screenWidthPx = with(density) { LocalConfiguration.current.screenWidthDp.dp.roundToPx() }
        val sidePadding = 16.dp
        // The reader keeps its column to 34 em: on a wide screen the column is narrower than the screen, and it widens with the zoom.
        // The controller must be told, or its off-screen layout would use the old width.
        fun columnPx(scale: Float, listWidthPx: Int): Int =
            if (!columnCap) listWidthPx else minOf(listWidthPx, with(density) { TextZoom.maxColumnDp(HARNESS_BASE_SP * scale).dp.roundToPx() })
        val controller =
            rememberReaderZoomController(
                listState = listState,
                initialScale = initialScale,
                styles = { _, scale -> harnessStyle(scale * resolverSkew) },
                persist = { persisted?.add(it) },
                constraintsFor = { _, scale, old ->
                    if (!columnCap) {
                        old
                    } else {
                        old.copy(maxWidth = columnPx(scale, screenWidthPx) - with(density) { (sidePadding * 2).roundToPx() })
                    }
                },
            )
        SideEffect { onController(controller) }
        val style = harnessStyle(controller.zoom.committed)
        Box(
            Modifier
                .fillMaxSize()
                .testTag("harness")
                .reflowZoomInput(controller, pinchEnabled)
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .focusable(),
        ) {
            LazyColumn(
                Modifier.fillMaxSize().reflowList(controller).reflowAccessibilityActions(controller).testTag("list"),
                state = listState,
                contentPadding = PaddingValues(top = 60.dp, bottom = 40.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                items(paragraphs.size, key = { it }) { i ->
                    if (pictureEvery > 0 && i % pictureEvery == 0) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = sidePadding, vertical = 6.dp)
                                .height((150f * controller.zoom.committed).dp)
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .testTag("p$i"),
                        )
                        return@items
                    }
                    val tracker = rememberBlockTracker(controller.registry, i)
                    Column {
                        Text(
                            paragraphs[i],
                            style = style,
                            onTextLayout = tracker::onTextLayout,
                            modifier =
                                // The cap first, then "as wide as allowed": the other way round, the full width would be imposed on the cap.
                                (if (columnCap) Modifier.widthIn(max = TextZoom.maxColumnDp(HARNESS_BASE_SP * controller.zoom.committed).dp) else Modifier)
                                    .fillMaxWidth()
                                    .clickable { onClick(i) }
                                    .padding(horizontal = sidePadding, vertical = 6.dp)
                                    .then(tracker.modifier)
                                    .testTag("p$i"),
                        )
                        if (areaUnderText) {
                            Box(Modifier.fillMaxWidth().height((200f * controller.zoom.committed).dp).background(MaterialTheme.colorScheme.surfaceVariant).testTag("under$i"))
                        }
                    }
                }
            }
            ZoomBadge(controller.zoom, Modifier.align(Alignment.TopCenter).padding(top = 12.dp))
        }
    }
}

/** A picture with a grid, a gradient and a few shapes, so that zooming in shows something and a wrong crop shows up. */
internal fun writePicture(file: File, width: Int, height: Int, transparent: Boolean = false): File {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    if (!transparent) {
        paint.color = AndroidColor.rgb(235, 240, 245)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }
    paint.color = AndroidColor.rgb(31, 94, 122)
    paint.strokeWidth = 2f
    var x = 0
    while (x < width) {
        canvas.drawLine(x.toFloat(), 0f, x.toFloat(), height.toFloat(), paint)
        x += width / 8
    }
    var y = 0
    while (y < height) {
        canvas.drawLine(0f, y.toFloat(), width.toFloat(), y.toFloat(), paint)
        y += height / 6
    }
    paint.color = AndroidColor.rgb(165, 70, 26)
    canvas.drawCircle(width * 0.3f, height * 0.4f, height * 0.18f, paint)
    paint.color = AndroidColor.rgb(27, 122, 62)
    canvas.drawRect(width * 0.55f, height * 0.25f, width * 0.85f, height * 0.7f, paint)
    paint.color = AndroidColor.BLACK
    paint.textSize = height * 0.1f
    canvas.drawText("Figure 3", width * 0.08f, height * 0.9f, paint)
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    bitmap.recycle()
    return file
}
