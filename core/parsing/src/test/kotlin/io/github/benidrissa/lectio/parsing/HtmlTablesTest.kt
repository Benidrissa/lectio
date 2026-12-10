package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.CELL_BREAK
import io.github.benidrissa.lectio.model.RawBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HtmlTablesTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val parsers = LectioParsers()
    private val cb = CELL_BREAK

    private fun parse(body: String): List<RawBlock> {
        val opf =
            """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Un chapitre</dc:title></metadata>
<manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="a"/></spine></package>"""
        val builder = EpubBuilder().add("META-INF/container.xml", EpubBuilder.CONTAINER).add("OEBPS/content.opf", opf).add("OEBPS/a.xhtml", xhtml(body))
        val file = builder.write(File(temp.root, "t.epub"))
        return parsers.parseEpub(file, File(temp.root, "images")).blocks
    }

    private fun table(body: String): RawBlock = parse(body).single { it.kind == BlockKind.TABLE }

    @Test
    fun aColspanInTheHeaderStandsOverItsSubColumns() {
        val t = table("<table><tr><th>Fruit</th><th colspan=\"2\">Prix</th></tr><tr><td>Pomme</td><td>2</td><td>3</td></tr></table>")
        assertEquals("Fruit\tPrix\t\nPomme\t2\t3", t.text)
        assertEquals(1, t.level)
    }

    @Test
    fun aRowspanInTheFirstColumnLeavesItsAreaEmpty() {
        val t = table("<table><tr><td rowspan=\"2\">Récolte</td><td>Mai</td><td>4</td></tr><tr><td>Juin</td><td>6</td></tr></table>")
        assertEquals("Récolte\tMai\t4\n\tJuin\t6", t.text)
    }

    @Test
    fun colspanAndRowspanTogether() {
        val t = table("<table><tr><td colspan=\"2\" rowspan=\"2\">Bloc</td><td>A</td></tr><tr><td>B</td></tr><tr><td>1</td><td>2</td><td>3</td></tr></table>")
        assertEquals("Bloc\t\tA\n\t\tB\n1\t2\t3", t.text)
    }

    @Test
    fun aRowspanRunningPastTheEndIsCut() {
        val t = table("<table><tr><td rowspan=\"9\">Long</td><td>x</td></tr><tr><td>y</td></tr></table>")
        assertEquals("Long\tx\n\ty", t.text)
    }

    @Test
    fun rowspanZeroReachesTheLastRow() {
        val t = table("<table><tr><td rowspan=\"0\">Long</td><td>x</td></tr><tr><td>y</td></tr><tr><td>z</td></tr></table>")
        assertEquals("Long\tx\n\ty\n\tz", t.text)
    }

    @Test
    fun garbageSpansCountAsOne() {
        val t = table("<table><tr><td colspan=\"0\">A</td><td colspan=\"abc\">B</td><td colspan=\"-3\">C</td></tr><tr><td>1</td><td rowspan=\"-2\">2</td><td>3</td></tr></table>")
        assertEquals("A\tB\tC\n1\t2\t3", t.text)
    }

    @Test
    fun aHugeColspanIsCappedAndTrailingEmptyColumnsAreDropped() {
        val t = table("<table><tr><td>A</td><td colspan=\"99999\">B</td></tr><tr><td>1</td><td>2</td></tr></table>")
        assertEquals("A\tB\n1\t2", t.text)
    }

    @Test
    fun aTheadOfTwoRowsGivesLevelTwo() {
        val t = table("<table><thead><tr><td>Fruit</td><td colspan=\"2\">Prix</td></tr><tr><td></td><td>Gros</td><td>Petit</td></tr></thead><tbody><tr><td>Poire</td><td>3</td><td>2</td></tr></tbody></table>")
        assertEquals(2, t.level)
        assertEquals("Fruit\tPrix\t\n\tGros\tPetit\nPoire\t3\t2", t.text)
    }

    @Test
    fun aRowOfThWithoutTheadGivesLevelOne() {
        assertEquals(1, table("<table><tr><th>Jour</th><th>Heure</th></tr><tr><td>Lundi</td><td>8 h</td></tr></table>").level)
    }

    @Test
    fun aThInTheFirstColumnOnlyIsNotAHeaderRow() {
        assertEquals(-1, table("<table><tr><th>Lundi</th><td>8 h</td></tr><tr><th>Mardi</th><td>9 h</td></tr></table>").level)
    }

    @Test
    fun aWhollyBoldFirstRowIsAHeader() {
        assertEquals(1, table("<table><tr><td><b>Jour</b></td><td><strong>Heure</strong></td></tr><tr><td>Lundi</td><td>8 h</td></tr></table>").level)
    }

    @Test
    fun aPlainFirstRowIsNoHeader() {
        assertEquals(-1, table("<table><tr><td>Lundi</td><td>8 h</td></tr><tr><td>Mardi</td><td>9 h</td></tr></table>").level)
    }

    @Test
    fun aHeaderNeverTakesEveryRow() {
        assertEquals(1, table("<table><tr><th>Jour</th><th>Heure</th></tr><tr><th>Lundi</th><th>8 h</th></tr></table>").level)
        assertEquals(-1, table("<table><tr><th>Jour</th><th>Heure</th></tr></table>").level)
    }

    @Test
    fun brAndParagraphsPartTheLinesOfACell() {
        val t = table("<table><tr><td>Mai<br/>Juin</td><td><p>Pommes</p><p>  Poires  </p></td></tr><tr><td>1</td><td>2</td></tr></table>")
        assertEquals("Mai${cb}Juin\tPommes${cb}Poires\n1\t2", t.text)
    }

    @Test
    fun aBulletedListInACellKeepsItsBullets() {
        val t = table("<table><tr><td><ul><li>Pommes</li><li>Poires</li></ul></td><td>fruits</td></tr><tr><td>1</td><td>2</td></tr></table>")
        assertEquals("• Pommes$cb• Poires\tfruits\n1\t2", t.text)
    }

    @Test
    fun anEmptyCornerCellKeepsItsTab() {
        val t = table("<table><tr><td></td><th>Mai</th><th>Juin</th></tr><tr><th>Pommes</th><td>4</td><td>6</td></tr></table>")
        assertEquals("\tMai\tJuin\nPommes\t4\t6", t.text)
        assertTrue(t.text.startsWith("\t"))
    }

    @Test
    fun theCaptionAndThePicturesStillComeOut() {
        val blocks = parse("<table><caption>Récoltes</caption><tr><th>Mois</th><th>Plan</th></tr><tr><td>Mai</td><td><img src=\"plan.png\" alt=\"Plan du verger\"/></td></tr></table>")
        assertEquals(listOf(BlockKind.CAPTION, BlockKind.TABLE), blocks.map { it.kind }.take(2))
        assertEquals("Récoltes", blocks[0].text)
        assertEquals("Mois\tPlan\nMai\t", blocks[1].text)
    }

    @Test
    fun aRowLongerThanTheOthersPadsThem() {
        val t = table("<table><tr><td>A</td><td>B</td></tr><tr><td>1</td><td>2</td><td>3</td></tr><tr><td>x</td></tr></table>")
        assertEquals("A\tB\t\n1\t2\t3\nx\t\t", t.text)
    }

    @Test
    fun aCellOfNoBreakSpacesOnlyIsEmptyAndItsRowIsDroppedWhenAlone() {
        val t = table("<table><tr><td>A</td><td>B</td></tr><tr><td>&#160;</td><td> </td></tr><tr><td>1</td><td>2</td></tr></table>")
        assertEquals("A\tB\n1\t2", t.text)
    }

    @Test
    fun aNestedTableStaysAsOneLineOfTextInItsCell() {
        val t = table("<table><tr><td>Verger<table><tr><td>Nord</td><td>Sud</td></tr></table></td><td>x</td></tr><tr><td>1</td><td>2</td></tr></table>")
        assertEquals(listOf("Verger Nord Sud", "x"), t.text.lines()[0].split("\t"))
        assertEquals(2, t.text.lines().size)
    }

    @Test
    fun aMixedBoldFirstRowIsNoHeader() {
        assertEquals(-1, table("<table><tr><td><b>Jour</b> du marché</td><td><b>Heure</b></td></tr><tr><td>Lundi</td><td>8 h</td></tr></table>").level)
    }

    @Test
    fun aTableOfSixtyRowsAndTenColumnsKeepsEveryCell() {
        val rows = (1..60).joinToString("") { r -> "<tr>" + (1..10).joinToString("") { c -> "<td>r${r}c$c</td>" } + "</tr>" }
        val t = table("<table>$rows</table>")
        val lines = t.text.lines()
        assertEquals(60, lines.size)
        assertTrue(lines.all { it.split("\t").size == 10 })
        assertEquals("r60c10", lines.last().split("\t").last())
    }

    @Test
    fun aRowspanOfTheHeadStopsWhereTheBodyStarts() {
        val t = table("<table><thead><tr><th rowspan=\"2\">Fruit</th><th>Poids</th></tr></thead><tbody><tr><td>Mangue</td><td>3</td></tr><tr><td>Papaye</td><td>5</td></tr></tbody></table>")
        assertEquals("Fruit\tPoids\nMangue\t3\nPapaye\t5", t.text)
        assertEquals(1, t.level)
    }

    @Test
    fun rowspanZeroInTheHeadReachesTheEndOfTheHeadOnly() {
        val t = table("<table><thead><tr><th rowspan=\"0\">Fruit</th><th>Mai</th></tr><tr><th>Juin</th></tr></thead><tbody><tr><td>Mangue</td><td>3</td></tr></tbody></table>")
        assertEquals("Fruit\tMai\n\tJuin\nMangue\t3", t.text)
        assertEquals(2, t.level)
    }

    @Test
    fun aTableInATableInACellGivesItsTextOnce() {
        val t = table("<table><tr><td>Verger<table><tr><td>Nord<table><tr><td>Haut</td></tr></table></td><td>Sud</td></tr></table></td><td>x</td></tr><tr><td>1</td><td>2</td></tr></table>")
        assertEquals(listOf("Verger Nord Haut Sud", "x"), t.text.lines()[0].split("\t"))
    }

    @Test
    fun theParagraphsOfACellOfANestedTableDoNotRunTogether() {
        val t = table("<table><tr><td>Verger<table><tr><td><p>Nord</p><p>Est</p></td><td style=\"display:none\">caché</td></tr></table></td><td>x</td></tr><tr><td>1</td><td>2</td></tr></table>")
        assertEquals(listOf("Verger${cb}Nord${cb}Est", "x"), t.text.lines()[0].split("\t"))
    }

    @Test
    fun aRowspanCrossingAColspanRowKeepsTheFirstCellInPlace() {
        val t = table("<table><tr><td rowspan=\"2\">A</td><td>B</td></tr><tr><td colspan=\"2\">C</td></tr></table>")
        assertEquals("A\tB\n\tC", t.text)
    }
}
