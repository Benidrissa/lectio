package io.github.benidrissa.lectio.speech.voices

import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.AudioAvailability
import io.github.benidrissa.lectio.model.VoiceEngine
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.model.VoiceReadiness
import io.github.benidrissa.lectio.model.VoiceStatus
import io.github.benidrissa.lectio.speech.R
import io.github.benidrissa.lectio.speech.Texts
import io.github.benidrissa.lectio.speech.catalog.VoiceCatalogue
import io.github.benidrissa.lectio.speech.system.SystemVoiceCandidate
import io.github.benidrissa.lectio.speech.system.SystemVoiceNaming
import io.github.benidrissa.lectio.speech.system.SystemVoicePolicy
import io.github.benidrissa.lectio.speech.system.SystemVoiceVerdict
import java.util.Locale

/** Everything that decides what the list of voices looks like, apart from the settings. */
internal data class VoiceListInputs(
    /** The voices the engines of the phone reported. */
    val system: List<SystemVoiceCandidate> = emptyList(),
    /** Models that are installed, by package id. */
    val installedPackages: Set<String> = emptySet(),
    /** Downloads in progress, by package id: 0..1. */
    val downloading: Map<String, Float> = emptyMap(),
    /** Last download problem of each package, already worded in French. */
    val failures: Map<String, String> = emptyMap(),
    val realTimeFactors: Map<String, Float> = emptyMap(),
)

/** Builds the list of acceptable voices: the good voices of the phone, and the catalogue of downloadable ones. */
internal object VoiceListBuilder {
    // The voices of the phone that are not installed are listed for French and English only: the engines declare hundreds of them.
    private val languagesOfferedForInstall = setOf("fr", "en")

    fun build(inputs: VoiceListInputs, settings: AppSettings, texts: Texts): List<VoiceInfo> {
        val all = systemVoices(inputs, settings, texts) + embeddedVoices(inputs, settings, texts)
        return all.distinctBy { it.id }.sortedWith(order)
    }

    private fun languageRank(language: String): Int =
        when (language) {
            "fr" -> 0
            "en" -> 1
            else -> 2
        }

    // French, then English, then the others by name; the phone's own voices before downloads; recommended and ready ones first.
    private val order: Comparator<VoiceInfo> =
        compareBy<VoiceInfo>({ languageRank(it.language) }, { if (languageRank(it.language) == 2) it.language else "" }, { it.locale != "fr-FR" && it.language == "fr" })
            .thenBy { if (it.engine == VoiceEngine.SYSTEM) 0 else 1 }
            .thenBy { if (it.recommended) 0 else 1 }
            .thenBy { if (it.status == VoiceStatus.READY) 0 else 1 }
            .thenBy { it.name }

    private fun systemVoices(inputs: VoiceListInputs, settings: AppSettings, texts: Texts): List<VoiceInfo> {
        data class Kept(val c: SystemVoiceCandidate, val verdict: SystemVoiceVerdict.Accepted)

        val kept =
            inputs.system.mapNotNull { c ->
                val v = SystemVoicePolicy.judge(c)
                if (v is SystemVoiceVerdict.Accepted) Kept(c, v) else null
            }.filter { !it.c.notInstalled || SystemVoiceNaming.language(it.c.localeTag) in languagesOfferedForInstall }
        // A number for the voices that the sources do not number: their rank among the voices of the same engine, locale and gender.
        val unnumbered = HashMap<String, Int>()
        return kept.sortedBy { it.c.name }.map { (c, verdict) ->
            val ordinal =
                verdict.ordinal ?: run {
                    val group = "${c.enginePackage}/${c.localeTag}/${verdict.gender}"
                    (unnumbered[group] ?: 0).plus(1).also { unnumbered[group] = it }
                }
            val id = SystemVoiceNaming.id(c.enginePackage, c.name)
            VoiceInfo(
                id = id,
                engine = VoiceEngine.SYSTEM,
                name = SystemVoiceNaming.displayName(texts, c, verdict.gender, ordinal),
                language = SystemVoiceNaming.language(c.localeTag),
                locale = Locale.forLanguageTag(c.localeTag.replace('_', '-')).toLanguageTag(),
                gender = verdict.gender,
                status = if (c.notInstalled) VoiceStatus.NOT_INSTALLED else VoiceStatus.READY,
                recommended = verdict.recommended,
                validated = id in settings.validatedVoices,
                note =
                    texts.get(
                        when {
                            c.notInstalled -> R.string.speech_note_system_not_installed
                            verdict.recommended -> R.string.speech_note_system_recommended
                            else -> R.string.speech_note_system_declared
                        },
                    ),
                realTimeFactor = inputs.realTimeFactors[id],
            )
        }
    }

    private fun embeddedVoices(inputs: VoiceListInputs, settings: AppSettings, texts: Texts): List<VoiceInfo> =
        VoiceCatalogue.voices.mapNotNull { v ->
            val pack = VoiceCatalogue.packageOf(v) ?: return@mapNotNull null
            val progress = inputs.downloading[pack.id]
            val status =
                when {
                    pack.id in inputs.installedPackages -> VoiceStatus.READY
                    progress != null -> VoiceStatus.DOWNLOADING
                    else -> VoiceStatus.NOT_DOWNLOADED
                }
            val note = texts.get(v.noteRes)
            VoiceInfo(
                id = v.id,
                engine = VoiceEngine.EMBEDDED,
                name = texts.get(v.nameRes),
                language = v.language,
                locale = v.locale,
                gender = v.gender,
                status = status,
                recommended = v.recommended,
                validated = v.id in settings.validatedVoices,
                sizeBytes = pack.archiveBytes,
                downloadProgress = if (status == VoiceStatus.DOWNLOADING) progress else null,
                license = v.license,
                credits = texts.get(v.creditsRes),
                note = inputs.failures[pack.id]?.let { "$it $note" } ?: note,
                realTimeFactor = inputs.realTimeFactors[v.id],
            )
        }
}

/** The cascade of design 2.6, over the list of voices: which one speaks, and what the person must do when none can. */
internal object VoiceCascade {
    /** The voice chosen for the language [lang] (two letters): chosen, listened to and accepted, and ready now. */
    private fun chosenFor(voices: List<VoiceInfo>, settings: AppSettings, lang: String): VoiceInfo? {
        val id = settings.selectedVoices[lang] ?: return null
        return voices.firstOrNull { it.id == id && it.language == lang && it.status == VoiceStatus.READY && id in settings.validatedVoices }
    }

    /**
     * The languages that have a chosen and accepted voice: French, then English, then the others by code. Whether that voice is
     * listed and ready now does not matter: an engine that is slow to answer must not change which languages count.
     */
    fun chosenLanguages(settings: AppSettings): List<String> =
        settings.selectedVoices
            .filter { (_, id) -> id in settings.validatedVoices }
            .keys
            .sortedWith(compareBy({ if (it == "fr") 0 else if (it == "en") 1 else 2 }, { it }))

    /**
     * The language whose voice reads a text written in [language]. A known language is itself, whatever voices exist: an English
     * text is never read by a French voice. A text whose language is unknown ("und", blank: the import could not tell) is read by
     * the only chosen voice (listed now or not) when there is exactly one; with none or several, the answer is empty and the
     * person has to say.
     * The reader, the player and the reviews all ask here, so that they decide alike.
     */
    fun resolveLanguage(settings: AppSettings, language: String): String {
        val lang = SystemVoiceNaming.language(language.trim())
        if (lang.isNotEmpty()) return lang
        return chosenLanguages(settings).singleOrNull().orEmpty()
    }

    /** The voice that reads a text in [language]: chosen, listened to and accepted, and ready now. Never a robotic voice. */
    fun selected(voices: List<VoiceInfo>, settings: AppSettings, language: String): VoiceInfo? {
        val lang = resolveLanguage(settings, language)
        return if (lang.isEmpty()) null else chosenFor(voices, settings, lang)
    }

    /** Whether a text in [language] can be read, and what to tell the person when it cannot. */
    fun readiness(voices: List<VoiceInfo>, settings: AppSettings, language: String): VoiceReadiness {
        val chosen = chosenLanguages(settings)
        val lang = resolveLanguage(settings, language)
        if (lang.isEmpty()) {
            val availability =
                when {
                    chosen.size > 1 -> AudioAvailability.NEEDS_LANGUAGE
                    voices.any { it.status == VoiceStatus.READY } -> AudioAvailability.NEEDS_VALIDATION
                    else -> AudioAvailability.NEEDS_DOWNLOAD
                }
            return VoiceReadiness(availability, "", chosen)
        }
        if (chosenFor(voices, settings, lang) != null) return VoiceReadiness(AudioAvailability.READY, lang, chosen)
        // A voice was chosen for this language, and it is not among the voices that can speak now.
        val missing = settings.selectedVoices[lang]?.let { id -> voices.none { it.id == id && it.status == VoiceStatus.READY } } ?: false
        // Good voices are here but none was accepted yet: the person must listen to one.
        val availability =
            if (voices.any { it.language == lang && it.status == VoiceStatus.READY }) {
                AudioAvailability.NEEDS_VALIDATION
            } else {
                AudioAvailability.NEEDS_DOWNLOAD
            }
        return VoiceReadiness(availability, lang, chosen, chosenVoiceMissing = missing)
    }

    fun availability(voices: List<VoiceInfo>, settings: AppSettings, language: String): AudioAvailability =
        readiness(voices, settings, language).availability
}

/** The sentences that voices are tried with: a sample for the ear, and a fixed one for the speed measurement. */
internal object SampleTexts {
    // Spoken, not shown. The French one is the sample of the brief; the others say the same thing.
    private val samples =
        mapOf(
            "fr" to "Voici un extrait pour juger cette voix. Le survol aide à retenir les idées principales d'un texte, mais pas ses détails.",
            "en" to "Here is a short sample to judge this voice. Skimming helps you remember the main ideas of a text, but not its details.",
            "es" to "Este es un breve fragmento para juzgar esta voz. Hojear un texto ayuda a recordar sus ideas principales, pero no sus detalles.",
            "de" to "Hier ist ein kurzer Ausschnitt, um diese Stimme zu beurteilen. Das Überfliegen hilft, die Hauptideen eines Textes zu behalten, aber nicht seine Einzelheiten.",
            "it" to "Ecco un breve estratto per giudicare questa voce. Scorrere un testo aiuta a ricordarne le idee principali, ma non i dettagli.",
            "pt" to "Aqui está um breve trecho para avaliar esta voz. Percorrer um texto ajuda a reter as ideias principais, mas não os detalhes.",
            "nl" to "Hier is een kort fragment om deze stem te beoordelen. Een tekst doorbladeren helpt de hoofdideeën te onthouden, maar niet de details.",
        )

    fun sample(language: String): String = samples[language] ?: samples.getValue("en")

    /** A short phrase to wake the model up before the measurement, which is not timed. */
    fun warmUp(language: String): String = if (language == "fr") "Bonjour." else "Hello."

    /** The fixed sentence of the speed check: long enough to measure, the same for every voice of a language. */
    fun benchmark(language: String): String =
        if (language == "fr") {
            "La lecture audio demande que le téléphone produise la voix plus vite que le temps réel. Cette phrase mesure la vitesse de calcul de la voix choisie, sur cet appareil."
        } else {
            "Audio reading needs the phone to produce the voice faster than real time. This sentence measures how fast the chosen voice is computed, on this device."
        }
}
