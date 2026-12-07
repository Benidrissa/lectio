package io.github.benidrissa.lectio.text

import org.junit.Assert.assertEquals
import org.junit.Test

class LangTest {
    @Test fun frenchParagraphFromTheDesign() {
        val text =
            "Le choix revient à l'utilisateur. L'application suggère une méthode et explique pourquoi, mais l'utilisateur peut toujours changer. " +
                "Hors ligne d'abord : la lecture, la voix et l'IA fonctionnent sans connexion dès que les modèles sont téléchargés."
        assertEquals("fr", Lang.detect(text))
    }

    @Test fun englishParagraph() {
        val text =
            "Reading and listening give a broadly equivalent comprehension. The difference between the two is not reliable, and reading " +
                "keeps an advantage when the reader goes at their own pace."
        assertEquals("en", Lang.detect(text))
    }

    @Test fun shortFrenchAndEnglishSentences() {
        assertEquals("fr", Lang.detect("Le chat dort sur le canapé."))
        assertEquals("en", Lang.detect("The cat sleeps on the sofa."))
        assertEquals("fr", Lang.detect("Cet article scientifique fait 9 000 mots et vous avez 15 minutes."))
    }

    @Test fun unsureTextsAreUndetermined() {
        assertEquals("und", Lang.detect(""))
        assertEquals("und", Lang.detect("Bonjour"))
        assertEquals("und", Lang.detect("Lectio 12 34 56 78 90 ab cd ef gh"))
        assertEquals("und", Lang.detect("1 2 3 4 5 6 7 8 9 10 11 12"))
    }

    @Test fun otherLanguagesAreNotTakenForFrenchOrEnglish() {
        assertEquals("es", Lang.detect("El gato duerme en el sofá y los niños juegan en el jardín con sus amigos."))
        assertEquals("de", Lang.detect("Der Hund schläft auf dem Sofa und die Kinder spielen mit ihren Freunden im Garten."))
        assertEquals("it", Lang.detect("Il gatto dorme sul divano e i bambini giocano con i loro amici nel giardino."))
        assertEquals("pt", Lang.detect("O gato dorme no sofá e as crianças brincam com os seus amigos no jardim."))
    }

    @Test fun aFrenchTextWithAnEnglishQuoteStaysFrench() {
        val text =
            "Les auteurs concluent que « reading is not the same as listening » dans la plupart des cas, et que les résultats sont " +
                "valables pour les textes informatifs mais pas pour les récits que nous avons étudiés."
        assertEquals("fr", Lang.detect(text))
    }

    @Test fun aBookWithLegalNoticesInEnglishIsReadFromTheWholeText() {
        val notice = "This work is licensed under the terms of the license. All rights are reserved by the publisher and the authors of the book. "
        val body = "Le texte du livre est écrit en français et il parle de la lecture et de la mémoire dans les écoles de la ville. "
        val text = notice.repeat(3) + body.repeat(2000)
        assertEquals("fr", Lang.detect(text))
    }

    @Test fun accentsBreakTiesBetweenCloseLanguages() {
        assertEquals("fr", Lang.detect("Il était une fois une très petite maison où vivait une femme âgée."))
    }
}
