package io.github.benidrissa.lectio.text

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.SpanKind
import io.github.benidrissa.lectio.model.TextSpan
import io.github.benidrissa.lectio.model.countWords
import io.github.benidrissa.lectio.model.partOf
import io.github.benidrissa.lectio.model.sentenceCount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentBuilderTest {
    private fun heading(text: String, level: Int = 1) = RawBlock(BlockKind.HEADING, text, level)

    private fun paragraph(text: String) = RawBlock(BlockKind.PARAGRAPH, text)

    private fun assertInvariants(content: DocumentContent) {
        assertTrue(content.sections.isNotEmpty())
        content.blocks.forEachIndexed { i, block ->
            assertEquals(i, block.index)
            assertTrue(block.section in content.sections.indices)
            assertTrue(i in content.sections[block.section].firstBlock..content.sections[block.section].lastBlock)
            if (block.text.isNotBlank()) {
                assertEquals(0, block.sentenceStarts.first())
                assertEquals(block.text, block.text.trim())
            }
            assertEquals(block.sentenceStarts.sorted(), block.sentenceStarts)
        }
        if (content.blocks.isNotEmpty()) {
            assertEquals(0, content.sections.first().firstBlock)
            assertEquals(content.blocks.lastIndex, content.sections.last().lastBlock)
            content.sections.zipWithNext { a, b -> assertEquals(a.lastBlock + 1, b.firstBlock) }
        }
        content.sections.forEachIndexed { i, section ->
            assertEquals(i, section.index)
            assertTrue(section.firstBlock <= section.lastBlock)
        }
    }

    private fun sample(): DocumentContent =
        ContentBuilder.build(
            listOf(
                paragraph("Texte avant le premier titre. Il y a deux phrases."),
                heading("Résumé"),
                paragraph("Le survol aide à retenir l'essentiel. Il ne couvre pas les détails."),
                heading("1. Introduction"),
                paragraph("Trois mots ici."),
                heading("1.1 Cadre théorique", 2),
                paragraph("Un autre paragraphe de six mots."),
                heading("2. Méthodes"),
                paragraph("Nous avons mesuré les valeurs."),
                RawBlock(BlockKind.IMAGE, "", image = "fig1.png"),
                RawBlock(BlockKind.CAPTION, "Figure 1. Les valeurs mesurées."),
                heading("Conclusion"),
                paragraph("Fin du document."),
                heading("Bibliographie"),
                RawBlock(BlockKind.REFERENCE, "Dupont, J. (2010). Titre. Revue."),
            ),
            "fr",
        )

    @Test fun blocksAreNumberedAndSectionsCoverThemExactly() {
        val content = sample()
        assertInvariants(content)
        assertEquals(15, content.blocks.size)
        assertEquals(listOf("", "Résumé", "1. Introduction", "1.1 Cadre théorique", "2. Méthodes", "Conclusion", "Bibliographie"), content.sections.map { it.title })
    }

    @Test fun rolesComeFromTheHeadings() {
        val content = sample()
        assertEquals(
            listOf(
                SectionRole.FRONT_MATTER,
                SectionRole.ABSTRACT,
                SectionRole.INTRODUCTION,
                SectionRole.BODY,
                SectionRole.METHODS,
                SectionRole.CONCLUSION,
                SectionRole.REFERENCES,
            ),
            content.sections.map { it.role },
        )
    }

    @Test fun wordCountsCountRunningTextOnly() {
        val content = sample()
        assertEquals(countWords("Texte avant le premier titre. Il y a deux phrases."), content.sections[0].wordCount)
        assertEquals(countWords("Le survol aide à retenir l'essentiel. Il ne couvre pas les détails."), content.sections[1].wordCount)
        assertEquals(3, content.sections[2].wordCount)
        assertEquals(6, content.sections[3].wordCount)
        // The caption is not running text.
        assertEquals(5, content.sections[4].wordCount)
        assertEquals(0, content.sections[6].wordCount)
    }

    @Test fun levelsAreKeptAndClamped() {
        val content =
            ContentBuilder.build(
                listOf(heading("A", 9), paragraph("x y"), heading("B", -3), paragraph("x y"), heading("C", 2), paragraph("x y")),
                "fr",
            )
        assertEquals(listOf(6, 1, 2), content.sections.map { it.level })
        assertEquals(6, content.blocks[0].level)
    }

    @Test fun anUnknownLevelIsReadFromTheNumbering() {
        val content = ContentBuilder.build(listOf(heading("3 Titre", 0), heading("3.1 Sous-titre", 0), heading("3.1.2 Détail", 0), paragraph("Du texte ici.")), "fr")
        assertEquals(listOf(1, 2, 3), content.sections.map { it.level })
    }

    @Test fun emptyBlocksAreDropped() {
        val content =
            ContentBuilder.build(
                listOf(
                    paragraph("   "),
                    heading(" "),
                    paragraph("Un vrai paragraphe."),
                    paragraph(""),
                    RawBlock(BlockKind.IMAGE, ""),
                    RawBlock(BlockKind.IMAGE, "  ", image = " "),
                    RawBlock(BlockKind.IMAGE, "", image = "fig1.png"),
                    RawBlock(BlockKind.IMAGE, "Un schéma", image = null),
                    paragraph("\n\t"),
                ),
                "fr",
            )
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.IMAGE, BlockKind.IMAGE), content.blocks.map { it.kind })
        assertEquals("fig1.png", content.blocks[1].image)
        assertTrue(content.blocks[1].sentenceStarts.isEmpty())
        assertEquals(listOf(0), content.blocks[2].sentenceStarts)
        assertInvariants(content)
    }

    @Test fun spansFollowTheTextWhenItsStartIsTrimmed() {
        val raw = "  \n Le survol aide beaucoup. "
        val start = raw.indexOf("survol")
        val content =
            ContentBuilder.build(
                listOf(
                    RawBlock(
                        BlockKind.PARAGRAPH,
                        raw,
                        spans =
                            listOf(
                                TextSpan(start, start + 6, SpanKind.BOLD),
                                // Over the white space that trimming removes, and past the end of the text.
                                TextSpan(0, 3, SpanKind.ITALIC),
                                TextSpan(raw.length - 3, raw.length + 5, SpanKind.ITALIC),
                                TextSpan(7, 7, SpanKind.BOLD),
                            ),
                    ),
                ),
                "fr",
            )
        val block = content.blocks[0]
        assertEquals("Le survol aide beaucoup.", block.text)
        val bold = block.spans.single { it.kind == SpanKind.BOLD }
        assertEquals("survol", block.text.substring(bold.start, bold.end))
        assertTrue(block.spans.all { it.start >= 0 && it.end <= block.text.length && it.start < it.end })
        assertEquals(2, block.spans.size)
    }

    @Test fun spansOfAnUntrimmedBlockAreKept() {
        val spans = listOf(TextSpan(3, 9, SpanKind.LINK, href = "https://example.org"))
        val content = ContentBuilder.build(listOf(RawBlock(BlockKind.PARAGRAPH, "Un lien ici.", spans = spans)), "fr")
        assertEquals(spans, content.blocks[0].spans)
    }

    @Test fun textbookQuestionAndAnswerSectionsAreExercises() {
        for (title in listOf("Visual Connection Questions", "Interactive Link Questions", "Test Prep", "Short Answer", "Free Response", "Answer Key", "Review Questions")) {
            assertEquals(title, SectionRole.EXERCISES, ContentBuilder.roleOf(title))
        }
        assertEquals(SectionRole.BODY, ContentBuilder.roleOf("Chapter 3"))
    }

    @Test fun aDocumentWithoutHeadingsHasOneBodySection() {
        val content = ContentBuilder.build(listOf(paragraph("Premier paragraphe. Suite."), paragraph("Second paragraphe.")), "fr")
        assertEquals(1, content.sections.size)
        assertEquals(SectionRole.BODY, content.sections[0].role)
        assertEquals("", content.sections[0].title)
        assertEquals(0, content.sections[0].level)
        assertEquals(0, content.sections[0].firstBlock)
        assertEquals(1, content.sections[0].lastBlock)
        assertInvariants(content)
    }

    @Test fun anEmptyDocumentStillHasASection() {
        val content = ContentBuilder.build(emptyList(), "fr")
        assertTrue(content.blocks.isEmpty())
        assertEquals(1, content.sections.size)
        assertEquals(SectionRole.BODY, content.sections[0].role)
    }

    @Test fun aDocumentThatStartsWithAHeadingHasNoUntitledSection() {
        val content = ContentBuilder.build(listOf(heading("Introduction"), paragraph("Du texte.")), "fr")
        assertEquals(1, content.sections.size)
        assertEquals(SectionRole.INTRODUCTION, content.sections[0].role)
        assertEquals(0, content.sections[0].firstBlock)
        assertInvariants(content)
    }

    @Test fun consecutiveHeadingsMakeSectionsOfTheirOwn() {
        val content = ContentBuilder.build(listOf(heading("Chapitre 1"), heading("1.1 Début", 2), paragraph("Du texte ici."), heading("Chapitre 2")), "fr")
        assertEquals(3, content.sections.size)
        assertEquals(0, content.sections[0].firstBlock)
        assertEquals(0, content.sections[0].lastBlock)
        assertEquals(3, content.sections[2].firstBlock)
        assertInvariants(content)
    }

    @Test fun sentenceStartsAreTheOnesOfSentences() {
        val text = "M. Dupont a mesuré 3.5 valeurs (cf. fig. 2). Il conclut : « C'est net. » Puis il part."
        val content = ContentBuilder.build(listOf(paragraph("  $text  ")), "fr")
        val block = content.blocks[0]
        assertEquals(text, block.text)
        assertEquals(Sentences.starts(text, "fr"), block.sentenceStarts)
        assertEquals(3, block.sentenceCount)
    }

    @Test fun headingsAndSpecialBlocksAreOneSentence() {
        val content =
            ContentBuilder.build(
                listOf(heading("1. Introduction. Suite du titre"), RawBlock(BlockKind.CODE, "a = 1. b = 2."), RawBlock(BlockKind.TABLE, "x\ty"), RawBlock(BlockKind.FORMULA, "E = mc^2")),
                "fr",
            )
        assertTrue(content.blocks.all { it.sentenceStarts == listOf(0) })
    }

    @Test fun aListingKeepsTheIndentationOfItsFirstLine() {
        // A snippet that starts inside a function: its first line is indented, and in code that means something.
        val content = ContentBuilder.build(listOf(RawBlock(BlockKind.CODE, "\n    total = 0\n    for x in xs:\n        total += x\n  \n"), paragraph("  Du texte.  ")), "fr")
        assertEquals("    total = 0\n    for x in xs:\n        total += x", content.blocks[0].text)
        assertEquals("Du texte.", content.blocks[1].text)
    }

    @Test fun otherBlockFieldsAreCarriedOver() {
        val content = ContentBuilder.build(listOf(RawBlock(BlockKind.PARAGRAPH, "Du texte.", page = 7), RawBlock(BlockKind.IMAGE, "", image = "a.png", page = 8)), "fr")
        assertEquals(7, content.blocks[0].page)
        assertEquals("a.png", content.blocks[1].image)
    }

    @Test fun rolesOfHeadingsInFrenchAndEnglish() {
        val expected =
            mapOf(
                "Résumé" to SectionRole.ABSTRACT,
                "Abstract" to SectionRole.ABSTRACT,
                "Abstract:" to SectionRole.ABSTRACT,
                "Synthèse" to SectionRole.SUMMARY,
                "Executive summary" to SectionRole.SUMMARY,
                "1. Introduction" to SectionRole.INTRODUCTION,
                "Introduction générale" to SectionRole.INTRODUCTION,
                "Contexte" to SectionRole.INTRODUCTION,
                "Background" to SectionRole.INTRODUCTION,
                "II. MÉTHODES" to SectionRole.METHODS,
                "Matériel et méthodes" to SectionRole.METHODS,
                "Materials and Methods" to SectionRole.METHODS,
                "2.3 Methodology" to SectionRole.METHODS,
                "Chapitre 3 — Résultats" to SectionRole.RESULTS,
                "Results" to SectionRole.RESULTS,
                "Findings" to SectionRole.RESULTS,
                "3.2 Discussion générale" to SectionRole.DISCUSSION,
                "Discussion" to SectionRole.DISCUSSION,
                "Conclusion" to SectionRole.CONCLUSION,
                "En conclusion" to SectionRole.CONCLUSION,
                "5. Conclusions and perspectives" to SectionRole.CONCLUSION,
                "Concluding remarks" to SectionRole.CONCLUSION,
                "Recommandations" to SectionRole.RECOMMENDATIONS,
                "Recommendations" to SectionRole.RECOMMENDATIONS,
                "Exercices" to SectionRole.EXERCISES,
                "Questions de révision" to SectionRole.EXERCISES,
                "Exercises" to SectionRole.EXERCISES,
                "Références" to SectionRole.REFERENCES,
                "Bibliographie" to SectionRole.REFERENCES,
                "References" to SectionRole.REFERENCES,
                "Works Cited" to SectionRole.REFERENCES,
                "Annexe A" to SectionRole.APPENDIX,
                "Appendix B: Data tables" to SectionRole.APPENDIX,
                "Annexes" to SectionRole.APPENDIX,
                "Les cellules vivantes" to SectionRole.BODY,
                "" to SectionRole.BODY,
            )
        for ((heading, role) in expected) assertEquals("role of '$heading'", role, ContentBuilder.roleOf(heading))
    }

    @Test fun rolesOfTextbookHeadings() {
        val expected =
            mapOf(
                "Chapter 3" to SectionRole.BODY,
                "CHAPTER 3 Cell Structure" to SectionRole.BODY,
                "3.1 Studying Cells" to SectionRole.BODY,
                "Unit 2" to SectionRole.BODY,
                "Chapitre 4 : Les cellules" to SectionRole.BODY,
                "Key Terms" to SectionRole.REFERENCES,
                "Chapter Review" to SectionRole.SUMMARY,
                "Review Questions" to SectionRole.EXERCISES,
                "Critical Thinking Questions" to SectionRole.EXERCISES,
                "Learning Objectives" to SectionRole.INTRODUCTION,
                "Summary" to SectionRole.SUMMARY,
                "Glossary" to SectionRole.REFERENCES,
                "Index" to SectionRole.REFERENCES,
                "Mots-clés" to SectionRole.REFERENCES,
                "Objectifs d'apprentissage" to SectionRole.INTRODUCTION,
                "Résumé du chapitre" to SectionRole.SUMMARY,
                "Glossaire" to SectionRole.REFERENCES,
                "Practice Problems" to SectionRole.EXERCISES,
                "Check Your Understanding" to SectionRole.EXERCISES,
                "Table des matières" to SectionRole.FRONT_MATTER,
                "Preface" to SectionRole.FRONT_MATTER,
            )
        for ((heading, role) in expected) assertEquals("role of '$heading'", role, ContentBuilder.roleOf(heading))
    }

    @Test fun aKeyWordInsideALongTitleDoesNotDecideTheRole() {
        assertEquals(SectionRole.BODY, ContentBuilder.roleOf("The role of discussion in the learning of foreign languages by adults"))
        assertEquals(SectionRole.BODY, ContentBuilder.roleOf("Literature Review"))
        assertEquals(SectionRole.BODY, ContentBuilder.roleOf("Résultats observés dans les écoles primaires de la région"))
        assertEquals(SectionRole.INTRODUCTION, ContentBuilder.roleOf("Résultats d'apprentissage"))
    }

    @Test fun headingLevelsFromNumbering() {
        assertEquals(1, ContentBuilder.headingLevel("3 Titre"))
        assertEquals(2, ContentBuilder.headingLevel("3.1 Titre"))
        assertEquals(3, ContentBuilder.headingLevel("3.1.2. Titre"))
        assertEquals(1, ContentBuilder.headingLevel("Chapitre 3 — Résultats"))
        assertEquals(1, ContentBuilder.headingLevel("II. MÉTHODES"))
        assertEquals(2, ContentBuilder.headingLevel("A. Détail"))
        assertEquals(1, ContentBuilder.headingLevel("Introduction"))
        assertEquals(6, ContentBuilder.headingLevel("1.2.3.4.5.6.7.8 Profond"))
    }

    @Test fun cleanHeadingsLoseTheirNumbering() {
        assertEquals("Discussion générale", ContentBuilder.cleanHeading("3.2 Discussion générale"))
        assertEquals("Résultats", ContentBuilder.cleanHeading("Chapitre 3 — Résultats"))
        assertEquals("MÉTHODES", ContentBuilder.cleanHeading("II. MÉTHODES"))
        assertEquals("Abstract", ContentBuilder.cleanHeading("Abstract:"))
        assertEquals("Cell Structure", ContentBuilder.cleanHeading("CHAPTER 3 Cell Structure"))
        assertEquals("Introduction", ContentBuilder.cleanHeading("1. Introduction"))
    }

    @Test fun partsOfTheModelWorkOnTheBuiltSections() {
        val content =
            ContentBuilder.build(
                listOf(
                    heading("Chapitre 1", 1), paragraph("Un deux trois."),
                    heading("1.1 Début", 2), paragraph("Quatre cinq six sept."),
                    heading("Chapitre 2", 1), paragraph("Huit neuf."),
                ),
                "fr",
            )
        val part = content.partOf(0)
        assertEquals(0, part.firstBlock)
        assertEquals(3, part.lastBlock)
        assertEquals(7, part.wordCount)
    }

    @Test fun textbookStructureEndToEnd() {
        val raw = ArrayList<RawBlock>()
        raw.add(heading("Preface"))
        raw.add(paragraph("Welcome to the book."))
        for (c in 1..3) {
            raw.add(heading("Chapter $c"))
            raw.add(heading("Learning Objectives", 2))
            raw.add(paragraph("After studying this chapter you will understand cells."))
            raw.add(heading("$c.1 Studying Cells", 2))
            raw.add(paragraph("Cells are small. They are the unit of life."))
            raw.add(heading("Key Terms", 2))
            raw.add(paragraph("cell: the unit of life"))
            raw.add(heading("Summary", 2))
            raw.add(paragraph("Cells are the basic unit."))
            raw.add(heading("Review Questions", 2))
            raw.add(RawBlock(BlockKind.LIST_ITEM, "What is a cell?"))
        }
        val content = ContentBuilder.build(raw, "en")
        assertInvariants(content)
        val roles = content.sections.map { it.role }
        assertEquals(SectionRole.FRONT_MATTER, roles[0])
        assertEquals(3, roles.count { it == SectionRole.EXERCISES })
        assertEquals(3, roles.count { it == SectionRole.SUMMARY })
        assertEquals(3, roles.count { it == SectionRole.REFERENCES })
        assertEquals(3, roles.count { it == SectionRole.INTRODUCTION })
        assertFalse(roles.contains(SectionRole.ABSTRACT))
    }

    @Test fun blockHelpersOfTheModelSeeTheSentences() {
        val block: Block = ContentBuilder.build(listOf(paragraph("Un. Deux. Trois.")), "fr").blocks[0]
        assertEquals(3, block.sentenceCount)
    }

    @Test fun everyRoleHasAFrenchAndAnEnglishHeading() {
        val french =
            mapOf(
                SectionRole.FRONT_MATTER to "Table des matières",
                SectionRole.ABSTRACT to "Résumé",
                SectionRole.SUMMARY to "Synthèse",
                SectionRole.INTRODUCTION to "Introduction",
                SectionRole.METHODS to "Méthodes",
                SectionRole.RESULTS to "Résultats",
                SectionRole.DISCUSSION to "Discussion",
                SectionRole.CONCLUSION to "Conclusion",
                SectionRole.RECOMMENDATIONS to "Recommandations",
                SectionRole.EXERCISES to "Exercices",
                SectionRole.REFERENCES to "Bibliographie",
                SectionRole.APPENDIX to "Annexes",
                SectionRole.BODY to "Les cellules vivantes",
            )
        val english =
            mapOf(
                SectionRole.FRONT_MATTER to "Table of Contents",
                SectionRole.ABSTRACT to "Abstract",
                SectionRole.SUMMARY to "Executive Summary",
                SectionRole.INTRODUCTION to "Introduction",
                SectionRole.METHODS to "Methods",
                SectionRole.RESULTS to "Results",
                SectionRole.DISCUSSION to "Discussion",
                SectionRole.CONCLUSION to "Conclusion",
                SectionRole.RECOMMENDATIONS to "Recommendations",
                SectionRole.EXERCISES to "Exercises",
                SectionRole.REFERENCES to "References",
                SectionRole.APPENDIX to "Appendix",
                SectionRole.BODY to "Living cells",
            )
        assertEquals(SectionRole.values().toSet(), french.keys)
        assertEquals(SectionRole.values().toSet(), english.keys)
        for ((role, title) in french + english) assertEquals(title, role, ContentBuilder.roleOf(title))
        for ((role, title) in french + english) assertEquals("numbered $title", role, ContentBuilder.roleOf("3.1 $title"))
    }

    @Test fun aHeadingWrappedOverTwoLinesIsOneTitle() {
        val content = ContentBuilder.build(listOf(heading("Les effets du survol\n  sur la  mémoire"), paragraph("Du texte ici.")), "fr")
        assertEquals("Les effets du survol sur la mémoire", content.sections[0].title)
        assertEquals("Les effets du survol\n  sur la  mémoire", content.blocks[0].text)
    }
}
