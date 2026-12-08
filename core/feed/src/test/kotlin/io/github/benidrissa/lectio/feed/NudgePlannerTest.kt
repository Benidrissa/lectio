package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FactLevel
import io.github.benidrissa.lectio.model.FactState
import io.github.benidrissa.lectio.model.NudgeMode
import io.github.benidrissa.lectio.model.Scoreboard
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NudgePlannerTest {
    private val utc: ZoneId = ZoneId.of("UTC")
    private val paris: ZoneId = ZoneId.of("Europe/Paris")
    private val nbsp = '\u00A0'

    /** Monday 5 January 2026 is offset 0; the day numbers of the clock are DAY0 + offset. */
    private fun t(offset: Int, hour: Int, minute: Int = 0, second: Int = 0, zone: ZoneId = utc): Long =
        ZonedDateTime.of(LocalDate.of(2026, 1, 5).plusDays(offset.toLong()), LocalTime.of(hour, minute, second), zone).toInstant().toEpochMilli()

    private fun day(offset: Int): Long = Fx.DAY0 + offset

    private fun plainOffset(from: Int = 0): Int = (from..from + 40).first { !DayClock.isDoubleDay(day(it)) && !DayClock.isDoubleDay(day(it + 1)) }

    private fun board(
        todayPoints: Int = 0, goalPoints: Int = 24, goalReached: Boolean = false, streak: Int = 5, atRisk: Boolean = true, rests: Int = 1,
        level: Int = 3, toNext: Int = 40, valid: Int = 0,
    ) = Scoreboard(
        todayPoints = todayPoints, goalPoints = goalPoints, goalReached = goalReached, streakDays = streak, bestStreak = streak, rests = rests,
        streakAtRisk = atRisk, totalPoints = 500, anchorPoints = 100, level = level, levelName = "Solidité", toNextLevel = toNext,
        ideasRetained7 = 2, ideasAnchored30 = 0, dueCount = 0, welcomeDays = false, validAttemptsToday = valid, doubleDay = false,
    )

    private fun fact(i: Int, dueAt: Long?, level: FactLevel = FactLevel.RECALLED, step: Int = 1, r: Float = 0.9f, retrieved: Boolean = true) =
        FactState(FactId("f$i"), level, step, if (retrieved) t(-3, 9) else null, dueAt, r, false)

    /** [n] ideas due since Sunday and far from fading (retrievability 0.95 at step 3). */
    private fun due(n: Int, level: FactLevel = FactLevel.RECALLED) =
        List(n) { fact(it, t(-1, 9), level, step = 3, r = 0.95f).copy(lastRetrievalAt = t(-1, 9) - 75L * 86_400_000L) }

    private fun input(
        prefs: EngagementPrefs = EngagementPrefs(),
        board: Scoreboard = board(),
        facts: List<FactState> = due(6),
        history: NudgeHistory = NudgeHistory(),
        hour: Int = 18,
        enabled: Boolean = true,
        zone: ZoneId = utc,
    ) = NudgeInput(prefs, enabled, hour, board, facts, history, zone)

    private fun kinds(list: List<Nudge>) = list.map { it.kind }

    // ---- quiet hours ----

    @Test
    fun defaultQuietHoursHoldTheMinuteBeforeAndAfterEachBound() {
        val q = QuietHours.clamped(22, 8)
        assertFalse(q.isQuiet(t(0, 21, 59, 59), utc))
        assertTrue(q.isQuiet(t(0, 22, 0), utc))
        assertTrue(q.isQuiet(t(0, 23, 59), utc))
        assertTrue(q.isQuiet(t(1, 0, 0), utc))
        assertTrue(q.isQuiet(t(1, 7, 59, 59), utc))
        assertFalse(q.isQuiet(t(1, 8, 0), utc))
        assertFalse(q.isQuiet(t(1, 8, 1), utc))
        assertFalse(q.isQuiet(t(1, 21, 58), utc))
    }

    @Test
    fun widenedQuietHoursHoldTheMinuteBeforeAndAfterEachBound() {
        val q = QuietHours.clamped(21, 9)
        assertFalse(q.isQuiet(t(0, 20, 59), utc))
        assertTrue(q.isQuiet(t(0, 21, 0), utc))
        assertTrue(q.isQuiet(t(0, 21, 1), utc))
        assertTrue(q.isQuiet(t(1, 8, 59), utc))
        assertFalse(q.isQuiet(t(1, 9, 0), utc))
        assertFalse(q.isQuiet(t(1, 9, 1), utc))
    }

    @Test
    fun theQuietWindowIsNeverNarrowerThanTheDefault() {
        // later start, earlier end, both, nonsense, out of range
        for ((s, e) in listOf(23 to 8, 22 to 7, 0 to 6, 23 to 5, 2 to 4, 9 to 21, -5 to 99, 22 to 22, 3 to 3)) {
            val q = QuietHours.clamped(s, e)
            for (minute in 0 until 24 * 60) {
                val at = t(0, minute / 60, minute % 60)
                if (QuietHours.clamped(22, 8).isQuiet(at, utc)) assertTrue("$s-$e at minute $minute", q.isQuiet(at, utc))
            }
        }
        assertEquals(22, QuietHours.clamped(23, 7).startHour)
        assertEquals(8, QuietHours.clamped(23, 7).endHour)
        assertEquals(20, QuietHours.clamped(20, 10).startHour)
        assertEquals(10, QuietHours.clamped(20, 10).endHour)
        assertEquals(21, QuietHours.clamped(21, 5).startHour)
        assertEquals(8, QuietHours.clamped(21, 5).endHour)
    }

    @Test
    fun theEndOfTheQuietIsTheLocalEndHourEvenOnAClockChangeNight() {
        val q = QuietHours.clamped(22, 8)
        // spring forward in Paris, night of 28 to 29 March 2026: 02:00 becomes 03:00
        val atSpring = ZonedDateTime.of(2026, 3, 28, 23, 0, 0, 0, paris).toInstant().toEpochMilli()
        assertEquals(ZonedDateTime.of(2026, 3, 29, 8, 0, 0, 0, paris).toInstant().toEpochMilli(), q.endFrom(atSpring, paris))
        // fall back, night of 24 to 25 October 2026: 03:00 becomes 02:00, the night is 25 hours long
        val atFall = ZonedDateTime.of(2026, 10, 24, 23, 0, 0, 0, paris).toInstant().toEpochMilli()
        assertEquals(ZonedDateTime.of(2026, 10, 25, 8, 0, 0, 0, paris).toInstant().toEpochMilli(), q.endFrom(atFall, paris))
        // already outside: unchanged
        assertEquals(t(0, 12), q.endFrom(t(0, 12), utc))
    }

    @Test
    fun nothingIsEverPlannedInsideQuietHoursWhateverTheReminderHour() {
        for (zone in listOf(utc, paris)) {
            for (hour in 0..23) {
                for (quiet in listOf(22 to 8, 21 to 9, 20 to 10)) {
                    val prefs = EngagementPrefs(quietStartHour = quiet.first, quietEndHour = quiet.second)
                    val q = QuietHours.clamped(quiet.first, quiet.second)
                    for (now in listOf(t(0, 3, zone = zone), t(0, 10, zone = zone), t(0, 17, 30, zone = zone), t(0, 23, zone = zone))) {
                        for (n in next(now, input(prefs = prefs, hour = hour, zone = zone))) {
                            assertFalse("kind ${n.kind} at hour $hour", q.isQuiet(n.at, zone))
                        }
                    }
                }
            }
        }
    }

    private fun next(now: Long, input: NudgeInput) = NudgePlanner.next(now, input)

    // ---- the appointment ----

    @Test
    fun theAppointmentIsAtTheReadersHourAndSaysTheRealCount() {
        val o = plainOffset()
        val plan = next(t(o, 10), input(hour = 18))
        val appointment = plan.single { it.kind == NudgeKind.APPOINTMENT && it.at == t(o, 18) }
        assertEquals(NudgeChannel.APPOINTMENT, appointment.channel)
        assertEquals("Des idées à raviver", appointment.lockScreenText)
        assertTrue(appointment.text, appointment.text.startsWith("6${nbsp}idées à raviver"))
    }

    @Test
    fun anAppointmentInQuietHoursMovesToTheEndOfTheQuiet() {
        val o = plainOffset()
        val early = next(t(o, 1), input(hour = 7)).first { it.kind == NudgeKind.APPOINTMENT }
        assertEquals(t(o, 8), early.at)
        // planned at noon: the reminder of this morning, moved from the evening before, is out of its tolerance by then
        val late = next(t(o, 12), input(hour = 22)).first { it.kind == NudgeKind.APPOINTMENT }
        assertEquals(t(o + 1, 8), late.at)
        val widened = next(t(o, 12), input(prefs = EngagementPrefs(quietStartHour = 21, quietEndHour = 9), hour = 21)).first { it.kind == NudgeKind.APPOINTMENT }
        assertEquals(t(o + 1, 9), widened.at)
    }

    @Test
    fun theHourOfTheAppointmentIsInclusiveOfTheEndOfQuietAndExclusiveOfItsStart() {
        val o = plainOffset()
        assertEquals(t(o, 8), next(t(o, 1), input(hour = 8)).first { it.kind == NudgeKind.APPOINTMENT }.at)
        assertEquals(t(o + 1, 8), next(t(o, 12), input(hour = 22)).first { it.kind == NudgeKind.APPOINTMENT }.at)
        assertEquals(t(o, 21), next(t(o, 10), input(hour = 21, board = board(streak = 0, atRisk = false))).first { it.kind == NudgeKind.APPOINTMENT }.at)
    }

    @Test
    fun aReaderWithNothingToReviveGetsNothing() {
        val o = plainOffset()
        assertTrue(next(t(o, 10), input(facts = emptyList())).isEmpty())
        // ideas exist but none is due and none is about to fade
        val calm = List(4) { fact(it, t(5, 9), step = 3, r = 0.97f) }
        assertTrue(next(t(o, 10), input(facts = calm)).isEmpty())
        // never retrieved ideas have nothing to lose
        val unseen = List(4) { fact(it, null, FactLevel.NEW, step = 0, r = 1f, retrieved = false) }
        assertTrue(next(t(o, 10), input(facts = unseen)).isEmpty())
    }

    @Test
    fun theCountIsTheRealCountAtTheMomentOfTheReminder() {
        val o = plainOffset()
        // two are due now, two more only tomorrow at noon: tomorrow's reminder (18:00) counts four, today's two
        val facts = due(2) + listOf(fact(10, t(o + 1, 12), step = 3, r = 0.97f), fact(11, t(o + 1, 12), step = 3, r = 0.97f))
        val plan = next(t(o, 10), input(facts = facts, board = board(streak = 0, atRisk = false)))
        val today = plan.single { it.at == t(o, 18) }
        val tomorrow = plan.single { it.at == t(o + 1, 18) }
        assertTrue(today.text, today.text.startsWith("2${nbsp}idées"))
        assertTrue(tomorrow.text, tomorrow.text.startsWith("4${nbsp}idées"))
        val one = next(t(o, 10), input(facts = due(1))).single { it.kind == NudgeKind.APPOINTMENT && it.at == t(o, 18) }
        assertTrue(one.text, one.text.startsWith("Une idée à raviver"))
    }

    @Test
    fun theChosenAppointmentReplacesTheHourAndEarlierDaysStaySilent() {
        val o = plainOffset()
        val calm = board(streak = 0, atRisk = false)
        val chosen = t(o + 1, 9, 30)
        val plan = next(t(o, 10), input(prefs = EngagementPrefs(appointmentAt = chosen), board = calm))
        assertEquals(listOf(chosen), plan.filter { it.kind == NudgeKind.APPOINTMENT }.map { it.at })
        // once it is past its tolerance without having been shown, the reader's hour is back
        val after = next(t(o + 1, 11, 31), input(prefs = EngagementPrefs(appointmentAt = chosen), board = calm))
        assertEquals(listOf(t(o + 1, 18)), after.filter { it.at < t(o + 2, 0) }.map { it.at })
    }

    @Test
    fun theDayAfterAChosenAppointmentHasItsUsualHourInThePlanMadeWhenTheChosenOneIsShown() {
        val o = plainOffset()
        val calm = board(streak = 0, atRisk = false)
        val prefs = EngagementPrefs(appointmentAt = t(o, 18))
        // the chosen reminder has just been shown: the plan made at that moment already holds tomorrow at the reader's hour
        val shown = NudgeHistory(shown = listOf(NudgeRecord(NudgeKind.APPOINTMENT, t(o, 18))))
        val plan = next(t(o, 18, 0, 30), input(prefs = prefs, board = calm, hour = 8, history = shown))
        assertEquals(listOf(t(o + 1, 8)), plan.map { it.at })
        // before the chosen moment, nothing else that day, and the day after is planned too
        val before = next(t(o, 10), input(prefs = prefs, board = calm, hour = 8))
        assertEquals(listOf(t(o, 18), t(o + 1, 8)), before.map { it.at })
    }

    @Test
    fun aChosenAppointmentThatIsLateStaysTheAppointmentUntilItIsShown() {
        val o = plainOffset()
        val calm = board(streak = 0, atRisk = false)
        val chosen = t(o, 14)
        val prefs = EngagementPrefs(appointmentAt = chosen)
        // the job is late, and the plan is made again at 14:10: the reminder is still the chosen one, due at once, not at 18:00
        val late = next(t(o, 14, 10), input(prefs = prefs, board = calm)).filter { it.at < t(o + 1, 0) }
        assertEquals(listOf(t(o, 14, 10)), late.map { it.at })
        // and the reminder planned for 14:00 is still accepted when it fires at 14:20
        val planned = next(t(o, 10), input(prefs = prefs, board = calm)).single { it.at == chosen }
        assertNotNull(NudgePlanner.recheck(planned, t(o, 14, 20), input(prefs = prefs, board = calm)))
        // once it has been shown, the usual hour of the same day does not bring a second one
        val shown = NudgeHistory(shown = listOf(NudgeRecord(NudgeKind.APPOINTMENT, t(o, 14, 20))))
        assertTrue(next(t(o, 14, 25), input(prefs = prefs, board = calm, history = shown)).none { it.at < t(o + 1, 0) })
        assertTrue(next(t(o, 16, 30), input(prefs = prefs, board = calm, history = shown)).none { it.at < t(o + 1, 0) })
    }

    // ---- streak in danger ----

    @Test
    fun theStreakReminderIsInItsWindowOnlyAndSaysTheRealPoints() {
        val o = plainOffset()
        val b = board(todayPoints = 14, goalPoints = 24, streak = 6, rests = 0)
        val plan = next(t(o, 10), input(board = b))
        val s = plan.single { it.kind == NudgeKind.STREAK_IN_DANGER }
        assertEquals(t(o, 20), s.at)
        assertEquals(NudgeChannel.STREAK, s.channel)
        assertTrue(s.urgent)
        assertEquals("Série de 6${nbsp}jours$nbsp: encore 10${nbsp}points pour la garder ce soir.", s.text)
    }

    @Test
    fun withARestInHandTheStreakTextDoesNotClaimToSaveIt() {
        val o = plainOffset()
        val s = next(t(o, 10), input(board = board(todayPoints = 23, streak = 4, rests = 1))).single { it.kind == NudgeKind.STREAK_IN_DANGER }
        assertEquals("Série de 4${nbsp}jours$nbsp: encore 1${nbsp}point pour la prolonger ce soir.", s.text)
    }

    @Test
    fun theStreakWindowBoundsAreInclusiveAtBothEnds() {
        val o = plainOffset()
        val planned = next(t(o, 10), input()).single { it.kind == NudgeKind.STREAK_IN_DANGER }
        assertNull(NudgePlanner.recheck(planned, t(o, 19, 59, 59), input()))
        assertNotNull(NudgePlanner.recheck(planned, t(o, 20, 0), input()))
        assertNotNull(NudgePlanner.recheck(planned, t(o, 21, 30, 0), input()))
        assertNull(NudgePlanner.recheck(planned, t(o, 21, 30, 1), input()))
        assertNull(NudgePlanner.recheck(planned, t(o, 21, 31), input()))
    }

    @Test
    fun theStreakReminderIsPlannedLaterWhenTheReaderLeftTheAppRecently() {
        val o = plainOffset()
        val left = input(history = NudgeHistory(lastOpenAt = t(o, 19, 30)))
        assertEquals(t(o, 20, 30), next(t(o, 19, 45), left).single { it.kind == NudgeKind.STREAK_IN_DANGER }.at)
        // too late for the window: dropped, not stretched
        val late = input(history = NudgeHistory(lastOpenAt = t(o, 20, 45)))
        assertTrue(next(t(o, 20, 50), late).none { it.kind == NudgeKind.STREAK_IN_DANGER })
        // just left, at 21:00: the reminder would be at 22:00, the quiet start: dropped
        val atTheEdge = input(history = NudgeHistory(lastOpenAt = t(o, 21, 0)))
        assertTrue(next(t(o, 21, 5), atTheEdge).none { it.kind == NudgeKind.STREAK_IN_DANGER })
    }

    @Test
    fun theStreakReminderIsDroppedNeverMovedWhenQuietHoursStartEarly() {
        val o = plainOffset()
        val prefs = EngagementPrefs(quietStartHour = 19, quietEndHour = 8)
        val plan = next(t(o, 10), input(prefs = prefs, hour = 19))
        assertTrue(plan.none { it.kind == NudgeKind.STREAK_IN_DANGER })
        // the same quiet hours move a non-urgent reminder, they do not drop it
        assertTrue(plan.any { it.kind == NudgeKind.APPOINTMENT && it.at == t(o + 1, 8) })
    }

    @Test
    fun theStreakReminderNeedsAStreakOfThreeAnUnmetGoalPayableIdeasAndRealDanger() {
        val o = plainOffset()
        fun streakIn(i: NudgeInput) = next(t(o, 10), i).any { it.kind == NudgeKind.STREAK_IN_DANGER }
        assertTrue(streakIn(input(board = board(streak = 3))))
        assertFalse("streak of 2", streakIn(input(board = board(streak = 2))))
        assertFalse("streak of 0", streakIn(input(board = board(streak = 0))))
        assertFalse("not in danger (paused, neutral or valid)", streakIn(input(board = board(streak = 5, atRisk = false))))
        assertFalse("goal reached", streakIn(input(board = board(goalReached = true))))
        // the points are there but the day is not valid yet (too few different ideas): the reminder is still due, see below
        assertTrue("points reached, day not valid", streakIn(input(board = board(todayPoints = 24))))
        assertFalse("nothing payable", streakIn(input(facts = emptyList())))
        assertFalse("nothing payable today", streakIn(input(board = board(valid = Thresholds.DAILY_REDUCED_UP_TO))))
        assertFalse("mode daily only", streakIn(input(prefs = EngagementPrefs(nudges = NudgeMode.DAILY))))
    }

    @Test
    fun whenThePointsAreThereAndTheDayIsNotValidTheStreakReminderAsksForIdeasWithoutAFigure() {
        val o = plainOffset()
        // 26 points for a goal of 24, earned on too few different ideas: the day is not valid, the run is still at risk
        val b = board(todayPoints = 26, goalPoints = 24, goalReached = false, streak = 6, atRisk = true, rests = 0)
        val s = next(t(o, 10), input(board = b)).single { it.kind == NudgeKind.STREAK_IN_DANGER }
        assertEquals("Série de 6${nbsp}jours$nbsp: encore une idée ou deux pour la garder ce soir.", s.text)
        val withRest = next(t(o, 10), input(board = b.copy(rests = 1))).single { it.kind == NudgeKind.STREAK_IN_DANGER }
        assertEquals("Série de 6${nbsp}jours$nbsp: encore une idée ou deux pour la prolonger ce soir.", withRest.text)
        // once the day is valid there is nothing to say
        assertTrue(next(t(o, 10), input(board = b.copy(goalReached = true, streakAtRisk = false))).none { it.at < t(o + 1, 0) })
    }

    @Test
    fun theStreakReminderIsNotSentTwiceInADay() {
        val o = plainOffset()
        val sent = NudgeHistory(shown = listOf(NudgeRecord(NudgeKind.STREAK_IN_DANGER, t(o, 20, 5))))
        assertTrue(next(t(o, 20, 30), input(history = sent)).none { it.kind == NudgeKind.STREAK_IN_DANGER })
    }

    @Test
    fun aGoalReachedAt2059SilencesTheEveningAndTheRecheckOfAPlannedReminder() {
        val o = plainOffset()
        val planned = next(t(o, 10), input()).single { it.kind == NudgeKind.STREAK_IN_DANGER }
        val reached = input(board = board(todayPoints = 24, goalReached = true))
        assertNull(NudgePlanner.recheck(planned, t(o, 20, 59), reached))
        assertTrue(next(t(o, 20, 59), reached).none { it.at < t(o + 1, 0) })
        // tomorrow is another day: its appointment stays
        assertTrue(next(t(o, 20, 59), reached).any { it.at == t(o + 1, 18) })
        // the same minute with the goal unmet: still true, with the points of that moment
        val almost = input(board = board(todayPoints = 20))
        val fresh = NudgePlanner.recheck(planned, t(o, 20, 59), almost)
        assertNotNull(fresh)
        assertTrue(fresh!!.text, fresh.text.contains("encore 4${nbsp}points"))
    }

    // ---- fading and almost there ----

    private fun fadingFacts(n: Int) = List(n) { fact(20 + it, t(-1, 9), FactLevel.RECALLED, step = 0, r = 0.85f) }

    @Test
    fun fadingIsReportedOnlyForIdeasThatCrossTheThresholdWithinADay() {
        val o = plainOffset()
        // r = 0.85 and a one day interval: at the reader's hour, 8 h later, it is still above 0.8 (0.85 x 0.9^(8/24) = 0.82),
        // and a day after that it is not
        val plan = next(t(o, 10), input(facts = fadingFacts(1), board = board(streak = 0, atRisk = false)))
        val f = plan.single { it.kind == NudgeKind.FADING && it.at == t(o, 18) }
        assertEquals("Une idée de votre lecture risque de s'effacer. Un rappel aide à la garder.", f.text)
        val three = next(t(o, 10), input(facts = fadingFacts(3), board = board(streak = 0, atRisk = false))).first { it.kind == NudgeKind.FADING }
        assertEquals("3${nbsp}idées de votre lecture risquent de s'effacer. Un rappel aide à les garder.", three.text)
        // a long interval does not cross within a day: 0.85 x 0.9^(1/75)
        val slow = List(2) { fact(it, t(o + 9, 9), step = 3, r = 0.85f) }
        assertTrue(next(t(o, 10), input(facts = slow)).none { it.kind == NudgeKind.FADING })
        // already far under: that is the appointment's business, not a warning
        val gone = List(2) { fact(it, t(-1, 9), step = 0, r = 0.5f) }
        assertTrue(next(t(o, 10), input(facts = gone)).none { it.kind == NudgeKind.FADING })
    }

    @Test
    fun fadingIsProjectedForALaterMoment() {
        val o = plainOffset()
        // 0.89 now, one-day interval: at 18:00 (8 h later) 0.89 x 0.9^(8/24) = 0.859, and 24 h after that 0.773 < 0.8: fading.
        // The text is true at the moment it is planned for, the reader's hour.
        val facts = listOf(fact(1, t(-1, 9), step = 0, r = 0.89f))
        val plan = next(t(o, 10), input(facts = facts, board = board(streak = 0, atRisk = false)))
        assertEquals(t(o, 18), plan.single { it.kind == NudgeKind.FADING }.at)
        // 0.805: by 18:00 it is 0.777, under already: the planner does not announce what has happened, the hour says the count
        val gone = listOf(fact(1, t(-1, 9), step = 0, r = 0.805f))
        val then = next(t(o, 10), input(facts = gone, board = board(streak = 0, atRisk = false)))
        assertTrue(then.none { it.kind == NudgeKind.FADING })
        assertEquals(NudgeKind.APPOINTMENT, then.single { it.at == t(o, 18) }.kind)
    }

    @Test
    fun almostThereIsSaidOnlyWhenOneDueIdeaCouldBringTheNextLevel() {
        val o = plainOffset()
        // an idea tried and missed, due again: a right answer brings it to RECALLED, 2 points, 1 when it is a level regained
        val facts = due(3, FactLevel.TRIED)
        val plan = next(t(o, 10), input(facts = facts, board = board(level = 3, toNext = 1, streak = 0, atRisk = false)))
        val a = plan.single { it.at == t(o, 18) }
        assertEquals(NudgeKind.ALMOST_THERE, a.kind)
        assertEquals("Une idée de plus pour passer au niveau${nbsp}4.", a.text)
        // 2 points missing: a level regained gives 1, which may not be enough, so the plain appointment
        val far = next(t(o, 10), input(facts = facts, board = board(level = 3, toNext = 2, streak = 0, atRisk = false)))
        assertEquals(NudgeKind.APPOINTMENT, far.single { it.at == t(o, 18) }.kind)
        // the idea is not due: it cannot be asked
        val notDue = List(3) { fact(it, t(o + 5, 9), FactLevel.TRIED, step = 0, r = 0.97f) } + due(2, FactLevel.RECALLED)
        val none = next(t(o, 10), input(facts = notDue, board = board(level = 3, toNext = 1, streak = 0, atRisk = false)))
        assertEquals(NudgeKind.APPOINTMENT, none.single { it.at == t(o, 18) }.kind)
    }

    // ---- return after an absence ----

    @Test
    fun afterThreeDaysAwayOneGentleMessageWithoutACount() {
        val o = plainOffset()
        val left = t(o - 3, 19)
        val i = input(history = NudgeHistory(lastOpenAt = left), board = board(streak = 0, atRisk = false))
        val plan = next(t(o, 10), i)
        val r = plan.single { it.at == t(o, 18) }
        assertEquals(NudgeKind.RETURN, r.kind)
        assertEquals("Vos idées vous attendent. Un court passage, quand vous voulez$nbsp?", r.text)
        assertFalse(r.text.any { it.isDigit() })
        // once sent since the reader left, no second one before the last
        val sent = i.copy(history = i.history.copy(shown = listOf(NudgeRecord(NudgeKind.RETURN, t(o - 1, 18)))))
        assertTrue(next(t(o, 10), sent).none { it.kind == NudgeKind.RETURN })
    }

    @Test
    fun noReminderOfAnyKindBetweenDaySevenAndTheLastOneAtDayFourteen() {
        val o = plainOffset()
        for (away in 7..13) {
            val i = input(history = NudgeHistory(lastOpenAt = t(o - away, 19)), board = board(streak = 0, atRisk = false), facts = due(5) + fadingFacts(2))
            assertTrue("away $away", next(t(o, 10), i).filter { it.at < t(o + 1, 0) }.isEmpty())
        }
        val last = input(history = NudgeHistory(lastOpenAt = t(o - 14, 19)), board = board(streak = 0, atRisk = false))
        val m = next(t(o, 10), last).single { it.at == t(o, 18) }
        assertEquals(NudgeKind.RETURN, m.kind)
        assertEquals("Vos idées sont toujours là. Ce sera le dernier rappel.", m.text)
        assertTrue(next(t(o + 1, 10), last).none { it.kind == NudgeKind.RETURN && it.at < t(o + 2, 0) })
        val over = last.copy(history = last.history.copy(shown = listOf(NudgeRecord(NudgeKind.RETURN, t(o - 11, 18)), NudgeRecord(NudgeKind.RETURN, t(o - 1, 18)))))
        assertTrue(next(t(o, 10), over).isEmpty())
        // fifteen days away and more: silence
        assertTrue(next(t(o, 10), input(history = NudgeHistory(lastOpenAt = t(o - 15, 19)))).isEmpty())
        // an unknown last opening says nothing about an absence
        assertTrue(next(t(o, 10), input(history = NudgeHistory(lastOpenAt = null))).none { it.kind == NudgeKind.RETURN })
    }

    @Test
    fun theOtherKindsFallSilentFromTheThirdDayAway() {
        val o = plainOffset()
        val away = input(history = NudgeHistory(lastOpenAt = t(o - 3, 19)), facts = due(5) + fadingFacts(2))
        assertEquals(setOf(NudgeKind.RETURN), next(t(o, 10), away).map { it.kind }.toSet())
        val twoDays = input(history = NudgeHistory(lastOpenAt = t(o - 2, 19)))
        assertTrue(next(t(o, 10), twoDays).filter { it.at < t(o + 1, 0) }.none { it.kind == NudgeKind.RETURN })
    }

    @Test
    fun noReminderWithinAnHourOfTheReaderLeavingTheApp() {
        val o = plainOffset()
        val i = input(history = NudgeHistory(lastOpenAt = t(o, 17, 30)), board = board(streak = 0, atRisk = false))
        assertTrue(next(t(o, 17, 40), i).none { it.at == t(o, 18) })
        val planned = next(t(o, 10), input(board = board(streak = 0, atRisk = false))).single { it.at == t(o, 18) }
        assertNull(NudgePlanner.recheck(planned, t(o, 18, 0), i))
        assertNotNull(NudgePlanner.recheck(planned, t(o, 18, 0), i.copy(history = NudgeHistory(lastOpenAt = t(o, 16, 59)))))
    }

    // ---- limits ----

    @Test
    fun atMostTwoADayTheOneOfTheReadersHourAndTheOneOfTheRun() {
        val o = plainOffset()
        val facts = due(3) + fadingFacts(1)
        val plan = next(t(o, 9), input(facts = facts))
        val today = plan.filter { it.at < t(o + 1, 0) }
        assertEquals(listOf(t(o, 18), t(o, 20)), today.map { it.at })
        assertTrue(today[0].kind.toString(), today[0].kind == NudgeKind.APPOINTMENT || today[0].kind == NudgeKind.FADING)
        assertEquals(NudgeKind.STREAK_IN_DANGER, today[1].kind)
        // one is already shown today: one left
        val one = next(t(o, 9), input(facts = facts, history = NudgeHistory(shown = listOf(NudgeRecord(NudgeKind.APPOINTMENT, t(o, 8, 30))))))
        assertEquals(1, one.count { it.at < t(o + 1, 0) })
        // two shown: none left today, tomorrow still planned
        val two = NudgeHistory(shown = listOf(NudgeRecord(NudgeKind.APPOINTMENT, t(o, 8, 30)), NudgeRecord(NudgeKind.FADING, t(o, 12))))
        val after = next(t(o, 13), input(facts = facts, history = two))
        assertTrue(after.none { it.at < t(o + 1, 0) })
        assertTrue(after.any { it.at >= t(o + 1, 0) })
    }

    @Test
    fun theStreakReminderComesTwoHoursAfterTheReadersHourAndNeverTakesItsPlace() {
        val o = plainOffset()
        // the reader's hour is 19:00: it keeps its reminder, and the streak one waits until 21:00
        val at19 = next(t(o, 9), input(hour = 19)).filter { it.at < t(o + 1, 0) }
        assertEquals(listOf(NudgeKind.APPOINTMENT to t(o, 19), NudgeKind.STREAK_IN_DANGER to t(o, 21)), at19.map { it.kind to it.at })
        // 20:00 and 21:00 are inside the window of the streak reminder: no moment is left two hours later, so there is none,
        // and the reminder of the reader's hour names the run, on even days as on odd ones
        for (hour in listOf(20, 21)) {
            for (offset in listOf(o, plainOffset(o + 1))) {
                val plan = next(t(offset, 9), input(hour = hour)).filter { it.at < t(offset + 1, 0) }
                assertEquals(listOf(NudgeKind.APPOINTMENT to t(offset, hour)), plan.map { it.kind to it.at })
                assertTrue(plan.single().text, plan.single().text.contains("Série$nbsp: 5${nbsp}jours"))
            }
        }
        // the reminder of the hour was shown late, at 18:40: the streak one keeps its two hours
        val late = NudgeHistory(shown = listOf(NudgeRecord(NudgeKind.APPOINTMENT, t(o, 18, 40))))
        val after = next(t(o, 18, 45), input(history = late)).filter { it.at < t(o + 1, 0) }
        assertEquals(listOf(NudgeKind.STREAK_IN_DANGER to t(o, 20, 40)), after.map { it.kind to it.at })
        // shown at 19:45: two hours later the window is closed, the streak reminder is dropped
        val tooLate = NudgeHistory(shown = listOf(NudgeRecord(NudgeKind.APPOINTMENT, t(o, 19, 45))))
        assertTrue(next(t(o, 19, 50), input(history = tooLate)).none { it.at < t(o + 1, 0) })
    }

    @Test
    fun theFadingIdeaIsSaidAtTheReadersHourOrNotAtAll() {
        val o = plainOffset()
        val calm = board(streak = 0, atRisk = false)
        // one reminder, at the reader's hour, in both modes
        for (mode in listOf(NudgeMode.DAILY, NudgeMode.DAILY_AND_STREAK)) {
            val today = next(t(o, 9), input(prefs = EngagementPrefs(nudges = mode), facts = fadingFacts(2), board = calm)).filter { it.at < t(o + 1, 0) }
            assertEquals(listOf(NudgeKind.FADING to t(o, 18)), today.map { it.kind to it.at })
        }
        // the hour has passed without a reminder: nothing more tonight
        assertTrue(next(t(o, 20, 30), input(facts = fadingFacts(2), board = calm)).none { it.at < t(o + 1, 0) })
        // the reader asked for an appointment in three days: nothing before it
        val later = EngagementPrefs(appointmentAt = t(o + 3, 19))
        assertTrue(next(t(o, 9), input(prefs = later, facts = fadingFacts(2), board = calm)).isEmpty())
    }

    @Test
    fun theFadingIdeaLeavesTheirTurnToTheSentencesOfTheRun() {
        fun plain(it: Int) = !DayClock.isDoubleDay(day(it)) && !DayClock.isDoubleDay(day(it + 1))
        val odd = (0..40).first { Math.floorMod(day(it), 2L) == 1L && plain(it) }
        val even = (0..40).first { Math.floorMod(day(it), 2L) == 0L && plain(it) }
        // a run of five days that holds (today's goal is not at risk), three ideas due and one that is fading
        val holds = board(streak = 5, atRisk = false)
        val facts = due(3) + fadingFacts(1)
        val onOdd = next(t(odd, 9), input(facts = facts, board = holds)).single { it.at == t(odd, 18) }
        assertEquals(NudgeKind.APPOINTMENT, onOdd.kind)
        assertEquals("4${nbsp}idées à raviver. Série$nbsp: 5${nbsp}jours.", onOdd.text)
        // on the other days the appointment would only say its count: the fading idea is said instead
        val onEven = next(t(even, 9), input(facts = facts, board = holds)).single { it.at == t(even, 18) }
        assertEquals(NudgeKind.FADING, onEven.kind)
    }

    @Test
    fun aReminderPlannedAsAlmostThereComesBackAsTheAppointmentWhenTheLevelIsNoLongerOneIdeaAway() {
        val o = plainOffset()
        val near = board(level = 3, toNext = 1, streak = 0, atRisk = false)
        val planned = next(t(o, 10), input(facts = due(2, FactLevel.TRIED), board = near)).single { it.at == t(o, 18) }
        assertEquals(NudgeKind.ALMOST_THERE, planned.kind)
        // meanwhile the level was passed: the next one is far again, and two ideas are still due
        val far = board(level = 4, toNext = 60, streak = 0, atRisk = false)
        val shown = NudgePlanner.recheck(planned, t(o, 18, 1), input(facts = due(2, FactLevel.TRIED), board = far))!!
        assertEquals(NudgeKind.APPOINTMENT, shown.kind)
        assertTrue(shown.text, shown.text.startsWith("2${nbsp}idées à raviver"))
    }

    @Test
    fun anHourInsideTheQuietHoursIsMovedToTheMorningEvenWhenThePlanIsMadeAfterMidnight() {
        val o = plainOffset(1)
        val calm = board(streak = 0, atRisk = false)
        // the reader's hour is 23:00, in the quiet hours: the reminder is the next morning at 08:00, also when the plan is made
        // during that night or early that morning (the hour that was moved is the one of the evening before)
        for (now in listOf(t(o - 1, 21), t(o, 2), t(o, 5), t(o, 7, 59))) {
            val plan = next(now, input(hour = 23, board = calm))
            assertTrue("planned at ${plan.map { it.at }}", plan.any { it.kind == NudgeKind.APPOINTMENT && it.at == t(o, 8) })
        }
        // the phone was off at 08:00: for two hours the reminder is still due, at once
        assertEquals(t(o, 9, 30), next(t(o, 9, 30), input(hour = 23, board = calm)).first().at)
        // and once it has been shown, there is no other that day
        val shown = NudgeHistory(shown = listOf(NudgeRecord(NudgeKind.APPOINTMENT, t(o, 8))))
        assertTrue(next(t(o, 9, 30), input(hour = 23, board = calm, history = shown)).none { it.at < t(o + 1, 0) })
    }

    @Test
    fun inTheSoberModeNoReminderNamesTheGame() {
        val sober = EngagementPrefs(sober = true)
        // a run of days at risk, a level one idea away, double days among these three weeks: none of it is said
        val near = board(level = 3, toNext = 1, streak = 6, atRisk = true, rests = 0)
        for (o in 0..20) {
            val plan = next(t(o, 9), input(prefs = sober, facts = due(6, FactLevel.TRIED), board = near))
            assertTrue("day $o", plan.isNotEmpty())
            for (n in plan) {
                assertTrue(n.kind.toString(), n.kind == NudgeKind.APPOINTMENT || n.kind == NudgeKind.FADING)
                for (word in listOf("Série", "niveau", "comptent", "point")) assertFalse(n.text, n.text.contains(word))
            }
            // the same data without the mode does name the game: the mode is what silences it
            val named = next(t(o, 9), input(facts = due(6, FactLevel.TRIED), board = near))
            assertTrue("day $o", named.any { it.kind == NudgeKind.STREAK_IN_DANGER } && named.any { it.kind == NudgeKind.ALMOST_THERE })
        }
        // a streak reminder planned before the mode was chosen is not shown after it
        val o = plainOffset()
        val planned = next(t(o, 9), input()).first { it.kind == NudgeKind.STREAK_IN_DANGER }
        assertNotNull(NudgePlanner.recheck(planned, planned.at, input()))
        assertNull(NudgePlanner.recheck(planned, planned.at, input(prefs = sober)))
    }

    @Test
    fun ideasTheFeedLeavesOutUntilTomorrowCountForNothingTodayAndCountAgainTomorrow() {
        val o = plainOffset()
        val calm = board(streak = 0, atRisk = false)
        val facts = due(6)
        // four of the six were skipped twice today: the feed will not ask them before tomorrow
        val resting = facts.take(4).map { it.factId }.toSet()
        val plan = next(t(o, 9), NudgeInput(EngagementPrefs(), true, 18, calm, facts, NudgeHistory(), utc, restingToday = resting))
        assertTrue(plan.single { it.at == t(o, 18) }.text, plan.single { it.at == t(o, 18) }.text.startsWith("2${nbsp}idées à raviver"))
        assertTrue(plan.single { it.at == t(o + 1, 18) }.text, plan.single { it.at == t(o + 1, 18) }.text.startsWith("6${nbsp}idées à raviver"))
        // all six are resting: nothing to say today, and tomorrow is still planned
        val all = next(t(o, 9), NudgeInput(EngagementPrefs(), true, 18, calm, facts, NudgeHistory(), utc, restingToday = facts.map { it.factId }.toSet()))
        assertEquals(listOf(t(o + 1, 18)), all.map { it.at })
        // the streak reminder needs something the feed would ask tonight
        val atRisk = NudgeInput(EngagementPrefs(), true, 18, board(), facts, NudgeHistory(), utc, restingToday = facts.map { it.factId }.toSet())
        assertTrue(next(t(o, 9), atRisk).none { it.kind == NudgeKind.STREAK_IN_DANGER })
    }

    @Test
    fun beyondWhatTheFeedLooksAtTheCountIsNotGivenAsExact() {
        val o = plainOffset()
        val calm = board(streak = 0, atRisk = false)
        val exactly = next(t(o, 9), input(facts = due(Thresholds.FACTS_MAX), board = calm)).single { it.at == t(o, 18) }
        assertTrue(exactly.text, exactly.text.startsWith("${Thresholds.FACTS_MAX}${nbsp}idées à raviver"))
        val more = next(t(o, 9), input(facts = due(Thresholds.FACTS_MAX + 1), board = calm)).single { it.at == t(o, 18) }
        assertTrue(more.text, more.text.startsWith("Plus de ${Thresholds.FACTS_MAX}${nbsp}idées à raviver"))
    }

    @Test
    fun whenTheServiceSaysNothingMoreIsPaidTodayNothingIsSaidTodayAndTomorrowIsPlanned() {
        val o = plainOffset()
        val plan = next(t(o, 9), NudgeInput(EngagementPrefs(), true, 18, board(), due(6), NudgeHistory(), utc, paidLeftToday = 0))
        assertTrue(plan.none { it.at < t(o + 1, 0) })
        assertTrue(plan.any { it.at == t(o + 1, 18) })
        // and a reminder planned before the cap was reached is not shown after it
        val planned = next(t(o, 9), input()).single { it.at == t(o, 18) }
        assertNull(NudgePlanner.recheck(planned, t(o, 18), NudgeInput(EngagementPrefs(), true, 18, board(), due(6), NudgeHistory(), utc, paidLeftToday = 0)))
        assertNotNull(NudgePlanner.recheck(planned, t(o, 18), NudgeInput(EngagementPrefs(), true, 18, board(), due(6), NudgeHistory(), utc, paidLeftToday = 1)))
    }

    @Test
    fun whenTheServiceSaysWhatARightAnswerPaysThatIsWhatAlmostThereGoesBy() {
        val o = plainOffset()
        val facts = due(3, FactLevel.RECALLED)
        val near = board(level = 3, toNext = 5, streak = 0, atRisk = false)
        fun kindWith(pays: Map<FactId, Int>?) =
            next(t(o, 10), NudgeInput(EngagementPrefs(), true, 18, near, facts, NudgeHistory(), utc, anchorIfRight = pays)).single { it.at == t(o, 18) }.kind
        // the service says one of the ideas due would pay 5 points: the level is one idea away
        assertEquals(NudgeKind.ALMOST_THERE, kindWith(mapOf(facts[1].factId to 5)))
        // 4 points are not enough, and an idea the service does not name pays nothing
        assertEquals(NudgeKind.APPOINTMENT, kindWith(mapOf(facts[1].factId to 4)))
        assertEquals(NudgeKind.APPOINTMENT, kindWith(emptyMap()))
        // an idea that is not due, or that rests until tomorrow, promises nothing whatever it would pay
        val later = facts + fact(9, t(o + 3, 9), FactLevel.RECALLED, step = 1, r = 0.97f)
        val notDue = NudgeInput(EngagementPrefs(), true, 18, near, later, NudgeHistory(), utc, anchorIfRight = mapOf(later.last().factId to 30))
        assertEquals(NudgeKind.APPOINTMENT, next(t(o, 10), notDue).single { it.at == t(o, 18) }.kind)
        val resting = NudgeInput(EngagementPrefs(), true, 18, near, facts, NudgeHistory(), utc, restingToday = setOf(facts[1].factId), anchorIfRight = mapOf(facts[1].factId to 30))
        assertEquals(NudgeKind.APPOINTMENT, next(t(o, 10), resting).single { it.at == t(o, 18) }.kind)
        // when nobody can say (no service answer), only the step every judge allows is promised: these ideas are RECALLED already
        assertEquals(NudgeKind.APPOINTMENT, kindWith(null))
    }

    @Test
    fun theSentenceOfADoubleDayIsSaidOnlyWhenAnIdeaDueHasWaitedLongEnoughToBePaidMore() {
        val d = (1..60).first { DayClock.isDoubleDay(day(it)) }
        val calm = board(streak = 0, atRisk = false)
        // due since the day before, last retrieved two days ago: nothing is paid more today
        val recent = List(3) { fact(it, t(d - 1, 9), step = 0, r = 0.95f).copy(lastRetrievalAt = t(d - 2, 9)) }
        val plain = next(t(d, 9), input(facts = recent, board = calm)).single { it.at == t(d, 18) }
        assertEquals("3${nbsp}idées à raviver, quand vous voulez.", plain.text)
        // one more, last retrieved eight days ago: the sentence of the day is true
        val old = recent + fact(9, t(d - 7, 9), step = 0, r = 0.95f).copy(lastRetrievalAt = t(d - 8, 9))
        val double = next(t(d, 9), input(facts = old, board = calm)).single { it.at == t(d, 18) }
        assertTrue(double.text, double.text.startsWith("Aujourd'hui, les rappels à 7${nbsp}jours et plus"))
    }

    @Test
    fun theModeOneAdayIsOneAday() {
        val o = plainOffset()
        val plan = next(t(o, 9), input(prefs = EngagementPrefs(nudges = NudgeMode.DAILY), facts = due(3) + fadingFacts(1)))
        assertTrue(plan.none { it.kind == NudgeKind.STREAK_IN_DANGER })
        assertEquals(1, plan.count { it.at < t(o + 1, 0) })
    }

    @Test
    fun whenTheLastThreeWereIgnoredOneADayAndEveryOtherDay() {
        val o = plainOffset()
        val prefs = EngagementPrefs(ignoredNudges = 3)
        val facts = due(3) + fadingFacts(1)
        // last reminder two days ago: today is allowed, one only
        val allowed = next(t(o, 9), input(prefs = prefs.copy(lastNudgeDay = day(o - 2)), facts = facts))
        assertEquals(1, allowed.count { it.at < t(o + 1, 0) })
        // and tomorrow is then too soon, in the same plan
        assertTrue(allowed.none { it.at >= t(o + 1, 0) })
        // last reminder yesterday: nothing today, but the day after that...
        val yesterday = next(t(o, 9), input(prefs = prefs.copy(lastNudgeDay = day(o - 1)), facts = facts))
        assertTrue(yesterday.none { it.at < t(o + 1, 0) })
        assertTrue(yesterday.any { it.at >= t(o + 1, 0) })
        // the history alone is enough, without the preference
        val fromHistory = next(t(o, 9), input(prefs = prefs, facts = facts, history = NudgeHistory(shown = listOf(NudgeRecord(NudgeKind.APPOINTMENT, t(o - 1, 18))))))
        assertTrue(fromHistory.none { it.at < t(o + 1, 0) })
        // two ignored are not yet three
        val two = next(t(o, 9), input(prefs = EngagementPrefs(ignoredNudges = 2, lastNudgeDay = day(o - 1)), facts = facts))
        assertEquals(2, two.count { it.at < t(o + 1, 0) })
    }

    @Test
    fun threeIgnoredThenOneAnsweredBringsTheCadenceBack() {
        val shownAt = t(0, 18)
        // pending until a day went by or the reader opened the app
        assertNull(NudgePlanner.ignoredAfter(2, shownAt, emptyList(), shownAt + 3 * Thresholds.HOUR_MILLIS))
        assertEquals(3, NudgePlanner.ignoredAfter(2, shownAt, emptyList(), shownAt + 24 * Thresholds.HOUR_MILLIS))
        assertEquals(0, NudgePlanner.ignoredAfter(3, shownAt, listOf(shownAt + 5 * Thresholds.HOUR_MILLIS), shownAt + 6 * Thresholds.HOUR_MILLIS))
        assertEquals(0, NudgePlanner.ignoredAfter(5, shownAt, listOf(shownAt + 24 * Thresholds.HOUR_MILLIS), shownAt + 30 * Thresholds.HOUR_MILLIS))
        // an opening before the reminder, or after the day, does not answer it
        assertEquals(4, NudgePlanner.ignoredAfter(3, shownAt, listOf(shownAt - 1000, shownAt + 24 * Thresholds.HOUR_MILLIS + 1), shownAt + 48 * Thresholds.HOUR_MILLIS))
        val o = plainOffset()
        val facts = due(3) + fadingFacts(1)
        val before = next(t(o, 9), input(prefs = EngagementPrefs(ignoredNudges = 3, lastNudgeDay = day(o - 3)), facts = facts))
        assertEquals(1, before.count { it.at < t(o + 1, 0) })
        val after = next(t(o, 9), input(prefs = EngagementPrefs(ignoredNudges = 0, lastNudgeDay = day(o - 1)), facts = facts))
        assertEquals(2, after.count { it.at < t(o + 1, 0) })
    }

    // ---- silence ----

    @Test
    fun nothingWhenPausedChosenNoneOrSwitchedOff() {
        val o = plainOffset()
        assertTrue(next(t(o, 10), input(prefs = EngagementPrefs(nudges = NudgeMode.NONE))).isEmpty())
        assertTrue(next(t(o, 10), input(enabled = false)).isEmpty())
        assertTrue(next(t(o, 10), input(prefs = EngagementPrefs(enabled = false))).isEmpty())
        val paused = EngagementPrefs(pausedFrom = t(o - 1, 10), pausedUntil = t(o + 5, 10))
        assertTrue(next(t(o, 10), input(prefs = paused)).filter { it.at < t(o + 6, 0) }.isEmpty())
        // a pause covers its last day entirely, as the run of days does, and ends the day after
        val endsTomorrow = EngagementPrefs(pausedFrom = t(o - 6, 10), pausedUntil = t(o + 1, 10))
        val plan = next(t(o, 10), input(prefs = endsTomorrow))
        assertTrue(plan.none { it.at < t(o + 2, 0) })
    }

    @Test
    fun aPauseThatEndsTodayStillSilencesTodayAndNotTomorrow() {
        val o = plainOffset()
        val prefs = EngagementPrefs(pausedFrom = t(o - 7, 10), pausedUntil = t(o, 14))
        val plan = next(t(o, 15), input(prefs = prefs, board = board(streak = 0, atRisk = false)))
        assertTrue(plan.none { it.at < t(o + 1, 0) })
        assertTrue(plan.any { it.at == t(o + 1, 18) })
        // a reminder planned before the pause was set is stopped at the moment it fires
        val planned = Nudge(NudgeKind.APPOINTMENT, t(o, 18), "x", NudgePlanner.LOCK_SCREEN_TEXT, NudgeChannel.APPOINTMENT, urgent = false)
        assertNull(NudgePlanner.recheck(planned, t(o, 18, 5), input(prefs = prefs)))
        assertNotNull(NudgePlanner.recheck(planned, t(o, 18, 5), input(prefs = EngagementPrefs(pausedFrom = t(o - 7, 10), pausedUntil = t(o - 1, 14)), board = board(streak = 0, atRisk = false))))
    }

    @Test
    fun aSkippedEveningStaysSkippedAndTomorrowIsNot() {
        val o = plainOffset()
        val skipped = input(history = NudgeHistory(skippedDay = day(o)))
        val plan = next(t(o, 9), skipped)
        assertTrue(plan.none { it.at < t(o + 1, 0) })
        assertTrue(plan.any { it.at == t(o + 1, 18) })
    }

    @Test
    fun nothingTodayOnceTheGoalIsReachedOrNothingMoreIsPaid() {
        val o = plainOffset()
        val reached = next(t(o, 9), input(board = board(todayPoints = 30, goalReached = true)))
        assertTrue(reached.none { it.at < t(o + 1, 0) })
        val capped = next(t(o, 9), input(board = board(valid = Thresholds.DAILY_REDUCED_UP_TO)))
        assertTrue(capped.none { it.at < t(o + 1, 0) })
    }

    @Test
    fun theSmallHoursStillBelongToTheEveningBefore() {
        val o = plainOffset()
        // 02:00 on the next calendar day: the goal reached "today" is still that of the evening before
        val plan = next(t(o + 1, 2), input(board = board(goalReached = true, todayPoints = 30)))
        assertTrue(plan.none { it.at < t(o + 1, 12) })
        assertTrue(plan.any { it.at >= t(o + 1, 8) })
    }

    // ---- the second use of the same rules ----

    @Test
    fun recheckReturnsTheReminderWithTheTextOfTheMomentOrNothing() {
        val o = plainOffset()
        val planned = next(t(o, 9), input(board = board(streak = 0, atRisk = false))).single { it.at == t(o, 18) }
        assertTrue(planned.text.startsWith("6${nbsp}idées"))
        val fewer = input(facts = due(4), board = board(streak = 0, atRisk = false))
        assertTrue(NudgePlanner.recheck(planned, t(o, 18, 3), fewer)!!.text.startsWith("4${nbsp}idées"))
        assertNull("nothing left", NudgePlanner.recheck(planned, t(o, 18, 3), input(facts = emptyList())))
        assertNotNull("a few minutes early: the clock was set back", NudgePlanner.recheck(planned, t(o, 17, 55), input(board = board(streak = 0, atRisk = false))))
        assertNull("too early", NudgePlanner.recheck(planned, t(o, 17, 54), input(board = board(streak = 0, atRisk = false))))
        assertNotNull(NudgePlanner.recheck(planned, t(o, 20, 0), input(board = board(streak = 0, atRisk = false))))
        assertNull("too late", NudgePlanner.recheck(planned, t(o, 20, 1), input(board = board(streak = 0, atRisk = false))))
        assertNull("none chosen", NudgePlanner.recheck(planned, t(o, 18, 3), input(prefs = EngagementPrefs(nudges = NudgeMode.NONE))))
        assertNull("switched off", NudgePlanner.recheck(planned, t(o, 18, 3), input(enabled = false)))
        assertNull("skipped", NudgePlanner.recheck(planned, t(o, 18, 3), input(history = NudgeHistory(skippedDay = day(o)))))
    }

    @Test
    fun recheckNeverShowsInsideQuietHoursEvenForAMovedReminder() {
        val o = plainOffset()
        val planned = next(t(o, 12), input(hour = 22)).first { it.kind == NudgeKind.APPOINTMENT }
        assertEquals(t(o + 1, 8), planned.at)
        assertNull(NudgePlanner.recheck(planned, t(o + 1, 8) - 1, input()))
        assertNotNull(NudgePlanner.recheck(planned, t(o + 1, 8), input(board = board(streak = 0, atRisk = false))))
        // a quiet window the reader widened since: 08:00 is now inside it
        val widened = input(prefs = EngagementPrefs(quietEndHour = 9))
        assertNull(NudgePlanner.recheck(planned, t(o + 1, 8, 10), widened))
    }

    @Test
    fun recheckHonoursACounterOfRemindersAlreadyShown() {
        val o = plainOffset()
        val planned = next(t(o, 9), input(board = board(streak = 0, atRisk = false))).single { it.at == t(o, 18) }
        val two = NudgeHistory(shown = listOf(NudgeRecord(NudgeKind.FADING, t(o, 10)), NudgeRecord(NudgeKind.STREAK_IN_DANGER, t(o, 14))))
        assertNull(NudgePlanner.recheck(planned, t(o, 18, 1), input(history = two, board = board(streak = 0, atRisk = false))))
        val ignored = input(prefs = EngagementPrefs(ignoredNudges = 3), history = NudgeHistory(shown = listOf(NudgeRecord(NudgeKind.FADING, t(o, 10)))), board = board(streak = 0, atRisk = false))
        assertNull(NudgePlanner.recheck(planned, t(o, 18, 1), ignored))
    }

    // ---- clock changes ----

    @Test
    fun aTimeZoneChangeBetweenPlanningAndShowingIsCaught() {
        val o = plainOffset()
        val planned = next(t(o, 9, zone = paris), input(zone = paris, board = board(streak = 0, atRisk = false))).single { it.at == t(o, 18, zone = paris) }
        val tokyo = ZoneId.of("Asia/Tokyo")
        // 18:00 in Paris is 02:00 in Tokyo, the middle of the night there
        assertNull(NudgePlanner.recheck(planned, planned.at, input(zone = tokyo, board = board(streak = 0, atRisk = false))))
        assertNotNull(NudgePlanner.recheck(planned, planned.at, input(zone = paris, board = board(streak = 0, atRisk = false))))
    }

    @Test
    fun theHourStaysTheLocalHourAcrossAClockChange() {
        // Saturday 28 March 2026 in Paris: tomorrow is 23 hours long
        val now = ZonedDateTime.of(2026, 3, 28, 10, 0, 0, 0, paris).toInstant().toEpochMilli()
        val plan = next(now, input(zone = paris, board = board(streak = 0, atRisk = false)))
        val tomorrow = plan.first { it.at > ZonedDateTime.of(2026, 3, 29, 0, 0, 0, 0, paris).toInstant().toEpochMilli() }
        assertEquals(ZonedDateTime.of(2026, 3, 29, 18, 0, 0, 0, paris).toInstant().toEpochMilli(), tomorrow.at)
        // a reminder hour that does not exist on that day (02:30 does not either; 02:00 is skipped) is quiet in any case
        val quiet = next(now, input(zone = paris, hour = 2))
        for (n in quiet) assertFalse(QuietHours.clamped(22, 8).isQuiet(n.at, paris))
        // the night of 24 to 25 October is 25 hours long: 23:00 moved to the end of the quiet is 08:00 local
        val autumn = ZonedDateTime.of(2026, 10, 24, 12, 0, 0, 0, paris).toInstant().toEpochMilli()
        val late = next(autumn, input(zone = paris, hour = 23)).first { it.kind == NudgeKind.APPOINTMENT }
        assertEquals(ZonedDateTime.of(2026, 10, 25, 8, 0, 0, 0, paris).toInstant().toEpochMilli(), late.at)
    }

    // ---- texts ----

    /** Every text the planner can produce, with the numbers the data gave it. */
    private data class Case(val nudge: Nudge, val numbers: Set<String>)

    private fun everyVariant(): List<Case> {
        val out = ArrayList<Case>()
        val doubleOffset = (0..60).first { DayClock.isDoubleDay(day(it)) }
        val plainOffset = plainOffset()
        val doubleNumbers = setOf("7", Thresholds.DOUBLE_DAY.toString().replace('.', ','))
        for (n in listOf(1, 2, 6, 17)) {
            // plain, with a streak, on both parities of day
            for (o in 0..13) {
                val streak = 5 + o
                val i = input(facts = due(n), board = board(streak = streak, atRisk = false))
                for (p in next(t(o, 9), i).filter { it.kind == NudgeKind.APPOINTMENT }) {
                    val numbers = if (DayClock.isDoubleDay(DayClock.dayOf(p.at, utc))) doubleNumbers else setOf(n.toString(), streak.toString())
                    out += Case(p, numbers)
                }
            }
        }
        out += Case(next(t(doubleOffset, 9), input(board = board(atRisk = false))).first { it.kind == NudgeKind.APPOINTMENT && it.at.let { a -> DayClock.isDoubleDay(DayClock.dayOf(a, utc)) } }, doubleNumbers)
        for ((points, streak, rests) in listOf(Triple(10, 6, 0), Triple(23, 3, 0), Triple(0, 12, 2), Triple(11, 4, 1))) {
            val b = board(todayPoints = points, goalPoints = 24, streak = streak, rests = rests)
            val s = next(t(plainOffset, 10), input(board = b)).single { it.kind == NudgeKind.STREAK_IN_DANGER }
            out += Case(s, setOf(streak.toString(), (24 - points).toString()))
        }
        for (n in listOf(1, 2, 5)) {
            val f = next(t(plainOffset, 10), input(facts = fadingFacts(n), board = board(streak = 0, atRisk = false))).first { it.kind == NudgeKind.FADING }
            out += Case(f, setOf(n.toString()))
        }
        for (level in listOf(0, 3, 11)) {
            val b = board(level = level, toNext = 1, streak = 0, atRisk = false)
            val a = next(t(plainOffset, 10), input(facts = due(2, FactLevel.TRIED), board = b)).first { it.at == t(plainOffset, 18) }
            assertEquals(NudgeKind.ALMOST_THERE, a.kind)
            out += Case(a, setOf((level + 1).toString()))
        }
        for (away in listOf(3, 14)) {
            val i = input(history = NudgeHistory(lastOpenAt = t(plainOffset - away, 19)), board = board(streak = 0, atRisk = false))
            out += Case(next(t(plainOffset, 10), i).single { it.at == t(plainOffset, 18) }, emptySet())
        }
        return out
    }

    @Test
    fun everyTextIsFrenchSoberAndFreeOfExclamationAndFlattery() {
        val cases = everyVariant()
        assertTrue(cases.size > 40)
        for (c in cases) {
            val text = c.nudge.text
            assertFalse(text, text.contains('!'))
            assertFalse(text, text.contains("manquez", ignoreCase = true))
            assertFalse(text, text.contains("perdre", ignoreCase = true) || text.contains("dernière chance", ignoreCase = true))
            assertFalse(text, text.contains("  "))
            assertEquals("Des idées à raviver", c.nudge.lockScreenText)
            assertTrue(text, text.endsWith(".") || text.endsWith("$nbsp?"))
            // a no-break space, never a plain one, before : ; ? ! and between a number and its unit
            assertFalse(text, Regex(" [:;?!]").containsMatchIn(text))
            assertFalse(text, Regex("[0-9] (jours?|points?|idées?)").containsMatchIn(text))
        }
    }

    @Test
    fun noDigitInAnyTextThatIsNotInTheDataThatProducedIt() {
        for (c in everyVariant()) {
            val shown = Regex("[0-9]+(,[0-9]+)?").findAll(c.nudge.text).map { it.value }.toSet()
            assertTrue("${c.nudge.text} shows $shown, data gave ${c.numbers}", shown.all { it in c.numbers })
        }
    }

    @Test
    fun everyKindOfTextIsReachedByTheVariants() {
        val texts = everyVariant().map { it.nudge.text }
        assertTrue(texts.any { Regex("^\\d+${nbsp}idées à raviver, quand vous voulez\\.$").matches(it) })
        assertTrue(texts.any { it.contains("Série$nbsp: ") })
        assertTrue(texts.any { it.startsWith("Aujourd'hui, les rappels à 7${nbsp}jours et plus comptent x1,5.") })
        assertTrue(texts.any { it.startsWith("Série de ") && it.contains("garder") })
        assertTrue(texts.any { it.startsWith("Série de ") && it.contains("prolonger") })
        assertTrue(texts.any { it.contains("risque de s'effacer") })
        assertTrue(texts.any { it.contains("risquent de s'effacer") })
        assertTrue(texts.any { it.startsWith("Une idée de plus pour passer au niveau") })
        assertTrue(texts.any { it.startsWith("Vos idées vous attendent") })
        assertTrue(texts.any { it.startsWith("Vos idées sont toujours là") })
    }

    @Test
    fun theCountsShownAreTheCountsOfTheData() {
        val o = plainOffset()
        for (n in listOf(1, 3, 9, 25)) {
            val shown = next(t(o, 9), input(facts = due(n), board = board(streak = 0, atRisk = false))).first { it.at == t(o, 18) }.text
            val count = if (shown.startsWith("Une idée")) 1 else Regex("^(\\d+)").find(shown)!!.groupValues[1].toInt()
            assertEquals(n, count)
        }
        for (missing in listOf(1, 9, 24)) {
            val s = next(t(o, 9), input(board = board(todayPoints = 24 - missing))).single { it.kind == NudgeKind.STREAK_IN_DANGER }.text
            assertTrue(s, s.contains("encore $missing${nbsp}point"))
        }
        for (streak in listOf(3, 10, 100)) {
            val s = next(t(o, 9), input(board = board(streak = streak))).single { it.kind == NudgeKind.STREAK_IN_DANGER }.text
            assertTrue(s, s.startsWith("Série de $streak${nbsp}jours"))
        }
    }

    @Test
    fun theSeriesTextOfTheAppointmentIsOnlyWrittenWhenTheRunHolds() {
        // tomorrow's "Série : 5 jours" is not promised while today's goal is unmet and the run is at risk
        val o = (0..40).first { Math.floorMod(day(it + 1), 2L) == 1L && !DayClock.isDoubleDay(day(it + 1)) }
        val atRisk = next(t(o, 9), input(board = board(streak = 5, atRisk = true))).first { it.at == t(o + 1, 18) }
        assertFalse(atRisk.text, atRisk.text.contains("Série"))
        val safe = next(t(o, 9), input(board = board(streak = 5, atRisk = false))).first { it.at == t(o + 1, 18) }
        assertTrue(safe.text, safe.text.contains("Série$nbsp: 5${nbsp}jours"))
        val one = next(t(o, 9), input(board = board(streak = 1, atRisk = false))).first { it.at == t(o + 1, 18) }
        assertTrue(one.text, one.text.contains("Série$nbsp: 1${nbsp}jour."))
    }

    @Test
    fun theChannelsAreTheTwoOfTheSettingsAndOnlyTheStreakUsesTheSecond() {
        val o = plainOffset()
        val plan = next(t(o, 9), input(facts = due(3) + fadingFacts(1)))
        for (n in plan) {
            assertEquals(if (n.kind == NudgeKind.STREAK_IN_DANGER) "Série en danger" else "Rendez-vous", n.channel.label)
            assertEquals(n.kind == NudgeKind.STREAK_IN_DANGER, n.urgent)
        }
        assertEquals(2, NudgeChannel.values().map { it.id }.toSet().size)
    }

    @Test
    fun theResultIsSortedAndInTheFutureAndPlanningTwiceGivesTheSame() {
        val o = plainOffset()
        val now = t(o, 9)
        val a = next(now, input(facts = due(3) + fadingFacts(1)))
        assertEquals(a, next(now, input(facts = due(3) + fadingFacts(1))))
        assertEquals(a.sortedBy { it.at }, a)
        assertTrue(a.all { it.at >= now })
    }

    // ---- levels, counters and boundaries ----

    private val plainBoard get() = board(streak = 0, atRisk = false)

    /** A due idea whose schedule started [gapDays] days before it fell due at 18:00 of day [o] (the real shape of a state). */
    private fun dueAfter(o: Int, gapDays: Int, level: FactLevel, step: Int) =
        fact(1, t(o, 18), level, step = step, r = 0.9f).copy(lastRetrievalAt = t(o, 18) - (io.github.benidrissa.lectio.model.ReviewScheduler.intervalDays(step).toLong() * 86_400_000L))
            .also { assertTrue(gapDays >= 0) }

    @Test
    fun almostThereIsNeverPromisedForALevelThatNeedsAGapAFormAndAJudge() {
        val o = plainOffset()
        val b = board(level = 3, toNext = 5, streak = 0, atRisk = false)
        // The levels above RECALLED are earned only by an answer that the person did not grade, in a form that does not give
        // the answer away, after a real gap. The planner cannot know the form the feed will choose nor who will grade: whatever
        // the gap and the mode, it promises none of them.
        val cases =
            listOf(
                dueAfter(o, 1, FactLevel.RECALLED, step = 0),
                dueAfter(o, 7, FactLevel.RECALLED, step = 1),
                dueAfter(o, 7, FactLevel.RETAINED_7, step = 1),
                dueAfter(o, 30, FactLevel.RETAINED_7, step = 2),
                dueAfter(o, 100, FactLevel.ANCHORED_30, step = 4),
            )
        for (fact in cases) {
            for (mode in io.github.benidrissa.lectio.model.JudgeMode.values()) {
                val plan = next(t(o, 10), input(prefs = EngagementPrefs(judgeMode = mode), facts = listOf(fact), board = b))
                assertNotEquals("$fact in $mode", NudgeKind.ALMOST_THERE, plan.single { it.at == t(o, 18) }.kind)
            }
        }
        // The step up to RECALLED is the one every form and every judge allows: it is promised in the self-graded mode too.
        val tried = due(1, FactLevel.TRIED)
        val one = board(level = 3, toNext = 1, streak = 0, atRisk = false)
        for (mode in io.github.benidrissa.lectio.model.JudgeMode.values()) {
            val plan = next(t(o, 10), input(prefs = EngagementPrefs(judgeMode = mode), facts = tried, board = one))
            assertEquals(mode.toString(), NudgeKind.ALMOST_THERE, plan.single { it.at == t(o, 18) }.kind)
        }
    }

    @Test
    fun theCounterOfThePreferencesAloneCountsAReminderShownToday() {
        val o = plainOffset()
        // the app wrote lastNudgeDay but the records are missing: one reminder is known, so at most one more
        val prefs = EngagementPrefs(lastNudgeDay = day(o))
        val plan = next(t(o, 10), input(prefs = prefs, facts = due(3) + fadingFacts(1)))
        assertTrue(plan.count { DayClock.dayOf(it.at, utc) == day(o) } <= 1)
        // in the mode one a day it is none
        val daily = EngagementPrefs(lastNudgeDay = day(o), nudges = NudgeMode.DAILY)
        assertTrue(next(t(o, 10), input(prefs = daily)).none { DayClock.dayOf(it.at, utc) == day(o) })
        val planned = next(t(o, 10), input(board = plainBoard)).first { it.kind == NudgeKind.APPOINTMENT }
        assertNotNull(NudgePlanner.recheck(planned, planned.at, input(board = plainBoard)))
        assertNull(NudgePlanner.recheck(planned, planned.at, input(prefs = daily, board = plainBoard)))
    }

    @Test
    fun theStreakWindowEndsAtTheMillisecond() {
        val o = plainOffset()
        val planned = next(t(o, 10), input()).single { it.kind == NudgeKind.STREAK_IN_DANGER }
        assertNotNull(NudgePlanner.recheck(planned, t(o, 21, 30, 0), input()))
        assertNull(NudgePlanner.recheck(planned, t(o, 21, 30, 0) + 1, input()))
    }

    @Test
    fun noReminderIsEverShownOutsideTheRulesOverASweepOfStates() {
        // For many states: every planned reminder is outside quiet hours, within the cap of the day, and shown again by the
        // recheck at its own moment; and a recheck made in the middle of the night, or after a pause, or with none chosen, is silent.
        val o = plainOffset()
        val zones = listOf(utc, paris, ZoneId.of("Asia/Tokyo"), ZoneId.of("America/St_Johns"))
        for (zone in zones) for (hour in listOf(0, 3, 7, 8, 12, 18, 21, 22, 23)) for (mode in listOf(NudgeMode.DAILY, NudgeMode.DAILY_AND_STREAK))
            for (ignored in listOf(0, 3)) for (quiet in listOf(22 to 8, 21 to 9, 19 to 10)) for (nowHour in listOf(0, 2, 5, 9, 13, 17, 19, 20, 21, 23)) {
                val prefs = EngagementPrefs(nudges = mode, ignoredNudges = ignored, quietStartHour = quiet.first, quietEndHour = quiet.second)
                val now = t(o, nowHour, 15, zone = zone)
                val i = input(prefs = prefs, hour = hour, zone = zone, facts = due(4) + fadingFacts(2))
                val plan = NudgePlanner.next(now, i)
                val q = QuietHours.clamped(quiet.first, quiet.second)
                val perDay = plan.groupBy { DayClock.dayOf(it.at, zone) }
                for ((_, ofDay) in perDay) {
                    val cap = if (mode == NudgeMode.DAILY || ignored >= 3) 1 else 2
                    assertTrue("cap $zone $hour $mode $ignored $quiet $nowHour", ofDay.size <= cap)
                    if (ofDay.size == 2) assertTrue(ofDay[1].at - ofDay[0].at >= 120 * 60_000L)
                }
                if (ignored >= 3) {
                    val days = perDay.keys.sorted()
                    for (k in 1 until days.size) assertTrue("every other day", days[k] - days[k - 1] >= 2)
                }
                for (n in plan) {
                    assertFalse("quiet $zone $hour $quiet $nowHour ${n.kind} at ${n.at}", q.isQuiet(n.at, zone))
                    assertTrue(n.at >= now)
                    assertFalse(n.text.contains('!'))
                    if (mode == NudgeMode.DAILY) assertTrue(n.kind != NudgeKind.STREAK_IN_DANGER)
                    // the second use agrees with the first when nothing changed
                    assertNotNull("recheck $zone $hour $mode $ignored $quiet $nowHour ${n.kind}", NudgePlanner.recheck(n, n.at, i))
                    // and is silent when something that forbids it holds
                    assertNull(NudgePlanner.recheck(n, n.at, i.copy(prefs = prefs.copy(nudges = NudgeMode.NONE))))
                    assertNull(NudgePlanner.recheck(n, n.at, i.copy(prefs = prefs.copy(pausedFrom = n.at - 86_400_000L, pausedUntil = n.at + 3_600_000L))))
                    assertNull(NudgePlanner.recheck(n, n.at, i.copy(board = board(goalReached = true, todayPoints = 24))))
                    assertNull(NudgePlanner.recheck(n, n.at, i.copy(remindersEnabled = false)))
                    assertNull(NudgePlanner.recheck(n, n.at, i.copy(facts = emptyList())))
                }
            }
    }

    @Test
    fun anExactBoundaryOfQuietHoursIsDecidedTheSameWayForPlanningAndForTheRecheck() {
        val o = plainOffset()
        val planned = next(t(o, 1), input(hour = 8, board = plainBoard)).first { it.kind == NudgeKind.APPOINTMENT }
        assertEquals(t(o, 8), planned.at)
        assertNull(NudgePlanner.recheck(planned.copy(at = t(o, 8) - 1), t(o, 8) - 1, input(board = plainBoard)))
        assertNotNull(NudgePlanner.recheck(planned, t(o, 8), input(board = plainBoard)))
        // 22:00 sharp is quiet, 21:59:59.999 is not
        val evening = planned.copy(kind = NudgeKind.FADING, at = t(o, 22) - 1)
        assertNotNull(NudgePlanner.recheck(evening, t(o, 22) - 1, input(facts = fadingFacts(1), board = plainBoard)))
        assertNull(NudgePlanner.recheck(evening.copy(at = t(o, 22)), t(o, 22), input(facts = fadingFacts(1), board = plainBoard)))
    }
}
