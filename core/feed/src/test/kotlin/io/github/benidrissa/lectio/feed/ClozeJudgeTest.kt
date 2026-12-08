package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.Judgement
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.model.ItemKind
import org.junit.Assert.assertEquals
import org.junit.Test

/** The judge of a blank: one word, judged exactly, forgiving accents, case, plurals and a slip of the finger on a long word. */
class ClozeJudgeTest {
    private fun judge(expected: String, said: String, language: String = "fr", self: Verdict? = null): Judgement =
        ClozeJudge.judge(Fx.item(0, kind = ItemKind.CLOZE).copy(expected = expected, minWords = 1), Fx.attempt(said, selfGrade = self), language)

    private fun verdict(expected: String, said: String, language: String = "fr"): Verdict = judge(expected, said, language).verdict

    @Test
    fun theExactWordIsRight() {
        assertEquals(Verdict.RIGHT, verdict("hippocampe", "hippocampe"))
    }

    @Test
    fun accentsAndCapitalsDoNotMatter() {
        assertEquals(Verdict.RIGHT, verdict("Hippocampe", "hippocampe"))
        assertEquals(Verdict.RIGHT, verdict("hippocampe", "HIPPOCAMPE"))
        assertEquals(Verdict.RIGHT, verdict("Hippocampe", "  Hippocampe  "))
        assertEquals(Verdict.RIGHT, verdict("événement", "evenement"))
    }

    @Test
    fun oneWrongLetterIsForgivenFromSevenLetters() {
        // "neurone" and "neurane": 7 letters, one letter changed, not the first.
        assertEquals(Verdict.RIGHT, verdict("neurone", "neurane"))
    }

    @Test
    fun oneWrongLetterIsNotForgivenUnderSevenLetters() {
        // "axone" and "ixone": 5 letters; "cortex" and "cortax": 6 letters. One letter makes a short word another word.
        assertEquals(Verdict.WRONG, verdict("axone", "ixone"))
        assertEquals(Verdict.WRONG, verdict("cortex", "cortax"))
    }

    @Test
    fun theFirstLetterIsNeverForgiven() {
        // "afférent" and "efférent" are two words, one letter apart: the first.
        assertEquals(Verdict.WRONG, verdict("afférent", "efférent"))
        assertEquals(Verdict.WRONG, verdict("neurone", "meurone"))
    }

    @Test
    fun twoWrongLettersAreNeverForgiven() {
        // "hippocampe" (10 letters) and "hipocamp": one p dropped, the last e dropped: distance 2.
        assertEquals(Verdict.WRONG, verdict("hippocampe", "hipocamp"))
        // Two letters turn a word into its opposite.
        assertEquals(Verdict.WRONG, verdict("intracellulaire", "extracellulaire"))
    }

    @Test
    fun twoWrongLettersAreNotForgivenInAWordOfNineLetters() {
        // "cognitive" (9 letters) and "cagnitave": o to a, then i to a: distance 2.
        assertEquals(Verdict.WRONG, verdict("cognitive", "cagnitave"))
    }

    @Test
    fun threeWrongLettersAreNotForgivenWhateverTheLength() {
        // "hippocampe" and "hipacampa": one p dropped, o to a, e to a: distance 3.
        assertEquals(Verdict.WRONG, verdict("hippocampe", "hipacampa"))
    }

    @Test
    fun aSwapOfTwoNeighbouringLettersIsOneEdit() {
        // "neurone" and "nuerone": e and u swapped. As two substitutions it would be 2, which is never forgiven.
        assertEquals(Verdict.RIGHT, verdict("neurone", "nuerone"))
    }

    @Test
    fun theSameStemIsRight() {
        // "cible" has 5 letters, so no edit is forgiven: only the stem brings "cibles" to it.
        assertEquals(Verdict.RIGHT, verdict("cible", "cibles"))
        assertEquals(Verdict.RIGHT, verdict("cibles", "cible"))
    }

    @Test
    fun aFigureWrittenWithOtherSeparatorsIsTheSameNumber() {
        assertEquals(Verdict.RIGHT, verdict("1000", "1 000"))
        assertEquals(Verdict.RIGHT, verdict("1000", "1.000"))
        assertEquals(Verdict.RIGHT, verdict("1000", "1,000"))
        assertEquals(Verdict.RIGHT, verdict("1 000", "1000"))
        assertEquals(Verdict.RIGHT, verdict("3,5", "3.5"))
    }

    @Test
    fun aFigureHasNoTolerance() {
        assertEquals(Verdict.WRONG, verdict("1000", "1001"))
        // Two digits swapped: a date, not a typing slip.
        assertEquals(Verdict.WRONG, verdict("1798", "1789"))
        assertEquals(Verdict.WRONG, verdict("4", "5"))
    }

    @Test
    fun aWordIsNotAFigureUnlessItNamesIt() {
        assertEquals(Verdict.WRONG, verdict("4", "kilo"))
        assertEquals(Verdict.WRONG, verdict("hippocampe", "1914"))
        assertEquals(Verdict.RIGHT, verdict("4", "quatre"))
    }

    @Test
    fun anArticleBeforeTheWordIsDropped() {
        // "la" is a little word of French.
        assertEquals(Verdict.RIGHT, verdict("photosynthèse", "la photosynthèse"))
        assertEquals(Verdict.RIGHT, verdict("hippocampe", "l'hippocampe"))
    }

    @Test
    fun aLittleWordThatIsTheAnswerIsKept() {
        assertEquals(Verdict.RIGHT, verdict("la", "la"))
    }

    @Test
    fun twoDifferentWordsAreWrong() {
        assertEquals(Verdict.WRONG, verdict("cortex", "thalamus"))
    }

    @Test
    fun moreContentWordsThanExpectedIsWrong() {
        assertEquals(Verdict.WRONG, verdict("cortex", "cortex thalamus"))
    }

    @Test
    fun aBlankTextIsWrong() {
        assertEquals(Verdict.WRONG, verdict("cortex", ""))
        assertEquals(Verdict.WRONG, verdict("cortex", "   "))
    }

    @Test
    fun aRightAnswerIsExactWithFullCoverageAndTheExpectedWords() {
        val j = judge("Hippocampe", "hippocampe")
        assertEquals(Verdict.RIGHT, j.verdict)
        assertEquals(EvidenceClass.EXACT, j.evidence)
        assertEquals(AiEngineKind.RULES, j.engine)
        assertEquals(1f, j.coverage, 0f)
        assertEquals(listOf("hippocampe"), j.matched)
    }

    @Test
    fun aWrongAnswerIsExactWithNoCoverage() {
        val j = judge("cortex", "thalamus")
        assertEquals(Verdict.WRONG, j.verdict)
        assertEquals(EvidenceClass.EXACT, j.evidence)
        assertEquals(0f, j.coverage, 0f)
        assertEquals(emptyList<String>(), j.matched)
    }

    @Test
    fun aSelfGradeIsIgnored() {
        assertEquals(Verdict.WRONG, judge("cortex", "thalamus", self = Verdict.RIGHT).verdict)
        assertEquals(Verdict.RIGHT, judge("cortex", "cortex", self = Verdict.WRONG).verdict)
        assertEquals(EvidenceClass.EXACT, judge("cortex", "thalamus", self = Verdict.RIGHT).evidence)
    }

    @Test
    fun theRulesJudgeHandsAClozeToThisJudge() {
        val item = Fx.item(0, kind = ItemKind.CLOZE).copy(expected = "cortex")
        val j = RulesJudge.judge(item, Fx.attempt("cortex"), "fr")
        assertEquals(Verdict.RIGHT, j.verdict)
        assertEquals(EvidenceClass.EXACT, j.evidence)
    }

    @Test
    fun theJudgeNeverGivesPartial() {
        for (said in listOf("cortex", "cortax", "cortex thalamus", "", "4")) {
            val v = verdict("cortex", said)
            assertEquals(said, true, v == Verdict.RIGHT || v == Verdict.WRONG)
        }
    }

    @Test
    fun aFigureWithAUnitOrAWordBesideItIsRight() {
        assertEquals(Verdict.RIGHT, verdict("3,5", "3,5 kg"))
        assertEquals(Verdict.RIGHT, verdict("3,5", "3.5 kg"))
        assertEquals(Verdict.RIGHT, verdict("4", "environ 4"))
        assertEquals(Verdict.RIGHT, verdict("4", "4 éléments"))
        assertEquals(Verdict.RIGHT, verdict("4", "4kg"))
        assertEquals(Verdict.RIGHT, verdict("1000", "environ 1 000 mètres"))
    }

    @Test
    fun aFigureAnswerWithTwoNumbersOrAnotherFigureIsWrong() {
        assertEquals(Verdict.WRONG, verdict("4", "4 ou 5"))
        assertEquals(Verdict.WRONG, verdict("4", "4 4"))
        assertEquals(Verdict.WRONG, verdict("4", "34"))
        assertEquals(Verdict.WRONG, verdict("3,5", "3 kg"))
        assertEquals(Verdict.WRONG, verdict("4", "4 ou 5 environ"))
    }

    @Test
    fun aFigureAnswerWithMoreThanTwoOtherWordsIsWrong() {
        assertEquals(Verdict.WRONG, verdict("4", "environ 4 petits éléments"))
        assertEquals(Verdict.WRONG, verdict("4", "environ 4 petits éléments distincts"))
        // Little words are not counted: "sur" is one, so two other words are left.
        assertEquals(Verdict.RIGHT, verdict("4", "environ 4 sur dix"))
    }

    @Test
    fun aFigureAnswerWithoutTheFigureIsWrong() {
        assertEquals(Verdict.WRONG, verdict("4", "environ cinq"))
        assertEquals(Verdict.WRONG, verdict("4", "kg"))
        // In letters it is still the figure.
        assertEquals(Verdict.RIGHT, verdict("4", "environ quatre"))
    }

    @Test
    fun aFigureInPiecesIsNotTheFigure() {
        assertEquals(Verdict.WRONG, verdict("1000", "10 00"))
        assertEquals(Verdict.WRONG, verdict("123", "12 3"))
    }

    @Test
    fun aWordWithAFigureTypedInPiecesIsRight() {
        assertEquals(Verdict.RIGHT, verdict("CO2", "CO 2"))
        assertEquals(Verdict.RIGHT, verdict("CO2", "co 2"))
        assertEquals(Verdict.RIGHT, verdict("H2O", "H 2 O"))
        assertEquals(Verdict.RIGHT, verdict("CO2", "CO₂"))
    }

    @Test
    fun aWordWithAFigureTypedInPiecesMustBeTheSameWord() {
        assertEquals(Verdict.WRONG, verdict("CO2", "CO 3"))
        assertEquals(Verdict.WRONG, verdict("CO2", "CO"))
        assertEquals(Verdict.WRONG, verdict("H2O", "H 2"))
        assertEquals(Verdict.WRONG, verdict("H2O", "H 2 O 2"))
    }

    @Test
    fun aWordTypedInPiecesIsRightWithoutTolerance() {
        assertEquals(Verdict.RIGHT, verdict("cortex", "cor tex"))
        assertEquals(Verdict.RIGHT, verdict("photosynthèse", "photo synthese"))
        // Glued, the pieces make "cortax": one wrong letter is forgiven for a word typed whole, not for one typed in pieces.
        assertEquals(Verdict.WRONG, verdict("cortex", "cor tax"))
    }

    @Test
    fun theNewWaysToBeRightGiveTheSameJudgementAsAnExactAnswer() {
        val j = judge("CO2", "CO 2")
        assertEquals(Verdict.RIGHT, j.verdict)
        assertEquals(EvidenceClass.EXACT, j.evidence)
        assertEquals(1f, j.coverage, 0f)
        assertEquals(listOf("co2"), j.matched)
        assertEquals(listOf("4"), judge("4", "environ 4").matched)
    }
    @Test
    fun aFigureMayBeGivenInLetters() {
        assertEquals(Verdict.RIGHT, verdict("4", "quatre"))
        assertEquals(Verdict.RIGHT, verdict("4", "quatre éléments"))
        assertEquals(Verdict.RIGHT, verdict("20", "twenty"))
        assertEquals(Verdict.RIGHT, verdict("1", "un"))
        assertEquals(Verdict.WRONG, verdict("4", "cinq"))
        // A word that is not a figure is not read as one elsewhere.
        assertEquals(Verdict.WRONG, verdict("cortex", "quatre"))
        // Beside the figure itself, a number in letters is a word like another; and two number words are another number.
        assertEquals(Verdict.RIGHT, verdict("4", "4 sur dix"))
        assertEquals(Verdict.WRONG, verdict("4", "quatre-vingts"))
        assertEquals(Verdict.WRONG, verdict("4", "quatre cents"))
    }
}
