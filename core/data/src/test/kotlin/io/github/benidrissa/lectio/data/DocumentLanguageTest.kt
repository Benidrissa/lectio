package io.github.benidrissa.lectio.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The person can say which language a document is written in, when the import could not tell or told wrong. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class DocumentLanguageTest : DataTestBase() {
    @Test
    fun setLanguageChangesWhatGetAndTheObservedListReturn() = runBlocking {
        val info = addDocument()
        assertEquals("fr", info.language)

        data.documents.setLanguage(info.id, "en")

        assertEquals("en", data.documents.get(info.id)?.language)
        assertEquals(listOf("en"), data.documents.observeAll().first().map { it.language })
        assertEquals("en", data.documents.observe(info.id).first()?.language)
    }

    @Test
    fun setLanguageLeavesTheRestOfTheDocumentAlone() = runBlocking {
        val info = addDocument(title = "Un autre article", withImages = true, withOriginal = true)
        val other = addDocument(title = "Le voisin")

        data.documents.setLanguage(info.id, "und")

        assertEquals(info.copy(language = "und"), data.documents.get(info.id))
        assertEquals(other, data.documents.get(other.id))
        assertEquals("fr", data.documents.get(other.id)?.language)
    }

    @Test
    fun setLanguageDoesNothingForAnUnknownId() = runBlocking {
        val info = addDocument()
        val before = data.documents.observeAll().first()

        data.documents.setLanguage("absent", "en")

        assertNull(data.documents.get("absent"))
        assertEquals(before, data.documents.observeAll().first())
        assertEquals("fr", data.documents.get(info.id)?.language)
    }
}
