package io.github.benidrissa.lectio.feature.document

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import java.util.Locale

/** Decoded covers, kept for the length of the process so that scrolling back does not decode them again. */
private object CoverCache {
    private val cache = LruCache<String, ImageBitmap>(32)

    fun get(key: String): ImageBitmap? = cache.get(key)

    fun put(key: String, image: ImageBitmap) {
        cache.put(key, image)
    }
}

private const val CoverTargetWidthPx = 240

private fun decodeCover(path: String): ImageBitmap? {
    return try {
        val file = File(path)
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= CoverTargetWidthPx) sample *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }
}

/**
 * The cover of a document: its own picture when there is one, else a generated cover, a tinted card with the format and the
 * first letters of the title. Decorative: the title is always written next to it.
 */
@Composable
internal fun DocumentCover(document: DocumentInfo, modifier: Modifier = Modifier) {
    val path = document.coverPath
    val picture by produceState<ImageBitmap?>(initialValue = path?.let { CoverCache.get(it) }, key1 = path) {
        if (path == null) {
            value = null
        } else if (value == null) {
            val decoded = withContext(Dispatchers.IO) { decodeCover(path) }
            if (decoded != null) CoverCache.put(path, decoded)
            value = decoded
        }
    }
    val shape = RoundedCornerShape(10.dp)
    Surface(
        modifier = modifier.clearAndSetSemantics { },
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        val image = picture
        if (image != null) {
            Image(bitmap = image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            GeneratedCover(document)
        }
    }
}

@Composable
private fun GeneratedCover(document: DocumentInfo) {
    val (background, content) = coverColors(document.docType)
    Box(Modifier.fillMaxSize().background(background)) {
        // A darker strip on the left edge reads as the spine of a book.
        Box(Modifier.fillMaxHeight().width(6.dp).background(content.copy(alpha = 0.18f)))
        Column(
            modifier = Modifier.fillMaxSize().padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.Start,
        ) {
            Text(
                text = document.format.label(),
                color = content.copy(alpha = 0.85f),
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Clip,
                lineHeight = 12.sp,
            )
            Text(
                text = coverInitials(document.title),
                color = content,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                textAlign = TextAlign.Start,
            )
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

private val nonWord = Regex("[^\\p{L}\\p{N}]+")
private val stopWords =
    setOf("le", "la", "les", "l", "un", "une", "des", "du", "de", "d", "et", "à", "au", "aux", "en", "the", "a", "an", "of")

/** The letters of a generated cover: the initials of the first two meaningful words ("La Route sous la pluie" gives "RS"). */
internal fun coverInitials(title: String): String {
    val words = title.split(nonWord).filter { it.isNotEmpty() }
    val meaningful = words.filter { it.lowercase(Locale.ROOT) !in stopWords }.ifEmpty { words }
    return when {
        meaningful.size >= 2 -> meaningful.take(2).joinToString("") { it.first().toString().uppercase(Locale.ROOT) }
        meaningful.size == 1 -> meaningful.first().take(2).uppercase(Locale.ROOT)
        else -> "L"
    }
}
