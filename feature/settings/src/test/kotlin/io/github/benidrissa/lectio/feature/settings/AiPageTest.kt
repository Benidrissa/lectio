package io.github.benidrissa.lectio.feature.settings

import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiPreference
import io.github.benidrissa.lectio.model.AiModelInfo
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.testing.FakeGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class AiPageTest {
    @get:Rule val compose = createComposeRule()

    private val fake = FakeGraph()
    private val ai = RecordingAi(fake.ai)
    private val graph = graphWith(fake, ai)
    private val model = fake.ai.catalog.first()

    private var shown = false

    private fun open(registry: ScriptedRegistry? = null) {
        compose.show(graph, registry) { SettingsHost(start = SettingsPage.AI) }
        shown = true
    }

    /** Changes the status of the fake manager; once the page is up, lets the change reach the screen. */
    private fun status(change: (AiStatus) -> AiStatus) {
        fake.ai.set(change(fake.ai.status.value))
        if (shown) compose.settle()
    }

    @Test
    fun `the page says which engine writes the questions right now`() {
        open()
        compose.onNodeWithText("En ce moment, les questions sont écrites par les règles automatiques, sans IA.").assertExists()
        status { it.copy(installedModel = model) }
        compose.onNodeWithText("En ce moment, les questions sont écrites par l'IA du téléphone.").assertExists()
        status { it.copy(installedModel = null, cloudKeySet = true, cloudConsent = true) }
        compose.onNodeWithText("En ce moment, les questions sont écrites par l'IA cloud (Claude).").assertExists()
    }

    @Test
    fun `when the engine asked for is not ready the rules take over and the page says so`() {
        open()
        status { it.copy(preference = AiPreference.LOCAL_ONLY) }
        compose.onNodeWithText(
            "Aucun modèle n'est prêt sur le téléphone. En ce moment, les questions sont écrites par les règles automatiques, sans IA.",
        ).assertExists()
        status { it.copy(preference = AiPreference.CLOUD) }
        compose.onNodeWithText(
            "Le cloud n'est pas prêt$NB: il faut votre accord et une clé. En ce moment, les questions sont écrites par les règles automatiques, sans IA.",
        ).assertExists()
    }

    @Test
    fun `the engine is chosen from a drop-down of four explained choices`() {
        open()
        compose.onNode(hasContentDescription("Qui écrit les questions$NB?: Automatique")).assertExists()
        compose.onNode(hasContentDescription("Qui écrit les questions", substring = true)).performClick()
        compose.settle()
        compose.onNodeWithText("Règles automatiques, sans IA").assertExists()
        compose.onNodeWithText("IA sur le téléphone").assertExists()
        compose.onNodeWithText("IA cloud").assertExists()
        // The description of the chosen option is shown in the field and again in the list.
        compose.onAllNodesWithText(
            "Le modèle du téléphone s'il est installé, sinon le cloud si vous avez donné votre accord, sinon les règles automatiques.",
        ).assertCountEquals(2)
        compose.onNodeWithText("IA sur le téléphone").performClick()
        compose.settle()
        assertEquals(AiPreference.LOCAL_ONLY, fake.ai.status.value.preference)

        compose.onNode(hasContentDescription("Qui écrit les questions", substring = true)).performClick()
        compose.settle()
        compose.onNodeWithText("Règles automatiques, sans IA").performClick()
        compose.settle()
        assertEquals(AiPreference.RULES_ONLY, fake.ai.status.value.preference)
    }

    @Test
    fun `a phone that cannot run a model says so, and the rules still work`() {
        status { it.copy(localSupported = false) }
        open()
        compose.onNodeWithTag("ai-unsupported").assertExists()
        compose.onNodeWithText("Les règles automatiques fonctionnent quand même.", substring = true).assertExists()
        compose.onNodeWithTag(aiDownloadTag(model.id)).assertDoesNotExist()
        compose.onNodeWithTag(AiImportTag).assertDoesNotExist()
    }

    @Test
    fun `the catalogue shows name, size, memory, licence and note`() {
        open()
        compose.onNodeWithText("Gemma 4 E2B").assertExists()
        compose.onNodeWithText("Taille$NB: 2,6${NB}Go · Mémoire conseillée$NB: 8${NB}Go").assertExists()
        compose.onNodeWithText("Licence$NB: Apache 2.0").assertExists()
        compose.onNodeWithText("Pour les téléphones récents avec 8 Go de mémoire ou plus.").assertExists()
        compose.onNodeWithText("Importer un fichier modèle (.litertlm)").assertExists()
    }

    @Test
    fun `a model downloads on Wi-Fi without a question`() {
        open()
        compose.tap(aiDownloadTag(model.id))
        assertEquals(listOf(model.id to false), ai.downloads)
        compose.onNodeWithTag(AiInstalledTag).assertExists()
        compose.onNodeWithText("Modèle installé$NB: Gemma 4 E2B").assertExists()
    }

    @Test
    fun `on a metered connection the person is asked first`() {
        fake.voices.unmetered = false
        open()
        compose.tap(aiDownloadTag(model.id))
        compose.onNodeWithText("Vous n'êtes pas en Wi-Fi. Télécharger quand même$NB?").assertExists()
        assertTrue(ai.downloads.isEmpty())
        compose.onNodeWithTag(AiMeteredConfirmTag).performClick()
        compose.settle()
        assertEquals(listOf(model.id to true), ai.downloads)
    }

    @Test
    fun `a download in progress shows its progress and can be cancelled`() {
        status { it.copy(downloadingModelId = model.id, downloadProgress = 0.25f) }
        open()
        compose.onNodeWithText("Téléchargement$NB: 25$NB%").assertExists()
        compose.onNodeWithTag(aiDownloadTag(model.id)).assertDoesNotExist()
        compose.tap(AiCancelTag)
        assertEquals(null, fake.ai.status.value.downloadProgress)
        compose.onNodeWithTag(aiDownloadTag(model.id)).assertExists()
    }

    @Test
    fun `a model file picked by the person is imported through the system picker`() {
        val registry = ScriptedRegistry { contract, _ ->
            if (contract is ActivityResultContracts.OpenDocument) Uri.parse("content://downloads/gemma.litertlm") else null
        }
        open(registry)
        compose.tap(AiImportTag)
        assertEquals(1, registry.inputs.size)
        assertEquals(listOf("*/*"), (registry.inputs.single() as Array<*>).toList())
        compose.onNodeWithTag(AiInstalledTag).assertExists()
    }

    @Test
    fun `a copy in progress is shown as such and blocks a second transfer`() {
        status { it.copy(downloadingModelId = null, downloadProgress = 0.5f) }
        open()
        compose.onNodeWithText("Copie du fichier modèle…").assertExists()
        compose.onNodeWithTag(AiCancelTag).assertExists()
        compose.onNodeWithTag(AiImportTag).assertIsNotEnabled()
        compose.onNodeWithTag(aiDownloadTag(model.id)).assertIsNotEnabled()
    }

    @Test
    fun `an installed model can be tested, and the answer is shown with who gave it`() {
        status { it.copy(installedModel = model) }
        fake.ai.reply = "Paris."
        open()
        compose.tap(aiTestTag(TestTarget.LOCAL))
        compose.onNodeWithTag(aiTestResultTag(TestTarget.LOCAL)).assertExists()
        compose.onNodeWithText("Réponse reçue (IA sur le téléphone, modèle fake)$NB: «${NB}Paris.$NB»").assertExists()
    }

    @Test
    fun `a failed test shows why, in the words of the model or in plain French`() {
        status { it.copy(installedModel = model) }
        ai.testResult = Result.failure(LlmException(LlmFailure.NETWORK))
        open()
        compose.tap(aiTestTag(TestTarget.LOCAL))
        compose.onNodeWithText("Le test a échoué$NB: Le service est injoignable. Vérifiez votre connexion à Internet.").assertExists()

        ai.testResult = Result.failure(LlmException(LlmFailure.OUT_OF_MEMORY, "Mémoire insuffisante."))
        compose.tap(aiTestTag(TestTarget.LOCAL))
        compose.onNodeWithText("Le test a échoué$NB: Mémoire insuffisante.").assertExists()
    }

    @Test
    fun `an installed model can be deleted after a confirmation`() {
        status { it.copy(installedModel = model) }
        open()
        compose.tap(aiDeleteTag(model.id))
        compose.onNodeWithText("Supprimer le modèle$NB?").assertExists()
        compose.onNodeWithText("Annuler").performClick()
        compose.settle()
        compose.onNodeWithTag(AiInstalledTag).assertExists()

        compose.tap(aiDeleteTag(model.id))
        compose.onNodeWithTag(AiDeleteConfirmTag).performClick()
        compose.settle()
        compose.onNodeWithTag(AiInstalledTag).assertDoesNotExist()
        compose.onNodeWithTag(aiDownloadTag(model.id)).assertExists()
    }

    // ---- several models ---------------------------------------------------------------------------------------------------

    private val larger = AiModelInfo("gemma-4-e4b", "Gemma 4 E4B", 3_660_000_000, "Apache 2.0", "Pour les téléphones haut de gamme.", 12)

    @Test
    fun `with one model installed the page names it and still offers the others`() {
        status { it.copy(installedModel = model, installedModels = listOf(model)) }
        open()
        compose.onNodeWithText("Modèle installé$NB: Gemma 4 E2B").assertExists()
        compose.onNodeWithTag(AiModelChoiceTag).assertDoesNotExist()
        compose.onNodeWithText("C'est ce modèle qui répond. Installez-en un autre ci-dessous pour pouvoir choisir.").assertExists()
        compose.onNodeWithText("Installé, c'est lui qui répond").assertExists()
        // The card of the installed model offers to delete it, not to download it again or to "use" what already answers.
        compose.onNodeWithTag(aiDeleteTag(model.id)).assertExists()
        compose.onNodeWithTag(aiDownloadTag(model.id)).assertDoesNotExist()
        compose.onNodeWithTag(aiUseTag(model.id)).assertDoesNotExist()
        compose.onNodeWithText("Chaque modèle se télécharge une fois, puis fonctionne hors ligne. Vous pouvez en garder plusieurs.").assertExists()
    }

    @Test
    fun `with several models installed the one that answers is chosen at any time`() {
        status { it.copy(installedModel = model, installedModels = listOf(larger, model)) }
        open()
        // A drop-down names the model in use, and each installed model has its card.
        compose.onNodeWithTag(AiModelChoiceTag).assertExists()
        compose.onNodeWithText("Modèle utilisé").assertExists()
        compose.onNodeWithText("C'est ce modèle qui répond. Vous pouvez en changer à tout moment.").assertExists()
        compose.onNodeWithTag("ai-model:${larger.id}").assertExists()
        compose.onNodeWithText("Installé").assertExists()
        compose.onNodeWithText("Installé, c'est lui qui répond").assertExists()

        compose.tap(aiUseTag(larger.id))
        assertEquals(larger.id, fake.ai.status.value.installedModel?.id)
        assertEquals(2, fake.ai.status.value.installedModels.size)
        compose.onNodeWithTag(aiUseTag(larger.id)).assertDoesNotExist()
        compose.onNodeWithTag(aiUseTag(model.id)).assertExists()
    }

    @Test
    fun `a model that does not answer is deleted without touching the one that does`() {
        status { it.copy(installedModel = model, installedModels = listOf(larger, model)) }
        open()
        compose.tap(aiDeleteTag(larger.id))
        compose.onNodeWithTag(AiDeleteConfirmTag).performClick()
        compose.settle()
        assertEquals(model.id, fake.ai.status.value.installedModel?.id)
        assertEquals(listOf(model.id), fake.ai.status.value.installedModels.map { it.id })
        compose.onNodeWithTag(AiInstalledTag).assertExists()
        compose.onNodeWithTag("ai-model:${larger.id}").assertDoesNotExist()
    }

    @Test
    fun `deleting the model that answers hands over to another installed one`() {
        status { it.copy(installedModel = model, installedModels = listOf(larger, model)) }
        open()
        compose.tap(aiDeleteTag(model.id))
        compose.onNodeWithTag(AiDeleteConfirmTag).performClick()
        compose.settle()
        assertEquals(larger.id, fake.ai.status.value.installedModel?.id)
        compose.onNodeWithText("Modèle installé$NB: Gemma 4 E4B").assertExists()
        // The catalogue's model can be downloaded again.
        compose.onNodeWithTag(aiDownloadTag(model.id)).assertExists()
    }

    @Test
    fun `the last error of the manager is shown`() {
        status { it.copy(lastError = "Espace insuffisant$NB: il faut encore 1,2${NB}Go de libre sur le téléphone.") }
        open()
        compose.onNodeWithTag(AiErrorTag).assertExists()
        compose.onNodeWithText("Espace insuffisant$NB: il faut encore 1,2${NB}Go de libre sur le téléphone.").assertExists()
    }

    // ---- the cloud ------------------------------------------------------------------------------------------------------------------

    @Test
    fun `the cloud is off by default and explained in plain words first`() {
        open()
        compose.onNodeWithText("Cloud (désactivé par défaut)").assertExists()
        compose.onNodeWithTag("ai-cloud-explanation").assertExists()
        compose.onNodeWithText("Anthropic (Claude)", substring = true).assertExists()
        compose.onNodeWithText("Sans votre accord, rien n'est envoyé.", substring = true).assertExists()
        compose.onNodeWithText("votre propre clé d'API", substring = true).assertExists()
        compose.onNodeWithText("le service vous facture ses appels", substring = true).assertExists()
        assertFalse(fake.ai.status.value.cloudConsent)
    }

    @Test
    fun `the consent switch reaches the manager, both ways`() {
        open()
        compose.onNodeWithText("J'accepte d'envoyer le texte de mes documents à ce service").assertExists()
        compose.tap(AiConsentTag)
        assertTrue(fake.ai.status.value.cloudConsent)
        compose.tap(AiConsentTag)
        assertFalse(fake.ai.status.value.cloudConsent)
    }

    @Test
    fun `a stored key is never displayed, only that it is saved`() {
        open()
        compose.onNodeWithTag(AiKeySaveTag).assertIsNotEnabled()
        compose.onNodeWithTag(AiKeyClearTag).assertIsNotEnabled()
        compose.onNodeWithTag(AiKeySavedTag).assertDoesNotExist()

        compose.onNodeWithTag(AiKeyFieldTag).performTextInput("sk-ant-secret-0123456789")
        compose.settle()
        compose.onNodeWithTag(AiKeySaveTag).assertIsEnabled()
        compose.tap(AiKeySaveTag)

        assertTrue(fake.ai.status.value.cloudKeySet)
        compose.onNodeWithTag(AiKeySavedTag).assertExists()
        compose.onNodeWithText("Clé enregistrée").assertExists()
        // The field is emptied, and the key appears nowhere on the screen.
        compose.onNodeWithTag(AiKeyFieldTag).assert(isEmptyField)
        compose.onAllNodesWithText("sk-ant-secret", substring = true).assertCountEquals(0)
        compose.onNodeWithTag(AiKeySaveTag).assertIsNotEnabled()
    }

    @Test
    fun `a stored key can be erased`() {
        status { it.copy(cloudKeySet = true) }
        open()
        compose.onNodeWithTag(AiKeySavedTag).assertExists()
        compose.tap(AiKeyClearTag)
        assertFalse(fake.ai.status.value.cloudKeySet)
        compose.onNodeWithTag(AiKeySavedTag).assertDoesNotExist()
    }

    @Test
    fun `the cloud model is named and the cloud test needs both the agreement and a key`() {
        status { it.copy(cloudModel = "claude-opus-5-5") }
        open()
        compose.onNodeWithText("Modèle utilisé$NB: claude-opus-5-5").assertExists()
        compose.onNodeWithTag(aiTestTag(TestTarget.CLOUD)).assertIsNotEnabled()
        compose.onNodeWithText("Pour tester le cloud, acceptez l'envoi du texte et enregistrez une clé.").assertExists()

        status { it.copy(cloudConsent = true, cloudKeySet = true) }
        compose.onNodeWithTag(aiTestTag(TestTarget.CLOUD)).assertIsEnabled()
        compose.tap(aiTestTag(TestTarget.CLOUD))
        compose.onNodeWithText("Réponse reçue (IA cloud, modèle fake)$NB: «${NB}OK$NB»").assertExists()
    }

    @Test
    fun `the three guard rails are stated`() {
        open()
        compose.onNodeWithText("Chaque question cite son passage.").assertExists()
        compose.onNodeWithText("Une question dont le passage est introuvable est rejetée.").assertExists()
        compose.onNodeWithText("Rien ne part dans le cloud sans votre accord.").assertExists()
    }

    @Test
    fun `wifi only is read from the settings for the question`() {
        fake.settings.state.value = AppSettings(wifiOnlyDownloads = false)
        fake.voices.unmetered = false
        open()
        compose.tap(aiDownloadTag(model.id))
        // Mobile data allowed by the person: no question, and the manager is told so.
        assertEquals(listOf(model.id to true), ai.downloads)
    }
}
