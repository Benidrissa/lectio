package io.github.benidrissa.lectio.feature.settings

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AiModelInfo
import io.github.benidrissa.lectio.model.AiPreference
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.Evidence
import io.github.benidrissa.lectio.model.EvidenceLevel
import io.github.benidrissa.lectio.model.PronunciationEntry
import io.github.benidrissa.lectio.model.Reference
import io.github.benidrissa.lectio.model.Technique
import io.github.benidrissa.lectio.model.VoiceEngine
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.model.VoiceStatus
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The decisions of the settings screens that need no Android. */
class SettingsLogicTest {
    private fun voice(id: String, language: String, status: VoiceStatus, recommended: Boolean = false, engine: VoiceEngine = VoiceEngine.EMBEDDED) =
        VoiceInfo(id, engine, id, language, "$language-XX", status = status, recommended = recommended)

    @Test
    fun `voices are grouped French first, then English, then the others by name`() {
        val groups =
            groupVoices(
                listOf(
                    voice("es", "es", VoiceStatus.READY),
                    voice("en", "en", VoiceStatus.READY),
                    voice("de", "de", VoiceStatus.READY),
                    voice("fr", "fr", VoiceStatus.READY),
                ),
            )
        // "Allemand" comes before "Espagnol".
        assertEquals(listOf("fr", "en", "de", "es"), groups.map { it.language })
    }

    @Test
    fun `French is always a group, even without any voice, so that its lack is said plainly`() {
        val groups = groupVoices(listOf(voice("en", "en", VoiceStatus.READY)))
        assertEquals(listOf("fr", "en"), groups.map { it.language })
        assertTrue(groups.first().voices.isEmpty())
        assertFalse(groups.first().hasReadyVoice)
        assertEquals(listOf("fr"), groupVoices(emptyList()).map { it.language })
    }

    @Test
    fun `ready voices come first, then recommended ones, and the repository order is otherwise kept`() {
        val group =
            groupVoices(
                listOf(
                    voice("a-download", "fr", VoiceStatus.NOT_DOWNLOADED),
                    voice("b-install", "fr", VoiceStatus.NOT_INSTALLED, recommended = true),
                    voice("c-ready", "fr", VoiceStatus.READY),
                    voice("d-ready-recommended", "fr", VoiceStatus.READY, recommended = true),
                    voice("e-downloading", "fr", VoiceStatus.DOWNLOADING),
                ),
            ).first()
        assertEquals(listOf("d-ready-recommended", "c-ready", "e-downloading", "a-download", "b-install"), group.voices.map { it.id })
        assertTrue(group.hasReadyVoice)
        assertTrue(group.canGetVoice)
    }

    @Test
    fun `a group knows whether something can still be downloaded or installed`() {
        assertFalse(LanguageGroup("fr", listOf(voice("a", "fr", VoiceStatus.READY))).canGetVoice)
        assertTrue(LanguageGroup("fr", listOf(voice("a", "fr", VoiceStatus.NOT_INSTALLED))).canGetVoice)
        assertFalse(LanguageGroup("fr", emptyList()).canGetVoice)
    }

    @Test
    fun `languages are named in French with a capital`() {
        assertEquals("Français", languageName("fr"))
        assertEquals("Anglais", languageName("en"))
        assertEquals("Espagnol", languageName("es"))
        // A code that means nothing stays as it is.
        assertEquals("zz", languageName("zz"))
    }

    @Test
    fun `speed is judged against real time`() {
        assertEquals(SpeedVerdict.UNKNOWN, speedVerdict(null))
        assertEquals(SpeedVerdict.UNKNOWN, speedVerdict(0f))
        assertEquals(SpeedVerdict.UNKNOWN, speedVerdict(Float.NaN))
        assertEquals(SpeedVerdict.FASTER, speedVerdict(0.4f))
        assertEquals(SpeedVerdict.FASTER, speedVerdict(0.99f))
        assertEquals(SpeedVerdict.SLOWER, speedVerdict(1f))
        assertEquals(SpeedVerdict.SLOWER, speedVerdict(2.5f))
    }

    @Test
    fun `sizes are whole megabytes below a gigabyte and gigabytes with a comma above`() {
        assertEquals(SizeText.Megabytes(63), sizeText(63_000_000))
        assertEquals(SizeText.Megabytes(331), sizeText(330_600_000))
        assertEquals(SizeText.Megabytes(1), sizeText(10_000))
        assertEquals(SizeText.Gigabytes("2,6"), sizeText(2_580_000_000))
        assertEquals(SizeText.Gigabytes("2"), sizeText(2_000_000_000))
        assertEquals(SizeText.Gigabytes("1,6"), sizeText(1_600_000_000))
    }

    private val model = AiModelInfo("m", "Modèle", 1_000_000, "Apache 2.0", "", 6)

    @Test
    fun `the active engine follows the preference and what is ready`() {
        val cloudReady = AiStatus(localSupported = true, cloudKeySet = true, cloudConsent = true)
        val localReady = AiStatus(localSupported = true, installedModel = model)

        assertEquals(AiEngineKind.RULES, activeEngine(AiStatus()))
        assertEquals(AiEngineKind.LOCAL_MODEL, activeEngine(localReady))
        assertEquals(AiEngineKind.CLOUD, activeEngine(cloudReady))
        // On the phone first, when both are ready.
        assertEquals(AiEngineKind.LOCAL_MODEL, activeEngine(localReady.copy(cloudKeySet = true, cloudConsent = true)))
        assertEquals(AiEngineKind.RULES, activeEngine(localReady.copy(preference = AiPreference.RULES_ONLY)))
        assertEquals(AiEngineKind.CLOUD, activeEngine(cloudReady.copy(preference = AiPreference.CLOUD)))
        assertEquals(AiEngineKind.LOCAL_MODEL, activeEngine(localReady.copy(preference = AiPreference.LOCAL_ONLY)))
    }

    @Test
    fun `a model that this phone cannot run is never the active engine`() {
        assertEquals(AiEngineKind.RULES, activeEngine(AiStatus(localSupported = false, installedModel = model)))
    }

    @Test
    fun `the cloud needs both the key and the agreement`() {
        assertEquals(AiEngineKind.RULES, activeEngine(AiStatus(cloudKeySet = true)))
        assertEquals(AiEngineKind.RULES, activeEngine(AiStatus(cloudConsent = true)))
        assertEquals(AiEngineKind.RULES, activeEngine(AiStatus(cloudKeySet = true, preference = AiPreference.CLOUD)))
    }

    @Test
    fun `the interface says when the rules take over from the engine that was asked for`() {
        assertEquals(Fallback.NONE, fallbackOf(AiStatus()))
        assertEquals(Fallback.NO_LOCAL_MODEL, fallbackOf(AiStatus(preference = AiPreference.LOCAL_ONLY)))
        assertEquals(Fallback.NONE, fallbackOf(AiStatus(localSupported = true, installedModel = model, preference = AiPreference.LOCAL_ONLY)))
        assertEquals(Fallback.NO_CLOUD, fallbackOf(AiStatus(cloudKeySet = true, preference = AiPreference.CLOUD)))
        assertEquals(Fallback.NONE, fallbackOf(AiStatus(cloudKeySet = true, cloudConsent = true, preference = AiPreference.CLOUD)))
        assertEquals(Fallback.NONE, fallbackOf(AiStatus(preference = AiPreference.RULES_ONLY)))
    }

    @Test
    fun `sliders move in tenths and the reading speed in tens`() {
        assertEquals(1.2f, roundToTenth(1.2000001f), 0f)
        assertEquals(0.8f, roundToTenth(0.79999f), 0f)
        assertEquals(11, sliderSteps(FONT_SCALE_MIN, FONT_SCALE_MAX, 0.1f))
        assertEquals(7, sliderSteps(LINE_SPACING_MIN, LINE_SPACING_MAX, 0.1f))
        assertEquals(230, roundWordsPerMinute(232f))
        assertEquals(240, roundWordsPerMinute(236f))
        assertEquals(150, roundWordsPerMinute(100f))
        assertEquals(350, roundWordsPerMinute(999f))
        assertEquals("1,5", frenchDecimal(1.5f))
    }

    @Test
    fun `the reminder hours belong to a period of the day`() {
        assertEquals(DayPeriod.NIGHT, periodOf(0))
        assertEquals(DayPeriod.NIGHT, periodOf(5))
        assertEquals(DayPeriod.MORNING, periodOf(6))
        assertEquals(DayPeriod.MORNING, periodOf(11))
        assertEquals(DayPeriod.MIDDAY, periodOf(12))
        assertEquals(DayPeriod.AFTERNOON, periodOf(14))
        assertEquals(DayPeriod.EVENING, periodOf(18))
        assertEquals(DayPeriod.EVENING, periodOf(21))
        assertEquals(DayPeriod.NIGHT, periodOf(22))
        assertEquals(DayPeriod.NIGHT, periodOf(23))
        // Out of range hours do not crash.
        assertEquals(DayPeriod.NIGHT, periodOf(-3))
        assertEquals(DayPeriod.NIGHT, periodOf(99))
    }

    @Test
    fun `a pronunciation needs both forms and is cleaned`() {
        assertNull(cleanEntry(0, "", "i-r-m", null))
        assertNull(cleanEntry(0, "IRM", "   ", null))
        val entry = cleanEntry(4, "  IRM ", " i-r-m  ", "")
        assertEquals(PronunciationEntry(id = 4, written = "IRM", spoken = "i-r-m", language = null), entry)
        assertEquals("fr", cleanEntry(0, "IRM", "i-r-m", "fr")?.language)
    }

    @Test
    fun `the dictionary is listed alphabetically without regard to case`() {
        val sorted =
            listOf(
                PronunciationEntry(1, "zèbre", "zèbre"),
                PronunciationEntry(2, "Dunlosky", "Dun-los-ki"),
                PronunciationEntry(3, "ARN", "a-r-n"),
                PronunciationEntry(4, "irm", "i-r-m"),
            ).inDictionaryOrder()
        assertEquals(listOf("ARN", "Dunlosky", "irm", "zèbre"), sorted.map { it.written })
    }

    @Test
    fun `a backup password must be long enough and typed twice the same`() {
        assertEquals(PasswordProblem.TOO_SHORT, passwordProblem("", ""))
        assertEquals(PasswordProblem.TOO_SHORT, passwordProblem("court", "court"))
        assertEquals(PasswordProblem.TOO_SHORT, passwordProblem("1234567", "1234567"))
        assertEquals(PasswordProblem.MISMATCH, passwordProblem("12345678", "12345679"))
        assertEquals(PasswordProblem.MISMATCH, passwordProblem("12345678", ""))
        assertNull(passwordProblem("12345678", "12345678"))
        assertNull(passwordProblem("une phrase de passe assez longue", "une phrase de passe assez longue"))
    }

    @Test
    fun `the suggested backup name carries the date and the lectio extension`() {
        assertEquals("lectio-sauvegarde-2026-12-07.lectio", backupFileName(LocalDate.of(2026, 12, 7)))
        assertEquals("lectio-sauvegarde-2027-01-02.lectio", backupFileName(LocalDate.of(2027, 1, 2)))
    }

    @Test
    fun `the sources keep the order of the design and resolve each reference`() {
        val refs = listOf(Reference("a", "A"), Reference("b", "B", "https://example.org"), Reference("orphan", "Orphan"))
        val data =
            sourcesOf(
                evidence = { t ->
                    Evidence(t, EvidenceLevel.HIGH, "", "résumé ${t.name}", "mise en garde", if (t == Technique.SKIM) listOf("a", "missing", "a") else listOf("b"))
                },
                references = refs,
                limits = listOf("Limite"),
            )
        assertEquals(
            listOf(Technique.SKIM, Technique.PREQUESTIONS, Technique.RECALL, Technique.SPACED_REVIEW, Technique.FULL_ROUTINE, Technique.LISTENING),
            data.techniques.map { it.first.technique },
        )
        // A missing id is skipped, and a repeated one shown once.
        assertEquals(listOf("a"), data.techniques.first().second.map { it.id })
        assertEquals(listOf("b"), data.techniques.last().second.map { it.id })
        // A source that no technique cites is not lost.
        assertEquals(listOf("orphan"), data.others.map { it.id })
        assertEquals(listOf("Limite"), data.limits)
    }
}
