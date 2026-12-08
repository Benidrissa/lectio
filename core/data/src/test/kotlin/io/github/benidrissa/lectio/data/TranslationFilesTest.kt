package io.github.benidrissa.lectio.data

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.data.backup.BackupLayout
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.TranslationSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** Where translations live, that they leave with their document and travel with a backup, and the limits of the new settings. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TranslationFilesTest : DataTestBase() {
    private val password = "un mot de passe solide".toCharArray()

    private fun write(directory: File, relative: String, text: String) {
        File(directory, relative).apply { parentFile?.mkdirs() }.writeText(text)
    }

    @Test
    fun translationsLiveInsideTheDocumentsOwnDirectory() = runBlocking {
        val info = data.documents.add(newDocument("Texte"))
        val directory = data.translationsDirectory(info.id)
        assertEquals(File(documentDirectory(info.id, root), "translations"), directory)
        assertFalse("nothing is created before something is written", directory.exists())
        // An id that leads out of the documents directory never gives a path outside it.
        assertFalse(data.translationsDirectory("../../x").normalize().path.contains("/x/translations"))
    }

    @Test
    fun deletingADocumentDeletesItsTranslations() = runBlocking {
        val info = data.documents.add(newDocument("Texte"))
        val directory = data.translationsDirectory(info.id)
        write(directory, "fr_to_en/cloud/0.json", "{}")
        write(directory, "state.json", "{}")
        data.documents.delete(info.id)
        assertFalse(directory.exists())
        assertFalse(documentDirectory(info.id, root).exists())
    }

    @Test
    fun theBackupLayoutAcceptsOnlyTheFilesTheTranslatorWrites() {
        for (ok in listOf("translations/state.json", "translations/fr_to_en/glossary.json", "translations/fr_to_en/cloud/12.json", "translations/en_to_fr/local_model/0.json")) {
            assertTrue(ok, BackupLayout.isDocumentFile(ok))
        }
        for (bad in listOf(
            "translations", "translations/", "translations/..", "translations/../content.json", "translations/a/b/c/d.json",
            "translations/fr_to_en/cloud/0.json.tmp", "translations/fr_to_en/cloud/0.json.bad", "translations/x.bin", "translations//a.json",
            "translations/a\\b.json", "translations/ab c.json", "translations/a/../../x.json",
        )) {
            assertFalse(bad, BackupLayout.isDocumentFile(bad))
        }
        assertEquals("id" to "translations/state.json", BackupLayout.parse("documents/id/translations/state.json"))
        assertNull(BackupLayout.parse("documents/id/translations/../content.json"))
    }

    @Test
    fun translationsTravelWithTheEncryptedBackup() = runBlocking {
        val info = data.documents.add(newDocument("Article", blocks = 4))
        val source = data.translationsDirectory(info.id)
        write(source, "fr_to_en/cloud/0.json", """{"v":1,"blocks":[]}""")
        write(source, "fr_to_en/glossary.json", """{"v":1}""")
        write(source, "state.json", """{"v":1,"spentUsd":0.12}""")
        write(source, "fr_to_en/cloud/0.json.tmp", "half written")
        write(source, "fr_to_en/cloud/1.json.bad", "set aside")

        val file = File(folder.root, "sauvegarde.lectio")
        data.backup.export(Uri.fromFile(file).toString(), password).getOrThrow()

        val (other, otherRoot) = anotherPhone()
        other.backup.import(Uri.fromFile(file).toString(), password).getOrThrow()
        val target = other.translationsDirectory(info.id)
        assertEquals("""{"v":1,"blocks":[]}""", File(target, "fr_to_en/cloud/0.json").readText())
        assertEquals("""{"v":1,"spentUsd":0.12}""", File(target, "state.json").readText())
        assertTrue(File(target, "fr_to_en/glossary.json").isFile)
        assertFalse(File(target, "fr_to_en/cloud/0.json.tmp").exists())
        assertFalse(File(target, "fr_to_en/cloud/1.json.bad").exists())
        assertNotNull(otherRoot)
    }

    @Test
    fun fontScaleKeepsTheWholeZoomRangeAndNothingBeyond() = runBlocking {
        data.settings.update { it.copy(reader = it.reader.copy(fontScale = 3.2f)) }
        assertEquals(3.2f, data.settings.current().reader.fontScale, 0f)
        data.settings.update { it.copy(reader = it.reader.copy(fontScale = 9f)) }
        assertEquals(ReaderSettings.MAX_FONT_SCALE, data.settings.current().reader.fontScale, 0f)
        data.settings.update { it.copy(reader = it.reader.copy(fontScale = 0.1f)) }
        assertEquals(ReaderSettings.MIN_FONT_SCALE, data.settings.current().reader.fontScale, 0f)
        data.settings.update { it.copy(reader = it.reader.copy(fontScale = Float.NaN)) }
        assertEquals(1f, data.settings.current().reader.fontScale, 0f)
    }

    @Test
    fun hintsSeenStaysSmall() = runBlocking {
        val many = (1..100).map { "hint$it" }.toSet() + "" + "x".repeat(65) + AppSettings.HINT_READER_ZOOM
        data.settings.update { it.copy(hintsSeen = many) }
        val kept = data.settings.current().hintsSeen
        assertEquals(32, kept.size)
        assertTrue(kept.all { it.length in 1..64 })
        data.settings.update { it.copy(hintsSeen = setOf(AppSettings.HINT_READER_ZOOM, AppSettings.HINT_TRANSLATION_NOTE)) }
        assertEquals(setOf(AppSettings.HINT_READER_ZOOM, AppSettings.HINT_TRANSLATION_NOTE), data.settings.current().hintsSeen)
    }

    @Test
    fun spendingStepIsAlwaysOneOfTheOfferedSteps() = runBlocking {
        for (step in TranslationSettings.SPENDING_STEPS) {
            data.settings.update { it.copy(translation = it.translation.copy(spendingStepUsd = step)) }
            assertEquals(step, data.settings.current().translation.spendingStepUsd)
        }
        for ((given, expected) in listOf(0 to 1, -3 to 1, 3 to 2, 4 to 5, 100 to 20, Int.MAX_VALUE to 20, Int.MIN_VALUE to 1)) {
            data.settings.update { it.copy(translation = it.translation.copy(spendingStepUsd = given)) }
            assertEquals("for $given", expected, data.settings.current().translation.spendingStepUsd)
        }
    }
}
