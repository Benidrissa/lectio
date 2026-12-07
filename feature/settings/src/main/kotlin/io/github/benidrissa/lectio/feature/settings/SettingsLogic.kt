package io.github.benidrissa.lectio.feature.settings

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AiPreference
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.PronunciationEntry
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.model.VoiceStatus
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt

/* The decisions of the settings screens that need no Android: grouping, wording rules, validation. Kept apart so that they are tested alone. */

// ---- voices ---------------------------------------------------------------------------------------------------------------------------

/** The voices of one language, in the order to show them. */
internal data class LanguageGroup(val language: String, val voices: List<VoiceInfo>) {
    /** True when at least one voice can be used right now. */
    val hasReadyVoice: Boolean get() = voices.any { it.status == VoiceStatus.READY }

    /** True when something could be downloaded or installed to get a voice. */
    val canGetVoice: Boolean
        get() = voices.any { it.status == VoiceStatus.NOT_DOWNLOADED || it.status == VoiceStatus.DOWNLOADING || it.status == VoiceStatus.NOT_INSTALLED }
}

private const val FRENCH = "fr"
private const val ENGLISH = "en"

/**
 * Groups the voices by language: French first (always present, so that its lack of a voice is said plainly), then English, then the
 * others by name. Inside a group, voices that are ready come first, then the recommended ones; the repository's own order is kept
 * otherwise.
 */
internal fun groupVoices(voices: List<VoiceInfo>): List<LanguageGroup> {
    val byLanguage = voices.groupBy { it.language.lowercase(Locale.ROOT) }
    val others = byLanguage.keys.filter { it != FRENCH && it != ENGLISH }.sortedBy { languageName(it) }
    val order = listOf(FRENCH) + listOfNotNull(ENGLISH.takeIf { it in byLanguage }) + others
    return order.map { language ->
        val inGroup = byLanguage[language].orEmpty()
        LanguageGroup(language, inGroup.sortedWith(compareBy<VoiceInfo>({ statusRank(it.status) }, { !it.recommended })))
    }
}

private fun statusRank(status: VoiceStatus): Int =
    when (status) {
        VoiceStatus.READY -> 0
        VoiceStatus.DOWNLOADING -> 1
        VoiceStatus.NOT_DOWNLOADED -> 2
        VoiceStatus.NOT_INSTALLED -> 3
    }

/** The name of a language in French, with a capital: "Français", "Anglais", "Espagnol". Falls back to the code. */
internal fun languageName(code: String): String {
    val name = Locale.forLanguageTag(code).getDisplayLanguage(Locale.FRENCH)
    if (name.isBlank() || name.equals(code, ignoreCase = true)) return code
    return name.replaceFirstChar { it.titlecase(Locale.FRENCH) }
}

internal enum class SpeedVerdict { UNKNOWN, FASTER, SLOWER }

/** What a measured real-time factor means for the person: below 1 the voice is made faster than it is spoken. */
internal fun speedVerdict(realTimeFactor: Float?): SpeedVerdict =
    when {
        realTimeFactor == null || realTimeFactor.isNaN() || realTimeFactor <= 0f -> SpeedVerdict.UNKNOWN
        realTimeFactor < 1f -> SpeedVerdict.FASTER
        else -> SpeedVerdict.SLOWER
    }

// ---- sizes ----------------------------------------------------------------------------------------------------------------------------

internal const val MEGABYTE = 1_000_000L
internal const val GIGABYTE = 1_000_000_000L

/** A download size in the units the interface uses: whole megabytes below 1 Go, else gigabytes with one decimal ("2,6"). */
internal sealed interface SizeText {
    data class Megabytes(val value: Int) : SizeText

    data class Gigabytes(val value: String) : SizeText
}

internal fun sizeText(bytes: Long): SizeText =
    if (bytes >= GIGABYTE) {
        val tenths = (bytes / (GIGABYTE / 10.0)).roundToInt()
        val whole = tenths / 10
        val decimal = tenths % 10
        SizeText.Gigabytes(if (decimal == 0) whole.toString() else "$whole,$decimal")
    } else {
        SizeText.Megabytes(((bytes + MEGABYTE / 2) / MEGABYTE).toInt().coerceAtLeast(1))
    }

// ---- AI -------------------------------------------------------------------------------------------------------------------------------

/** Why the engine in use is not the one that was asked for. */
internal enum class Fallback { NONE, NO_LOCAL_MODEL, NO_CLOUD }

/** Which engine answers right now. It mirrors how `:core:ai` chooses: a local model needs support and an installed file. */
internal fun activeEngine(status: AiStatus): AiEngineKind {
    val local = status.localSupported && status.installedModel != null
    val cloud = status.cloudKeySet && status.cloudConsent
    return when (status.preference) {
        AiPreference.RULES_ONLY -> AiEngineKind.RULES
        AiPreference.LOCAL_ONLY -> if (local) AiEngineKind.LOCAL_MODEL else AiEngineKind.RULES
        AiPreference.CLOUD -> if (cloud) AiEngineKind.CLOUD else AiEngineKind.RULES
        AiPreference.AUTO ->
            when {
                local -> AiEngineKind.LOCAL_MODEL
                cloud -> AiEngineKind.CLOUD
                else -> AiEngineKind.RULES
            }
    }
}

internal fun fallbackOf(status: AiStatus): Fallback =
    when {
        status.preference == AiPreference.LOCAL_ONLY && activeEngine(status) != AiEngineKind.LOCAL_MODEL -> Fallback.NO_LOCAL_MODEL
        status.preference == AiPreference.CLOUD && activeEngine(status) != AiEngineKind.CLOUD -> Fallback.NO_CLOUD
        else -> Fallback.NONE
    }

/** The French message for a failure that carries none of its own. */
internal fun LlmFailure.fallbackMessageRes(): Int =
    when (this) {
        LlmFailure.NOT_READY -> R.string.settings_ai_failure_not_ready
        LlmFailure.OUT_OF_MEMORY -> R.string.settings_ai_failure_memory
        LlmFailure.NETWORK -> R.string.settings_ai_failure_network
        LlmFailure.UNAUTHORIZED -> R.string.settings_ai_failure_unauthorized
        LlmFailure.RATE_LIMITED -> R.string.settings_ai_failure_rate
        LlmFailure.OTHER -> R.string.settings_ai_failure_other
    }

// ---- display --------------------------------------------------------------------------------------------------------------------------

internal const val FONT_SCALE_MIN = 0.8f
internal const val FONT_SCALE_MAX = 2.0f
internal const val LINE_SPACING_MIN = 1.2f
internal const val LINE_SPACING_MAX = 2.0f
internal const val WORDS_PER_MINUTE_MIN = 150
internal const val WORDS_PER_MINUTE_MAX = 350
internal const val WORDS_PER_MINUTE_STEP = 10

/** One decimal, as the sliders move in tenths: 1.2000001 becomes 1.2. */
internal fun roundToTenth(value: Float): Float = (value * 10f).roundToInt() / 10f

/** A decimal with a comma, as written in French, whatever the language of the phone: 1.5 becomes "1,5". */
internal fun frenchDecimal(value: Float): String = String.format(Locale.FRENCH, "%.1f", value)

/** Slider steps between two ends moved in [increment]s: the number of positions in between. */
internal fun sliderSteps(min: Float, max: Float, increment: Float): Int = ((max - min) / increment).roundToInt() - 1

internal fun roundWordsPerMinute(value: Float): Int {
    val snapped = WORDS_PER_MINUTE_MIN + ((value - WORDS_PER_MINUTE_MIN) / WORDS_PER_MINUTE_STEP).roundToInt() * WORDS_PER_MINUTE_STEP
    return snapped.coerceIn(WORDS_PER_MINUTE_MIN, WORDS_PER_MINUTE_MAX)
}

// ---- reminders ------------------------------------------------------------------------------------------------------------------------

internal enum class DayPeriod { NIGHT, MORNING, MIDDAY, AFTERNOON, EVENING }

internal fun periodOf(hour: Int): DayPeriod =
    when (hour.coerceIn(0, 23)) {
        in 6..11 -> DayPeriod.MORNING
        in 12..13 -> DayPeriod.MIDDAY
        in 14..17 -> DayPeriod.AFTERNOON
        in 18..21 -> DayPeriod.EVENING
        else -> DayPeriod.NIGHT
    }

// ---- pronunciation --------------------------------------------------------------------------------------------------------------------

/** The language codes the dictionary offers by name; an entry saved for another code keeps it. */
internal val PronunciationLanguages: List<String> = listOf("fr", "en")

/** The entry to save from what was typed, or null when the written or the spoken form is empty. */
internal fun cleanEntry(id: Long, written: String, spoken: String, language: String?): PronunciationEntry? {
    val w = written.trim()
    val s = spoken.trim()
    if (w.isEmpty() || s.isEmpty()) return null
    return PronunciationEntry(id = id, written = w, spoken = s, language = language?.takeIf { it.isNotBlank() })
}

/** Alphabetical and case-insensitive, so that the list is easy to scan. */
internal fun List<PronunciationEntry>.inDictionaryOrder(): List<PronunciationEntry> =
    sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.written })

// ---- backup ---------------------------------------------------------------------------------------------------------------------------

internal const val MIN_BACKUP_PASSWORD = 8

internal enum class PasswordProblem { TOO_SHORT, MISMATCH }

/** What is wrong with the password typed twice, or null when it can be used. Nothing is said about an untouched field. */
internal fun passwordProblem(password: String, confirmation: String): PasswordProblem? =
    when {
        password.length < MIN_BACKUP_PASSWORD -> PasswordProblem.TOO_SHORT
        password != confirmation -> PasswordProblem.MISMATCH
        else -> null
    }

/** The name suggested to the system picker: `lectio-sauvegarde-2026-12-07.lectio`. */
internal fun backupFileName(date: LocalDate): String = "lectio-sauvegarde-$date.lectio"
