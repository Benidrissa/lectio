package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.SpeechKind
import io.github.benidrissa.lectio.model.partOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A course textbook of 700 000 words and 50 000 blocks. `stats`, `skeleton`, `timeBudget` and `detectType` take a fraction of a second
 * each, even cold, on a quiet machine; the limit for them is a few times that. `speech` is bounded by the cleaning of the text toolkit
 * (`SpeechText.spoken`, which costs a fraction of a microsecond for each character it is given), of which the coach spares what it can
 * and batches the rest: its limit is wider (2 to 7 s on a quiet machine, over 20 s when a dozen builds share the CPU). The test is there to catch a step that grows faster than the document (a rescan of the whole
 * text for each block would take minutes), not to time the machine, so the limits are on the CPU time of the thread, which a busy
 * machine stretches less than the wall clock.
 */
class LargeDocumentTest {
    private val coach = LectioCoach()
    private val slow = ArrayList<String>()

    /** Runs [block], prints how long it took, and notes it when it used more than [limitSeconds] of CPU. */
    private inline fun <T> timed(label: String, limitSeconds: Double, block: () -> T): T {
        val started = System.nanoTime()
        val (result, cpu) = cpuSeconds(block)
        println("LARGE $label: cpu ${"%.3f".format(cpu)} s, wall ${"%.3f".format((System.nanoTime() - started) / 1e9)} s")
        if (cpu >= limitSeconds) slow.add("$label used ${"%.3f".format(cpu)} s of CPU (limit $limitSeconds)")
        return result
    }

    private fun assertNothingSlow() = assertTrue(slow.joinToString("; "), slow.isEmpty())

    @Test
    fun everyOperationStaysFastOnAHugeTextbook() {
        // Warm the JIT on a smaller book so that the figures below are those of a running app.
        val warm = bigTextbook(4, 600)
        coach.stats(warm).also { coach.detectType(warm, it, DocFormat.PDF) }
        coach.timeBudget(warm, coach.skeleton(warm), 30)
        coach.speech(warm, "en", false, emptyList(), 0)

        val content = bigTextbook(50, 1_000)
        assertTrue("${content.blocks.size} blocks", content.blocks.size in 45_000..52_000)

        val stats = timed("stats", 2.5) { coach.stats(content) }
        assertTrue("${stats.wordCount} words", stats.wordCount > 500_000)
        val type = timed("detectType", 2.5) { coach.detectType(content, stats, DocFormat.PDF) }
        val skeleton = timed("skeleton", 2.5) { coach.skeleton(content) }
        assertEquals(content.blocks.size, content.blocks.maxOf { it.index } + 1)
        val budget = timed("timeBudget", 2.5) { coach.timeBudget(content, skeleton, 30) }
        assertEquals(1_800, budget.secondsBySection.sum())
        val plan = ReadingPlan(firstBlock = content.partOf(5).firstBlock, lastBlock = content.partOf(5).lastBlock)
        val partBudget = timed("timeBudget on a part", 2.5) { coach.timeBudget(content, skeleton, 30, plan) }
        assertEquals(1_800, partBudget.secondsBySection.sum())
        val items = timed("speech", 45.0) { coach.speech(content, "en", false, emptyList(), 0) }
        assertTrue(items.size > 50_000)
        val skim = timed("speech skim", 25.0) { coach.speech(content, "en", true, emptyList(), 0) }
        assertTrue(skim.count { it.kind == SpeechKind.SECTION_CUE } > 100)
        assertTrue(skim.size < items.size)
        assertEquals(DocType.TEXTBOOK, type)
        assertNothingSlow()
    }

    @Test
    fun aHugeNovelIsRecognisedAndStaysFast() {
        val content = bigNovel()
        val stats = timed("novel stats", 2.5) { coach.stats(content) }
        val type = timed("novel detectType", 2.5) { coach.detectType(content, stats, DocFormat.EPUB) }
        assertEquals(DocType.NARRATIVE, type)
        assertTrue(stats.dialogueShare > 0.4f)
        assertNothingSlow()
    }

    @Test
    fun suggestionsAreInstantEvenForAHugeDocument() {
        val document = info(DocType.TEXTBOOK, 700_000, headings = 2_000, paragraphs = 40_000)
        repeat(300) { coach.suggest(document, Goal.entries[it % 3], 5 + it % 90, emptyList(), 230) }
        val (_, cpu) = cpuSeconds { repeat(2_000) { coach.suggest(document, Goal.entries[it % 3], 5 + it % 90, emptyList(), 230) } }
        println("LARGE 2000 suggestions: cpu ${"%.3f".format(cpu)} s")
        assertTrue("2000 suggestions used $cpu s of CPU", cpu < 5.0)
    }
}
