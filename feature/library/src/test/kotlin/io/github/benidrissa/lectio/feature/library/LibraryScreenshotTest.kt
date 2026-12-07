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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportStage
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import org.junit.Rule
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
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("${name}_light")
        mode = ThemeMode.DARK
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("${name}_dark")
    }

    @Test
    fun emptyLibrary() = shoot("library_empty", FakeGraph(emptyList())) { LibraryScreen(onOpenDocument = {}) }

    @Test
    fun libraryWithDocuments() = shoot("library_documents", FakeGraph(variedLibrary())) { LibraryScreen(onOpenDocument = {}) }

    @Test
    fun filtersOpen() =
        shoot("library_filters", FakeGraph(variedLibrary()), before = { compose.onNodeWithTag(FiltersToggleTag).performClick() }) {
            LibraryScreen(onOpenDocument = {})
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
