package io.github.benidrissa.lectio.feed.service

import io.github.benidrissa.lectio.model.DailyGoal
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.JudgeMode
import io.github.benidrissa.lectio.model.NudgeMode
import org.junit.Assert.assertEquals
import org.junit.Test

class PrefsJsonTest {
    @Test
    fun everyFieldSurvivesARoundTrip() {
        val prefs =
            EngagementPrefs(
                enabled = false, goal = DailyGoal.STEADY, quietStartHour = 21, quietEndHour = 7, nudges = NudgeMode.NONE,
                haptics = false, sound = true, dictationEnabled = false, sober = true, judgeMode = JudgeMode.SELF,
                pausedUntil = 1_780_000_000_123, firstUseDay = 20_600, appointmentAt = 1_780_100_000_000, ignoredNudges = 4,
                lastNudgeDay = 20_650, resetAt = 1_779_000_000_000, pausedFrom = 1_779_900_000_000,
            )
        assertEquals(prefs, PrefsJson.decode(PrefsJson.encode(prefs)))
    }

    @Test
    fun theDefaultsSurviveARoundTrip() {
        assertEquals(EngagementPrefs(), PrefsJson.decode(PrefsJson.encode(EngagementPrefs())))
    }

    @Test
    fun anUnknownKeyIsIgnored() {
        val text = """{"goal":"SOFT","colour":"blue","nested":{"a":1}}"""
        assertEquals(EngagementPrefs(goal = DailyGoal.SOFT), PrefsJson.decode(text))
    }

    @Test
    fun aMissingKeyTakesItsDefault() {
        assertEquals(EngagementPrefs(sober = true), PrefsJson.decode("""{"sober":true}"""))
        assertEquals(EngagementPrefs(), PrefsJson.decode("{}"))
    }

    @Test
    fun anAbsentOrMalformedTextGivesTheDefaults() {
        assertEquals(EngagementPrefs(), PrefsJson.decode(null))
        assertEquals(EngagementPrefs(), PrefsJson.decode(""))
        assertEquals(EngagementPrefs(), PrefsJson.decode("not json at all {"))
        assertEquals(EngagementPrefs(), PrefsJson.decode("[1, 2, 3]"))
        assertEquals(EngagementPrefs(), PrefsJson.decode("\"goal\""))
    }

    @Test
    fun anUnknownEnumNameTakesTheDefaultAndTheOtherKeysStay() {
        val prefs = PrefsJson.decode("""{"goal":"ENORMOUS","judgeMode":"SELF","nudges":7}""")
        assertEquals(EngagementPrefs(judgeMode = JudgeMode.SELF), prefs)
    }

    @Test
    fun aValueOfTheWrongTypeTakesTheDefault() {
        val prefs = PrefsJson.decode("""{"enabled":"yes","firstUseDay":"soon","haptics":false,"ignoredNudges":2.5}""")
        assertEquals(EngagementPrefs(haptics = false), prefs)
    }

    @Test
    fun anHourOutsideTheDayIsBroughtBack() {
        val prefs = PrefsJson.decode("""{"quietStartHour":99,"quietEndHour":-3}""")
        assertEquals(EngagementPrefs(quietStartHour = 23, quietEndHour = 0), prefs)
    }
}
