package io.github.benidrissa.lectio.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SentencesTest {
    private fun fr(text: String) = Sentences.split(text, "fr")

    private fun en(text: String) = Sentences.split(text, "en")

    @Test fun plainSentencesAreCut() {
        assertEquals(
            listOf("Le survol aide à retenir les idées principales.", "Il ne remplace pas la lecture.", "Pourquoi ?"),
            fr("Le survol aide à retenir les idées principales. Il ne remplace pas la lecture. Pourquoi ?"),
        )
    }

    @Test fun blankTextHasNoSentence() {
        assertTrue(Sentences.starts("", "fr").isEmpty())
        assertTrue(Sentences.starts("  \n\t ", "fr").isEmpty())
        assertTrue(Sentences.split("   ", "en").isEmpty())
    }

    @Test fun designDocumentMetaAnalysisSentenceIsOne() {
        val text =
            "La méta-analyse de St. Hilaire et al. (2024) trouve un effet modéré sur l'information visée par les questions (g = 0,54), " +
                "mais un effet pratiquement nul sur le reste du texte (g = 0,04)."
        assertEquals(1, fr(text).size)
    }

    @Test fun designDocumentExampleExplanationHasThreeSentences() {
        val text =
            "💡 « Cet article scientifique fait 9 000 mots et vous avez 15 minutes. Je vous propose un survol : résumé, figures, conclusion " +
                "et première phrase de chaque paragraphe. Les études montrent que cela aide à retenir les idées principales, mais pas les détails. »"
        val sentences = fr(text)
        assertEquals(3, sentences.size)
        assertTrue(sentences[1].startsWith("Je vous propose"))
        assertTrue(sentences[2].endsWith("détails. »"))
    }

    @Test fun titlesAndNamesDoNotEndSentences() {
        assertEquals(
            listOf("M. Dupont et Mme Curie ont rencontré le Dr Martin.", "Ils ont parlé."),
            fr("M. Dupont et Mme Curie ont rencontré le Dr Martin. Ils ont parlé."),
        )
        assertEquals(1, fr("Le Pr. Durand et Mlle Roux sont d'accord avec MM. Petit et Blanc.").size)
        assertEquals(1, en("Mr. Jones, Mrs. Smith and Prof. Brown met Dr. Green at St. Mary's.").size)
    }

    @Test fun bibliographicAbbreviationsDoNotEndSentences() {
        assertEquals(2, fr("Voir Dupont (2010, p. 12). Voir aussi les pp. 15–18 du vol. 2.").size)
        assertEquals(1, fr("Cf. fig. 3 et tab. 2, chap. 4, éd. Gallimard, n° 5.").size)
        assertEquals(1, en("See Fig. 3, Tab. 2, vol. 4, no. 7 and p. 12 for details.").size)
        assertEquals(1, en("Compare Smith vs. Jones in e.g. the first trial, i.e. the pilot.").size)
    }

    @Test fun etCeteraEndsASentenceOnlyBeforeACapital() {
        assertEquals(2, fr("Il faut du pain, du lait, etc. Ensuite, on part.").size)
        assertEquals(1, fr("Il faut du pain, du lait, etc. et du beurre.").size)
    }

    @Test fun etAlStaysInsideTheCitation() {
        assertEquals(1, en("Smith et al. (2010) found an effect of g = 0.54 on the targeted information.").size)
        assertEquals(2, en("This was shown by Smith et al. The next study did not replicate it.").size)
        assertEquals(1, fr("Pan et al. 2021 ont testé des questions fournies.").size)
    }

    @Test fun initialsStayWithTheName() {
        assertEquals(
            listOf("J. M. Dupont a publié l'article en 2019.", "Il l'a révisé."),
            fr("J. M. Dupont a publié l'article en 2019. Il l'a révisé."),
        )
        assertEquals(1, en("Smith, J. (2010) and Clinton-Lisell, V. (2022) agree.").size)
    }

    @Test fun singleLettersThatAreLabelsCanEndASentence() {
        assertEquals(listOf("Prenez de la vitamine C.", "Elle est utile."), fr("Prenez de la vitamine C. Elle est utile."))
    }

    @Test fun decimalsAndThousandsAreNotBoundaries() {
        assertEquals(2, fr("Le coût est de 3.5 millions. Il passe à 1.000 unités.").size)
        assertEquals(1, fr("L'effet est g = 0,54 pour la pré-question.").size)
        assertEquals(1, en("The value is 3.5 and the total 1,000.50 dollars.").size)
    }

    @Test fun ellipsesEndASentenceOnlyBeforeACapital() {
        assertEquals(listOf("Il hésita… puis il partit.", "Elle resta...", "Mais non."), fr("Il hésita… puis il partit. Elle resta... Mais non."))
        assertEquals(1, fr("Les auteurs écrivent : « le survol […] aide à retenir ».").size)
    }

    @Test fun closingQuotesStayWithTheirSentence() {
        assertEquals(
            listOf("Il a dit : « Je ne sais pas. »", "Elle est sortie."),
            fr("Il a dit : « Je ne sais pas. » Elle est sortie."),
        )
        assertEquals(listOf("\"Stop!\" he shouted.", "Nobody listened."), en("\"Stop!\" he shouted. Nobody listened."))
    }

    @Test fun lowerCaseAfterQuestionMarkInsideAQuoteContinuesTheSentence() {
        assertEquals(1, fr("« Vraiment ? » demanda-t-il.").size)
        assertEquals(1, fr("« Viens ! dit-il. »").size)
        assertEquals(1, en("\"Why?\" she asked quietly.").size)
    }

    @Test fun parenthesesAndBrackets() {
        assertEquals(2, fr("Il est parti (voir le chapitre 3). Elle est restée.").size)
        assertEquals(2, fr("(Il est parti. Elle est restée.)").size)
        val sentences = fr("Le survol est utile [12]. Il est limité [3–5]. Fin.")
        assertEquals(listOf("Le survol est utile [12].", "Il est limité [3–5].", "Fin."), sentences)
        val spaced = Sentences.starts("Le survol est utile. [12] Il est limité.", "fr")
        assertEquals(2, spaced.size)
    }

    @Test fun dialogueDash() {
        assertEquals(listOf("— Tu viens ? demanda-t-il."), fr("— Tu viens ? demanda-t-il."))
        assertEquals(
            listOf("— Tu viens ? demanda-t-il.", "— Oui, répondit-elle."),
            fr("— Tu viens ? demanda-t-il.\n— Oui, répondit-elle."),
        )
    }

    @Test fun enumerationsKeepTheirNumber() {
        val text = "1. First item\n2. Second item\n3. Third item"
        assertEquals(listOf("1. First item", "2. Second item", "3. Third item"), en(text))
        assertEquals(1, fr("a. Première option").size)
        assertEquals(listOf("II. Méthodes", "Nous avons mesuré."), fr("II. Méthodes\n\nNous avons mesuré."))
    }

    @Test fun urlsAndEmailAddressesStayWhole() {
        assertEquals(2, fr("Voir https://example.com/a.b pour plus. Fin.").size)
        assertEquals(listOf("Écrire à jean.dupont@example.com.", "Merci."), fr("Écrire à jean.dupont@example.com. Merci."))
        assertEquals(2, en("Visit www.example.com. Then read the notes.").size)
        assertEquals(1, en("The page www.Example.com/Page.html has it.").size)
    }

    @Test fun sectionNumbers() {
        assertEquals(1, fr("2.1 Méthode").size)
        assertEquals(1, fr("3.2.1. Discussion générale").size)
        assertEquals(2, fr("Voir la section 2.1. Il y a plus.").size)
        assertEquals(listOf("Figure 2. Évolution des taux."), fr("Figure 2. Évolution des taux."))
    }

    @Test fun lineBreaksInsideAParagraphAreNotBoundaries() {
        assertEquals(1, fr("Ceci est une phrase\nsur deux lignes.").size)
        assertEquals(2, fr("Ceci est la première\nphrase. Voici la seconde\nphrase.").size)
        assertEquals(2, fr("Intro sans point\n\nDeuxième bloc").size)
    }

    @Test fun missingSpaceAfterTheStop() {
        assertEquals(listOf("Il part.", "Elle reste."), fr("Il part.Elle reste."))
        assertEquals(1, fr("Le fichier notes.txt et le site monsite.fr existent.").size)
        assertEquals(1, en("Use Node.js or the U.S. version.").size)
    }

    @Test fun wordNumberAbbreviationsOnlyBeforeNumbers() {
        assertEquals(listOf("I said no.", "Then he left."), en("I said no. Then he left."))
        assertEquals(1, en("See No. 5 for details.").size)
    }

    @Test fun offsetsAreAscendingAndPointAtText() {
        val corpus =
            listOf(
                "Le survol aide. Il couvre tout. « Oui ! » dit-il.",
                "  Texte avec espaces au début. Deux phrases.  ",
                "M. Dupont (2010, p. 12) a dit : « Oui. » Puis il est parti... Fin ?",
                "One. Two! Three? Four… Five.\n\nSix\nSeven. 8. Eight.",
                "— Où ? — Ici.\n— Bien.",
            )
        for (text in corpus) {
            val starts = Sentences.starts(text, "fr")
            assertTrue(starts.isNotEmpty())
            assertEquals(text.indexOfFirst { !it.isWhitespace() }, starts[0])
            for (i in starts.indices) {
                assertFalse("whitespace at ${starts[i]} in '$text'", text[starts[i]].isWhitespace())
                if (i > 0) assertTrue(starts[i] > starts[i - 1])
            }
            val pieces = Sentences.split(text, "fr")
            assertEquals(starts.size, pieces.size)
            assertTrue(pieces.all { it.isNotEmpty() })
            assertEquals(text.filter { !it.isWhitespace() }, pieces.joinToString("").filter { !it.isWhitespace() })
        }
    }

    @Test fun trimmedTextStartsAtZero() {
        assertEquals(0, Sentences.starts("Bonjour. Salut.", "fr")[0])
    }

    @Test fun nonLatinScriptsAreSplitOnTheirCapitals() {
        assertEquals(2, Sentences.split("Привет мир. Как дела?", "und").size)
    }

    @Test fun realFrenchParagraphFromTheDesignDocument() {
        val text =
            "La fiche présente Duggan et Payne (2009) comme une preuve solide. En relisant l'étude complète, on trouve un tableau plus nuancé : " +
                "le survol a amélioré la mémoire des idées importantes, mais pas celle des détails secondaires, ni les inférences. Les lecteurs qui " +
                "survolaient avaient aussi tendance à répondre « vrai » plus souvent (biais de réponse). Conditions limitées : environ 32 étudiants " +
                "par expérience, deux textes de vulgarisation d'environ 3 000 mots, en anglais, sur écran, avec un temps imposé correspondant à " +
                "environ 600 mots/minute."
        val sentences = fr(text)
        assertEquals(4, sentences.size)
        assertTrue(sentences[3].startsWith("Conditions limitées"))
    }

    @Test fun realEnglishParagraph() {
        val text =
            "Rayner et al. (2016) reviewed the evidence. They found that speed reading does not work as advertised, e.g. RSVP does not help. " +
                "St. Hilaire et al. (2024), a meta-analysis, report g = 0.54 for targeted information. See Fig. 2."
        val sentences = en(text)
        assertEquals(4, sentences.size)
        assertEquals("See Fig. 2.", sentences[3])
    }

    @Test fun unitsAndScalesCanEndASentence() {
        assertEquals(listOf("La température est de 20 °C.", "Il fait beau."), fr("La température est de 20 °C. Il fait beau."))
        assertEquals(listOf("Elle fond à 300 K.", "Elle bout plus haut."), fr("Elle fond à 300 K. Elle bout plus haut."))
        assertEquals(1, fr("En 2010 J. Dupont a écrit ce livre.").size)
    }

    @Test fun windowsLineEndsCountOnceAndOldMacOnesToo() {
        assertEquals(1, fr("Ceci est une phrase\r\nsur deux lignes.").size)
        assertEquals(2, fr("Intro sans point\r\n\r\nDeuxième bloc").size)
        assertEquals(1, fr("Ceci est une phrase\rsur deux lignes.").size)
        assertEquals(listOf("Un.", "Deux."), fr("Un.\r\nDeux."))
    }
}
