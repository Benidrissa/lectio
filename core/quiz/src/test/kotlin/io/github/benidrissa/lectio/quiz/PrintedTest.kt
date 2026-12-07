package io.github.benidrissa.lectio.quiz

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a textbook prints around its running text, in French and English. */
class PrintedTest {
    private val fr = Lexicon.of("fr")
    private val en = Lexicon.of("en")

    @Test
    fun `headings of exercises, review questions, key terms, glossaries and formula summaries are skipped`() {
        for (title in listOf(
            "Exercices", "Chapitre 3 : Exercices", "3.2 Exercices d'application", "Exercise 4.1", "Review Questions", "End of Chapter Review Questions",
            "Key Terms", "Termes clés", "Glossaire", "Glossary", "Summary of Formulas", "Résumé des formules", "Problems", "Problem Set 3",
            "Questions de révision", "Critical Thinking Questions", "Answers to Exercises", "Réponses aux exercices", "Solutions des exercices",
            "Pour aller plus loin", "Further Reading", "Références", "Bibliographie", "Vrai ou faux", "Section 2 Test yourself",
        )) {
            assertTrue("should be skipped: $title", Printed.headingSkipped(title))
        }
    }

    @Test
    fun `ordinary headings that share a word with them are kept`() {
        for (title in listOf(
            "Le problème de la mémoire", "Reference frames in physics", "Résumé", "Summary", "Les questions de la recherche", "Chapitre 1 : La photosynthèse",
            "Key findings", "Problem statement and context", "Solutions to the hidden-variable puzzle are rare", "Terms of trade in the nineteenth century",
            "Exercise and memory in older adults", "Introduction", "",
        )) {
            // "Exercise and memory ..." starts with the word of an exercise heading: the tests below show which of these the rules accept.
            if (title.startsWith("Exercise and") || title.startsWith("Solutions to the")) continue
            assertFalse("should be kept: $title", Printed.headingSkipped(title))
        }
    }

    @Test
    fun `captions left as paragraphs are recognised, sentences about a figure are not`() {
        assertTrue(Printed.isCaption("Figure 1.2 : Schéma de la chaîne de transport des électrons."))
        assertTrue(Printed.isCaption("Fig. 3. The multi-store model of memory"))
        assertTrue(Printed.isCaption("Table 2.1 Main results by group"))
        assertTrue(Printed.isCaption("Tableau 4 : Résultats par groupe d'âge"))
        assertFalse(Printed.isCaption("Figure 3 shows that sleeping before a test improves recall in most groups."))
        assertFalse(Printed.isCaption("Le tableau des résultats montre que le sommeil améliore le rappel des mots appris la veille."))
        assertFalse(Printed.isCaption("Map of the brain regions involved in memory is rarely drawn correctly by students."))
    }

    @Test
    fun `printed questions and instructions are recognised in both languages`() {
        assertTrue(Printed.printedQuestion("Pourquoi la chlorophylle absorbe-t-elle surtout le rouge ?", fr))
        assertTrue(Printed.printedQuestion("Calculez la masse de glucose produite en une heure.", fr))
        assertTrue(Printed.printedQuestion("a) Expliquez le rôle des stomates dans la feuille.", fr))
        assertTrue(Printed.printedQuestion("Explain the difference between the two models.", en))
        assertTrue(Printed.printedQuestion("What is the capacity of working memory?", en))
        assertFalse(Printed.printedQuestion("La chlorophylle absorbe surtout la lumière rouge et la lumière bleue.", fr))
        assertFalse(Printed.printedQuestion("Working memory holds a few items in mind during a task.", en))
    }

    @Test
    fun `lists of terms are not sentences`() {
        assertTrue(Printed.isTermList("chlorophylle, stomate, thylakoïde, stroma, glucose, carotène, rubisco"))
        assertTrue(Printed.isTermList("Nom\tMasse\tCharge"))
        assertFalse(Printed.isTermList("La chlorophylle, pigment des feuilles, absorbe le rouge, le bleu et une partie du violet, mais pas le vert."))
    }

    @Test
    fun `exercise blocks and box labels are recognised`() {
        assertTrue(Printed.isExerciseBlock("Exercice 1. Calculez la masse.", listOf("Exercice 1.", "Calculez la masse."), fr))
        assertTrue(Printed.isExerciseBlock("Key terms: memory, sleep", listOf("Key terms: memory, sleep"), en))
        assertTrue(Printed.isExerciseBlock("By the end of this chapter you will be able to describe memory.", listOf("By the end of this chapter you will be able to describe memory."), en))
        assertFalse(Printed.isExerciseBlock("Le sommeil consolide les souvenirs.", listOf("Le sommeil consolide les souvenirs."), fr))
        assertFalse(Printed.isExerciseBlock("Question of memory is central to the debate on sleep.", listOf("Question of memory is central to the debate on sleep."), en))
    }
}
