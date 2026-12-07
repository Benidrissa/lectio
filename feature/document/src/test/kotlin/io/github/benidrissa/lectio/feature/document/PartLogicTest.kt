package io.github.benidrissa.lectio.feature.document

import io.github.benidrissa.lectio.model.ReadingPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PartLogicTest {
    @Test
    fun `a document is long when its full reading takes more than an hour`() {
        assertFalse(isLongDocument(13_800, 230))
        assertTrue(isLongDocument(13_801, 230))
        assertTrue(isLongDocument(700_000, 230))
        assertFalse(isLongDocument(20_000, 400))
    }

    @Test
    fun `the budget of a part is what can be read in the time, times three`() {
        assertEquals(5 * 230 * 3, partWordBudget(5, 230))
        assertEquals(60 * 230 * 3, partWordBudget(60, 230))
        assertTrue(partWordBudget(60, 0) > 0)
    }

    @Test
    fun `the outline lists titled sections with the words of each part, sub-sections included`() {
        val (_, content) = textbook(chapters = 3, sections = 2, wordsPerSection = 1_000)
        val outline = buildOutline(content)!!
        assertEquals(9, outline.rows.size)
        val chapter = outline.rows.first { it.title == "Chapitre 1" }
        assertEquals(50 + 2_000, chapter.part.wordCount)
        assertEquals(1, outline.topLevel)
        assertEquals(3 * 2_050, outline.totalWords)
    }

    @Test
    fun `a document without headings has no outline`() {
        val (_, content) = textbook(chapters = 1, sections = 0)
        assertNull(buildOutline(content.copy(sections = content.sections.take(1))))
    }

    @Test
    fun `the proposed part follows the reading position and the time`() {
        val (info, content) = textbook(chapters = 10, sections = 3, wordsPerSection = 1_500)
        val outline = buildOutline(content)!!
        val lastChapterBlock = content.blocks.last().index
        val short = resolvePart(PartPick.Auto, outline, info.copy(lastBlock = lastChapterBlock), 5, 230)!!
        // 5 minutes at 230 words per minute, times three: 3 450 words, so a section and not the whole chapter (4 550 words).
        assertEquals("Section 10.3", short.title)
        val long = resolvePart(PartPick.Auto, outline, info.copy(lastBlock = lastChapterBlock), 60, 230)!!
        assertEquals("Chapitre 10", long.title)
    }

    @Test
    fun `choosing the whole document or a section is respected, and a part that is everything is no part`() {
        val (info, content) = textbook(chapters = 4, sections = 2)
        val outline = buildOutline(content)!!
        assertNull(resolvePart(PartPick.Whole, outline, info, 5, 230))
        val chosen = resolvePart(PartPick.Section(outline.rows[3].section), outline, info, 5, 230)
        assertNotNull(chosen)
        assertEquals(outline.rows[3].title, chosen!!.title)
        assertNull(resolvePart(PartPick.Auto, null, info, 5, 230))
        assertNull("an out of range section is ignored", resolvePart(PartPick.Section(9_999), outline, info, 5, 230))
    }

    @Test
    fun `a plan is about a part only when it covers exactly its blocks`() {
        val (_, content) = textbook(chapters = 2, sections = 1)
        val outline = buildOutline(content)!!
        val part = outline.part(outline.rows.first().section)!!
        assertTrue(ReadingPlan(firstBlock = part.firstBlock, lastBlock = part.lastBlock).isAbout(part))
        assertFalse(ReadingPlan().isAbout(part))
        assertTrue(ReadingPlan().isAbout(null))
        assertFalse(ReadingPlan(firstBlock = 0, lastBlock = 3).isAbout(null))
        assertEquals(part.firstBlock, ReadingPlan().over(part).firstBlock)
        assertNull(ReadingPlan(firstBlock = 1, lastBlock = 2).over(null).lastBlock)
    }

    @Test
    fun `the filter ignores accents, case and order of words`() {
        val (_, content) = textbook(chapters = 2, sections = 2)
        val rows = buildOutline(content)!!.rows.map { it.copy(title = it.title.replace("Section", "Sécrétion")) }
        assertEquals(2, rows.matching("secretion 2.").size)
        assertEquals(rows.size, rows.matching("  ").size)
        assertTrue(rows.matching("zzz").isEmpty())
    }

    @Test
    fun `six hundred sections stay quick to outline`() {
        val (_, content) = textbook(chapters = 60, sections = 9, wordsPerSection = 800)
        val started = System.nanoTime()
        val outline = buildOutline(content)!!
        assertEquals(600, outline.rows.size)
        assertTrue("took ${(System.nanoTime() - started) / 1_000_000} ms", (System.nanoTime() - started) < 5_000_000_000L)
    }
}
