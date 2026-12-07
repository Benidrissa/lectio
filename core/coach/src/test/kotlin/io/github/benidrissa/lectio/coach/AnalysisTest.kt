package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.countWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalysisTest {
    private val coach = LectioCoach()

    private fun typeOf(content: DocumentContent, format: DocFormat = DocFormat.TEXT): DocType = coach.detectType(content, coach.stats(content), format)

    // ---- stats

    @Test
    fun statsFillEveryField() {
        val content =
            doc {
                h(1, "Un titre")
                h(2, "Résumé")
                p("Un résumé court. Il tient en deux phrases.")
                h(2, "Corps")
                p("Premier paragraphe du corps, avec sept mots.")
                li("Un élément de liste de cinq mots.")
                image()
                caption("Figure 1. Une légende.")
                caption("Figure 2. Une légende sans image voisine.")
                p("— Un paragraphe de dialogue, dit-il.")
                p("« Un autre paragraphe de dialogue », répondit-elle.")
                h(2, "Conclusion")
                p("La fin du texte.")
                h(2, "Références")
                ref("Auteur, A. (2020). Un titre. Une revue.")
            }
        val stats = coach.stats(content)

        assertEquals(content.sections.size, stats.sectionCount)
        assertEquals(5, stats.headingCount)
        assertEquals(5, stats.paragraphCount)
        // One picture with its caption, plus one caption that has no picture next to it.
        assertEquals(2, stats.figureCount)
        assertTrue(stats.hasAbstract)
        assertTrue(stats.hasConclusion)
        assertTrue(stats.hasReferences)
        assertEquals(2f / 5f, stats.dialogueShare, 0.0001f)
        val running = content.blocks.filter { it.kind.name in listOf("PARAGRAPH", "LIST_ITEM", "QUOTE") }.sumOf { countWords(it.text) }
        assertEquals(running, stats.wordCount)
        assertEquals(stats.headingCount * 1000f / stats.wordCount, stats.headingsPer1000Words, 0.0001f)
    }

    @Test
    fun statsOfADocumentWithoutAnyStructure() {
        val stats = coach.stats(doc { fillerParagraphs(3, 40) })
        assertEquals(0, stats.headingCount)
        assertEquals(0f, stats.headingsPer1000Words, 0f)
        assertFalse(stats.hasAbstract)
        assertFalse(stats.hasConclusion)
        assertFalse(stats.hasReferences)
        assertEquals(0f, stats.dialogueShare, 0f)
        assertEquals(1, stats.sectionCount)
    }

    @Test
    fun statsOfAnEmptyDocumentDoNotDivideByZero() {
        val stats = coach.stats(doc { })
        assertEquals(0, stats.wordCount)
        assertEquals(0f, stats.headingsPer1000Words, 0f)
        assertEquals(0f, stats.dialogueShare, 0f)
        assertEquals(DocType.UNKNOWN, typeOf(doc { }))
    }

    @Test
    fun theBibliographyIsNotRunningText() {
        val content =
            doc {
                h(2, "Corps")
                p("Quatre mots en tout.")
                h(2, "Bibliographie")
                p("Dupont, J. (2001). Un livre de référence sur la lecture.")
            }
        assertEquals(4, coach.stats(content).wordCount)
    }

    @Test
    fun subsectionsOfAConclusionStillCountAsAConclusion() {
        val content =
            doc {
                h(2, "Corps")
                p("Du texte.")
                h(2, "Conclusion")
                h(3, "Limites")
                p("Les limites de ce travail sont nombreuses.")
            }
        assertTrue(coach.stats(content).hasConclusion)
    }

    @Test
    fun anAbstractWithoutHeadingIsFoundInTheOpeningPages() {
        val content =
            doc {
                h(1, "Titre")
                p("Résumé : nous étudions la lecture en diagonale auprès d'étudiants.")
                h(2, "Introduction")
                p("Du texte.")
            }
        assertTrue(coach.stats(content).hasAbstract)
    }

    @Test
    fun dialogueOpensWithADashOrQuotationMarks() {
        val content =
            doc {
                p("— Bonjour.")
                p("– Bonsoir.")
                p("« Entrez », dit-il.")
                p("Une phrase de narration.")
            }
        assertEquals(0.75f, coach.stats(content).dialogueShare, 0.0001f)
    }

    // ---- detectType: one synthetic document per type

    @Test
    fun anArticleIsRecognisedWithItsClues() {
        val content = SyntheticDocs.article()
        assertEquals(DocType.SCIENTIFIC_ARTICLE, typeOf(content))
        val analysis = coach.analyzeType(content, coach.stats(content), DocFormat.PDF)
        assertTrue(analysis.clues.any { it.type == DocType.SCIENTIFIC_ARTICLE && it.reason.contains("DOI") })
        assertTrue(analysis.scores.getValue(DocType.SCIENTIFIC_ARTICLE) - analysis.scores.filterKeys { it != DocType.SCIENTIFIC_ARTICLE }.values.max() >= TypeDetector.MIN_LEAD)
    }

    @Test
    fun aTextbookIsRecognised() = assertEquals(DocType.TEXTBOOK, typeOf(SyntheticDocs.textbook()))

    @Test
    fun aReportIsRecognised() = assertEquals(DocType.REPORT, typeOf(SyntheticDocs.report()))

    @Test
    fun anEssayIsRecognised() = assertEquals(DocType.ESSAY, typeOf(SyntheticDocs.essay()))

    @Test
    fun aNarrativeIsRecognised() {
        val content = SyntheticDocs.narrative()
        assertEquals(DocType.NARRATIVE, typeOf(content))
        assertTrue(coach.stats(content).dialogueShare >= 0.5f)
    }

    @Test
    fun anEnglishArticleIsRecognisedToo() {
        val content =
            doc("en") {
                h(1, "Skimming and memory")
                p("doi:10.1037/a0016995")
                h(2, "Abstract")
                p("We compare three reading conditions. " + filler(60))
                h(2, "Introduction")
                p(filler(60))
                h(2, "Methods")
                p(filler(60))
                h(2, "Results")
                p(filler(60))
                h(2, "Discussion")
                p(filler(60))
                h(2, "References")
                ref("Duggan, G. B., and Payne, S. J. (2009). Text skimming.")
            }
        assertEquals(DocType.SCIENTIFIC_ARTICLE, typeOf(content))
    }

    // ---- detectType: weak or conflicting clues give UNKNOWN

    @Test
    fun plainTextWithoutStructureIsUnknown() = assertEquals(DocType.UNKNOWN, typeOf(doc { fillerParagraphs(20, 80) }))

    @Test
    fun anIntroductionAndAConclusionAloneAreNotEnough() {
        val content =
            doc {
                h(2, "Introduction")
                fillerParagraphs(2)
                h(2, "Conclusion")
                fillerParagraphs(1)
            }
        assertEquals(DocType.UNKNOWN, typeOf(content))
    }

    @Test
    fun numberedChaptersAloneDoNotMakeATextbook() {
        val content =
            doc {
                for (n in 1..3) {
                    h(1, "Chapitre $n")
                    fillerParagraphs(2, 50)
                }
            }
        assertEquals(DocType.UNKNOWN, typeOf(content))
    }

    @Test
    fun anArticleThatLooksLikeAReportIsLeftUnknown() {
        // An abstract, a DOI and a bibliography (article clues) against a summary, recommendations and appendices (report clues).
        val content =
            doc {
                h(1, "Titre")
                p("doi:10.1037/a0016995")
                h(2, "Résumé")
                p(filler(50))
                h(2, "Synthèse")
                p(filler(50))
                h(2, "Recommandations")
                p(filler(50))
                h(2, "Annexes")
                p(filler(50))
                h(2, "Références")
                ref("Auteur, A. (2020). Titre.")
            }
        val analysis = coach.analyzeType(content, coach.stats(content), DocFormat.PDF)
        assertTrue(analysis.scores.getValue(DocType.SCIENTIFIC_ARTICLE) >= TypeDetector.MIN_SCORE)
        assertTrue(analysis.scores.getValue(DocType.REPORT) >= TypeDetector.MIN_SCORE)
        assertEquals(DocType.UNKNOWN, analysis.type)
    }

    @Test
    fun aNarrativeWithAnAbstractAndReferencesIsNotANarrative() {
        val content =
            doc {
                h(2, "Résumé")
                p("— Une réplique citée dans l'étude, dit-il. " + filler(40))
                h(2, "Références")
                ref("Auteur, A. (2020). Titre.")
            }
        assertFalse(typeOf(content) == DocType.NARRATIVE)
    }

    @Test
    fun textRecognisedByOcrNeedsStrongerClues() {
        val content =
            doc {
                h(2, "Synthèse")
                p(filler(60))
                h(2, "Recommandations")
                p(filler(60))
                table()
                table()
            }
        val stats = coach.stats(content)
        assertEquals(DocType.REPORT, coach.detectType(content, stats, DocFormat.PDF))
        assertEquals(DocType.UNKNOWN, coach.detectType(content, stats, DocFormat.PDF_SCANNED))
    }

    @Test
    fun theTypeDoesNotChangeWhenTheSameDocumentIsAnalysedTwice() {
        val content = SyntheticDocs.report()
        assertEquals(typeOf(content), typeOf(content))
        assertEquals(coach.stats(content), coach.stats(content))
    }

    @Test
    fun aLongDocumentIsAnalysedQuickly() {
        val content =
            doc {
                for (chapter in 1..60) {
                    h(1, "Chapitre $chapter")
                    repeat(60) { p(filler(80, it)) }
                }
            }
        val (stats, seconds) =
            cpuSeconds {
                val stats = coach.stats(content)
                coach.detectType(content, stats, DocFormat.EPUB)
                stats
            }
        assertTrue("used $seconds s of CPU", seconds < 5.0)
        assertTrue(stats.wordCount > 200_000)
    }
}
