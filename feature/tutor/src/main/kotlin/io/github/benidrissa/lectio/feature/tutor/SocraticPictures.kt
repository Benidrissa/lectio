package io.github.benidrissa.lectio.feature.tutor

import android.content.ActivityNotFoundException
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.max

internal const val SocraticAttachTag = "socratic_attach"
internal const val SocraticAttachPhotoTag = "socratic_attach_photo"
internal const val SocraticAttachGalleryTag = "socratic_attach_gallery"
internal const val SocraticAttachDrawTag = "socratic_attach_draw"
internal const val SocraticDraftPictureTag = "socratic_draft_picture"
internal const val SocraticDetachTag = "socratic_detach"
internal const val SocraticPictureNoticeTag = "socratic_picture_notice"
internal const val SocraticDrawingTag = "socratic_drawing"
internal const val SocraticDrawingDoneTag = "socratic_drawing_done"
internal const val SocraticDrawingUndoTag = "socratic_drawing_undo"
internal const val SocraticDrawingClearTag = "socratic_drawing_clear"

internal fun socraticPictureTag(index: Int) = "socratic_picture_$index"

/**
 * Hands the camera the file it writes a photo into. The app has no access to the camera itself and asks for none: the phone's
 * own camera app takes the picture, and this is how it is told where to put it.
 */
class SocraticCaptureProvider : FileProvider()

/** Where a photo just taken and a drawing just made wait to be read: the app's own cache, emptied of what is a day old. */
internal fun captureFile(context: Context, extension: String): File {
    val directory = File(context.cacheDir, "socratic-capture").apply { mkdirs() }
    directory.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 24L * 60 * 60 * 1000) it.delete() }
    return File(directory, "${UUID.randomUUID()}.$extension")
}

/**
 * The button that joins a picture to the answer: a photo taken now, a picture of the phone, or a drawing made on the spot.
 * Neither the camera nor the pictures of the phone ask for a permission: the phone's own camera and picker do the work, and
 * hand over the one picture the person chose. [onAttach] gets its address and, when this screen wrote the file, the file.
 */
@Composable
internal fun AttachButton(enabled: Boolean, onAttach: (source: String, temporary: File?) -> Unit, onNoCamera: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var drawing by rememberSaveable { mutableStateOf(false) }
    // The file the camera is writing into, kept across the trip to the camera app and back.
    var capture by rememberSaveable { mutableStateOf<String?>(null) }
    val camera =
        rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
            val file = capture?.let { File(it) }
            capture = null
            if (taken && file != null && file.length() > 0) onAttach(Uri.fromFile(file).toString(), file) else file?.delete()
        }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) onAttach(uri.toString(), null) }
    Box(modifier) {
        IconButton(onClick = { menu = true }, enabled = enabled, modifier = Modifier.size(48.dp).testTag(SocraticAttachTag)) {
            Icon(Icons.Outlined.AddPhotoAlternate, contentDescription = stringResource(R.string.socratic_attach))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.socratic_attach_photo)) },
                leadingIcon = { Icon(Icons.Outlined.PhotoCamera, contentDescription = null) },
                modifier = Modifier.testTag(SocraticAttachPhotoTag),
                onClick = {
                    menu = false
                    val file = captureFile(context, "jpg")
                    capture = file.path
                    try {
                        camera.launch(FileProvider.getUriForFile(context, context.packageName + CAPTURE_AUTHORITY, file))
                    } catch (_: ActivityNotFoundException) {
                        // A phone without a camera app: the gallery and the drawing remain.
                        capture = null
                        file.delete()
                        onNoCamera()
                    } catch (_: IllegalArgumentException) {
                        capture = null
                        file.delete()
                        onNoCamera()
                    }
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.socratic_attach_gallery)) },
                leadingIcon = { Icon(Icons.Outlined.Image, contentDescription = null) },
                modifier = Modifier.testTag(SocraticAttachGalleryTag),
                onClick = {
                    menu = false
                    try {
                        gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    } catch (_: ActivityNotFoundException) {
                        onNoCamera()
                    }
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.socratic_attach_draw)) },
                leadingIcon = { Icon(Icons.Outlined.Draw, contentDescription = null) },
                modifier = Modifier.testTag(SocraticAttachDrawTag),
                onClick = {
                    menu = false
                    drawing = true
                },
            )
        }
    }
    if (drawing) {
        DrawingSheet(
            onDone = { bitmap ->
                drawing = false
                val file = captureFile(context, "png")
                val written =
                    try {
                        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    } catch (_: Exception) {
                        false
                    } finally {
                        bitmap.recycle()
                    }
                if (written) onAttach(Uri.fromFile(file).toString(), file) else file.delete()
            },
            onClose = { drawing = false },
        )
    }
}

internal const val CAPTURE_AUTHORITY = ".socratic.capture"

/** The picture that waits beside the field, with the button that takes it back. */
@Composable
internal fun DraftPictureRow(path: String, onDetach: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().testTag(SocraticDraftPictureTag), verticalAlignment = Alignment.CenterVertically) {
        LocalPicture(path, stringResource(R.string.socratic_picture_waiting), Modifier.size(72.dp).clip(RoundedCornerShape(10.dp)), crop = true)
        Spacer(Modifier.width(10.dp))
        Text(stringResource(R.string.socratic_picture_waiting), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        IconButton(onClick = onDetach, modifier = Modifier.size(48.dp).testTag(SocraticDetachTag)) {
            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.socratic_detach))
        }
    }
}

/** The picture of a message, in its bubble: small, and opened large by a touch. */
@Composable
internal fun AnswerPicture(path: String, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val open = stringResource(R.string.socratic_picture_open)
    LocalPicture(
        path,
        description = open,
        modifier = modifier.widthIn(max = 260.dp).heightIn(max = 220.dp).clip(RoundedCornerShape(10.dp)).clickable(onClickLabel = open, onClick = onOpen),
        crop = false,
    )
}

/** A picture kept in a file, decoded off the main thread at about the size it is shown at. Nothing is drawn while it loads, or if the file is gone. */
@Composable
private fun LocalPicture(path: String, description: String, modifier: Modifier, crop: Boolean) {
    val picture by produceState<ImageBitmap?>(initialValue = null, path) { value = withContext(Dispatchers.IO) { decodeSmall(path, THUMBNAIL_EDGE)?.asImageBitmap() } }
    val shown = picture
    if (shown != null) {
        Image(shown, contentDescription = description, modifier = modifier, contentScale = if (crop) ContentScale.Crop else ContentScale.Fit)
    } else {
        Box(modifier.size(72.dp).background(MaterialTheme.colorScheme.surfaceVariant))
    }
}

private const val THUMBNAIL_EDGE = 640

/** The picture at [path], no larger than about [edge] on its long side; null when it cannot be read. */
internal fun decodeSmall(path: String, edge: Int): Bitmap? =
    try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            null
        } else {
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= edge) sample *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }

/**
 * A sheet to draw an answer on, with a finger or a pen: black ink on white paper whatever the theme, since it is the picture
 * the tutor will be shown. Undo takes back the last stroke; nothing leaves the sheet until « Joindre ».
 */
@Composable
internal fun DrawingSheet(onDone: (Bitmap) -> Unit, onClose: () -> Unit) {
    // Each stroke is the points the finger went through, in the pixels of the sheet.
    val strokes = remember { mutableStateListOf<List<Offset>>() }
    var current by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val width = with(LocalDensity.current) { INK_DP.dp.toPx() }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().testTag(SocraticDrawingTag)) {
            Column(Modifier.systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.socratic_drawing_close)) }
                    Text(stringResource(R.string.socratic_drawing_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).semantics { heading() })
                    IconButton(onClick = { if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex) }, enabled = strokes.isNotEmpty(), modifier = Modifier.size(48.dp).testTag(SocraticDrawingUndoTag)) {
                        Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = stringResource(R.string.socratic_drawing_undo))
                    }
                    IconButton(onClick = { strokes.clear() }, enabled = strokes.isNotEmpty(), modifier = Modifier.size(48.dp).testTag(SocraticDrawingClearTag)) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = stringResource(R.string.socratic_drawing_clear))
                    }
                }
                val paper = stringResource(R.string.socratic_drawing_paper)
                Canvas(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White)
                        .onSizeChanged { size = it }
                        .semantics { contentDescription = paper }
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                current = listOf(down.position)
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) break
                                    // Every place the finger went through since the last look, not only the last one: a quick line stays a line.
                                    current = current + change.historical.map { it.position } + change.position
                                    change.consume()
                                }
                                if (current.isNotEmpty()) strokes.add(current)
                                current = emptyList()
                            }
                        },
                ) {
                    for (stroke in strokes + listOf(current)) {
                        if (stroke.isEmpty()) continue
                        if (stroke.size == 1) {
                            drawCircle(Color.Black, radius = width / 2, center = stroke[0])
                        } else {
                            val path = Path().apply {
                                moveTo(stroke[0].x, stroke[0].y)
                                for (i in 1 until stroke.size) lineTo(stroke[i].x, stroke[i].y)
                            }
                            drawPath(path, Color.Black, style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round))
                        }
                    }
                }
                Button(
                    onClick = { onDone(renderDrawing(strokes.toList(), size.width, size.height, width)) },
                    enabled = strokes.isNotEmpty() && size.width > 0 && size.height > 0,
                    modifier = Modifier.fillMaxWidth().padding(12.dp).heightIn(min = 48.dp).testTag(SocraticDrawingDoneTag),
                ) {
                    Text(stringResource(R.string.socratic_drawing_done))
                }
            }
        }
    }
}

private const val INK_DP = 3.5f

/** The long side of a drawing as a picture, in pixels: the sheet of a large screen is far more than a drawing needs. */
internal const val DRAWING_EDGE = 1600

/**
 * The drawing as a picture: [strokes] in black ink of [ink] pixels on a white sheet of [width] by [height], reduced when the
 * sheet is larger than [DRAWING_EDGE] on its long side. The caller owns the bitmap.
 */
internal fun renderDrawing(strokes: List<List<Offset>>, width: Int, height: Int, ink: Float): Bitmap {
    val scale = minOf(1f, DRAWING_EDGE.toFloat() / max(width, height).coerceAtLeast(1))
    val bitmap = Bitmap.createBitmap((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    canvas.drawColor(android.graphics.Color.WHITE)
    canvas.scale(scale, scale)
    val line =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = ink
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.BLACK }
    for (stroke in strokes) {
        if (stroke.isEmpty()) continue
        if (stroke.size == 1) {
            canvas.drawCircle(stroke[0].x, stroke[0].y, ink / 2, dot)
        } else {
            val path = android.graphics.Path()
            path.moveTo(stroke[0].x, stroke[0].y)
            for (i in 1 until stroke.size) path.lineTo(stroke[i].x, stroke[i].y)
            canvas.drawPath(path, line)
        }
    }
    return bitmap
}
