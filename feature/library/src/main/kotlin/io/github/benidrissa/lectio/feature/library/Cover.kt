package io.github.benidrissa.lectio.feature.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.ui.label
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Decoded covers, kept for the length of the process so that scrolling back does not decode them again. The room is counted in
 * kilobytes, not in pictures: a cover of the grid weighs several times one of the list.
 */
private object CoverCache {
    private val cache =
        object : LruCache<String, ImageBitmap>(cacheKilobytes()) {
            override fun sizeOf(key: String, value: ImageBitmap): Int = maxOf(1, value.asAndroidBitmap().byteCount / 1024)
        }

    fun get(key: String): ImageBitmap? = cache.get(key)

    fun put(key: String, image: ImageBitmap) {
        cache.put(key, image)
    }

    /** An eighth of what the app may use, between 4 and 32 megabytes. */
    private fun cacheKilobytes(): Int = (Runtime.getRuntime().maxMemory() / 1024 / 8).coerceIn(4L * 1024, 32L * 1024).toInt()
}

/** The picture of the file at [path], about [widthPx] wide. Null when there is no such file or it is not a picture. */
private fun decodeCover(path: String, widthPx: Int): ImageBitmap? {
    return try {
        val file = File(path)
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= widthPx) sample *= 2
        val decoded = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        // Halving rarely lands on the width asked for. What is left over is scaled away, so that a screenful of covers stays light.
        val fitted =
            if (decoded.width > widthPx * 5 / 4) {
                val height = maxOf(1, (decoded.height.toLong() * widthPx / decoded.width).toInt())
                Bitmap.createScaledBitmap(decoded, widthPx, height, true).also { if (it !== decoded) decoded.recycle() }
            } else {
                decoded
            }
        fitted.asImageBitmap()
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }
}

/** What a cover shows: nothing yet while its picture is read, the picture, or the generated cover when there is no picture. */
private sealed interface CoverState {
    data object Reading : CoverState

    data class Picture(val image: ImageBitmap) : CoverState

    data object Generated : CoverState
}

/** From this width on, the letters of a generated cover are drawn larger: it is a cover of the grid, not of a line of the list. */
private val LargeCoverWidth = 88.dp

/**
 * The cover of a document: its own picture when there is one, else a generated cover, a tinted card with the format and the
 * first letters of the title. Decorative: the title is always written next to it.
 */
@Composable
internal fun DocumentCover(document: DocumentInfo, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.clearAndSetSemantics { },
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val path = document.coverPath
            // The picture is read at the size it is shown at: the same cover is small in the list and large in the grid.
            val widthPx = coverDecodeWidth(constraints.maxWidth)
            val key = path?.let { "$it@$widthPx" }
            val state by produceState<CoverState>(initialValue = initialCover(key), key1 = key) {
                value =
                    if (path == null || key == null) {
                        CoverState.Generated
                    } else {
                        val known = CoverCache.get(key)
                        val image = known ?: withContext(Dispatchers.IO) { decodeCover(path, widthPx) }?.also { CoverCache.put(key, it) }
                        if (image != null) CoverState.Picture(image) else CoverState.Generated
                    }
            }
            when (val shown = state) {
                is CoverState.Picture ->
                    Image(bitmap = shown.image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                CoverState.Generated -> GeneratedCover(document, large = maxWidth >= LargeCoverWidth)
                // The plain card for the instant the picture takes to come: letters that flash before a picture would only distract.
                CoverState.Reading -> Unit
            }
        }
    }
}

private fun initialCover(key: String?): CoverState =
    if (key == null) CoverState.Generated else CoverCache.get(key)?.let { CoverState.Picture(it) } ?: CoverState.Reading

@Composable
private fun GeneratedCover(document: DocumentInfo, large: Boolean) {
    val (background, content) = coverColors(document.docType)
    Box(Modifier.fillMaxSize().background(background)) {
        // A darker strip on the left edge reads as the spine of a book.
        Box(Modifier.fillMaxHeight().width(if (large) 8.dp else 6.dp).background(content.copy(alpha = 0.18f)))
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(start = if (large) 16.dp else 12.dp, end = 6.dp, top = if (large) 10.dp else 8.dp, bottom = if (large) 10.dp else 8.dp),
            verticalArrangement = if (large) Arrangement.Top else Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.Start,
        ) {
            Text(
                text = document.format.label(),
                color = content.copy(alpha = 0.85f),
                fontSize = if (large) 12.sp else 10.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Clip,
                lineHeight = if (large) 14.sp else 12.sp,
            )
            // On a cover of the grid the letters stand in the middle: the bottom corner is where the progress is written.
            if (large) Spacer(Modifier.weight(1f))
            Text(
                text = coverInitials(document.title),
                color = content,
                fontSize = if (large) 34.sp else 24.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                textAlign = TextAlign.Start,
            )
            if (large) Spacer(Modifier.weight(1.4f))
        }
    }
}

/** Background and text colours of a generated cover, one family per kind of document, taken from the theme so both modes read well. */
@Composable
private fun coverColors(type: DocType): Pair<Color, Color> {
    val scheme = MaterialTheme.colorScheme
    return when (type) {
        DocType.SCIENTIFIC_ARTICLE -> scheme.primaryContainer to scheme.onPrimaryContainer
        DocType.TEXTBOOK -> scheme.secondaryContainer to scheme.onSecondaryContainer
        DocType.REPORT -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        DocType.ESSAY -> scheme.secondary to scheme.onSecondary
        DocType.NARRATIVE -> scheme.tertiary to scheme.onTertiary
        DocType.UNKNOWN -> scheme.surfaceVariant to scheme.onSurfaceVariant
    }
}
