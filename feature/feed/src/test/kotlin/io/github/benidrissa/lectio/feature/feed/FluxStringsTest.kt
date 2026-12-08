package io.github.benidrissa.lectio.feature.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The text of the module, read from the resource file itself: the wording rules of Flux are checked here, once. */
class FluxStringsTest {
    private val NO_BREAK_SPACE = "\u00A0"

    private val xml: String by lazy {
        listOf("strings.xml", "strings_cloze.xml", "strings_quests.xml", "strings_pace.xml").joinToString("\n") { File(System.getProperty("user.dir"), "src/main/res/values/$it").readText(Charsets.UTF_8) }
    }

    /** Every piece of text with the name of its resource: the strings and each item of the plurals. */
    private val texts: List<Pair<String, String>> by lazy {
        val found = ArrayList<Pair<String, String>>()
        for (entry in Regex("<(string|plurals) name=\"([^\"]+)\"[^>]*>(.*?)</\\1>", RegexOption.DOT_MATCHES_ALL).findAll(xml)) {
            val name = entry.groupValues[2]
            val body = entry.groupValues[3]
            if (entry.groupValues[1] == "string") {
                found.add(name to clean(body))
            } else {
                Regex("<item[^>]*>([^<]*)</item>").findAll(body).forEach { found.add(name to clean(it.groupValues[1])) }
            }
        }
        found
    }

    /** The no-break space is kept as itself (U+00A0), so that it can be told from a plain one. */
    private fun clean(raw: String) = raw.replace("&#160;", NO_BREAK_SPACE).replace("\\'", "'")

    @Test
    fun theResourceFileIsFoundAndHoldsTheText() {
        assertTrue(texts.size > 100)
    }

    @Test
    fun everyNameStartsWithTheModule() {
        val names = Regex("name=\"([^\"]+)\"").findAll(xml).map { it.groupValues[1] }.toList()
        assertTrue(names.filterNot { it.startsWith("flux_") }.toString(), names.all { it.startsWith("flux_") })
    }

    @Test
    fun noWordOfSpeedAndNoFakeUrgency() {
        val forbidden = listOf("wpm", "mots/minute", "mots par minute", "vitesse", "il ne reste que", "offre", "dernière chance", "vous nous manquez")
        val offenders = texts.filter { (_, text) -> forbidden.any { text.contains(it, ignoreCase = true) } }
        assertEquals(offenders.toString(), 0, offenders.size)
    }

    @Test
    fun noExclamationMarkOutsideTheSurprises() {
        val offenders = texts.filter { (name, text) -> text.contains('!') && !name.startsWith("surprise_") }
        assertEquals(offenders.toString(), 0, offenders.size)
    }

    @Test
    fun highPunctuationFollowsANoBreakSpace() {
        val offenders = texts.filter { (_, text) -> isBadlySpaced(text) }
        assertEquals(offenders.toString(), 0, offenders.size)
    }

    @Test
    fun theTypographyCheckTellsANoBreakSpaceFromAPlainOne() {
        assertFalse(isBadlySpaced("Quand voulez-vous revoir$NO_BREAK_SPACE?"))
        assertFalse(isBadlySpaced("Indice$NO_BREAK_SPACE: P…"))
        assertTrue(isBadlySpaced("Quand voulez-vous revoir ?"))
        assertTrue(isBadlySpaced("Indice : P…"))
        assertTrue(isBadlySpaced("Quand voulez-vous revoir?"))
    }

    /** A plain space before « : ; ? ! », or none at all after a letter or a digit (a time such as 8:00 has a digit on both sides). */
    private fun isBadlySpaced(text: String): Boolean =
        Regex("[:;?!]").findAll(text).any { match ->
            val before = text.getOrNull(match.range.first - 1) ?: return@any false
            val after = text.getOrNull(match.range.first + 1)
            when {
                before == ' ' -> true
                before.isLetter() -> true
                before.isDigit() -> after == null || !after.isDigit()
                else -> false
            }
        }

    @Test
    fun nothingPaysForExposure() {
        val points = listOf("point", "+")
        val exposure = listOf("temps passé", "pages lues", "minutes de lecture", "temps de lecture", "défilement", "ouvertures")
        val offenders = texts.filter { (_, text) -> points.any { text.contains(it, ignoreCase = true) } && exposure.any { text.contains(it, ignoreCase = true) } }
        assertEquals(offenders.toString(), 0, offenders.size)
    }
}
