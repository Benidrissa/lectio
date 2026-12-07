package io.github.benidrissa.lectio.ai

import android.content.Context
import android.content.SharedPreferences
import io.github.benidrissa.lectio.model.AiPreference

/** The person's choices for this module, in a private preferences file of its own. */
internal class AiPreferences(private val preferences: SharedPreferences) {
    fun preference(): AiPreference =
        preferences.getString(PREFERENCE, null)
            ?.let { name -> AiPreference.entries.firstOrNull { it.name == name } }
            ?: AiPreference.AUTO

    fun setPreference(value: AiPreference) {
        preferences.edit().putString(PREFERENCE, value.name).commit()
    }

    /** False until the person has said yes, explicitly. */
    fun cloudConsent(): Boolean = preferences.getBoolean(CLOUD_CONSENT, false)

    fun setCloudConsent(value: Boolean) {
        preferences.edit().putBoolean(CLOUD_CONSENT, value).commit()
    }

    companion object {
        const val FILE = "lectio_ai"
        private const val PREFERENCE = "preference"
        private const val CLOUD_CONSENT = "cloud_consent"

        fun open(context: Context): AiPreferences = AiPreferences(context.getSharedPreferences(FILE, Context.MODE_PRIVATE))
    }
}
