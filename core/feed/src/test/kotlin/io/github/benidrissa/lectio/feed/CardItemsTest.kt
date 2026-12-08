package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CardItemsTest {
    private val twelve = "un deux trois quatre cinq six sept huit neuf dix onze douze"

    private fun make(snapshot: FactSnapshot, freshness: Freshness = Freshness.DUE) = CardFactory.make(snapshot, freshness, Fx.T0, 7L)

    private fun withAnswer(answer: String?) = FactSnapshot(Fx.fact(0, answer = answer))

    @Test
    fun theCardCarriesKeyPromptAndExpectedAnswer() {
        val fact = Fx.fact(0)
        val item = make(FactSnapshot(fact))!!
        assertEquals("fact-0:CARD:0", item.key)
        assertEquals(ItemKind.CARD, item.kind)
        assertEquals(0, item.variant)
        assertEquals(fact.question, item.prompt)
        assertEquals(fact.answer, item.expected)
        assertNull(item.cue)
        assertEquals(fact, item.fact)
    }

    @Test
    fun anAnswerOfFourContentWordsAsksForFourWords() {
        assertEquals(4, make(withAnswer("Cerveau trie souvenirs importants"))!!.minWords)
    }

    @Test
    fun aLongerAnswerStillAsksForFourWordsOnly() {
        assertEquals(4, make(withAnswer(twelve))!!.minWords)
        assertEquals(4, make(withAnswer("Le cerveau trie les souvenirs importants pendant la nuit profonde"))!!.minWords)
    }

    @Test
    fun littleWordsDoNotCountInTheMinimumOfTheAnswer() {
        // "pendant" and "le" are little words: two content keys, "sommeil" and "profond".
        assertEquals(2, make(withAnswer("Pendant le sommeil profond"))!!.minWords)
        // "elle" is a little word: one content key.
        assertEquals(1, make(withAnswer("Elle fragilise"))!!.minWords)
    }

    @Test
    fun anAnswerWithAnArticleAndOneNameAsksForOneWord() {
        val italy = FactSnapshot(Fx.fact(0, question = "Quel pays a Rome pour capitale ?", answer = "L'Italie", sentence = "Rome est la capitale de l'Italie."))
        assertEquals(1, make(italy)!!.minWords)
    }

    @Test
    fun anAnswerWithAnArticleAndTwoNamesAsksForTwoWords() {
        val revolution =
            FactSnapshot(Fx.fact(0, question = "Quel événement a renversé la monarchie ?", answer = "La Révolution française", sentence = "La Révolution française a renversé la monarchie."))
        assertEquals(2, make(revolution)!!.minWords)
    }

    @Test
    fun anAnswerMadeOnlyOfLittleWordsAsksForOneWord() {
        assertEquals(1, make(withAnswer("Oui, il y a"))!!.minWords)
    }

    @Test
    fun aNumberIsAContentKeyOfTheMinimum() {
        // "environ", "4" and "éléments": three keys.
        assertEquals(3, make(Fx.fresh(3))!!.minWords)
        assertEquals(1, make(withAnswer("1914"))!!.minWords)
    }

    @Test
    fun aCodeWithAHyphenIsOneTermAndAsksForOneWord() {
        // The toolkit cuts "UTF-8" in two keys, but it is one term: "UTF8" answers it.
        assertEquals(1, make(withAnswer("UTF-8"))!!.minWords)
    }

    @Test
    fun aNameWithALittleWordAndAFormulaAsksForTwoWords() {
        // Keys: "vitamine" and "b12" (the article is a little word); three terms.
        assertEquals(2, make(withAnswer("la vitamine B12"))!!.minWords)
    }

    @Test
    fun aOneWordAnswerAsksForOneWord() {
        assertEquals(1, make(withAnswer("Oui"))!!.minWords)
    }

    @Test
    fun anAnswerIsLongAboveTwelveWordsAndNotAtTwelve() {
        assertFalse(make(withAnswer(twelve))!!.longAnswer)
        assertTrue(make(withAnswer("$twelve treize"))!!.longAnswer)
        assertFalse(make(withAnswer("Oui"))!!.longAnswer)
    }

    @Test
    fun noQuestionMeansNoCard() {
        assertNull(make(FactSnapshot(Fx.fact(0, question = null))))
        assertNull(make(FactSnapshot(Fx.fact(0, question = "   "))))
    }

    @Test
    fun noAnswerMeansNoCard() {
        assertNull(make(withAnswer(null)))
        assertNull(make(withAnswer("")))
        assertNull(make(withAnswer("  ")))
    }

    @Test
    fun freshnessIsCarriedAndRetrievabilityIsOne() {
        for (freshness in Freshness.values()) {
            val item = make(Fx.fresh(1), freshness)!!
            assertEquals(freshness, item.freshness)
            assertEquals(1f, item.retrievability, 0f)
        }
    }

    @Test
    fun theFactoryRegistryMakesCardsAndNothingForAnUnregisteredKind() {
        val snapshot = Fx.fresh(2)
        assertEquals(make(snapshot), ItemFactories.make(snapshot, ItemKind.CARD, Freshness.DUE, Fx.T0, 7L))
        assertNotNull(ItemFactories.make(snapshot, ItemKind.CARD, Freshness.NEW, Fx.T0, 7L))
        assertNull(ItemFactories.make(snapshot, ItemKind.EXPLAIN, Freshness.DUE, Fx.T0, 7L))
    }

    @Test
    fun theRegistryGivesNoCardForAFactWithoutQuestion() {
        assertNull(ItemFactories.make(FactSnapshot(Fx.fact(0, question = null)), ItemKind.CARD, Freshness.DUE, Fx.T0, 7L))
    }
}
