package io.github.benidrissa.lectio.feature.reviews

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The text of the screens is French, sober, and typed the French way: this reads the resource file itself. */
class StringsTest {
    private val file = File(System.getProperty("user.dir"), "src/main/res/values/strings.xml")
    private val text: String by lazy { file.readText(Charsets.UTF_8) }
    private val values: List<String> by lazy {
        Regex(">([^<>]+)<").findAll(text).map { it.groupValues[1].replace("&#160;", "\u00A0") }.filter { it.isNotBlank() }.toList()
    }

    @Test
    fun `the resource file is found and holds the screen text`() {
        assertTrue(file.path, file.exists())
        assertTrue(values.size > 40)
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
    fun `guillemets are padded with no-break spaces`() {
        val offenders = values.filter { Regex("«(?!\u00A0)").containsMatchIn(it) || Regex("(?<!\u00A0)»").containsMatchIn(it) }
        assertTrue(offenders.toString(), offenders.isEmpty())
    }

    @Test
    fun `every string is prefixed with the module name`() {
        val names = Regex("name=\"([^\"]+)\"").findAll(text).map { it.groupValues[1] }.toList()
        assertTrue(names.isNotEmpty())
        assertTrue(names.filterNot { it.startsWith("reviews_") }.toString(), names.all { it.startsWith("reviews_") })
    }

    @Test
    fun `no word of reading speed`() {
        assertFalse(text.contains("mots/minute", ignoreCase = true))
        assertFalse(text.contains("mots par minute", ignoreCase = true))
    }
}
