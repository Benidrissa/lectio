package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentPart
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.Technique
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a real document and an odd input revealed after the first version: kept as tests so that they stay fixed. */
class SecondReviewTest {
    private val coach = LectioCoach()

    private fun typeOf(content: DocumentContent, format: DocFormat = DocFormat.PDF): DocType = coach.detectType(content, coach.stats(content), format)

    /** The shape of the French Wikipedia article on speed reading, as the importer produced it: references, a "Méthodes" heading, no abstract. */
    private fun encyclopaediaArticle(): DocumentContent =
        doc {
            h(1, "Lecture rapide")
            p("La lecture rapide est un ensemble de techniques présentées comme une méthode censée accélérer la vitesse de lecture. " + filler(60))
            p("Elle n'est pas validée par l'expérimentation scientifique (Rayner et al., 2016) et elle est considérée comme une pseudoscience [1]. " + filler(50, 2))
            h(2, "Historique")
            h(2, "Principe")
            h(3, "Élargissement du champ visuel")
            h(2, "Évaluations scientifiques")
            h(3, "Suppression de la subvocalisation")
            p("Aucune expérience n'a pu prouver les effets de la suppression de la subvocalisation [2]. " + filler(60, 1))
            p("Selon Carver (1992) et Slowiaczek et Clifton (1980), la subvocalisation aide la compréhension [3][4]. " + filler(40, 4))
            p("Les résultats varient beaucoup (Duggan et Payne, 2009) [5]. " + filler(40, 6))
            h(2, "Méthodes commerciales")
            p("Dans les années 1950, un programme d'entraînement est développé pour éviter la subvocalisation [6]. " + filler(60, 3))
            h(2, "Notes et références")
            ref("1. Frank 1994, p. 40.")
            ref("2. Rayner, Eye movements in reading and information processing. 20 years of research.")
            ref("3. Julien Hernandez, « Enquête : que dit la science sur la lecture rapide ? ».")
            ref("4. Alain Lieury, Psychologie pour l'enseignant, Dunod, 2010.")
            h(2, "Voir aussi")
            h(3, "Bibliographie")
            ref("Maria L. Slowiaczek et Charles Clifton, « Subvocalization and reading for meaning », 1980.")
            h(3, "Liens externes")
        }

    @Test
    fun anEncyclopaediaArticleWithReferencesIsNotAScientificArticle() {
        val content = encyclopaediaArticle()
        val analysis = coach.analyzeType(content, coach.stats(content), DocFormat.WEB)
        assertNotEquals(analysis.clues.joinToString { "${it.type} ${it.points} ${it.reason}" }, DocType.SCIENTIFIC_ARTICLE, analysis.type)
        // The bibliography and the citations are counted for nothing without a research structure.
        assertTrue(analysis.scores.getValue(DocType.SCIENTIFIC_ARTICLE) < TypeDetector.MIN_SCORE)
    }

    @Test
    fun aBibliographyAndCitationsAloneDoNotMakeAnArticle() {
        val content =
            doc {
                h(1, "Une réflexion sur les villes")
                h(2, "Introduction")
                p("On discute ici de plusieurs travaux (Dupont et Martin, 2010) (Durand, 2012) (Petit, 2015) (Roux et al., 2018) (Blanc, 2019). " + filler(80))
                h(2, "Conclusion")
                p(filler(60))
                h(2, "Références")
                ref("Dupont, A., et Martin, B. (2010). Les villes.")
            }
        assertNotEquals(DocType.SCIENTIFIC_ARTICLE, typeOf(content))
    }

    @Test
    fun anArticleWithoutAbstractButWithItsResearchSectionsIsStillAnArticle() {
        val content =
            doc {
                h(1, "Effet du sommeil sur la mémoire")
                h(2, "Introduction")
                p("Les travaux antérieurs (Dupont et Martin, 2010) sont nombreux. " + filler(70))
                h(2, "Méthode")
                p(filler(70, 2))
                h(2, "Résultats")
                p(filler(70, 4))
                h(2, "Discussion")
                p("Ces résultats rejoignent ceux de Durand (2012) et de Petit (2015). " + filler(70, 6))
                h(2, "Références")
                ref("Dupont, A., et Martin, B. (2010). Le sommeil. https://doi.org/10.1037/a0016995")
            }
        assertEquals(DocType.SCIENTIFIC_ARTICLE, typeOf(content))
    }

    @Test
    fun aVeryShortPartIsSaidToBeVeryShort() {
        val textbook = info(DocType.TEXTBOOK, words = 106_000)
        val title = DocumentPart(section = 0, title = "", level = 0, firstBlock = 0, lastBlock = 0, wordCount = 2)
        val s = coach.suggest(textbook, title, Goal.RETAIN, 30, emptyList(), 230)
        assertTrue(s.notes.toString(), s.notes.any { it.contains("très courte") && it.contains("2 mots") })
        val empty = coach.suggest(textbook, title.copy(wordCount = 0), Goal.RETAIN, 30, emptyList(), 230)
        assertTrue(empty.explanation, empty.explanation.contains("dans cette partie"))
        assertFalse(empty.explanation, empty.explanation.contains("importé en entier"))
        // A real chapter is not called short.
        val chapter = title.copy(title = "3. Cell Structure", wordCount = 6_200)
        assertFalse(coach.suggest(textbook, chapter, Goal.RETAIN, 30, emptyList(), 230).notes.any { it.contains("très courte") })
    }

    @Test
    fun aRoutineSaysWhatTheStudiesShowInOneSentence() {
        val textbook = info(DocType.TEXTBOOK, words = 20_000)
        val explanation = coach.suggest(textbook, Goal.RETAIN, 60, emptyList(), 230).explanation
        assertEquals(explanation, 1, Regex("Les études montrent").findAll(explanation).count())
        assertTrue(explanation, explanation.contains("que le survol aide"))
        assertTrue(explanation, explanation.contains("; et que se rappeler"))
        assertTrue(explanation, explanation.contains("beaucoup moins bien établi"))
    }

    @Test
    fun oddNumbersNeverMakeTheSuggestionFail() {
        val textbook = info(DocType.TEXTBOOK, words = 50_000)
        for (minutes in listOf(Int.MIN_VALUE, -5, 0, 1, 1_000_000, Int.MAX_VALUE)) {
            for (wpm in listOf(Int.MIN_VALUE, -1, 0, 1, 230, Int.MAX_VALUE)) {
                for (goal in Goal.entries) {
                    val s = coach.suggest(textbook, goal, minutes, emptyList(), wpm)
                    assertTrue(s.explanation.isNotBlank())
                    assertTrue("${s.estimatedMinutes}", s.estimatedMinutes >= 0)
                    assertTrue(coach.estimateMinutes(textbook, s.plan, wpm) >= 0)
                }
            }
        }
        val empty = DocumentContent(emptyList(), emptyList())
        for (minutes in listOf(Int.MIN_VALUE, -5, 0, 1, Int.MAX_VALUE)) {
            val budget = coach.timeBudget(empty, null, minutes)
            assertEquals(emptyList<Int>(), budget.secondsBySection)
            assertTrue(budget.totalSeconds >= 0)
        }
        val content = doc { h(1, "T"); p(filler(100)); h(1, "U"); p(filler(100)) }
        for (minutes in listOf(Int.MIN_VALUE, -5, 0, 1, Int.MAX_VALUE)) {
            val budget = coach.timeBudget(content, coach.skeleton(content), minutes)
            assertEquals(budget.totalSeconds.toLong(), budget.secondsBySection.sumOf { it.toLong() })
            assertTrue(budget.secondsBySection.all { it >= 0 })
        }
    }

    @Test
    fun aDocumentWithoutSectionsOrWithoutBlocksIsHandled() {
        val bare = DocumentContent(emptyList(), emptyList())
        val stats = coach.stats(bare)
        assertEquals(0, stats.wordCount)
        assertEquals(DocType.UNKNOWN, coach.detectType(bare, stats, DocFormat.TEXT))
        assertTrue(coach.skeleton(bare).levels.isEmpty())
        assertTrue(coach.speech(bare, "fr", skimOnly = false, dictionary = emptyList()).isEmpty())
        assertTrue(coach.speech(bare, "fr", skimOnly = true, dictionary = emptyList()).isEmpty())

        // Blocks with no section list at all: nothing may index into it.
        val blocks =
            listOf(
                Block(0, BlockKind.HEADING, "Titre", listOf(0), level = 1),
                Block(1, BlockKind.PARAGRAPH, "Une phrase. Une autre phrase.", listOf(0, 12)),
                Block(2, BlockKind.FORMULA, "x = 1"),
            )
        val orphan = DocumentContent(blocks, emptyList())
        val orphanStats = coach.stats(orphan)
        assertTrue(orphanStats.wordCount > 0)
        coach.detectType(orphan, orphanStats, DocFormat.TEXT)
        assertEquals(3, coach.skeleton(orphan).levels.size)
        assertEquals(emptyList<Int>(), coach.timeBudget(orphan, coach.skeleton(orphan), 10).secondsBySection)
        val spoken = coach.speech(orphan, "fr", skimOnly = false, dictionary = emptyList())
        assertEquals(listOf("Titre", "Une phrase.", "Une autre phrase.", "Formule, voir l'écran."), spoken.map { it.text })
        coach.speech(orphan, "fr", skimOnly = true, dictionary = emptyList())
    }

    @Test
    fun aBlockWhoseSentenceStartsAreMissingOrOutOfRangeStillSpeaks() {
        val blocks =
            listOf(
                Block(0, BlockKind.PARAGRAPH, "Une phrase sans bornes. Et une seconde phrase.", emptyList()),
                Block(1, BlockKind.PARAGRAPH, "Court.", listOf(0, 40, 90)),
                Block(2, BlockKind.PARAGRAPH, "", emptyList()),
            )
        val content = DocumentContent(blocks, emptyList())
        val spoken = coach.speech(content, "fr", skimOnly = false, dictionary = emptyList())
        assertTrue(spoken.any { it.block == 0 && it.text.startsWith("Une phrase") })
        assertTrue(spoken.any { it.block == 1 })
    }

    @Test
    fun everyTechniqueStillHasItsEvidenceAfterTheTypography() {
        for (technique in Technique.entries) {
            val e = coach.evidence(technique)
            assertTrue(e.summary.isNotBlank() && e.caveat.isNotBlank() && e.scope.isNotBlank())
            assertEquals(technique, e.technique)
        }
        assertTrue(ReadingPlan().isPlainReading)
    }
}

class SpeechRangeTest {
    private val coach = LectioCoach()

    @Test
    fun aRangeSpeaksOnlyItsOwnBlocks() {
        val content =
            doc {
                h(1, "Chapitre un")
                p("Première phrase du premier chapitre. Seconde phrase du premier chapitre.")
                h(1, "Chapitre deux")
                p("Première phrase du second chapitre.")
                h(1, "Chapitre trois")
                p("Première phrase du troisième chapitre.")
            }
        val whole = coach.speech(content, "fr", skimOnly = false, dictionary = emptyList(), fromBlock = 0)
        val middle = coach.speech(content, "fr", skimOnly = false, dictionary = emptyList(), fromBlock = 2, toBlock = 3)
        assertEquals(whole.filter { it.block in 2..3 }, middle)
        assertTrue(middle.isNotEmpty())
        val skim = coach.speech(content, "fr", skimOnly = true, dictionary = emptyList(), fromBlock = 2, toBlock = 3)
        assertTrue(skim.all { it.block in 2..3 })
        assertEquals(coach.speech(content, "fr", false, emptyList()), coach.speech(content, "fr", false, emptyList(), 0, Int.MAX_VALUE))
    }
}

/** The shortcut that skips the toolkit for plain sentences must never change what is said, whatever the sentences hold. */
class SpeechShortcutTest {
    private val coach = LectioCoach()

    private val french =
        listOf(
            "Le groupe observe les variations du système pendant plusieurs semaines.",
            "Dr Martin et Mme Durand sont arrivés vers 12:30, puis M. Petit les a rejoints.",
            "Voir la fig. 3 et le tableau 2, cf. le chapitre suivant.",
            "Le taux passe de 3,5 % à 4 %, soit +0,5 point.",
            "La distance est de 10 km, et la masse de 5 kg.",
            "C'est l'avis de Dupont et al. dans leur rapport (2019).",
            "Il a dit : « Je viens demain ! » Puis il est parti.",
            "Que faire ? Rien, vraiment rien... Peut-être attendre.",
            "Ceci, c'est-à-dire cela, vs celui-là, etc.",
            "Le site www.exemple.org propose un guide ; écrivez à info@exemple.org.",
            "L'adn d'une cellule contient 3 milliards de paires de bases.",
            "Rendez-vous au n° 5 de la rue Victor-Hugo, p. 12 du guide.",
            "Trois sites voisins partagent la même organisation et le même calendrier.",
            "Les volumes annuels restent stables depuis le début de la période étudiée.",
            "Il y a 2 cas : le premier est simple, le second est plus long.",
            "Le prix est de 12 € ; la remise atteint 20 %.",
            "Un responsable relit les fiches avant leur envoi au service central. Fin.",
            "Voir aussi l'annexe A, la section 3.2 et la note 4.",
        )
    private val english =
        listOf(
            "The group observes the variations of the system for several weeks.",
            "Dr. Smith and Mr. Jones arrived at 12:30, e.g. before the others.",
            "See Fig. 3 and Table 2, cf. the next chapter.",
            "The rate went from 3.5% to 4%, i.e. half a point more.",
            "It is the view of Smith et al. in their 2019 report.",
            "He said: \"I will come tomorrow!\" Then he left.",
            "What should we do? Nothing, really... Perhaps wait.",
            "Visit www.example.org or write to info@example.org; they will help.",
            "The distance is 10 km and the mass is 5 kg, vs. 7 kg last year.",
            "Chapter 4, p. 12 explains it, etc.",
        )

    private fun expected(block: Block, language: String): List<String> =
        (0 until block.sentenceStarts.size)
            .map { i -> io.github.benidrissa.lectio.text.SpeechText.spoken(block.text.substring(block.sentenceStarts[i], if (i + 1 < block.sentenceStarts.size) block.sentenceStarts[i + 1] else block.text.length), language, emptyList()) }
            .map { it.trim().replace(Regex("""\s+([.,])"""), "$1") }
            .filter { io.github.benidrissa.lectio.text.SpeechText.isSpeakable(it) }

    private fun check(sentences: List<String>, language: String) {
        // Enough copies in a mix of orders for the coach to batch them together and for the self-check to see many kinds.
        val content =
            doc(language) {
                for (round in 0 until 6) {
                    for (i in sentences.indices) p(sentences[(i * (round + 1) + round) % sentences.size] + " " + sentences[(i + round) % sentences.size])
                    for (s in sentences) p(s)
                }
            }
        val items = coach.speech(content, language, skimOnly = false, dictionary = emptyList(), fromBlock = 0)
        val wanted = content.blocks.flatMap { expected(it, language) }
        assertEquals(wanted, items.map { it.text })
    }

    @Test
    fun frenchSentencesAreSaidAsTheToolkitSaysThem() = check(french, "fr")

    @Test
    fun englishSentencesAreSaidAsTheToolkitSaysThem() = check(english, "en")
}
