package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.PronunciationEntry
import io.github.benidrissa.lectio.model.Section
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.SpanKind
import io.github.benidrissa.lectio.model.SpeechItem
import io.github.benidrissa.lectio.model.SpeechKind
import io.github.benidrissa.lectio.model.TextSpan
import io.github.benidrissa.lectio.model.sentence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTest {
    private val coach = LectioCoach()

    private val footnoteText = "Un résultat établi1 depuis longtemps. Suite."

    private val content =
        doc {
            h(1, "Titre") // 0
            h(2, "Résumé") // 1
            p("Le résumé dit l'essentiel [3]. Voici la suite de ce résumé.") // 2
            h(2, "Introduction") // 3
            p("Voir Dupont et al. pour le détail. Une autre phrase suit.") // 4
            p(footnoteText, listOf(TextSpan(footnoteText.indexOf('1'), footnoteText.indexOf('1') + 1, SpanKind.SUPERSCRIPT))) // 5
            image() // 6
            caption("Une légende claire. Elle tient en deux phrases.") // 7
            formula("E = mc^2") // 8
            table() // 9
            code() // 10
            footnote("1. Une note de bas de page.") // 11
            p("12") // 12
            h(2, "Conclusion") // 13
            p("La fin arrive. Elle est proche.") // 14
            h(2, "Références") // 15
            ref("Auteur, A. (2020). Titre.") // 16
        }

    private fun speech(skimOnly: Boolean = false, language: String = "fr", from: Int = 0, dictionary: List<PronunciationEntry> = emptyList()) =
        coach.speech(content, language, skimOnly, dictionary, from)

    private fun List<SpeechItem>.texts(block: Int) = filter { it.block == block }.map { it.text }

    @Test
    fun oneItemPerSentenceInOrderPointingAtTheSourceSentence() {
        val items = speech()
        val order = items.map { it.block to it.sentence }
        assertEquals(order.sortedWith(compareBy({ it.first }, { it.second })), order)
        assertEquals(listOf("Le résumé dit l'essentiel.", "Voici la suite de ce résumé."), items.texts(2))
        assertEquals(listOf(0, 1), items.filter { it.block == 14 }.map { it.sentence })
        for (item in items.filter { it.kind == SpeechKind.TEXT && it.block == 14 }) {
            assertEquals(content.blocks[item.block].sentence(item.sentence), item.text)
        }
        assertTrue(items.none { it.kind == SpeechKind.SECTION_CUE })
    }

    @Test
    fun textIsCleanedWithTheTextToolkit() {
        val items = speech(dictionary = listOf(PronunciationEntry(written = "Dupont", spoken = "Dupond")))
        // "[3]" dropped, no space left before the full stop.
        assertEquals("Le résumé dit l'essentiel.", items.first { it.block == 2 }.text)
        // "et al." spelled out and the dictionary applied.
        assertEquals("Voir Dupond et collaborateurs pour le détail.", items.first { it.block == 4 && it.sentence == 0 }.text)
        assertEquals("Voir Dupont et collaborateurs pour le détail.", speech().first { it.block == 4 && it.sentence == 0 }.text)
    }

    @Test
    fun footnoteCallMarksAreRemoved() {
        val items = speech()
        assertEquals("Un résultat établi depuis longtemps.", items.first { it.block == 5 && it.sentence == 0 }.text)
        assertTrue(items.filter { it.block == 5 }.none { it.text.contains('1') })
    }

    private fun spokenWithSuperscript(text: String, marked: String, at: Int = text.indexOf(marked)): String {
        val c = doc { p(text, listOf(TextSpan(at, at + marked.length, SpanKind.SUPERSCRIPT))) }
        return coach.speech(c, "fr", false, emptyList(), 0).joinToString(" ") { it.text }
    }

    @Test
    fun anExponentIsNotAFootnoteCall() {
        // "m<sup>2</sup>": a unit squared, "10<sup>6</sup>": a power of ten. Both stay.
        val surface = "La surface fait 10 m2 au total."
        assertEquals(surface, spokenWithSuperscript(surface, "2", surface.indexOf("m2") + 1))
        val power = "Il y a 106 fois plus de bruit."
        assertEquals(power, spokenWithSuperscript(power, "6", power.indexOf("106") + 2))
        // A call after a longer word is a footnote.
        assertEquals("Une démonstration importante se termine ici.", spokenWithSuperscript("Une démonstration importante3 se termine ici.", "3"))
        // So is a call after a full stop, with brackets or several numbers.
        assertEquals("La phrase se termine ici. Suite.", spokenWithSuperscript("La phrase se termine ici.[4] Suite.", "[4]"))
        assertEquals("Un mot sourcé et un autre.", spokenWithSuperscript("Un mot sourcé1,2 et un autre.", "1,2"))
    }

    @Test
    fun aSuperscriptThatIsNotMadeOfDigitsStays() {
        assertEquals("Le 4e étage donne sur la cour.", spokenWithSuperscript("Le 4e étage donne sur la cour.", "e"))
    }

    @Test
    fun headingsAndCaptionsAreReadWithTheirKind() {
        val items = speech()
        assertEquals(SpeechKind.HEADING, items.first { it.block == 1 }.kind)
        assertEquals("Résumé", items.first { it.block == 1 }.text)
        assertEquals(listOf("Une légende claire.", "Elle tient en deux phrases."), items.texts(7))
        assertTrue(items.filter { it.block == 7 }.all { it.kind == SpeechKind.CAPTION })
    }

    @Test
    fun aFormulaATableAndCodeBecomeANoticeAndNothingElseIsSaid() {
        val items = speech()
        assertEquals(listOf(SpeechItem(8, -1, "Formule, voir l'écran.", SpeechKind.NOTICE)), items.filter { it.block == 8 })
        assertEquals(listOf(SpeechItem(9, -1, "Tableau, voir l'écran.", SpeechKind.NOTICE)), items.filter { it.block == 9 })
        assertEquals(listOf(SpeechItem(10, -1, "Code, voir l'écran.", SpeechKind.NOTICE)), items.filter { it.block == 10 })
    }

    @Test
    fun englishDocumentsGetEnglishNotices() {
        val items = speech(language = "en")
        assertEquals("Formula, see the screen.", items.first { it.block == 8 }.text)
        assertEquals("Table, see the screen.", items.first { it.block == 9 }.text)
        assertEquals("Code, see the screen.", items.first { it.block == 10 }.text)
    }

    @Test
    fun footnotesReferencesPicturesAndUnspeakableTextAreSkipped() {
        val items = speech()
        for (block in listOf(6, 11, 12, 16)) assertTrue("block $block", items.none { it.block == block })
    }

    @Test
    fun speechStartsAtTheBlockAskedFor() {
        val items = speech(from = 4)
        assertTrue(items.all { it.block >= 4 })
        assertEquals(4, items.first().block)
        assertTrue(speech(from = 100).isEmpty())
        assertEquals(speech(), speech(from = -3))
    }

    @Test
    fun skimOnlySaysTheSkeletonWithACueBetweenSections() {
        val items = speech(skimOnly = true)
        // The summary and the conclusion: every sentence. The introduction: first sentences only.
        assertEquals(listOf("Le résumé dit l'essentiel.", "Voici la suite de ce résumé."), items.texts(2))
        assertEquals(listOf("La fin arrive.", "Elle est proche."), items.texts(14))
        assertEquals(listOf("Voir Dupont et collaborateurs pour le détail."), items.texts(4))
        assertEquals(listOf("Un résultat établi depuis longtemps."), items.texts(5))
        // Captions are read, the rest of the skeleton's dimmed material is not.
        assertEquals(listOf("Une légende claire.", "Elle tient en deux phrases."), items.texts(7))
        for (block in listOf(6, 8, 9, 10, 11, 12, 16)) assertTrue("block $block", items.none { it.block == block })
        // Headings are said.
        for (block in listOf(0, 1, 3, 13, 15)) assertEquals(SpeechKind.HEADING, items.first { it.block == block && it.kind != SpeechKind.SECTION_CUE }.kind)
        // One cue between sections: never first, never last, with no text and no sentence.
        val cues = items.filter { it.kind == SpeechKind.SECTION_CUE }
        assertEquals(listOf(1, 3, 13, 15), cues.map { it.block })
        assertTrue(cues.all { it.text.isEmpty() && it.sentence == -1 })
        assertFalse(items.first().kind == SpeechKind.SECTION_CUE)
        assertFalse(items.last().kind == SpeechKind.SECTION_CUE)
        // The cue comes right before the heading of the section it opens.
        for (cue in cues) {
            val next = items[items.indexOf(cue) + 1]
            assertEquals(SpeechKind.HEADING, next.kind)
            assertEquals(cue.block, next.block)
        }
    }

    @Test
    fun skimOnlyFromABlockDoesNotStartWithACue() {
        val items = speech(skimOnly = true, from = 4)
        assertEquals(4, items.first().block)
        assertEquals(listOf(13, 15), items.filter { it.kind == SpeechKind.SECTION_CUE }.map { it.block })
    }

    @Test
    fun skimOnlyIsShorterThanTheFullReading() {
        assertTrue(speech(skimOnly = true).count { it.kind != SpeechKind.SECTION_CUE } < speech().size)
    }

    @Test
    fun aDocumentWithoutHeadingsHasNoCues() {
        val c = doc { fillerParagraphs(5, 40) }
        val items = coach.speech(c, "fr", true, emptyList(), 0)
        assertEquals(5, items.size)
        assertTrue(items.all { it.kind == SpeechKind.TEXT && it.sentence == 0 })
    }

    @Test
    fun aFirstSentenceThatCannotBeSpokenGivesWayToTheNextOne() {
        // Built by hand, so that the sentence marks do not depend on how the toolkit cuts "12.".
        val text = "12. Une phrase qui se dit. Une autre."
        val block = Block(index = 0, kind = BlockKind.PARAGRAPH, text = text, sentenceStarts = listOf(0, 4, text.indexOf("Une autre")), section = 0)
        val c = DocumentContent(listOf(block), listOf(Section(0, "", 0, SectionRole.BODY, 0, 0, 7)))
        val items = coach.speech(c, "fr", true, emptyList(), 0)
        assertEquals(1, items.size)
        assertEquals("Une phrase qui se dit.", items[0].text)
        assertEquals(1, items[0].sentence)
        assertNull(items.firstOrNull { it.text.startsWith("12") })
        // Said in full, the number alone is dropped.
        assertEquals(listOf("Une phrase qui se dit.", "Une autre."), coach.speech(c, "fr", false, emptyList(), 0).map { it.text })
    }

    @Test
    fun plainSentencesSkipTheToolkitButTheRulesStillApply() {
        val plain = "Le groupe observe les variations du système pendant plusieurs semaines."
        val c =
            doc {
                repeat(40) {
                    p("$plain Le Dr Martin examine le patient avec soin. Une dernière remarque, tout simplement.")
                    p("— Une réplique, dit-il. Que dire d'autre ?")
                }
            }
        val items = coach.speech(c, "fr", false, emptyList(), 0)
        // "Dr" is spelled out by the toolkit when it is asked: a sentence with that word is never taken for plain.
        assertTrue(items.any { it.text == "Le docteur Martin examine le patient avec soin." })
        assertTrue(items.none { it.text.contains("Dr ") })
        assertTrue(items.any { it.text == plain })
        val report = SpeechPlanner.lastReport
        assertTrue(report.shortcut)
        assertTrue("${report.toolkitSentences} of ${report.sentences} sentences needed the toolkit", report.toolkitSentences < report.sentences)
    }

    @Test
    fun theWordsOfTheDictionaryReachTheToolkitEvenInPlainSentences() {
        val dictionary = listOf(PronunciationEntry(written = "Zeitgeber", spoken = "tsaïtgueber"))
        val c = doc { repeat(30) { p("Le groupe observe les variations du système pendant plusieurs semaines. Le zeitgeber règle le rythme du groupe entier.") } }
        val items = coach.speech(c, "fr", false, dictionary, 0)
        assertTrue(items.any { it.text == "Le tsaïtgueber règle le rythme du groupe entier." })
        assertTrue(items.none { it.text.contains("eitgeber") && !it.text.contains("tsaïtgueber") })
    }

    @Test
    fun anEmptyDocumentSaysNothing() {
        assertTrue(coach.speech(doc { }, "fr", false, emptyList(), 0).isEmpty())
        assertTrue(coach.speech(doc { }, "fr", true, emptyList(), 0).isEmpty())
    }

    @Test
    fun aLongBookIsPreparedQuickly() {
        val book =
            doc {
                for (chapter in 1..40) {
                    h(1, "Chapitre $chapter")
                    repeat(60) { p(filler(80, it)) }
                }
            }
        val (items, cpu) = cpuSeconds { coach.speech(book, "fr", false, emptyList(), 0) }
        assertTrue("used $cpu s of CPU", cpu < 5.0)
        assertTrue(items.size > 10_000)
    }

    @Test
    fun theBatchesGiveTheSameWordsAsOneSentenceAtATime() {
        // The toolkit is called on hundreds of sentences at once: the result must be what it gives for each sentence alone.
        val dictionary = listOf(PronunciationEntry(written = "Dupont", spoken = "Dupond"))
        val book =
            doc {
                for (i in 1..120) {
                    p("Voir Dupont et al. pour le détail numéro $i [$i]. Une autre phrase suit, avec p. $i et etc.")
                    p("— Une réplique, dit-il. Dupont répondit sans bruit.")
                    // Plain sentences: the toolkit has nothing to do with most of them, and only the end of the others.
                    p("Les tables, les chaises, etc. Cela ressort des travaux de Martin et al. Une phrase ordinaire et assez longue, sans rien de spécial.")
                    p("Que dire d'autre ? Le groupe observe les variations du système pendant plusieurs semaines. Voir la figure $i, p. 3.")
                }
            }
        val batched = coach.speech(book, "fr", false, dictionary, 0)
        val alone =
            book.blocks.flatMap { block ->
                (0 until block.sentenceStarts.size).map { i ->
                    io.github.benidrissa.lectio.text.SpeechText.spoken(block.sentence(i), "fr", dictionary).replace(Regex("""\s+([.,])"""), "$1")
                }
            }
        assertEquals(alone, batched.map { it.text })
        assertTrue(batched.size > 400)
    }

    @Test
    fun aParagraphThatIsOnlyPiecesOfThePageIsPassedOverAndASentenceAroundOneIsRead() {
        // A scanned page laid out from its picture: the items of an exercise are pieces of the page, an expression in a sentence too.
        val mark = io.github.benidrissa.lectio.model.CLIP_MARK
        val clip = io.github.benidrissa.lectio.model.PageClip(3, 40f, 100f, 80f, 12f, 10f)
        val pieces = "$mark $mark"
        val sentence = "La valeur de $mark dépend de l'ordre des opérations."
        val scanned =
            doc {
                p("Écris chaque produit avec des puissances.") // 0
                p(pieces, listOf(TextSpan(0, mark.length, SpanKind.CLIP, clip = clip), TextSpan(mark.length + 1, pieces.length, SpanKind.CLIP, clip = clip))) // 1
                p(sentence, listOf(TextSpan(sentence.indexOf(mark), sentence.indexOf(mark) + mark.length, SpanKind.CLIP, clip = clip))) // 2
            }
        val items = coach.speech(scanned, "fr", false, emptyList(), 0)
        assertEquals(listOf("Écris chaque produit avec des puissances."), items.filter { it.block == 0 }.map { it.text })
        // Nothing is said of what is only shown: no blank utterance, no sign read aloud.
        assertTrue(items.none { it.block == 1 })
        val said = items.single { it.block == 2 }.text
        assertFalse(said.contains(mark))
        assertTrue(said.startsWith("La valeur de") && said.endsWith("dépend de l'ordre des opérations."))
        assertTrue(items.none { it.text.isBlank() && it.kind == SpeechKind.TEXT })
    }
}
