package io.github.benidrissa.lectio.feature.settings

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.PronunciationEntry
import io.github.benidrissa.lectio.testing.FakeGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class PronunciationTest {
    @get:Rule val compose = createComposeRule()

    private val graph = FakeGraph()
    private val entries get() = graph.pronunciation.entries.value

    private fun open() {
        compose.show(graph) { SettingsHost(start = SettingsPage.PRONUNCIATION) }
    }

    private fun type(tag: String, text: String) {
        compose.onNodeWithTag(tag).performTextInput(text)
        compose.settle()
    }

    @Test
    fun `the page explains the dictionary and gives the two examples`() {
        open()
        compose.onNodeWithText("Dictionnaire de prononciation").assertExists()
        compose.onNodeWithText("pour dire correctement les termes techniques et les noms propres", substring = true).assertExists()
        compose.onNodeWithText("«${NB}IRM$NB» se dit «${NB}i-r-m$NB»", substring = true).assertExists()
        compose.onNodeWithText("«${NB}Dunlosky$NB» se dit «${NB}Dun-los-ki$NB»", substring = true).assertExists()
        compose.onNodeWithTag(EmptyDictionaryTag).assertExists()
    }

    @Test
    fun `an entry is added with its written and spoken forms`() {
        open()
        compose.tap(AddPronunciationTag)
        compose.onNodeWithText("Nouvelle prononciation").assertExists()
        // Nothing can be saved until both forms are given.
        compose.onNodeWithTag(SaveEntryTag).assertIsNotEnabled()
        type(WrittenFieldTag, "IRM")
        compose.onNodeWithTag(SaveEntryTag).assertIsNotEnabled()
        type(SpokenFieldTag, "i-r-m")
        compose.onNodeWithTag(SaveEntryTag).assertIsEnabled()
        compose.tap(SaveEntryTag)
        compose.onNodeWithTag(EntryFormTag).assertDoesNotExist()

        val saved = entries.single()
        assertEquals("IRM", saved.written)
        assertEquals("i-r-m", saved.spoken)
        assertNull(saved.language)
        compose.onNodeWithText("IRM → i-r-m").assertExists()
        compose.onNodeWithTag(EmptyDictionaryTag).assertDoesNotExist()
    }

    @Test
    fun `an entry can be limited to one language`() {
        open()
        compose.tap(AddPronunciationTag)
        type(WrittenFieldTag, "Dunlosky")
        type(SpokenFieldTag, "Dun-los-ki")
        compose.onNode(hasContentDescription("Langue: Toutes les langues")).performScrollTo().performClick()
        compose.settle()
        compose.onNodeWithText("Français").performClick()
        compose.settle()
        compose.tap(SaveEntryTag)
        assertEquals("fr", entries.single().language)
        compose.onNodeWithText("Dunlosky → Dun-los-ki").assertExists()
    }

    @Test
    fun `the forms are trimmed before they are saved`() {
        open()
        compose.tap(AddPronunciationTag)
        type(WrittenFieldTag, "  ARN ")
        type(SpokenFieldTag, " a-r-n  ")
        compose.tap(SaveEntryTag)
        assertEquals("ARN", entries.single().written)
        assertEquals("a-r-n", entries.single().spoken)
    }

    @Test
    fun `giving up adds nothing`() {
        open()
        compose.tap(AddPronunciationTag)
        type(WrittenFieldTag, "IRM")
        compose.tap(CancelEntryTag)
        assertTrue(entries.isEmpty())
        compose.onNodeWithTag(EntryFormTag).assertDoesNotExist()
        compose.onNodeWithTag(AddPronunciationTag).assertExists()
    }

    @Test
    fun `an entry can be edited and keeps its identity`() {
        graph.pronunciation.entries.value = listOf(PronunciationEntry(7, "IRM", "i-r-m", "fr"))
        open()
        compose.tap(entryTag("edit", 7))
        compose.onNodeWithText("Modifier la prononciation").assertExists()
        // The form takes the place of the row, on the page.
        compose.onNodeWithTag(entryTag("row", 7)).assertDoesNotExist()
        compose.onNodeWithTag(WrittenFieldTag).assertTextContainsEditable("IRM")
        compose.onNodeWithTag(SpokenFieldTag).performTextReplacement("i-èr-èm")
        compose.settle()
        compose.tap(SaveEntryTag)

        val saved = entries.single()
        assertEquals(7L, saved.id)
        assertEquals("i-èr-èm", saved.spoken)
        assertEquals("fr", saved.language)
    }

    @Test
    fun `an entry can be deleted`() {
        graph.pronunciation.entries.value =
            listOf(PronunciationEntry(1, "IRM", "i-r-m"), PronunciationEntry(2, "Dunlosky", "Dun-los-ki"))
        open()
        compose.onNodeWithText("IRM → i-r-m").assertExists()
        compose.tap(entryTag("delete", 1))
        assertEquals(listOf("Dunlosky"), entries.map { it.written })
        compose.onNodeWithText("IRM → i-r-m").assertDoesNotExist()
        compose.tap(entryTag("delete", 2))
        assertTrue(entries.isEmpty())
        compose.onNodeWithTag(EmptyDictionaryTag).assertExists()
    }

    @Test
    fun `the list is alphabetical and each row names its language when it has one`() {
        graph.pronunciation.entries.value =
            listOf(PronunciationEntry(1, "Zola", "zo-la"), PronunciationEntry(2, "ARN", "a-r-n", "fr"), PronunciationEntry(3, "NASA", "na-za", "en"))
        open()
        val tops = listOf(2L, 3L, 1L).map { compose.onNodeWithTag(entryTag("row", it)).fetchSemanticsNode().boundsInRoot.top }
        assertEquals(tops.sorted(), tops)
        compose.onNodeWithText("Français").assertExists()
        compose.onNodeWithText("Anglais").assertExists()
    }

    @Test
    fun `the buttons of a row say which entry they act on`() {
        graph.pronunciation.entries.value = listOf(PronunciationEntry(1, "IRM", "i-r-m"))
        open()
        compose.onNodeWithContentDescription("Modifier IRM").assertExists()
        compose.onNodeWithContentDescription("Supprimer IRM").assertExists()
    }
}

private fun SemanticsNodeInteraction.assertTextContainsEditable(text: String) {
    val editable = fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
    assertEquals(text, editable)
}
