package io.github.benidrissa.lectio.feature.player

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Renders the mini bar at the foot of a page of text, in the three themes, and saves PNGs under `build/screenshots`. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h300dp-xhdpi")
class BarScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun shoot(name: String, theme: ThemeMode, state: AudioState) {
        val graph = FakeGraph()
        graph.audio.set(state)
        val page = Samples.articleContent().blocks[4].text
        compose.setContent {
            Themed(graph, theme) {
                Column(Modifier.fillMaxSize()) {
                    Text(page, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(16.dp))
                    AudioMiniBar(onOpenPlayer = {})
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("minibar_${name}_${theme.name.lowercase()}")
    }

    private val noVoice = AudioState(status = AudioStatus.ERROR, documentId = Samples.ARTICLE_ID, title = Samples.article().title, error = AudioError.NO_VOICE)

    @Test fun playingLight() = shoot("playing", ThemeMode.LIGHT, playing(speed = 1.2f))

    @Test fun playingDark() = shoot("playing", ThemeMode.DARK, playing(speed = 1.2f))

    @Test fun playingSepia() = shoot("playing", ThemeMode.SEPIA, playing(speed = 1.2f))

    @Test fun pausedDark() = shoot("paused", ThemeMode.DARK, playing(AudioStatus.PAUSED))

    @Test fun preparingLight() = shoot("preparing", ThemeMode.LIGHT, playing(AudioStatus.PREPARING).copy(block = null, sentence = null, index = 0))

    @Test fun errorLight() = shoot("error", ThemeMode.LIGHT, noVoice)

    @Test fun errorDark() = shoot("error", ThemeMode.DARK, noVoice)

    @Test fun errorSepia() = shoot("error", ThemeMode.SEPIA, noVoice)

    @Test fun voiceFailedDark() =
        shoot("voicefailed", ThemeMode.DARK, noVoice.copy(error = AudioError.VOICE_FAILED))

    @Test fun storageFullLight() =
        shoot("storagefull", ThemeMode.LIGHT, playing().copy(error = AudioError.STORAGE_FULL))
}
