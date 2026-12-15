package io.github.benidrissa.lectio.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentWork
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.RecallIdea
import io.github.benidrissa.lectio.model.RecallResult
import io.github.benidrissa.lectio.model.ReviewGrade
import io.github.benidrissa.lectio.model.SessionRating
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
 * What the person did with a document follows them to their other devices: their answers, their review cards and where each is on
 * its calendar, their reviews, their finished sessions and their recalls. Two devices always end with the same thing.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class HistoryWorkTest : DataTestBase() {
    private fun LectioData.past(): DocumentWork = history.single { it.name == "history" }

    /** What [from] keeps for its document is carried to [to], as a synchronisation carries it. */
    private suspend fun carry(from: LectioData, fromId: String, to: LectioData, toId: String): WorkMerge {
        val archive = folder.newFolder()
        from.past().export(fromId, archive)
        return to.past().merge(toId, archive)
    }

    private suspend fun LectioData.sent(documentId: String): String {
        val archive = folder.newFolder()
        past().export(documentId, archive)
        return File(archive, "history.json").takeIf { it.isFile }?.readText().orEmpty()
    }

    @Test
    fun aCardReviewedOnThePhoneIsNotAskedAgainOnTheTablet() = runBlocking {
        val (tablet, _) = anotherPhone("tablet")
        val here = addDocument()
        val there = tablet.documents.add(newDocument())
        // Questions of the built-in rules: nothing was paid for them, and they are the person's history all the same.
        data.questionStore.insert(listOf(question(here.id, "Que montre l'expérience ?", block = 2), question(here.id, "Et ensuite ?", block = 4)))
        assertEquals(2, data.reviews.createForDocument(here.id, clock.now))
        clock.advance(DAY)
        val due = data.reviews.due(clock.now)
        assertEquals(2, due.size)
        data.reviews.review(due.first { it.question == "Que montre l'expérience ?" }.id, ReviewGrade.GOOD, clock.now)

        val merged = carry(data, here.id, tablet, there.id)

        assertEquals(WorkMerge(took = true, ahead = false), merged)
        // The tablet never had these questions: they arrive with their cards.
        assertEquals(listOf("Que montre l'expérience ?", "Et ensuite ?"), tablet.questionStore.list(there.id).map { it.text })
        val cards = tablet.reviews.observeAll().first()
        assertEquals(2, cards.size)
        val reviewed = cards.single { it.question == "Que montre l'expérience ?" }
        val mine = data.reviews.observeAll().first().single { it.question == "Que montre l'expérience ?" }
        assertEquals(1, reviewed.step)
        assertEquals(1, reviewed.reviews)
        assertEquals(clock.now, reviewed.lastReviewedAt)
        assertEquals(mine.dueAt, reviewed.dueAt)
        assertEquals(there.id, reviewed.documentId)
        assertEquals(tablet.questionStore.list(there.id).first().id, reviewed.questionId)
        // Only the card that was not reviewed is due there.
        assertEquals(listOf("Et ensuite ?"), tablet.reviews.due(clock.now).map { it.question })
        // The review itself is in the tablet's figures.
        val figures = tablet.progress.observe().first()
        assertEquals(1, figures.reviewsDone)
        assertEquals(2, figures.cardsTotal)
        // No second card is ever made for a question that came with one.
        assertEquals(0, tablet.reviews.createForDocument(there.id, clock.now))

        // A second synchronisation has nothing to do, in either direction.
        assertEquals(WorkMerge(), carry(tablet, there.id, data, here.id))
        assertEquals(WorkMerge(), carry(data, here.id, tablet, there.id))
        assertEquals(data.sent(here.id), tablet.sent(there.id))
    }

    @Test
    fun ofTwoReviewsOfTheSameCardTheLaterGivesTheCalendarOnBothDevices() = runBlocking {
        val (tablet, _) = anotherPhone("tablet")
        val here = addDocument()
        val there = tablet.documents.add(newDocument())
        data.questionStore.insert(listOf(question(here.id, "Que montre l'expérience ?", block = 2)))
        data.reviews.createForDocument(here.id, clock.now)
        carry(data, here.id, tablet, there.id)
        // Reviewed on both before either heard of the other: well on the phone, then missed on the tablet.
        clock.advance(DAY)
        data.reviews.review(data.reviews.observeAll().first().single().id, ReviewGrade.EASY, clock.now)
        clock.advance(2 * DAY)
        tablet.reviews.review(tablet.reviews.observeAll().first().single().id, ReviewGrade.FORGOT, clock.now)
        val last = clock.now

        // The tablet's review is the later one: it keeps its calendar, and has something to send.
        assertEquals(WorkMerge(took = true, ahead = true), carry(data, here.id, tablet, there.id))
        assertEquals(WorkMerge(took = true, ahead = false), carry(tablet, there.id, data, here.id))

        for (device in listOf(data, tablet)) {
            val card = device.reviews.observeAll().first().single()
            assertEquals(0, card.step)
            assertEquals(last, card.lastReviewedAt)
            assertEquals(last + DAY, card.dueAt)
            assertEquals(1, card.lapses)
            assertEquals(1, card.reviews)
            // Both reviews are in the figures of both devices.
            val figures = device.progress.observe().first()
            assertEquals(2, figures.reviewsDone)
            assertEquals(1, figures.reviewsRemembered)
        }
        assertEquals(WorkMerge(), carry(data, here.id, tablet, there.id))
        assertEquals(WorkMerge(), carry(tablet, there.id, data, here.id))
        assertEquals(data.sent(here.id), tablet.sent(there.id))
    }

    @Test
    fun whatThePersonAnsweredFollowsAndTheLaterGuessStays() = runBlocking {
        val (tablet, _) = anotherPhone("tablet")
        val here = addDocument()
        val there = tablet.documents.add(newDocument())
        val asked = data.questionStore.insert(listOf(question(here.id, "Que montre l'expérience ?", block = 2))).single()
        val same = tablet.questionStore.insert(listOf(question(there.id, "Que montre l'expérience ?", block = 2))).single()
        // A guess on the phone, with the answer shown; a later guess on the tablet, not shown yet.
        data.questionStore.update(asked.copy(guess = "une hausse", guessMode = AnswerMode.TYPED, guessedAt = 1_000, revealed = true, guessWasRight = false))
        tablet.questionStore.update(same.copy(guess = "une baisse", guessMode = AnswerMode.DICTATED, guessedAt = 2_000))

        assertEquals(WorkMerge(took = true, ahead = true), carry(data, here.id, tablet, there.id))
        assertEquals(WorkMerge(took = true, ahead = false), carry(tablet, there.id, data, here.id))

        for ((device, id) in listOf(data to here.id, tablet to there.id)) {
            val question = device.questionStore.list(id).single()
            assertEquals("une baisse", question.guess)
            assertEquals(AnswerMode.DICTATED, question.guessMode)
            assertEquals(2_000L, question.guessedAt)
            // Shown on one device, shown on both. The judgement was about the earlier guess: it went with it.
            assertTrue(question.revealed)
            assertNull(question.guessWasRight)
        }

        // The person judges the guess on the tablet: the phone learns it.
        val now = tablet.questionStore.list(there.id).single()
        tablet.questionStore.update(now.copy(guessWasRight = true))
        assertEquals(WorkMerge(took = true, ahead = false), carry(tablet, there.id, data, here.id))
        assertEquals(true, data.questionStore.list(here.id).single().guessWasRight)
        assertEquals(WorkMerge(), carry(data, here.id, tablet, there.id))
    }

    @Test
    fun aQuestionReportedOnOneDeviceLosesItsCardOnTheOther() = runBlocking {
        val (tablet, _) = anotherPhone("tablet")
        val here = addDocument()
        val there = tablet.documents.add(newDocument())
        val asked = data.questionStore.insert(listOf(question(here.id, "Que montre l'expérience ?", block = 2), question(here.id, "Et ensuite ?", block = 4)))
        data.reviews.createForDocument(here.id, clock.now)
        carry(data, here.id, tablet, there.id)
        assertEquals(2, tablet.reviews.observeAll().first().size)

        // « Retirer cette question », on the phone: the question is reported, and its card goes.
        data.questionStore.update(asked[0].copy(flagged = true))
        assertEquals(WorkMerge(took = true, ahead = false), carry(data, here.id, tablet, there.id))

        assertTrue(tablet.questionStore.list(there.id).single { it.text == "Que montre l'expérience ?" }.flagged)
        assertEquals(listOf("Et ensuite ?"), tablet.reviews.observeAll().first().map { it.question })
        // The card is gone from the table itself, not merely hidden as the cards of reported questions are.
        assertEquals(listOf("Et ensuite ?"), tablet.database.reviews().all().map { it.question })
        assertEquals(0, tablet.reviews.createForDocument(there.id, clock.now))
        // And a device that still has the card cannot bring it back.
        val (third, _) = anotherPhone("third")
        val elsewhere = third.documents.add(newDocument())
        third.questionStore.insert(listOf(question(elsewhere.id, "Que montre l'expérience ?", block = 2)))
        third.reviews.createForDocument(elsewhere.id, clock.now)
        carry(third, elsewhere.id, tablet, there.id)
        assertEquals(listOf("Et ensuite ?"), tablet.reviews.observeAll().first().map { it.question })
        carry(tablet, there.id, third, elsewhere.id)
        assertEquals(listOf("Et ensuite ?"), third.reviews.observeAll().first().map { it.question })
    }

    @Test
    fun finishedSessionsAndTheirRecallsFollowAndASessionStillOpenStays() = runBlocking {
        val (tablet, _) = anotherPhone("tablet")
        val here = addDocument()
        val there = tablet.documents.add(newDocument())
        val plan = ReadingPlan(prequestions = true, recall = true, spacedReviews = true)
        val session = data.sessions.start(here.id, DocType.SCIENTIFIC_ARTICLE, Goal.RETAIN, 15, plan, "rule-7")
        data.sessions.addActiveSeconds(session.id, 540)
        data.sessions.setQuiz(session.id, 2, 3)
        val ideas = listOf(RecallIdea("Le survol aide à retenir", Passage(2, 0, 24), found = true), RecallIdea("Les détails se perdent", Passage(4, 0, 22), found = false))
        data.recallStore.insert(RecallResult(documentId = here.id, sessionId = session.id, text = "Je me souviens du survol.", mode = AnswerMode.TYPED, ideas = ideas, engine = AiEngineKind.RULES))
        data.sessions.setRecall(session.id, 1, 2)
        data.sessions.rate(session.id, SessionRating.USEFUL)
        clock.advance(600_000)
        data.sessions.finish(session.id)
        // A second one, begun and not finished.
        clock.advance(DAY)
        val open = data.sessions.start(here.id, DocType.SCIENTIFIC_ARTICLE, Goal.UNDERSTAND, 5, ReadingPlan(), null)

        assertEquals(WorkMerge(took = true, ahead = false), carry(data, here.id, tablet, there.id))

        val arrived = tablet.sessions.history().single()
        val mine = data.sessions.get(session.id)!!
        assertEquals(mine.copy(id = arrived.id, documentId = there.id), arrived)
        assertEquals(plan, arrived.plan)
        assertNull(tablet.sessions.unfinished(there.id))
        val recall = tablet.recallStore.observe(there.id).first().single()
        assertEquals("Je me souviens du survol.", recall.text)
        assertEquals(ideas, recall.ideas)
        assertEquals(arrived.id, recall.sessionId)
        // The figures of the tablet are those of the phone, and the recall is counted once, with its session.
        val figures = tablet.progress.observe().first()
        assertEquals(1, figures.sessionsTotal)
        assertEquals(1, figures.sessionsUseful)
        assertEquals(2, figures.quizCorrect)
        assertEquals(3, figures.quizTotal)
        assertEquals(1, figures.recallFound)
        assertEquals(2, figures.recallTotal)
        assertEquals(9, figures.minutesActive)
        assertEquals(WorkMerge(), carry(tablet, there.id, data, here.id))

        // Once finished, the second one follows.
        data.sessions.finish(open.id)
        assertEquals(WorkMerge(took = true, ahead = false), carry(data, here.id, tablet, there.id))
        assertEquals(2, tablet.sessions.history().size)
        assertEquals(WorkMerge(), carry(tablet, there.id, data, here.id))
        assertEquals(data.sent(here.id), tablet.sent(there.id))
    }

    @Test
    fun aRecallThatArrivesBeforeItsSessionIsTiedToItWhenTheSessionComes() = runBlocking {
        val (tablet, _) = anotherPhone("tablet")
        val here = addDocument()
        val there = tablet.documents.add(newDocument())
        val session = data.sessions.start(here.id, DocType.SCIENTIFIC_ARTICLE, Goal.RETAIN, 15, ReadingPlan(recall = true), null)
        val ideas = listOf(RecallIdea("Le survol aide à retenir", Passage(2, 0, 24), found = true), RecallIdea("Les détails se perdent", Passage(4, 0, 22), found = false))
        data.recallStore.insert(RecallResult(documentId = here.id, sessionId = session.id, text = "Je me souviens du survol.", mode = AnswerMode.DICTATED, ideas = ideas, engine = AiEngineKind.CLOUD))

        // The session is still open on the phone: the recall goes alone, and is counted alone on the tablet.
        assertEquals(WorkMerge(took = true, ahead = false), carry(data, here.id, tablet, there.id))
        assertNull(tablet.recallStore.observe(there.id).first().single().sessionId)
        assertEquals(0, tablet.sessions.history().size)
        assertEquals(2, tablet.progress.observe().first().recallTotal)

        data.sessions.setRecall(session.id, 1, 2)
        data.sessions.finish(session.id)
        assertEquals(WorkMerge(took = true, ahead = false), carry(data, here.id, tablet, there.id))

        val arrived = tablet.sessions.history().single()
        assertEquals(arrived.id, tablet.recallStore.observe(there.id).first().single().sessionId)
        // Counted with its session from now on, and not a second time.
        val figures = tablet.progress.observe().first()
        assertEquals(1, figures.recallFound)
        assertEquals(2, figures.recallTotal)
        assertEquals(WorkMerge(), carry(tablet, there.id, data, here.id))
    }

    @Test
    fun theFiguresOfASessionKnownOnBothSidesAreTheFullerOnes() = runBlocking {
        val (tablet, _) = anotherPhone("tablet")
        val here = addDocument()
        val there = tablet.documents.add(newDocument())
        val session = data.sessions.start(here.id, DocType.SCIENTIFIC_ARTICLE, Goal.RETAIN, 15, ReadingPlan(prequestions = true), null)
        data.sessions.addActiveSeconds(session.id, 300)
        data.sessions.finish(session.id)
        carry(data, here.id, tablet, there.id)
        // Rated on the tablet afterwards; the quiz noted on the phone afterwards.
        val arrived = tablet.sessions.history().single()
        tablet.sessions.rate(arrived.id, SessionRating.NOT_USEFUL)
        data.sessions.setQuiz(session.id, 1, 4)

        assertEquals(WorkMerge(took = true, ahead = true), carry(data, here.id, tablet, there.id))
        assertEquals(WorkMerge(took = true, ahead = false), carry(tablet, there.id, data, here.id))

        for (device in listOf(data, tablet)) {
            val known = device.sessions.history().single()
            assertEquals(SessionRating.NOT_USEFUL, known.rating)
            assertEquals(1, known.quizCorrect)
            assertEquals(4, known.quizTotal)
            assertEquals(300, known.activeSeconds)
        }
        assertEquals(WorkMerge(), carry(data, here.id, tablet, there.id))
    }

    @Test
    fun whatEachDeviceDidEndsOnBothWhicheverSynchronisesFirst() = runBlocking {
        /** Two devices that each did something with the same document, without knowing of the other. */
        suspend fun pair(name: String): List<Pair<LectioData, String>> {
            clock.now = 1_700_000_000_000L
            val (phone, _) = anotherPhone("phone-$name")
            val (tablet, _) = anotherPhone("tablet-$name")
            val here = phone.documents.add(newDocument())
            val there = tablet.documents.add(newDocument())
            for ((device, id) in listOf(phone to here.id, tablet to there.id)) {
                device.questionStore.insert(listOf(question(id, "Que montre l'expérience ?", block = 2), question(id, "Et ensuite ?", block = 4)))
                device.reviews.createForDocument(id, clock.now)
            }
            phone.questionStore.insert(listOf(question(here.id, "Seulement sur le téléphone ?", block = 6)))
            clock.advance(DAY)
            phone.reviews.review(phone.reviews.observeAll().first().first { it.question == "Et ensuite ?" }.id, ReviewGrade.GOOD, clock.now)
            val asked = phone.questionStore.list(here.id).first { it.text == "Seulement sur le téléphone ?" }
            phone.questionStore.update(asked.copy(guess = "oui", guessMode = AnswerMode.TYPED, guessedAt = clock.now, revealed = true))
            val read = phone.sessions.start(here.id, DocType.SCIENTIFIC_ARTICLE, Goal.RETAIN, 15, ReadingPlan(), null)
            clock.advance(60_000)
            phone.sessions.finish(read.id)
            clock.advance(DAY)
            tablet.reviews.review(tablet.reviews.observeAll().first().first { it.question == "Et ensuite ?" }.id, ReviewGrade.FORGOT, clock.now)
            tablet.reviews.review(tablet.reviews.observeAll().first().first { it.question == "Que montre l'expérience ?" }.id, ReviewGrade.EASY, clock.now + 1)
            val other = tablet.sessions.start(there.id, DocType.SCIENTIFIC_ARTICLE, Goal.UNDERSTAND, 30, ReadingPlan(recall = true), null)
            tablet.recallStore.insert(RecallResult(documentId = there.id, sessionId = other.id, text = "Sur la tablette.", mode = AnswerMode.TYPED, ideas = emptyList(), engine = AiEngineKind.RULES))
            clock.advance(60_000)
            tablet.sessions.finish(other.id)
            return listOf(phone to here.id, tablet to there.id)
        }

        val (phone, tablet) = pair("a")
        carry(phone.first, phone.second, tablet.first, tablet.second)
        carry(tablet.first, tablet.second, phone.first, phone.second)
        val (phone2, tablet2) = pair("b")
        carry(tablet2.first, tablet2.second, phone2.first, phone2.second)
        carry(phone2.first, phone2.second, tablet2.first, tablet2.second)
        carry(tablet2.first, tablet2.second, phone2.first, phone2.second)

        val expected = phone.first.sent(phone.second)
        assertTrue(expected.contains("Seulement sur le téléphone ?") && expected.contains("Sur la tablette."))
        assertEquals(expected, tablet.first.sent(tablet.second))
        assertEquals(expected, phone2.first.sent(phone2.second))
        assertEquals(expected, tablet2.first.sent(tablet2.second))
        assertEquals(WorkMerge(), carry(phone.first, phone.second, tablet.first, tablet.second))
        assertEquals(WorkMerge(), carry(phone2.first, phone2.second, tablet2.first, tablet2.second))
    }

    @Test
    fun aDateStillToComeIsNotSentAndIsPutRightByTheOtherDevice() = runBlocking {
        val (tablet, _) = anotherPhone("tablet")
        val here = addDocument()
        val there = tablet.documents.add(newDocument())
        data.questionStore.insert(listOf(question(here.id, "Que montre l'expérience ?", block = 2)))
        data.reviews.createForDocument(here.id, clock.now)
        carry(data, here.id, tablet, there.id)
        // The phone's clock was years ahead on the day of a review. Such a date would win over every later review, for ever.
        val wrong = clock.now + 3_000 * DAY
        data.reviews.review(data.reviews.observeAll().first().single().id, ReviewGrade.GOOD, wrong)

        // Neither the card nor the review of that day is sent: the tablet takes nothing, and still holds the card as it was.
        assertFalse(data.sent(here.id).contains("Que montre l'expérience ?"))
        assertEquals(WorkMerge(took = false, ahead = true), carry(data, here.id, tablet, there.id))
        assertNull(tablet.reviews.observeAll().first().single().lastReviewedAt)

        // What the tablet holds puts the phone's card right.
        clock.advance(DAY)
        tablet.reviews.review(tablet.reviews.observeAll().first().single().id, ReviewGrade.GOOD, clock.now)
        assertEquals(WorkMerge(took = true, ahead = false), carry(tablet, there.id, data, here.id))
        val card = data.reviews.observeAll().first().single()
        assertEquals(clock.now, card.lastReviewedAt)
        assertEquals(1, card.step)
        assertEquals(WorkMerge(), carry(data, here.id, tablet, there.id))
    }

    @Test
    fun whatAFolderClaimsIsNotBelievedBlindly() = runBlocking {
        val doc = addDocument(blocks = 10)
        data.questionStore.insert(listOf(question(doc.id, "Déjà là ?", block = 2)))
        data.reviews.createForDocument(doc.id, clock.now)
        val archive = folder.newFolder()
        val now = clock.now
        val later = now + 400 * DAY
        fun answer(text: String, block: Int = 3, more: String = ""","revealed":true""", kind: String = "FACTUAL", origin: String = "RULES", section: Int = 0) =
            """{"section":$section,"kind":"$kind","origin":"$origin","text":"$text","answer":"Une réponse.","block":$block,"start":0,"end":12,"quote":"Une citation","createdAt":7$more}"""
        fun session(start: Long, end: Long, docType: String = "REPORT", plan: String = "{}") =
            """{"startedAt":$start,"endedAt":$end,"docType":"$docType","goal":"RETAIN","minutes":15,"plan":"$plan","activeSeconds":60}"""
        File(archive, "history.json").writeText(
            """{"v":1,
            "questions":[
                ${answer("Honnête ?", more = ""","guess":"oui","guessMode":"TYPED","guessedAt":${now - 5},"card":{"dueAt":${now + DAY},"step":1,"reviews":1,"lastReviewedAt":${now - 5}}""")},
                ${answer("Hors du texte ?", block = 400)},
                ${answer("D'un genre inconnu ?", kind = "DEVINETTE")},
                ${answer("Écrite par personne ?", origin = "")},
                ${answer("Section négative ?", section = -2)},
                ${answer("x".repeat(5_000))},
                ${answer("Dont personne n'a rien fait ?", more = "")},
                ${answer("Répondue demain ?", more = ""","guessedAt":$later""")},
                ${answer("Répondue demain, montrée aujourd'hui ?", more = ""","revealed":true,"guess":"oui","guessMode":"TYPED","guessedAt":$later""")},
                ${answer("Révisée demain ?", more = ""","card":{"dueAt":${now + DAY},"lastReviewedAt":$later}""")},
                ${answer("Due dans dix ans ?", more = ""","card":{"dueAt":${now + 3_650 * DAY}}""")},
                ${answer("À une marche qui n'existe pas ?", more = ""","card":{"dueAt":${now + DAY},"step":900}""")},
                ${answer("Honnête ?", more = ""","flagged":true""")},
                {"section":"zéro","text":12},
                "pas un objet"
            ],
            "reviews":[
                {"at":${now - 5},"grade":"GOOD"},
                {"at":${now - 5},"grade":"GOOD"},
                {"at":${now - 4},"grade":"PARFAIT"},
                {"at":$later,"grade":"GOOD"},
                {"at":-3,"grade":"GOOD"},
                {"grade":7}
            ],
            "sessions":[
                ${session(now - 9_000, now - 8_000)},
                ${session(now - 7_000, now - 7_500)},
                ${session(now - 6_000, now - 5_000, docType = "GRIMOIRE")},
                ${session(now - 4_000, now - 3_000, plan = "pas un plan")},
                ${session(now - 2_000, later)},
                ${session(0, 10)}
            ],
            "recalls":[
                {"createdAt":${now - 100},"text":"Honnête.","mode":"TYPED","engine":"RULES","ideas":[{"text":"Une idée","passage":{"block":2,"start":0,"end":8},"found":true}],"session":${now - 9_000}},
                {"createdAt":${now - 90},"text":"Hors du texte.","mode":"TYPED","engine":"RULES","ideas":[{"text":"Une idée","passage":{"block":400,"start":0,"end":8},"found":true}]},
                {"createdAt":${now - 80},"text":"Mode inconnu.","mode":"CHANTÉ","engine":"RULES","ideas":[]},
                {"createdAt":$later,"text":"Demain.","mode":"TYPED","engine":"RULES","ideas":[]},
                {"createdAt":${now - 70},"text":"Idée sans passage.","mode":"TYPED","engine":"RULES","ideas":[{"text":"Une idée"}]}
            ]}""",
        )

        val merged = data.past().merge(doc.id, archive)

        assertTrue(merged.took)
        // What this device had and the folder lacks is worth sending.
        assertTrue(merged.ahead)
        val questions = data.questionStore.list(doc.id)
        assertEquals(setOf("Déjà là ?", "Honnête ?", "Répondue demain, montrée aujourd'hui ?"), questions.map { it.text }.toSet())
        // Only the part that carries a date still to come is left out: the answer was shown, the guess is not believed.
        val half = questions.single { it.text == "Répondue demain, montrée aujourd'hui ?" }
        assertTrue(half.revealed)
        assertNull(half.guess)
        assertNull(half.guessedAt)
        val honest = questions.single { it.text == "Honnête ?" }
        assertEquals("oui", honest.guess)
        // Said twice in the file: only the first is read, and its report is not.
        assertFalse(honest.flagged)
        val card = data.reviews.observeAll().first().single { it.question == "Honnête ?" }
        assertEquals(1, card.step)
        assertEquals(now - 5, card.lastReviewedAt)
        assertEquals(1, data.progress.observe().first().reviewsDone)
        val session = data.sessions.history().single()
        assertEquals(now - 9_000, session.startedAt)
        assertEquals(DocType.REPORT, session.docType)
        val recall = data.recallStore.observe(doc.id).first().single()
        assertEquals("Honnête.", recall.text)
        assertEquals(session.id, recall.sessionId)

        // A file that is not one changes nothing.
        File(archive, "history.json").writeText("pas du JSON")
        assertEquals(WorkMerge(took = false, ahead = true), data.past().merge(doc.id, archive))
        assertEquals(3, data.questionStore.list(doc.id).size)
    }

    @Test
    fun aGuessDatedByAWrongClockIsNotLostWhenTheOtherDeviceHasNone() = runBlocking {
        val (tablet, _) = anotherPhone("tablet")
        val here = addDocument()
        val there = tablet.documents.add(newDocument())
        val asked = data.questionStore.insert(listOf(question(here.id, "Que montre l'expérience ?", block = 2))).single()
        val same = tablet.questionStore.insert(listOf(question(there.id, "Que montre l'expérience ?", block = 2))).single()
        val wrong = clock.now + 3_000 * DAY
        data.questionStore.update(asked.copy(guess = "une hausse", guessMode = AnswerMode.TYPED, guessedAt = wrong))
        tablet.questionStore.update(same.copy(revealed = true))

        // The tablet only knows that the answer was shown: the phone learns that, and keeps its guess.
        assertEquals(WorkMerge(took = true, ahead = false), carry(tablet, there.id, data, here.id))
        val mine = data.questionStore.list(here.id).single()
        assertEquals("une hausse", mine.guess)
        assertEquals(wrong, mine.guessedAt)
        assertTrue(mine.revealed)
        // The guess is not sent while its date is still to come; the rest is.
        assertTrue(data.sent(here.id).contains("Que montre l'expérience ?"))
        assertFalse(data.sent(here.id).contains("une hausse"))
        assertEquals(WorkMerge(), carry(data, here.id, tablet, there.id))

        // A later guess on the tablet, at a right hour, takes its place on the phone.
        tablet.questionStore.update(tablet.questionStore.list(there.id).single().copy(guess = "une baisse", guessMode = AnswerMode.TYPED, guessedAt = clock.now))
        assertEquals(WorkMerge(took = true, ahead = false), carry(tablet, there.id, data, here.id))
        assertEquals("une baisse", data.questionStore.list(here.id).single().guess)
    }

    @Test
    fun threeDevicesEndWithTheSameThingWhateverTheOrder() = runBlocking {
        /** Three devices that each did something else with the same document. */
        suspend fun trio(name: String): List<Pair<LectioData, String>> {
            clock.now = 1_700_000_000_000L
            val devices = listOf("a", "b", "c").map { anotherPhone("$it-$name").first }
            val ids = devices.map { it.documents.add(newDocument()).id }
            for ((device, id) in devices.zip(ids)) {
                device.questionStore.insert(listOf(question(id, "Que montre l'expérience ?", block = 2), question(id, "Et ensuite ?", block = 4)))
                device.reviews.createForDocument(id, clock.now)
            }
            // Each reviews the same card, a day apart, with another result; each has something only it has.
            for ((index, grade) in listOf(ReviewGrade.GOOD, ReviewGrade.FORGOT, ReviewGrade.EASY).withIndex()) {
                clock.advance(DAY)
                val device = devices[index]
                device.reviews.review(device.reviews.observeAll().first().first { it.question == "Que montre l'expérience ?" }.id, grade, clock.now)
                val asked = device.questionStore.list(ids[index]).first { it.text == "Et ensuite ?" }
                device.questionStore.update(asked.copy(guess = "réponse $index", guessMode = AnswerMode.TYPED, guessedAt = clock.now, revealed = index == 1))
                val session = device.sessions.start(ids[index], DocType.SCIENTIFIC_ARTICLE, Goal.RETAIN, 15, ReadingPlan(), null)
                clock.advance(60_000)
                device.sessions.finish(session.id)
            }
            return devices.zip(ids)
        }

        suspend fun settle(devices: List<Pair<LectioData, String>>, order: List<Pair<Int, Int>>) {
            // The folder is one file that devices complete in turn: each merge here is one of them taking it from another.
            repeat(3) { for ((from, to) in order) carry(devices[from].first, devices[from].second, devices[to].first, devices[to].second) }
        }

        val first = trio("x")
        settle(first, listOf(0 to 1, 1 to 2, 2 to 0))
        val second = trio("y")
        settle(second, listOf(2 to 1, 1 to 0, 0 to 2, 2 to 0))

        val expected = first[0].first.sent(first[0].second)
        assertTrue(expected.contains("réponse 2"))
        for ((device, id) in first + second) assertEquals(expected, device.sent(id))
        for ((device, id) in first + second) {
            // The last review (the third device's) gives the calendar; the three sessions and the three reviews are everywhere.
            val card = device.reviews.observeAll().first().single { it.question == "Que montre l'expérience ?" }
            assertEquals(2, card.step)
            assertEquals(3, device.sessions.history().size)
            assertEquals(3, device.progress.observe().first().reviewsDone)
            assertTrue(device.questionStore.list(id).single { it.text == "Et ensuite ?" }.revealed)
        }
        assertEquals(WorkMerge(), carry(first[0].first, first[0].second, first[2].first, first[2].second))
    }

    @Test
    fun theStampSaysNothingForNothingAndChangesWithWhatThePersonDoes() = runBlocking {
        val doc = addDocument()
        val work = data.past()
        assertEquals("", work.stamp(doc.id))
        // A question nobody touched is not history, and neither is a session that is still open.
        val asked = data.questionStore.insert(listOf(question(doc.id, "Que montre l'expérience ?", block = 2))).single()
        val session = data.sessions.start(doc.id, DocType.SCIENTIFIC_ARTICLE, Goal.RETAIN, 15, ReadingPlan(), null)
        assertEquals("", work.stamp(doc.id))
        assertEquals("", data.sent(doc.id))

        val seen = HashSet<String>()
        suspend fun changed() {
            val stamp = work.stamp(doc.id)
            assertNotEquals("", stamp)
            assertTrue("the stamp did not change: $stamp", seen.add(stamp))
            assertEquals(stamp, work.stamp(doc.id))
        }
        data.questionStore.update(asked.copy(guess = "une hausse", guessMode = AnswerMode.TYPED, guessedAt = 1_000))
        changed()
        data.questionStore.update(data.questionStore.get(asked.id)!!.copy(revealed = true))
        changed()
        data.questionStore.update(data.questionStore.get(asked.id)!!.copy(guessWasRight = false))
        changed()
        data.reviews.createForDocument(doc.id, clock.now)
        changed()
        clock.advance(DAY)
        data.reviews.review(data.reviews.observeAll().first().single().id, ReviewGrade.GOOD, clock.now)
        changed()
        data.sessions.finish(session.id)
        changed()
        data.sessions.rate(session.id, SessionRating.USEFUL)
        changed()
        data.sessions.setQuiz(session.id, 0, 1)
        changed()
        data.recallStore.insert(RecallResult(documentId = doc.id, sessionId = null, text = "Un rappel.", mode = AnswerMode.TYPED, ideas = emptyList(), engine = AiEngineKind.RULES))
        changed()
        data.questionStore.update(data.questionStore.get(asked.id)!!.copy(flagged = true))
        changed()
    }

    @Test
    fun aDocumentThatIsGoneTakesNothing() = runBlocking {
        val (tablet, _) = anotherPhone("tablet")
        val here = addDocument()
        data.questionStore.insert(listOf(question(here.id, "Que montre l'expérience ?", block = 2)))
        data.reviews.createForDocument(here.id, clock.now)

        assertEquals(WorkMerge(), carry(data, here.id, tablet, "un-document-qui-n-existe-pas"))
        assertEquals("", tablet.past().stamp("un-document-qui-n-existe-pas"))
        assertEquals("", tablet.sent("un-document-qui-n-existe-pas"))
    }

    @Test
    fun theLibraryCarriesTheHistoryApartFromWhatAnAiWrote() {
        assertEquals(listOf("history"), data.history.map { it.name })
        assertEquals(listOf("keysentences", "questions", "socratic", "socraticpictures"), data.works.map { it.name })
    }
}
