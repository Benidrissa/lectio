package io.github.benidrissa.lectio.feature.document

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ImportWarning
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The whole sheet in one tall image, in both themes, to be looked at. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h1500dp-xhdpi")
class DocumentScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun shoot(
        name: String,
        graph: FakeGraph = FakeGraph(),
        documentId: String = Samples.ARTICLE_ID,
        before: () -> Unit = {},
    ) {
        var mode by mutableStateOf(ThemeMode.LIGHT)
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph) {
                LectioTheme(mode) {
                    DocumentScreen(documentId = documentId, onStart = {}, onOpenSources = {}, onBack = {})
                }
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
    fun understandAnArticle() = shoot("document_sheet")

    @Test
    fun retainWithTheFullRoutine() {
        val graph = FakeGraph()
        runBlocking { graph.useLast(Goal.RETAIN, 30) }
        graph.reviews.seed()
        shoot("document_sheet_routine", graph)
    }

    @Test
    fun triageInFiveMinutes() {
        val graph = FakeGraph()
        runBlocking { graph.useLast(Goal.TRIAGE, 5) }
        shoot("document_sheet_triage", graph)
    }

    @Test
    fun aNovel() = shoot("document_sheet_novel", documentId = Samples.NOVEL_ID)

    @Test
    fun scannedWithWarningsAndAnUnfinishedSession() {
        val scanned =
            Samples.article().copy(
                id = "scan",
                warnings = setOf(ImportWarning.OCR_USED, ImportWarning.OCR_LOW_QUALITY),
                format = io.github.benidrissa.lectio.model.DocFormat.PDF_SCANNED,
                stats = Samples.article().stats.copy(wordCount = 9_000),
            )
        val graph = FakeGraph(listOf(scanned))
        runBlocking { graph.leaveUnfinishedSession("scan") }
        shoot("document_sheet_scanned", graph, "scan")
    }
}

/** What the person first sees on a phone: the top of the sheet and the bar of « Commencer ». */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class DocumentPhoneScreenshotTest {
    @get:Rule val compose = createComposeRule()

    @Composable
    private fun Host(mode: ThemeMode, graph: FakeGraph) {
        CompositionLocalProvider(LocalGraph provides graph) {
            LectioTheme(mode) { DocumentScreen(documentId = Samples.ARTICLE_ID, onStart = {}, onOpenSources = {}, onBack = {}) }
        }
    }

    @Test
    fun firstScreen() {
        var mode by mutableStateOf(ThemeMode.LIGHT)
        val graph = FakeGraph()
        compose.setContent { Host(mode, graph) }
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("document_phone_light")
        mode = ThemeMode.DARK
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("document_phone_dark")
    }

    @Test
    fun scrolledToTheSuggestion() {
        var mode by mutableStateOf(ThemeMode.LIGHT)
        val graph = FakeGraph()
        compose.setContent { Host(mode, graph) }
        compose.waitForIdle()
        compose.onNodeWithTag(ModifyButtonTag).performScrollTo()
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("document_phone_bottom_light")
        mode = ThemeMode.DARK
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("document_phone_bottom_dark")
    }
}

/** The "Modifier" panel, in a viewport tall enough to show the whole sheet with the panel open. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h2300dp-xhdpi")
class DocumentModifyScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun shoot(name: String, graph: FakeGraph, before: () -> Unit) {
        var mode by mutableStateOf(ThemeMode.LIGHT)
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph) {
                LectioTheme(mode) { DocumentScreen(documentId = Samples.ARTICLE_ID, onStart = {}, onOpenSources = {}, onBack = {}) }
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
    fun theModifyPanel() {
        val graph = FakeGraph()
        runBlocking { graph.useLast(Goal.RETAIN, 30) }
        shoot("document_modify", graph) { compose.onNodeWithTag(ModifyButtonTag).performScrollTo().performClick() }
    }

    @Test
    fun theModifyPanelWithAnEditedPlan() {
        shoot("document_modify_edited", FakeGraph()) {
            compose.onNodeWithTag(ModifyButtonTag).performScrollTo().performClick()
            compose.onNodeWithTag(RecallSwitchTag).performScrollTo().performClick()
            compose.onNodeWithTag(PrequestionsSwitchTag).performScrollTo().performClick()
        }
    }
}
