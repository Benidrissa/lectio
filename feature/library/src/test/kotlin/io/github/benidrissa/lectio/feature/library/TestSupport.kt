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
import io.github.benidrissa.lectio.model.ImportService
import io.github.benidrissa.lectio.model.SourceKind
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
): LibraryUiState =
    LibraryUiState(
        loading = false,
        totalCount = docs.size,
        items = docs.visibleIn(filters),
        filters = filters,
        typeCounts = docs.groupingBy { it.docType }.eachCount(),
        sourceCounts = docs.groupingBy { it.source }.eachCount(),
        import = import,
    )
