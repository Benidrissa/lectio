package io.github.benidrissa.lectio.feature.progress

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The text of the screen is French, sober, typed the French way, and never speaks of reading speed. */
class StringsTest {
    private val file = File(System.getProperty("user.dir"), "src/main/res/values/strings.xml")
    private val text: String by lazy { file.readText(Charsets.UTF_8) }
    private val values: List<String> by lazy {
        Regex(">([^<>]+)<").findAll(text).map { it.groupValues[1].replace("&#160;", " ") }.filter { it.isNotBlank() }.toList()
    }

    @Test
    fun `the resource file is found and holds the screen text`() {
        assertTrue(file.path, file.exists())
        assertTrue(values.size > 25)
    }

    @Test
    fun `no exclamation mark anywhere`() {
        assertFalse(values.any { it.contains('!') })
    }

    @Test
    fun `high punctuation is preceded by a no-break space, never by a plain one`() {
        val offenders = values.filter { Regex("[^\\s] [:;?!]").containsMatchIn(it) }
        assertTrue(offenders.toString(), offenders.isEmpty())
    }

    @Test
    fun `every string is prefixed with the module name`() {
        val names = Regex("name=\"([^\"]+)\"").findAll(text).map { it.groupValues[1] }.toList()
        assertTrue(names.isNotEmpty())
        assertTrue(names.filterNot { it.startsWith("progress_") }.toString(), names.all { it.startsWith("progress_") })
    }

    @Test
    fun `no word of reading speed, no streak, no ranking`() {
        val lower = text.lowercase()
        listOf("mots/minute", "mots par minute", "wpm", "vitesse", "série", "classement", "badge", "bravo", "record").forEach {
            assertFalse("the text must not contain « $it »", lower.contains(it))
        }
    }
}
