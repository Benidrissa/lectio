package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.TranslationAvailability
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.TranslationFailure
import io.github.benidrissa.lectio.model.TranslationHint
import io.github.benidrissa.lectio.model.TranslationPhase
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Saves PNGs of the translation's screens under `build/screenshots` (light and dark), to be looked at. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ReaderTranslationScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val id = Samples.ARTICLE_ID

    private fun show(graph: FakeGraph, theme: ThemeMode, startBlock: Int? = null) {
        graph.settings.state.value = graph.settings.state.value.copy(theme = theme, hintsSeen = graph.settings.state.value.hintsSeen + io.github.benidrissa.lectio.model.AppSettings.HINT_TRANSLATION_NOTE + io.github.benidrissa.lectio.model.AppSettings.HINT_TRANSLATION_USED)
        compose.setContent {
            Themed(graph, theme) {
                ReaderScreen(documentId = id, sessionId = null, onExit = {}, onOpenVoices = {}, onOpenSources = {}, onBack = {}, startBlock = startBlock)
            }
        }
        compose.waitForReader()
        compose.advance(900)
    }

    private fun shoot(name: String, theme: ThemeMode) {
        compose.advance(80)
        compose.onRoot().saveScreenshot("reader_tr_${name}_${theme.name.lowercase()}")
    }

    private fun both(body: (ThemeMode) -> Unit) = Unit

    private fun translated(graph: FakeGraph, display: TranslationDisplay) {
        runBlocking { graph.translator.setDisplay(id, display) }
    }

    private fun sheet(theme: ThemeMode) {
        val graph = FakeGraph()
        graph.translator.setSpent(id, 0.12)
        translated(graph, TranslationDisplay.TRANSLATION)
        show(graph, theme)
        compose.onNodeWithTag("reader_translation").performClick()
        compose.await { compose.exists("reader_tr_spent") }
        shoot("sheet", theme)
    }

    @Test fun sheetLight() = sheet(ThemeMode.LIGHT)

    @Test fun sheetDark() = sheet(ThemeMode.DARK)

    @Test fun sheetSepia() = sheet(ThemeMode.SEPIA)

    private fun setup(theme: ThemeMode) {
        val graph = FakeGraph()
        graph.translator.availability = TranslationAvailability(null, cloudReady = false, localReady = false, hint = TranslationHint.INSTALL_LOCAL_MODEL)
        show(graph, theme)
        compose.onNodeWithTag("reader_translation").performClick()
        compose.onNodeWithContentDescription("Affichage: Texte original").performClick()
        compose.onNodeWithText("La traduction remplace le texte").performClick()
        compose.await { compose.exists("reader_tr_key") }
        compose.onNodeWithTag("reader_tr_key").performTextInput("sk-ant-api03-exemple")
        shoot("setup", theme)
    }

    @Test fun setupLight() = setup(ThemeMode.LIGHT)

    @Test fun setupDark() = setup(ThemeMode.DARK)

    private fun translation(theme: ThemeMode) {
        val graph = FakeGraph()
        translated(graph, TranslationDisplay.TRANSLATION)
        show(graph, theme)
        compose.await { compose.exists("reader_tr_strip") }
        shoot("translation", theme)
    }

    @Test fun translationLight() = translation(ThemeMode.LIGHT)

    @Test fun translationDark() = translation(ThemeMode.DARK)

    @Test fun translationSepia() = translation(ThemeMode.SEPIA)

    private fun bothTexts(theme: ThemeMode) {
        val graph = FakeGraph()
        translated(graph, TranslationDisplay.BOTH)
        show(graph, theme)
        compose.await { compose.exists("reader_translated_under") }
        shoot("both", theme)
    }

    @Test fun bothLight() = bothTexts(ThemeMode.LIGHT)

    @Test fun bothDark() = bothTexts(ThemeMode.DARK)

    @Test fun bothSepia() = bothTexts(ThemeMode.SEPIA)

    private fun waiting(theme: ThemeMode) {
        val graph = FakeGraph()
        graph.translator.translateOnFollow = false
        translated(graph, TranslationDisplay.TRANSLATION)
        show(graph, theme, startBlock = 2)
        compose.await { graph.translator.sessions.isNotEmpty() }
        compose.runOnIdle {
            graph.translator.sessions.last().translateBlock(2)
            graph.translator.sessions.last().fail(4, TranslationFailure.CHECKS_FAILED)
            graph.translator.sessions.last().set(phase = TranslationPhase.WORKING, pendingBlocks = 3)
        }
        compose.await { compose.exists("reader_translation_failed") }
        shoot("waiting", theme)
    }

    @Test fun waitingLight() = waiting(ThemeMode.LIGHT)

    @Test fun waitingDark() = waiting(ThemeMode.DARK)

    private fun problem(theme: ThemeMode, problem: TranslationProblem, name: String) {
        val graph = FakeGraph()
        graph.translator.availability = TranslationAvailability(AiEngineKind.CLOUD, cloudReady = true, localReady = true, hint = TranslationHint.NONE)
        translated(graph, TranslationDisplay.TRANSLATION)
        show(graph, theme)
        compose.await { graph.translator.sessions.isNotEmpty() }
        compose.runOnIdle { graph.translator.sessions.last().set(phase = TranslationPhase.STOPPED, problem = problem, spentUsd = 2.03) }
        compose.await { compose.exists("reader_tr_problem") }
        shoot(name, theme)
    }

    @Test fun problemOfflineLight() = problem(ThemeMode.LIGHT, TranslationProblem.OFFLINE, "problem")

    @Test fun problemOfflineDark() = problem(ThemeMode.DARK, TranslationProblem.OFFLINE, "problem")

    @Test fun problemSpendingLight() = problem(ThemeMode.LIGHT, TranslationProblem.SPENDING_PAUSE, "spending")

    @Test fun problemSpendingDark() = problem(ThemeMode.DARK, TranslationProblem.SPENDING_PAUSE, "spending")

    private fun peek(theme: ThemeMode) {
        val graph = FakeGraph()
        show(graph, theme)
        compose.onNode(hasText("Lire coûte du temps", substring = true)).performTouchInput { longClick() }
        compose.await { compose.exists("reader_peek_word") && compose.onAllNodesText("Recherche du sens…").isEmpty() }
        shoot("peek", theme)
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesText(text: String) =
        onAllNodes(hasText(text)).fetchSemanticsNodes()

    @Test fun peekLight() = peek(ThemeMode.LIGHT)

    @Test fun peekDark() = peek(ThemeMode.DARK)
}
