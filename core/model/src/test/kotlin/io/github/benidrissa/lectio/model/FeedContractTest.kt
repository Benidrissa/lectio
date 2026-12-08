package io.github.benidrissa.lectio.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The contract of the feed is shared by several modules: its enumerations are stored by name, so their entries are pinned. */
class FeedContractTest {
    private inline fun <reified E : Enum<E>> names(): List<String> = enumValues<E>().map { it.name }

    @Test
    fun theEnumerationsOfTheContractHaveTheEntriesTheStoreWritesByName() {
        assertEquals(listOf("CARD", "CLOZE", "SAY_AGAIN", "EXPLAIN", "PREDICT"), names<ItemKind>())
        assertEquals(listOf("OVERDUE", "DUE", "NEW", "EARLY", "RELEARN"), names<Freshness>())
        assertEquals(listOf("SURE", "UNSURE"), names<Confidence>())
        assertEquals(listOf("RIGHT", "PARTIAL", "WRONG", "DECLINED", "REJECTED"), names<Verdict>())
        assertEquals(listOf("EXACT", "AI", "RULES", "SELF"), names<EvidenceClass>())
        assertEquals(listOf("CARD", "QUESTION", "RECALL_IDEA", "HARVEST"), names<FactSourceKind>())
        assertEquals(listOf("RULES", "SELF"), names<JudgeMode>())
        assertEquals(listOf("NONE", "DAILY", "DAILY_AND_STREAK"), names<NudgeMode>())
        assertEquals(listOf("GOLD_CARD", "PAST_RETURN", "CHEST", "HYPERCORRECTION", "REST_GIFT", "MILESTONE", "MEMORY_RETURN", "DOUBLE_DAY"), names<SurpriseKind>())
        assertEquals(listOf("NEW", "TRIED", "RECALLED", "RETAINED_7", "ANCHORED_30", "DURABLE_90"), names<FactLevel>())
        assertEquals(listOf("SOFT" to 12, "NORMAL" to 24, "STEADY" to 48), DailyGoal.entries.map { it.name to it.points })
    }

    @Test
    fun aSentenceWithABlankAndAPronosticAreCuedTheOtherFormsAreNot() {
        assertTrue(ItemKind.CLOZE.cued)
        assertTrue(ItemKind.PREDICT.cued)
        assertFalse(ItemKind.CARD.cued)
        assertFalse(ItemKind.SAY_AGAIN.cued)
        assertFalse(ItemKind.EXPLAIN.cued)
    }

    @Test
    fun theFeedIsOnByDefaultWithTheNormalGoalAndQuietHoursAtNight() {
        val prefs = EngagementPrefs()
        assertTrue(prefs.enabled)
        assertEquals(DailyGoal.NORMAL, prefs.goal)
        assertEquals(22, prefs.quietStartHour)
        assertEquals(8, prefs.quietEndHour)
        assertEquals(JudgeMode.RULES, prefs.judgeMode)
        assertFalse(prefs.sober)
    }
}
