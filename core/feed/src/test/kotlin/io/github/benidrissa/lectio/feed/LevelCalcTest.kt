package io.github.benidrissa.lectio.feed

import org.junit.Assert.assertEquals
import org.junit.Test

class LevelCalcTest {
    @Test
    fun levelIsZeroUnderFifteenAnchorPoints() {
        assertEquals(0, LevelCalc.level(0))
        assertEquals(0, LevelCalc.level(14))
    }

    @Test
    fun levelThresholdsAreFifteenFortyFiveNinetyOneFiftyAndSoOn() {
        val thresholds = listOf(15, 45, 90, 150, 225, 315, 420)
        thresholds.forEachIndexed { i, t ->
            assertEquals(i + 1, LevelCalc.level(t))
            assertEquals(i, LevelCalc.level(t - 1))
        }
    }

    @Test
    fun levelHasNoUpperCap() {
        assertEquals(8, LevelCalc.level(540))
        assertEquals(9, LevelCalc.level(675))
        assertEquals(20, LevelCalc.level(15 * 20 * 21 / 2))
    }

    @Test
    fun levelOfANegativeValueIsZero() {
        assertEquals(0, LevelCalc.level(-5))
    }

    @Test
    fun namesOfTheLevels() {
        assertEquals("Départ", LevelCalc.name(0))
        assertEquals("Éveil", LevelCalc.name(1))
        assertEquals("Rappel", LevelCalc.name(2))
        assertEquals("Solidité", LevelCalc.name(3))
        assertEquals("Ancrage", LevelCalc.name(4))
        assertEquals("Maîtrise", LevelCalc.name(5))
        assertEquals("Érudition", LevelCalc.name(6))
        assertEquals("Mémoire d'acier", LevelCalc.name(7))
        assertEquals("Mémoire d'acier", LevelCalc.name(12))
    }

    @Test
    fun aNegativeLevelHasTheFirstNameAndEveryLevelBelowTheTopHasItsOwn() {
        assertEquals("Départ", LevelCalc.name(-3))
        val names = (0..Thresholds.LEVEL_MAX).map { LevelCalc.name(it) }
        assertEquals(names.size, names.toSet().size)
        assertEquals(LevelCalc.name(Thresholds.LEVEL_MAX), LevelCalc.name(Thresholds.LEVEL_MAX + 100))
    }

    @Test
    fun toNextCountsThePointsMissingForTheNextLevel() {
        assertEquals(15, LevelCalc.toNext(0))
        assertEquals(1, LevelCalc.toNext(14))
        assertEquals(30, LevelCalc.toNext(15))
        assertEquals(1, LevelCalc.toNext(44))
        assertEquals(45, LevelCalc.toNext(45))
        assertEquals(30, LevelCalc.toNext(60))
        assertEquals(120, LevelCalc.toNext(420))
    }
}
