package io.github.benidrissa.lectio.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The numbers of the rules, pinned: changing one must be a visible decision. */
class ThresholdsTest {
    @Test
    fun theTableOfTheRulesIsWhatWasDecided() {
        assertEquals(4, Thresholds.DAY_ROLLOVER_HOUR)
        // Judging.
        assertEquals(0.60f, Thresholds.CARD_RIGHT_COVERAGE)
        assertEquals(0.30f, Thresholds.CARD_PARTIAL_COVERAGE)
        assertEquals(12, Thresholds.LONG_ANSWER_WORDS)
        assertEquals(0.20f, Thresholds.CONTEST_MIN_COVERAGE)
        assertEquals(0.20f, Thresholds.EMPTY_ANSWER_UNDER_COVERAGE)
        assertEquals(1, Thresholds.LITTLE_WORD_SLACK)
        // The gate.
        assertEquals(4, Thresholds.CARD_MIN_WORDS)
        assertEquals(5, Thresholds.COPY_RUN_WORDS)
        assertEquals(0.60f, Thresholds.COPY_RUN_SHARE)
        assertEquals(20, Thresholds.PASTE_CHARS)
        // A list of guesses: refused only above this many different content words (and 4 times those expected)...
        assertEquals(20, Thresholds.GUESS_LIST_MIN_KEYS)
        assertEquals(4, Thresholds.GUESS_LIST_KEYS_PER_EXPECTED)
        // ...below it, a diluted answer is at most partly right.
        assertEquals(3, Thresholds.DILUTED_MAX_EXPECTED_KEYS)
        assertEquals(8, Thresholds.DILUTED_MIN_SAID_KEYS)
        assertEquals(4, Thresholds.DILUTED_SAID_PER_FOUND)
        // Points.
        assertEquals(listOf(2, 3, 4, 6, 2), listOf(Thresholds.BASE_CLOZE, Thresholds.BASE_CARD, Thresholds.BASE_SAY_AGAIN, Thresholds.BASE_EXPLAIN, Thresholds.BASE_PREDICT))
        assertEquals(listOf(1.0f, 0.6f, 0.3f, 0.5f), listOf(Thresholds.OUTCOME_RIGHT, Thresholds.OUTCOME_PARTIAL, Thresholds.OUTCOME_WRONG, Thresholds.OUTCOME_CONTESTED))
        assertEquals(listOf(0.25f, 1.0f, 1.5f, 2.5f, 4.0f), listOf(Thresholds.DELAY_SAME_DAY, Thresholds.DELAY_NEXT_DAY, Thresholds.DELAY_DAYS, Thresholds.DELAY_WEEKS, Thresholds.DELAY_MONTHS))
        assertEquals(listOf(1, 12, 2, 7, 30), listOf(Thresholds.DELAY_NOTHING_UNDER_HOURS, Thresholds.DELAY_SAME_DAY_UNDER_HOURS, Thresholds.DELAY_NEXT_DAY_UNDER_DAYS, Thresholds.DELAY_DAYS_UNDER_DAYS, Thresholds.DELAY_WEEKS_UNDER_DAYS))
        assertEquals(listOf(30, 50), listOf(Thresholds.DAILY_FULL_UP_TO, Thresholds.DAILY_REDUCED_UP_TO))
        assertEquals(1, Thresholds.CALIBRATION_BONUS)
        assertEquals(2, Thresholds.GOLD)
        // The run of days.
        assertEquals(3, Thresholds.STREAK_MIN_FACTS)
        assertEquals(listOf(1, 7, 2), listOf(Thresholds.RESTS_AT_FIRST_USE, Thresholds.REST_EVERY_VALID_DAYS, Thresholds.RESTS_MAX))
        assertEquals(14, Thresholds.PAUSE_MAX_DAYS)
        // Levels.
        assertEquals(listOf(6.5f, 28f, 85f), listOf(Thresholds.RETAINED_GAP_DAYS, Thresholds.ANCHORED_GAP_DAYS, Thresholds.DURABLE_GAP_DAYS))
        assertEquals(listOf(2, 10, 30, 60), listOf(Thresholds.ANCHOR_RECALLED, Thresholds.ANCHOR_RETAINED_7, Thresholds.ANCHOR_ANCHORED_30, Thresholds.ANCHOR_DURABLE_90))
        assertEquals(15, Thresholds.LEVEL_UNIT)
        // Surprises.
        assertEquals(0.10f, Thresholds.GOLD_PROBABILITY)
        assertEquals(2, Thresholds.GOLD_MAX_PER_DAY)
        assertEquals(0.35f, Thresholds.BONUS_SHARE_OF_DAY)
        // The feed.
        assertEquals(5, Thresholds.RUN_SIZE)
        assertEquals(listOf(1, 3, 7, 14, 30, 90), Thresholds.retentionBucketDays())
    }

    @Test
    fun aDilutedAnswerExistsBeforeAListOfGuessesIsRefused() {
        // One expected word found: diluted from the fewest words on (eight), so twelve capitals for "Paris" are diluted.
        assertTrue(Thresholds.DILUTED_MIN_SAID_KEYS >= Thresholds.DILUTED_SAID_PER_FOUND * 1)
        // Three expected words found: diluted from twelve words on, which is under the refusal of a list of guesses.
        assertTrue(Thresholds.DILUTED_SAID_PER_FOUND * Thresholds.DILUTED_MAX_EXPECTED_KEYS < Thresholds.GUESS_LIST_MIN_KEYS)
        // Words are first diluted, then refused: the refusal starts above the dilution.
        assertTrue(Thresholds.GUESS_LIST_MIN_KEYS > Thresholds.DILUTED_MIN_SAID_KEYS)
    }
}
