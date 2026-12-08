package io.github.benidrissa.lectio.feature.reader

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.Section
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Saves PNGs of the text at 80, 100, 200 and 400 % (light and dark) under `build/screenshots`, to be looked at. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ReaderZoomScreenshotTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    private val id = Samples.ARTICLE_ID

    private fun content(): DocumentContent {
        val long =
            "Quand la taille des lettres change, les lignes se coupent à nouveau pour rester dans la largeur de l'écran : rien ne déborde, " +
                "rien n'oblige à faire glisser la page de côté. Les mots longs, comme anticonstitutionnellement, doivent pouvoir se couper."
        val rows =
            listOf(
                BlockKind.HEADING to "Lire pour comprendre",
                BlockKind.PARAGRAPH to long,
                BlockKind.LIST_ITEM to "Lire le titre et le résumé.",
                BlockKind.LIST_ITEM to "Repérer les mots en gras, puis les phrases qui les entourent.",
                BlockKind.QUOTE to "Ce mode retient l'essentiel, pas les détails.",
                BlockKind.TABLE to "Groupe\tScore\tRemarque\nSurvol\t12\tidées principales\nLecture\t14\ttout le texte",
                BlockKind.IMAGE to "",
                BlockKind.CAPTION to "Figure 1. Scores moyens selon la condition.",
                BlockKind.PARAGRAPH to long,
            )
        val blocks =
            rows.mapIndexed { i, (kind, text) ->
                Block(
                    index = i, kind = kind, text = text,
                    sentenceStarts = if (kind == BlockKind.PARAGRAPH) listOf(0, text.indexOf("Les mots")) else listOf(0),
                    level = if (kind == BlockKind.HEADING) 1 else if (i == 3) 1 else 0,
                    section = 0, page = 1, image = if (kind == BlockKind.IMAGE) "figure1.png" else null,
                )
            }
        return DocumentContent(blocks, listOf(Section(0, "Lire pour comprendre", 1, SectionRole.BODY, 0, blocks.lastIndex, 60)))
    }

    private fun graphFor(scale: Float, theme: ThemeMode, display: TranslationDisplay = TranslationDisplay.ORIGINAL, pictureWidth: Int = 300): LectioGraph {
        val png = File(folder.root, "figure1.png")
        Bitmap.createBitmap(pictureWidth, pictureWidth / 2, Bitmap.Config.ARGB_8888).apply { eraseColor(AndroidColor.rgb(31, 94, 122)) }
            .let { b -> png.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val base = FakeGraph()
        base.documents.contents[id] = content()
        base.settings.state.value =
            AppSettings(reader = ReaderSettings(fontScale = scale, justify = true), theme = theme, hintsSeen = setOf(AppSettings.HINT_READER_ZOOM))
        runBlocking { base.translator.setDisplay(id, display) }
        return object : LectioGraph by base {
            override val documents: DocumentRepository =
                object : DocumentRepository by base.documents {
                    override fun imagePath(id: String, relative: String): String = png.path
                }
        }
    }

    private fun shoot(scale: Float, theme: ThemeMode, display: TranslationDisplay = TranslationDisplay.ORIGINAL) {
        val graph = graphFor(scale, theme, display)
        compose.setContent {
            Themed(graph, theme) { ReaderScreen(documentId = id, sessionId = null, onExit = {}, onOpenVoices = {}, onOpenSources = {}, onBack = {}) }
        }
        compose.waitForReader()
        compose.advance(900)
        val name = "reader_zoom_${(scale * 100).toInt()}_${display.name.lowercase()}_${theme.name.lowercase()}"
        compose.onRoot().saveScreenshot("${name}_text")
        compose.onNodeWithTag("reader_list").performScrollToIndex(2)
        compose.advance(300)
        compose.onRoot().saveScreenshot("${name}_list")
        compose.onNodeWithTag("reader_list").performScrollToIndex(5)
        compose.advance(900)
        compose.onRoot().saveScreenshot("${name}_table_picture")
    }

    /** A picture big enough to carry the button that opens the viewer, over its corner. */
    private fun shootPicture(theme: ThemeMode) {
        val graph = graphFor(1f, theme, pictureWidth = 900)
        compose.setContent {
            Themed(graph, theme) { ReaderScreen(documentId = id, sessionId = null, onExit = {}, onOpenVoices = {}, onOpenSources = {}, onBack = {}) }
        }
        compose.waitForReader()
        compose.onNodeWithTag("reader_list").performScrollToIndex(5)
        compose.advance(900)
        compose.onRoot().saveScreenshot("reader_picture_button_${theme.name.lowercase()}")
    }

    @Test fun pictureButtonLight() = shootPicture(ThemeMode.LIGHT)

    @Test fun pictureButtonDark() = shootPicture(ThemeMode.DARK)

    @Test fun pictureButtonSepia() = shootPicture(ThemeMode.SEPIA)

    @Test fun at80Light() = shoot(0.8f, ThemeMode.LIGHT)

    @Test fun at100Light() = shoot(1f, ThemeMode.LIGHT)

    @Test fun at200Light() = shoot(2f, ThemeMode.LIGHT)

    @Test fun at400Light() = shoot(4f, ThemeMode.LIGHT)

    @Test fun at100Sepia() = shoot(1f, ThemeMode.SEPIA)

    @Test fun at80Dark() = shoot(0.8f, ThemeMode.DARK)

    @Test fun at100Dark() = shoot(1f, ThemeMode.DARK)

    @Test fun at200Dark() = shoot(2f, ThemeMode.DARK)

    @Test fun at400Dark() = shoot(4f, ThemeMode.DARK)

    @Test fun bothAt200Light() = shoot(2f, ThemeMode.LIGHT, TranslationDisplay.BOTH)

    @Test fun bothAt200Dark() = shoot(2f, ThemeMode.DARK, TranslationDisplay.BOTH)
}
