package io.github.benidrissa.lectio.speech

import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.AudioAvailability
import io.github.benidrissa.lectio.model.VoiceEngine
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.model.VoiceStatus
import io.github.benidrissa.lectio.speech.voices.VoiceCascade
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule the reader, the player and the reviews share: a known language is itself and never falls back to another voice; an
 * unknown one ("und", blank) is read by the only chosen voice, and the person is asked when there are several.
 */
class VoiceLanguageRuleTest {
    private fun voice(id: String, language: String = "fr", status: VoiceStatus = VoiceStatus.READY) =
        VoiceInfo(id = id, engine = VoiceEngine.SYSTEM, name = id, language = language, locale = language, status = status)

    private val frenchVoice = voice("fr-voice")
    private val englishVoice = voice("en-voice", language = "en")

    private fun settings(vararg chosen: Pair<String, String>, validated: Set<String> = chosen.map { it.second }.toSet()) =
        AppSettings(selectedVoices = chosen.toMap(), validatedVoices = validated)

    private val frenchOnly = settings("fr" to "fr-voice")

    @Test
    fun `a French voice reads a French text`() {
        val voices = listOf(frenchVoice)
        val r = VoiceCascade.readiness(voices, frenchOnly, "fr")
        assertEquals(AudioAvailability.READY, r.availability)
        assertEquals("fr", r.language)
        assertEquals(listOf("fr"), r.chosenLanguages)
        assertFalse(r.chosenVoiceMissing)
        assertEquals("fr-voice", VoiceCascade.selected(voices, frenchOnly, "fr")?.id)
    }

    @Test
    fun `an unknown language is read by the only chosen voice`() {
        val voices = listOf(frenchVoice)
        for (unknown in listOf("und", "", "  ")) {
            val r = VoiceCascade.readiness(voices, frenchOnly, unknown)
            assertEquals(unknown, AudioAvailability.READY, r.availability)
            assertEquals(unknown, "fr", r.language)
            assertEquals(unknown, "fr-voice", VoiceCascade.selected(voices, frenchOnly, unknown)?.id)
            assertEquals(unknown, "fr", VoiceCascade.resolveLanguage(frenchOnly, unknown))
        }
    }

    @Test
    fun `a known language never falls back to the voice of another one`() {
        val voices = listOf(frenchVoice)
        val r = VoiceCascade.readiness(voices, frenchOnly, "en")
        assertTrue(r.availability != AudioAvailability.READY)
        assertEquals("en", r.language)
        assertEquals(listOf("fr"), r.chosenLanguages)
        assertFalse(r.chosenVoiceMissing)
        assertNull(VoiceCascade.selected(voices, frenchOnly, "en"))
        assertEquals("en", VoiceCascade.resolveLanguage(frenchOnly, "en"))
    }

    @Test
    fun `a known language with good voices but none chosen needs a listening test, with none at all a download`() {
        val withEnglish = listOf(frenchVoice, englishVoice)
        assertEquals(AudioAvailability.NEEDS_VALIDATION, VoiceCascade.readiness(withEnglish, frenchOnly, "en").availability)
        assertEquals(AudioAvailability.NEEDS_DOWNLOAD, VoiceCascade.readiness(listOf(frenchVoice), frenchOnly, "en").availability)
    }

    @Test
    fun `region and three-letter spellings resolve to the two letters`() {
        val voices = listOf(frenchVoice)
        assertEquals("fr", VoiceCascade.readiness(voices, frenchOnly, "fr-CA").language)
        assertEquals("fr", VoiceCascade.readiness(voices, frenchOnly, "fra").language)
        assertEquals(AudioAvailability.READY, VoiceCascade.readiness(voices, frenchOnly, "fr-CA").availability)
        assertEquals(AudioAvailability.READY, VoiceCascade.readiness(voices, frenchOnly, "fra").availability)
        assertEquals("fr-voice", VoiceCascade.selected(voices, frenchOnly, "fra")?.id)
    }

    @Test
    fun `with French and English voices an unknown language needs the person to say which, French first`() {
        val voices = listOf(frenchVoice, englishVoice)
        // English is stored first, to show that the order comes from the rule and not from the map.
        val both = settings("en" to "en-voice", "fr" to "fr-voice")
        val r = VoiceCascade.readiness(voices, both, "und")
        assertEquals(AudioAvailability.NEEDS_LANGUAGE, r.availability)
        assertEquals("", r.language)
        assertEquals(listOf("fr", "en"), r.chosenLanguages)
        assertNull(VoiceCascade.selected(voices, both, "und"))
        assertNull(VoiceCascade.selected(voices, both, ""))
        assertEquals("", VoiceCascade.resolveLanguage(both, "und"))
        assertEquals(AudioAvailability.NEEDS_LANGUAGE, VoiceCascade.readiness(voices, both, "").availability)
        // A known language is still read by its own voice.
        val english = VoiceCascade.readiness(voices, both, "en")
        assertEquals(AudioAvailability.READY, english.availability)
        assertEquals("en", english.language)
        assertEquals("en-voice", VoiceCascade.selected(voices, both, "en")?.id)
        assertEquals("fr-voice", VoiceCascade.selected(voices, both, "fr")?.id)
    }

    @Test
    fun `the other languages come after French and English, by code`() {
        val voices = listOf(frenchVoice, englishVoice, voice("de-voice", "de"), voice("es-voice", "es"))
        val s = settings("es" to "es-voice", "de" to "de-voice", "en" to "en-voice", "fr" to "fr-voice")
        assertEquals(listOf("fr", "en", "de", "es"), VoiceCascade.chosenLanguages(s))
    }

    @Test
    fun `with no voice chosen an unknown language needs a listening test when a good voice exists, else a download`() {
        val ready = listOf(frenchVoice, englishVoice)
        val notReady = listOf(voice("a", status = VoiceStatus.NOT_INSTALLED), voice("b", language = "en", status = VoiceStatus.NOT_DOWNLOADED))
        for (unknown in listOf("und", "")) {
            val withReady = VoiceCascade.readiness(ready, AppSettings(), unknown)
            assertEquals(AudioAvailability.NEEDS_VALIDATION, withReady.availability)
            assertEquals("", withReady.language)
            assertEquals(emptyList<String>(), withReady.chosenLanguages)

            val withNone = VoiceCascade.readiness(notReady, AppSettings(), unknown)
            assertEquals(AudioAvailability.NEEDS_DOWNLOAD, withNone.availability)
            assertEquals("", withNone.language)
            assertEquals(AudioAvailability.NEEDS_DOWNLOAD, VoiceCascade.readiness(emptyList(), AppSettings(), unknown).availability)
        }
    }

    @Test
    fun `a chosen voice that is not installed cannot speak and the missing voice is reported`() {
        val gone = voice("fr-voice", status = VoiceStatus.NOT_INSTALLED)
        val r = VoiceCascade.readiness(listOf(gone), frenchOnly, "fr")
        assertEquals(AudioAvailability.NEEDS_DOWNLOAD, r.availability)
        assertEquals("fr", r.language)
        assertTrue(r.chosenVoiceMissing)
        assertEquals(listOf("fr"), r.chosenLanguages)
        assertNull(VoiceCascade.selected(listOf(gone), frenchOnly, "fr"))
        // With another good voice around, the person only has to choose again.
        val other = voice("fr-other")
        val again = VoiceCascade.readiness(listOf(gone, other), frenchOnly, "fr")
        assertEquals(AudioAvailability.NEEDS_VALIDATION, again.availability)
        assertTrue(again.chosenVoiceMissing)
    }

    @Test
    fun `a chosen voice that left the list cannot speak but its language is still chosen`() {
        val r = VoiceCascade.readiness(emptyList(), frenchOnly, "fr")
        assertTrue(r.availability != AudioAvailability.READY)
        assertTrue(r.chosenVoiceMissing)
        assertEquals(listOf("fr"), r.chosenLanguages)
        // An unknown language is still the only chosen one: the answer is that language's, with its voice missing.
        val und = VoiceCascade.readiness(emptyList(), frenchOnly, "und")
        assertEquals(AudioAvailability.NEEDS_DOWNLOAD, und.availability)
        assertEquals("fr", und.language)
        assertTrue(und.chosenVoiceMissing)
        assertNull(VoiceCascade.selected(emptyList(), frenchOnly, "und"))
    }

    @Test
    fun `two chosen languages, one of them not listed now, still need the person to say which`() {
        val both = settings("fr" to "fr-voice", "en" to "en-voice")
        // The English engine did not answer: only the French voice is listed.
        val voices = listOf(frenchVoice)
        for (unknown in listOf("und", "")) {
            val r = VoiceCascade.readiness(voices, both, unknown)
            assertEquals(AudioAvailability.NEEDS_LANGUAGE, r.availability)
            assertEquals("", r.language)
            assertEquals(listOf("fr", "en"), r.chosenLanguages)
            assertNull(VoiceCascade.selected(voices, both, unknown))
        }
        // A known language is still itself.
        assertEquals(AudioAvailability.READY, VoiceCascade.readiness(voices, both, "fr").availability)
        assertTrue(VoiceCascade.readiness(voices, both, "en").chosenVoiceMissing)
    }

    @Test
    fun `a chosen voice that was never accepted does not count`() {
        val voices = listOf(frenchVoice)
        val unaccepted = settings("fr" to "fr-voice", validated = emptySet())
        val r = VoiceCascade.readiness(voices, unaccepted, "fr")
        assertEquals(AudioAvailability.NEEDS_VALIDATION, r.availability)
        assertFalse(r.chosenVoiceMissing)
        assertEquals(emptyList<String>(), r.chosenLanguages)
        assertNull(VoiceCascade.selected(voices, unaccepted, "fr"))
        assertEquals(AudioAvailability.NEEDS_VALIDATION, VoiceCascade.readiness(voices, unaccepted, "und").availability)
    }

    @Test
    fun `availability always agrees with readiness`() {
        val voices = listOf(frenchVoice, englishVoice, voice("old", status = VoiceStatus.NOT_INSTALLED))
        val cases =
            listOf(
                AppSettings(),
                frenchOnly,
                settings("fr" to "fr-voice", "en" to "en-voice"),
                settings("fr" to "old"),
                settings("fr" to "fr-voice", validated = emptySet()),
            )
        for (s in cases) {
            for (language in listOf("fr", "en", "fr-CA", "de", "und", "")) {
                assertEquals(
                    "$s / $language",
                    VoiceCascade.readiness(voices, s, language).availability,
                    VoiceCascade.availability(voices, s, language),
                )
            }
        }
    }
}
