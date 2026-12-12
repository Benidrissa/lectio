package io.github.benidrissa.lectio.engagement

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.feed.Contest
import io.github.benidrissa.lectio.feed.service.FeedServiceImpl
import io.github.benidrissa.lectio.feed.service.FluxPortable
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.DailyGoal
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.SurprisePolicy
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.model.WorkMerge
import io.github.benidrissa.lectio.testing.FakeFeedSources
import io.github.benidrissa.lectio.testing.FakeReviews
import io.github.benidrissa.lectio.testing.FeedSamples
import io.github.benidrissa.lectio.testing.typedAttempt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.time.ZoneOffset

/**
 * What the person did in Flux follows them to their other devices: their answers, month by month, and the game's small state.
 * Two devices that hold the same log show the same board.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class FluxJournalTest {
    @get:Rule val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val opened = ArrayList<LectioEngagement>()

    /** 28 May 2026, as the samples: the month of the first answers, and June four days later. */
    private val now = FeedSamples.NOW
    private val may = "2026-05"
    private val june = "2026-06"

    private fun device(): LectioEngagement = LectioEngagement.createForTest(context).also { opened += it }

    @After
    fun tearDown() {
        opened.forEach { it.close() }
    }

    private fun answer(n: Int, at: Long = now + n * 1_000L, verdict: Verdict = Verdict.RIGHT, points: Int = 5): FeedEvent =
        FeedEvent(
            at = at, day = at / FeedSamples.DAY, documentId = FeedSamples.DOCUMENT_ID, factId = FactId("fact-$n"), itemKey = "fact-$n:CARD:0",
            kind = ItemKind.CARD, variant = 0, freshness = Freshness.DUE, verdict = verdict, evidence = EvidenceClass.RULES,
            engine = AiEngineKind.RULES, confidence = Confidence.SURE, mode = AnswerMode.TYPED, words = 4, hintUsed = false,
            contested = false, points = points, anchorPoints = 1, gapDays = 2f, runId = 1, durationMs = 900, seed = 3,
            coverage = 0.8f, gold = false, textHash = 77,
        )

    /** One part of what [from] keeps is carried to [to], as a synchronisation carries it. */
    private suspend fun carry(from: LectioEngagement, to: LectioEngagement, part: String): WorkMerge {
        val archive = folder.newFolder()
        from.journal.export(part, archive)
        return to.journal.merge(part, archive)
    }

    private suspend fun LectioEngagement.sent(part: String): String {
        val archive = folder.newFolder()
        journal.export(part, archive)
        return archive.listFiles()!!.singleOrNull()?.readText().orEmpty()
    }

    private fun service(device: LectioEngagement, clock: () -> Long = { now }) =
        FeedServiceImpl(device.store, FakeFeedSources(), FakeReviews(), zone = { ZoneOffset.UTC }, surprises = SurprisePolicy { _, _ -> null }, dispatcher = Dispatchers.Unconfined, clock = clock)

    @Test
    fun theAnswersOfAMonthReachTheOtherDeviceInTheOrderTheyWereGiven() = runBlocking {
        val phone = device()
        val tablet = device()
        phone.store.append(answer(1))
        phone.store.append(answer(3))
        // Given on the tablet between the two, before either device knew of the other.
        tablet.store.append(answer(2))

        assertEquals(WorkMerge(took = true, ahead = true), carry(phone, tablet, may))
        assertEquals(WorkMerge(took = true, ahead = false), carry(tablet, phone, may))

        for (device in listOf(phone, tablet)) {
            val log = device.store.all()
            // By the moment of the answer: the ones that arrived got later numbers, and are not later answers for that.
            assertEquals(listOf("fact-1", "fact-2", "fact-3"), log.map { it.factId.value })
            assertEquals(listOf(answer(1), answer(2), answer(3)), log.map { it.copy(id = 0) })
        }
        assertEquals(WorkMerge(), carry(phone, tablet, may))
        assertEquals(WorkMerge(), carry(tablet, phone, may))
        assertEquals(phone.sent(may), tablet.sent(may))
        assertTrue(phone.sent(may).contains("fact-2"))
    }

    @Test
    fun theLogIsCutByMonthAndOnlyTheMonthThatChangedSaysSo() = runBlocking {
        val phone = device()
        assertEquals(listOf("etat"), phone.journal.parts())
        assertEquals("", phone.journal.stamp(may))
        assertEquals("", phone.journal.stamp("etat"))

        phone.store.append(answer(1))
        phone.store.append(answer(2, at = now + 5 * FeedSamples.DAY))
        assertEquals(listOf(may, june, "etat"), phone.journal.parts())
        val mayStamp = phone.journal.stamp(may)
        val juneStamp = phone.journal.stamp(june)
        assertNotEquals("", mayStamp)

        phone.store.append(answer(3, at = now + 6 * FeedSamples.DAY))
        assertEquals(mayStamp, phone.journal.stamp(may))
        assertNotEquals(juneStamp, phone.journal.stamp(june))
        // A month is asked for by its name; what is not one names nothing.
        assertEquals("", phone.journal.stamp("2026-13"))
        assertEquals("", phone.journal.stamp("../etat"))
        assertEquals(WorkMerge(), phone.journal.merge("mai", folder.newFolder()))

        // Each month travels alone, with only its own answers.
        val tablet = device()
        assertEquals(WorkMerge(took = true, ahead = false), carry(phone, tablet, june))
        assertEquals(listOf("fact-2", "fact-3"), tablet.store.all().map { it.factId.value })
    }

    @Test
    fun aContestedAnswerIsContestedOnBothDevicesAndItsCorrectionFollows() = runBlocking {
        val phone = device()
        val tablet = device()
        // The tablet already holds other answers: the same answer does not have the same number on the two devices.
        tablet.store.append(answer(7, at = now - 60_000))
        tablet.store.append(answer(8, at = now - 30_000))
        val id = phone.store.append(answer(1, verdict = Verdict.PARTIAL, points = 2).copy(coverage = 0.6f))
        carry(phone, tablet, may)
        carry(tablet, phone, may)

        // « Ma réponse était juste », on the phone.
        val original = phone.store.all().single { it.id == id }
        assertTrue(Contest.contestable(original))
        phone.store.append(Contest.correction(original, phone.store.all()))
        phone.store.markContested(id)

        assertEquals(WorkMerge(took = true, ahead = false), carry(phone, tablet, may))

        val there = tablet.store.all()
        val same = there.single { it.factId == FactId("fact-1") && !Contest.isCorrection(it) }
        assertTrue(same.contested)
        assertNotEquals(id, same.id)
        // The correcting row names the answer it corrects by the number that answer has on the tablet.
        val correction = there.single { Contest.isCorrection(it) }
        assertEquals(same.id, Contest.originalId(correction))
        assertFalse(Contest.contestable(same))
        assertEquals(phone.store.all().sumOf { it.points }, there.sumOf { it.points })
        assertEquals(WorkMerge(), carry(tablet, phone, may))
        assertEquals(1, phone.store.all().count { Contest.isCorrection(it) })
    }

    @Test
    fun anAnswerContestedOnBothDevicesIsWorthTheSameOnBoth() = runBlocking {
        val phone = device()
        val tablet = device()
        val id = phone.store.append(answer(1, verdict = Verdict.PARTIAL, points = 2).copy(coverage = 0.6f))
        carry(phone, tablet, may)
        // Contested on each before they met again: each writes its correcting row, worth what the contest was worth in its own log.
        val original = phone.store.all().single { it.id == id }
        val onPhone = Contest.correction(original, phone.store.all())
        phone.store.append(onPhone)
        phone.store.markContested(id)
        val same = tablet.store.all().single()
        tablet.store.append(Contest.correction(same, tablet.store.all()).copy(points = onPhone.points + 2))
        tablet.store.markContested(same.id)

        // The tablet's row is worth more: the phone takes its points, and neither writes a second row.
        assertEquals(WorkMerge(took = false, ahead = true), carry(phone, tablet, may))
        assertEquals(WorkMerge(took = true, ahead = false), carry(tablet, phone, may))

        for (device in listOf(phone, tablet)) {
            val correction = device.store.all().single { Contest.isCorrection(it) }
            assertEquals(onPhone.points + 2, correction.points)
            assertEquals(2, device.store.all().size)
        }
        assertEquals(WorkMerge(), carry(phone, tablet, may))
        assertEquals(phone.sent(may), tablet.sent(may))
    }

    @Test
    fun whatAnotherVersionWroteAndThisOneCannotReadGoesBackAsItCame() = runBlocking {
        val tablet = device()
        tablet.store.append(answer(2))
        val archive = folder.newFolder()
        // An answer in a form a later version of the app added, and one dated by a clock that is ahead: this device takes
        // neither, and is not the one to remove them from the folder.
        val ahead = System.currentTimeMillis() + 3 * FeedSamples.DAY
        File(archive, "events.json").writeText(
            """{"v":1,"events":[
                {"at":${now + 7_000},"day":${(now + 7_000) / FeedSamples.DAY},"documentId":"doc","factId":"du-futur","itemKey":"du-futur:HOLOGRAMME:0","kind":"HOLOGRAMME","freshness":"DUE","verdict":"RIGHT","evidence":"RULES","engine":"RULES","mode":"TYPED","points":4,"relief":true},
                {"at":$ahead,"day":${ahead / FeedSamples.DAY},"documentId":"doc","factId":"en-avance","itemKey":"en-avance:CARD:0","kind":"CARD","freshness":"DUE","verdict":"RIGHT","evidence":"RULES","engine":"RULES","mode":"TYPED","points":4},
                "pas un objet"
            ]}""",
        )

        val merged = tablet.journal.merge(may, archive)

        assertEquals(WorkMerge(took = false, ahead = true), merged)
        assertEquals(listOf("fact-2"), tablet.store.all().map { it.factId.value })
        val sent = tablet.sent(may)
        assertTrue(sent.contains("fact-2"))
        // The one of this month goes back whole, with the field this version does not know; the other was not of this month.
        assertTrue(sent.contains("\"kind\":\"HOLOGRAMME\"") && sent.contains("\"relief\":true"))
        assertFalse(sent.contains("en-avance"))
        assertFalse(sent.contains("pas un objet"))
    }

    @Test
    fun anAnswerBelongsToTheMonthOfItsMomentToTheMillisecond() = runBlocking {
        val phone = device()
        val tablet = device()
        val firstOfJune = java.time.YearMonth.of(2026, 6).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        phone.store.append(answer(1, at = firstOfJune - 1))
        phone.store.append(answer(2, at = firstOfJune))
        // A gap a little below zero is one measured against another device's clock: such an answer travels like any other.
        phone.store.append(answer(3, at = firstOfJune + 1).copy(gapDays = -0.0003f))

        assertEquals(listOf(may, june, "etat"), phone.journal.parts())
        assertEquals(WorkMerge(took = true, ahead = false), carry(phone, tablet, may))
        assertEquals(listOf("fact-1"), tablet.store.all().map { it.factId.value })
        assertEquals(WorkMerge(took = true, ahead = false), carry(phone, tablet, june))
        assertEquals(listOf("fact-1", "fact-2", "fact-3"), tablet.store.all().map { it.factId.value })
        assertEquals(-0.0003f, tablet.store.all().last().gapDays)
    }

    @Test
    fun twoDevicesThatPlayedApartShowTheSameBoard() = runBlocking {
        val phone = device()
        val tablet = device()
        val onPhone = service(phone)
        val onTablet = service(tablet) { now + 3_600_000 }
        // Two answers on the phone, one an hour later on the tablet, about another idea.
        onPhone.submit(FeedSamples.item(0), typedAttempt(FeedSamples.fact(0).answer!!), runId = 1, now = now)
        onPhone.submit(FeedSamples.item(1), typedAttempt("Les oiseaux migrateurs traversent le désert chaque printemps"), runId = 1, now = now + 60_000)
        onTablet.submit(FeedSamples.item(2), typedAttempt(FeedSamples.fact(2).answer!!), runId = 1, now = now + 3_600_000)
        assertEquals(listOf(2, 1), listOf(phone, tablet).map { it.store.all().size })

        for (part in listOf(may, "etat")) {
            carry(phone, tablet, part)
            carry(tablet, phone, part)
        }

        // The same log on both, so the same points, the same run of days and the same level for each idea: all are counted from it.
        val later = now + 7_200_000
        val boards = listOf(phone, tablet).map { service(it) { later }.board.first() }
        assertEquals(boards[0], boards[1])
        assertEquals(3, boards[0].validAttemptsToday)
        assertTrue(boards[0].totalPoints > 0)
        assertEquals(phone.store.all().map { it.copy(id = 0) }, tablet.store.all().map { it.copy(id = 0) })
        assertEquals(service(phone) { later }.facts(), service(tablet) { later }.facts())
    }

    @Test
    fun threeDevicesEndWithTheSameLogWhateverTheOrder() = runBlocking {
        /** Three devices that each answered something else, over two months, and each chose something. */
        suspend fun trio(): List<LectioEngagement> {
            val devices = List(3) { device() }
            for ((index, device) in devices.withIndex()) {
                device.store.append(answer(10 + index, at = now + index * 500L))
                device.store.append(answer(20 + index, at = now + 5 * FeedSamples.DAY + index * 500L, verdict = Verdict.WRONG, points = 0))
                val playing = service(device) { now + index * 1_000L }
                playing.nextRun(now + index * 1_000L)
                playing.updatePrefs { it.copy(goal = DailyGoal.entries[index]) }
                playing.flagUseless(FeedSamples.item(index))
            }
            return devices
        }

        suspend fun settle(devices: List<LectioEngagement>, order: List<Pair<Int, Int>>) {
            repeat(3) { for ((from, to) in order) for (part in listOf(may, june, "etat")) carry(devices[from], devices[to], part) }
        }

        val first = trio()
        settle(first, listOf(0 to 1, 1 to 2, 2 to 0))
        val second = trio()
        settle(second, listOf(2 to 1, 1 to 0, 0 to 2, 2 to 0))

        for (part in listOf(may, june, "etat")) {
            val expected = first[0].sent(part)
            assertTrue(expected.isNotEmpty())
            for (device in first + second) assertEquals(expected, device.sent(part))
        }
        for (device in first + second) {
            assertEquals(6, device.store.all().size)
            // The goal chosen last (on the third device) holds, and the three ideas dropped are dropped everywhere.
            assertEquals(DailyGoal.entries[2], service(device).prefs().goal)
            assertEquals(3, FeedSamples.snapshots().count { device.store.kvGet(FluxPortable.USELESS)!!.contains("\"${it.fact.id.value}\"") && it.fact.id.value in listOf("fact-0", "fact-1", "fact-2") })
        }
        for (part in listOf(may, june, "etat")) assertEquals(WorkMerge(), carry(first[0], first[2], part))
    }

    @Test
    fun whatIsNotAnAnswerFollowsToo() = runBlocking {
        val phone = device()
        val tablet = device()
        val onPhone = service(phone)
        // The first run records the day and how much there was to draw from; then the person sets their goal and drops an idea.
        onPhone.nextRun(now)
        onPhone.updatePrefs { it.copy(goal = DailyGoal.STEADY, haptics = false) }
        onPhone.flagUseless(FeedSamples.item(4))
        // On the tablet the person had chosen another goal, earlier, and turned the sounds on there.
        val onTablet = service(tablet) { now - 60_000 }
        onTablet.updatePrefs { it.copy(goal = DailyGoal.SOFT, sound = true) }

        assertEquals(WorkMerge(took = true, ahead = false), carry(phone, tablet, "etat"))

        val there = service(tablet).prefs()
        // The goal chosen last holds; what belongs to the tablet (its sounds, its vibrations) is as it was.
        assertEquals(DailyGoal.STEADY, there.goal)
        assertTrue(there.sound)
        assertTrue(there.haptics)
        assertEquals(onPhone.prefs().firstUseDay, there.firstUseDay)
        assertEquals(phone.store.supply(), tablet.store.supply())
        assertTrue(tablet.store.kvGet(FluxPortable.USELESS)!!.contains(FeedSamples.fact(4).id.value))
        assertEquals(WorkMerge(), carry(tablet, phone, "etat"))
        assertEquals(phone.sent("etat"), tablet.sent("etat"))

        // Reset on the tablet: it holds on the phone too.
        service(tablet) { now + 1_000 }.updatePrefs { it.copy(resetAt = now + 1_000) }
        assertEquals(WorkMerge(took = true, ahead = false), carry(tablet, phone, "etat"))
        assertEquals(now + 1_000, onPhone.prefs().resetAt)
    }

    @Test
    fun theBoardIsToldWhenAnswersArrive() = runBlocking {
        val phone = device()
        val tablet = device()
        phone.store.append(answer(1))
        val before = tablet.store.changes().first()

        carry(phone, tablet, may)
        val after = tablet.store.changes().first()
        carry(phone, tablet, may)

        assertTrue(after > before)
        // Nothing arrived the second time: nothing is counted again.
        assertEquals(after, tablet.store.changes().first())
    }

    @Test
    fun whatAFolderClaimsIsNotBelievedBlindly() = runBlocking {
        val phone = device()
        phone.store.append(answer(1))
        val archive = folder.newFolder()
        fun row(fact: String, at: Long = now + 9_000, more: String = "") =
            """{"at":$at,"day":${at / FeedSamples.DAY},"documentId":"doc","factId":"$fact","itemKey":"$fact:CARD:0","kind":"CARD","freshness":"DUE","verdict":"RIGHT","evidence":"RULES","engine":"RULES","mode":"TYPED","points":4$more}"""
        File(archive, "events.json").writeText(
            """{"v":1,"events":[
                ${row("honnete")},
                ${row("honnete")},
                ${row("d-un-autre-mois", at = now + 40 * FeedSamples.DAY)},
                ${row("de-demain", at = System.currentTimeMillis() + 3 * FeedSamples.DAY)},
                ${row("trop-de-points", more = ""","anchorPoints":900000""")},
                ${row("verdict-inconnu").replace("RIGHT", "GLORIEUX")},
                ${row("")},
                ${row("jour-faux").replace("\"day\":${(now + 9_000) / FeedSamples.DAY}", "\"day\":3")},
                ${row("champ-d-une-version-plus-recente", more = ""","humeur":"bonne"""")},
                {"at":"hier"},
                "pas un objet"
            ]}""",
        )

        val merged = phone.journal.merge(may, archive)

        assertTrue(merged.took)
        assertTrue(merged.ahead)
        assertEquals(setOf("fact-1", "honnete", "champ-d-une-version-plus-recente"), phone.store.all().map { it.factId.value }.toSet())
        assertEquals(3, phone.store.all().size)

        // A file that is not one changes nothing, for the answers or for the state.
        File(archive, "events.json").writeText("pas du JSON")
        assertEquals(WorkMerge(took = false, ahead = true), phone.journal.merge(may, archive))
        File(archive, "state.json").writeText("pas du JSON")
        assertEquals(WorkMerge(), phone.journal.merge("etat", archive))
        assertEquals(3, phone.store.all().size)
    }

    @Test
    fun anAnswerDatedByAWrongClockIsNotSent() = runBlocking {
        val phone = device()
        val tablet = device()
        // Years ahead: it is kept where it was given and goes nowhere, and its month is not even a part to carry.
        val wrong = System.currentTimeMillis() + 800 * FeedSamples.DAY
        phone.store.append(answer(1, at = wrong))
        phone.store.append(answer(2))

        assertEquals(listOf(may, "etat"), phone.journal.parts())
        assertEquals(WorkMerge(took = true, ahead = false), carry(phone, tablet, may))
        assertEquals(listOf("fact-2"), tablet.store.all().map { it.factId.value })
    }
}
