package io.github.benidrissa.lectio.feed.service

import io.github.benidrissa.lectio.feed.QuestKind
import io.github.benidrissa.lectio.feed.QuestPlan
import io.github.benidrissa.lectio.model.DailyGoal
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.JudgeMode
import io.github.benidrissa.lectio.model.NudgeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What of the game's small state follows the person, and how two devices that both changed it end with the same thing. */
class FluxPortableTest {
    private val horizon = 2_000_000_000_000L
    private val quests = QuestBoardReader.encode(20_500, listOf(QuestPlan(QuestKind.entries.first(), 3)))

    private fun state(
        prefs: EngagementPrefs = EngagementPrefs(),
        dates: String? = null,
        useless: String? = null,
        quests: String? = null,
        days: Map<Long, Int> = emptyMap(),
    ): FluxPortable.State = FluxPortable.read(PrefsJson.encode(prefs), dates, useless, quests, days, horizon)

    @Test
    fun theKeysAreThoseTheServiceAndTheQuestsWriteUnder() {
        assertEquals("prefs", FluxPortable.PREFS)
        assertEquals(QuestBoardReader.PREFS, FluxPortable.PREFS)
        assertEquals("useless", FluxPortable.USELESS)
        assertEquals("quests", FluxPortable.QUESTS)
    }

    @Test
    fun aDeviceThatNeverPlayedHasNothingToCarry() {
        assertTrue(FluxPortable.read(null, null, null, null, emptyMap(), horizon).isEmpty)
        assertTrue(state().isEmpty)
        assertFalse(state(EngagementPrefs(firstUseDay = 20_400)).isEmpty)
    }

    @Test
    fun aChoiceIsDatedWhenThePersonChangesItAndOnlyThen() {
        val before = EngagementPrefs()
        // What belongs to the device (its reminders, its sounds) is not a choice that travels: nothing is dated.
        assertNull(FluxPortable.dated(null, before, before.copy(nudges = NudgeMode.NONE, haptics = false, enabled = false), 5_000))
        val goal = FluxPortable.dated(null, before, before.copy(goal = DailyGoal.STEADY), 5_000)
        assertNotNull(goal)
        val both = FluxPortable.dated(goal, before.copy(goal = DailyGoal.STEADY), before.copy(goal = DailyGoal.STEADY, pausedFrom = 6_000, pausedUntil = 90_000), 6_000)
        val read = state(EngagementPrefs(goal = DailyGoal.STEADY, pausedFrom = 6_000, pausedUntil = 90_000), dates = both)
        assertEquals(FluxPortable.Choice("STEADY", 5_000), read.goal)
        assertEquals(FluxPortable.Choice("6000:90000", 6_000), read.pause)
        assertEquals(0L, read.judge.at)
    }

    @Test
    fun theChoiceMadeLastHoldsOnBothDevices() {
        val phone = state(EngagementPrefs(goal = DailyGoal.STEADY, sober = true), dates = """{"goal":5000,"sober":9000}""")
        val tablet = state(EngagementPrefs(goal = DailyGoal.SOFT, judgeMode = JudgeMode.SELF), dates = """{"goal":7000,"judge":2000,"sober":1000}""")

        val merged = FluxPortable.join(phone, tablet)

        assertEquals(FluxPortable.join(tablet, phone), merged)
        assertEquals(FluxPortable.Choice("SOFT", 7_000), merged.goal)
        assertEquals(FluxPortable.Choice("SELF", 2_000), merged.judge)
        // Turned on last on the phone: the tablet's older "off" does not undo it.
        assertEquals(FluxPortable.Choice("true", 9_000), merged.sober)
    }

    @Test
    fun ofTwoChoicesThatAreNotDatedTheOneSomebodyMadeStays() {
        // A device that has just been installed says the default, which nobody chose; the other one says what the person chose
        // before choices were dated.
        val old = state(EngagementPrefs(goal = DailyGoal.SOFT, judgeMode = JudgeMode.SELF, pausedFrom = 100, pausedUntil = 900))
        val fresh = state()
        val merged = FluxPortable.join(fresh, old)
        assertEquals(FluxPortable.join(old, fresh), merged)
        assertEquals("SOFT", merged.goal.value)
        assertEquals("SELF", merged.judge.value)
        assertEquals("100:900", merged.pause.value)
    }

    @Test
    fun aResetHoldsEverywhereAndWhatWasAddedIsNeverRemoved() {
        val phone = state(EngagementPrefs(resetAt = 7_000, firstUseDay = 20_410), useless = """["fact-1","fact-2"]""", days = mapOf(20_410L to 12, 20_411L to 9))
        val tablet = state(EngagementPrefs(resetAt = 3_000, firstUseDay = 20_400), useless = """["fact-2","fact-9"]""", days = mapOf(20_411L to 14), quests = quests)

        val merged = FluxPortable.join(phone, tablet)

        assertEquals(FluxPortable.join(tablet, phone), merged)
        assertEquals(7_000L, merged.resetAt)
        assertEquals(20_400L, merged.firstUseDay)
        assertEquals(setOf("fact-1", "fact-2", "fact-9"), merged.useless)
        assertEquals(quests, merged.quests)
    }

    @Test
    fun ofTwoCountsOfWhatThereWasToDrawFromOnADayTheSmallerStays() {
        // The goal of a day is never above what there was to retrieve: the smaller count cannot turn a day that one device
        // counted as reached into a missed one. What was done on another device never breaks the run of days.
        val phone = state(days = mapOf(20_410L to 12, 20_411L to 9))
        val tablet = state(days = mapOf(20_411L to 14, 20_412L to 3))
        val merged = FluxPortable.join(phone, tablet)
        assertEquals(FluxPortable.join(tablet, phone), merged)
        assertEquals(mapOf(20_410L to 12, 20_411L to 9, 20_412L to 3), merged.days)
    }

    @Test
    fun aDayStillToComeIsNotBelieved() {
        val today = 20_600L
        val soon = (today + 1) * 24L * 60 * 60 * 1000
        val later = QuestBoardReader.encode(today + 400, listOf(QuestPlan(QuestKind.entries.first(), 3)))
        // Such a day would stand in the run of days, its quests would win over every day's, and a first day of use dated
        // before the game existed would end the welcome of every device.
        val text = """{"v":1,"firstUseDay":3,"days":{"${today - 1}":5,"${today + 400}":7,"12":4},"quests":${kotlinx.serialization.json.JsonPrimitive(later)}}"""
        val read = FluxPortable.decode(text, soon)!!
        assertEquals(mapOf(today - 1 to 5), read.days)
        assertEquals(0L, read.firstUseDay)
        assertNull(read.quests)
        // The same for what this device itself holds: it is not sent.
        val mine = FluxPortable.read(PrefsJson.encode(EngagementPrefs(firstUseDay = today + 400)), null, null, later, mapOf(today + 400 to 7, today to 2), soon)
        assertEquals(mapOf(today to 2), mine.days)
        assertEquals(0L, mine.firstUseDay)
        assertNull(mine.quests)
    }

    @Test
    fun threeDevicesEndWithTheSameStateWhateverTheOrder() {
        val a = state(EngagementPrefs(goal = DailyGoal.STEADY, resetAt = 4_000), dates = """{"goal":5000}""", useless = """["x"]""", days = mapOf(20_401L to 3))
        val b = state(EngagementPrefs(goal = DailyGoal.SOFT, sober = true, firstUseDay = 20_409), dates = """{"goal":5000,"sober":1}""", days = mapOf(20_401L to 8, 20_402L to 2))
        val c = state(EngagementPrefs(judgeMode = JudgeMode.SELF, pausedFrom = 10, pausedUntil = 20, firstUseDay = 20_407), dates = """{"pause":10}""", quests = quests)
        val expected = FluxPortable.join(FluxPortable.join(a, b), c)
        assertEquals(20_407L, expected.firstUseDay)
        assertEquals(mapOf(20_401L to 3, 20_402L to 2), expected.days)
        assertEquals(expected, FluxPortable.join(a, FluxPortable.join(b, c)))
        assertEquals(expected, FluxPortable.join(FluxPortable.join(c, a), b))
        assertEquals(expected, FluxPortable.join(expected, a))
        assertEquals(expected, FluxPortable.join(expected, expected))
    }

    @Test
    fun whatBelongsToTheDeviceIsLeftAsItIsWhenAStateIsTaken() {
        val mine = EngagementPrefs(enabled = false, nudges = NudgeMode.NONE, haptics = false, sound = true, quietStartHour = 21, appointmentAt = 77, ignoredNudges = 2, lastNudgeDay = 5)
        val theirs = state(EngagementPrefs(goal = DailyGoal.STEADY, judgeMode = JudgeMode.SELF, sober = true, pausedFrom = 10, pausedUntil = 20, resetAt = 30, firstUseDay = 20_400), dates = """{"goal":1}""")

        val written = PrefsJson.decode(FluxPortable.prefsWith(PrefsJson.encode(mine), theirs))

        assertEquals(mine.copy(goal = DailyGoal.STEADY, judgeMode = JudgeMode.SELF, sober = true, pausedFrom = 10, pausedUntil = 20, resetAt = 30, firstUseDay = 20_400), written)
        assertEquals("""{"goal":1}""", FluxPortable.datesWith(theirs))
    }

    @Test
    fun aStateTravelsAndComesBackAsItWas() {
        val sent = state(
            EngagementPrefs(goal = DailyGoal.STEADY, judgeMode = JudgeMode.SELF, sober = true, pausedFrom = 10, pausedUntil = 20, resetAt = 30, firstUseDay = 20_400),
            dates = """{"goal":5,"judge":6,"sober":7,"pause":8}""",
            useless = """["fact-2","fact-1"]""",
            quests = quests,
            days = mapOf(20_411L to 14, 20_410L to 12),
        )
        val text = FluxPortable.encode(sent)
        assertEquals(sent, FluxPortable.decode(text, horizon))
        // The same text whatever the order things were added in: two devices that hold the same thing say the same thing.
        assertEquals(text, FluxPortable.encode(FluxPortable.decode(text, horizon)!!))
    }

    @Test
    fun whatAFolderClaimsIsNotBelievedBlindly() {
        assertNull(FluxPortable.decode("pas du JSON", horizon))
        assertNull(FluxPortable.decode("[1,2]", horizon))
        val later = horizon + 1
        val read =
            FluxPortable.decode(
                """{"v":9,"goal":{"v":"TITANESQUE","at":5},"judge":{"v":"SELF","at":$later},"sober":{"v":"oui","at":5},"pause":{"v":"hier:demain","at":5},
                "resetAt":$later,"firstUseDay":-4,"useless":["fact-1",7,"","${"x".repeat(500)}"],"days":{"20410":12,"hier":3,"20411":-1,"20412":99999999},
                "quests":"{\"day\":20500,\"quests\":[{\"kind\":\"INCONNUE\",\"target\":3}]}","inconnu":true}""",
                horizon,
            )!!
        // A goal this version does not know and a pause that is not one count as never chosen; a date still to come as not known.
        assertEquals(FluxPortable.Choice("NORMAL", 0), read.goal)
        assertEquals(FluxPortable.Choice("SELF", 0), read.judge)
        assertEquals(FluxPortable.Choice("false", 0), read.sober)
        assertEquals(FluxPortable.Choice("0:0", 0), read.pause)
        assertEquals(0L, read.resetAt)
        assertEquals(0L, read.firstUseDay)
        assertEquals(setOf("fact-1"), read.useless)
        assertEquals(mapOf(20_410L to 12), read.days)
        assertNull(read.quests)
    }

    @Test
    fun aDateStillToComeOnThisDeviceIsNotSentAsOne() {
        val read = state(EngagementPrefs(goal = DailyGoal.STEADY, resetAt = horizon + 5), dates = """{"goal":${horizon + 5}}""")
        assertEquals(FluxPortable.Choice("STEADY", 0), read.goal)
        assertEquals(0L, read.resetAt)
    }

    @Test
    fun theQuestsOfTheLaterDayStay() {
        val yesterday = QuestBoardReader.encode(20_499, listOf(QuestPlan(QuestKind.entries.first(), 5)))
        val other = QuestBoardReader.encode(20_500, listOf(QuestPlan(QuestKind.entries.last(), 2)))
        assertEquals(quests, FluxPortable.join(state(quests = yesterday), state(quests = quests)).quests)
        // Chosen on both devices on the same day before they met: both keep the same ones.
        val kept = FluxPortable.join(state(quests = other), state(quests = quests)).quests
        assertEquals(kept, FluxPortable.join(state(quests = quests), state(quests = other)).quests)
        assertTrue(kept == quests || kept == other)
    }
}
