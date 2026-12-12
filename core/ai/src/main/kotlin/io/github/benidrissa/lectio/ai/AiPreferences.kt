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

    /**
     * When the person last gave the cloud key or removed it, in milliseconds since 1970; 0 when that is not known (a key given
     * before the app kept this date). It is what tells, between two devices, which of them heard the person last.
     */
    fun cloudKeyAt(): Long = preferences.getLong(CLOUD_KEY_AT, 0L).coerceAtLeast(0L)

    /** True when the person removed the key on purpose: no key and no such mark means it was never given, or was lost. */
    fun cloudKeyRemoved(): Boolean = preferences.getBoolean(CLOUD_KEY_REMOVED, false)

    fun setCloudKeyMark(at: Long, removed: Boolean) {
        preferences.edit().putLong(CLOUD_KEY_AT, at.coerceAtLeast(0L)).putBoolean(CLOUD_KEY_REMOVED, removed).commit()
    }

    companion object {
        const val FILE = "lectio_ai"
        private const val PREFERENCE = "preference"
        private const val CLOUD_CONSENT = "cloud_consent"
        private const val CLOUD_KEY_AT = "cloud_key_at"
        private const val CLOUD_KEY_REMOVED = "cloud_key_removed"

        fun open(context: Context): AiPreferences = AiPreferences(context.getSharedPreferences(FILE, Context.MODE_PRIVATE))
    }
}
