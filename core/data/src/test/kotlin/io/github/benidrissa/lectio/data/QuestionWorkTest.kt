package io.github.benidrissa.lectio.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.DocumentWork
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.QuestionKind
import io.github.benidrissa.lectio.model.WorkMerge
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * The questions a model wrote follow the person to their other devices, so that a section is not paid for twice. What the person
 * answered does not: a question that arrives is a new one there.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class QuestionWorkTest : DataTestBase() {
    private fun LectioData.questions(): DocumentWork = works.single { it.name == "questions" }

    private fun written(documentId: String, text: String, section: Int = 0, block: Int = 1, origin: AiEngineKind = AiEngineKind.CLOUD): Question =
        question(documentId, text, block).copy(section = section, origin = origin, kind = QuestionKind.FACTUAL)

    /** What [from] keeps for its document is carried to [to], as a synchronisation carries it. */
    private suspend fun carry(from: LectioData, fromId: String, to: LectioData, toId: String): WorkMerge {
        val archive = folder.newFolder()
        from.questions().export(fromId, archive)
        return to.questions().merge(toId, archive)
    }

    @Test
    fun theQuestionsOfAModelArriveUnansweredAndThoseOfTheRulesStayWhereTheyAre() = runBlocking {
        val (tablet, _) = anotherPhone("tablet")
        val here = addDocument()
        val there = tablet.documents.add(newDocument())
        clock.now = 5_000
        val stored =
            data.questionStore.insert(
                listOf(
                    written(here.id, "Que montre l'expérience ?", section = 0, block = 2),
                    written(here.id, "Quel est le résultat ?", section = 0, block = 4, origin = AiEngineKind.LOCAL_MODEL),
                    written(here.id, "Complétez la phrase.", section = 0, block = 6, origin = AiEngineKind.RULES),
                ),
            )
        // The person answered one on the phone, and saw its answer.
        data.questionStore.update(stored[0].copy(guess = "une hausse", guessMode = AnswerMode.TYPED, guessedAt = 6_000, revealed = true, guessWasRight = true))

        val merged = carry(data, here.id, tablet, there.id)

        assertEquals(WorkMerge(took = true, ahead = false), merged)
        val arrived = tablet.questionStore.list(there.id)
        assertEquals(listOf("Que montre l'expérience ?", "Quel est le résultat ?"), arrived.map { it.text })
        assertEquals(listOf(AiEngineKind.CLOUD, AiEngineKind.LOCAL_MODEL), arrived.map { it.origin })
        // What the model wrote is there, as it was written.
        val first = arrived[0]
        assertEquals(stored[0].answer, first.answer)
        assertEquals(stored[0].passage, first.passage)
        assertEquals(stored[0].quote, first.quote)
        assertEquals(QuestionKind.FACTUAL, first.kind)
        assertEquals(5_000L, first.createdAt)
        assertEquals(there.id, first.documentId)
        // What the person did with it on the phone is not.
        assertNull(first.guess)
        assertNull(first.guessMode)
        assertNull(first.guessedAt)
        assertFalse(first.revealed)
        assertNull(first.guessWasRight)

        // A second synchronisation has nothing to do, in either direction.
        assertEquals(WorkMerge(), carry(data, here.id, tablet, there.id))
        assertEquals(WorkMerge(), carry(tablet, there.id, data, here.id))
        assertEquals(2, tablet.questionStore.list(there.id).size)
        assertEquals(3, data.questionStore.list(here.id).size)
    }

    @Test
    fun whatEachDeviceHadWrittenEndsOnBoth() = runBlocking {
        val (tablet, _) = anotherPhone("tablet")
        val here = addDocument()
        val there = tablet.documents.add(newDocument())
        data.questionStore.insert(listOf(written(here.id, "Du téléphone ?", section = 0, block = 2)))
        // The same section, asked about on the tablet before it knew of the phone's: both are kept, nothing paid for is dropped.
        tablet.questionStore.insert(listOf(written(there.id, "De la tablette ?", section = 0, block = 3), written(there.id, "Encore une ?", section = 1, block = 5)))

        val onTablet = carry(data, here.id, tablet, there.id)
        assertEquals(WorkMerge(took = true, ahead = true), onTablet)
        val onPhone = carry(tablet, there.id, data, here.id)
        assertEquals(WorkMerge(took = true, ahead = false), onPhone)

        val expected = setOf("Du téléphone ?", "De la tablette ?", "Encore une ?")
        assertEquals(expected, data.questionStore.list(here.id).map { it.text }.toSet())
        assertEquals(expected, tablet.questionStore.list(there.id).map { it.text }.toSet())
        assertEquals(WorkMerge(), carry(data, here.id, tablet, there.id))
    }

    @Test
    fun whatThePersonAnsweredHereIsNotTouchedByWhatArrives() = runBlocking {
        val (tablet, _) = anotherPhone("tablet")
        val here = addDocument()
        val there = tablet.documents.add(newDocument())
        data.questionStore.insert(listOf(written(here.id, "Que montre l'expérience ?", block = 2)))
        carry(data, here.id, tablet, there.id)
        val mine = tablet.questionStore.list(there.id).single()
        tablet.questionStore.update(mine.copy(guess = "ma réponse", guessMode = AnswerMode.TYPED, guessedAt = 9_000, revealed = true))
        data.questionStore.insert(listOf(written(here.id, "Et ensuite ?", block = 4)))

        carry(data, here.id, tablet, there.id)

        val now = tablet.questionStore.list(there.id)
        assertEquals(2, now.size)
        val answered = now.single { it.text == "Que montre l'expérience ?" }
        assertEquals(mine.id, answered.id)
        assertEquals("ma réponse", answered.guess)
        assertTrue(answered.revealed)
    }

    @Test
    fun aQuestionReportedOnOneDeviceIsReportedOnTheOtherAndLosesItsCardThere() = runBlocking {
        val (tablet, _) = anotherPhone("tablet")
        val here = addDocument()
        val there = tablet.documents.add(newDocument())
        val asked = data.questionStore.insert(listOf(written(here.id, "Que montre l'expérience ?", block = 2), written(here.id, "Et ensuite ?", block = 4)))
        carry(data, here.id, tablet, there.id)
        assertEquals(2, tablet.reviews.createForDocument(there.id, clock.now))

        // « Question incorrecte », on the phone.
        data.questionStore.update(asked[0].copy(flagged = true))
        val onTablet = carry(data, here.id, tablet, there.id)

        assertEquals(WorkMerge(took = true, ahead = false), onTablet)
        val reported = tablet.questionStore.list(there.id).single { it.text == "Que montre l'expérience ?" }
        assertTrue(reported.flagged)
        assertEquals(listOf("Et ensuite ?"), tablet.reviews.observeAll().first().map { it.question })
        // No new card is ever made for it.
        assertEquals(0, tablet.reviews.createForDocument(there.id, clock.now))

        // The report is the person's word: a device that has it and meets an archive without it has something to send.
        val (third, _) = anotherPhone("third")
        val elsewhere = third.documents.add(newDocument())
        third.questionStore.insert(listOf(written(elsewhere.id, "Que montre l'expérience ?", block = 2), written(elsewhere.id, "Et ensuite ?", block = 4)))
        assertEquals(WorkMerge(took = false, ahead = true), carry(third, elsewhere.id, tablet, there.id))
        assertTrue(tablet.questionStore.list(there.id).single { it.text == "Que montre l'expérience ?" }.flagged)
    }

    @Test
    fun theStampSaysNothingForNothingAndChangesWithWhatTravels() = runBlocking {
        val doc = addDocument()
        val work = data.questions()
        assertEquals("", work.stamp(doc.id))
        // The questions of the rules do not travel: nothing to say yet.
        data.questionStore.insert(listOf(written(doc.id, "Des règles ?", origin = AiEngineKind.RULES)))
        assertEquals("", work.stamp(doc.id))

        clock.now = 1_000
        val first = data.questionStore.insert(listOf(written(doc.id, "Du modèle ?", block = 2))).single()
        val one = work.stamp(doc.id)
        assertNotEquals("", one)
        assertEquals(one, work.stamp(doc.id))
        // An answer of the person is not something that travels.
        data.questionStore.update(first.copy(guess = "peut-être", guessMode = AnswerMode.TYPED, guessedAt = 2_000))
        assertEquals(one, work.stamp(doc.id))

        clock.now = 3_000
        data.questionStore.insert(listOf(written(doc.id, "Une autre ?", block = 3)))
        val two = work.stamp(doc.id)
        assertNotEquals(one, two)
        data.questionStore.update(first.copy(flagged = true))
        assertNotEquals(two, work.stamp(doc.id))
    }

    @Test
    fun nothingIsWrittenForADocumentThatHasNoQuestionOfAModel() = runBlocking {
        val doc = addDocument()
        data.questionStore.insert(listOf(written(doc.id, "Des règles ?", origin = AiEngineKind.RULES)))
        val archive = folder.newFolder()

        data.questions().export(doc.id, archive)

        assertEquals(emptyList<String>(), archive.list()!!.toList())
    }

    @Test
    fun whatAFolderClaimsIsNotBelievedBlindly() = runBlocking {
        val doc = addDocument(blocks = 10)
        data.questionStore.insert(listOf(written(doc.id, "Déjà là ?", block = 2)))
        val archive = folder.newFolder()
        fun row(text: String, more: String = "", block: Int = 3, kind: String = "FACTUAL", origin: String = "CLOUD", section: Int = 0) =
            """{"section":$section,"kind":"$kind","origin":"$origin","text":"$text","answer":"Une réponse.","block":$block,"start":0,"end":12,"quote":"Une citation","createdAt":7$more}"""
        File(archive, "questions.json").writeText(
            """{"v":1,"questions":[
                ${row("Honnête ?")},
                ${row("Hors du texte ?", block = 400)},
                ${row("D'un genre inconnu ?", kind = "DEVINETTE")},
                ${row("Écrite par les règles ?", origin = "RULES")},
                ${row("Écrite par personne ?", origin = "")},
                ${row("Section négative ?", section = -2)},
                ${row("x".repeat(5_000))},
                ${row("   ")},
                ${row("Honnête ?")},
                ${row("Avec un champ d'une version plus récente ?", more = ""","difficulte":3""")},
                {"section":"zéro","text":12},
                "pas un objet"
            ]}""",
        )

        val merged = data.questions().merge(doc.id, archive)

        assertTrue(merged.took)
        // What this device had and the folder lacks is worth sending.
        assertTrue(merged.ahead)
        assertEquals(
            setOf("Déjà là ?", "Honnête ?", "Avec un champ d'une version plus récente ?"),
            data.questionStore.list(doc.id).map { it.text }.toSet(),
        )

        // A file that is not one, or far too many questions for one section, changes nothing.
        File(archive, "questions.json").writeText("pas du JSON")
        assertEquals(WorkMerge(took = false, ahead = true), data.questions().merge(doc.id, archive))
        val crowd = (1..500).joinToString(",") { row("Question numéro $it ?", section = 3) }
        File(archive, "questions.json").writeText("""{"v":1,"questions":[$crowd]}""")
        data.questions().merge(doc.id, archive)
        assertEquals(60, data.questionStore.list(doc.id).count { it.section == 3 })
    }

    @Test
    fun aReportDoesNotReachAQuestionOfTheRulesThatSaysTheSameWords() = runBlocking {
        val (tablet, _) = anotherPhone("tablet")
        val here = addDocument()
        val there = tablet.documents.add(newDocument())
        // The same words about the same section: written by a model on the phone, by the rules on the tablet.
        val asked = data.questionStore.insert(listOf(written(here.id, "Que montre l'expérience ?", block = 2))).single()
        tablet.questionStore.insert(listOf(written(there.id, "Que montre l'expérience ?", block = 2, origin = AiEngineKind.RULES)))
        assertEquals(1, tablet.reviews.createForDocument(there.id, clock.now))
        data.questionStore.update(asked.copy(flagged = true))

        val merged = carry(data, here.id, tablet, there.id)

        // Nothing was taken: the question is not added a second time, and the one of the rules was not the one reported.
        assertFalse(merged.took)
        val kept = tablet.questionStore.list(there.id).single()
        assertEquals(AiEngineKind.RULES, kept.origin)
        assertFalse(kept.flagged)
        assertEquals(listOf("Que montre l'expérience ?"), tablet.reviews.observeAll().first().map { it.question })
    }

    @Test
    fun whatNoDeviceWouldTakeIsNotSentAndIsNothingToBeAheadWith() = runBlocking {
        val (tablet, _) = anotherPhone("tablet")
        val here = addDocument(blocks = 10)
        val there = tablet.documents.add(newDocument())
        // Rows no device takes from a folder: a passage beyond the end of the text, a text of unreasonable length.
        data.questionStore.insert(
            listOf(
                written(here.id, "Hors du texte ?", block = 400),
                written(here.id, "x".repeat(5_000), block = 2),
                written(here.id, "Honnête ?", block = 3),
            ),
        )
        tablet.questionStore.insert(listOf(written(there.id, "y".repeat(5_000), block = 2)))

        val archive = folder.newFolder()
        data.questions().export(here.id, archive)
        assertFalse(File(archive, "questions.json").readText().contains("Hors du texte"))
        assertFalse(File(archive, "questions.json").readText().contains("xxxxx"))

        // Each device holds a row the other refuses: once the honest one has crossed, neither has anything left to send.
        assertEquals(WorkMerge(took = true, ahead = false), carry(data, here.id, tablet, there.id))
        assertEquals(WorkMerge(), carry(tablet, there.id, data, here.id))
        assertEquals(WorkMerge(), carry(data, here.id, tablet, there.id))
        assertEquals(3, data.questionStore.list(here.id).size)
        assertEquals(setOf("y".repeat(5_000), "Honnête ?"), tablet.questionStore.list(there.id).map { it.text }.toSet())
    }

    @Test
    fun aDocumentThatIsGoneTakesNothing() = runBlocking {
        val (tablet, _) = anotherPhone("tablet")
        val here = addDocument()
        data.questionStore.insert(listOf(written(here.id, "Du téléphone ?", block = 2)))

        assertEquals(WorkMerge(), carry(data, here.id, tablet, "un-document-qui-n-existe-pas"))
        assertEquals("", tablet.questions().stamp("un-document-qui-n-existe-pas"))
    }

    @Test
    fun theLibraryCarriesTheSentencesOfTheSkimModeAndTheQuestions() {
        assertEquals(listOf("keysentences", "questions", "socratic", "socraticpictures"), data.works.map { it.name })
    }
}
