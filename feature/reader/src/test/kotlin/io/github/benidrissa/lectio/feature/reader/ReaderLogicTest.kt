package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.Section
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.TimeBudget
import io.github.benidrissa.lectio.testing.Samples
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderLogicTest {
    private val article = Samples.articleContent()

    // ---- coverage ----------------------------------------------------------------------------------------------------------

    @Test
    fun coverageFillsEachSectionByTheShareOfItsBlocksSeen() {
        val tracker = CoverageTracker(article, emptySet())
        // Section 2 is "Introduction": blocks 3 (heading), 4 and 5.
        assertTrue(tracker.mark(listOf(3, 4)))
        val coverage = tracker.snapshot()
        assertEquals(2f / 3f, coverage.fills[2], 0.001f)
        assertEquals(0f, coverage.fills[3], 0f)
        assertEquals(2f / article.blocks.size, coverage.overall, 0.001f)
        assertEquals(3f, coverage.weights[2], 0f)
    }

    @Test
    fun coverageStartsFromTheBlocksAlreadySeenAndIgnoresRepeatsAndUnknownBlocks() {
        val tracker = CoverageTracker(article, setOf(0, 1, 2))
        assertEquals(3, tracker.snapshot().seenBlocks)
        assertFalse(tracker.mark(listOf(1, 2, -4, 999)))
        assertTrue(tracker.mark(listOf(2, 7)))
        assertEquals(4, tracker.snapshot().seenBlocks)
        assertTrue(tracker.isSeen(7))
        assertFalse(tracker.isSeen(8))
    }

    @Test
    fun coverageOfAPartCountsOnlyTheBlocksOfThePart() {
        // The part is the introduction and the method: blocks 3..9.
        val tracker = CoverageTracker(article, setOf(0, 1, 4), first = 3, last = 9)
        val coverage = tracker.snapshot()
        assertEquals(7, coverage.totalBlocks)
        assertEquals(1, coverage.seenBlocks)
        assertEquals(0f, coverage.weights[0], 0f)
        assertEquals(0f, coverage.weights[1], 0f)
        assertEquals(3f, coverage.weights[2], 0f)
        assertEquals(4f, coverage.weights[3], 0f)
        assertEquals(0f, coverage.weights[4], 0f)
        assertFalse(tracker.mark(listOf(2, 10)))
        assertTrue(tracker.mark(listOf(9)))
        assertEquals(2f / 7f, tracker.snapshot().overall, 0.001f)
    }

    // ---- time budget -------------------------------------------------------------------------------------------------------

    private val budget = TimeBudget(600, listOf(60, 60, 120, 120, 120, 60, 60))

    @Test
    fun paceIsOnTimeUntilTheReaderIsMoreThanHalfASectionBehind() {
        // Section 3 should start at 240 s and has 120 s: 60 s of slack.
        assertEquals(Pace.ON_TIME, paceOf(budget, 3, 100))
        assertEquals(Pace.ON_TIME, paceOf(budget, 3, 300))
        assertEquals(Pace.LATE, paceOf(budget, 3, 301))
    }

    @Test
    fun paceKeepsAMinimumOfSlackForTinySections() {
        val tiny = TimeBudget(100, listOf(10, 10, 10))
        assertEquals(Pace.ON_TIME, paceOf(tiny, 1, 10 + 15))
        assertEquals(Pace.LATE, paceOf(tiny, 1, 10 + 16))
    }

    @Test
    fun remainingTimeNeverGoesBelowZero() {
        assertEquals(500, remainingSeconds(budget, 100))
        assertEquals(0, remainingSeconds(budget, 900))
    }

    // ---- search ------------------------------------------------------------------------------------------------------------

    @Test
    fun searchIgnoresCaseAndAccentsAndKeepsOffsetsOfTheOriginalText() {
        val result = DocumentSearch.find(article, "ETUDIANTS")
        assertEquals(2, result.matches.size)
        for (match in result.matches) {
            assertEquals("étudiants", article.blocks[match.block].text.substring(match.start, match.end))
        }
        assertFalse(result.truncated)
    }

    @Test
    fun searchTreatsNoBreakSpacesAndCurlyApostrophesLikeTheOnesOnAKeyboard() {
        val text = "Prix : 12 € pour l’été."
        val content = DocumentContent(listOf(Block(0, BlockKind.PARAGRAPH, text, listOf(0))), listOf(Section(0, "", 0, SectionRole.BODY, 0, 0, 5)))
        assertEquals(1, DocumentSearch.find(content, "12 €").matches.size)
        val apostrophe = DocumentSearch.find(content, "l'ete").matches.single()
        assertEquals("l’été", text.substring(apostrophe.start, apostrophe.end))
    }

    @Test
    fun searchNeedsTwoCharactersAndSkipsPictures() {
        assertTrue(DocumentSearch.find(article, "s").matches.isEmpty())
        assertTrue(DocumentSearch.find(article, "  ").matches.isEmpty())
        val withPicture =
            DocumentContent(
                listOf(Block(0, BlockKind.IMAGE, "Graphique du survol", emptyList()), Block(1, BlockKind.PARAGRAPH, "Le survol.", listOf(0))),
                listOf(Section(0, "", 0, SectionRole.BODY, 0, 1, 2)),
            )
        assertEquals(listOf(1), DocumentSearch.find(withPicture, "survol").matches.map { it.block })
    }

    @Test
    fun searchStopsAtTheLimitAndSaysSo() {
        val block = Block(0, BlockKind.PARAGRAPH, "mot ".repeat(DocumentSearch.MAX_MATCHES + 10), listOf(0))
        val result = DocumentSearch.find(DocumentContent(listOf(block), listOf(Section(0, "", 0, SectionRole.BODY, 0, 0, 1))), "mot")
        assertEquals(DocumentSearch.MAX_MATCHES, result.matches.size)
        assertTrue(result.truncated)
    }

    @Test
    fun searchCanBeCancelledInTheMiddleOfALongDocument() {
        val big = syntheticContent(2000)
        var calls = 0
        val result = DocumentSearch.find(big, "phrase") { ++calls > 10 }
        assertTrue(result.matches.size < 100)
    }

    // ---- table of contents and pages ---------------------------------------------------------------------------------------

    @Test
    fun tableOfContentsListsTitledSectionsWithAnIndentFromTheShallowestLevel() {
        val entries = tocEntries(article)
        assertEquals(article.sections.size, entries.size)
        assertEquals(0, entries.first().indent)
        assertEquals("Survoler un texte : ce que montrent les expériences", entries.first().title)
        // The document title is level 1 and the sections under it level 2, so they are indented once.
        assertEquals(1, entries[1].indent)
    }

    @Test
    fun tableOfContentsSkipsUntitledSectionsAndIndentsSubsections() {
        val content =
            DocumentContent(
                listOf(Block(0, BlockKind.PARAGRAPH, "Avant.", listOf(0)), Block(1, BlockKind.HEADING, "Un", listOf(0), level = 2, section = 1), Block(2, BlockKind.HEADING, "Un-un", listOf(0), level = 3, section = 2)),
                listOf(
                    Section(0, "", 0, SectionRole.FRONT_MATTER, 0, 0, 1),
                    Section(1, "Un", 2, SectionRole.BODY, 1, 1, 0),
                    Section(2, "Un-un", 3, SectionRole.BODY, 2, 2, 0),
                ),
            )
        val entries = tocEntries(content)
        assertEquals(listOf("Un", "Un-un"), entries.map { it.title })
        assertEquals(listOf(0, 1), entries.map { it.indent })
        assertEquals(1, currentTocEntry(entries, 2))
        assertEquals(0, currentTocEntry(entries, 1))
        assertEquals(-1, currentTocEntry(entries, 0))
    }

    @Test
    fun theTableOfContentsAsksForTheTitlesOnScreenAndTheNextScreenAndNeverForTheWholeTable() {
        val entries = (0 until 200).map { TocEntry(it, "Titre $it", 1, 0, firstBlock = it * 3) }
        // Lines 10 to 19 are on screen: their headings, and those of the ten lines after them.
        assertEquals((10..29).map { it * 3 }, tocTitlesWanted(entries, 10, 19))
        // Without "a few pages ahead": the lines on screen and no others.
        assertEquals((10..19).map { it * 3 }, tocTitlesWanted(entries, 10, 19, ahead = false))
        // The end of the table: nothing is invented after it.
        assertEquals((195..199).map { it * 3 }, tocTitlesWanted(entries, 195, 199))
        // A list that says it shows the whole table: forty titles, no more.
        assertEquals((0 until TOC_TITLES_AT_ONCE).map { it * 3 }, tocTitlesWanted(entries, 0, 199))
        // Nothing laid out yet, a list that has just shrunk under the window, an empty table.
        assertEquals(emptyList<Int>(), tocTitlesWanted(entries, -1, -1))
        assertEquals(emptyList<Int>(), tocTitlesWanted(entries.take(5), 8, 12))
        assertEquals(emptyList<Int>(), tocTitlesWanted(emptyList(), 0, 0))
    }

    @Test
    fun pageOfABlockFallsBackOnTheNearestBlockThatHasOne() {
        assertEquals(1 + 7 / 6, pageOfBlock(article, 7))
        val noPages =
            DocumentContent(
                listOf(Block(0, BlockKind.PARAGRAPH, "a", listOf(0)), Block(1, BlockKind.PARAGRAPH, "b", listOf(0), page = 4), Block(2, BlockKind.PARAGRAPH, "c", listOf(0))),
                listOf(Section(0, "", 0, SectionRole.BODY, 0, 2, 3)),
            )
        assertEquals(4, pageOfBlock(noPages, 0))
        assertEquals(4, pageOfBlock(noPages, 2))
        val none = DocumentContent(listOf(Block(0, BlockKind.PARAGRAPH, "a", listOf(0))), listOf(Section(0, "", 0, SectionRole.BODY, 0, 0, 1)))
        assertNull(pageOfBlock(none, 0))
    }

    @Test
    fun progressIsTheShareOfTheDocumentReachedOrOfThePartWhileInsideIt() {
        assertEquals(50, progressPercent(8, 18))
        assertEquals(100, progressPercent(17, 18))
        assertEquals(100, progressPercent(40, 18))
        assertEquals(0, progressPercent(3, 0))
        assertEquals(50, progressPercent(5, 18, 3..8))
        assertEquals(100, progressPercent(8, 18, 3..8))
        assertEquals(50, progressPercent(8, 18, 10..15))
    }

    // ---- touches -----------------------------------------------------------------------------------------------------------

    @Test
    fun touchOnTheDimmedPartOpensItWhateverTheVoiceDoes() {
        assertEquals(TapAction.TOGGLE_REVEAL, tapAction(skimManaged = true, dimStart = 20, tapOffset = 25, audioActive = false))
        assertEquals(TapAction.TOGGLE_REVEAL, tapAction(skimManaged = true, dimStart = 20, tapOffset = 25, audioActive = true))
    }

    @Test
    fun touchOnTheBrightPartSendsTheVoiceThereOrOpensTheParagraph() {
        assertEquals(TapAction.SEEK_VOICE, tapAction(skimManaged = true, dimStart = 20, tapOffset = 5, audioActive = true))
        assertEquals(TapAction.TOGGLE_REVEAL, tapAction(skimManaged = true, dimStart = 20, tapOffset = 5, audioActive = false))
    }

    @Test
    fun touchOnAnOpenedParagraphDimsItAgainUnlessTheVoiceIsOn() {
        assertEquals(TapAction.TOGGLE_REVEAL, tapAction(skimManaged = true, dimStart = null, tapOffset = 5, audioActive = false))
        assertEquals(TapAction.SEEK_VOICE, tapAction(skimManaged = true, dimStart = null, tapOffset = 5, audioActive = true))
    }

    @Test
    fun touchOnPlainTextIsLeftToTheScreenUnlessTheVoiceIsOn() {
        assertEquals(TapAction.NONE, tapAction(skimManaged = false, dimStart = null, tapOffset = 5, audioActive = false))
        assertEquals(TapAction.SEEK_VOICE, tapAction(skimManaged = false, dimStart = null, tapOffset = 5, audioActive = true))
    }

    // ---- colours -----------------------------------------------------------------------------------------------------------

    @Test
    fun dimmedTextIsRaisedToReadableContrastInTheDarkTheme() {
        val background = Color(0xFF111416)
        val theme = Color(0xFFE1E3E5).copy(alpha = 0.30f)
        assertTrue(contrastRatio(theme.compositeOver(background), background) < 3f)
        val readable = readableDimmed(theme, background)
        assertTrue(contrastRatio(readable.compositeOver(background), background) >= 3f)
        assertTrue("still dimmer than the text itself", readable.alpha < 0.8f)
    }

    @Test
    fun dimmedTextIsRaisedToReadableContrastInTheLightAndSepiaThemes() {
        for ((ink, page) in listOf(Color(0xFF191C1E) to Color(0xFFFAFCFE), Color(0xFF2E2416) to Color(0xFFF7EEDC))) {
            val readable = readableDimmed(ink.copy(alpha = 0.28f), page)
            assertTrue(contrastRatio(readable.compositeOver(page), page) >= 3f)
        }
    }

    @Test
    fun theColoursOfAListingReadOnItsPanelInEveryTheme() {
        // Page, tint of the code block, ink; then keyword, string, comment and number as each theme gives them.
        val themes =
            listOf(
                listOf(0xFFFAFCFE, 0xFFDCE3E9, 0xFF191C1E, 0xFF1F5E7A, 0xFF1B7A3E, 0xFF70787D, 0xFF7A5A1F),
                listOf(0xFF111416, 0xFF40484D, 0xFFE1E3E5, 0xFF8FD0EE, 0xFF7BD99A, 0xFF8A9297, 0xFFEBC06C),
                listOf(0xFFF7EEDC, 0xFFE9DCC4, 0xFF2E2416, 0xFF7A4F1F, 0xFF1B7A3E, 0xFF817562, 0xFF4F6535),
            )
        for (theme in themes) {
            val page = Color(theme[0])
            val panel = Color(theme[1]).copy(alpha = CODE_PANEL_ALPHA).compositeOver(page)
            val ink = Color(theme[2])
            for (raw in theme.drop(3).map { Color(it) }) {
                val readable = readableOn(raw, panel, ink)
                assertTrue("$raw on $panel", contrastRatio(readable, panel) >= 4.5f)
                // A colour that already reads is not touched, and none ends up as plain ink.
                if (contrastRatio(raw, panel) >= 4.5f) assertEquals(raw, readable)
                assertTrue(readable != ink)
            }
        }
        // The comments were the faint ones: under 4.5:1 in the three themes before the correction.
        assertTrue(themes.all { contrastRatio(Color(it[5]), Color(it[1]).copy(alpha = CODE_PANEL_ALPHA).compositeOver(Color(it[0]))) < 4.5f })
    }

    @Test
    fun dimmedTextThatAlreadyReadsIsLeftAlone() {
        val ink = Color(0xFF000000).copy(alpha = 0.7f)
        assertEquals(ink, readableDimmed(ink, Color(0xFFFFFFFF)))
    }

    // ---- tables, links, clock ----------------------------------------------------------------------------------------------

    @Test
    fun tableCellsKeepTheirPlaceInTheBlockText() {
        val text = "Nom\tÂge\nAnna \t 31\nLéo"
        val rows = parseTable(text)
        assertEquals(3, rows.size)
        assertEquals(listOf("Nom", "Âge"), rows[0].map { it.text })
        assertEquals(listOf("Anna", "31"), rows[1].map { it.text })
        assertEquals(listOf("Léo", ""), rows[2].map { it.text })
        for (row in rows) for (cell in row) if (cell.start >= 0) assertEquals(cell.text, text.substring(cell.start, cell.start + cell.text.length))
        assertEquals(-1, rows[2][1].start)
    }

    @Test
    fun aCellOnSeveralLinesKeepsItsBreakAndItsOffset() {
        val text = "Fruit\tPrix\nPommes\u2028rouges\t2,50\nPoires\t3"
        val rows = parseTable(text)
        assertEquals("Pommes\u2028rouges", rows[1][0].text)
        assertEquals(text.indexOf("Pommes"), rows[1][0].start)
        assertEquals(text.indexOf("2,50"), rows[1][1].start)
        assertEquals(text.indexOf("Poires"), rows[2][0].start)
    }

    @Test
    fun anEmptyCornerIsAnEmptyCellAndTheOthersKeepTheirColumn() {
        val text = "\tMars\tAvril\nRécolte\t12\t15"
        val rows = parseTable(text)
        assertEquals(listOf("", "Mars", "Avril"), rows[0].map { it.text })
        assertEquals(-1, rows[0][0].start)
        assertEquals(text.indexOf("Mars"), rows[0][1].start)
        assertEquals(listOf("Récolte", "12", "15"), rows[1].map { it.text })
        assertEquals(text.indexOf("15"), rows[1][2].start)
    }

    @Test
    fun theHeaderRowsFollowTheLevelOfTheTable() {
        assertEquals(1, headerRowsOf(0, 3))
        assertEquals(0, headerRowsOf(0, 1))
        assertEquals(2, headerRowsOf(2, 4))
        assertEquals(1, headerRowsOf(3, 2))
        assertEquals(0, headerRowsOf(1, 1))
        assertEquals(0, headerRowsOf(-1, 5))
    }

    @Test
    fun onlyWebMailAndPhoneLinksAreOpened() {
        assertTrue(isOpenableLink("https://exemple.org/page"))
        assertTrue(isOpenableLink(" HTTP://exemple.org"))
        assertTrue(isOpenableLink("mailto:a@b.fr"))
        assertTrue(isOpenableLink("tel:+33123456789"))
        assertFalse(isOpenableLink("chapitre2.xhtml#note3"))
        assertFalse(isOpenableLink("javascript:alert(1)"))
        assertFalse(isOpenableLink("file:///sdcard/secret"))
        assertFalse(isOpenableLink(null))
        assertFalse(isOpenableLink(" "))
    }

    @Test
    fun activeSecondsAreWrittenInBatchesAndTheRestWhenTheScreenIsLeft() {
        val tracker = ActiveTimeTracker(flushAfterSeconds = 15)
        repeat(14) { assertEquals(0, tracker.tick()) }
        assertEquals(15, tracker.tick())
        repeat(4) { tracker.tick() }
        assertEquals(4, tracker.drain())
        assertEquals(0, tracker.drain())
    }

    @Test
    fun originalPagesAreDrawnAtHalfStepZoomLevelsAndNeverTooBig() {
        assertEquals(1080, renderWidthPx(1080, 1f))
        assertEquals(1620, renderWidthPx(1080, 1.3f))
        assertEquals(1620, renderWidthPx(1080, 1.5f))
        assertEquals(2160, renderWidthPx(1080, 2f))
        assertEquals(2400, renderWidthPx(1080, 4f))
        assertEquals(1080, renderWidthPx(1080, 0.5f))
        assertEquals(1, renderWidthPx(0, 2f))
    }
}
