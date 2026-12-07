package io.github.benidrissa.lectio.speech.system

import io.github.benidrissa.lectio.model.VoiceGender
import io.github.benidrissa.lectio.speech.R
import io.github.benidrissa.lectio.speech.Texts
import java.util.Locale

/** Identifiers, languages and friendly French names of the voices of the phone. */
internal object SystemVoiceNaming {
    private const val PREFIX = "sys:"

    /** `sys:<engine package>:<voice name>`: stable across launches, parseable, and never equal to an id of the catalogue. */
    fun id(enginePackage: String, voiceName: String): String = "$PREFIX$enginePackage:$voiceName"

    fun isSystemId(id: String): Boolean = id.startsWith(PREFIX)

    /** The engine package and the voice name of a system voice id, or null for another kind of id. */
    fun parseId(id: String): Pair<String, String>? {
        if (!isSystemId(id)) return null
        val rest = id.removePrefix(PREFIX)
        val cut = rest.indexOf(':')
        if (cut <= 0 || cut == rest.lastIndex) return null
        return rest.substring(0, cut) to rest.substring(cut + 1)
    }

    private val iso3to2: Map<String, String> by lazy {
        buildMap { for (iso in Locale.getISOLanguages()) put(Locale.forLanguageTag(iso).isO3Language, iso) }
    }

    /** The ISO 639-1 language of a locale tag ("fr-CA" → "fr", "fra" → "fr"). */
    fun language(localeTag: String): String {
        val lang = Locale.forLanguageTag(localeTag.replace('_', '-')).language.lowercase(Locale.ROOT)
        return if (lang.length == 3) iso3to2[lang] ?: lang else lang
    }

    // The region is left out where it is the home of the language ("français", not "français (France)"); English always names it.
    private val homeRegions = mapOf("fr" to "FR", "de" to "DE", "es" to "ES", "it" to "IT", "nl" to "NL", "pt" to "PT")

    /** "français", "français (Canada)", "anglais (Royaume-Uni)". */
    fun languageLabel(localeTag: String): String {
        val locale = Locale.forLanguageTag(localeTag.replace('_', '-'))
        val language = language(localeTag)
        val name = Locale.forLanguageTag(language).getDisplayLanguage(Locale.FRENCH).ifBlank { language }
        val region = locale.country
        if (region.isBlank() || homeRegions[language] == region) return name
        val country = locale.getDisplayCountry(Locale.FRENCH).ifBlank { region }
        return "$name ($country)"
    }

    /** The detail in brackets: "féminine 1", "masculine 2" or "voix 3". */
    fun detail(texts: Texts, gender: VoiceGender, ordinal: Int): String =
        when (gender) {
            VoiceGender.FEMALE -> texts.get(R.string.speech_system_voice_female, ordinal)
            VoiceGender.MALE -> texts.get(R.string.speech_system_voice_male, ordinal)
            VoiceGender.UNKNOWN -> texts.get(R.string.speech_system_voice_plain, ordinal)
        }

    /** "Voix Google — français (féminine 1)". */
    fun displayName(texts: Texts, c: SystemVoiceCandidate, gender: VoiceGender, ordinal: Int): String {
        val language = languageLabel(c.localeTag)
        val detail = detail(texts, gender, ordinal)
        return when (c.enginePackage) {
            SystemVoicePolicy.GOOGLE_ENGINE -> texts.get(R.string.speech_system_voice_google, language, detail)
            SystemVoicePolicy.SAMSUNG_ENGINE -> texts.get(R.string.speech_system_voice_samsung, language, detail)
            else -> texts.get(R.string.speech_system_voice_other, c.engineLabel.ifBlank { c.enginePackage }, language, detail)
        }
    }
}
