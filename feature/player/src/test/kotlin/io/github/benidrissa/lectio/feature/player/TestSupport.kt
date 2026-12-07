package io.github.benidrissa.lectio.feature.player

import android.app.Application
import android.graphics.Bitmap
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.test.core.app.ApplicationProvider
import io.github.benidrissa.lectio.model.AudioController
import io.github.benidrissa.lectio.model.AudioRequest
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.Technique
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.VoiceEngine
import io.github.benidrissa.lectio.model.VoiceGender
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.model.VoiceStatus
import io.github.benidrissa.lectio.model.sentence
import io.github.benidrissa.lectio.testing.FakeAudio
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File

internal fun SemanticsNodeInteraction.saveScreenshot(name: String) {
    val directory = File(System.getProperty("user.dir"), "build/screenshots").apply { mkdirs() }
    File(directory, "$name.png").outputStream().use { captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
}

@Composable
internal fun Themed(graph: LectioGraph, mode: ThemeMode, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalGraph provides graph) { LectioTheme(mode, content) }
}

/** The text of a string resource of this module, as the person reads it. */
internal fun str(@StringRes id: Int, vararg args: Any): String =
    ApplicationProvider.getApplicationContext<Application>().getString(id, *args)

/** The time at which [io.github.benidrissa.lectio.testing.FakeAudio] starts its sleep timers. */
internal const val FAKE_CLOCK = 1_700_000_000_000L

/** A controller that notes every call and passes it on to the fake, which holds the state. */
internal class RecordingAudio(val fake: FakeAudio) : AudioController by fake {
    val calls = ArrayList<String>()

    override fun play() {
        calls += "play"
        fake.play()
    }

    override fun pause() {
        calls += "pause"
        fake.pause()
    }

    override fun stop() {
        calls += "stop"
        fake.stop()
    }

    override fun rewind(seconds: Int) {
        calls += "rewind:$seconds"
        fake.rewind(seconds)
    }

    override fun forward(seconds: Int) {
        calls += "forward:$seconds"
        fake.forward(seconds)
    }

    override fun repeatSentence() {
        calls += "repeat"
        fake.repeatSentence()
    }

    override fun setSpeed(speed: Float) {
        calls += "speed:$speed"
        fake.setSpeed(speed)
    }

    override fun setSleepTimer(minutes: Int?) {
        calls += "sleep:$minutes"
        fake.setSleepTimer(minutes)
    }

    override fun seekTo(index: Int) {
        calls += "seekTo:$index"
        fake.seekTo(index)
    }

    /** Like the real player, where the preparation takes time: the state is left as it is. */
    override fun prepareAll() {
        calls += "prepareAll"
    }
}

/** The graph of [FakeGraph] with another audio controller. */
internal class GraphWithAudio(base: FakeGraph, override val audio: AudioController) : LectioGraph by base

internal val systemVoice =
    VoiceInfo(
        id = "system:fr-fr-x-vlf-local",
        engine = VoiceEngine.SYSTEM,
        name = "Voix du téléphone (français)",
        language = "fr",
        locale = "fr-FR",
        gender = VoiceGender.FEMALE,
        status = VoiceStatus.READY,
        recommended = true,
        validated = true,
    )

internal val embeddedVoice =
    VoiceInfo(
        id = "embedded:piper-fr-siwis",
        engine = VoiceEngine.EMBEDDED,
        name = "Siwis (Piper)",
        language = "fr",
        locale = "fr-FR",
        gender = VoiceGender.FEMALE,
        status = VoiceStatus.READY,
        validated = true,
    )

/** The article of the samples, being read aloud: block 4, second sentence, item 6 of 24. */
internal fun playing(
    status: AudioStatus = AudioStatus.PLAYING,
    speed: Float = 1f,
    voice: VoiceInfo? = systemVoice,
): AudioState =
    AudioState(
        status = status,
        documentId = Samples.ARTICLE_ID,
        title = Samples.article().title,
        index = 6,
        total = 24,
        block = 4,
        sentence = 1,
        speed = speed,
        voice = voice,
        preparedItems = 12,
    )

/** The sentence of block 4 that [playing] points at. */
internal val ARTICLE_SENTENCE: String = Samples.articleContent().blocks[4].sentence(1)

internal fun FakeGraph.startArticle(startIndex: Int = 0, skim: Boolean = false): AudioRequest {
    val items = coach.speech(Samples.articleContent(), "fr", skim, emptyList())
    val request = AudioRequest(Samples.ARTICLE_ID, Samples.article().title, "fr", items, startIndex, skim)
    audio.start(request)
    return request
}

/** The column of the sheet without its window, following the fake audio: for screenshots and for tests of the clock. */
@Composable
internal fun ContentHarness(
    graph: FakeGraph,
    sentence: String? = ARTICLE_SENTENCE,
    now: Long = FAKE_CLOCK,
    voiceFactor: Float? = null,
    reader: ReaderSettings = ReaderSettings(),
) {
    val state by graph.audio.state.collectAsStateWithLifecycle()
    AudioPlayerContent(
        state = state,
        controller = graph.audio,
        sentence = sentence,
        reader = reader,
        voiceFactor = voiceFactor,
        evidence = graph.coach.evidence(Technique.LISTENING),
        now = { now },
        onDismiss = {},
        onOpenVoices = {},
        onOpenSources = {},
    )
}
