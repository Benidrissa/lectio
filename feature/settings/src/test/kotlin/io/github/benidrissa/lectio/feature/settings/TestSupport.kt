package io.github.benidrissa.lectio.feature.settings

import android.graphics.Bitmap
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import io.github.benidrissa.lectio.model.AiManager
import io.github.benidrissa.lectio.model.BackupReport
import io.github.benidrissa.lectio.model.BackupService
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.VoiceRepository
import io.github.benidrissa.lectio.testing.FakeAi
import io.github.benidrissa.lectio.testing.FakeVoices
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import kotlinx.coroutines.CompletableDeferred
import java.io.File

/** A no-break space, which French typography puts before `:`, `?` and `%`. Tests write the texts as the person reads them. */
internal const val NB = " "

internal fun SemanticsNodeInteraction.saveScreenshot(name: String) {
    val directory = File(System.getProperty("user.dir"), "build/screenshots").apply { mkdirs() }
    File(directory, "$name.png").outputStream().use { captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
}

/** Where a node starts, from the top of the screen, even when it is scrolled out of sight (its visible bounds would then be empty). */
internal fun ComposeContentTestRule.topOf(tag: String): Float = onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y

/** A text field with nothing typed in it. */
internal val isEmptyField: SemanticsMatcher =
    SemanticsMatcher("is an empty field") { it.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty().isEmpty() }

/** Answers every launch of a system picker or permission question at once, and remembers what was asked. */
internal class ScriptedRegistry(private val answer: (ActivityResultContract<*, *>, Any?) -> Any?) : ActivityResultRegistry() {
    val inputs = mutableListOf<Any?>()

    override fun <I : Any?, O : Any?> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
        inputs += input
        @Suppress("UNCHECKED_CAST")
        dispatchResult(requestCode, answer(contract, input) as O)
    }
}

/** The graph, the registry for pickers, and the theme, around [content]. */
@Composable
internal fun Provided(graph: LectioGraph, registry: ActivityResultRegistry?, mode: ThemeMode, content: @Composable () -> Unit) {
    val owner =
        remember(registry) {
            registry?.let {
                object : ActivityResultRegistryOwner {
                    override val activityResultRegistry: ActivityResultRegistry = it
                }
            }
        }
    val providers = buildList<ProvidedValue<*>> {
        add(LocalGraph provides graph)
        if (owner != null) add(LocalActivityResultRegistryOwner provides owner)
    }
    CompositionLocalProvider(*providers.toTypedArray()) { LectioTheme(mode, content) }
}

internal fun ComposeContentTestRule.show(
    graph: LectioGraph,
    registry: ActivityResultRegistry? = null,
    mode: ThemeMode = ThemeMode.LIGHT,
    content: @Composable () -> Unit,
) {
    setContent { Provided(graph, registry, mode, content) }
    waitForIdle()
}

/** Lets what the view models launched reach the screen. `waitUntil` would not do under Robolectric: idling does. */
internal fun ComposeContentTestRule.settle() {
    repeat(4) {
        waitForIdle()
        mainClock.advanceTimeByFrame()
    }
    waitForIdle()
}

/** Scrolls to the node, touches it, and lets the screen settle. */
internal fun ComposeContentTestRule.tap(tag: String) {
    onNodeWithTag(tag).performScrollTo().performClick()
    settle()
}

/** The same graph with other voices. */
internal fun graphWith(base: LectioGraph, replacement: VoiceRepository): LectioGraph =
    object : LectioGraph by base {
        override val voices: VoiceRepository = replacement
    }

internal fun graphWith(base: LectioGraph, replacement: AiManager): LectioGraph =
    object : LectioGraph by base {
        override val ai: AiManager = replacement
    }

internal fun graphWith(base: LectioGraph, replacement: BackupService): LectioGraph =
    object : LectioGraph by base {
        override val backup: BackupService = replacement
    }

internal fun graphWith(base: LectioGraph, voicesReplacement: VoiceRepository, aiReplacement: AiManager): LectioGraph =
    object : LectioGraph by base {
        override val voices: VoiceRepository = voicesReplacement
        override val ai: AiManager = aiReplacement
    }

/** The fake voices, with a record of what the screen asked of them. */
internal class RecordingVoices(val inner: FakeVoices) : VoiceRepository by inner {
    val downloads = mutableListOf<Pair<String, Boolean>>()
    val cancelled = mutableListOf<String>()
    val benchmarks = mutableListOf<String>()
    var systemSettingsOpened = 0
    var refreshes = 0
    var stops = 0
    var benchmarkResult: Float? = 0.4f

    /** When set, a preview lasts until the test completes it, as a real sample lasts until it has been heard. */
    var previewGate: CompletableDeferred<Unit>? = null

    override suspend fun refresh() {
        refreshes++
    }

    override fun download(voiceId: String, allowMetered: Boolean) {
        downloads += voiceId to allowMetered
        inner.download(voiceId, allowMetered)
    }

    override fun cancelDownload(voiceId: String) {
        cancelled += voiceId
    }

    override fun openSystemVoiceSettings() {
        systemSettingsOpened++
    }

    override suspend fun benchmark(voiceId: String): Float? {
        benchmarks += voiceId
        return benchmarkResult
    }

    override suspend fun preview(voiceId: String) {
        inner.preview(voiceId)
        previewGate?.await()
    }

    override fun stopPreview() {
        stops++
        inner.stopPreview()
    }
}

internal class RecordingAi(val inner: FakeAi) : AiManager by inner {
    val downloads = mutableListOf<Pair<String, Boolean>>()
    var testResult: Result<LlmReply>? = null

    override fun downloadModel(id: String, allowMetered: Boolean) {
        downloads += id to allowMetered
        inner.downloadModel(id, allowMetered)
    }

    override suspend fun selfTest(): Result<LlmReply> = testResult ?: inner.selfTest()
}

/** Remembers the password as it was when the call was made: the screen wipes its copy afterwards. */
internal class RecordingBackup(private val outcome: () -> Result<BackupReport>) : BackupService {
    val exports = mutableListOf<Pair<String, String>>()
    val imports = mutableListOf<Pair<String, String>>()

    override suspend fun export(targetUri: String, password: CharArray): Result<BackupReport> {
        exports += targetUri to String(password)
        return outcome()
    }

    override suspend fun import(sourceUri: String, password: CharArray): Result<BackupReport> {
        imports += sourceUri to String(password)
        return outcome()
    }
}
