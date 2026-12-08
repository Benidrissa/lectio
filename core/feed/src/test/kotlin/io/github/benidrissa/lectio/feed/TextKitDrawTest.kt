package io.github.benidrissa.lectio.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The draws of the feed are replayable: a number mixed from a seed, never a random one. */
class TextKitDrawTest {
    @Test
    fun theSameSeedAlwaysGivesTheSameNumber() {
        assertEquals(TextKit.mix(20_458_001L), TextKit.mix(20_458_001L))
        assertEquals(TextKit.unit(20_458_001L, 1), TextKit.unit(20_458_001L, 1), 0.0)
    }

    @Test
    fun theMixIsTheOneOfTheAlgorithm() {
        // Worked out apart with 64-bit arithmetic: SplitMix64's finalizer of 0 and of 1.
        assertEquals(-2152535657050944081L, TextKit.mix(0))
        assertEquals(-7995527694508729151L, TextKit.mix(1))
        assertEquals(0.8833108082136426, TextKit.unit(0, 0), 1e-12)
        assertEquals(0.9179963877165437, TextKit.unit(1, 7), 1e-12)
    }

    @Test
    fun aUnitNumberIsFromZeroIncludedToOneExcluded() {
        for (seed in 0L until 5_000L) {
            val u = TextKit.unit(seed, 3)
            assertTrue(u >= 0.0 && u < 1.0)
        }
    }

    @Test
    fun neighbouringSeedsGiveUnrelatedNumbers() {
        // Of 10 000 seeds in a row, about one in ten falls under 0.10, and the series of another salt is another series.
        val under = (0L until 10_000L).count { TextKit.unit(20_458_000L + it, 1) < 0.10 }
        assertTrue(under in 800..1200)
        assertNotEquals(TextKit.unit(20_458_001L, 1), TextKit.unit(20_458_001L, 2), 0.0)
        val agree = (0L until 1_000L).count { (TextKit.unit(it, 1) < 0.5) == (TextKit.unit(it, 2) < 0.5) }
        assertTrue(agree in 400..600)
    }
}
