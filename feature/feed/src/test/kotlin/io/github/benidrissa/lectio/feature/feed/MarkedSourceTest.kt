package io.github.benidrissa.lectio.feature.feed

import org.junit.Assert.assertEquals
import org.junit.Test

class MarkedSourceTest {
    private val sentence = "Les souvenirs de la journée se consolident pendant le sommeil profond."

    private fun marked(matched: List<String>) = markMatched(sentence, matched).filter { it.marked }.map { it.text }

    @Test
    fun piecesPutEndToEndGiveTheSentenceBack() {
        assertEquals(sentence, markMatched(sentence, listOf("sommeil", "profond")).joinToString("") { it.text })
    }

    @Test
    fun wordsAreMarkedWithoutRegardToAccentsOrCase() {
        assertEquals(listOf("Les", "journée"), marked(listOf("JOURNEE", "les")))
    }

    @Test
    fun aStemMarksTheWordsThatStartWithIt() {
        assertEquals(listOf("consolident"), marked(listOf("consolid")))
    }

    @Test
    fun aShortPieceMarksOnlyTheWholeWord() {
        assertEquals(listOf("le"), marked(listOf("le")))
    }

    @Test
    fun nothingMatchedLeavesTheSentenceAsOnePiece() {
        assertEquals(1, markMatched(sentence, emptyList()).size)
        assertEquals(emptyList<String>(), marked(emptyList()))
    }
}
