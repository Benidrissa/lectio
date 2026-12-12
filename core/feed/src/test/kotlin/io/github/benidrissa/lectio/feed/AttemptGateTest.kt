package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The gate before any point: what is an attempt and what is refused, with the reason shown. Made-up cards only. */
class AttemptGateTest {
    private val none = emptySet<Long>()

    /** Fact 0: "Pendant quelle phase du sommeil les souvenirs se consolident-ils ?" answered "Pendant le sommeil profond". */
    private val card = Fx.item(0)

    private fun check(text: String, item: FeedItem = card, recent: Set<Long> = none, pasted: Boolean = false): String? =
        AttemptGate.check(item, Fx.attempt(text, pasted = pasted), recent)

    @Test
    fun aPlainAnswerInThePersonsOwnWordsPasses() {
        assertNull(check("Dans le sommeil, quand le cerveau trie les souvenirs"))
    }

    @Test
    fun declinedIsNotRefusedHereTheCallerHandlesIt() {
        assertNull(AttemptGate.check(card, Fx.attempt("", declined = true), none))
        assertNull(AttemptGate.check(card, Fx.attempt("", declined = true, sourceVisible = true), none))
    }

    @Test
    fun anAnswerGivenWithTheSourceVisibleIsRefusedWithItsOwnReason() {
        val reason = AttemptGate.check(card, Fx.attempt("Dans le sommeil, quand le cerveau trie les souvenirs", sourceVisible = true), none)
        assertEquals("Le texte était visible : cette réponse ne compte pas.", reason)
        assertEquals(AttemptGate.SOURCE_VISIBLE_REASON, reason)
        // It comes before the other checks: even a blank text says the source was visible.
        assertEquals(AttemptGate.SOURCE_VISIBLE_REASON, AttemptGate.check(card, Fx.attempt("", sourceVisible = true), none))
    }

    @Test
    fun theReasonTextIsExactlyTheConstantForEveryOtherRefusal() {
        assertEquals("Réponse recopiée ou trop courte : reformulez avec vos mots.", AttemptGate.REJECTED_REASON)
        assertEquals(AttemptGate.REJECTED_REASON, check(""))
        assertEquals(AttemptGate.REJECTED_REASON, check("sommeil sommeil sommeil sommeil"))
        assertEquals(AttemptGate.REJECTED_REASON, check("Dans le sommeil, quand le cerveau trie les souvenirs", pasted = true))
    }

    @Test
    fun blankAndSpacesOnlyAreRefused() {
        assertEquals(AttemptGate.REJECTED_REASON, check(""))
        assertEquals(AttemptGate.REJECTED_REASON, check("   "))
        assertEquals(AttemptGate.REJECTED_REASON, check(" \n\t "))
    }

    @Test
    fun tooFewWordsAgainstTheMinimumOfTheItemAreRefused() {
        assertEquals(2, card.minWords)
        assertEquals(AttemptGate.REJECTED_REASON, check("Sommeil"))
        assertNull(check("Sommeil profond"))
        // Signs are not words.
        assertEquals(AttemptGate.REJECTED_REASON, check("sommeil ... !!!"))
        // A bigger minimum asks for more.
        assertEquals(AttemptGate.REJECTED_REASON, check("Sommeil profond", item = card.copy(minWords = 3)))
        assertNull(check("Le sommeil profond", item = card.copy(minWords = 3)))
    }

    @Test
    fun theSameWordOverAndOverIsRefused() {
        assertEquals(AttemptGate.REJECTED_REASON, check("sommeil sommeil sommeil sommeil"))
        // 6 words, 2 distinct: 67 % repeated, more than 60 %.
        assertEquals(AttemptGate.REJECTED_REASON, check("sommeil profond sommeil profond sommeil profond"))
    }

    @Test
    fun exactlySixtyPercentRepeatedIsNotMoreThanSixtyPercent() {
        // 5 words, 2 distinct: 3 repeated out of 5 is exactly 60 %.
        assertNull(check("sommeil profond sommeil profond sommeil"))
    }

    @Test
    fun digitsAndSignsOnlyAreRefused() {
        assertEquals(AttemptGate.REJECTED_REASON, check("2024 1999 12"))
        assertEquals(AttemptGate.REJECTED_REASON, check("12 34 abc"))
    }

    @Test
    fun exactlyHalfOfTheTokensBeingLettersIsEnough() {
        assertNull(check("12 abc"))
        assertNull(check("12 abc def"))
    }

    @Test
    fun aTextWhoseHashIsInTheRecentOnesIsRefusedAndPassesWithAnEmptySet() {
        val text = "Dans le sommeil, quand le cerveau trie les souvenirs"
        assertEquals(AttemptGate.REJECTED_REASON, check(text, recent = setOf(AttemptGate.hash(text))))
        // Capitals, punctuation and accents do not make it another text.
        assertEquals(AttemptGate.REJECTED_REASON, check("DANS le sommeil quand le cerveau trie les souvenirs!", recent = setOf(AttemptGate.hash(text))))
        assertNull(check(text, recent = none))
        assertNull(check(text, recent = setOf(AttemptGate.hash(text) + 1)))
    }

    @Test
    fun aShortAnswerGivenBeforeOnAnotherFactIsNotARepeat() {
        // "Sommeil profond" answers more than one question: two or three words given twice are no canned text.
        for (text in listOf("Sommeil profond", "Le sommeil profond")) {
            assertNull(check(text, recent = setOf(AttemptGate.hash(text))))
        }
        // From four words on, the same text on another fact is refused.
        val four = "Pendant le sommeil profond"
        assertEquals(AttemptGate.REJECTED_REASON, check(four, recent = setOf(AttemptGate.hash(four))))
    }

    @Test
    fun theHashIsTheOneOfTheToolkit() {
        assertEquals(TextKit.hash("Le sommeil, profond"), AttemptGate.hash("le SOMMEIL profond"))
        assertEquals(0L, AttemptGate.hash(" ... "))
    }

    @Test
    fun recentHashesLeaveOutTheSameFactAndTheZeroHashesAndKeepTheLatestTwenty() {
        val events = ArrayList<FeedEvent>()
        // 25 events on three other facts, hashes 1000 to 1024, one an hour apart.
        for (i in 0 until 25) events.add(Fx.event(1 + i % 3, Fx.at(0, i), textHash = 1000L + i))
        // Later still: one of the fact itself and one without hash.
        events.add(Fx.event(0, Fx.at(1, 1), textHash = 99L))
        events.add(Fx.event(2, Fx.at(1, 2), textHash = 0L))
        val expected = (1005L..1024L).toSet()
        assertEquals(Thresholds.RECENT_ATTEMPTS, expected.size)
        assertEquals(expected, AttemptGate.recentHashes(events, Fx.factId(0)))
        // The order of the list does not matter when the ids are 0: it is the order of time.
        assertEquals(expected, AttemptGate.recentHashes(events.reversed(), Fx.factId(0)))
        // Asked for another fact, the event of fact 0 counts.
        assertTrue(99L in AttemptGate.recentHashes(events, Fx.factId(1)))
        assertEquals(emptySet<Long>(), AttemptGate.recentHashes(emptyList(), FactId("fact-0")))
    }

    @Test
    fun recentHashesFollowTheOrderOfTheTimesWhateverTheIds() {
        val events =
            listOf(
                Fx.event(1, Fx.at(0, 5), textHash = 11L, id = 1),
                Fx.event(2, Fx.at(0, 1), textHash = 22L, id = 2),
            )
        assertEquals(setOf(11L, 22L), AttemptGate.recentHashes(events, Fx.factId(0)))
        // The ids run against the times here, as when answers of another device arrive: the twenty most recent are kept.
        val many = (1..25).map { Fx.event(1 + it % 3, Fx.at(0, 25 - it), textHash = 100L + it, id = it.toLong()) }
        assertEquals((101L..120L).toSet(), AttemptGate.recentHashes(many, Fx.factId(0)))
    }

    @Test
    fun theQuestionTypedBackIsRefused() {
        assertEquals(AttemptGate.REJECTED_REASON, check("Pendant quelle phase du sommeil les souvenirs se consolident-ils ?"))
        assertEquals(AttemptGate.REJECTED_REASON, check("pendant quelle phase du sommeil les souvenirs se consolident ils"))
    }

    @Test
    fun anAnswerThatReusesTwoWordsOfTheQuestionPasses() {
        assertNull(check("Dans le sommeil, quand le cerveau trie les souvenirs"))
        assertNull(check("Les souvenirs se fixent la nuit"))
    }

    @Test
    fun aCopyOfTheSourceSentenceIsRefusedWhateverTheCapitalsPunctuationAndAccents() {
        val item = Fx.item(1)
        assertEquals(AttemptGate.REJECTED_REASON, check("Pendant la nuit, le cerveau rejoue les événements de la journée.", item))
        assertEquals(AttemptGate.REJECTED_REASON, check("PENDANT LA NUIT : LE CERVEAU REJOUE LES EVENEMENTS DE LA JOURNEE", item))
        assertEquals(AttemptGate.REJECTED_REASON, check("pendant la nuit le cerveau rejoue les evenements de la journee", item))
    }

    @Test
    fun aShortRightAnswerTakenFromTheSentencePasses() {
        // Four words of the sentence, not a run of five.
        assertNull(check("pendant le sommeil profond"))
        assertNull(check("Pendant le sommeil profond."))
    }

    @Test
    fun aLongerCopyWithAFewWordsOfTheOwnIsStillACopyWhenMostRunsAreTheSources() {
        // Ten words of the source in a row, then two of the own: 6 runs of 8 stand in the source, 75 %.
        assertEquals(AttemptGate.REJECTED_REASON, check("Les souvenirs de la journée se consolident pendant le sommeil et voilà"))
    }

    @Test
    fun aPastedAnswerIsRefusedEvenInTheOwnWordsOfThePerson() {
        assertEquals(AttemptGate.REJECTED_REASON, check("Dans le sommeil, quand le cerveau trie les souvenirs", pasted = true))
        assertNull(check("Dans le sommeil, quand le cerveau trie les souvenirs", pasted = false))
    }

    @Test
    fun aSaladOfKeywordsIsRefusedForACard() {
        val item = Fx.item(5)
        // Eight words, all keywords of "Parce que l'oubli partiel rend le rappel plus utile", no little word.
        assertEquals(AttemptGate.REJECTED_REASON, check("oubli partiel rappel utile oubli partiel rappel utile", item))
    }

    @Test
    fun aRealSentenceWithTheSameKeywordsPasses() {
        val item = Fx.item(5)
        assertNull(check("L'oubli partiel rend le rappel plus utile, je crois bien", item))
        // Eight keywords in ten words, but two little words: 20 % function words is not under 10 %.
        assertNull(check("oubli partiel rappel utile le oubli partiel rappel utile la", item))
    }

    @Test
    fun theSaladRuleIsForCardsAndNeedsEightWords() {
        // The same salad on a blank: not judged here, the cloze has its own judge.
        assertNull(check("oubli partiel rappel utile oubli partiel rappel utile", Fx.item(5, kind = ItemKind.CLOZE)))
        // Seven words: one too few.
        assertNull(check("oubli partiel rappel utile oubli partiel rappel", Fx.item(5)))
    }

    /** A card made by the factory, so that its minimum of words is the real one. */
    private fun made(question: String, answer: String, sentence: String): FeedItem =
        CardFactory.make(FactSnapshot(Fx.fact(0, question = question, answer = answer, sentence = sentence)), Freshness.DUE, Fx.T0, 7L)!!

    private val year = made("En quelle année a commencé la Grande Guerre ?", "1914", "Les armées se sont mises en marche au cours de l'été 1914.")

    @Test
    fun aNumberAnswersANumberWhenTheExpectedAnswerHoldsOne() {
        assertEquals(1, year.minWords)
        assertNull(check("1914", year))
    }

    @Test
    fun aWrongNumberPassesTheGateOnTheSameCardToBeJudgedWrong() {
        assertNull(check("1915", year))
    }

    @Test
    fun aFormulaAnswersAFormula() {
        val water = made("Quelle est la formule de l'eau ?", "H2O", "La formule de l'eau s'écrit H2O dans tous les manuels.")
        assertEquals(1, water.minWords)
        assertNull(check("H2O", water))
        assertNull(check("CO2", water))
        // Letters and figures mixed on an answer without figures are still no words.
        assertEquals(AttemptGate.REJECTED_REASON, check("a1 b2 c3"))
    }

    private val capitalCard = made("Quelle est la capitale de la France ?", "Paris", "La capitale de la France est Paris depuis des siècles.")

    private val twentyCapitals =
        "Paris Londres Rome Madrid Berlin Vienne Prague Lisbonne Dublin Oslo " +
            "Stockholm Helsinki Varsovie Budapest Athènes Sofia Bucarest Bruxelles Amsterdam Copenhague"

    @Test
    fun twentyDifferentContentWordsPassTheGateAndTwentyOneAreRefusedWithTheirOwnReason() {
        // The expected answer has one key: the limit is max(20, 4 x 1) = 20 different keys.
        assertNull(check(twentyCapitals, capitalCard))
        assertEquals("Trop de réponses différentes : donnez-en une seule.", AttemptGate.GUESS_LIST_REASON)
        assertEquals(AttemptGate.GUESS_LIST_REASON, check("$twentyCapitals Zagreb", capitalCard))
        // Twelve are an answer too.
        assertNull(check("Paris Londres Rome Madrid Berlin Vienne Prague Lisbonne Dublin Oslo Stockholm Helsinki", capitalCard))
        // A real answer that explains itself stays an answer.
        assertNull(check("La capitale de la France est Paris, sur la Seine", capitalCard))
    }

    @Test
    fun aLongHonestAnswerOfThirtyTwoWordsPasses() {
        val sleep = made("Pendant quelle phase du sommeil les souvenirs se consolident-ils ?", "Pendant le sommeil profond", "Les souvenirs de la journée se consolident pendant le sommeil profond.")
        val text = "Le cerveau trie bien les souvenirs pendant la nuit, et que le sommeil profond fixe ce que l'on a appris dans la journée, mais je ne sais pas pour les gestes."
        assertEquals(32, TextKit.words(text).size)
        assertNull(check(text, sleep))
    }

    @Test
    fun theSaladOfKeywordsIsRefusedTypedWithOrWithoutAccents() {
        val values =
            made(
                "Quelles valeurs la devise de la République proclame-t-elle ?",
                "égalité liberté fraternité solidarité dignité société justice paix",
                "La République repose sur de nombreuses valeurs partagées par tous.",
            )
        assertEquals(AttemptGate.REJECTED_REASON, check("égalité liberté fraternité solidarité dignité société justice paix", values))
        assertEquals(AttemptGate.REJECTED_REASON, check("egalite liberte fraternite solidarite dignite societe justice paix", values))
    }

    @Test
    fun aLittleWordCountsInTheSaladTestWithOrWithoutItsAccent() {
        val night =
            made(
                "Que renforce une bonne nuit ?",
                "Cerveau, sommeil profond, mémoire, consolidation, apprentissage, révision, nuit",
                "Le repos nocturne aide à retenir ce qui a été appris la veille.",
            )
        // Seven keywords and one little word in eight: one word in eight is little, so this is no salad, accent or not.
        assertNull(check("cerveau sommeil profond mémoire consolidation apprentissage révision après", night))
        assertNull(check("cerveau sommeil profond memoire consolidation apprentissage revision apres", night))
    }

    @Test
    fun theQuestionTypedAgainWithoutAccentsIsRefusedLikeTheQuestion() {
        val spacing =
            made(
                "Quelle est la durée de la répétition espacée ?",
                "Plusieurs jours entre deux révisions",
                "Un intervalle de plusieurs jours sépare deux révisions successives.",
            )
        assertEquals(AttemptGate.REJECTED_REASON, check("Quelle est la durée de la répétition espacée ?", spacing))
        assertEquals(AttemptGate.REJECTED_REASON, check("Quelle est la duree de la repetition espacee ?", spacing))
    }

    @Test
    fun aFormulaTypedWithPlainFiguresAnswersTheFormulaWithSubscripts() {
        val gas = made("Quelle est la formule du dioxyde de carbone ?", "CO₂", "Le dioxyde de carbone, de formule CO₂, est un gaz à effet de serre.")
        assertEquals(1, gas.minWords)
        assertNull(check("CO2", gas))
        assertNull(check("CO₂", gas))
    }

    @Test
    fun aCodeWrittenWithAHyphenIsOneTermAndItsPlainTypingPasses() {
        val code = made("Quel codage de caractères couvre toutes les langues ?", "UTF-8", "Le codage UTF-8 couvre toutes les langues du monde.")
        assertEquals(1, code.minWords)
        assertNull(check("UTF8", code))
        assertNull(check("UTF-8", code))
    }

    @Test
    fun fourNumbersOnAnAnswerWithoutFiguresAreRefused() {
        assertEquals(AttemptGate.REJECTED_REASON, check("12 34 56 78"))
        assertEquals(AttemptGate.REJECTED_REASON, check("1914 1915 1916 1917"))
    }

    @Test
    fun anArticleLeftOutOfAShortNameAnswerPasses() {
        val italy = made("Quel pays a Rome pour capitale ?", "L'Italie", "Rome est la capitale de l'Italie.")
        assertEquals(1, italy.minWords)
        assertNull(check("Italie", italy))
        val revolution = made("Quel événement a renversé la monarchie ?", "La Révolution française", "La Révolution française a renversé la monarchie.")
        assertEquals(2, revolution.minWords)
        assertNull(check("Révolution française", revolution))
        // One word of the two is still too few.
        assertEquals(AttemptGate.REJECTED_REASON, check("Révolution", revolution))
    }

    @Test
    fun anAnswerThatSaysTheQuestionAgainAndAddsTheAnswerPasses() {
        val capital = made("Quelle est la capitale de la France ?", "Paris", "Paris abrite le gouvernement français.")
        assertEquals(1, capital.minWords)
        // 5 of 7 words are the question in order (71 %, more than 70 %), but "paris" is a key the question does not hold.
        assertNull(check("La capitale de la France est Paris", capital))
    }

    @Test
    fun theQuestionTypedAgainIsStillRefused() {
        val capital = made("Quelle est la capitale de la France ?", "Paris", "Paris abrite le gouvernement français.")
        assertEquals(AttemptGate.REJECTED_REASON, check("Quelle est la capitale de la France ?", capital))
        assertEquals(AttemptGate.REJECTED_REASON, check("la capitale de la France", capital))
    }
    @Test
    fun aFigureGluedToItsUnitIsNotTooShortForTheSameAnswerWrittenApart() {
        val distance = made("Quelle distance sépare les deux villages ?", "10 km", "Les deux villages sont séparés par dix kilomètres de route.")
        assertEquals(2, distance.minWords)
        assertNull(check("10km", distance))
        val weight = made("Combien pèse le colis ?", "3,5 kg", "Le colis posé sur la balance pèse un peu plus de trois kilos.")
        assertNull(check("3,5kg", weight))
        val size = made("Quelle est la taille du fichier ?", "2 GB", "Le fichier occupe deux gigaoctets sur le disque.")
        assertNull(check("2GB", size))
    }
    @Test
    fun anAnswerWrittenWithSignsHasNoWordsToCountAndPasses() {
        val equal = made("Quel opérateur compare deux valeurs ?", "==", "Deux valeurs se comparent avec un double signe égal.")
        assertEquals(1, equal.minWords)
        assertNull(check("==", equal))
        assertNull(check("=", equal))
        assertEquals(AttemptGate.REJECTED_REASON, check("   ", equal))
    }
}
