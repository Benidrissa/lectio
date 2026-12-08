package io.github.benidrissa.lectio.feed.service

import io.github.benidrissa.lectio.model.DailyGoal
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.JudgeMode
import io.github.benidrissa.lectio.model.NudgeMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * The preferences as one JSON object in a string, written by hand (the serialization plugin is not applied here).
 * Decoding never throws: an unknown key is ignored, a missing key, a value of the wrong type, an unknown enum name or a text
 * that is not a JSON object takes the default of [EngagementPrefs].
 */
internal object PrefsJson {
    fun encode(prefs: EngagementPrefs): String =
        JsonObject(
            mapOf(
                "enabled" to JsonPrimitive(prefs.enabled),
                "goal" to JsonPrimitive(prefs.goal.name),
                "quietStartHour" to JsonPrimitive(prefs.quietStartHour),
                "quietEndHour" to JsonPrimitive(prefs.quietEndHour),
                "nudges" to JsonPrimitive(prefs.nudges.name),
                "haptics" to JsonPrimitive(prefs.haptics),
                "sound" to JsonPrimitive(prefs.sound),
                "dictationEnabled" to JsonPrimitive(prefs.dictationEnabled),
                "sober" to JsonPrimitive(prefs.sober),
                "judgeMode" to JsonPrimitive(prefs.judgeMode.name),
                "pausedUntil" to JsonPrimitive(prefs.pausedUntil),
                "firstUseDay" to JsonPrimitive(prefs.firstUseDay),
                "appointmentAt" to JsonPrimitive(prefs.appointmentAt),
                "ignoredNudges" to JsonPrimitive(prefs.ignoredNudges),
                "lastNudgeDay" to JsonPrimitive(prefs.lastNudgeDay),
                "resetAt" to JsonPrimitive(prefs.resetAt),
                "pausedFrom" to JsonPrimitive(prefs.pausedFrom),
            ),
        ).toString()

    fun decode(text: String?): EngagementPrefs {
        val default = EngagementPrefs()
        val obj =
            try {
                text?.let { Json.parseToJsonElement(it) } as? JsonObject
            } catch (e: Exception) {
                null
            } ?: return default
        return EngagementPrefs(
            enabled = obj.bool("enabled") ?: default.enabled,
            goal = obj.enum<DailyGoal>("goal") ?: default.goal,
            quietStartHour = obj.int("quietStartHour")?.coerceIn(0, 23) ?: default.quietStartHour,
            quietEndHour = obj.int("quietEndHour")?.coerceIn(0, 23) ?: default.quietEndHour,
            nudges = obj.enum<NudgeMode>("nudges") ?: default.nudges,
            haptics = obj.bool("haptics") ?: default.haptics,
            sound = obj.bool("sound") ?: default.sound,
            dictationEnabled = obj.bool("dictationEnabled") ?: default.dictationEnabled,
            sober = obj.bool("sober") ?: default.sober,
            judgeMode = obj.enum<JudgeMode>("judgeMode") ?: default.judgeMode,
            pausedUntil = obj.long("pausedUntil") ?: default.pausedUntil,
            firstUseDay = obj.long("firstUseDay") ?: default.firstUseDay,
            appointmentAt = obj.long("appointmentAt") ?: default.appointmentAt,
            ignoredNudges = obj.int("ignoredNudges") ?: default.ignoredNudges,
            lastNudgeDay = obj.long("lastNudgeDay") ?: default.lastNudgeDay,
            resetAt = obj.long("resetAt") ?: default.resetAt,
            pausedFrom = obj.long("pausedFrom") ?: default.pausedFrom,
        )
    }

    /** The primitive under [key] when it is not a string (numbers and booleans), else null. */
    private fun JsonObject.plain(key: String): JsonPrimitive? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }

    private fun JsonObject.bool(key: String): Boolean? = plain(key)?.booleanOrNull

    private fun JsonObject.int(key: String): Int? = plain(key)?.intOrNull

    private fun JsonObject.long(key: String): Long? = plain(key)?.longOrNull

    private inline fun <reified E : Enum<E>> JsonObject.enum(key: String): E? {
        val primitive = (this[key] as? JsonPrimitive)?.takeIf { it.isString } ?: return null
        return enumValues<E>().firstOrNull { it.name == primitive.content }
    }
}
