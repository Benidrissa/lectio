package io.github.benidrissa.lectio.feature.library

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.graphics.Color
import io.github.benidrissa.lectio.model.CoverCandidate
import io.github.benidrissa.lectio.model.CoverSearch
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportStage
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import org.junit.Rule
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Renders each screen in the light and the dark theme into build/screenshots, to be looked at. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class LibraryScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun shoot(name: String, graph: FakeGraph = FakeGraph(), before: () -> Unit = {}, content: @Composable () -> Unit) {
        var mode by mutableStateOf(ThemeMode.LIGHT)
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph) {
                LectioTheme(mode) { content() }
            }
        }
        compose.waitForIdle()
        before()
        settle()
        compose.onRoot().saveScreenshot("${name}_light")
        mode = ThemeMode.DARK
        settle()
        compose.onRoot().saveScreenshot("${name}_dark")
    }

    /** Lets the pictures of the covers be read: that happens off the main thread, which idling alone does not wait for. */
    private fun settle() {
        repeat(8) {
            compose.waitForIdle()
            Thread.sleep(25)
        }
        compose.waitForIdle()
    }

    private val covers = File(System.getProperty("java.io.tmpdir"), "lectio-cover-shots").apply { deleteRecursively() }

    /** The varied library, where two documents have a picture for a cover, as an imported PDF or EPUB does. */
    private fun libraryWithPictures() =
        variedLibrary().map {
            when (it.id) {
                Samples.ARTICLE_ID -> it.copy(coverPath = coverFile(covers, "article", Color.rgb(24, 66, 120)))
                Samples.NOVEL_ID -> it.copy(coverPath = coverFile(covers, "novel", Color.rgb(246, 244, 238)))
                else -> it
            }
        }

    /** A shelf of course books, enough of them for the search field to appear and for three rows of covers. */
    private fun shelfOfTextbooks() =
        listOf("Statistiques pour la gestion", "Finance d'entreprise", "Comptabilité analytique", "Microéconomie", "Droit des affaires", "Analyse de données")
            .mapIndexed { index, title ->
                Samples.article().copy(
                    id = "manuel-$index",
                    title = title,
                    author = "Collectif",
                    docType = DocType.TEXTBOOK,
                    detectedType = DocType.TEXTBOOK,
                    progress = listOf(0.29f, 0.18f, 0f, 0.64f, 0f, 0.07f)[index],
                    addedAt = 1_700_000_900_000 - index,
                    lastOpenedAt = null,
                    coverPath =
                        if (index == 2) {
                            null
                        } else {
                            coverFile(covers, "manuel-$index", Color.HSVToColor(floatArrayOf(index * 55f, if (index == 1) 0.04f else 0.6f, if (index == 1) 0.97f else 0.55f)))
                        },
                )
            } + libraryWithPictures()

    @Test
    fun emptyLibrary() = shoot("library_empty", FakeGraph(emptyList())) { LibraryScreen(onOpenDocument = {}) }

    @Test
    fun libraryWithDocuments() = shoot("library_documents", FakeGraph(libraryWithPictures())) { LibraryScreen(onOpenDocument = {}) }

    @Test
    fun libraryAsList() = shoot("library_list", FakeGraph(libraryWithPictures()).shownAsList()) { LibraryScreen(onOpenDocument = {}) }

    @Test
    fun shelfOfCourseBooks() = shoot("library_shelf", FakeGraph(shelfOfTextbooks())) { LibraryScreen(onOpenDocument = {}) }

    @Test
    fun actionsOfACover() =
        shoot(
            "library_cover_actions",
            FakeGraph(libraryWithPictures()),
            before = { compose.onNodeWithTag(documentRowTag(Samples.NOVEL_ID)).performTouchInput { longClick() } },
        ) {
            LibraryScreen(onOpenDocument = {})
        }

    @Test
    fun filtersOpen() =
        shoot("library_filters", FakeGraph(variedLibrary()), before = { compose.onNodeWithTag(FiltersToggleTag).performClick() }) {
            LibraryScreen(onOpenDocument = {})
        }

    @Test
    fun coverSheetChoices() =
        shoot("library_cover_sheet") {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(top = 300.dp),
                    shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                    color = MaterialTheme.colorScheme.surface,
                    shadowElevation = 6.dp,
                ) {
                    CoverSheetContent(articleWithOriginal().copy(coverChosen = true), FakeGraph().covers, CoverActions(), modifier = Modifier.padding(top = 16.dp))
                }
            }
        }

    @Test
    fun coverSheetPages() {
        val graph = FakeGraph(listOf(articleWithOriginal()))
        graph.covers.pagePicture = { if (it == 5) null else pagePicture(it) }
        shoot("library_cover_pages") {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                CoverSheetContent(articleWithOriginal(), graph.covers, CoverActions(), initialPage = CoverPage.PAGES, modifier = Modifier.padding(top = 16.dp))
            }
        }
    }

    @Test
    fun coverSheetSearchNote() =
        shoot("library_cover_search_note") {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                CoverSheetContent(articleWithOriginal(), FakeGraph().covers, CoverActions(), initialPage = CoverPage.SEARCH, modifier = Modifier.padding(top = 16.dp))
            }
        }

    @Test
    fun coverSheetSearchResults() {
        val graph = FakeGraph()
        graph.covers.searchResult =
            CoverSearch.Found(
                listOf(
                    CoverCandidate("1", "Statistiques pour la gestion", "Collectif", 2019),
                    CoverCandidate("2", "Statistiques pour la gestion : exercices corrigés", "M. Durand, L. Petit", 2015),
                    CoverCandidate("3", "Statistique", null, null),
                    CoverCandidate("4", "Statistiques appliquées", "A. Martin", 2008),
                ),
                byIsbn = false,
            )
        graph.covers.candidatePicture = { if (it.id == "3") null else pagePicture(it.id.toInt()) }
        shoot("library_cover_search_results") {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                CoverSheetContent(
                    articleWithOriginal(),
                    graph.covers,
                    CoverActions(),
                    initialPage = CoverPage.SEARCH,
                    searchNoteSeen = true,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
        }
    }

    @Test
    fun importSheetChoices() =
        shoot("library_import_sheet") {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(top = 160.dp),
                    shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                    color = MaterialTheme.colorScheme.surface,
                    shadowElevation = 6.dp,
                ) {
                    ImportSheetContent(onPickFile = {}, onRequest = {}, modifier = Modifier.padding(top = 16.dp))
                }
            }
        }

    @Test
    fun importSheetLink() =
        shoot("library_import_link") {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                ImportSheetContent(onPickFile = {}, onRequest = {}, initialPage = ImportPage.LINK, modifier = Modifier.padding(top = 16.dp))
            }
        }

    @Test
    fun importSheetText() =
        shoot("library_import_text") {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                ImportSheetContent(onPickFile = {}, onRequest = {}, initialPage = ImportPage.TEXT, modifier = Modifier.padding(top = 16.dp))
            }
        }

    @Test
    fun importFailure() =
        shoot("library_import_failure") {
            val failed = ImportUiState.Failed(ImportRequest.FromUri("content://x/1"), ImportError.DRM_PROTECTED, null)
            LibraryContent(stateOfLibrary(variedLibrary(), failed), LibraryActions(), remember { SnackbarHostState() })
        }

    @Test
    fun importFailureWithRetry() =
        shoot("library_import_failure_network") {
            val failed = ImportUiState.Failed(ImportRequest.FromUrl("https://exemple.org/a.pdf"), ImportError.NETWORK, "Délai dépassé")
            LibraryContent(stateOfLibrary(emptyList(), failed), LibraryActions(), remember { SnackbarHostState() })
        }

    @Test
    fun importInProgress() =
        shoot("library_import_progress") {
            val running = ImportUiState.Running(ImportRequest.FromUri("content://x/1"), ImportStage.OCR, 0.42f)
            LibraryContent(stateOfLibrary(variedLibrary(), running), LibraryActions(), remember { SnackbarHostState() })
        }
}
