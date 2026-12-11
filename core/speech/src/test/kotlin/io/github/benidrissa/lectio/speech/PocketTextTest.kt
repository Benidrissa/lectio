package io.github.benidrissa.lectio.speech

import io.github.benidrissa.lectio.speech.embedded.PocketText
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Every expected text was produced by Kyutai's own `prepare_text_prompt` (pocket_tts 4.0.1) with the rules of the French
 * model's `pocket.json`, on 2026-12-11, except one: where nothing speakable is left, Kyutai gives "." and Lectio gives "" (a
 * short silence instead of asking the model to say a period).
 */
class PocketTextTest {
    @Test
    fun `quotes and brackets go, a colon and an en dash become commas`() {
        assertEquals("Il dit bonjour , puis s'en va.", PocketText.prepare("Il dit « bonjour » : puis s’en va."))
        assertEquals("La note 3 voir plus loin est utile.", PocketText.prepare("La note [3] (voir plus loin) est utile."))
        assertEquals("Deux pratiques , diriger et gérer.", PocketText.prepare("Deux pratiques – diriger et gérer."))
    }

    @Test
    fun `a semicolon becomes a comma and spaces are collapsed`() {
        assertEquals("Un , deux trois.", PocketText.prepare("Un ;\n deux   trois."))
    }

    @Test
    fun `a sentence mark is not followed by the comma that quote removal leaves`() {
        assertEquals("Prêt ? dit-il.", PocketText.prepare("« Prêt ? », dit-il."))
    }

    @Test
    fun `the first letter is capitalised and a final period is added`() {
        assertEquals("Le chapitre suivant.", PocketText.prepare("le chapitre suivant"))
        assertEquals("Où va-t-on?", PocketText.prepare("où va-t-on?"))
        assertEquals("Voici la liste.", PocketText.prepare("voici la liste :"))
        assertEquals("Fin…", PocketText.prepare("fin…"))
    }

    @Test
    fun `a closing quote or bracket stays after the final period`() {
        assertEquals("Il a dit 'non'.", PocketText.prepare("il a dit 'non'"))
        assertEquals("C'est fini.'", PocketText.prepare("c'est fini.'"))
    }

    @Test
    fun `nothing speakable gives an empty text`() {
        assertEquals("", PocketText.prepare(" « – » "))
        assertEquals("", PocketText.prepare(""))
        assertEquals("", PocketText.prepare("( ; )"))
    }
}
