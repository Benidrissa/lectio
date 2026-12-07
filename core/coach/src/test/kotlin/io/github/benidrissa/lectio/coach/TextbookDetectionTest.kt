package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Big course textbooks, the documents the owner of the app mostly reads: English and French, with the usual boxes at the end of chapters. */
class TextbookDetectionTest {
    private val coach = LectioCoach()

    private fun typeOf(content: DocumentContent, format: DocFormat = DocFormat.PDF): DocType = coach.detectType(content, coach.stats(content), format)

    private fun englishTextbook(chapters: Int = 6): DocumentContent =
        doc("en") {
            h(1, "Biology for Beginners")
            p(filler(80))
            for (c in 1..chapters) {
                h(1, "Chapter $c Cell Structure")
                h(2, "Learning Objectives")
                p("By the end of this section, you will be able to describe the parts of a cell. " + filler(30, c))
                h(2, "$c.1 Studying Cells")
                fillerParagraphs(3, 90, c)
                h(2, "$c.2 Prokaryotic Cells")
                fillerParagraphs(3, 90, c + 2)
                caption("Figure $c.2 A typical cell.")
                h(2, "Key Terms")
                li("membrane: the outer boundary of a cell.")
                li("nucleus: the part of the cell that holds the genes.")
                h(2, "Chapter Summary")
                p(filler(60, c))
                h(2, "Review Questions")
                li("Which structure holds the genes of a cell?")
                li("What separates the inside of a cell from the outside?")
                h(2, "Critical Thinking Questions")
                li("Why would a cell without a membrane not survive?")
            }
        }

    private fun frenchTextbook(chapters: Int = 6): DocumentContent =
        doc("fr") {
            h(1, "Biologie pour débuter")
            for (c in 1..chapters) {
                h(1, "Chapitre $c : La cellule")
                h(2, "Objectifs d'apprentissage")
                p("À la fin de ce chapitre, vous saurez décrire les parties d'une cellule. " + filler(30, c))
                h(2, "$c.1 Observer les cellules")
                fillerParagraphs(3, 90, c)
                p("Définition $c.1 : une cellule est la plus petite unité du vivant. " + filler(20, c))
                h(2, "$c.2 Les cellules procaryotes")
                fillerParagraphs(3, 90, c + 2)
                p("À retenir : toute cellule possède une membrane. " + filler(20))
                h(2, "Mots-clés")
                li("membrane : la limite extérieure de la cellule.")
                h(2, "Résumé du chapitre")
                p(filler(60, c))
                h(2, "Questions de révision")
                li("Quelle structure contient les gènes ?")
                h(2, "Exercices")
                li("Exercice $c.1 : dessiner une cellule et nommer ses parties.")
            }
        }

    @Test
    fun anEnglishCourseTextbookIsRecognised() = assertEquals(DocType.TEXTBOOK, typeOf(englishTextbook()))

    @Test
    fun aFrenchCourseTextbookIsRecognised() = assertEquals(DocType.TEXTBOOK, typeOf(frenchTextbook()))

    @Test
    fun aTextbookWithOnlyTwoChaptersIsStillRecognised() {
        assertEquals(DocType.TEXTBOOK, typeOf(englishTextbook(2)))
        assertEquals(DocType.TEXTBOOK, typeOf(frenchTextbook(2)))
    }

    @Test
    fun theChapterSummariesAreNotTakenForAnExecutiveSummary() {
        val content = englishTextbook()
        val analysis = coach.analyzeType(content, coach.stats(content), DocFormat.PDF)
        assertTrue(analysis.clues.none { it.type == DocType.REPORT && it.reason.contains("synthèse") })
        assertTrue(analysis.scores.getValue(DocType.TEXTBOOK) >= analysis.scores.filterKeys { it != DocType.TEXTBOOK }.values.max() + TypeDetector.MIN_LEAD)
    }

    @Test
    fun aSingleSummaryOrKeyTermsHeadingDoesNotMakeATextbook() {
        val content =
            doc("en") {
                h(1, "A report on cells")
                h(2, "Summary")
                p(filler(80))
                h(2, "Key Terms")
                li("membrane")
                h(2, "Body")
                fillerParagraphs(3, 80)
            }
        assertTrue(typeOf(content) != DocType.TEXTBOOK)
    }

    @Test
    fun aBookReadAsScannedPagesNeedsItsClues() {
        // Plenty of clues: still recognised after OCR.
        assertEquals(DocType.TEXTBOOK, typeOf(englishTextbook(), DocFormat.PDF_SCANNED))
    }

    @Test
    fun anExecutiveReportOfSeveralPartsIsNotATextbook() {
        val content =
            doc("fr") {
                h(1, "Rapport annuel de la direction des achats")
                h(2, "Synthèse")
                p(filler(100))
                h(2, "Contexte et enjeux")
                fillerParagraphs(3, 80)
                h(2, "Diagnostic")
                fillerParagraphs(3, 80)
                h(2, "Recommandations")
                li("Regrouper les commandes.")
                h(2, "Calendrier")
                p(filler(60))
                h(2, "Annexes")
                p(filler(60))
            }
        assertEquals(DocType.REPORT, typeOf(content))
    }

    @Test
    fun anEnglishReportIsRecognisedWithItsExecutiveSummary() {
        val content =
            doc("en") {
                h(1, "Annual Report on Procurement")
                h(2, "Executive Summary")
                p(filler(100))
                h(2, "Scope")
                fillerParagraphs(2, 80)
                h(2, "Key Findings")
                fillerParagraphs(2, 80)
                h(2, "Recommendations")
                li("Group the orders of three neighbouring sites.")
                h(2, "Appendix A")
                p(filler(60))
            }
        assertEquals(DocType.REPORT, typeOf(content))
    }
}
