package io.github.benidrissa.lectio.speech.voices

import android.content.Context

/** The real-time factor measured for each voice on this phone, kept between launches. */
internal interface BenchmarkStore {
    fun all(): Map<String, Float>

    fun put(voiceId: String, realTimeFactor: Float)

    fun remove(voiceId: String)
}

internal class PreferencesBenchmarkStore(context: Context) : BenchmarkStore {
    private val prefs = context.applicationContext.getSharedPreferences("lectio_speech", Context.MODE_PRIVATE)

    override fun all(): Map<String, Float> =
        prefs.all.mapNotNull { (key, value) -> if (key.startsWith(PREFIX) && value is Float) key.removePrefix(PREFIX) to value else null }.toMap()

    override fun put(voiceId: String, realTimeFactor: Float) {
        prefs.edit().putFloat(PREFIX + voiceId, realTimeFactor).apply()
    }

    override fun remove(voiceId: String) {
        prefs.edit().remove(PREFIX + voiceId).apply()
    }

    private companion object {
        const val PREFIX = "rtf."
    }
}
