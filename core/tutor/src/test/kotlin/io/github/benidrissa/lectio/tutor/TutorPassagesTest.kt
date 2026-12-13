package io.github.benidrissa.lectio.tutor

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.Section
import io.github.benidrissa.lectio.model.SectionRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TutorPassagesTest {
    private fun block(index: Int, kind: BlockKind, text: String, section: Int = 0) = Block(index = index, kind = kind, text = text, section = section)

    private val content =
        DocumentContent(
            blocks =
                listOf(
                    block(0, BlockKind.HEADING, "La mémoire de travail"),
                    block(1, BlockKind.PARAGRAPH, "La mémoire de travail garde peu d'éléments à la fois."),
                    block(2, BlockKind.IMAGE, ""),
                    block(3, BlockKind.PARAGRAPH, "Répéter un élément le maintient disponible."),
                    block(4, BlockKind.HEADING, "L'oubli", section = 1),
                    block(5, BlockKind.PARAGRAPH, "Sans rappel, la trace s'efface vite.", section = 1),
                ),
            sections =
                listOf(
                    Section(0, "La mémoire de travail", 1, SectionRole.BODY, 0, 3, 14),
                    Section(1, "L'oubli", 1, SectionRole.BODY, 4, 5, 6),
                ),
        )

    @Test
    fun `the passage is the text of the blocks on screen, under the heading of the section it opens in`() {
        val passage = TutorPassages.of("Cours de psychologie", content, 1, 3)
        assertEquals("Cours de psychologie", passage.documentTitle)
        assertEquals("La mémoire de travail", passage.heading)
        assertEquals("La mémoire de travail garde peu d'éléments à la fois.\n\nRépéter un élément le maintient disponible.", passage.text)
        assertEquals(1, passage.firstBlock)
        assertEquals(3, passage.lastBlock)
        assertFalse(passage.cut)
    }

    @Test
    fun `a passage that starts with the heading does not repeat it`() {
        val passage = TutorPassages.of("Cours", content, 0, 1)
        assertEquals("", passage.heading)
        assertTrue(passage.text.startsWith("La mémoire de travail\n\n"))
    }

    @Test
    fun `the range is taken in any order and brought back inside the document`() {
        assertEquals(TutorPassages.of("Cours", content, 4, 5), TutorPassages.of("Cours", content, 5, 4))
        val wide = TutorPassages.of("Cours", content, -3, 99)
        assertEquals(0, wide.firstBlock)
        assertEquals(5, wide.lastBlock)
    }

    @Test
    fun `a screen that shows only a picture gives the text that follows it`() {
        val passage = TutorPassages.of("Cours", content, 2, 2)
        assertEquals("Répéter un élément le maintient disponible.", passage.text)
        assertEquals(3, passage.firstBlock)
    }

    @Test
    fun `a document without text gives a blank passage`() {
        val pictures = DocumentContent(listOf(block(0, BlockKind.IMAGE, ""), block(1, BlockKind.IMAGE, " ")), listOf(Section(0, "", 0, SectionRole.BODY, 0, 1, 0)))
        assertTrue(TutorPassages.of("Album", pictures, 0, 1).isBlank)
        assertTrue(TutorPassages.of("Vide", DocumentContent(emptyList(), emptyList()), 0, 0).isBlank)
    }

    @Test
    fun `more text than the limit keeps whole blocks from the start and says it was cut`() {
        val passage = TutorPassages.of("Cours", content, 0, 5, maxChars = 90)
        assertTrue(passage.cut)
        assertEquals("La mémoire de travail\n\nLa mémoire de travail garde peu d'éléments à la fois.", passage.text)
        assertEquals(1, passage.lastBlock)
    }

    @Test
    fun `a first block longer than the limit is cut at the end of a sentence`() {
        val long = "Première phrase assez longue pour compter. Deuxième phrase qui dépasse la limite fixée."
        val one = DocumentContent(listOf(block(0, BlockKind.PARAGRAPH, long)), listOf(Section(0, "", 0, SectionRole.BODY, 0, 0, 13)))
        val passage = TutorPassages.of("Cours", one, 0, 0, maxChars = 60)
        assertTrue(passage.cut)
        assertEquals("Première phrase assez longue pour compter.", passage.text)
    }

    @Test
    fun `a passage is shortened for a small model by whole paragraphs, and says that it was cut`() {
        val short = TutorPassage("Titre", "Section", "Un paragraphe.\n\nUn autre.", 3, 4)
        assertTrue(TutorPassages.shortened(short, 3_000) === short)

        val paragraph = "Une phrase du passage. ".repeat(20).trim()
        val long = short.copy(text = listOf(paragraph, paragraph, paragraph).joinToString("\n\n"))
        val cut = TutorPassages.shortened(long, 2 * paragraph.length + 10)
        assertEquals("$paragraph\n\n$paragraph", cut.text)
        assertTrue(cut.cut)
        // Everything else is kept: it is still the same place of the same document.
        assertEquals(long.copy(text = cut.text, cut = true), cut)

        // A first paragraph too long by itself is cut at the end of a sentence.
        val one = TutorPassages.shortened(long, 100)
        assertTrue(one.text.length <= 100)
        assertTrue(one.text.endsWith("."))
        assertTrue(one.cut)
    }
}
