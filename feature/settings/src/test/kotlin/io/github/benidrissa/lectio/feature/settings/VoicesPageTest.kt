package io.github.benidrissa.lectio.feature.settings

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.VoiceEngine
import io.github.benidrissa.lectio.model.VoiceGender
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.model.VoiceStatus
import io.github.benidrissa.lectio.testing.FakeGraph
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class VoicesPageTest {
    @get:Rule val compose = createComposeRule()

    private val fake = FakeGraph()
    private val voices = RecordingVoices(fake.voices)
    private val graph = graphWith(fake, voices)

    private val system = "system:fr-fr-x-vlf-local"
    private val piper = "embedded:piper-fr-siwis"
    private val kokoro = "embedded:kokoro-en"

    private fun open() {
        compose.show(graph) { SettingsHost(start = SettingsPage.VOICES) }
    }

    private fun embeddedReady(id: String = piper) =
        VoiceInfo(
            id, VoiceEngine.EMBEDDED, "Siwis (Piper)", "fr", "fr-FR", VoiceGender.FEMALE, VoiceStatus.READY,
            sizeBytes = 63_000_000, license = "CC BY 4.0", credits = "Voix SIWIS, Université de Genève",
        )

    @Test
    fun `the rule of natural voices and the mention of AI come first`() {
        open()
        compose.onNodeWithText(
            "Lectio n'utilise que des voix naturelles. Sans voix de qualité, l'audio reste désactivé$NB: jamais de voix robotique.",
        ).assertExists()
        compose.onNodeWithText("Les voix sont générées par une IA.").assertExists()
    }

    @Test
    fun `voices are grouped by language, French first`() {
        open()
        val french = compose.onNodeWithTag(voiceGroupTag("fr")).fetchSemanticsNode().boundsInRoot.top
        val english = compose.onNodeWithTag(voiceGroupTag("en")).fetchSemanticsNode().boundsInRoot.top
        assertTrue("French is above English", french < english)
        compose.onNodeWithText("Français").assertExists()
        compose.onNodeWithText("Anglais").assertExists()
        // The system voice and the Piper voice are French, Kokoro is English: each card sits under its own heading.
        val systemTop = compose.onNodeWithTag(voiceTag("card", system)).fetchSemanticsNode().boundsInRoot.top
        val kokoroTop = compose.onNodeWithTag(voiceTag("card", kokoro)).fetchSemanticsNode().boundsInRoot.top
        assertTrue(french < systemTop && systemTop < english)
        assertTrue(english < kokoroTop)
    }

    @Test
    fun `each voice tells where it runs, its gender, its note, its size and its licence`() {
        open()
        compose.onNodeWithText("Voix du téléphone · Voix féminine").assertExists()
        // Piper and Kokoro are both models on the phone.
        compose.onAllNodesWithText("Modèle sur le téléphone, hors ligne · Voix féminine").assertCountEquals(2)
        compose.onNodeWithText("Recommandée").assertExists()
        compose.onNodeWithText("Rapide, convient aux téléphones anciens.").assertExists()
        compose.onNodeWithText("Taille du téléchargement$NB: 63${NB}Mo").assertExists()
        compose.onNodeWithText("Licence$NB: CC BY 4.0").assertExists()
        compose.onNodeWithText("Licence$NB: Apache 2.0").assertExists()
        compose.onNodeWithText("Télécharger (63${NB}Mo)").assertExists()
        compose.onNodeWithText("Télécharger (330${NB}Mo)").assertExists()
    }

    @Test
    fun `the credits of a voice are shown on request`() {
        open()
        compose.onNodeWithText("Voix SIWIS, Université de Genève").assertDoesNotExist()
        compose.tap(voiceTag("credits", piper))
        compose.onNodeWithText("Voix SIWIS, Université de Genève").assertExists()
        compose.onNodeWithText("Masquer les crédits").assertExists()
    }

    @Test
    fun `a voice that is ready can be heard, and the sample can be stopped`() {
        voices.previewGate = CompletableDeferred()
        open()
        compose.tap(voiceTag("preview", system))
        assertEquals(system, fake.voices.previewed)
        compose.onNodeWithText("Arrêter l'extrait").assertExists()
        compose.tap(voiceTag("preview", system))
        assertTrue("stopPreview reached the repository", voices.stops >= 1)
        assertNull(fake.voices.previewed)
        compose.onNodeWithText("Écouter un extrait").assertExists()
        voices.previewGate?.complete(Unit)
    }

    @Test
    fun `choosing a voice by ear marks it as the one in use`() {
        open()
        compose.onNodeWithTag(voiceTag("chosen", system)).assertDoesNotExist()
        compose.tap(voiceTag("use", system))
        compose.onNodeWithTag(voiceTag("chosen", system)).assertExists()
        compose.onNodeWithText("Voix utilisée").assertExists()
        assertEquals(system, fake.voices.selectedIds.value["fr"])
        // The button is replaced by the mark.
        compose.onNodeWithTag(voiceTag("use", system)).assertDoesNotExist()
    }

    @Test
    fun `a system voice is not timed after it is chosen, a downloaded model is, once`() {
        fake.voices.set(listOf(embeddedReady(), fake.voices.voices.value.first()))
        open()
        compose.tap(voiceTag("use", system))
        assertTrue(voices.benchmarks.isEmpty())

        compose.tap(voiceTag("use", piper))
        assertEquals(listOf(piper), voices.benchmarks)
        compose.onNodeWithTag(voiceTag("speed", piper)).assertExists()
        compose.onNodeWithText("Plus rapide que le temps réel").assertExists()
    }

    @Test
    fun `a model slower than real time on this phone says to prepare the audio ahead`() {
        voices.benchmarkResult = 1.8f
        fake.voices.set(listOf(embeddedReady()))
        open()
        compose.tap(voiceTag("use", piper))
        compose.onNodeWithText("Plus lente que le temps réel sur ce téléphone$NB: préparez l'audio à l'avance").assertExists()
    }

    @Test
    fun `a speed that could not be measured is said so`() {
        voices.benchmarkResult = null
        fake.voices.set(listOf(embeddedReady()))
        open()
        compose.tap(voiceTag("use", piper))
        compose.onNodeWithText("La vitesse de cette voix n'a pas pu être mesurée sur ce téléphone.").assertExists()
    }

    @Test
    fun `a speed known to the repository is shown without measuring again`() {
        fake.voices.set(listOf(embeddedReady().copy(realTimeFactor = 0.6f)))
        open()
        compose.onNodeWithText("Plus rapide que le temps réel").assertExists()
        assertTrue(voices.benchmarks.isEmpty())
    }

    @Test
    fun `downloading on a metered connection asks first and only a yes starts it`() {
        fake.voices.unmetered = false
        open()
        compose.tap(voiceTag("download", piper))
        compose.onNodeWithTag(MeteredDialogTag).assertExists()
        compose.onNodeWithText("Vous n'êtes pas en Wi-Fi. Télécharger quand même$NB?").assertExists()
        assertTrue("nothing downloads before the answer", voices.downloads.isEmpty())

        // A no keeps the voice where it was.
        compose.onNodeWithTag(MeteredDismissTag).performClick()
        compose.settle()
        compose.onNodeWithTag(MeteredDialogTag).assertDoesNotExist()
        assertTrue(voices.downloads.isEmpty())

        compose.tap(voiceTag("download", piper))
        compose.onNodeWithTag(MeteredConfirmTag).performClick()
        compose.settle()
        assertEquals(listOf(piper to true), voices.downloads)
        compose.onNodeWithTag(MeteredDialogTag).assertDoesNotExist()
    }

    @Test
    fun `downloading on Wi-Fi starts at once and never allows mobile data`() {
        fake.voices.unmetered = true
        open()
        compose.tap(voiceTag("download", piper))
        compose.onNodeWithTag(MeteredDialogTag).assertDoesNotExist()
        assertEquals(listOf(piper to false), voices.downloads)
    }

    @Test
    fun `with Wi-Fi only switched off a metered download starts without a question`() {
        fake.settings.state.value = AppSettings(wifiOnlyDownloads = false)
        fake.voices.unmetered = false
        open()
        compose.tap(voiceTag("download", piper))
        compose.onNodeWithTag(MeteredDialogTag).assertDoesNotExist()
        assertEquals(listOf(piper to true), voices.downloads)
    }

    @Test
    fun `a download in progress shows how far it is and can be cancelled`() {
        fake.voices.set(listOf(embeddedReady().copy(status = VoiceStatus.DOWNLOADING, downloadProgress = 0.4f)))
        open()
        compose.onNodeWithText("Téléchargement$NB: 40$NB%").assertExists()
        compose.tap(voiceTag("cancel", piper))
        assertEquals(listOf(piper), voices.cancelled)
    }

    @Test
    fun `a voice of the phone still to be installed leads to the system settings`() {
        fake.voices.set(
            listOf(
                VoiceInfo(
                    "system:fr-fr-x-frc-network", VoiceEngine.SYSTEM, "Voix Google (français)", "fr", "fr-FR", VoiceGender.UNKNOWN,
                    VoiceStatus.NOT_INSTALLED,
                ),
            ),
        )
        open()
        compose.onNodeWithText("Cette voix doit d'abord être installée dans les réglages du téléphone.").assertExists()
        compose.tap(voiceTag("install", "system:fr-fr-x-frc-network"))
        assertEquals(1, voices.systemSettingsOpened)
    }

    @Test
    fun `a downloaded model can be deleted after a confirmation, a voice of the phone cannot`() {
        fake.voices.set(listOf(embeddedReady(), fake.voices.voices.value.first()))
        open()
        compose.onNodeWithTag(voiceTag("delete", system)).assertDoesNotExist()
        compose.tap(voiceTag("delete", piper))
        compose.onNodeWithText("Supprimer cette voix$NB?").assertExists()
        // Giving up leaves the model in place.
        compose.onNodeWithText("Annuler").performClick()
        compose.settle()
        compose.onNodeWithTag(voiceTag("delete", piper)).assertExists()

        compose.tap(voiceTag("delete", piper))
        compose.onNodeWithTag(DeleteVoiceConfirmTag).performClick()
        compose.settle()
        compose.onNodeWithTag(voiceTag("download", piper)).assertExists()
        compose.onNodeWithTag(voiceTag("delete", piper)).assertDoesNotExist()
    }

    @Test
    fun `a language without a ready voice says so plainly and points to the downloads`() {
        fake.voices.set(listOf(embeddedReady().copy(status = VoiceStatus.NOT_DOWNLOADED)))
        open()
        compose.onNodeWithTag("voices-none:fr").assertExists()
        compose.onNodeWithText(
            "Aucune voix naturelle n'est prête en français. Téléchargez ou installez-en une ci-dessous$NB: sans elle, l'audio reste désactivé.",
        ).assertExists()
    }

    @Test
    fun `a language with no voice at all says that audio stays off`() {
        fake.voices.set(emptyList())
        open()
        compose.onNodeWithText(
            "Aucune voix naturelle n'est disponible en français sur ce téléphone pour le moment$NB: l'audio reste désactivé, jamais de voix robotique.",
        ).assertExists()
    }

    @Test
    fun `a language with a ready voice has no such warning`() {
        open()
        compose.onNodeWithTag("voices-none:fr").assertDoesNotExist()
        // English only has a model to download.
        compose.onNodeWithTag("voices-none:en").assertExists()
    }

    @Test
    fun `the page looks at the voices again when it opens`() {
        open()
        assertTrue("refresh was called when the page opened", voices.refreshes >= 1)
    }

    @Test
    fun `touch targets of the actions are at least 48 dp`() {
        open()
        listOf(voiceTag("preview", system), voiceTag("use", system), voiceTag("download", piper)).forEach { tag ->
            compose.onNodeWithTag(tag).assertIsEnabled().assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun `actions carry the name of their voice for TalkBack`() {
        open()
        compose.onNode(hasContentDescription("Écouter un extrait, Voix du téléphone (français)")).assertExists()
        compose.onNode(hasContentDescription("Télécharger, Siwis (Piper)")).assertExists()
    }
}
