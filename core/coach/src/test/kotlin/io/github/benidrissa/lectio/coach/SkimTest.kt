package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.SkimLevel
import io.github.benidrissa.lectio.model.Skeleton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun neutralSentence(i: Int): String = filler(10, i).substringBefore(". ").trimEnd('.') + "."

class SkimTest {
    private val coach = LectioCoach()

    private fun levelOfFirst(content: DocumentContent, skeleton: Skeleton, kind: BlockKind, startingWith: String): SkimLevel {
        val block = content.blocks.first { it.kind == kind && it.text.startsWith(startingWith) }
        return skeleton.level(block.index)
    }

    private val content =
        doc {
            h(1, "Titre du document")
            h(2, "Résumé")
            p("Le résumé tient en deux phrases. Voici la seconde.")
            h(2, "Introduction")
            p("Première phrase de l'introduction. Deuxième phrase de l'introduction.")
            li("Un élément de liste. Avec une suite.")
            quote("Une citation. Avec une suite.")
            p("Une seule phrase.")
            image()
            caption("Figure 1. Une légende.")
            formula("a + b = c")
            table()
            code()
            footnote("1. Une note de bas de page.")
            h(2, "Conclusion")
            p("La conclusion commence ainsi. Elle continue ensuite.")
            formula("x = y")
            h(2, "Références")
            ref("Auteur, A. (2020). Titre. Revue.")
            p("Une entrée que l'extraction a laissée en paragraphe. Avec une suite.")
            h(2, "Annexe A")
            p("Un détail de l'annexe. Avec une suite.")
            li("Un point de l'annexe. Avec une suite.")
        }

    @Test
    fun oneLevelPerBlockAndTheRolesOfTheTable() {
        val skeleton = coach.skeleton(content)
        assertEquals(content.blocks.size, content.blocks.maxOf { it.index } + 1)
        // Headings, pictures and captions: always full.
        for (block in content.blocks.filter { it.kind == BlockKind.HEADING || it.kind == BlockKind.IMAGE || it.kind == BlockKind.CAPTION }) {
            assertEquals("${block.kind} ${block.text}", SkimLevel.FULL, skeleton.level(block.index))
        }
        // The abstract and the conclusion: full.
        assertEquals(SkimLevel.FULL, levelOfFirst(content, skeleton, BlockKind.PARAGRAPH, "Le résumé"))
        assertEquals(SkimLevel.FULL, levelOfFirst(content, skeleton, BlockKind.PARAGRAPH, "La conclusion"))
        assertEquals(SkimLevel.FULL, content.blocks.last { it.kind == BlockKind.FORMULA }.let { skeleton.level(it.index) })
        // Running paragraphs, list items and quotes: first sentence.
        assertEquals(SkimLevel.FIRST_SENTENCE, levelOfFirst(content, skeleton, BlockKind.PARAGRAPH, "Première phrase"))
        assertEquals(SkimLevel.FIRST_SENTENCE, levelOfFirst(content, skeleton, BlockKind.LIST_ITEM, "Un élément"))
        assertEquals(SkimLevel.FIRST_SENTENCE, levelOfFirst(content, skeleton, BlockKind.QUOTE, "Une citation"))
        // A one-sentence paragraph is a first-sentence block whose first sentence is the whole paragraph.
        assertEquals(SkimLevel.FIRST_SENTENCE, levelOfFirst(content, skeleton, BlockKind.PARAGRAPH, "Une seule phrase"))
        // Footnotes, references, appendix material, code, tables and a formula of the body: dimmed.
        assertEquals(SkimLevel.DIMMED, levelOfFirst(content, skeleton, BlockKind.FOOTNOTE, "1."))
        assertEquals(SkimLevel.DIMMED, levelOfFirst(content, skeleton, BlockKind.REFERENCE, "Auteur"))
        assertEquals(SkimLevel.DIMMED, levelOfFirst(content, skeleton, BlockKind.PARAGRAPH, "Une entrée"))
        assertEquals(SkimLevel.DIMMED, levelOfFirst(content, skeleton, BlockKind.PARAGRAPH, "Un détail"))
        assertEquals(SkimLevel.DIMMED, levelOfFirst(content, skeleton, BlockKind.LIST_ITEM, "Un point"))
        assertEquals(SkimLevel.DIMMED, levelOfFirst(content, skeleton, BlockKind.CODE, "val"))
        assertEquals(SkimLevel.DIMMED, levelOfFirst(content, skeleton, BlockKind.TABLE, "a"))
        assertEquals(SkimLevel.DIMMED, levelOfFirst(content, skeleton, BlockKind.FORMULA, "a + b"))
    }

    @Test
    fun theSubsectionsOfAConclusionOrAnAppendixKeepTheirRole() {
        val nested =
            doc {
                h(2, "Corps")
                p("Du texte. Avec une suite.")
                h(2, "Conclusion")
                h(3, "Limites")
                p("Les limites sont nombreuses. Elles sont décrites ici.")
                h(3, "Perspectives")
                p("Les perspectives sont larges. Elles sont décrites ici.")
                h(2, "Annexes")
                h(3, "Détails")
                p("Un détail technique. Avec une suite.")
            }
        val skeleton = coach.skeleton(nested)
        assertEquals(SkimLevel.FIRST_SENTENCE, skeleton.level(nested.blocks.first { it.text.startsWith("Du texte") }.index))
        assertEquals(SkimLevel.FULL, skeleton.level(nested.blocks.first { it.text.startsWith("Les limites") }.index))
        assertEquals(SkimLevel.FULL, skeleton.level(nested.blocks.first { it.text.startsWith("Les perspectives") }.index))
        assertEquals(SkimLevel.DIMMED, skeleton.level(nested.blocks.first { it.text.startsWith("Un détail") }.index))
    }

    @Test
    fun anAbstractWithoutHeadingIsShownInFull() {
        val c =
            doc {
                h(1, "Titre")
                p("Résumé : nous étudions la lecture. Nous concluons peu.")
                h(2, "Introduction")
                p("Du texte. Avec une suite.")
            }
        val skeleton = coach.skeleton(c)
        assertEquals(SkimLevel.FULL, skeleton.level(c.blocks[1].index))
    }

    @Test
    fun aDocumentWithoutHeadingsIsSkimmedByFirstSentences() {
        val c = doc { fillerParagraphs(4, 40) }
        val skeleton = coach.skeleton(c)
        assertTrue(c.blocks.all { skeleton.level(it.index) == SkimLevel.FIRST_SENTENCE })
    }

    @Test
    fun anEmptyDocumentHasAnEmptySkeleton() {
        assertEquals(SkimLevel.FIRST_SENTENCE, coach.skeleton(doc { }).level(0))
    }

    // ---- time budget

    private fun assertSumsToTotal(budget: io.github.benidrissa.lectio.model.TimeBudget, minutes: Int, sections: Int) {
        assertEquals(minutes * 60, budget.totalSeconds)
        assertEquals(sections, budget.secondsBySection.size)
        assertEquals(minutes * 60, budget.secondsBySection.sum())
        assertTrue(budget.secondsBySection.all { it >= 0 })
        assertEquals(minutes * 60, budget.secondsBefore(sections))
    }

    private val longDocument =
        doc {
            h(1, "Court")
            p(filler(40))
            h(1, "Moyen")
            p(filler(200))
            h(1, "Long")
            p(filler(800))
            h(1, "Références")
            for (i in 1..20) ref("Auteur $i. Un titre de référence. Une revue.")
        }

    @Test
    fun thePartsAlwaysSumToTheTotal() {
        for (minutes in listOf(0, 1, 2, 5, 15, 30, 60, 90, 600)) {
            assertSumsToTotal(coach.timeBudget(longDocument, null, minutes), minutes, longDocument.sections.size)
            assertSumsToTotal(coach.timeBudget(longDocument, coach.skeleton(longDocument), minutes), minutes, longDocument.sections.size)
        }
        val manySections = doc { for (i in 1..400) { h(2, "Section $i"); p(filler(30, i)) } }
        for (minutes in listOf(1, 5, 15)) assertSumsToTotal(coach.timeBudget(manySections, coach.skeleton(manySections), minutes), minutes, 400)
    }

    @Test
    fun secondsFollowWhatRemainsToReadUnderTheSkeleton() {
        val wholeText = coach.timeBudget(longDocument, null, 30).secondsBySection
        val skim = coach.timeBudget(longDocument, coach.skeleton(longDocument), 30).secondsBySection
        // Without a skeleton: in proportion to the text, so the long section gets the most.
        assertTrue(wholeText[2] > wholeText[1] && wholeText[1] > wholeText[0])
        assertTrue(wholeText[2] > wholeText[3])
        // The bibliography is dimmed in the skim: only its heading is left to read, nothing for its twenty entries.
        assertTrue(skim[3] < skim[0] / 5)
        assertTrue(wholeText[3] <= 5 + 3)
        // In the skim every section of this book shows about one first sentence, so they get about the same time.
        assertTrue(Math.abs(skim[0] - skim[2]) < 30)
    }

    @Test
    fun everySectionKeepsASmallFloor() {
        val budget = coach.timeBudget(longDocument, coach.skeleton(longDocument), 15)
        assertTrue(budget.secondsBySection.all { it >= 5 })
    }

    @Test
    fun theFloorGivesWayWhenTheTotalIsTooSmall() {
        val many = doc { for (i in 1..100) { h(2, "S$i"); p(filler(20, i)) } }
        val budget = coach.timeBudget(many, null, 1)
        assertEquals(60, budget.secondsBySection.sum())
        assertTrue(budget.secondsBySection.all { it >= 0 })
    }

    @Test
    fun aSkimLeavesLessToReadThanTheFullText() {
        // With a skeleton the long section is cut down to the first sentence of each paragraph, so a section of many short paragraphs
        // gets less than it would without one.
        val c =
            doc {
                h(1, "A")
                for (i in 1..30) p(filler(60, i))
                h(1, "B")
                for (i in 1..60) p(neutralSentence(i))
            }
        val whole = coach.timeBudget(c, null, 30).secondsBySection
        val skim = coach.timeBudget(c, coach.skeleton(c), 30).secondsBySection
        assertTrue(skim[0] < whole[0])
        assertTrue(skim[1] > whole[1])
    }

    @Test
    fun aDocumentWithoutTextStillGetsEvenParts() {
        val c = doc { h(1, "A"); h(1, "B"); h(1, "C") }
        val budget = coach.timeBudget(c, coach.skeleton(c), 3)
        assertEquals(180, budget.secondsBySection.sum())
        assertTrue(budget.secondsBySection.max() - budget.secondsBySection.min() <= 1)
    }

    @Test
    fun secondsBeforeAddsTheEarlierSections() {
        val budget = coach.timeBudget(longDocument, null, 30)
        assertEquals(0, budget.secondsBefore(0))
        assertEquals(budget.secondsBySection[0], budget.secondsBefore(1))
        assertEquals(budget.secondsBySection[0] + budget.secondsBySection[1], budget.secondsBefore(2))
    }
}
