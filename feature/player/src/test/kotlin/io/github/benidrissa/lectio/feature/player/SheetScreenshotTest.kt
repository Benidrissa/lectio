package io.github.benidrissa.lectio.feature.player

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the column of the player sheet in a window tall enough to hold all of it, in the three themes, and saves PNGs under
 * `build/screenshots`.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h2000dp-xhdpi")
class SheetScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun shoot(
        name: String,
        theme: ThemeMode,
        state: AudioState,
        sentence: String? = ARTICLE_SENTENCE,
        voiceFactor: Float? = null,
        reader: ReaderSettings = ReaderSettings(),
    ) {
        val graph = FakeGraph()
        graph.audio.set(state)
        compose.setContent { Themed(graph, theme) { ContentHarness(graph, sentence, FAKE_CLOCK, voiceFactor, reader) } }
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("sheet_${name}_${theme.name.lowercase()}")
    }

    private fun normal(speed: Float = 1f) = playing(speed = speed)

    // ---- at normal speed ---------------------------------------------------------------------------------------------------

    @Test fun normalLight() = shoot("1x", ThemeMode.LIGHT, normal())

    @Test fun normalDark() = shoot("1x", ThemeMode.DARK, normal())

    @Test fun normalSepia() = shoot("1x", ThemeMode.SEPIA, normal())

    // ---- fast, with the reminder -------------------------------------------------------------------------------------------

    @Test fun fastLight() = shoot("1_8x", ThemeMode.LIGHT, normal(1.8f))

    @Test fun fastDark() = shoot("1_8x", ThemeMode.DARK, normal(1.8f))

    @Test fun fastSepia() = shoot("1_8x", ThemeMode.SEPIA, normal(1.8f))

    // ---- audio skim --------------------------------------------------------------------------------------------------------

    @Test fun skimLight() = shoot("skim", ThemeMode.LIGHT, normal().copy(skim = true))

    @Test fun skimDark() = shoot("skim", ThemeMode.DARK, normal().copy(skim = true))

    // ---- other states ------------------------------------------------------------------------------------------------------

    @Test fun timerAndSlowVoiceLight() =
        shoot(
            "timer_slow",
            ThemeMode.LIGHT,
            playing(voice = embeddedVoice.copy(realTimeFactor = 1.6f)).copy(sleepTimerEndsAt = FAKE_CLOCK + 14 * 60_000L, total = 120, index = 41, preparedItems = 38),
            voiceFactor = 1.6f,
        )

    @Test fun timerAndSlowVoiceDark() =
        shoot(
            "timer_slow",
            ThemeMode.DARK,
            playing(voice = embeddedVoice.copy(realTimeFactor = 1.6f)).copy(sleepTimerEndsAt = FAKE_CLOCK + 14 * 60_000L, total = 120, index = 41, preparedItems = 38),
            voiceFactor = 1.6f,
        )

    @Test fun errorDark() =
        shoot(
            "error",
            ThemeMode.DARK,
            AudioState(status = AudioStatus.ERROR, documentId = "doc", title = "Survoler un texte", index = 3, total = 24, error = AudioError.NO_VOICE),
            sentence = null,
        )

    @Test fun errorLight() =
        shoot(
            "error",
            ThemeMode.LIGHT,
            AudioState(status = AudioStatus.ERROR, documentId = "doc", title = "Survoler un texte", index = 3, total = 24, error = AudioError.VOICE_FAILED),
            sentence = null,
        )

    @Test fun preparingLight() =
        shoot("preparing", ThemeMode.LIGHT, playing(AudioStatus.PREPARING, voice = null).copy(block = null, sentence = null, index = 0, preparedItems = 0), sentence = null)

    @Test fun largeTextSerifDark() = shoot("large_text", ThemeMode.DARK, normal(), reader = ReaderSettings(fontScale = 1.5f))
}
