package io.github.benidrissa.lectio.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The stemmers are translations of the Snowball algorithms. The resource files hold words and the stems that the reference
 * implementation of the Snowball project (snowballstemmer 2.2.0, generated from the .sbl sources) gives for them: the
 * translation must agree on every line.
 */
class StemmerReferenceTest {
    private fun lines(name: String): List<Pair<String, String>> {
        val stream = checkNotNull(javaClass.classLoader.getResourceAsStream("snowball/$name.tsv")) { "missing $name.tsv" }
        return stream.bufferedReader(Charsets.UTF_8).readLines().filter { it.contains('\t') }.map { it.substringBefore('\t') to it.substringAfter('\t') }
    }

    @Test fun frenchAgreesWithSnowball() {
        val reference = lines("french")
        assertTrue(reference.size >= 1500)
        val wrong = reference.filter { FrenchStemmer.stem(it.first) != it.second }
        assertEquals("French stems that differ: $wrong", 0, wrong.size)
    }

    @Test fun englishAgreesWithSnowball() {
        val reference = lines("english")
        assertTrue(reference.size >= 1500)
        val wrong = reference.filter { EnglishStemmer.stem(it.first) != it.second }
        assertEquals("English stems that differ: $wrong", 0, wrong.size)
    }

    @Test fun knownFrenchStems() {
        assertEquals("étud", FrenchStemmer.stem("études"))
        assertEquals("étud", FrenchStemmer.stem("étude"))
        assertEquals("étudi", FrenchStemmer.stem("étudié"))
        assertEquals("continuel", FrenchStemmer.stem("continuellement"))
        assertEquals("nationalis", FrenchStemmer.stem("nationalisation").take(10))
    }

    @Test fun knownEnglishStems() {
        assertEquals("studi", EnglishStemmer.stem("studies"))
        assertEquals("general", EnglishStemmer.stem("generalization"))
        assertEquals("consign", EnglishStemmer.stem("consigned"))
        assertEquals("sky", EnglishStemmer.stem("skies"))
        assertEquals("die", EnglishStemmer.stem("dying"))
    }

    @Test fun stemmersNeverFailOnOddInput() {
        for (word in listOf("", "a", "é", "ß", "x1", "l'", "'", "---", "ÇÀ", "œuvre", "aujourd'hui", "don't", "ww", "ïï", "eeee")) {
            FrenchStemmer.stem(word)
            EnglishStemmer.stem(word)
        }
    }
}
