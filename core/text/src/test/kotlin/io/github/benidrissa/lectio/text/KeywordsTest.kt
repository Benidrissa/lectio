package io.github.benidrissa.lectio.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeywordsTest {
    @Test fun weightsFavourWhatIsRareInTheOthers() {
        val weights = Keywords.weights(listOf(listOf("survol", "survol", "texte"), listOf("texte", "memoire"), listOf("texte")))
        assertEquals(3, weights.size)
        assertTrue(weights[0].getValue("survol") > weights[0].getValue("texte"))
        assertTrue(weights[1].getValue("memoire") > weights[1].getValue("texte"))
        assertTrue(weights[2].getValue("texte") > 0f)
    }

    @Test fun weightsOfNothingAreEmpty() {
        assertTrue(Keywords.weights(emptyList()).isEmpty())
        assertEquals(listOf(emptyMap<String, Float>(), mapOf("a" to weightOfOne())), Keywords.weights(listOf(emptyList(), listOf("a"))))
    }

    private fun weightOfOne(): Float = Keywords.weights(listOf(emptyList(), listOf("a")))[1].getValue("a")

    @Test fun termFrequencyIsAShareOfTheText() {
        val weights = Keywords.weights(listOf(listOf("a", "a", "b", "c"), listOf("d")))
        assertEquals(weights[0].getValue("a"), 2 * weights[0].getValue("b"), 0.0001f)
    }

    @Test fun topWordsAppearAsWrittenInTheText() {
        val text =
            "Le survol aide à retenir les idées principales. Le survol couvre tout le document. La récupération active renforce la mémoire. " +
                "Le rappel libre améliore la mémoire durable. Les pré-questions guident la lecture."
        val top = Keywords.top(text, "fr", 3)
        assertEquals(3, top.size)
        assertTrue(top.contains("survol"))
        assertTrue(top.contains("mémoire"))
        assertTrue(top.all { it in text.lowercase() })
        assertTrue(top.none { Words.isStopword(it, "fr") })
    }

    @Test fun topWordsInEnglish() {
        val text = "Skimming helps. Skimming covers the whole document. Memory improves with recall. Recall strengthens memory. Questions guide reading."
        val top = Keywords.top(text, "en", 2)
        assertEquals(2, top.size)
        assertTrue(top.any { it.startsWith("skimming") || it.startsWith("memory") || it.startsWith("recall") })
    }

    @Test fun topOfNothing() {
        assertTrue(Keywords.top("", "fr", 5).isEmpty())
        assertTrue(Keywords.top("   ", "fr", 5).isEmpty())
        assertTrue(Keywords.top("Le survol aide.", "fr", 0).isEmpty())
        assertTrue(Keywords.top("le la les de", "fr", 5).isEmpty())
    }

    @Test fun topNeverReturnsMoreThanAsked() {
        val text = "Alpha bravo charlie delta echo foxtrot golf hotel india juliet kilo lima."
        assertEquals(4, Keywords.top(text, "en", 4).size)
        assertTrue(Keywords.top(text, "en", 100).size <= 12)
    }
}
