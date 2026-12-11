package io.github.benidrissa.lectio.speech

import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.AudioAvailability
import io.github.benidrissa.lectio.model.VoiceEngine
import io.github.benidrissa.lectio.model.VoiceGender
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.model.VoiceStatus
import io.github.benidrissa.lectio.speech.catalog.EngineFamily
import io.github.benidrissa.lectio.speech.catalog.VoiceCatalogue
import io.github.benidrissa.lectio.speech.embedded.SherpaConfigs
import io.github.benidrissa.lectio.speech.system.GoogleVoices
import io.github.benidrissa.lectio.speech.system.Rejection
import io.github.benidrissa.lectio.speech.system.SystemVoiceCandidate
import io.github.benidrissa.lectio.speech.system.SystemVoiceNaming
import io.github.benidrissa.lectio.speech.system.SystemVoicePolicy
import io.github.benidrissa.lectio.speech.system.SystemVoiceVerdict
import io.github.benidrissa.lectio.speech.voices.SampleTexts
import io.github.benidrissa.lectio.speech.voices.VoiceCascade
import io.github.benidrissa.lectio.speech.voices.VoiceListBuilder
import io.github.benidrissa.lectio.speech.voices.VoiceListInputs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SystemVoicePolicyTest {
    private fun voice(
        engine: String = SystemVoicePolicy.GOOGLE_ENGINE,
        name: String = "fr-fr-x-vlf-local",
        locale: String = "fr-FR",
        quality: Int = 400,
        network: Boolean = false,
        notInstalled: Boolean = false,
    ) = SystemVoiceCandidate(engine, "Moteur", name, locale, quality, network, notInstalled)

    private fun judge(c: SystemVoiceCandidate) = SystemVoicePolicy.judge(c)

    @Test
    fun `robotic engines are refused whatever quality they declare`() {
        for (engine in listOf(
            "com.svox.pico",
            "com.svox.classic",
            "com.reecedunn.espeak",
            "com.googlecode.eyesfree.espeak",
            "org.espeak.ng",
            "edu.cmu.cs.speech.tts.flite",
            "com.ivona.tts",
            "com.acapelagroup.android.tts",
            "com.example.espeakport",
        )) {
            val v = judge(voice(engine = engine, name = "fr-FR-default", quality = 500))
            assertEquals(engine, SystemVoiceVerdict.Rejected(Rejection.ROBOTIC_ENGINE), v)
        }
    }

    @Test
    fun `a voice that needs the network is refused even if it is on the allow-list`() {
        assertEquals(SystemVoiceVerdict.Rejected(Rejection.NEEDS_NETWORK), judge(voice(name = "fr-fr-x-vlf-network", quality = 500, network = true)))
    }

    @Test
    fun `a Google voice of the allow-list is accepted and recommended, with its gender and number`() {
        val v = judge(voice(name = "fr-fr-x-vlf-local", quality = 300)) as SystemVoiceVerdict.Accepted
        assertTrue(v.recommended)
        assertEquals(VoiceGender.FEMALE, v.gender)
        assertEquals(3, v.ordinal)
        val m = judge(voice(name = "fr-fr-x-frd-local")) as SystemVoiceVerdict.Accepted
        assertEquals(VoiceGender.MALE, m.gender)
        assertEquals(1, m.ordinal)
        val b = judge(voice(name = "en-gb-x-gbb-local", locale = "en-GB")) as SystemVoiceVerdict.Accepted
        assertEquals(VoiceGender.MALE, b.gender)
        assertEquals(2, b.ordinal)
    }

    @Test
    fun `a voice of an unknown engine is accepted only by its declared quality, and never recommended`() {
        val good = judge(voice(engine = "com.samsung.SMT", name = "fr-FR-whatever", quality = 400)) as SystemVoiceVerdict.Accepted
        assertFalse(good.recommended)
        assertEquals(VoiceGender.UNKNOWN, good.gender)
        assertEquals(SystemVoiceVerdict.Rejected(Rejection.BELOW_QUALITY_BAR), judge(voice(engine = "com.samsung.SMT", name = "fr-FR-whatever", quality = 300)))
        assertEquals(SystemVoiceVerdict.Rejected(Rejection.BELOW_QUALITY_BAR), judge(voice(engine = "com.other.tts", name = "x", quality = 200)))
    }

    @Test
    fun `a Google voice that is not on the list needs a high declared quality`() {
        assertEquals(SystemVoiceVerdict.Rejected(Rejection.BELOW_QUALITY_BAR), judge(voice(name = "fr-fr-x-zzz-local", quality = 300)))
        val v = judge(voice(name = "fr-fr-x-zzz-local", quality = 400)) as SystemVoiceVerdict.Accepted
        assertFalse(v.recommended)
    }

    @Test
    fun `the default US voice, rated only normal by its source, is not allow-listed`() {
        assertFalse("en-us-x-sfg" in GoogleVoices.allowListedKeys)
        assertEquals(SystemVoiceVerdict.Rejected(Rejection.BELOW_QUALITY_BAR), judge(voice(name = "en-us-x-sfg-local", locale = "en-US", quality = 300)))
    }

    @Test
    fun `the newer naming with the gender inside the name is understood and its gender wins`() {
        val v = judge(voice(name = "fr-fr-x-vlf#male_1-local", quality = 400)) as SystemVoiceVerdict.Accepted
        assertTrue(v.recommended)
        assertEquals(VoiceGender.MALE, v.gender)
        assertEquals(1, v.ordinal)
        val f = judge(voice(name = "fr-fr-x-zzz#female_2-local", quality = 400)) as SystemVoiceVerdict.Accepted
        assertFalse(f.recommended)
        assertEquals(VoiceGender.FEMALE, f.gender)
        assertEquals(2, f.ordinal)
    }

    @Test
    fun `the allow-list holds the voices of French and English, each once`() {
        val keys = GoogleVoices.allowListedKeys
        for (k in listOf("fr-fr-x-vlf", "fr-fr-x-frc", "fr-fr-x-fra", "fr-fr-x-frb", "fr-fr-x-frd", "fr-ca-x-caa", "en-us-x-iog", "en-gb-x-rjs")) assertTrue(k, k in keys)
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(keys.all { Regex("[a-z]{2}-[a-z]{2}-x-[a-z0-9]{3}").matches(it) })
    }

    @Test
    fun `voice ids are parsed back`() {
        val id = SystemVoiceNaming.id("com.google.android.tts", "fr-fr-x-vlf-local")
        assertEquals("com.google.android.tts" to "fr-fr-x-vlf-local", SystemVoiceNaming.parseId(id))
        assertEquals("a.b" to "c:d", SystemVoiceNaming.parseId(SystemVoiceNaming.id("a.b", "c:d")))
        assertNull(SystemVoiceNaming.parseId("kokoro-fr-ff_siwis"))
        assertTrue(SystemVoiceNaming.isSystemId(id))
        assertFalse(SystemVoiceNaming.isSystemId("kokoro-fr-ff_siwis"))
    }

    @Test
    fun `languages are reduced to two letters`() {
        assertEquals("fr", SystemVoiceNaming.language("fr-CA"))
        assertEquals("fr", SystemVoiceNaming.language("fra"))
        assertEquals("en", SystemVoiceNaming.language("en_GB"))
        assertEquals("fr", SystemVoiceNaming.language("fr"))
    }

    @Test
    fun `languages are shown in French, with the region only when it matters`() {
        assertEquals("français", SystemVoiceNaming.languageLabel("fr-FR"))
        assertEquals("français (Canada)", SystemVoiceNaming.languageLabel("fr-CA"))
        assertEquals("anglais (Royaume-Uni)", SystemVoiceNaming.languageLabel("en-GB"))
        assertEquals("allemand", SystemVoiceNaming.languageLabel("de-DE"))
    }
}

class VoiceCatalogueTest {
    @Test
    fun `ids are unique and every voice has a package`() {
        assertEquals(VoiceCatalogue.voices.size, VoiceCatalogue.voices.map { it.id }.toSet().size)
        assertEquals(VoiceCatalogue.packages.size, VoiceCatalogue.packages.map { it.id }.toSet().size)
        for (v in VoiceCatalogue.voices) assertNotNull(v.id, VoiceCatalogue.packageOf(v))
        for (p in VoiceCatalogue.packages) assertTrue(p.id, VoiceCatalogue.voicesOf(p.id).isNotEmpty())
    }

    @Test
    fun `sizes, checksums, licences and files are all there`() {
        for (p in VoiceCatalogue.packages) {
            assertTrue(p.id, p.archiveBytes > 1_000_000 && p.unpackedBytes >= p.archiveBytes / 2)
            assertTrue(p.id, Regex("[0-9a-f]{64}").matches(p.sha256))
            val host =
                if (p.family == EngineFamily.POCKET) VoiceCatalogue.POCKET_BASE + "/" else "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/"
            assertTrue(p.id, p.url.startsWith(host) && p.url.endsWith(".tar.bz2"))
            assertEquals(p.url.substringAfterLast('/'), p.archiveRoot + ".tar.bz2")
            assertTrue(p.id, p.modelFile in p.requiredFiles && p.tokensFile in p.requiredFiles)
            if (p.family == EngineFamily.POCKET) {
                val files = p.pocket
                assertNotNull(p.id, files)
                with(files!!) {
                    for (f in listOf(lmMain, lmFlow, encoder, decoder, textConditioner, vocab, tokenScores)) assertTrue(f, f in p.requiredFiles)
                }
            } else {
                assertTrue(p.id, p.requiredFiles.any { it == "${p.dataDir}/phontab" })
            }
            assertTrue(p.id, p.sampleRate in 16_000..48_000)
            if (p.family == EngineFamily.KOKORO) {
                assertNotNull(p.voicesFile)
                assertTrue(p.id, p.voicesFile in p.requiredFiles && p.lexicons.all { it in p.requiredFiles })
            }
        }
        for (v in VoiceCatalogue.voices) {
            assertTrue(v.id, v.license.isNotBlank())
            assertTrue(v.id, v.creditsRes != 0 && v.noteRes != 0 && v.nameRes != 0)
            assertTrue(v.id, v.speakerId >= 0)
            assertTrue(v.id, v.language.length == 2 && v.locale.startsWith(v.language))
            assertTrue(v.id, v.gender != VoiceGender.UNKNOWN)
            val pack = VoiceCatalogue.packageOf(v)
            if (pack?.family == EngineFamily.KOKORO) assertTrue("${v.id} needs its espeak language", v.espeakLanguage.isNotBlank())
            if (pack?.family == EngineFamily.POCKET) {
                assertTrue("${v.id} needs its recording", v.referenceClip.endsWith(".wav") && v.referenceClip in pack.requiredFiles)
            } else {
                assertEquals(v.id, "", v.referenceClip)
            }
        }
    }

    @Test
    fun `the checksums are the ones of the release`() {
        // From the release's own checksum.txt, read on 2026-12-07.
        val expected =
            mapOf(
                "piper-fr_FR-siwis-medium" to "375909aa30842b3a4efa10b1beb1d761af792960ae6873b4d53889f96c66195b",
                "piper-fr_FR-upmc-medium" to "e9830a331a16f6cc5ef3116a287065e015d3495c3f56b974889a266da7f89a7f",
                "piper-fr_FR-tom-medium" to "3d8258ef8466b5d5f2cc46c06e1415d3d01c9cbaeed8b6d5b3d152073672472c",
                "kokoro-multi-lang-v1_0-int8" to "72c347230107ef8a31098ec4d468a605244beef5f1ed00db97efa13518800653",
                // Not from a checksum file (the Hugging Face repository has none): sha256sum of the download of 2026-12-11.
                "pocket-fr-int8" to "e8ade9d1043dfec6e5d0e85770171cf5363d2def53196e9c19dbb1624095f9ef",
            )
        for ((id, sha) in expected) assertEquals(id, sha, VoiceCatalogue.pack(id)?.sha256)
    }

    @Test
    fun `French and English are offered, with a woman and a man in French`() {
        val french = VoiceCatalogue.voices.filter { it.language == "fr" }
        assertTrue(french.any { it.gender == VoiceGender.FEMALE })
        assertTrue(french.any { it.gender == VoiceGender.MALE })
        assertTrue(VoiceCatalogue.voices.any { it.language == "en" })
    }

    @Test
    fun `exactly two voices are recommended, a French woman and a French man`() {
        val recommended = VoiceCatalogue.voices.filter { it.recommended }
        assertEquals(2, recommended.size)
        assertTrue(recommended.all { it.language == "fr" })
        assertEquals(setOf(VoiceGender.FEMALE, VoiceGender.MALE), recommended.map { it.gender }.toSet())
    }

    @Test
    fun `the speaker numbers of Kokoro are those of the model's own metadata`() {
        // Read from the metadata of kokoro-int8-multi-lang-v1_0/model.int8.onnx ("id2speaker").
        val expected = mapOf("kokoro-fr-ff_siwis" to 30, "kokoro-en-af_heart" to 3, "kokoro-en-af_bella" to 2, "kokoro-en-am_michael" to 16, "kokoro-en-bf_emma" to 21, "kokoro-en-bm_george" to 26)
        for ((id, sid) in expected) assertEquals(id, sid, VoiceCatalogue.voice(id)?.speakerId)
        assertEquals(1, VoiceCatalogue.voice("piper-fr_FR-upmc-pierre")?.speakerId)
        assertEquals(0, VoiceCatalogue.voice("piper-fr_FR-upmc-jessica")?.speakerId)
    }

    @Test
    fun `the Piper configuration points at the model, the tokens and the espeak data`() {
        val voice = VoiceCatalogue.voice("piper-fr_FR-upmc-pierre")!!
        val pack = VoiceCatalogue.packageOf(voice)!!
        val config = SherpaConfigs.configFor(pack, voice, File("/data/voices/${pack.id}"), 3)
        val vits = config.model.vits
        assertEquals("/data/voices/piper-fr_FR-upmc-medium/fr_FR-upmc-medium.onnx", vits.model)
        assertEquals("/data/voices/piper-fr_FR-upmc-medium/tokens.txt", vits.tokens)
        assertEquals("/data/voices/piper-fr_FR-upmc-medium/espeak-ng-data", vits.dataDir)
        assertEquals(3, config.model.numThreads)
        assertEquals("cpu", config.model.provider)
        assertEquals("", config.model.kokoro.model)
        assertEquals(1, config.maxNumSentences)
    }

    @Test
    fun `the Pocket configuration names its seven files and nothing of the other families`() {
        val voice = VoiceCatalogue.voice("pocket-fr-fabien")!!
        val pack = VoiceCatalogue.packageOf(voice)!!
        val config = SherpaConfigs.configFor(pack, voice, File("/d/p"), 4)
        val p = config.model.pocket
        assertEquals("/d/p/lm_main.int8.onnx", p.lmMain)
        assertEquals("/d/p/lm_flow.int8.onnx", p.lmFlow)
        assertEquals("/d/p/encoder.onnx", p.encoder)
        assertEquals("/d/p/decoder.onnx", p.decoder)
        assertEquals("/d/p/text_conditioner.onnx", p.textConditioner)
        assertEquals("/d/p/vocab.json", p.vocabJson)
        assertEquals("/d/p/token_scores.json", p.tokenScoresJson)
        assertEquals(4, config.model.numThreads)
        assertEquals("", config.model.vits.model)
        assertEquals("", config.model.kokoro.model)
        assertEquals("voices/fabien.wav", voice.referenceClip)
    }

    @Test
    fun `the Kokoro configuration names the lexicons, the espeak data and the language of the voice`() {
        val voice = VoiceCatalogue.voice("kokoro-fr-ff_siwis")!!
        val pack = VoiceCatalogue.packageOf(voice)!!
        val config = SherpaConfigs.configFor(pack, voice, File("/d/k"), 4)
        val k = config.model.kokoro
        assertEquals("/d/k/model.int8.onnx", k.model)
        assertEquals("/d/k/voices.bin", k.voices)
        assertEquals("/d/k/tokens.txt", k.tokens)
        assertEquals("/d/k/espeak-ng-data", k.dataDir)
        assertEquals("/d/k/lexicon-us-en.txt,/d/k/lexicon-zh.txt", k.lexicon)
        assertEquals("fr", k.lang)
        assertEquals("", config.model.vits.model)
    }
}

class VoiceListTest {
    private fun candidate(
        engine: String = SystemVoicePolicy.GOOGLE_ENGINE,
        name: String,
        locale: String,
        quality: Int = 400,
        network: Boolean = false,
        notInstalled: Boolean = false,
    ) = SystemVoiceCandidate(engine, "Moteur $engine", name, locale, quality, network, notInstalled)

    private fun build(inputs: VoiceListInputs, settings: AppSettings = AppSettings()) = VoiceListBuilder.build(inputs, settings, FakeTexts)

    @Test
    fun `robotic, network and low quality voices never appear`() {
        val list =
            build(
                VoiceListInputs(
                    system =
                        listOf(
                            candidate(engine = "com.svox.pico", name = "fr-FR-language", locale = "fr-FR", quality = 500),
                            candidate(name = "fr-fr-x-vlf-network", locale = "fr-FR", network = true),
                            candidate(engine = "com.samsung.SMT", name = "fr-FR-SMT", locale = "fr-FR", quality = 300),
                            candidate(name = "fr-fr-x-vlf-local", locale = "fr-FR"),
                        ),
                ),
            )
        val system = list.filter { it.engine == VoiceEngine.SYSTEM }
        assertEquals(listOf("sys:com.google.android.tts:fr-fr-x-vlf-local"), system.map { it.id })
        assertTrue(system.single().recommended)
        assertEquals(VoiceGender.FEMALE, system.single().gender)
        assertEquals("fr", system.single().language)
        assertEquals("fr-FR", system.single().locale)
        assertEquals(VoiceStatus.READY, system.single().status)
    }

    @Test
    fun `a voice whose data is missing is listed as not installed, for French and English only`() {
        val list =
            build(
                VoiceListInputs(
                    system =
                        listOf(
                            candidate(name = "fr-fr-x-frd-local", locale = "fr-FR", notInstalled = true),
                            candidate(name = "de-de-x-deb-local", locale = "de-DE", notInstalled = true),
                            candidate(name = "de-de-x-dea-local", locale = "de-DE"),
                        ),
                ),
            )
        val byId = list.associateBy { it.id }
        assertEquals(VoiceStatus.NOT_INSTALLED, byId["sys:com.google.android.tts:fr-fr-x-frd-local"]?.status)
        assertNull(byId["sys:com.google.android.tts:de-de-x-deb-local"])
        assertEquals(VoiceStatus.READY, byId["sys:com.google.android.tts:de-de-x-dea-local"]?.status)
    }

    @Test
    fun `voices that the sources do not number get a number of their own`() {
        val list =
            build(
                VoiceListInputs(
                    system =
                        listOf(
                            candidate(engine = "com.other.tts", name = "b-voice", locale = "fr-FR"),
                            candidate(engine = "com.other.tts", name = "a-voice", locale = "fr-FR"),
                        ),
                ),
            )
        val names = list.filter { it.engine == VoiceEngine.SYSTEM }.associate { it.id.substringAfterLast(':') to it.name }
        assertTrue(names.getValue("a-voice").contains("1"))
        assertTrue(names.getValue("b-voice").contains("2"))
    }

    @Test
    fun `the catalogue is listed with the state of each model`() {
        val pack = VoiceCatalogue.pack("kokoro-multi-lang-v1_0-int8")!!
        val siwis = VoiceCatalogue.pack("piper-fr_FR-siwis-medium")!!
        val tom = VoiceCatalogue.pack("piper-fr_FR-tom-medium")!!
        val list =
            build(
                VoiceListInputs(
                    installedPackages = setOf(pack.id),
                    downloading = mapOf(siwis.id to 0.4f),
                    failures = mapOf(tom.id to "Echec."),
                    realTimeFactors = mapOf("kokoro-fr-ff_siwis" to 0.6f),
                ),
            )
        val byId = list.associateBy { it.id }
        val kokoro = byId.getValue("kokoro-fr-ff_siwis")
        assertEquals(VoiceStatus.READY, kokoro.status)
        assertEquals(0.6f, kokoro.realTimeFactor)
        assertEquals(VoiceStatus.READY, byId.getValue("kokoro-en-af_heart").status) // same model, same download
        val downloading = byId.getValue("piper-fr_FR-siwis-medium")
        assertEquals(VoiceStatus.DOWNLOADING, downloading.status)
        assertEquals(0.4f, downloading.downloadProgress)
        assertNull(kokoro.downloadProgress)
        val missing = byId.getValue("piper-fr_FR-tom-medium")
        assertEquals(VoiceStatus.NOT_DOWNLOADED, missing.status)
        assertTrue(missing.note.orEmpty().startsWith("Echec."))
        assertEquals(tom.archiveBytes, missing.sizeBytes)
        assertEquals("AGPL v3", missing.license)
        assertTrue(missing.credits.orEmpty().isNotBlank())
        assertEquals(VoiceEngine.EMBEDDED, missing.engine)
    }

    @Test
    fun `only the allow-listed voices of the phone and the two best candidates are recommended`() {
        val list = build(VoiceListInputs(system = listOf(candidate(name = "fr-fr-x-zzz-local", locale = "fr-FR", quality = 400), candidate(name = "fr-fr-x-vlf-local", locale = "fr-FR"))))
        val recommended = list.filter { it.recommended }.map { it.id }.toSet()
        assertEquals(setOf("sys:com.google.android.tts:fr-fr-x-vlf-local", "kokoro-fr-ff_siwis", "piper-fr_FR-upmc-pierre"), recommended)
    }

    @Test
    fun `validated follows the settings`() {
        val list =
            build(
                VoiceListInputs(system = listOf(candidate(name = "fr-fr-x-vlf-local", locale = "fr-FR"))),
                AppSettings(validatedVoices = setOf("kokoro-fr-ff_siwis")),
            )
        assertTrue(list.single { it.id == "kokoro-fr-ff_siwis" }.validated)
        assertFalse(list.single { it.id == "piper-fr_FR-tom-medium" }.validated)
    }

    @Test
    fun `French comes first, the phone's voices before downloads, ready ones first`() {
        val list =
            build(
                VoiceListInputs(
                    system = listOf(candidate(name = "en-gb-x-rjs-local", locale = "en-GB"), candidate(name = "fr-fr-x-vlf-local", locale = "fr-FR"), candidate(name = "de-de-x-dea-local", locale = "de-DE")),
                    installedPackages = setOf("piper-fr_FR-tom-medium"),
                ),
            )
        assertEquals("fr", list.first().language)
        assertEquals(VoiceEngine.SYSTEM, list.first().engine)
        val languages = list.map { it.language }
        assertEquals(languages.sortedBy { if (it == "fr") 0 else if (it == "en") 1 else 2 }, languages)
        val frenchEmbedded = list.filter { it.language == "fr" && it.engine == VoiceEngine.EMBEDDED }
        assertTrue(frenchEmbedded.first().recommended)
    }
}

class VoiceCascadeTest {
    private fun voice(id: String, language: String = "fr", status: VoiceStatus = VoiceStatus.READY, engine: VoiceEngine = VoiceEngine.SYSTEM) =
        VoiceInfo(id = id, engine = engine, name = id, language = language, locale = language, status = status)

    @Test
    fun `a chosen, accepted and ready voice means the audio is ready`() {
        val voices = listOf(voice("a"), voice("b"))
        val s = AppSettings(selectedVoices = mapOf("fr" to "a"), validatedVoices = setOf("a"))
        assertEquals(AudioAvailability.READY, VoiceCascade.availability(voices, s, "fr"))
        assertEquals("a", VoiceCascade.selected(voices, s, "fr")?.id)
    }

    @Test
    fun `good voices without any accepted one need a listening test`() {
        val voices = listOf(voice("a"), voice("b"))
        assertEquals(AudioAvailability.NEEDS_VALIDATION, VoiceCascade.availability(voices, AppSettings(), "fr"))
        // Chosen but never listened to: still not usable.
        val chosenOnly = AppSettings(selectedVoices = mapOf("fr" to "a"))
        assertEquals(AudioAvailability.NEEDS_VALIDATION, VoiceCascade.availability(voices, chosenOnly, "fr"))
        assertNull(VoiceCascade.selected(voices, chosenOnly, "fr"))
    }

    @Test
    fun `no good voice at all means a download is needed`() {
        val voices = listOf(voice("a", status = VoiceStatus.NOT_DOWNLOADED, engine = VoiceEngine.EMBEDDED), voice("b", status = VoiceStatus.NOT_INSTALLED), voice("c", language = "en"))
        assertEquals(AudioAvailability.NEEDS_DOWNLOAD, VoiceCascade.availability(voices, AppSettings(), "fr"))
        assertEquals(AudioAvailability.NEEDS_DOWNLOAD, VoiceCascade.availability(emptyList(), AppSettings(), "fr"))
        // A language with no voice anywhere.
        assertEquals(AudioAvailability.NEEDS_DOWNLOAD, VoiceCascade.availability(voices, AppSettings(), "ja"))
    }

    @Test
    fun `a chosen voice that is no longer ready is not used, and no other one is taken instead`() {
        val voices = listOf(voice("a", status = VoiceStatus.NOT_DOWNLOADED, engine = VoiceEngine.EMBEDDED), voice("b"))
        val s = AppSettings(selectedVoices = mapOf("fr" to "a"), validatedVoices = setOf("a", "b"))
        assertNull(VoiceCascade.selected(voices, s, "fr"))
        assertEquals(AudioAvailability.NEEDS_VALIDATION, VoiceCascade.availability(voices, s, "fr"))
    }

    @Test
    fun `the language of the document is matched on its two letters`() {
        val voices = listOf(voice("a"))
        val s = AppSettings(selectedVoices = mapOf("fr" to "a"), validatedVoices = setOf("a"))
        assertEquals("a", VoiceCascade.selected(voices, s, "fr-CA")?.id)
        assertNull(VoiceCascade.selected(voices, s, "en"))
    }

    @Test
    fun `every sample sentence exists and the French one is the one of the brief`() {
        assertEquals(
            "Voici un extrait pour juger cette voix. Le survol aide à retenir les idées principales d'un texte, mais pas ses détails.",
            SampleTexts.sample("fr"),
        )
        for (l in listOf("fr", "en", "es", "de", "it", "pt", "nl", "ja")) assertTrue(SampleTexts.sample(l).length > 30)
        assertTrue(SampleTexts.benchmark("fr").length > 100)
        assertTrue(SampleTexts.benchmark("en").length > 100)
    }
}
