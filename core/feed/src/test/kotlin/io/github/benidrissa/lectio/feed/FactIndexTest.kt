package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.Passage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class FactIndexTest {
    @Test
    fun overlappingStretchesOfOneBlockBecomeOne() {
        assertEquals(listOf(Passage(1, 0, 20)), FactIndex.merge(listOf(Passage(1, 0, 10), Passage(1, 5, 20))))
    }

    @Test
    fun aStretchInsideAnotherDisappearsInIt() {
        assertEquals(listOf(Passage(1, 0, 20)), FactIndex.merge(listOf(Passage(1, 0, 20), Passage(1, 5, 10))))
    }

    @Test
    fun aChainOfOverlapsBecomesOne() {
        val chain = listOf(Passage(1, 14, 20), Passage(1, 0, 10), Passage(1, 8, 15))
        assertEquals(listOf(Passage(1, 0, 20)), FactIndex.merge(chain))
    }

    @Test
    fun touchingStretchesStayApart() {
        val touching = listOf(Passage(1, 0, 10), Passage(1, 10, 20))
        assertEquals(touching, FactIndex.merge(touching))
    }

    @Test
    fun equalStartsMerge() {
        assertEquals(listOf(Passage(1, 5, 12)), FactIndex.merge(listOf(Passage(1, 5, 8), Passage(1, 5, 12))))
        assertEquals(listOf(Passage(1, 5, 12)), FactIndex.merge(listOf(Passage(1, 5, 12), Passage(1, 5, 8))))
    }

    @Test
    fun differentBlocksNeverMerge() {
        val blocks = listOf(Passage(1, 0, 10), Passage(2, 0, 10))
        assertEquals(blocks, FactIndex.merge(blocks))
    }

    @Test
    fun theResultIsSortedByBlockThenStart() {
        val merged = FactIndex.merge(listOf(Passage(3, 0, 5), Passage(1, 20, 30), Passage(1, 0, 5), Passage(2, 7, 9)))
        assertEquals(listOf(Passage(1, 0, 5), Passage(1, 20, 30), Passage(2, 7, 9), Passage(3, 0, 5)), merged)
    }

    @Test
    fun noPassageGivesNoPassage() {
        assertEquals(emptyList<Passage>(), FactIndex.merge(emptyList()))
    }

    @Test
    fun theIdIsStableAndReadable() {
        val p = Passage(4, 12, 80)
        assertEquals(FactId("doc-a#4:12-80"), FactIndex.id("doc-a", p))
        assertEquals(FactIndex.id("doc-a", p), FactIndex.id("doc-a", Passage(4, 12, 80)))
    }

    @Test
    fun theIdDiffersByDocumentBlockAndRange() {
        val base = FactIndex.id("doc-a", Passage(4, 12, 80))
        assertNotEquals(base, FactIndex.id("doc-b", Passage(4, 12, 80)))
        assertNotEquals(base, FactIndex.id("doc-a", Passage(5, 12, 80)))
        assertNotEquals(base, FactIndex.id("doc-a", Passage(4, 13, 80)))
        assertNotEquals(base, FactIndex.id("doc-a", Passage(4, 12, 81)))
    }
}
