package io.github.benidrissa.lectio.data

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.data.backup.BackupLayout
import io.github.benidrissa.lectio.model.CloudModel
import io.github.benidrissa.lectio.model.DocumentKeySentences
import io.github.benidrissa.lectio.model.KeyPick
import io.github.benidrissa.lectio.model.KeySentenceSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** The sentences an AI chose for the skim mode: kept beside their document, gone with it, carried by a backup, never believed blindly. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class KeySentenceFilesTest : DataTestBase() {
    private val password = "un mot de passe solide".toCharArray()

    private val sample =
        DocumentKeySentences(
            picks = mapOf(3 to KeyPick(listOf(2), text = 1234, model = "claude-opus-5-5"), 4 to KeyPick(emptyList(), text = -7, model = "claude-opus-5-5")),
            spentUsd = 0.0412,
            acceptedUsd = 0.0,
            requests = 2,
        )

    @Test
    fun whatIsKeptIsReadBackFromTheDocumentsOwnDirectory() = runBlocking {
        val info = data.documents.add(newDocument("Texte"))
        assertEquals(DocumentKeySentences(), data.keySentences.read(info.id))
        val file = File(documentDirectory(info.id), "key-sentences.json")
        assertFalse("nothing is created before something is written", file.exists())

        assertEquals(sample, data.keySentences.update(info.id) { sample })
        assertTrue(file.isFile)
        assertEquals(sample, data.keySentences.read(info.id))
        assertFalse(File(file.parentFile, "key-sentences.json.tmp").exists())

        // An update sees what is kept: a second request adds to the first, it does not replace it.
        val next = data.keySentences.update(info.id) { it.copy(picks = it.picks + (9 to KeyPick(listOf(0, 1), 5, "claude-haiku-5-5")), spentUsd = it.spentUsd + 0.01, requests = it.requests + 1) }
        assertEquals(setOf(3, 4, 9), next.picks.keys)
        assertEquals(0.0512, next.spentUsd, 1e-12)
        assertEquals(3, data.keySentences.read(info.id).requests)
    }

    @Test
    fun deletingTheDocumentDeletesThemAndALateAnswerDoesNotBringItBack() = runBlocking {
        val info = data.documents.add(newDocument("Texte"))
        data.keySentences.update(info.id) { sample }
        data.documents.delete(info.id)
        assertFalse(documentDirectory(info.id).exists())

        data.keySentences.update(info.id) { sample }
        assertFalse(documentDirectory(info.id).exists())
        assertEquals(DocumentKeySentences(), data.keySentences.read(info.id))
        // An id that would lead out of the documents directory writes nothing anywhere.
        data.keySentences.update("../../x") { sample }
        assertFalse(File(root, "x").exists())
    }

    @Test
    fun aFileThatMakesNoSenseIsNotBelieved() = runBlocking {
        val info = data.documents.add(newDocument("Texte"))
        val file = File(documentDirectory(info.id), "key-sentences.json")
        file.writeText("pas du JSON")
        assertEquals(DocumentKeySentences(), data.keySentences.read(info.id))

        file.writeText(
            """{"picks":{"2":{"sentences":[1,1,3,4],"text":5,"model":"m"},"-1":{"sentences":[0]},"6":{"sentences":[-2]},"7":{"sentences":[]}},""" +
                """"spentUsd":-3.0,"acceptedUsd":9.0,"requests":-4,"unknown":true}""",
        )
        val read = data.keySentences.read(info.id)
        assertEquals(mapOf(2 to KeyPick(listOf(1, 3), 5, "m"), 7 to KeyPick()), read.picks)
        assertEquals(0.0, read.spentUsd, 0.0)
        assertEquals(0.0, read.acceptedUsd, 0.0)
        assertEquals(0, read.requests)

        // What was accepted is never more than what was spent: a pause cannot be pushed away by a file.
        file.writeText("""{"spentUsd":1.5,"acceptedUsd":40.0}""")
        assertEquals(1.5, data.keySentences.read(info.id).acceptedUsd, 0.0)
    }

    @Test
    fun theyTravelWithTheBackupButTheAutomaticModeDoesNot() = runBlocking {
        val info = data.documents.add(newDocument("Article", blocks = 4))
        data.keySentences.update(info.id) { sample }
        File(documentDirectory(info.id), "key-sentences.json.tmp").writeText("half written")
        data.settings.update { it.copy(keySentences = KeySentenceSettings(auto = true, model = CloudModel.SMALL)) }
        assertEquals(KeySentenceSettings(auto = true, model = CloudModel.SMALL), data.settings.current().keySentences)

        val file = File(folder.root, "sauvegarde.lectio")
        data.backup.export(Uri.fromFile(file).toString(), password).getOrThrow()
        val (other, otherRoot) = anotherPhone()
        other.backup.import(Uri.fromFile(file).toString(), password).getOrThrow()

        assertEquals(sample, other.keySentences.read(info.id))
        assertFalse(File(documentDirectory(info.id, otherRoot), "key-sentences.json.tmp").exists())
        // The choice of the model follows; sending text by itself is turned on again by the person, on the new phone.
        assertEquals(KeySentenceSettings(auto = false, model = CloudModel.SMALL), other.settings.current().keySentences)
    }

    @Test
    fun theBackupLayoutTakesTheFileAtTheTopOfTheDocumentOnly() {
        assertTrue(BackupLayout.isDocumentFile("key-sentences.json"))
        for (bad in listOf("key-sentences.json.tmp", "key-sentences.json/x", "images/../key-sentences.json", "key-sentences.jsonx", "translations/key-sentences.json/a/b/c/d")) {
            assertFalse(bad, BackupLayout.isDocumentFile(bad))
        }
        assertEquals("id" to "key-sentences.json", BackupLayout.parse("documents/id/key-sentences.json"))
    }
}
