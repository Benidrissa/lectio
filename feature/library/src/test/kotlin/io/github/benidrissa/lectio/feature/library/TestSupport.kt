package io.github.benidrissa.lectio.feature.library

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.LibraryLayout
import io.github.benidrissa.lectio.model.ImportService
import io.github.benidrissa.lectio.model.SourceKind
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.flow.Flow
import java.io.File

internal fun SemanticsNodeInteraction.saveScreenshot(name: String) {
    val directory = File(System.getProperty("user.dir"), "build/screenshots").apply { mkdirs() }
    File(directory, "$name.png").outputStream().use { captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
}

/** An importer whose answer the test writes, to hold an import "in progress" or to make it end in a chosen way. */
internal class ScriptedImporter(private val script: () -> Flow<ImportProgress>) : ImportService {
    val calls = mutableListOf<ImportRequest>()

    override fun importUri(uri: String, source: SourceKind): Flow<ImportProgress> {
        calls += ImportRequest.FromUri(uri, source)
        return script()
    }

    override fun importUrl(url: String): Flow<ImportProgress> {
        calls += ImportRequest.FromUrl(url)
        return script()
    }

    override fun importText(title: String?, text: String): Flow<ImportProgress> {
        calls += ImportRequest.FromText(title, text)
        return script()
    }
}

/** A library with a variety of documents, to see lists, progress bars, finished marks and every kind of cover. */
internal fun variedLibrary(): List<DocumentInfo> {
    val article = Samples.article().copy(progress = 0.42f, lastOpenedAt = 1_700_000_500_000, sourceLabel = "duggan-payne-2009.pdf")
    val novel =
        Samples.novel().copy(
            finishedAt = 1_700_000_300_000,
            progress = 1f,
            source = SourceKind.DRIVE,
            stats = Samples.novel().stats.copy(wordCount = 54_000),
        )
    val report = Samples.report().copy(progress = 0.05f, addedAt = 1_700_000_100_000)
    val essay =
        Samples.article().copy(
            id = "doc-essai",
            title = "Pourquoi lire lentement",
            author = null,
            docType = io.github.benidrissa.lectio.model.DocType.ESSAY,
            detectedType = io.github.benidrissa.lectio.model.DocType.ESSAY,
            source = SourceKind.URL,
            addedAt = 1_700_000_050_000,
            stats = Samples.article().stats.copy(wordCount = 12_400),
        )
    return listOf(article, novel, report, essay)
}

/** The same app, on a device where the person chose the list: one line per document, with its author, its type and its ⋮ button. */
internal fun FakeGraph.shownAsList(): FakeGraph = apply { settings.state.value = settings.state.value.copy(libraryLayout = LibraryLayout.LIST) }

/**
 * A picture file to stand for the cover of a document: a coloured page with a darker band, [width] pixels wide. The import
 * stores the covers of real documents about 600 pixels wide.
 */
internal fun coverFile(directory: File, name: String, color: Int, width: Int = 600): String {
    val bitmap = Bitmap.createBitmap(width, width * 7 / 5, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    canvas.drawColor(color)
    val band = android.graphics.Paint().apply { this.color = android.graphics.Color.argb(90, 0, 0, 0) }
    canvas.drawRect(0f, bitmap.height * 0.12f, bitmap.width.toFloat(), bitmap.height * 0.34f, band)
    val file = File(directory.apply { mkdirs() }, "$name.jpg")
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    bitmap.recycle()
    return file.absolutePath
}

/** The sample article as an imported PDF is: it kept its original, of [pages] pages, so its pages can be offered as covers. */
internal fun articleWithOriginal(pages: Int = 30): DocumentInfo = Samples.article().copy(originalPath = "/nonexistent/original.pdf", pageCount = pages)

/** A small page as an encoded picture, as the cover service hands them: white paper, a band of "text" whose place depends on the page. */
internal fun pagePicture(page: Int): ByteArray {
    val bitmap = Bitmap.createBitmap(120, 168, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    canvas.drawColor(android.graphics.Color.WHITE)
    val ink = android.graphics.Paint().apply { color = android.graphics.Color.rgb(40, 40, 60) }
    val top = 20f + (page % 5) * 22f
    canvas.drawRect(16f, top, 104f, top + 14f, ink)
    canvas.drawRect(16f, top + 22f, 84f, top + 28f, ink)
    val bytes = java.io.ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, 85, bytes)
    bitmap.recycle()
    return bytes.toByteArray()
}

internal fun hasTestTagStartingWith(prefix: String): SemanticsMatcher =
    SemanticsMatcher("test tag starts with $prefix") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true }

/** The same app, with another importer. */
internal fun graphWith(base: LectioGraph, importer: ImportService): LectioGraph =
    object : LectioGraph by base {
        override val importer: ImportService = importer
    }

/** The state of a library tab holding [docs], as the view model would produce it. */
internal fun stateOfLibrary(
    docs: List<DocumentInfo>,
    import: ImportUiState = ImportUiState.Idle,
    filters: LibraryFilters = LibraryFilters(),
    layout: LibraryLayout = LibraryLayout.GRID,
): LibraryUiState =
    LibraryUiState(
        loading = false,
        totalCount = docs.size,
        items = docs.visibleIn(filters),
        filters = filters,
        layout = layout,
        typeCounts = docs.groupingBy { it.docType }.eachCount(),
        sourceCounts = docs.groupingBy { it.source }.eachCount(),
        import = import,
    )
