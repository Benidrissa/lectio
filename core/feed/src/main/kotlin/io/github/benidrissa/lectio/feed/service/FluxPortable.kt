package io.github.benidrissa.lectio.feed.service

import io.github.benidrissa.lectio.model.DailyGoal
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.JudgeMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * What of the game's small state is the person's own and follows them from device to device: their daily goal, who judges their
 * answers, the sober display, their pause, the reset of the game, the first day they used it, the ideas they marked as useless,
 * how many ideas there were to draw from on each day, and the quests of the day. The log of answers is carried apart (see
 * `FluxJournal` in `:core:engagement`); what belongs to one device stays on it (Flux on or off, its reminders, its sounds).
 *
 * Pure: it reads and writes the texts of the key-value table and decides between two devices, in such a way that both end with
 * the same thing whichever of them decides first.
 */
object FluxPortable {
    /** The keys of the key-value table this state is kept under. */
    const val PREFS: String = QuestBoardReader.PREFS
    const val USELESS: String = FeedKv.USELESS
    const val QUESTS: String = QuestBoardReader.QUESTS

    /** When the person last changed each choice that follows them: `{"goal": millis, ...}`, written by the service. */
    const val PREFS_AT: String = "prefs_at"

    /** One choice of the person, and when they made it (0: not known, it was made before choices were dated). */
    data class Choice(val value: String, val at: Long = 0)

    data class State(
        val goal: Choice = Choice(DEFAULT.goal.name),
        val judge: Choice = Choice(DEFAULT.judgeMode.name),
        val sober: Choice = Choice(DEFAULT.sober.toString()),
        /** The pause as "from:until", both in milliseconds: one choice, made at one moment. */
        val pause: Choice = Choice(NO_PAUSE),
        val resetAt: Long = 0,
        val firstUseDay: Long = 0,
        val useless: Set<String> = emptySet(),
        /** How many ideas there were to draw from on each local day. */
        val days: Map<Long, Int> = emptyMap(),
        /** The quests of one day, as the reader of quests writes them; null when none were chosen. */
        val quests: String? = null,
    ) {
        /** True when nothing was ever chosen or done: there is nothing to carry. */
        val isEmpty: Boolean get() = this == State()
    }

    /**
     * The dates of the choices after the person changed their preferences from [before] to [after] at [now], given the dates
     * kept until then ([dates], the text under [PREFS_AT]); null when no choice that follows the person changed.
     */
    fun dated(dates: String?, before: EngagementPrefs, after: EngagementPrefs, now: Long): String? {
        val known = datesOf(dates).toMutableMap()
        var changed = false
        fun note(name: String, was: Any, becomes: Any) {
            if (was != becomes) {
                known[name] = now
                changed = true
            }
        }
        note(GOAL, before.goal, after.goal)
        note(JUDGE, before.judgeMode, after.judgeMode)
        note(SOBER, before.sober, after.sober)
        note(PAUSE, pauseOf(before), pauseOf(after))
        return if (changed) JsonObject(known.mapValues { JsonPrimitive(it.value) }).toString() else null
    }

    /**
     * The state as the table holds it. A date later than [horizon] was not written by a clock that was right: it is read as
     * "not known", so that it cannot win over every later choice for ever.
     */
    fun read(prefs: String?, dates: String?, useless: String?, quests: String?, days: Map<Long, Int>, horizon: Long): State {
        val current = PrefsJson.decode(prefs)
        val at = datesOf(dates).mapValues { if (it.value in 1..horizon) it.value else 0L }
        val lastDay = lastDay(horizon)
        return State(
            goal = Choice(current.goal.name, at[GOAL] ?: 0),
            judge = Choice(current.judgeMode.name, at[JUDGE] ?: 0),
            sober = Choice(current.sober.toString(), at[SOBER] ?: 0),
            pause = Choice(pauseOf(current), at[PAUSE] ?: 0),
            resetAt = current.resetAt.takeIf { it in 1..horizon } ?: 0,
            firstUseDay = current.firstUseDay.takeIf { it in FIRST_DAY..lastDay } ?: 0,
            useless = idsOf(useless),
            days = days.filter { it.key in FIRST_DAY..lastDay && it.value in 1..MAX_SUPPLY },
            quests = quests?.takeIf { questDay(it, lastDay) != null },
        )
    }

    /**
     * Of two states, the one both devices end with: each choice as it was made last (of two that are not dated, the one that is
     * not the default, which nobody chose); a reset made on one device holds on both; the first day of use is the earlier one;
     * an idea marked useless on one is useless on both; the quests are those of the later day.
     *
     * Of two counts of what there was to draw from on a day, the smaller stays: the goal of a day is never above what there
     * was to retrieve, so the smaller count is the one that cannot turn a day one device counted as reached into a missed one.
     * What the person did on another device never breaks their run of days.
     */
    fun join(a: State, b: State): State =
        State(
            goal = later(a.goal, b.goal, DEFAULT.goal.name),
            judge = later(a.judge, b.judge, DEFAULT.judgeMode.name),
            sober = later(a.sober, b.sober, DEFAULT.sober.toString()),
            pause = later(a.pause, b.pause, NO_PAUSE),
            resetAt = maxOf(a.resetAt, b.resetAt),
            firstUseDay = listOf(a.firstUseDay, b.firstUseDay).filter { it > 0 }.minOrNull() ?: 0,
            useless = a.useless + b.useless,
            days = (a.days.keys + b.days.keys).associateWith { listOfNotNull(a.days[it], b.days[it]).min() },
            // Chosen on two devices on the same day before they met: both keep the same ones, which for one of them are not
            // those it showed until then. Their progress is counted from the log either way.
            quests = listOfNotNull(a.quests, b.quests).maxWithOrNull(compareBy<String>({ questDay(it, MAX_DAY) ?: -1 }).thenByDescending { it }),
        )

    private fun later(a: Choice, b: Choice, default: String): Choice =
        maxOf(a, b, compareBy<Choice>({ it.at }, { if (it.value == default) 0 else 1 }, { it.value }))

    /** The preferences with what follows the person taken from [state]; everything else of [prefs] stays as it is. */
    fun prefsWith(prefs: String?, state: State): String {
        val current = PrefsJson.decode(prefs)
        val (from, until) = pauseIn(state.pause.value) ?: (0L to 0L)
        return PrefsJson.encode(
            current.copy(
                goal = DailyGoal.entries.firstOrNull { it.name == state.goal.value } ?: current.goal,
                judgeMode = JudgeMode.entries.firstOrNull { it.name == state.judge.value } ?: current.judgeMode,
                sober = state.sober.value.toBooleanStrictOrNull() ?: current.sober,
                pausedFrom = from,
                pausedUntil = until,
                resetAt = state.resetAt,
                firstUseDay = state.firstUseDay,
            ),
        )
    }

    fun datesWith(state: State): String =
        JsonObject(
            mapOf(GOAL to state.goal.at, JUDGE to state.judge.at, SOBER to state.sober.at, PAUSE to state.pause.at)
                .filterValues { it > 0 }
                .mapValues { JsonPrimitive(it.value) },
        ).toString()

    fun uselessWith(state: State): String = JsonArray(state.useless.sorted().map { JsonPrimitive(it) }).toString()

    /** The state as it travels: one JSON object, the same text on two devices that hold the same thing. */
    fun encode(state: State): String =
        JsonObject(
            buildMap {
                put("v", JsonPrimitive(1))
                put(GOAL, choice(state.goal))
                put(JUDGE, choice(state.judge))
                put(SOBER, choice(state.sober))
                put(PAUSE, choice(state.pause))
                put("resetAt", JsonPrimitive(state.resetAt))
                put("firstUseDay", JsonPrimitive(state.firstUseDay))
                put("useless", JsonArray(state.useless.sorted().map { JsonPrimitive(it) }))
                put("days", JsonObject(state.days.toSortedMap().entries.associate { it.key.toString() to JsonPrimitive(it.value) }))
                state.quests?.let { put("quests", JsonPrimitive(it)) }
            },
        ).toString()

    /**
     * What another device says, or null when [text] is not a state. What does not make sense in it is left out alone: a choice
     * this version does not know counts as never made, a date still to come as not known.
     */
    fun decode(text: String, horizon: Long): State? {
        val root =
            try {
                Json.parseToJsonElement(text) as? JsonObject
            } catch (e: Exception) {
                null
            } ?: return null
        fun choice(name: String, default: String, valid: (String) -> Boolean): Choice {
            val entry = root[name] as? JsonObject ?: return Choice(default)
            val value = (entry["v"] as? JsonPrimitive)?.contentOrNull?.takeIf(valid) ?: return Choice(default)
            val at = (entry["at"] as? JsonPrimitive)?.longOrNull ?: 0
            return Choice(value, if (at in 1..horizon) at else 0)
        }
        // A day still to come was not lived yet: it would stand in the run of days, and its quests would win over every day's.
        val lastDay = lastDay(horizon)
        val days =
            (root["days"] as? JsonObject).orEmpty().entries.asSequence()
                .take(MAX_DAYS)
                .mapNotNull { (day, items) -> day.toLongOrNull()?.let { number -> (items as? JsonPrimitive)?.intOrNull?.let { number to it } } }
                .filter { it.first in FIRST_DAY..lastDay && it.second in 1..MAX_SUPPLY }
                .toMap()
        return State(
            goal = choice(GOAL, DEFAULT.goal.name) { name -> DailyGoal.entries.any { it.name == name } },
            judge = choice(JUDGE, DEFAULT.judgeMode.name) { name -> JudgeMode.entries.any { it.name == name } },
            sober = choice(SOBER, DEFAULT.sober.toString()) { it == "true" || it == "false" },
            pause = choice(PAUSE, NO_PAUSE) { pauseIn(it) != null },
            resetAt = (root["resetAt"] as? JsonPrimitive)?.longOrNull?.takeIf { it in 1..horizon } ?: 0,
            firstUseDay = (root["firstUseDay"] as? JsonPrimitive)?.longOrNull?.takeIf { it in FIRST_DAY..lastDay } ?: 0,
            useless = idsOf((root["useless"] as? JsonArray)?.toString()),
            days = days,
            quests = (root["quests"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.length <= MAX_QUESTS_TEXT && questDay(it, lastDay) != null },
        )
    }

    private fun choice(choice: Choice): JsonObject = JsonObject(mapOf("v" to JsonPrimitive(choice.value), "at" to JsonPrimitive(choice.at)))

    // Kept inside what [pauseIn] reads back: a state this device writes is always one another device can read.
    private fun pauseOf(prefs: EngagementPrefs): String =
        if (prefs.pausedUntil <= 0 && prefs.pausedFrom <= 0) NO_PAUSE else "${prefs.pausedFrom.coerceIn(0, MAX_MOMENT)}:${prefs.pausedUntil.coerceIn(0, MAX_MOMENT)}"

    /** The two moments of a pause written as "from:until"; null when the text is not one. */
    private fun pauseIn(text: String): Pair<Long, Long>? {
        val parts = text.split(':')
        if (parts.size != 2) return null
        val from = parts[0].toLongOrNull() ?: return null
        val until = parts[1].toLongOrNull() ?: return null
        return if (from in 0..MAX_MOMENT && until in 0..MAX_MOMENT) from to until else null
    }

    private fun datesOf(text: String?): Map<String, Long> {
        val saved =
            try {
                text?.let { Json.parseToJsonElement(it) } as? JsonObject
            } catch (e: Exception) {
                null
            } ?: return emptyMap()
        return saved.entries.mapNotNull { (name, value) -> (value as? JsonPrimitive)?.longOrNull?.let { name to it } }.toMap()
    }

    private fun idsOf(text: String?): Set<String> {
        val saved =
            try {
                text?.let { Json.parseToJsonElement(it) } as? JsonArray
            } catch (e: Exception) {
                null
            } ?: return emptySet()
        return saved.asSequence()
            .mapNotNull { (it as? JsonPrimitive)?.takeIf { id -> id.isString }?.content }
            .filter { it.isNotBlank() && it.length <= MAX_ID }
            .take(MAX_USELESS)
            .toSet()
    }

    /** The local day that holds [horizon], and the one after: no day later than that has begun anywhere. */
    private fun lastDay(horizon: Long): Long = horizon / DAY_MS + 1

    /** The day the quests of [text] were chosen for; null when the text does not hold the quests of a day up to [lastDay]. */
    private fun questDay(text: String, lastDay: Long): Long? {
        val day =
            try {
                ((Json.parseToJsonElement(text) as? JsonObject)?.get("day") as? JsonPrimitive)?.longOrNull
            } catch (e: Exception) {
                null
            } ?: return null
        return day.takeIf { it in FIRST_DAY..lastDay && QuestBoardReader.decode(text, it).isNotEmpty() }
    }

    private val DEFAULT = EngagementPrefs()
    private const val NO_PAUSE = "0:0"
    private const val GOAL = "goal"
    private const val JUDGE = "judge"
    private const val SOBER = "sober"
    private const val PAUSE = "pause"
    private const val MAX_SUPPLY = 1_000_000
    private const val MAX_DAYS = 40_000
    private const val MAX_DAY = 1_000_000L
    private const val DAY_MS = 24L * 60 * 60 * 1000

    /** 1 January 2020, as a day number: the game did not exist before. */
    private const val FIRST_DAY = 18_262L
    private const val MAX_USELESS = 20_000
    private const val MAX_ID = 200
    private const val MAX_QUESTS_TEXT = 4_000

    /** Far enough for any pause, and a number every device reads the same. */
    private const val MAX_MOMENT = 100_000_000_000_000L
}
