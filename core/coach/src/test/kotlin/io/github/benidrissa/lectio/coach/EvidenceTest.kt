package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.EvidenceLevel
import io.github.benidrissa.lectio.model.Technique
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EvidenceTest {
    private val coach = LectioCoach()
    private val nnbsp = '\u202F'

    @Test
    fun everyEvidenceCitesReferencesThatExist() {
        val ids = coach.references().map { it.id }.toSet()
        for (technique in Technique.entries) {
            val evidence = coach.evidence(technique)
            assertEquals(technique, evidence.technique)
            assertTrue("$technique has no reference", evidence.references.isNotEmpty())
            for (id in evidence.references) assertTrue("$technique cites unknown $id", id in ids)
            assertEquals("$technique cites a source twice", evidence.references.size, evidence.references.toSet().size)
        }
    }

    @Test
    fun everyReferenceIsCitedBySomeEvidence() {
        val cited = Technique.entries.flatMap { coach.evidence(it).references }.toSet()
        for (reference in coach.references()) assertTrue("${reference.id} is cited nowhere", reference.id in cited)
    }

    @Test
    fun theElevenReferencesOfTheDesignHaveStableIdsAndDoiLinks() {
        val references = coach.references()
        assertEquals(11, references.size)
        assertEquals(11, references.map { it.id }.toSet().size)
        assertEquals(
            listOf("rayner2016", "duggan2009", "sthilaire2024", "pan2023", "pan2021", "pan2025", "myers2024", "bugg2012", "dunlosky2013", "clinton2022", "clinton2023"),
            references.map { it.id },
        )
        val citations = references.associate { it.id to it.citation }
        assertTrue(citations.getValue("duggan2009").startsWith("Duggan, G. B., et Payne, S. J. (2009)."))
        assertTrue(citations.getValue("duggan2009").contains("Journal of Experimental Psychology: Applied, 15(3), 228–242"))
        assertTrue(citations.getValue("sthilaire2024").contains("Psychonomic Bulletin & Review, 31, 411–441"))
        assertTrue(citations.getValue("dunlosky2013").contains("14(1), 4–58"))
        // The links the design gives, exactly.
        val links = references.associate { it.id to it.url }
        assertEquals("https://doi.org/10.1037/a0016995", links["duggan2009"])
        assertEquals("https://doi.org/10.3758/s13423-023-02353-8", links["sthilaire2024"])
        assertEquals("https://doi.org/10.1007/s10648-023-09814-5", links["pan2023"])
        assertEquals("https://doi.org/10.1037/xap0000345", links["pan2021"])
        assertEquals("https://doi.org/10.1037/xap0000487", links["myers2024"])
        assertEquals("https://doi.org/10.1177/1529100612453266", links["dunlosky2013"])
        assertEquals("https://doi.org/10.3102/00346543211060871", links["clinton2022"])
        for (reference in references) {
            assertTrue(reference.citation.length > 40)
            reference.url?.let { assertTrue(it.startsWith("https://doi.org/10.")) }
        }
    }

    @Test
    fun skimIsModerateForTheMainIdeasAndSaysWhatTheExperimentsFound() {
        val e = coach.evidence(Technique.SKIM)
        assertEquals(EvidenceLevel.MODERATE, e.level)
        assertEquals("pour les idées principales", e.scope)
        assertEquals("Ce mode retient l'essentiel, pas les détails.", e.caveat)
        assertTrue(e.summary.contains("Duggan et Payne (2009)"))
        assertTrue(e.summary.contains("pas celle des détails ni les inférences"))
        assertTrue(e.summary.contains("expérience 2"))
        assertTrue(e.summary.contains("la moitié de chaque paragraphe"))
        assertTrue(e.summary.contains("expérience 3A"))
        assertTrue(e.summary.contains("couverture de tout le texte"))
        assertTrue("rayner2016" in e.references)
        assertTrue("duggan2009" in e.references)
    }

    @Test
    fun prequestionsAreHighForTheTargetedInformationWithTheFigures() {
        val e = coach.evidence(Technique.PREQUESTIONS)
        assertEquals(EvidenceLevel.HIGH, e.level)
        assertEquals("pour l'information visée", e.scope)
        assertEquals("Les pré-questions aident surtout à retenir ce sur quoi elles portent.", e.caveat)
        for (figure in listOf("g = 0,54", "g = 0,04", "g = 0,65", "g = 0,22")) assertTrue(figure, e.summary.contains(figure))
        for (name in listOf("St. Hilaire et al. (2024)", "Pan et Sana (2021)", "Myers et al. (2024)", "Bugg et McDaniel (2012)", "Pan et al., 2025")) {
            assertTrue(name, e.summary.contains(name))
        }
        assertTrue(e.summary.contains("un seul texte court"))
        assertEquals(setOf("sthilaire2024", "pan2021", "myers2024", "bugg2012", "pan2025", "pan2023"), e.references.toSet())
    }

    @Test
    fun recallAndSpacedReviewsAreHighAndDistinct() {
        val recall = coach.evidence(Technique.RECALL)
        val spaced = coach.evidence(Technique.SPACED_REVIEW)
        assertEquals(EvidenceLevel.HIGH, recall.level)
        assertEquals(EvidenceLevel.HIGH, spaced.level)
        assertTrue(recall.summary.contains("auto-test"))
        assertTrue(recall.summary.contains("relecture"))
        assertTrue(recall.summary.contains("surlignage"))
        assertTrue(recall.summary.contains("rappel libre"))
        assertTrue(recall.summary.contains("Inventer ses propres questions de révision"))
        assertTrue(spaced.summary.contains("technique à part entière"))
        assertTrue(spaced.caveat.contains("J+1, J+7 et J+30"))
        assertTrue(spaced.caveat.contains("indicatifs"))
        assertTrue("dunlosky2013" in recall.references && "dunlosky2013" in spaced.references)
    }

    @Test
    fun theFullRoutineIsUntestedAsSuch() {
        val e = coach.evidence(Technique.FULL_ROUTINE)
        assertEquals(EvidenceLevel.UNTESTED, e.level)
        assertEquals("Cette combinaison n'a pas été testée telle quelle par la recherche.", e.caveat)
        assertTrue(e.summary.contains("Chaque technique a été étudiée seule"))
        assertTrue(e.summary.contains("s'opposer"))
    }

    @Test
    fun listeningNoteCarriesTheMetaAnalysisFigures() {
        val e = coach.evidence(Technique.LISTENING)
        assertEquals("compréhension globalement équivalente", e.scope)
        assertTrue(e.level == EvidenceLevel.HIGH || e.level == EvidenceLevel.MODERATE)
        assertTrue(e.summary.contains("46 études"))
        assertTrue(e.summary.contains("4${nnbsp}687 participants"))
        for (figure in listOf("g = 0,07", "g = 0,13", "g = 0,36", "g = 0,18")) assertTrue(figure, e.summary.contains(figure))
        assertTrue(e.summary.contains("Clinton-Lisell (2022)"))
        assertTrue(e.summary.contains("Clinton-Lisell, 2023"))
        assertTrue(e.caveat.contains("inférences"))
        assertTrue("clinton2022" in e.references && "clinton2023" in e.references)
    }

    @Test
    fun theLimitsOfTheStudiesAreSaidPlainly() {
        val limits = coach.studyLimits().joinToString(" ").lowercase()
        for (word in listOf("étudiants", "courts", "vulgarisation", "anglais", "laboratoire", "livres entiers", "articles scientifiques complets", "francophones", "téléphone", "indicatifs")) {
            assertTrue(word, limits.contains(word))
        }
        assertTrue(coach.studyLimits().size >= 6)
    }

    @Test
    fun everyTextIsFrenchWithGoodTypography() {
        val texts =
            Technique.entries.flatMap { listOf(coach.evidence(it).scope, coach.evidence(it).summary, coach.evidence(it).caveat) } + coach.studyLimits()
        for (text in texts) {
            assertTrue(text, text.isNotBlank())
            assertFalse(text, text.contains("**"))
            assertNoTypographyMistake(text)
        }
    }

    @Test
    fun noEvidenceIsOverstated() {
        // Only the combination is "untested"; no technique is called proven beyond what its studies say.
        assertEquals(1, Technique.entries.count { coach.evidence(it).level == EvidenceLevel.UNTESTED })
        assertNotNull(coach.evidence(Technique.SKIM).caveat)
        for (technique in Technique.entries) assertTrue(coach.evidence(technique).scope.isNotBlank())
    }
}

/** French typography: a no-break space before `:` `;` `?` `!` `»` and after `«`; never an ordinary space there. */
internal fun assertNoTypographyMistake(text: String) {
    val bad = Regex("""\S [:;?!»]|« """).find(text)
    assertTrue("typography near \"${bad?.value}\" in: $text", bad == null)
}
