package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.Judgement
import io.github.benidrissa.lectio.model.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer

class CardJudgeTest {
    private fun card(expected: String, longAnswer: Boolean = false): FeedItem = Fx.item(0, longAnswer = longAnswer).copy(expected = expected)

    private fun judge(expected: String, said: String, language: String = "fr", longAnswer: Boolean = false, self: Verdict? = null): Judgement =
        RulesJudge.judge(card(expected, longAnswer), Fx.attempt(said, selfGrade = self), language)

    private val capitalQuestion = "Quelle est la capitale de la France ?"

    private fun judgeCapital(said: String, expected: String = "Paris"): Judgement =
        RulesJudge.judge(Fx.item(0).copy(prompt = capitalQuestion, expected = expected), Fx.attempt(said), "fr")

    private fun assertRight(expected: String, said: String) {
        val j = judge(expected, said)
        assertEquals("$expected / $said", Verdict.RIGHT, j.verdict)
        assertEquals("$expected / $said", 1f, j.coverage, 0.0001f)
    }

    private val sleep = "Le sommeil profond consolide les souvenirs"

    @Test
    fun theRightAnswerInOtherWordsIsRight() {
        val j = judge("Pendant le sommeil profond", "C'est durant le sommeil profond")
        assertEquals(Verdict.RIGHT, j.verdict)
        assertEquals(EvidenceClass.RULES, j.evidence)
        assertEquals(AiEngineKind.RULES, j.engine)
        assertEquals(1f, j.coverage, 0.0001f)
        assertEquals(listOf("sommeil", "profond"), j.matched)
        assertNull(j.note)
    }

    @Test
    fun caseAndPunctuationDoNotMatter() {
        assertEquals(Verdict.RIGHT, judge("Pendant le sommeil profond", "C'EST DURANT LE SOMMEIL PROFOND !!").verdict)
    }

    @Test
    fun accentsDoNotMatter() {
        assertEquals(Verdict.RIGHT, judge("Environ 4 éléments", "ENVIRON 4 ELEMENTS").verdict)
    }

    @Test
    fun aFrenchPluralMeetsItsStem() {
        assertEquals(Verdict.RIGHT, judge("Le rappel facile", "Les rappels faciles").verdict)
    }

    @Test
    fun aConjugatedVerbMeetsItsStem() {
        assertEquals(Verdict.RIGHT, judge("Il choisit des cartes", "Elles choisissent la carte").verdict)
    }

    @Test
    fun anInflectedEnglishFormMeetsItsStem() {
        val j = judge("Sleep strengthens memories", "sleep strengthened the memory", language = "en")
        assertEquals(Verdict.RIGHT, j.verdict)
        assertEquals(1f, j.coverage, 0.0001f)
    }

    @Test
    fun halfOfTheKeysIsPartialWithTheExactCoverage() {
        val j = judge(sleep, "le sommeil profond")
        assertEquals(Verdict.PARTIAL, j.verdict)
        assertEquals(0.5f, j.coverage, 0.0001f)
        assertEquals(listOf("sommeil", "profond"), j.matched)
    }

    @Test
    fun noKeyIsWrongWithZeroCoverage() {
        val j = judge(sleep, "Le café est chaud")
        assertEquals(Verdict.WRONG, j.verdict)
        assertEquals(0f, j.coverage, 0.0001f)
        assertTrue(j.matched.isEmpty())
    }

    @Test
    fun aQuarterOfTheKeysIsWrong() {
        val j = judge(sleep, "les souvenirs")
        assertEquals(Verdict.WRONG, j.verdict)
        assertEquals(0.25f, j.coverage, 0.0001f)
    }

    @Test
    fun threeKeysOutOfFiveAreRight() {
        val j = judge("Le sommeil profond consolide les souvenirs de la journée", "sommeil profond consolide")
        assertEquals(Verdict.RIGHT, j.verdict)
        assertEquals(0.6f, j.coverage, 0.0001f)
    }

    @Test
    fun anExpectedAnswerOfTwoKeysNeedsBothForRight() {
        assertEquals(Verdict.RIGHT, judge("Le sommeil consolide", "sommeil et consolide").verdict)
        val half = judge("Le sommeil consolide", "sommeil")
        assertEquals(Verdict.PARTIAL, half.verdict)
        assertEquals(0.5f, half.coverage, 0.0001f)
        assertEquals(Verdict.WRONG, judge("Le sommeil consolide", "le café").verdict)
    }

    @Test
    fun anExpectedAnswerOfOneKeyNeedsIt() {
        assertEquals(Verdict.RIGHT, judge("Il les rejoue", "rejoue").verdict)
        assertEquals(Verdict.WRONG, judge("Il les rejoue", "efface").verdict)
    }

    @Test
    fun aNumberMustBeThere() {
        val missing = judge("Environ 4 éléments", "quatre éléments environ")
        assertEquals(Verdict.PARTIAL, missing.verdict)
        assertEquals(2f / 3f, missing.coverage, 0.0001f)
        assertEquals(Verdict.RIGHT, judge("Environ 4 éléments", "environ 4 éléments").verdict)
    }

    @Test
    fun aWrongNumberIsNotTheNumber() {
        assertEquals(Verdict.PARTIAL, judge("Environ 4 éléments", "environ 5 éléments").verdict)
    }

    @Test
    fun aThousandWithASpaceIsAThousand() {
        assertEquals(Verdict.RIGHT, judge("Environ 1000 éléments", "environ 1 000 éléments").verdict)
        assertEquals(Verdict.RIGHT, judge("Environ 1 000 éléments", "environ 1000 éléments").verdict)
    }

    @Test
    fun anAnswerTypedWithoutItsAccentsIsRight() {
        // A French stem depends on the accents ("durée" and "duree" do not give the same one): either form finds the key.
        assertEquals(Verdict.RIGHT, judge("La durée de la répétition espacée", "la duree de la repetition espacee").verdict)
        assertEquals(1f, judge("La durée de la répétition espacée", "la duree de la repetition espacee").coverage, 0.0001f)
        assertEquals(Verdict.RIGHT, judge("Capacité limitée", "capacite limitee").verdict)
        // And the other way round: a card written without accents, an answer with them.
        assertEquals(Verdict.RIGHT, judge("Capacite limitee", "capacité limitée").verdict)
        // Accents do not make another word right.
        assertEquals(Verdict.WRONG, judge("Capacité limitée", "vitesse elevee").verdict)
    }

    @Test
    fun aFormulaIsAKeyLikeANumber() {
        assertEquals(Verdict.RIGHT, judge("H2O", "h2o").verdict)
        assertEquals(Verdict.WRONG, judge("H2O", "CO2").verdict)
    }

    @Test
    fun anExpectedAnswerOfLittleWordsIsRightWhenTheAttemptBeginsWithIt() {
        assertEquals(Verdict.RIGHT, judge("Oui", "Oui, effectivement").verdict)
        assertEquals(Verdict.RIGHT, judge("Oui", "oui").verdict)
        assertEquals(Verdict.WRONG, judge("Oui", "Non").verdict)
        assertEquals(Verdict.WRONG, judge("Oui", "Non, ou plutôt oui").verdict)
        assertEquals(Verdict.RIGHT, judge("Pas du tout", "Pas du tout, au contraire").verdict)
        assertEquals(Verdict.WRONG, judge("Pas du tout", "Pas tout").verdict)
    }

    @Test
    fun anExpectedAnswerOfLittleWordsFallsBackToTheFoldedText() {
        val same = judge("Pour le moins", "POUR LE MOINS !")
        assertEquals(Verdict.RIGHT, same.verdict)
        assertEquals(1f, same.coverage, 0.0001f)
        val other = judge("Pour le moins", "Pour moi")
        assertEquals(Verdict.WRONG, other.verdict)
        assertEquals(0f, other.coverage, 0.0001f)
    }

    @Test
    fun anExpectedAnswerWithDecomposedAccentsIsMetWithOrWithoutThem() {
        val decomposedParis = Normalizer.normalize("à Paris", Normalizer.Form.NFD)
        assertRight(decomposedParis, "à Paris")
        assertRight(decomposedParis, "a paris")
        val decomposedWar = Normalizer.normalize("après la guerre", Normalizer.Form.NFD)
        assertRight(decomposedWar, "après la guerre")
        assertRight(decomposedWar, "apres la guerre")
    }

    @Test
    fun aFigureGluedToLettersLosesItsAccents() {
        assertRight("1ère guerre mondiale", "1ere guerre mondiale")
        assertRight("1ère", "1ere")
    }

    @Test
    fun aFeminineOrPluralTypedWithoutAccentsMeetsItsMasculine() {
        assertRight("dernier", "derniere")
        assertRight("dernier", "dernière")
        assertRight("fondé", "fondee")
        assertRight("fondé", "fondees")
    }

    @Test
    fun aContentWordTypedAsALittleWordIsFound() {
        assertRight("Sûr", "sur")
    }

    @Test
    fun anElidedLittleWordAnswerIsMetWithoutTheElision() {
        assertRight("L'été", "été")
        assertRight("L'été", "ete")
        assertEquals(Verdict.WRONG, judge("L'été", "hiver").verdict)
    }

    @Test
    fun aFigureAndItsUnitAreOneOrTwoWordsAlike() {
        assertRight("10 km", "10km")
        assertRight("10km", "10 km")
        assertNotRight(judge("10km", "km"))
        assertRight("B12", "B 12")
    }

    private fun assertNotRight(j: Judgement) = assertTrue(j.verdict != Verdict.RIGHT)

    @Test
    fun aHyphenInAFormulaOrNameDoesNotMatter() {
        assertRight("UTF-8", "UTF8")
        assertRight("UTF8", "UTF-8")
    }

    @Test
    fun subscriptsAreTypedAsFigures() {
        assertRight("CO\u2082", "CO2")
        assertRight("H\u2082O", "H2O")
    }

    @Test
    fun aNumberWithItsThousandsSetApartIsOneNumberAfterAComma() {
        assertRight("En 1914, 150 000 morts", "en 1914 150 000 morts")
    }

    @Test
    fun twelveOrTwentyGuessesWithTheRightOneArePartlyRightAndDiluted() {
        val twelve = judgeCapital("Paris Londres Rome Madrid Berlin Vienne Prague Lisbonne Dublin Oslo Stockholm Helsinki")
        assertEquals(Verdict.PARTIAL, twelve.verdict)
        assertEquals(CardJudge.DILUTED_NOTE, twelve.note)
        assertEquals("diluted", twelve.note)
        assertEquals(1f, twelve.coverage, 0.0001f)
        val twenty =
            judgeCapital(
                "Paris Londres Rome Madrid Berlin Vienne Prague Lisbonne Dublin Oslo Stockholm Helsinki " +
                    "Varsovie Budapest Athènes Bruxelles Amsterdam Copenhague Bucarest Sofia",
            )
        assertEquals(Verdict.PARTIAL, twenty.verdict)
        assertEquals(CardJudge.DILUTED_NOTE, twenty.note)
    }

    @Test
    fun sayingTheQuestionAgainNeverDilutes() {
        val j = judgeCapital("La capitale de la France est Paris, sur la Seine")
        assertEquals(Verdict.RIGHT, j.verdict)
        assertNull(j.note)
    }

    @Test
    fun aShortExplanationIsNotDiluted() {
        // Beside the question's capitale and france: paris, grande, ville, trouve, seine (5 keys, under 8).
        val j = judgeCapital("Paris est la capitale de la France, c'est la grande ville qui se trouve sur la Seine")
        assertEquals(Verdict.RIGHT, j.verdict)
        assertNull(j.note)
    }

    @Test
    fun aLongHonestAnswerThatExplainsItIsRightWithoutNote() {
        // 32 words, 18 of them little words (la, de, la, est, une, sur, la, dans, le, du, où, se, le, le, et, la, depuis, des):
        // 56 percent, far above the share under which an answer reads like a list.
        val said =
            "La capitale de la France est Paris, une ville située sur la Seine, dans le nord du pays, où se trouvent " +
                "le gouvernement, le Parlement et la tour Eiffel depuis des siècles."
        val item = Fx.item(0).copy(prompt = capitalQuestion, expected = "Paris")
        val attempt = Fx.attempt(said)
        val j = RulesJudge.judge(item, attempt, "fr")
        assertEquals(Verdict.RIGHT, j.verdict)
        assertNull(j.note)
        assertEquals(1f, j.coverage, 0.0001f)
        assertEquals(1, j.matched.size)
        assertFalse(RulesJudge.contestable(item, attempt, j))
    }

    @Test
    fun twelveCapitalsSeparatedByCommasArePartlyRightAndDiluted() {
        val j = judgeCapital("Paris, Londres, Rome, Madrid, Berlin, Vienne, Prague, Lisbonne, Dublin, Oslo, Stockholm, Helsinki")
        assertEquals(Verdict.PARTIAL, j.verdict)
        assertEquals(CardJudge.DILUTED_NOTE, j.note)
    }

    @Test
    fun anExplanationOfTwentyWordsWithNineContentWordsIsRight() {
        // 20 words: paris (the answer), grande, ville, vivent, gens, seine, gouvernement, politique, musées are the 9 content words, none
        // of them the question's; the other 11 (est, une, très, où, des, avec, la, le, et, aussi, ses) are little words.
        val j = judgeCapital("Paris est une très grande ville où vivent des gens, avec la Seine, le gouvernement politique et aussi ses musées")
        assertEquals(Verdict.RIGHT, j.verdict)
        assertNull(j.note)
    }

    @Test
    fun anExpectedAnswerOfFourKeysIsNeverDiluted() {
        val j = judge(sleep, "$sleep cerveau neurones hippocampe cortex mémoire nuit rêves cycles repos hormones")
        assertEquals(Verdict.RIGHT, j.verdict)
        assertNull(j.note)
    }

    @Test
    fun aLongAnswerTakesTheStricterOfRulesAndSelfGrade() {
        val rightAskedPartial = judge(sleep, sleep, longAnswer = true, self = Verdict.PARTIAL)
        assertEquals(Verdict.PARTIAL, rightAskedPartial.verdict)
        assertEquals(EvidenceClass.SELF, rightAskedPartial.evidence)
        assertEquals(Verdict.WRONG, judge(sleep, sleep, longAnswer = true, self = Verdict.WRONG).verdict)
        assertEquals(Verdict.PARTIAL, judge(sleep, "sommeil profond", longAnswer = true, self = Verdict.RIGHT).verdict)
        assertEquals(Verdict.RIGHT, judge(sleep, sleep, longAnswer = true, self = Verdict.RIGHT).verdict)
        val rules = judge(sleep, "sommeil profond", longAnswer = true, self = Verdict.RIGHT)
        assertEquals(EvidenceClass.SELF, rules.evidence)
        assertNull(rules.note)
    }

    @Test
    fun aLongAnswerWithAlmostNothingFoundAndSelfRightIsADisagreement() {
        val j = judge(sleep, "Le café est chaud", longAnswer = true, self = Verdict.RIGHT)
        assertEquals(Verdict.PARTIAL, j.verdict)
        assertEquals(EvidenceClass.SELF, j.evidence)
        assertEquals("disagreement", j.note)
        assertEquals(0f, j.coverage, 0.0001f)
    }

    @Test
    fun aLongAnswerWithSomeContentAndSelfRightStaysWrongWithoutNote() {
        val j = judge(sleep, "les souvenirs", longAnswer = true, self = Verdict.RIGHT)
        assertEquals(Verdict.WRONG, j.verdict)
        assertEquals(EvidenceClass.SELF, j.evidence)
        assertNull(j.note)
    }

    @Test
    fun aShortAnswerIsSelfGradedWithTheCoverageStillReported() {
        val up = judge(sleep, "sommeil profond", self = Verdict.RIGHT)
        assertEquals(Verdict.RIGHT, up.verdict)
        assertEquals(EvidenceClass.SELF, up.evidence)
        assertEquals(0.5f, up.coverage, 0.0001f)
        assertEquals(listOf("sommeil", "profond"), up.matched)
        val down = judge(sleep, sleep, self = Verdict.WRONG)
        assertEquals(Verdict.WRONG, down.verdict)
        assertEquals(EvidenceClass.SELF, down.evidence)
        assertEquals(1f, down.coverage, 0.0001f)
    }

    @Test
    fun aSelfGradeThatIsDeclinedOrRejectedIsIgnored() {
        for (self in listOf(Verdict.DECLINED, Verdict.REJECTED)) {
            val short = judge(sleep, "sommeil profond", self = self)
            assertEquals(Verdict.PARTIAL, short.verdict)
            assertEquals(EvidenceClass.RULES, short.evidence)
            val long = judge(sleep, "sommeil profond", longAnswer = true, self = self)
            assertEquals(Verdict.PARTIAL, long.verdict)
            assertEquals(EvidenceClass.RULES, long.evidence)
        }
    }

    @Test
    fun theJudgementIsAlwaysByTheRulesEngine() {
        assertEquals(AiEngineKind.RULES, judge(sleep, "sommeil profond", self = Verdict.RIGHT).engine)
        assertEquals(AiEngineKind.RULES, judge(sleep, sleep, longAnswer = true, self = Verdict.RIGHT).engine)
    }

    @Test
    fun contestableOnlyForPartialOrWrongByRulesWithEnoughCoverage() {
        val item = card(sleep)
        val attempt = Fx.attempt("sommeil profond")
        fun contestable(j: Judgement) = RulesJudge.contestable(item, attempt, j)
        assertTrue(contestable(judge(sleep, "sommeil profond")))
        assertTrue(contestable(judge(sleep, "les souvenirs")))
        assertFalse(contestable(judge(sleep, "Le café est chaud")))
        assertFalse(contestable(judge(sleep, sleep)))
        assertFalse(contestable(judge(sleep, "sommeil profond", self = Verdict.PARTIAL)))
        assertTrue(contestable(Judgement(Verdict.WRONG, EvidenceClass.RULES, AiEngineKind.RULES, coverage = Thresholds.CONTEST_MIN_COVERAGE)))
        assertFalse(contestable(Judgement(Verdict.WRONG, EvidenceClass.RULES, AiEngineKind.RULES, coverage = 0.19f)))
        assertFalse(contestable(Judgement(Verdict.RIGHT, EvidenceClass.RULES, AiEngineKind.RULES, coverage = 0.9f)))
        assertFalse(contestable(Judgement(Verdict.PARTIAL, EvidenceClass.SELF, AiEngineKind.RULES, coverage = 0.9f)))
    }

    @Test
    fun theJudgeOfAnUnknownKindDoesNotThrow() {
        val item = Fx.item(0, kind = ItemKind.EXPLAIN)
        val j = RulesJudge.judge(item, Fx.attempt("Pendant le sommeil profond"), "fr")
        assertEquals(Verdict.WRONG, j.verdict)
        assertEquals(EvidenceClass.RULES, j.evidence)
        assertEquals(AiEngineKind.RULES, j.engine)
        assertEquals("no judge", j.note)
    }

    @Test
    fun aLittleWordIsHeardAsAnUnaccentedWordOnlyInAShortAnswer() {
        // "sur" alone, or nearly alone, is "sûr" typed without its accent.
        assertEquals(Verdict.RIGHT, judge("Sûr", "sur").verdict)
        assertEquals(Verdict.RIGHT, judge("Sûr", "bien sur").verdict)
        // Inside a sentence it is the preposition: a wrong answer does not become right because it holds a little word.
        assertEquals(Verdict.WRONG, judge("Sûr", "Il compte sur ses amis").verdict)
        assertEquals(Verdict.WRONG, judge("Le maïs", "mais non, pas du tout cela").verdict)
        assertEquals(Verdict.RIGHT, judge("Le maïs", "le mais").verdict)
        // The word itself, with its accent, is found in an answer of any length.
        assertEquals(Verdict.RIGHT, judge("Sûr", "Il faut en être sûr avant de répondre").verdict)
    }

    @Test
    fun aLittleWordOfTheAnswerIsNotTheExpectedWordItLooksLike() {
        // "par" shares a stem form with "Paris": a little word is heard by its exact spelling only.
        assertEquals(Verdict.WRONG, judge("Paris", "par").verdict)
        assertEquals(Verdict.WRONG, judge("Paris", "Lyon, par exemple").verdict)
        assertEquals(Verdict.RIGHT, judge("Paris", "paris").verdict)
    }

    @Test
    fun aPowerIsReadApartFromItsNumber() {
        assertEquals(Verdict.RIGHT, judge("10⁶", "10^6").verdict)
        assertEquals(Verdict.RIGHT, judge("10⁶", "10 puissance 6").verdict)
        assertEquals(Verdict.WRONG, judge("10⁶", "106").verdict)
        assertEquals(Verdict.RIGHT, judge("6,02 × 10²³", "6,02 x 10^23").verdict)
    }

    @Test
    fun aFirstArticleIsLeftOutOfAnAnswerOfLittleWordsAndNothingElseIs() {
        assertEquals(Verdict.RIGHT, judge("Le même", "même").verdict)
        assertEquals(Verdict.RIGHT, judge("Le même", "le même").verdict)
        assertEquals(Verdict.RIGHT, judge("Il y a", "il y a").verdict)
        assertEquals(Verdict.WRONG, judge("Il y a", "il faut").verdict)
    }

    @Test
    fun littleWordsBeforeTheAnswerDoNotHideIt() {
        assertEquals(Verdict.RIGHT, judge("Est", "à l'est").verdict)
        assertEquals(Verdict.RIGHT, judge("L'été", "à l'été").verdict)
        assertEquals(Verdict.RIGHT, judge("Sûr", "c'est sur").verdict)
        // Still not in a sentence, and still not another answer.
        assertEquals(Verdict.WRONG, judge("Sûr", "Il compte sur ses amis").verdict)
        assertEquals(Verdict.WRONG, judge("Est", "à l'ouest").verdict)
        assertEquals(Verdict.WRONG, judge("Il y a", "il faut").verdict)
    }

    @Test
    fun anAnswerWrittenWithSignsIsComparedAsWritten() {
        assertEquals(Verdict.RIGHT, judge("==", "==").verdict)
        assertEquals(Verdict.RIGHT, judge("==", " `==` ").verdict)
        assertEquals(Verdict.WRONG, judge("==", "=").verdict)
        assertEquals(Verdict.WRONG, judge("&&", "||").verdict)
        assertEquals(Verdict.RIGHT, judge("->", "->").verdict)
        assertEquals(Verdict.RIGHT, judge("+", "+").verdict)
        assertEquals(Verdict.WRONG, judge("+", "-").verdict)
    }

    @Test
    fun aNameWithASignIsNotTheNameWithoutIt() {
        assertEquals(Verdict.RIGHT, judge("C++", "c++").verdict)
        assertEquals(Verdict.RIGHT, judge("C++", "C++.").verdict)
        assertEquals(Verdict.WRONG, judge("C++", "C").verdict)
        assertEquals(Verdict.WRONG, judge("C++", "C#").verdict)
        assertEquals(Verdict.RIGHT, judge("C#", "c#").verdict)
        assertEquals(Verdict.RIGHT, judge("C", "C").verdict)
        assertEquals(Verdict.WRONG, judge("C", "C++").verdict)
        // The punctuation of a sentence is no sign: an answer of little words is still read word by word.
        assertEquals(Verdict.RIGHT, judge("Oui", "Oui !").verdict)
    }

    @Test
    fun aKeyboardSignIsTheSignItIsTypedAs() {
        val pairs =
            listOf(
                "\u2264" to "<=", "\u2265" to ">=", "\u2260" to "!=", "<>" to "!=", "\u2192" to "->", "\u21D2" to "=>",
                "\u00D7" to "*", "\u00F7" to "/", "\u2212" to "-", "\u2026" to "...",
            )
        for ((sign, typed) in pairs) {
            assertTrue("$sign / $typed", TextKit.sameSigns(sign, typed))
            assertTrue("$typed / $sign", TextKit.sameSigns(typed, sign))
        }
        assertTrue(TextKit.sameSigns("!=", "<>"))
        assertTrue(TextKit.sameSigns("\u2764", "\u2764\uFE0F"))
        assertTrue(TextKit.sameSigns("\u2764\uFE0F", "\u2764"))
        assertEquals(Verdict.RIGHT, judge("\u2264", "<=").verdict)
        assertEquals(Verdict.RIGHT, judge("->", "\u2192").verdict)
    }

    @Test
    fun aSignIsNotAnotherSign() {
        assertFalse(TextKit.sameSigns("<", "<="))
        assertFalse(TextKit.sameSigns("<=", "<"))
        assertFalse(TextKit.sameSigns(">", ">="))
        assertFalse(TextKit.sameSigns("\u2192", "=>"))
        assertFalse(TextKit.sameSigns("\u2264", "<"))
        assertEquals(Verdict.WRONG, judge("<", "<=").verdict)
    }

    @Test
    fun aSignTypedInASentenceIsRight() {
        assertEquals(Verdict.RIGHT, judge("C++", "Le C++").verdict)
        assertEquals(Verdict.RIGHT, judge("C++", "C++ (1985)").verdict)
        assertEquals(Verdict.RIGHT, judge("==", "l'op\u00E9rateur ==").verdict)
        assertEquals(Verdict.RIGHT, judge("C++", "c++, je crois").verdict)
        // Four chunks at most.
        assertTrue(TextKit.sameSigns("C++", "langage C++ de Stroustrup"))
        assertFalse(TextKit.sameSigns("C++", "le langage C++ de Stroustrup"))
    }

    @Test
    fun anotherSignInTheAnswerIsNotTheSign() {
        assertEquals(Verdict.WRONG, judge("C++", "C").verdict)
        assertEquals(Verdict.WRONG, judge("C++", "C#").verdict)
        assertEquals(Verdict.WRONG, judge("C++", "c+++").verdict)
        assertEquals(Verdict.WRONG, judge("C++", "le C++ ou le C#").verdict)
        assertEquals(Verdict.WRONG, judge("==", "= ou ==").verdict)
        // An expected answer with a space inside is compared whole.
        assertFalse(TextKit.sameSigns("a + b", "oui a + b"))
        assertTrue(TextKit.sameSigns("a + b", "A+B"))
    }

    @Test
    fun anExpectedAnswerOfQuotesOnlyIsComparedWithItsQuotes() {
        assertEquals(Verdict.RIGHT, judge("\"\"\"", "\"\"\"").verdict)
        assertEquals(Verdict.RIGHT, judge("`", " ` ").verdict)
        assertEquals(Verdict.RIGHT, judge("\"", "\u201C").verdict)
        assertEquals(Verdict.WRONG, judge("\"\"\"", "\"\"").verdict)
        assertEquals(Verdict.WRONG, judge("`", "'").verdict)
        assertFalse(TextKit.sameSigns("`", ""))
    }

    @Test
    fun aSignElsewhereThanOnTheNameDoesNotMakeALittleWordAnswerWrong() {
        assertEquals(Verdict.RIGHT, judge("Oui", "oui \uD83D\uDC4D").verdict)
        assertEquals(Verdict.RIGHT, judge("Oui", "Oui + merci").verdict)
        assertEquals(Verdict.WRONG, judge("Oui", "non \uD83D\uDC4D").verdict)
        // A sign stuck to the name is another name.
        assertEquals(Verdict.WRONG, judge("C", "c++").verdict)
        assertEquals(Verdict.WRONG, judge("C", "(c#)").verdict)
        assertEquals(Verdict.RIGHT, judge("C", "c").verdict)
    }
}
