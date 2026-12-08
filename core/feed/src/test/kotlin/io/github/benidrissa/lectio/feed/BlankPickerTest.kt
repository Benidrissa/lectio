package io.github.benidrissa.lectio.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BlankPickerTest {
    private fun words(sentence: String, language: String, seeds: IntRange = 0 until 200): Set<String> =
        seeds.map { BlankPicker.pick(sentence, language, it.toLong())!!.word }.toSet()

    /** A sentence of exactly [count] words whose only candidate is its last word, "marathon". */
    private fun sentenceOf(count: Int): String {
        val fillers = (0 until count - 2).map { "q" + ('a' + it % 26) + ('a' + it / 26) }
        return (listOf("begin") + fillers + "marathon").joinToString(" ")
    }

    @Test
    fun a_figure_is_taken_before_a_capitalised_term_and_a_long_word() {
        val sentence = "Memory researchers measured 1885 curves, then Ebbinghaus described forgetting patiently."
        val blank = BlankPicker.pick(sentence, "en", 7)!!
        assertEquals("1885", blank.word)
        assertEquals(3, blank.tokenIndex)
    }

    @Test
    fun a_capitalised_term_is_taken_before_a_long_word() {
        val sentence = "Students often forget what Ebbinghaus measured during experiments yesterday."
        val blank = BlankPicker.pick(sentence, "en", 3)!!
        assertEquals("Ebbinghaus", blank.word)
        assertEquals(4, blank.tokenIndex)
    }

    @Test
    fun the_longest_word_is_taken_when_there_is_neither_figure_nor_capital() {
        val sentence = "the slow river carried heavy timber toward distant villages"
        assertEquals(setOf("villages"), words(sentence, "en"))
        assertEquals(8, BlankPicker.pick(sentence, "en", 1)!!.tokenIndex)
    }

    @Test
    fun a_decimal_figure_keeps_its_separator() {
        val blank = BlankPicker.pick("The ratio was 3,5 to one in most old surveys", "en", 0)!!
        assertEquals("3,5", blank.word)
    }

    @Test
    fun the_first_word_is_never_blanked_even_when_it_is_the_only_figure() {
        val sentence = "1885 was when the old library burned down quietly"
        val taken = words(sentence, "en")
        assertTrue("1885" !in taken)
        assertEquals(setOf("library", "quietly"), taken)
    }

    @Test
    fun the_first_word_is_never_blanked_even_when_it_is_the_only_capital() {
        val sentence = "Ebbinghaus measured forgetting curves slowly over many weeks"
        for (seed in 0L until 200L) assertNotEquals(0, BlankPicker.pick(sentence, "en", seed)!!.tokenIndex)
    }

    @Test
    fun a_figure_that_occurs_twice_is_never_blanked() {
        val sentence = "In 1885 the old mill closed, and in 1885 the village shrank slowly."
        assertEquals(setOf("village"), words(sentence, "en"))
    }

    @Test
    fun the_same_number_written_two_ways_counts_as_one_occurrence() {
        val sentence = "The census counted 1.000 people, then 1,000 more, whispered historians quietly"
        assertEquals(setOf("historians"), words(sentence, "en"))
    }

    @Test
    fun a_word_whose_stem_occurs_twice_is_never_blanked_english() {
        val sentence = "Old memories fade, yet one memory outlasts them all"
        assertEquals(setOf("outlasts"), words(sentence, "en"))
    }

    @Test
    fun a_word_whose_stem_occurs_twice_is_never_blanked_french() {
        val sentence = "Chaque soir on revoit les études et une étude du jour sans effort"
        val taken = words(sentence, "fr")
        assertTrue("étude" !in taken && "études" !in taken)
        assertTrue(setOf("revoit", "effort").containsAll(taken))
    }

    @Test
    fun six_words_give_no_blank_and_seven_give_one() {
        assertNull(BlankPicker.pick(sentenceOf(6), "en", 0))
        val blank = BlankPicker.pick(sentenceOf(7), "en", 0)
        assertNotNull(blank)
        assertEquals("marathon", blank!!.word)
    }

    @Test
    fun forty_five_words_give_a_blank_and_forty_six_give_none() {
        val blank = BlankPicker.pick(sentenceOf(45), "en", 0)
        assertNotNull(blank)
        assertEquals(44, blank!!.tokenIndex)
        assertNull(BlankPicker.pick(sentenceOf(46), "en", 0))
    }

    @Test
    fun a_capital_after_a_colon_a_quote_or_a_parenthesis_is_not_a_capitalised_term() {
        val sentences =
            listOf(
                "He wrote one note: Paris mattered, said historians carefully",
                "She said «Paris mattered most» to historians nowadays",
                "She said \"Paris mattered most\" to historians nowadays",
                "She said (Paris mattered most) to historians nowadays",
                "She said “Paris mattered most” to historians nowadays",
            )
        for (sentence in sentences) assertEquals(sentence, setOf("historians"), words(sentence, "en"))
    }

    @Test
    fun a_capital_in_the_middle_of_a_sentence_is_a_capitalised_term() {
        assertEquals(setOf("Paris"), words("She said that Paris mattered most to historians nowadays", "en"))
    }

    @Test
    fun a_stop_word_is_never_blanked() {
        val long = "Les enfants lisent cependant des livres partout"
        assertEquals(setOf("enfants", "partout"), words(long, "fr"))
        val capital = "Les enfants lisent. Cependant partout leurs livres dorment"
        val taken = words(capital, "fr")
        assertTrue("Cependant" !in taken)
        assertTrue(setOf("enfants", "partout", "dorment").containsAll(taken))
    }

    @Test
    fun the_same_seed_always_gives_the_same_blank() {
        val sentence = "the slow river carried heavy timber toward distant bridges"
        for (seed in 0L until 50L) assertEquals(BlankPicker.pick(sentence, "en", seed), BlankPicker.pick(sentence, "en", seed))
    }

    @Test
    fun over_many_seeds_every_long_word_of_the_class_comes_out() {
        val sentence = "the slow river carried heavy timber toward distant bridges"
        assertEquals(setOf("carried", "distant", "bridges"), words(sentence, "en"))
    }

    @Test
    fun over_many_seeds_every_capitalised_term_of_the_class_comes_out() {
        assertEquals(setOf("Bruno", "Clara", "Dakar"), words("Ana met Bruno and Clara near Dakar yesterday", "en"))
    }

    @Test
    fun over_many_seeds_every_figure_of_the_class_comes_out() {
        val sentence = "The 1885 flood and the 1902 flood ruined 1910 harvests entirely"
        assertEquals(setOf("1885", "1902", "1910"), words(sentence, "en"))
    }

    @Test
    fun the_positions_cut_the_text_exactly() {
        val sentences =
            listOf(
                "Memory researchers measured 1885 curves, then Ebbinghaus described forgetting patiently." to "en",
                "L'idée de la mémoire à long terme surprend Élodie depuis longtemps" to "fr",
                "Les enfants lisent. Cependant partout leurs livres dorment" to "fr",
                "The ratio was 3,5 to one in most old surveys" to "en",
            )
        for ((sentence, language) in sentences) {
            for (seed in 0L until 20L) {
                val blank = BlankPicker.pick(sentence, language, seed)!!
                assertEquals(blank.word, sentence.substring(blank.start, blank.end))
            }
        }
    }

    @Test
    fun a_capitalised_term_keeps_its_capital_in_the_blank_word() {
        val sentence = "L'idée de la mémoire à long terme surprend Élodie depuis longtemps"
        val blank = BlankPicker.pick(sentence, "fr", 0)!!
        assertEquals("Élodie", blank.word)
    }
    @Test
    fun neitherHalfOfANumberWithAPlainSpaceIsBlanked() {
        // "1 000" with an ordinary space is cut in two figures by the toolkit: a blank on "000" would ask for nothing sensible.
        val sentence = "Le pays compte 1 000 habitants dans la vallée centrale"
        val words = (0L until 50L).mapNotNull { BlankPicker.pick(sentence, "fr", it)?.word }.toSet()
        assertTrue(words.isNotEmpty())
        assertTrue("1" !in words && "000" !in words)
        // The longest word is taken instead.
        assertEquals(setOf("habitants"), words)
    }

    @Test
    fun anAccentWrittenAsALetterAndAMarkIsStillALetter() {
        // The same sentence with composed accents and with decomposed ones (as a PDF often gives them).
        val composed = "La mémoire humaine retient surtout une émotion très forte"
        val decomposed = java.text.Normalizer.normalize(composed, java.text.Normalizer.Form.NFD)
        assertTrue(decomposed.length > composed.length)
        fun blanks(sentence: String): Set<String> =
            (0L until 50L).mapNotNull { BlankPicker.pick(sentence, "fr", it)?.word }
                .map { java.text.Normalizer.normalize(it, java.text.Normalizer.Form.NFC) }.toSet()
        assertEquals(blanks(composed), blanks(decomposed))
        assertTrue("retient" in blanks(composed) || "mémoire" in blanks(composed))
    }


    // ---- the word to hide: what the reader can give from memory and type as he would write it ----

    private fun hidden(sentence: String, language: String): Set<String> = words(sentence, language, 0 until 50)

    @Test
    fun halfOfAHyphenatedTermIsNeverBlanked() {
        // "États" and "Unis" are the only capitals but they make one term.
        val sentence = "Plusieurs lois ont changé aux États-Unis pendant cette longue période politique"
        assertEquals(setOf("politique"), hidden(sentence, "fr"))
    }

    @Test
    fun halfOfAnUnderscoreNameIsNeverBlanked() {
        val sentence = "The helper get_registered_identifier returns every record quickly today"
        assertEquals(setOf("returns", "quickly"), hidden(sentence, "en"))
    }

    @Test
    fun aFigureGluedToALetterByAFullStopIsNeverBlanked() {
        val sentence = "The listing showed version 3.x installed across production servers"
        assertEquals(setOf("production"), hidden(sentence, "en"))
    }

    @Test
    fun theWordsOfTheElidedFirstWordAreNeverBlanked() {
        // "ADN" sits in the first written word "L'ADN": it would be the capitalised term otherwise.
        val sentence = "L'ADN est une molécule porteuse de l'information génétique chez tous"
        assertEquals(setOf("information"), hidden(sentence, "fr"))
    }

    @Test
    fun aListMarkerIsNotTheFirstWord() {
        val sentence = "Mémoire de travail : elle garde peu d'éléments pendant des secondes"
        for (marker in listOf("2.", "1)", "a)", "(3)", "-", "\u2022", "\u2013", "*")) {
            val taken = hidden("$marker $sentence", "fr")
            assertTrue(marker, "Mémoire" !in taken)
            assertEquals(marker, setOf("éléments", "secondes"), taken)
        }
    }

    @Test
    fun aListMarkerWithACapitalFirstWordInEnglish() {
        val sentence = "Memory is limited in capacity and duration for most adults"
        for (marker in listOf("2.", "1)", "a)", "(3)", "-", "*")) {
            assertEquals(marker, setOf("capacity", "duration"), hidden("$marker $sentence", "en"))
        }
    }

    @Test
    fun aWordWithALoweredFigureIsNeverBlanked() {
        val sentence = "The gas CO\u2082 stays in the atmosphere for centuries to come"
        assertEquals(setOf("atmosphere"), hidden(sentence, "en"))
    }

    @Test
    fun aFigureWithARaisedFigureIsNeverBlanked() {
        val sentence = "Le nombre 10\u2076 est grand pour un simple compteur"
        assertEquals(setOf("compteur"), hidden(sentence, "fr"))
    }

    @Test
    fun aWordFollowedByACaretAndAFigureIsNeverBlanked() {
        // The exponent "2" occurs twice, so it is out too; the names with a caret would be the capitalised terms.
        val sentence = "Ana wrote Kg^2 then Mol^2 beside the chart for readers"
        assertEquals(setOf("readers"), hidden(sentence, "en"))
    }

    @Test
    fun theFirstPartOfASpacedNumberHasOneToThreeDigits() {
        // "1789" and "100" are two numbers here, not "1 789 100".
        val sentence = "En 1789 100 députés se sont réunis dans la grande salle"
        assertEquals(setOf("1789", "100"), hidden(sentence, "fr"))
    }

    @Test
    fun aNumberBetweenSquareBracketsIsNeverBlanked() {
        val sentence = "Memory fades fast without any rehearsal [3] in these old studies"
        assertEquals(setOf("rehearsal"), hidden(sentence, "en"))
    }

    @Test
    fun aNumberAfterAWordOfReferenceIsNeverBlanked() {
        assertEquals(setOf("forgetting"), hidden("See figure 2 for the full curve of forgetting over time", "en"))
        assertEquals(setOf("décrite", "mémoire"), hidden("Cette courbe est décrite à la page 45 du manuel de mémoire récent", "fr"))
        assertEquals(setOf("described"), hidden("The curve is described in the old textbook, p. 45, for readers", "en"))
        assertEquals(setOf("forgetting"), hidden("See Figure 2 for the full curve of forgetting over time", "en"))
    }

    @Test
    fun theYearOfACitationAfterACommaIsNeverBlanked() {
        assertEquals(setOf("raichle"), hidden("Working memory holds few items at once (Raichle, 2002) in most adults", "en").map { it.lowercase() }.toSet())
        // Any figure between parentheses is a reference: none is hidden, comma or not.
        assertTrue("2002" !in hidden("Working memory holds few items at once (2002) in most adults", "en"))
    }

    @Test
    fun aFigureWithAMeasureComesBeforeTheOtherFigures() {
        assertEquals(setOf("70"), hidden("The sample had 12 participants and weighed 70 kg on average overall", "en"))
        assertEquals(setOf("40"), hidden("About 40% of students and 12 teachers forgot the lesson fully", "en"))
        assertEquals(setOf("25"), hidden("Le livre coûte 25 \u20AC et le cahier 3 pièces seulement ici", "fr"))
    }

    @Test
    fun aFigureFollowedByALittleWordHasNoMeasure() {
        assertEquals(setOf("5", "12", "9"), hidden("He counted 5 of the 12 boxes and 9 in total yesterday", "en"))
    }

    @Test
    fun aLineBreakHyphenIsRemovedFromTheWordButNotFromTheText() {
        val sentence = "Cette étude porte sur la mémoi-\nre des gens chez les amis"
        val blank = BlankPicker.pick(sentence, "fr", 0)!!
        assertEquals("mémoire", blank.word)
        assertEquals("mémoi-\nre", sentence.substring(blank.start, blank.end))
    }
    @Test
    fun aRomanNumeralIsNeverBlanked() {
        // A century is given as "18e" as well as "XVIIIe": the judge cannot bring the two together.
        val hiddenWords = hidden("Au XVIIIe siècle les philosophes des Lumières écrivent pour un large public", "fr")
        assertTrue(hiddenWords.isNotEmpty())
        assertTrue(hiddenWords.none { it.startsWith("XVIII") })
        assertTrue(hidden("Le pape Jean XXIII ouvre le concile devant de nombreux évêques réunis", "fr").none { it == "XXIII" })
    }

    @Test
    fun noFigureBetweenParenthesesOrBracketsIsBlanked() {
        assertTrue("2019" !in hidden("Selon Dupont (2019), la mémoire de travail reste limitée chez tous", "fr"))
        assertTrue(hidden("La mémoire de travail reste limitée (Dupont 2019 ; Martin 2020) chez tous", "fr").none { it == "2019" || it == "2020" })
        assertTrue(hidden("Ce résultat a été confirmé plusieurs fois [12, 13] par des équipes", "fr").none { it == "12" || it == "13" })
        assertTrue("3" !in hidden("Le calcul suit exactement la forme de l'équation (3) du chapitre", "fr"))
    }

    @Test
    fun theFiguresOfARowAfterAWordOfReferenceAreNeverBlanked() {
        val row = hidden("Les courbes des figures 2 et 3 montrent un oubli très rapide", "fr")
        assertTrue(row.isNotEmpty())
        assertTrue(row.none { it == "2" || it == "3" || it == "figures" })
        assertTrue(hidden("Voir aussi les pages 12 à 14 du manuel de référence complet", "fr").none { it == "12" || it == "14" })
    }
    @Test
    fun aRealWordMadeOfRomanLettersIsNotTakenForANumber() {
        // "Mer" is a name here, not a thousand and something: it can be hidden.
        assertEquals(setOf("Mer"), hidden("Les navires traversent la Mer en trois longues semaines de voyage", "fr"))
        // A century with a raised ending is a Roman number all the same.
        assertTrue(hidden("Au XVIII\u1D49 siècle les philosophes des Lumières écrivent pour un large public", "fr").none { it.startsWith("XVIII") })
    }

    @Test
    fun aFigureBetweenParenthesesWithItsMeasureIsTheFact() {
        assertEquals(setOf("12"), hidden("Une faible part des élèves (12 %) retient la leçon entière", "fr"))
    }

    @Test
    fun theVerbAIsNotAJoiningWord() {
        // "le tableau 2 a 1500 lignes": 2 is a reference, 1500 is a fact.
        assertEquals(setOf("1500"), hidden("Dans ce fichier le tableau 2 a 1500 lignes de données brutes", "fr"))
    }
}
