package io.github.benidrissa.lectio.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TypographyTest {
    private val nb = " "
    private val nnb = " "

    private fun fr(text: String) = Typography.normalize(text, "fr")

    private fun en(text: String) = Typography.normalize(text, "en")

    @Test
    fun `french quotes become guillemets with no-break spaces, nested ones become curly`() {
        assertEquals("Il a dit «${nb}non${nb}».", fr("Il a dit \"non\"."))
        assertEquals("Il a dit «${nb}non${nb}».", fr("Il a dit “non”."))
        assertEquals("Il a dit «${nb}il a dit “non”${nb}».", fr("Il a dit « il a dit \"non\" »."))
        assertEquals("Un « guillemet ouvert", fr("Un « guillemet ouvert"))
    }

    @Test
    fun `french high punctuation gets a no-break space, times urls and ratios do not`() {
        assertEquals("Vraiment${nb}? Oui${nb}! Voici${nb}: un test${nb}; et un autre.", fr("Vraiment? Oui! Voici: un test; et un autre."))
        assertEquals("Vraiment${nb}? Oui${nb}!", fr("Vraiment ? Oui !"))
        assertEquals("À 12:30 sur http://exemple.org/a?b=1 le ratio 3:1", fr("À 12:30 sur http://exemple.org/a?b=1 le ratio 3:1"))
        assertEquals("Quoi${nb}?!", fr("Quoi?!"))
    }

    @Test
    fun `the narrow no-break space of French is always the ordinary no-break space`() {
        // A model that follows the typography books writes U+202F before ? ! ; and between the digits of a thousand.
        assertEquals("Vraiment${nb}? Oui${nb}! Un${nb}; et${nb}: 12${nb}345${nb}%", fr("Vraiment${nnb}? Oui${nnb}! Un${nnb}; et${nb}: 12${nnb}345${nnb}%"))
        assertEquals("«${nb}non${nb}»", fr("«${nnb}non${nnb}»"))
        assertFalse(fr("a${nnb}b${nnb}? c ;").contains(nnb.single()))
        assertFalse(fr("a${nnb}b${nnb}? c ;").contains(' '))
    }

    @Test
    fun `french apostrophes, percent and ellipsis`() {
        assertEquals("L’étude de l’été… 20${nb}% des cas", fr("L'étude de l'été... 20% des cas"))
        assertEquals("20${nb}%", fr("20 %"))
    }

    @Test
    fun `french thousands take a no-break space and years and identifiers are left`() {
        assertEquals("12${nb}345,6 et 1${nb}000 et 1${nb}000${nb}000", fr("12 345,6 et 1 000 et 1 000 000"))
        assertEquals("en 2019 100 personnes, le 5 mars 2019, tél. 01 23 45 67", fr("en 2019 100 personnes, le 5 mars 2019, tél. 01 23 45 67"))
    }

    @Test
    fun `a french number is not parted from its unit, its currency or its minutes`() {
        val dollar = "$"
        assertEquals("Entrée${nb}: 12,50${nb}$dollar${nb}; tarif réduit${nb}: 8${nb}€.", fr("Entrée : 12,50 $dollar ; tarif réduit : 8 €."))
        assertEquals("À 10${nb}h${nb}30, pour 1${nb}h${nb}15 environ, puis 20${nb}min de pause.", fr("À 10 h 30, pour 1 h 15 environ, puis 20 min de pause."))
        assertEquals("5${nb}km, 3${nb}kg, 20${nb}°C, 4${nb}Go", fr("5 km, 3 kg, 20 °C, 4 Go"))
        // A word that only begins like a unit is a word.
        assertEquals("5 minutes, 3 hommes, 2 grammes, 4 semaines, 12 mois", fr("5 minutes, 3 hommes, 2 grammes, 4 semaines, 12 mois"))
        // Twice changes nothing more, and English keeps its plain spaces.
        assertEquals(fr("À 10 h 30 pour 8 €"), fr(fr("À 10 h 30 pour 8 €")))
        assertEquals("At 10:30 for 5 km", en("At 10:30 for 5 km"))
    }

    @Test
    fun `french ordinals civilities and ligatures`() {
        assertEquals("le 2e étage, la 3e fois, la 1re fois, le XIXe siècle", fr("le 2ème étage, la 3ème fois, la 1ère fois, le XIXème siècle"))
        assertEquals("Le Dr Martin et Mme Dupont", fr("Le Dr. Martin et Mme. Dupont"))
        assertEquals("Le cœur de l’œuvre, la sœur et les bœufs", fr("Le coeur de l'oeuvre, la soeur et les boeufs"))
        assertEquals("Œuvre", fr("Oeuvre"))
        // A word that only looks like one is left.
        assertEquals("un coefficient et un œil-de-bœuf", fr("un coefficient et un oeil-de-boeuf"))
    }

    @Test
    fun `doubled spaces and a space before a comma or a full stop go, in both languages`() {
        assertEquals("Un mot, un autre.", fr("Un  mot , un autre ."))
        assertEquals("One word, another.", en("One  word , another ."))
        assertEquals("a\tb c", en("a\tb  c"))
    }

    @Test
    fun `english guillemets and french spaces are turned into english typography`() {
        assertEquals("He said “no”. Really? Yes! Here: 20% of cases.", en("He said «${nb}no${nb}». Really${nb}? Yes${nb}! Here${nb}: 20${nb}% of cases."))
        assertEquals("He said “she said ‘no’”.", en("He said « she said « no » »."))
        assertEquals("don’t and the author’s", en("don't and the author's"))
        assertEquals("at 12:30", en("at 12:30"))
    }

    @Test
    fun `english has no no-break space of any kind`() {
        assertEquals("a b c d", en("a${nb}b${nnb}c d"))
        assertEquals("12 345", en("12${nnb}345"))
    }

    @Test
    fun `normalising twice changes nothing more`() {
        val samples = listOf(
            "Il a dit \"non\" ... vraiment ? L'étude: 20 % — voir http://a.b/c?d=1",
            "He said «${nb}no${nb}» ... really${nb}? don't",
            "Le 2ème Dr. Martin a vu le coeur de l'oeuvre : 12 345,6 € le 1ère fois${nnb}!",
            "A  b , c . d${nnb}; 1 000 000",
        )
        for (s in samples) {
            assertEquals(fr(s), fr(fr(s)))
            assertEquals(en(s), en(en(s)))
        }
    }

    @Test
    fun `code, commands, options and links are not typography, they come out as they went in`() {
        assertEquals("Exécutez print(\"hello\") puis dites «${nb}oui${nb}».", fr("Exécutez print(\"hello\") puis dites \"oui\"."))
        assertEquals("Avec foo(...) et `a...b` mais… voilà.", fr("Avec foo(...) et `a...b` mais... voilà."))
        assertEquals("Lancez python train.py --lr=0.001 --name=\"x\" puis ouvrez http://localhost:8080/r?run=42${nb}!", fr("Lancez python train.py --lr=0.001 --name=\"x\" puis ouvrez http://localhost:8080/r?run=42 !"))
        assertEquals("Run x = a[\"k\"] == b, then \u201Csee\u201D.", en("Run x = a[\"k\"] == b, then \"see\"."))
        assertEquals("Écrivez `x = \"a ? b\"` ici${nb}: voilà.", fr("Écrivez `x = \"a ? b\"` ici: voilà."))
        // The mask comes off whole, and normalising twice is still the same.
        val samples = listOf("Appelez f(\"a\", 2) puis a->b et http://x.org/a?b=1 ? Oui.", "Run f(\"a\") and `g(\"b\")`... then \"stop\"")
        for (s in samples) {
            assertEquals(fr(s), fr(fr(s)))
            assertEquals(en(s), en(en(s)))
        }
        assertEquals("Un texte ordinaire sans rien de spécial.", fr("Un texte ordinaire sans rien de spécial."))
    }

    @Test
    fun `unbalanced quotes are left alone`() {
        assertEquals("Il a dit \"non", fr("Il a dit \"non"))
        assertEquals("He said ”no", en("He said ”no"))
    }
}
