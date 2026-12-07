package io.github.benidrissa.lectio.speech.system

import io.github.benidrissa.lectio.model.VoiceGender
import java.util.Locale

/** What the app reads about a voice of an installed speech engine (`android.speech.tts.Voice`), without the Android type. */
internal data class SystemVoiceCandidate(
    val enginePackage: String,
    val engineLabel: String,
    val name: String,
    /** BCP 47 tag of the voice's locale, e.g. "fr-FR". */
    val localeTag: String,
    /** `Voice.getQuality()`: 100 very low … 500 very high. */
    val quality: Int,
    val requiresNetwork: Boolean,
    /** The voice's features contain `notInstalled`: its data must still be installed from the system settings. */
    val notInstalled: Boolean,
)

internal enum class Rejection { ROBOTIC_ENGINE, NEEDS_NETWORK, BELOW_QUALITY_BAR }

internal sealed interface SystemVoiceVerdict {
    /**
     * @property recommended true only for voices of the allow-list.
     * @property ordinal the number of the voice among those of the same gender and locale (1 based), when the sources give it.
     */
    data class Accepted(val recommended: Boolean, val gender: VoiceGender, val ordinal: Int?) : SystemVoiceVerdict

    data class Rejected(val reason: Rejection) : SystemVoiceVerdict
}

/**
 * Level 1 of the cascade (design 2.6): which voices of the phone are good enough.
 *
 * A voice is kept only when
 *  1. its engine is not on the deny-list of engines known to sound robotic, whatever they declare;
 *  2. it does not need the network;
 *  3. it is on the allow-list of voices known to be neural, or its declared quality is at least `Voice.QUALITY_HIGH`.
 * The declared quality is "déclaré par les éditeurs de moteurs et peu fiable": that is why the deny-list comes first, why the
 * allow-list exists, and why the person listens to a sample before accepting a voice.
 */
internal object SystemVoicePolicy {
    /** `android.speech.tts.Voice.QUALITY_HIGH`. */
    const val QUALITY_HIGH = 400

    const val GOOGLE_ENGINE = "com.google.android.tts"
    const val SAMSUNG_ENGINE = "com.samsung.SMT"

    /**
     * Engines refused whatever quality they declare, matched by package prefix (lower case). Where each comes from:
     *  - `com.svox.pico`, `com.svox.classic`, `com.svox.langpack`: SVOX Pico and SVOX Classic, the formant/diphone engines that shipped
     *    with Android before Google's own (AOSP `external/svox`), the typical "robot voice" of old phones.
     *  - `com.reecedunn.espeak`, `com.googlecode.eyesfree.espeak`, `org.espeak`: eSpeak and eSpeak NG ports (formant synthesis).
     *  - `edu.cmu.cs.speech.tts.flite`: Flite (Carnegie Mellon, diphone/HTS).
     *  - `com.ivona`, `com.acapelagroup`, `com.nuance`, `com.cereproc`, `com.vocalizer`, `com.htc.tts`, `com.lge.tts`,
     *    `com.sonyericsson`, `com.huawei.hwtts`: older commercial and vendor engines (concatenative or HMM voices). The
     *    package names are those listed for these engines on Google Play and are not exhaustive: an engine missing here is still
     *    judged by the quality rule and by the listening step.
     */
    private val roboticEnginePrefixes =
        listOf(
            "com.svox.", "com.reecedunn.espeak", "com.googlecode.eyesfree.espeak", "org.espeak", "edu.cmu.cs.speech.tts.flite",
            "com.ivona", "com.acapelagroup", "com.nuance", "com.cereproc", "com.vocalizer", "com.htc.tts", "com.lge.tts",
            "com.sonyericsson", "com.huawei.hwtts",
        )

    /** Words that say a package is one of the formant engines, in case a port uses another package name. */
    private val roboticEngineWords = listOf("espeak", "flite", "svox")

    fun isRoboticEngine(enginePackage: String): Boolean {
        val p = enginePackage.lowercase(Locale.ROOT)
        val segments = p.split('.')
        return roboticEnginePrefixes.any { p.startsWith(it) } ||
            roboticEngineWords.any { word -> segments.any { it.contains(word) } } ||
            segments.any { it == "pico" }
    }

    fun judge(c: SystemVoiceCandidate): SystemVoiceVerdict {
        if (isRoboticEngine(c.enginePackage)) return SystemVoiceVerdict.Rejected(Rejection.ROBOTIC_ENGINE)
        if (c.requiresNetwork) return SystemVoiceVerdict.Rejected(Rejection.NEEDS_NETWORK)
        val listed = GoogleVoices.lookup(c)
        val declaredHigh = c.quality >= QUALITY_HIGH
        if (listed == null && !declaredHigh) return SystemVoiceVerdict.Rejected(Rejection.BELOW_QUALITY_BAR)
        val parsed = GoogleVoices.parse(c.name)
        // Newer versions of the Google engine put the gender in the name ("#female_2"): that is the engine's own word, so it wins.
        val gender = parsed?.gender ?: listed?.gender ?: VoiceGender.UNKNOWN
        val ordinal = parsed?.ordinal ?: listed?.ordinal
        return SystemVoiceVerdict.Accepted(recommended = listed != null, gender = gender, ordinal = ordinal)
    }
}

/** A voice of the Google engine as named by the engine: `fr-fr-x-vlf-local`, or `fr-fr-x-vlf#female_2-local` in newer versions. */
internal data class GoogleVoiceName(val key: String, val gender: VoiceGender?, val ordinal: Int?)

/**
 * The allow-list of voices known to be neural: the local voices of the Google engine ("Speech Services by Google").
 *
 * Source of every entry: the voice identifiers and genders published by the Readium Speech project
 * (`https://github.com/readium/speech`, file `json/<language>.json`, continued from HadrienGardeur/web-speech-recommended-voices),
 * which lists them as quality "high" and "Natural" and gives their identifiers as `nativeID`. That Google upgraded all of its
 * 421 voices to a new neural model on 64-bit phones is stated on the Android Developers Blog of 2022-09-28 ("Listen to our major
 * Text to Speech upgrades for 64 bit devices"; minimum engine version code 210390644), which also uses `en-us-x-iog-local` as its
 * example. Left out on purpose: `en-us-x-sfg`, which the same source rates only "normal".
 *
 * These names were not checked on a phone in this build: the listening step ("écoutez un extrait") is what finally accepts a voice.
 * The Samsung engine (`com.samsung.SMT`) has no entry: Samsung publishes no list of its voice names, so its voices are judged by
 * their declared quality alone and are never marked recommended.
 */
internal object GoogleVoices {
    private data class Entry(val key: String, val gender: VoiceGender)

    private fun f(key: String) = Entry(key, VoiceGender.FEMALE)

    private fun m(key: String) = Entry(key, VoiceGender.MALE)

    // The order inside one locale and gender gives the number shown ("féminine 1"): it follows the numbering of the source.
    private val catalogue: List<Entry> =
        listOf(
            f("fr-fr-x-frc"), f("fr-fr-x-fra"), f("fr-fr-x-vlf"), m("fr-fr-x-frd"), m("fr-fr-x-frb"),
            f("fr-ca-x-caa"), f("fr-ca-x-cac"), m("fr-ca-x-cab"), m("fr-ca-x-cad"),
            f("en-us-x-iob"), f("en-us-x-iog"), f("en-us-x-tpc"), f("en-us-x-tpf"), m("en-us-x-iol"), m("en-us-x-iom"), m("en-us-x-tpd"),
            f("en-gb-x-gba"), f("en-gb-x-gbc"), f("en-gb-x-gbg"), m("en-gb-x-rjs"), m("en-gb-x-gbb"), m("en-gb-x-gbd"),
            f("en-au-x-aua"), f("en-au-x-auc"), m("en-au-x-aub"), m("en-au-x-aud"),
            f("en-in-x-ena"), f("en-in-x-enc"), m("en-in-x-end"), m("en-in-x-ene"),
            f("de-de-x-nfh"), f("de-de-x-dea"), m("de-de-x-deb"), m("de-de-x-deg"),
            f("es-es-x-eea"), f("es-es-x-eec"), f("es-es-x-eee"), m("es-es-x-eed"), m("es-es-x-eef"),
            f("es-us-x-esc"), f("es-us-x-sfb"), m("es-us-x-esd"), m("es-us-x-esf"),
            f("it-it-x-kda"), f("it-it-x-itb"), m("it-it-x-itc"), m("it-it-x-itd"),
            f("nl-nl-x-tfb"), f("nl-nl-x-lfc"), f("nl-nl-x-yfr"), m("nl-nl-x-bmh"), m("nl-nl-x-dma"),
            f("nl-be-x-bec"), m("nl-be-x-bed"),
            f("pt-pt-x-jfb"), f("pt-pt-x-sfs"), m("pt-pt-x-jmn"), m("pt-pt-x-pmj"),
            f("pt-br-x-afs"), f("pt-br-x-pte"), m("pt-br-x-ptd"),
        )

    class Listed(val gender: VoiceGender, val ordinal: Int)

    private val byKey: Map<String, Listed> =
        buildMap {
            val counters = HashMap<String, Int>()
            for (e in catalogue) {
                val group = e.key.substringBefore("-x-") + "/" + e.gender
                val n = (counters[group] ?: 0) + 1
                counters[group] = n
                put(e.key, Listed(e.gender, n))
            }
        }

    val allowListedKeys: Set<String> get() = byKey.keys

    private val nameRegex = Regex("^([a-z]{2,3}-[a-z]{2,4}-x-[a-z0-9]+)(?:#([a-z]+)_(\\d+))?-(local|network)$")

    fun parse(name: String): GoogleVoiceName? {
        val m = nameRegex.matchEntire(name.lowercase(Locale.ROOT)) ?: return null
        val gender =
            when (m.groupValues[2]) {
                "female" -> VoiceGender.FEMALE
                "male" -> VoiceGender.MALE
                else -> null
            }
        return GoogleVoiceName(m.groupValues[1], gender, m.groupValues[3].toIntOrNull())
    }

    fun lookup(c: SystemVoiceCandidate): Listed? {
        if (c.enginePackage != SystemVoicePolicy.GOOGLE_ENGINE) return null
        val key = parse(c.name)?.key ?: return null
        return byKey[key]
    }
}
