package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.TranslationDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguagesTest {
    private val withQuotation =
        "En 1962, dans une conférence intitulée « Notes on a Quiet Machine », une ingénieure imagine un carnet qui se souvient de tout. " +
            "Elle écrit : « Imagine a small device for one person, which keeps every page that was read and gives it back when asked. » " +
            "Le nom qu’elle propose, « carnet vivant », est resté célèbre, et l’idée a inspiré de nombreux pionniers."

    @Test
    fun `a text is plainly in a language when its own function words are three and four times the other's`() {
        assertTrue(Languages.clearly(Corpus.fr(1), "fr"))
        assertFalse(Languages.clearly(Corpus.fr(1), "en"))
        assertTrue(Languages.clearly(Corpus.en(1), "en"))
        assertFalse(Languages.clearly(Corpus.en(1), "fr"))
        assertFalse("too short to say", Languages.clearly("Résumé", "fr"))
        assertFalse("not a language of the app", Languages.clearly(Corpus.fr(1), "de"))
    }

    @Test
    fun `a French paragraph with an English quotation is not plainly English, so it is translated`() {
        assertFalse(Languages.clearly(withQuotation, "en"))
        val content = frDoc(para(withQuotation))
        assertFalse("sent, not kept", Planner.isKept(content.blocks[0], TranslationDirection.FR_TO_EN))
        // The same text read the other way round: not plainly French either, but nothing forbids sending it.
        assertTrue(Planner.isKept(frDoc(para(Corpus.paragraph(1, 2, french = false))).blocks[0], TranslationDirection.FR_TO_EN))
    }

    @Test
    fun `a French sentence with an English quotation, translated, is not taken for an untranslated one`() {
        val source = "Elle écrit : « Imagine a small device for one person, which keeps every page that was read and gives it back when asked. »"
        val target = "She writes: “Imagine a small device for one person, which keeps every page that was read and gives it back when asked.”"
        assertEquals(emptySet<Problem>(), Check.unit(TranslationDirection.FR_TO_EN, BlockKind.PARAGRAPH, source, target))
        // A French translation that keeps several English terms is French.
        val french = "Les chercheurs ont mesuré le burnout, le coping et le engagement des équipes dans la ville et pour le groupe de contrôle."
        val english = "The researchers measured burnout, coping and engagement of the teams in the city and for the control group of the study."
        assertEquals(emptySet<Problem>(), Check.unit(TranslationDirection.EN_TO_FR, BlockKind.PARAGRAPH, english, french))
    }
}
