package io.github.benidrissa.lectio.speech.catalog

import androidx.annotation.StringRes
import io.github.benidrissa.lectio.model.VoiceGender
import io.github.benidrissa.lectio.speech.R

/** The families of neural models that sherpa-onnx runs here. */
enum class EngineFamily { PIPER_VITS, KOKORO, POCKET }

/** The seven files of a Kyutai Pocket TTS model, relative to the package directory (names of the archive's own `pocket.json`). */
data class PocketFiles(
    val lmMain: String,
    val lmFlow: String,
    val encoder: String,
    val decoder: String,
    val textConditioner: String,
    val vocab: String,
    val tokenScores: String,
)

/**
 * A downloadable archive: one model, possibly shared by several voices (the two speakers of UPMC, the voices of Kokoro).
 *
 * Every figure was read from the real release assets of `https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models` on
 * 2026-12-07: [archiveBytes] from the GitHub API and from the downloaded file, [sha256] from the release's own `checksum.txt` and
 * from `sha256sum` of the download, [unpackedBytes] by reading the archive, [requiredFiles] by unpacking it.
 */
data class ModelPackage(
    /** Directory name under `filesDir/voices/`. */
    val id: String,
    val family: EngineFamily,
    val url: String,
    /** The single top-level directory of the archive. It is dropped when unpacking. */
    val archiveRoot: String,
    val archiveBytes: Long,
    val unpackedBytes: Long,
    val sha256: String,
    /** Files (relative to the package directory) that must exist once unpacked. */
    val requiredFiles: List<String>,
    /** The network file, relative to the package directory. */
    val modelFile: String,
    val tokensFile: String = "tokens.txt",
    /** Kokoro only: the table of speaker styles. */
    val voicesFile: String? = null,
    /** Kokoro only: pronunciation lexicons (comma-joined for sherpa-onnx). */
    val lexicons: List<String> = emptyList(),
    /** Directory holding the espeak-ng data that turns text into phonemes. Empty for Pocket, which reads letters, not phonemes. */
    val dataDir: String = "espeak-ng-data",
    val sampleRate: Int,
    /** Pocket only: the files of the model. */
    val pocket: PocketFiles? = null,
)

/** A voice the person can pick. */
data class CatalogueVoice(
    val id: String,
    val packageId: String,
    @StringRes val nameRes: Int,
    /** ISO 639-1 language. */
    val language: String,
    /** Full locale tag. */
    val locale: String,
    val gender: VoiceGender,
    /** Speaker number inside the model. */
    val speakerId: Int,
    /**
     * Kokoro only: the espeak-ng voice that phonemises the text ("fr", "en-us", "en-gb-x-rp"). It must never be empty: the model's
     * metadata says "en-us" and sherpa-onnx would then read French with English rules. These names exist in the archive's own
     * `espeak-ng-data/lang`.
     */
    val espeakLanguage: String = "",
    /**
     * Pocket only: the recording, relative to the package directory, whose voice the model takes (Pocket has no speaker
     * numbers: it speaks like the clip it is given).
     */
    val referenceClip: String = "",
    /** Licence of the voice (identifier only, the sentence about it is in the note). */
    val license: String,
    @StringRes val creditsRes: Int,
    @StringRes val noteRes: Int,
    /** The two best French candidates of the design. Nothing else is recommended here. */
    val recommended: Boolean = false,
)

/**
 * The catalogue of voices of level 2 (design 2.6): neural models downloaded once and run on the phone.
 *
 * Choices, with what was verified:
 *  - Piper French voices of the design: `siwis` (CC BY 4.0), `upmc` with its two speakers `jessica` and `pierre` (CC BY-SA 4.0), `tom`
 *    (AGPL v3). Licences are those of the model cards (`MODEL_CARD` inside each archive, same text as on Hugging Face
 *    `rhasspy/piper-voices`). The other French Piper voices of the release (gilles, miro, tjiho) were left out for lack of a
 *    clear card.
 *  - Piper English: only voices whose data is public domain (LJ Speech, LibriVox "john"). Most other English Piper voices are
 *    non-commercial (ryan, hfc: CC BY-NC-SA; alan: all rights reserved), so they are not offered.
 *  - Kokoro multi-language v1.0, int8 build (132 MB instead of 350 MB for the same voices): French `ff_siwis`, and five English
 *    voices. The speaker numbers are those of the sherpa-onnx documentation ("Map between speaker ID and speaker name").
 *  - Kyutai Pocket TTS, French (added on 2026-12-11, for a natural voice). The sherpa-onnx release still has only the English
 *    package, so the French one is the community export `Duf-1/pocket-tts-sherpa-onnx` on Hugging Face (CC BY 4.0 like Kyutai's
 *    weights; voices `estelle` and `fabien`, Kyutai recordings under CC0), pinned to its commit d92afeb9 and checked by its
 *    SHA-256. Its README says it was made for sherpa-onnx 2.0.1; it was run on 1.13.8 (the library of this module) on a laptop
 *    on 2026-12-11 with both voices: it loads and speaks, at a real-time factor of 1.05 to 1.16 on 4 threads with one decode
 *    step. Never measured on a phone.
 */
object VoiceCatalogue {
    private const val BASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/"

    /** The community export of Pocket TTS, pinned to one commit so that the file cannot change under the checksum. */
    const val POCKET_BASE = "https://huggingface.co/Duf-1/pocket-tts-sherpa-onnx/resolve/d92afeb9a95280981a81ab4af17f5fd665312419"

    // Files that sherpa-onnx's espeak-ng front end checks for (Validate() in offline-tts-vits-model-config.cc, 1.13.8).
    private val espeakFiles =
        listOf(
            "espeak-ng-data/phontab",
            "espeak-ng-data/phonindex",
            "espeak-ng-data/phondata",
            "espeak-ng-data/intonations",
        )

    private fun piper(
        name: String,
        language: String,
        locale: String,
        archiveBytes: Long,
        unpackedBytes: Long,
        sha256: String,
        sampleRate: Int,
    ): ModelPackage {
        val archive = "vits-piper-$locale-$name"
        val file = "${locale.replace('-', '_')}-$name.onnx"
        return ModelPackage(
            id = "piper-${locale.replace('-', '_')}-$name",
            family = EngineFamily.PIPER_VITS,
            url = "$BASE$archive.tar.bz2",
            archiveRoot = archive,
            archiveBytes = archiveBytes,
            unpackedBytes = unpackedBytes,
            sha256 = sha256,
            requiredFiles = listOf(file, "tokens.txt") + espeakFiles + "espeak-ng-data/${language}_dict",
            modelFile = file,
            sampleRate = sampleRate,
        )
    }

    val packages: List<ModelPackage> =
        listOf(
            // "tts-models" assets: vits-piper-fr_FR-siwis-medium.tar.bz2 (67 207 459 bytes) and its siblings.
            piper("siwis-medium", "fr", "fr_FR", 67_207_459, 81_146_921, "375909aa30842b3a4efa10b1beb1d761af792960ae6873b4d53889f96c66195b", 22_050),
            piper("upmc-medium", "fr", "fr_FR", 80_422_639, 94_680_432, "e9830a331a16f6cc5ef3116a287065e015d3495c3f56b974889a266da7f89a7f", 22_050),
            piper("tom-medium", "fr", "fr_FR", 67_202_955, 81_151_556, "3d8258ef8466b5d5f2cc46c06e1415d3d01c9cbaeed8b6d5b3d152073672472c", 44_100),
            piper("ljspeech-medium", "en", "en_US", 67_169_893, 81_529_587, "3dfb4b759d8be032a4903a9538d128b0fda2a06ab1de6cbc2d93a97e2dd83dba", 22_050),
            piper("john-medium", "en", "en_US", 67_249_181, 81_151_024, "d90362cfa48e429d3096f644785184446145b6e38216f2eaf4c0601b8aad5a36", 22_050),
            ModelPackage(
                id = "kokoro-multi-lang-v1_0-int8",
                family = EngineFamily.KOKORO,
                url = "${BASE}kokoro-int8-multi-lang-v1_0.tar.bz2",
                archiveRoot = "kokoro-int8-multi-lang-v1_0",
                archiveBytes = 132_353_410,
                unpackedBytes = 189_881_734,
                sha256 = "72c347230107ef8a31098ec4d468a605244beef5f1ed00db97efa13518800653",
                requiredFiles =
                    listOf("model.int8.onnx", "voices.bin", "tokens.txt", "lexicon-us-en.txt", "lexicon-zh.txt") + espeakFiles +
                        "espeak-ng-data/fr_dict",
                modelFile = "model.int8.onnx",
                voicesFile = "voices.bin",
                lexicons = listOf("lexicon-us-en.txt", "lexicon-zh.txt"),
                sampleRate = 24_000,
            ),
            // Kyutai Pocket TTS, French, 6 layers, int8. Sizes and SHA-256 read from the download of 2026-12-11 (the Hugging Face
            // API gives the same size); unpackedBytes is the sum of the files of the archive.
            ModelPackage(
                id = POCKET_FR,
                family = EngineFamily.POCKET,
                url = "$POCKET_BASE/pocket-french-int8.tar.bz2",
                archiveRoot = "pocket-french-int8",
                archiveBytes = 85_977_560,
                unpackedBytes = 185_224_743,
                sha256 = "e8ade9d1043dfec6e5d0e85770171cf5363d2def53196e9c19dbb1624095f9ef",
                requiredFiles =
                    listOf(
                        "lm_main.int8.onnx", "lm_flow.int8.onnx", "encoder.onnx", "decoder.onnx", "text_conditioner.onnx", "vocab.json",
                        "token_scores.json", "voices/estelle.wav", "voices/fabien.wav",
                    ),
                modelFile = "lm_main.int8.onnx",
                tokensFile = "vocab.json",
                dataDir = "",
                sampleRate = 24_000,
                pocket =
                    PocketFiles(
                        lmMain = "lm_main.int8.onnx", lmFlow = "lm_flow.int8.onnx", encoder = "encoder.onnx", decoder = "decoder.onnx",
                        textConditioner = "text_conditioner.onnx", vocab = "vocab.json", tokenScores = "token_scores.json",
                    ),
            ),
        )

    private const val KOKORO = "kokoro-multi-lang-v1_0-int8"
    private const val POCKET_FR = "pocket-fr-int8"

    val voices: List<CatalogueVoice> =
        listOf(
            // French, Kyutai Pocket TTS: one model, two voices given by their recording.
            CatalogueVoice(
                id = "pocket-fr-estelle", packageId = POCKET_FR, nameRes = R.string.speech_voice_pocket_fr_estelle,
                language = "fr", locale = "fr-FR", gender = VoiceGender.FEMALE, speakerId = 0, referenceClip = "voices/estelle.wav",
                license = "CC BY 4.0 + CC0 (voix)", creditsRes = R.string.speech_credits_pocket_fr,
                noteRes = R.string.speech_note_pocket_fr,
            ),
            CatalogueVoice(
                id = "pocket-fr-fabien", packageId = POCKET_FR, nameRes = R.string.speech_voice_pocket_fr_fabien,
                language = "fr", locale = "fr-FR", gender = VoiceGender.MALE, speakerId = 0, referenceClip = "voices/fabien.wav",
                license = "CC BY 4.0 + CC0 (voix)", creditsRes = R.string.speech_credits_pocket_fr,
                noteRes = R.string.speech_note_pocket_fr,
            ),
            // French. Recommended: the two best candidates, one female (Kokoro) and one male (the only male French voice with a
            // sound licence story: Pierre of UPMC). No listening test has been run on them yet, and their notes say so.
            CatalogueVoice(
                id = "kokoro-fr-ff_siwis", packageId = KOKORO, nameRes = R.string.speech_voice_kokoro_fr_siwis,
                language = "fr", locale = "fr-FR", gender = VoiceGender.FEMALE, speakerId = 30, espeakLanguage = "fr",
                license = "Apache 2.0 + CC BY 4.0 (SIWIS)", creditsRes = R.string.speech_credits_kokoro_fr,
                noteRes = R.string.speech_note_kokoro_fr_siwis, recommended = true,
            ),
            CatalogueVoice(
                id = "piper-fr_FR-upmc-pierre", packageId = "piper-fr_FR-upmc-medium", nameRes = R.string.speech_voice_piper_fr_pierre,
                language = "fr", locale = "fr-FR", gender = VoiceGender.MALE, speakerId = 1,
                license = "CC BY-SA 4.0", creditsRes = R.string.speech_credits_piper_upmc,
                noteRes = R.string.speech_note_piper_fr_pierre, recommended = true,
            ),
            CatalogueVoice(
                id = "piper-fr_FR-siwis-medium", packageId = "piper-fr_FR-siwis-medium", nameRes = R.string.speech_voice_piper_fr_siwis,
                language = "fr", locale = "fr-FR", gender = VoiceGender.FEMALE, speakerId = 0,
                license = "CC BY 4.0", creditsRes = R.string.speech_credits_piper_siwis,
                noteRes = R.string.speech_note_piper_fr_siwis,
            ),
            CatalogueVoice(
                id = "piper-fr_FR-upmc-jessica", packageId = "piper-fr_FR-upmc-medium", nameRes = R.string.speech_voice_piper_fr_jessica,
                language = "fr", locale = "fr-FR", gender = VoiceGender.FEMALE, speakerId = 0,
                license = "CC BY-SA 4.0", creditsRes = R.string.speech_credits_piper_upmc,
                noteRes = R.string.speech_note_piper_fr_jessica,
            ),
            CatalogueVoice(
                id = "piper-fr_FR-tom-medium", packageId = "piper-fr_FR-tom-medium", nameRes = R.string.speech_voice_piper_fr_tom,
                language = "fr", locale = "fr-FR", gender = VoiceGender.MALE, speakerId = 0,
                license = "AGPL v3", creditsRes = R.string.speech_credits_piper_tom,
                noteRes = R.string.speech_note_piper_fr_tom,
            ),
            // English.
            CatalogueVoice(
                id = "kokoro-en-af_heart", packageId = KOKORO, nameRes = R.string.speech_voice_kokoro_en_heart,
                language = "en", locale = "en-US", gender = VoiceGender.FEMALE, speakerId = 3, espeakLanguage = "en-us",
                license = "Apache 2.0", creditsRes = R.string.speech_credits_kokoro_en, noteRes = R.string.speech_note_kokoro_en_heart,
            ),
            CatalogueVoice(
                id = "kokoro-en-af_bella", packageId = KOKORO, nameRes = R.string.speech_voice_kokoro_en_bella,
                language = "en", locale = "en-US", gender = VoiceGender.FEMALE, speakerId = 2, espeakLanguage = "en-us",
                license = "Apache 2.0", creditsRes = R.string.speech_credits_kokoro_en, noteRes = R.string.speech_note_kokoro_en_bella,
            ),
            CatalogueVoice(
                id = "kokoro-en-am_michael", packageId = KOKORO, nameRes = R.string.speech_voice_kokoro_en_michael,
                language = "en", locale = "en-US", gender = VoiceGender.MALE, speakerId = 16, espeakLanguage = "en-us",
                license = "Apache 2.0", creditsRes = R.string.speech_credits_kokoro_en, noteRes = R.string.speech_note_kokoro_en_michael,
            ),
            CatalogueVoice(
                id = "kokoro-en-bf_emma", packageId = KOKORO, nameRes = R.string.speech_voice_kokoro_en_emma,
                language = "en", locale = "en-GB", gender = VoiceGender.FEMALE, speakerId = 21, espeakLanguage = "en-gb-x-rp",
                license = "Apache 2.0", creditsRes = R.string.speech_credits_kokoro_en, noteRes = R.string.speech_note_kokoro_en_emma,
            ),
            CatalogueVoice(
                id = "kokoro-en-bm_george", packageId = KOKORO, nameRes = R.string.speech_voice_kokoro_en_george,
                language = "en", locale = "en-GB", gender = VoiceGender.MALE, speakerId = 26, espeakLanguage = "en-gb-x-rp",
                license = "Apache 2.0", creditsRes = R.string.speech_credits_kokoro_en, noteRes = R.string.speech_note_kokoro_en_george,
            ),
            CatalogueVoice(
                id = "piper-en_US-ljspeech-medium", packageId = "piper-en_US-ljspeech-medium", nameRes = R.string.speech_voice_piper_en_ljspeech,
                language = "en", locale = "en-US", gender = VoiceGender.FEMALE, speakerId = 0,
                license = "Domaine public", creditsRes = R.string.speech_credits_piper_ljspeech,
                noteRes = R.string.speech_note_piper_en_ljspeech,
            ),
            CatalogueVoice(
                id = "piper-en_US-john-medium", packageId = "piper-en_US-john-medium", nameRes = R.string.speech_voice_piper_en_john,
                language = "en", locale = "en-US", gender = VoiceGender.MALE, speakerId = 0,
                license = "Domaine public", creditsRes = R.string.speech_credits_piper_john, noteRes = R.string.speech_note_piper_en_john,
            ),
        )

    private val packagesById = packages.associateBy { it.id }
    private val voicesById = voices.associateBy { it.id }

    fun pack(id: String): ModelPackage? = packagesById[id]

    fun voice(id: String): CatalogueVoice? = voicesById[id]

    fun packageOf(voice: CatalogueVoice): ModelPackage? = packagesById[voice.packageId]

    fun voicesOf(packageId: String): List<CatalogueVoice> = voices.filter { it.packageId == packageId }
}
