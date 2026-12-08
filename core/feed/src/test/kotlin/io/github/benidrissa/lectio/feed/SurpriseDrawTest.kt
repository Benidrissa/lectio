package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.PointLine
import io.github.benidrissa.lectio.model.SurpriseContext
import io.github.benidrissa.lectio.model.SurpriseKind
import io.github.benidrissa.lectio.model.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SurpriseDrawTest {
    private fun ctx(
        verdict: Verdict = Verdict.RIGHT,
        confidence: Confidence? = Confidence.SURE,
        gapDays: Float? = null,
        goldToday: Int = 0,
    ) = SurpriseContext(verdict, confidence, gapDays, goldToday, false, false, 0, false)

    private val seeds: List<Long> =
        (Fx.DAY0 until Fx.DAY0 + 200).flatMap { day -> (1L..50L).map { index -> day * 1000 + index } }

    @Test
    fun `the same seed and context always give the same answer`() {
        for (seed in seeds.take(500)) {
            val context = ctx(gapDays = if (seed % 2 == 0L) 40f else null)
            assertEquals(SurpriseDraw.draw(seed, context), SurpriseDraw.draw(seed, context))
        }
    }

    @Test
    fun `gold comes on about one right answer in ten`() {
        val golds = seeds.count { SurpriseDraw.gold(it, ctx()) }
        val share = golds.toDouble() / seeds.size
        assertEquals(10_000, seeds.size)
        assertTrue("share was $share", share in 0.08..0.12)
    }

    @Test
    fun `draw gives gold on a right answer without delay when the seed is lucky`() {
        val lucky = seeds.first { SurpriseDraw.gold(it, ctx()) }
        val surprise = SurpriseDraw.draw(lucky, ctx())
        assertEquals(SurpriseKind.GOLD_CARD, surprise?.kind)
        assertEquals(SurpriseDraw.GOLD_TEXT, surprise?.text)
    }

    @Test
    fun `never a gold card when the day already holds the maximum`() {
        val full = ctx(goldToday = Thresholds.GOLD_MAX_PER_DAY)
        assertTrue(seeds.none { SurpriseDraw.gold(it, full) })
        assertTrue(seeds.none { SurpriseDraw.draw(it, full)?.kind == SurpriseKind.GOLD_CARD })
    }

    @Test
    fun `a gold card is still possible one below the maximum`() {
        val almost = ctx(goldToday = Thresholds.GOLD_MAX_PER_DAY - 1)
        assertTrue(seeds.any { SurpriseDraw.gold(it, almost) })
    }

    @Test
    fun `never a gold card on a partly right or wrong answer`() {
        for (verdict in listOf(Verdict.PARTIAL, Verdict.WRONG, Verdict.DECLINED, Verdict.REJECTED)) {
            assertTrue(seeds.none { SurpriseDraw.gold(it, ctx(verdict = verdict)) })
        }
    }

    @Test
    fun `the memory return carries the real number of days rounded down`() {
        assertEquals(47, SurpriseDraw.memoryReturnDays(ctx(gapDays = 47.9f)))
        val surprise = SurpriseDraw.draw(1L, ctx(gapDays = 47.9f))
        assertEquals(SurpriseKind.MEMORY_RETURN, surprise?.kind)
        assertEquals("Vous aviez vu ça il y a 47 jours. Toujours là.", surprise?.text)
    }

    @Test
    fun `the memory return starts at exactly the minimum delay and not before`() {
        val minimum = Thresholds.MEMORY_RETURN_MIN_GAP_DAYS
        assertEquals(minimum, SurpriseDraw.memoryReturnDays(ctx(gapDays = minimum.toFloat())))
        assertNull(SurpriseDraw.memoryReturnDays(ctx(gapDays = minimum - 0.1f)))
    }

    @Test
    fun `no memory return without a delay or without a right answer`() {
        assertNull(SurpriseDraw.memoryReturnDays(ctx(gapDays = null)))
        assertNull(SurpriseDraw.memoryReturnDays(ctx(verdict = Verdict.WRONG, gapDays = 60f)))
        assertNull(SurpriseDraw.memoryReturnDays(ctx(verdict = Verdict.PARTIAL, gapDays = 60f)))
    }

    @Test
    fun `the memory return comes before the gold card`() {
        val context = ctx(gapDays = 60f)
        val lucky = seeds.first { SurpriseDraw.gold(it, context) }
        assertEquals(SurpriseKind.MEMORY_RETURN, SurpriseDraw.draw(lucky, context)?.kind)
    }

    @Test
    fun `the hypercorrection shows only for a sure and wrong answer`() {
        assertTrue(SurpriseDraw.hypercorrection(ctx(verdict = Verdict.WRONG, confidence = Confidence.SURE)))
        assertFalse(SurpriseDraw.hypercorrection(ctx(verdict = Verdict.WRONG, confidence = Confidence.UNSURE)))
        assertFalse(SurpriseDraw.hypercorrection(ctx(verdict = Verdict.WRONG, confidence = null)))
        assertFalse(SurpriseDraw.hypercorrection(ctx(verdict = Verdict.PARTIAL, confidence = Confidence.SURE)))
        assertFalse(SurpriseDraw.hypercorrection(ctx(verdict = Verdict.RIGHT, confidence = Confidence.SURE)))
        val surprise = SurpriseDraw.draw(1L, ctx(verdict = Verdict.WRONG, confidence = Confidence.SURE))
        assertEquals(SurpriseKind.HYPERCORRECTION, surprise?.kind)
        assertEquals(SurpriseDraw.HYPERCORRECTION_TEXT, surprise?.text)
    }

    @Test
    fun `an unsure wrong answer and a declined or rejected one get nothing`() {
        assertNull(SurpriseDraw.draw(1L, ctx(verdict = Verdict.WRONG, confidence = Confidence.UNSURE)))
        assertNull(SurpriseDraw.draw(1L, ctx(verdict = Verdict.WRONG, confidence = null)))
        for (verdict in listOf(Verdict.PARTIAL, Verdict.DECLINED, Verdict.REJECTED)) {
            assertTrue(seeds.take(300).all { SurpriseDraw.draw(it, ctx(verdict = verdict, gapDays = 90f)) == null })
        }
    }

    @Test
    fun `every surprise carries no bonus points`() {
        val contexts =
            listOf(ctx(), ctx(gapDays = 50f), ctx(verdict = Verdict.WRONG), ctx(verdict = Verdict.WRONG, confidence = Confidence.UNSURE))
        for (context in contexts) {
            for (seed in seeds.take(300)) {
                SurpriseDraw.draw(seed, context)?.let { assertEquals(0, it.bonusPoints) }
            }
        }
    }

    @Test
    fun `the texts are the ones the reader sees`() {
        assertEquals("Carte en or : cette réponse compte double.", SurpriseDraw.GOLD_TEXT)
        assertEquals("Vous étiez sûr, c'était faux. C'est ce qu'on retient le mieux une fois corrigé.", SurpriseDraw.HYPERCORRECTION_TEXT)
        assertEquals("Vous aviez vu ça il y a 47 jours. Toujours là.", SurpriseDraw.memoryReturnText(47))
    }

    @Test
    fun `the default policy answers what the draw answers`() {
        val contexts =
            listOf(ctx(), ctx(gapDays = 50f), ctx(verdict = Verdict.WRONG), ctx(verdict = Verdict.PARTIAL), ctx(goldToday = 2))
        for (context in contexts) {
            for (seed in seeds.take(300)) {
                assertEquals(SurpriseDraw.draw(seed, context), DefaultSurprisePolicy.draw(seed, context))
            }
        }
    }

    @Test
    fun `a gold card cannot move a level`() {
        val snapshot = Fx.fresh(0)
        val plain = Fx.event(0, Fx.at(0))
        val gold = plain.copy(gold = true)
        assertNotNull(FactLevels.change(snapshot, emptyList(), plain, Fx.at(0)))
        assertEquals(
            FactLevels.change(snapshot, emptyList(), plain, Fx.at(0)),
            FactLevels.change(snapshot, emptyList(), gold, Fx.at(0)),
        )
    }

    @Test
    fun `gold counts on a plain paid answer`() {
        assertTrue(SurpriseDraw.goldCounts(Freshness.DUE, false, listOf(PointLine("Réponse juste", 3))))
    }

    @Test
    fun `gold does not count when the answer pays nothing`() {
        assertFalse(SurpriseDraw.goldCounts(Freshness.DUE, false, emptyList()))
    }

    @Test
    fun `gold does not count on a second chance`() {
        assertFalse(SurpriseDraw.goldCounts(Freshness.RELEARN, false, listOf(PointLine("Réponse juste", 3))))
    }

    @Test
    fun `gold does not count when a hint was used`() {
        assertFalse(SurpriseDraw.goldCounts(Freshness.EARLY, true, listOf(PointLine("Réponse juste", 3))))
    }
}
