package io.github.benidrissa.lectio.feature.settings

import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.ActivityResultRegistry
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.PronunciationEntry
import io.github.benidrissa.lectio.model.ReaderFont
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.SyncAccount
import io.github.benidrissa.lectio.model.SyncLinking
import io.github.benidrissa.lectio.model.SyncReport
import io.github.benidrissa.lectio.model.SyncState
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.VoiceEngine
import io.github.benidrissa.lectio.model.VoiceGender
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.model.VoiceStatus
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.FakeSync
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders every page in the light and the dark theme into build/screenshots, to be looked at. The screen is made tall so that a whole
 * page is on the picture; the longest pages get a second picture, scrolled to their end.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h1500dp-xhdpi")
class SettingsScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun shoot(
        name: String,
        page: SettingsPage,
        graph: FakeGraph = FakeGraph(),
        registry: ActivityResultRegistry? = null,
        scrollTo: String? = null,
        themes: List<ThemeMode> = listOf(ThemeMode.LIGHT, ThemeMode.DARK),
        before: () -> Unit = {},
    ) {
        var mode by mutableStateOf(themes.first())
        compose.setContent { Provided(graph, registry, mode) { SettingsHost(start = page) } }
        compose.settle()
        before()
        compose.settle()
        for (theme in themes) {
            mode = theme
            compose.settle()
            // Back to the top first: the previous theme may have left the page scrolled to its end.
            compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -1_000_000f) }
            compose.settle()
            val suffix = theme.name.lowercase()
            compose.onRoot().saveScreenshot("${name}_$suffix")
            if (scrollTo != null) {
                compose.onNodeWithTag(scrollTo).performScrollTo()
                compose.settle()
                compose.onRoot().saveScreenshot("${name}_${suffix}_end")
            }
        }
    }

    private val system = "system:fr-fr-x-vlf-local"

    private fun variedVoices(): List<VoiceInfo> =
        listOf(
            VoiceInfo(
                system, VoiceEngine.SYSTEM, "Voix Google — français (féminine 1)", "fr", "fr-FR", VoiceGender.FEMALE, VoiceStatus.READY,
                recommended = true, note = "Voix neuronale du téléphone, reconnue d'après des listes publiées. Écoutez un extrait avant de l'adopter.",
            ),
            VoiceInfo(
                "embedded:kokoro-fr-siwis", VoiceEngine.EMBEDDED, "Siwis — Kokoro (français, féminine)", "fr", "fr-FR", VoiceGender.FEMALE,
                VoiceStatus.READY, recommended = true, validated = true, sizeBytes = 330_000_000, realTimeFactor = 0.55f,
                license = "Apache 2.0 + CC BY 4.0 (SIWIS)",
                credits = "Kokoro-82M (hexgrad), licence Apache 2.0. Voix générée par une IA.",
                note = "Voix candidate : test d'écoute à l'aveugle non encore réalisé. Plus lourde que Piper.",
            ),
            VoiceInfo(
                "embedded:piper-fr-pierre", VoiceEngine.EMBEDDED, "Pierre — Piper (français, masculine)", "fr", "fr-FR", VoiceGender.MALE,
                VoiceStatus.DOWNLOADING, sizeBytes = 63_000_000, downloadProgress = 0.42f, license = "CC BY-SA 4.0",
                note = "Rapide mais moins naturel : à réserver aux appareils anciens après un test d'écoute.",
            ),
            VoiceInfo(
                "embedded:piper-fr-tom", VoiceEngine.EMBEDDED, "Tom — Piper (français, masculine)", "fr", "fr-FR", VoiceGender.MALE,
                VoiceStatus.NOT_DOWNLOADED, sizeBytes = 63_000_000, license = "AGPL v3", credits = "Voix Tom du projet French-tts-model-piper.",
            ),
            VoiceInfo(
                "system:fr-fr-x-frc-network", VoiceEngine.SYSTEM, "Voix Google — français (masculine 2)", "fr", "fr-FR", VoiceGender.MALE,
                VoiceStatus.NOT_INSTALLED,
            ),
            VoiceInfo(
                "embedded:kokoro-en-heart", VoiceEngine.EMBEDDED, "Heart — Kokoro (anglais américain, féminine)", "en", "en-US",
                VoiceGender.FEMALE, VoiceStatus.NOT_DOWNLOADED, sizeBytes = 330_000_000, license = "Apache 2.0",
            ),
        )

    @Test
    fun main() =
        shoot("main", SettingsPage.MAIN, themes = listOf(ThemeMode.LIGHT, ThemeMode.DARK, ThemeMode.SEPIA)) {}

    @Test
    fun mainWithChoices() {
        val graph = FakeGraph()
        runBlocking { graph.voices.select(system) }
        graph.ai.set(AiStatus(localSupported = true, installedModel = graph.ai.catalog.first()))
        graph.pronunciation.entries.value = listOf(PronunciationEntry(1, "IRM", "i-r-m"), PronunciationEntry(2, "Dunlosky", "Dun-los-ki", "en"))
        graph.settings.state.value = AppSettings(theme = ThemeMode.SEPIA, remindersEnabled = false)
        shoot("main_choices", SettingsPage.MAIN, graph)
    }

    @Test
    fun voices() = shoot("voices", SettingsPage.VOICES, scrollTo = voiceTag("card", "embedded:kokoro-en-heart"), graph = FakeGraph().apply {
        voices.set(variedVoices())
        runBlocking { voices.select(system) }
    })

    @Test
    fun voicesNone() {
        val graph = FakeGraph()
        graph.voices.set(emptyList())
        shoot("voices_none", SettingsPage.VOICES, graph)
    }

    @Test
    fun ai() = shoot("ai", SettingsPage.AI)

    @Test
    fun aiReady() {
        val graph = FakeGraph()
        graph.ai.set(
            AiStatus(
                localSupported = true, installedModel = graph.ai.catalog.first(), cloudKeySet = true, cloudConsent = true,
                cloudModel = "claude-opus-5-5",
            ),
        )
        graph.ai.reply = "La capitale de la France est Paris."
        shoot("ai_ready", SettingsPage.AI, graph) {
            compose.tap(aiTestTag(TestTarget.LOCAL))
            compose.tap(aiTestTag(TestTarget.CLOUD))
        }
    }

    @Test
    fun aiDownloading() {
        val graph = FakeGraph()
        graph.ai.set(
            AiStatus(
                localSupported = true, downloadingModelId = graph.ai.catalog.first().id, downloadProgress = 0.37f,
                lastError = "Téléchargement interrompu. Relancez-le pour reprendre là où il s'est arrêté.",
            ),
        )
        shoot("ai_downloading", SettingsPage.AI, graph)
    }

    @Test
    fun privacy() = shoot("privacy", SettingsPage.PRIVACY)

    @Test
    fun display() {
        val graph = FakeGraph()
        graph.settings.state.value = AppSettings(reader = ReaderSettings(fontScale = 1.2f, lineSpacing = 1.7f, justify = true, font = ReaderFont.SERIF))
        shoot("display", SettingsPage.DISPLAY, graph, themes = listOf(ThemeMode.LIGHT, ThemeMode.DARK, ThemeMode.SEPIA))
    }

    @Test
    fun reminders() = shoot("reminders", SettingsPage.REMINDERS)

    @Test
    fun remindersBlocked() {
        val manager = ApplicationProvider.getApplicationContext<Context>().getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(manager).setNotificationsEnabled(false)
        shoot("reminders_blocked", SettingsPage.REMINDERS)
    }

    @Test
    fun pronunciationEntries() {
        val graph = FakeGraph()
        graph.pronunciation.entries.value =
            listOf(
                PronunciationEntry(1, "IRM", "i-r-m"),
                PronunciationEntry(2, "Dunlosky", "Dun-los-ki", "en"),
                PronunciationEntry(3, "St. Hilaire", "Saint Hilaire", "fr"),
            )
        shoot("pronunciation_entries", SettingsPage.PRONUNCIATION, graph)
    }

    @Test
    fun sync() = shoot("sync", SettingsPage.SYNC)

    /** What the person sees in a build that carries its own Google identifiers: their address, and one button. */
    @Test
    fun syncWithItsOwnIdentifiers() {
        val graph = FakeGraph()
        graph.sync.current.value = SyncState(loaded = true, builtInClient = true, hasClient = true)
        shoot("sync_connect", SettingsPage.SYNC, graph)
    }

    @Test
    fun syncWaitingForGooglesPage() {
        val graph = FakeGraph()
        graph.sync.current.value = SyncState(loaded = true, builtInClient = true, hasClient = true, linking = SyncLinking(FakeSync.SIGN_IN_PAGE))
        shoot("sync_waiting", SettingsPage.SYNC, graph)
    }

    @Test
    fun syncLinked() {
        val graph = FakeGraph()
        graph.sync.current.value =
            SyncState(
                loaded = true,
                hasClient = true,
                account = SyncAccount("lectrice@example.org", "Une lectrice"),
                lastReport = SyncReport(at = 1_797_000_000_000, documents = 12, sent = 2, received = 1, waitingForWifi = 3),
            )
        shoot("sync_linked", SettingsPage.SYNC, graph)
    }

    @Test
    fun backup() = shoot("backup", SettingsPage.BACKUP)

    @Test
    fun backupTypingWithProblems() {
        shoot("backup_typing", SettingsPage.BACKUP) {
            compose.onNodeWithTag(ExportPasswordTag).performTextInput("court")
            compose.onNodeWithTag(ExportConfirmTag).performTextInput("autre")
        }
    }

    @Test
    fun backupDone() {
        val registry = ScriptedRegistry { contract, _ -> if (contract is ActivityResultContracts.CreateDocument) Uri.parse("content://x/sauvegarde.lectio") else null }
        shoot("backup_done", SettingsPage.BACKUP, FakeGraph(), registry) {
            compose.onNodeWithTag(ExportPasswordTag).performTextInput("un-mot-de-passe")
            compose.onNodeWithTag(ExportConfirmTag).performTextInput("un-mot-de-passe")
            compose.tap(ExportButtonTag)
        }
    }

    @Test
    fun sources() = shoot("sources", SettingsPage.SOURCES, scrollTo = NotPromisedTag)

    @Test
    fun about() = shoot("about", SettingsPage.ABOUT, scrollTo = AboutComponentsTag)
}
