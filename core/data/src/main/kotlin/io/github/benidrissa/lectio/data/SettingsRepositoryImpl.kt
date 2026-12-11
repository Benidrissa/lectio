package io.github.benidrissa.lectio.data

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.benidrissa.lectio.data.sync.portable
import io.github.benidrissa.lectio.data.sync.withDeviceOf
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.TranslationSettings
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.File
import java.io.IOException

/**
 * The preferences: one [AppSettings] value, as JSON in a single DataStore key. JSON rather than one key per field so that a new
 * setting needs no migration, and so that a damaged or too-new value reads as defaults instead of failing.
 */
internal class SettingsRepositoryImpl(val store: DataStore<Preferences>) : SettingsRepository {
    override val settings: Flow<AppSettings> =
        store.data
            .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
            .map { decodeSettings(it[KEY]) }
            .distinctUntilChanged()

    override suspend fun current(): AppSettings = settings.first()

    /** Atomic: [transform] sees the stored value and its result is stored before the next update starts. */
    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        try {
            store.edit { preferences -> preferences[KEY] = encodeSettings(transform(decodeSettings(preferences[KEY])).sanitized()) }
        } catch (_: IOException) {
            // The disk refused the write: the value stays as it was, and so does what the screens show.
        }
    }

    /**
     * Takes the settings of a backup, but only when this phone's own are still the defaults (a phone that is being set up), and
     * never the voices, which belong to the phone's own engines and downloaded models. The one-time confirmation that the passages
     * read may be sent to the cloud for translation is given on each phone: a backup never brings it (the key and the agreement are
     * not in a backup either), and so is the note on what a search for a cover sends; the search for covers at each import is
     * turned on phone by phone as well. Nor does it bring the layout of the library, which is chosen for the screen of each device; having
     * chosen one is not "having set the phone up".
     */
    suspend fun applyBackup(imported: AppSettings) {
        try {
            store.edit { preferences ->
                val local = decodeSettings(preferences[KEY])
                val untouched =
                    local.copy(
                        onboardingDone = false,
                        selectedVoices = emptyMap(),
                        validatedVoices = emptySet(),
                        libraryLayout = AppSettings().libraryLayout,
                    ) == AppSettings()
                if (untouched) {
                    val merged =
                        imported.copy(
                            onboardingDone = local.onboardingDone || imported.onboardingDone,
                            selectedVoices = local.selectedVoices,
                            validatedVoices = local.validatedVoices,
                            hintsSeen = imported.hintsSeen - AppSettings.HINT_TRANSLATION_NOTE - AppSettings.HINT_COVER_SEARCH,
                            // Text leaves a phone by itself only where the person turned that on, on that phone.
                            keySentences = imported.keySentences.copy(auto = false),
                            libraryLayout = local.libraryLayout,
                            // An ISBN leaves a phone by itself only where the person turned that on, on that phone.
                            coverLookup = false,
                        )
                    preferences[KEY] = encodeSettings(merged.sanitized())
                }
            }
        } catch (_: IOException) {
            // see update
        }
    }

    /**
     * Takes the settings the synchronisation worked out, keeping what belongs to this device (see `portable`), and returns what
     * is now stored, without what belongs to this device. Nothing is written, and null is returned, when the settings are no
     * longer [expected]: the person changed one in the meantime.
     */
    suspend fun applySynced(expected: AppSettings, merged: AppSettings): AppSettings? {
        var stored: AppSettings? = null
        try {
            store.edit { preferences ->
                val local = decodeSettings(preferences[KEY])
                if (local.portable() == expected) {
                    val next = merged.withDeviceOf(local).sanitized()
                    preferences[KEY] = encodeSettings(next)
                    stored = next.portable()
                }
            }
        } catch (_: IOException) {
            return null
        }
        return stored
    }

    companion object {
        val KEY = stringPreferencesKey("app_settings_json")
    }
}

/**
 * One DataStore per settings file in the process. A second DataStore on a file that is already open is an error in the library, and
 * the storage may be built more than once for the same files (tests, a restart of the activity's graph): the instances share the
 * store, and the last one to close releases the file, deterministically, so that the same file can be opened again at once.
 */
internal object SettingsStores {
    private class Handle(val scope: CoroutineScope, val store: DataStore<Preferences>) {
        var users = 0
    }

    private val handles = HashMap<String, Handle>()

    @Synchronized
    fun acquire(file: File): DataStore<Preferences> {
        val handle =
            handles.getOrPut(file.absoluteFile.normalize().path) {
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineName("lectio-settings"))
                Handle(
                    scope,
                    PreferenceDataStoreFactory.create(corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }, scope = scope) { file },
                )
            }
        handle.users++
        return handle.store
    }

    suspend fun release(file: File) {
        val handle =
            synchronized(this) {
                val key = file.absoluteFile.normalize().path
                val found = handles[key] ?: return
                found.users--
                if (found.users > 0) return
                handles.remove(key)
                found
            }
        handle.scope.coroutineContext[Job]?.cancelAndJoin()
    }
}

internal fun encodeSettings(settings: AppSettings): String = LectioJson.encodeToString(AppSettings.serializer(), settings)

/** Missing, damaged or unreadable settings are the defaults. */
internal fun decodeSettings(json: String?): AppSettings {
    if (json.isNullOrBlank()) return AppSettings()
    return try {
        LectioJson.decodeFromString(AppSettings.serializer(), json).sanitized()
    } catch (_: Exception) {
        AppSettings()
    }
}

private fun Float.finiteOr(fallback: Float): Float = if (isNaN() || isInfinite()) fallback else this

/** Keeps every value inside the range its screen offers, so that a hand-edited or damaged value cannot break a screen. */
internal fun AppSettings.sanitized(): AppSettings =
    copy(
        reader =
            reader.copy(
                fontScale = reader.fontScale.finiteOr(1f).coerceIn(ReaderSettings.MIN_FONT_SCALE, ReaderSettings.MAX_FONT_SCALE),
                lineSpacing = reader.lineSpacing.finiteOr(1.5f).coerceIn(1.2f, 2f),
            ),
        wordsPerMinute = wordsPerMinute.coerceIn(60, 2000),
        reminderHour = reminderHour.coerceIn(0, 23),
        audioSpeed = audioSpeed.finiteOr(1f).coerceIn(0.8f, 2f),
        lastMinutes = lastMinutes.coerceIn(1, 24 * 60),
        hintsSeen = hintsSeen.filter { it.length in 1..MAX_HINT_NAME }.take(MAX_HINTS).toSet(),
        translation = translation.copy(spendingStepUsd = translation.spendingStepUsd.nearestSpendingStep()),
    )

private const val MAX_HINTS = 32
private const val MAX_HINT_NAME = 64

/** One of [TranslationSettings.SPENDING_STEPS]: the value itself when it is one, else the closest (the lower one on a tie). */
private fun Int.nearestSpendingStep(): Int =
    TranslationSettings.SPENDING_STEPS.let { steps ->
        // The distance is worked out in Long: with Int, a value near the limits overflows and the farthest step looks closest.
        if (this in steps) this else steps.minBy { Math.abs(it.toLong() - toLong()) }
    }
