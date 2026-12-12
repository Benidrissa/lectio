package io.github.benidrissa.lectio.feature.settings

import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.BackupReport
import io.github.benidrissa.lectio.model.BackupService
import io.github.benidrissa.lectio.testing.FakeGraph
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class BackupTest {
    @get:Rule val compose = createComposeRule()

    private val fake = FakeGraph()
    private var outcome: Result<BackupReport> = Result.success(BackupReport(documents = 12, cards = 87))
    private val backup = RecordingBackup { outcome }
    private val graph = graphWith(fake, backup)
    private val target = Uri.parse("content://com.example.documents/document/sauvegarde.lectio")
    private val source = Uri.parse("content://com.example.documents/document/ancienne.lectio")
    private val registry =
        ScriptedRegistry { contract, _ ->
            when (contract) {
                is ActivityResultContracts.CreateDocument -> target
                is ActivityResultContracts.OpenDocument -> source
                else -> null
            }
        }

    private fun open() {
        compose.show(graph, registry) { SettingsHost(start = SettingsPage.BACKUP) }
    }

    private fun type(tag: String, text: String) {
        compose.onNodeWithTag(tag).performTextInput(text)
        compose.settle()
    }

    private fun fillPasswords(password: String = "un-mot-de-passe", confirmation: String = password) {
        type(ExportPasswordTag, password)
        type(ExportConfirmTag, confirmation)
    }

    @Test
    fun `the page says what the backup carries beside synchronisation and that only the password opens the file`() {
        open()
        compose.onNodeWithText("Sauvegarde et transfert").assertExists()
        compose.onNodeWithText("La synchronisation garde vos livres, vos réglages et votre historique d'apprentissage à jour entre vos appareils.", substring = true).assertExists()
        compose.onNodeWithText("Cette sauvegarde est une copie de votre bibliothèque, à une date, dans un fichier à vous", substring = true).assertExists()
        compose.onNodeWithText("Flux (vos points, votre série) n'y est pas.", substring = true).assertExists()
        compose.onNodeWithText("Gardez le fichier dans Drive ou envoyez-le sur un autre téléphone", substring = true).assertExists()
        compose.onNodeWithText("Seul le mot de passe l'ouvre.", substring = true).assertExists()
    }

    @Test
    fun `the page says that the stored translations and what was spent are in the file`() {
        open()
        compose.onNodeWithText("traductions enregistrées et montants dépensés", substring = true).assertExists()
    }

    @Test
    fun `a lost password is said to be unrecoverable`() {
        open()
        compose.onNodeWithText("Si vous perdez ce mot de passe, la sauvegarde ne pourra pas être récupérée", substring = true).assertExists()
    }

    @Test
    fun `the export waits for a password typed twice the same`() {
        open()
        compose.onNodeWithTag(ExportButtonTag).assertIsNotEnabled()
        fillPasswords(password = "court", confirmation = "court")
        compose.onNodeWithText("Le mot de passe doit comporter au moins 8 caractères.").assertExists()
        compose.onNodeWithTag(ExportButtonTag).assertIsNotEnabled()

        type(ExportPasswordTag, "e-assez-long")
        compose.onNodeWithTag(ExportButtonTag).assertIsNotEnabled()
        compose.onNodeWithText("Les deux mots de passe ne sont pas identiques.").assertExists()

        // Typing goes on at the end of each field: both now read "courte-assez-long".
        type(ExportConfirmTag, "e-assez-long")
        compose.onNodeWithText("Les deux mots de passe ne sont pas identiques.").assertDoesNotExist()
        compose.onNodeWithTag(ExportButtonTag).assertIsEnabled()
    }

    @Test
    fun `the backup is written where the person chose, with the suggested name and the password`() {
        open()
        fillPasswords("un-mot-de-passe")
        compose.onNodeWithTag(ExportButtonTag).assertIsEnabled()
        compose.tap(ExportButtonTag)

        val name = registry.inputs.single() as String
        assertTrue("the name is $name", Regex("lectio-sauvegarde-\\d{4}-\\d{2}-\\d{2}\\.lectio").matches(name))
        assertEquals(listOf(target.toString() to "un-mot-de-passe"), backup.exports)
        compose.onNodeWithText("Sauvegarde exportée$NB: 12 documents, 87 fiches.").assertExists()
    }

    @Test
    fun `the report speaks of one document and one card in the singular`() {
        outcome = Result.success(BackupReport(documents = 1, cards = 1))
        open()
        fillPasswords()
        compose.tap(ExportButtonTag)
        compose.onNodeWithText("Sauvegarde exportée$NB: 1 document, 1 fiche.").assertExists()
    }

    @Test
    fun `the passwords are cleared once the backup is written`() {
        open()
        fillPasswords()
        compose.tap(ExportButtonTag)
        compose.onNodeWithTag(ExportPasswordTag).assert(isEmptyField)
        compose.onNodeWithTag(ExportConfirmTag).assert(isEmptyField)
        compose.onNodeWithTag(ExportButtonTag).assertIsNotEnabled()
    }

    @Test
    fun `a failed export shows the reason and keeps the passwords for another try`() {
        outcome = Result.failure(Exception("La sauvegarde n'a pas pu être écrite à l'emplacement choisi."))
        open()
        fillPasswords()
        compose.tap(ExportButtonTag)
        compose.onNodeWithText("La sauvegarde n'a pas pu être écrite à l'emplacement choisi.").assertExists()
        compose.onNodeWithTag(ExportButtonTag).assertIsEnabled()
    }

    @Test
    fun `a failure without a message still gets a sentence of its own`() {
        outcome = Result.failure(IllegalStateException())
        open()
        fillPasswords()
        compose.tap(ExportButtonTag)
        compose.onNodeWithText("L'export a échoué. Votre bibliothèque n'a pas été modifiée.").assertExists()
    }

    @Test
    fun `a backup is imported with its own password and the report is shown`() {
        open()
        compose.tap(ImportButtonTag)
        // The file is chosen; its own password is asked on the page.
        compose.onNodeWithTag(ImportChosenTag).assertExists()
        compose.onNodeWithText("Fichier choisi$NB: fichier de sauvegarde").assertExists()
        compose.onNodeWithTag(ImportConfirmTag).assertIsNotEnabled()
        type(ImportPasswordTag, "celui-de-l-ancien")
        compose.tap(ImportConfirmTag)

        assertEquals(listOf(source.toString() to "celui-de-l-ancien"), backup.imports)
        compose.onNodeWithText("Sauvegarde importée$NB: 12 documents, 87 fiches.").assertExists()
        compose.onNodeWithTag(ImportPasswordTag).assertDoesNotExist()
    }

    @Test
    fun `a wrong password is reported in the words of the service`() {
        outcome =
            Result.failure(Exception("Mot de passe incorrect$NB: cette sauvegarde ne s'ouvre pas avec ce mot de passe."))
        open()
        compose.tap(ImportButtonTag)
        type(ImportPasswordTag, "mauvais")
        compose.tap(ImportConfirmTag)
        compose.onNodeWithText("Mot de passe incorrect$NB: cette sauvegarde ne s'ouvre pas avec ce mot de passe.").assertExists()
        compose.onNodeWithTag(BackupOutcomeTag).assertExists()
    }

    @Test
    fun `giving up the import asks nothing of the service`() {
        open()
        compose.tap(ImportButtonTag)
        type(ImportPasswordTag, "abc")
        compose.tap(ImportCancelTag)
        assertTrue(backup.imports.isEmpty())
        compose.onNodeWithTag(ImportPasswordTag).assertDoesNotExist()
        // The person can choose a file again.
        compose.onNodeWithTag(ImportButtonTag).assertIsEnabled()
    }

    @Test
    fun `while a backup is being written nothing else can be started, and the wait is shown`() {
        val gate = CompletableDeferred<Unit>()
        val slow =
            object : BackupService {
                override suspend fun export(targetUri: String, password: CharArray): Result<BackupReport> {
                    gate.await()
                    return Result.success(BackupReport(documents = 2, cards = 5))
                }

                override suspend fun import(sourceUri: String, password: CharArray): Result<BackupReport> = export(sourceUri, password)
            }
        compose.show(graphWith(fake, slow), registry) { SettingsHost(start = SettingsPage.BACKUP) }
        fillPasswords()
        compose.tap(ExportButtonTag)

        compose.onNodeWithTag(BackupWorkingTag).assertExists()
        compose.onNodeWithText("Export en cours…").assertExists()
        compose.onNodeWithTag(ExportButtonTag).assertIsNotEnabled()
        compose.onNodeWithTag(ImportButtonTag).assertIsNotEnabled()

        gate.complete(Unit)
        compose.settle()
        compose.onNodeWithTag(BackupWorkingTag).assertDoesNotExist()
        compose.onNodeWithText("Sauvegarde exportée$NB: 2 documents, 5 fiches.").assertExists()
        compose.onNodeWithTag(ImportButtonTag).assertIsEnabled()
    }
}
