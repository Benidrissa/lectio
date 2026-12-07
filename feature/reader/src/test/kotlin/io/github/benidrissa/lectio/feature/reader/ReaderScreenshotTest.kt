package io.github.benidrissa.lectio.feature.reader

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Renders the reader in the three themes and saves PNGs under `build/screenshots`, to be looked at. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ReaderScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun render(
        graph: FakeGraph,
        theme: ThemeMode,
        documentId: String = Samples.ARTICLE_ID,
        sessionId: Long? = null,
        startBlock: Int? = null,
        withAudioBar: Boolean = false,
    ) {
        graph.settings.state.value = graph.settings.state.value.copy(theme = theme)
        compose.setContent {
            Themed(graph, theme) {
                ReaderScreen(
                    documentId = documentId,
                    sessionId = sessionId,
                    onExit = {},
                    onOpenVoices = {},
                    onOpenSources = {},
                    onBack = {},
                    startBlock = startBlock,
                    audioBar =
                        if (withAudioBar) {
                            { _ ->
                                Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.secondaryContainer) {
                                    Text("Lecture en cours · Voix du téléphone", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        } else {
                            {}
                        },
                )
            }
        }
        compose.waitForReader()
        compose.advance(900)
    }

    private fun shoot(name: String, theme: ThemeMode) {
        compose.advance(60)
        compose.onRoot().saveScreenshot("reader_${name}_${theme.name.lowercase()}")
    }

    // ---- normal reading ----------------------------------------------------------------------------------------------------

    private fun reading(theme: ThemeMode) {
        render(FakeGraph(), theme)
        shoot("reading", theme)
    }

    @Test fun readingLight() = reading(ThemeMode.LIGHT)

    @Test fun readingDark() = reading(ThemeMode.DARK)

    @Test fun readingSepia() = reading(ThemeMode.SEPIA)

    // ---- skim mode, with the marks of the questions ------------------------------------------------------------------------

    private fun skim(theme: ThemeMode) {
        val graph = FakeGraph()
        graph.questions.all.value = Samples.questions()
        val session = graph.startSession(ReadingPlan(reading = ReadingMode.SKIM), minutes = 15)
        render(graph, theme, sessionId = session)
        // Scrolled to the results, where one paragraph answers a question and the next ones are dimmed; one is opened by a touch.
        compose.onNodeWithTag("reader_list").performScrollToIndex(10)
        compose.advance(300)
        compose.await { compose.onAllNodes(hasText("Les lecteurs qui survolaient", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        shoot("skim", theme)
        compose.paragraph("Les lecteurs qui survolaient").performClick()
        compose.advance(300)
        shoot("skim_opened", theme)
    }

    @Test fun skimLight() = skim(ThemeMode.LIGHT)

    @Test fun skimDark() = skim(ThemeMode.DARK)

    @Test fun skimSepia() = skim(ThemeMode.SEPIA)

    // ---- the spoken sentence -----------------------------------------------------------------------------------------------

    private fun spoken(theme: ThemeMode) {
        val graph = FakeGraph()
        runBlocking { graph.voices.select("system:fr-fr-x-vlf-local") }
        render(graph, theme, withAudioBar = true)
        compose.onNodeWithTag("reader_tool_audio").performClick()
        compose.await { graph.audio.request != null }
        graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = Samples.ARTICLE_ID, block = 4, sentence = 1, total = 20))
        compose.await { compose.paragraph("Lire coûte du temps").styledText().spanStyles.any { it.item.background != androidx.compose.ui.graphics.Color.Unspecified } }
        compose.advance(600)
        shoot("spoken", theme)
    }

    @Test fun spokenLight() = spoken(ThemeMode.LIGHT)

    @Test fun spokenDark() = spoken(ThemeMode.DARK)

    @Test fun spokenSepia() = spoken(ThemeMode.SEPIA)

    // ---- sheets ------------------------------------------------------------------------------------------------------------

    private fun display(theme: ThemeMode) {
        render(FakeGraph(), theme)
        compose.onNodeWithTag("reader_tool_display").performClick()
        compose.await { compose.exists("reader_font_scale_more") }
        shoot("display", theme)
    }

    @Test fun displayLight() = display(ThemeMode.LIGHT)

    @Test fun displayDark() = display(ThemeMode.DARK)

    @Test fun displaySepia() = display(ThemeMode.SEPIA)

    private fun toc(theme: ThemeMode) {
        render(FakeGraph(), theme, startBlock = 11)
        compose.onNodeWithTag("reader_menu").performClick()
        compose.onNodeWithTag("reader_menu_toc").performClick()
        compose.await { compose.exists("reader_toc_list") }
        compose.advance(60)
        shoot("toc", theme)
    }

    @Test fun tocLight() = toc(ThemeMode.LIGHT)

    @Test fun tocDark() = toc(ThemeMode.DARK)

    @Test fun tocSepia() = toc(ThemeMode.SEPIA)

    private fun noVoice(theme: ThemeMode) {
        render(FakeGraph(), theme)
        compose.onNodeWithTag("reader_tool_audio").performClick()
        compose.await { compose.exists("reader_sheet") }
        shoot("novoice", theme)
    }

    @Test fun noVoiceLight() = noVoice(ThemeMode.LIGHT)

    @Test fun noVoiceDark() = noVoice(ThemeMode.DARK)

    @Test fun noVoiceSepia() = noVoice(ThemeMode.SEPIA)

    // ---- more looks, to check the details ----------------------------------------------------------------------------------

    private fun rich(theme: ThemeMode) {
        val graph = FakeGraph()
        graph.addDocument("doc-rich", richContent())
        render(graph, theme, documentId = "doc-rich")
        shoot("rich", theme)
    }

    /** Listings of a programming book, read normally and then in skim mode (where they are left aside). */
    private fun code(theme: ThemeMode) {
        val graph = FakeGraph()
        graph.addDocument("doc-code", codeContent())
        render(graph, theme, documentId = "doc-code")
        shoot("code", theme)
        compose.onNodeWithTag("reader_tool_skim").performClick()
        // The skeleton is worked out on another thread: wait until the first paragraph is dimmed after its first sentence.
        compose.await { compose.paragraph("Un programme court se lit").styledText().spanStyles.any { it.item.color != androidx.compose.ui.graphics.Color.Unspecified } }
        compose.advance(300)
        shoot("code_skim", theme)
    }

    @Test fun codeLight() = code(ThemeMode.LIGHT)

    @Test fun codeDark() = code(ThemeMode.DARK)

    @Test fun codeSepia() = code(ThemeMode.SEPIA)

    @Test fun richLight() = rich(ThemeMode.LIGHT)

    @Test fun richDark() = rich(ThemeMode.DARK)

    private fun search(theme: ThemeMode) {
        render(FakeGraph(), theme)
        compose.onNodeWithTag("reader_search").performClick()
        compose.await { compose.exists("reader_search_field") }
        compose.onNodeWithTag("reader_search_field").performTextInput("survol")
        compose.await { compose.onNodeWithTag("reader_search_count").fetchSemanticsNode().styledText().text.contains(" sur ") }
        compose.advance(600)
        shoot("search", theme)
    }

    @Test fun searchLight() = search(ThemeMode.LIGHT)

    @Test fun searchDark() = search(ThemeMode.DARK)

    private fun part(theme: ThemeMode) {
        val graph = FakeGraph()
        val session = graph.startSession(ReadingPlan(reading = ReadingMode.SKIM, firstBlock = 3, lastBlock = 9), minutes = 10)
        render(graph, theme, sessionId = session)
        compose.onNodeWithTag("reader_list").performScrollToIndex(6)
        compose.advance(1_000)
        shoot("part", theme)
    }

    @Test fun partLight() = part(ThemeMode.LIGHT)

    @Test fun partDark() = part(ThemeMode.DARK)

    private fun pageMode(theme: ThemeMode) {
        val graph = FakeGraph()
        graph.settings.state.value = AppSettings(reader = io.github.benidrissa.lectio.model.ReaderSettings(paged = true, justify = true, fontScale = 1.2f))
        render(graph, theme)
        shoot("paged", theme)
    }

    @Test fun pageModeLight() = pageMode(ThemeMode.LIGHT)

    @Test fun pageModeSepia() = pageMode(ThemeMode.SEPIA)

    private fun questionSheet(theme: ThemeMode) {
        val graph = FakeGraph()
        graph.questions.all.value = Samples.questions()
        render(graph, theme)
        compose.onNodeWithTag("reader_list").performScrollToIndex(7)
        compose.await { compose.exists("reader_mark_7") }
        compose.onNodeWithTag("reader_mark_7").performClick()
        compose.await { compose.exists("reader_sheet") }
        shoot("question", theme)
    }

    @Test fun questionSheetDark() = questionSheet(ThemeMode.DARK)
}
