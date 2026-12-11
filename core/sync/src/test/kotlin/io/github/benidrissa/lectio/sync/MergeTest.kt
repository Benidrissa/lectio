package io.github.benidrissa.lectio.sync

import io.github.benidrissa.lectio.data.sync.DocumentState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.BitSet

class MergeTest {
    private fun json(text: String): JsonObject = SyncJson.parseToJsonElement(text).jsonObject

    private fun seen(vararg blocks: Int): String = Base64.getEncoder().encodeToString(BitSet().apply { blocks.forEach { set(it) } }.toByteArray())

    private fun blocksOf(seen: String): Set<Int> = BitSet.valueOf(Base64.getDecoder().decode(seen)).stream().toArray().toSet()

    // ---- JSON ----------------------------------------------------------------------------------------------------------------

    @Test
    fun whatOnlyOneSideChangedIsKeptWhoeverItWas() {
        val base = json("""{"theme":"SYSTEM","wordsPerMinute":230,"reader":{"fontScale":1.0,"paged":false}}""")
        val local = json("""{"theme":"DARK","wordsPerMinute":230,"reader":{"fontScale":1.0,"paged":false}}""")
        val remote = json("""{"theme":"SYSTEM","wordsPerMinute":300,"reader":{"fontScale":1.5,"paged":false}}""")
        val merged = Merge.json(base, local, remote, Prefer.LOCAL)
        assertEquals(json("""{"theme":"DARK","wordsPerMinute":300,"reader":{"fontScale":1.5,"paged":false}}"""), merged)
    }

    @Test
    fun whenBothChangedTheSameThingThePreferredSideWins() {
        val base = json("""{"theme":"SYSTEM"}""")
        val local = json("""{"theme":"DARK"}""")
        val remote = json("""{"theme":"SEPIA"}""")
        assertEquals(json("""{"theme":"DARK"}"""), Merge.json(base, local, remote, Prefer.LOCAL))
        assertEquals(json("""{"theme":"SEPIA"}"""), Merge.json(base, local, remote, Prefer.REMOTE))
    }

    @Test
    fun aKeyRemovedOnOneSideIsRemovedUnlessTheOtherChangedIt() {
        val base = json("""{"a":{"spoken":"x"},"b":{"spoken":"y"},"c":{"spoken":"z"}}""")
        val local = json("""{"b":{"spoken":"y"},"c":{"spoken":"z"}}""") // removed a
        val remote = json("""{"a":{"spoken":"x"},"b":{"spoken":"Y"}}""") // changed b, removed c
        assertEquals(json("""{"b":{"spoken":"Y"}}"""), Merge.json(base, local, remote, Prefer.LOCAL))

        // Removed here, changed there: the two disagree, and the preferred side decides.
        val changedThere = json("""{"a":{"spoken":"X"},"b":{"spoken":"y"},"c":{"spoken":"z"}}""")
        assertFalse("a" in Merge.json(base, local, changedThere, Prefer.LOCAL))
        assertTrue("a" in Merge.json(base, local, changedThere, Prefer.REMOTE))
    }

    @Test
    fun keysAddedOnEachSideAreAllKept() {
        val base = json("""{}""")
        val local = json("""{"fr|IRM":{"spoken":"i-r-m"}}""")
        val remote = json("""{"|Dunlosky":{"spoken":"Dun-los-ki"}}""")
        assertEquals(setOf("fr|IRM", "|Dunlosky"), Merge.json(base, local, remote, Prefer.REMOTE).keys)
    }

    @Test
    fun aListIsOneValueAndIsNeverMergedInside() {
        val base = json("""{"hints":["a"]}""")
        val local = json("""{"hints":["a","b"]}""")
        val remote = json("""{"hints":["a","c"]}""")
        assertEquals(json("""{"hints":["a","b"]}"""), Merge.json(base, local, remote, Prefer.LOCAL))
    }

    @Test
    fun aNullAndAMissingKeyAreTheSame() {
        val base = json("""{"a":1}""")
        val local = json("""{"a":1,"b":null}""")
        val remote = json("""{"a":1}""")
        assertEquals(json("""{"a":1}"""), Merge.json(base, local, remote, Prefer.LOCAL))
    }

    // ---- What a newer version wrote, on a device that was not updated yet -----------------------------------------------------

    @Test
    fun aValueThisVersionCannotHoldIsNotTakenForAChangeMadeHere() {
        // Agreed with the folder: a theme and a setting that only a newer version knows. This device read the theme as its default.
        val agreed = json("""{"theme":"THEME_OF_TOMORROW","settingOfTomorrow":{"x":1},"reader":{"fontScale":1.0,"marginOfTomorrow":3},"wordsPerMinute":230}""")
        val then = json("""{"theme":"SYSTEM","reader":{"fontScale":1.0},"wordsPerMinute":230}""")

        // Nothing changed here since: what this device has to say is exactly what was agreed.
        assertEquals(agreed, Merge.withLocalChanges(agreed, then, now = then))

        // The person changes one setting here: it alone is said, and what the newer version wrote is carried along at every level.
        val now = json("""{"theme":"SYSTEM","reader":{"fontScale":1.5},"wordsPerMinute":230}""")
        assertEquals(
            json("""{"theme":"THEME_OF_TOMORROW","settingOfTomorrow":{"x":1},"reader":{"fontScale":1.5,"marginOfTomorrow":3},"wordsPerMinute":230}"""),
            Merge.withLocalChanges(agreed, then, now),
        )

        // The person changes the very setting this version could not show: their choice is a change, and is said.
        val chosen = json("""{"theme":"DARK","reader":{"fontScale":1.0},"wordsPerMinute":230}""")
        assertEquals("\"DARK\"", Merge.withLocalChanges(agreed, then, chosen).getValue("theme").toString())
    }

    @Test
    fun anEntryRemovedHereIsRemovedFromWhatIsSaidAndOneAddedHereIsAdded() {
        val agreed = json("""{"fr|IRM":{"spoken":"i-r-m"},"|Dunlosky":{"spoken":"Dun-los-ki"}}""")
        val now = json("""{"|Dunlosky":{"spoken":"Dun-los-ki"},"fr|Piper":{"spoken":"païpeur"}}""")
        assertEquals(now, Merge.withLocalChanges(agreed, then = agreed, now = now))
    }

    // ---- The state of a document ----------------------------------------------------------------------------------------------

    @Test
    fun theBlocksSeenOnBothDevicesAreAddedTogether() {
        val local = DocumentState(title = "T", seen = seen(0, 1, 2))
        val remote = DocumentState(title = "T", seen = seen(2, 7))
        assertEquals(setOf(0, 1, 2, 7), blocksOf(Merge.states(null, local, remote).seen))
    }

    @Test
    fun thePositionIsTheOneThatWasMovedLast() {
        val local = DocumentState(title = "T", lastOpenedAt = 2_000, lastBlock = 40)
        val remote = DocumentState(title = "T", lastOpenedAt = 3_000, lastBlock = 12)
        val merged = Merge.states(null, local, remote)
        // Not the furthest: the person may have gone back on purpose.
        assertEquals(12, merged.lastBlock)
        assertEquals(3_000L, merged.lastOpenedAt)

        val neverOpenedThere = remote.copy(lastOpenedAt = null, lastBlock = 0)
        assertEquals(40, Merge.states(null, local, neverOpenedThere).lastBlock)
    }

    @Test
    fun openingABookWithoutMovingInItDoesNotBringTheOldPositionBack() {
        // Both devices agreed on block 3. The phone then read to block 50. The tablet, which had not synchronised yet, was opened
        // on the book afterwards and closed again: a later date, and the old position.
        val base = DocumentState(title = "T", lastOpenedAt = 1_000, lastBlock = 3)
        val phone = base.copy(lastOpenedAt = 5_000, lastBlock = 50)
        val tablet = base.copy(lastOpenedAt = 9_000, lastBlock = 3)
        for (merged in listOf(Merge.states(base, tablet, phone), Merge.states(base, phone, tablet))) {
            assertEquals(50, merged.lastBlock)
            // The book was last opened at the later of the two times.
            assertEquals(9_000L, merged.lastOpenedAt)
        }

        // Going back on purpose is a move like another: it is kept, on the device that knew the further position.
        val back = base.copy(lastOpenedAt = 9_000, lastBlock = 1)
        assertEquals(1, Merge.states(base, back, base.copy(lastOpenedAt = 5_000)).lastBlock)
        // Both moved, each without knowing of the other: the one that read last.
        assertEquals(8, Merge.states(base, base.copy(lastOpenedAt = 9_000, lastBlock = 8), phone).lastBlock)
    }

    @Test
    fun aPositionCarriedByADeviceThatOnlyOpenedTheBookDoesNotBeatALaterMoveOnAThirdDevice() {
        // Three devices agreed on block 3. A moves to 50 at 10:00. B, which was behind, takes 50 and is opened at 12:00 without
        // moving: what it writes says "opened at 12:00, position moved at 10:00".
        val base = DocumentState(title = "T", lastOpenedAt = 1_000, lastBlock = 3, positionAt = 1_000)
        val fromA = base.copy(lastOpenedAt = 10_000, lastBlock = 50, positionAt = 10_000)
        val onB = base.copy(lastOpenedAt = 12_000)
        val fromB = Merge.states(base, onB, fromA)
        assertEquals(50, fromB.lastBlock)
        assertEquals(12_000L, fromB.lastOpenedAt)
        assertEquals(10_000L, fromB.positionAt)

        // C was offline and really moved to block 10 at 11:00, after A and before B's opening. Its move is the later one.
        val onC = base.copy(lastOpenedAt = 11_000, lastBlock = 10, positionAt = 11_000)
        for (merged in listOf(Merge.states(base, onC, fromB), Merge.states(base, fromB, onC))) {
            assertEquals(10, merged.lastBlock)
            assertEquals(11_000L, merged.positionAt)
            assertEquals(12_000L, merged.lastOpenedAt)
        }
    }

    @Test
    fun aStateThatDoesNotSayWhenItsPositionMovedIsTakenAtTheDateItWasOpened() {
        val base = DocumentState(title = "T", lastOpenedAt = 1_000, lastBlock = 3)
        val one = base.copy(lastOpenedAt = 5_000, lastBlock = 20)
        val other = base.copy(lastOpenedAt = 9_000, lastBlock = 30, positionAt = 4_000)
        // Both moved: 20 at 5 000 (as far as it says), 30 at 4 000.
        assertEquals(20, Merge.states(base, one, other).lastBlock)
        assertEquals(20, Merge.states(base, other, one).lastBlock)
        // On the same block, the position is as old as the first that reached it.
        assertEquals(4_000L, Merge.states(base, one.copy(lastBlock = 30), other).positionAt)
    }

    @Test
    fun aTitleChangedOnOneDeviceAndAPositionMovedOnTheOtherAreBothKept() {
        val base = DocumentState(title = "Ancien titre", lastOpenedAt = 1_000, lastBlock = 3)
        val local = base.copy(title = "Nouveau titre")
        val remote = base.copy(lastOpenedAt = 5_000, lastBlock = 9, finishedAt = 5_000)
        val merged = Merge.states(base, local, remote)
        assertEquals("Nouveau titre", merged.title)
        assertEquals(9, merged.lastBlock)
        assertEquals(5_000L, merged.finishedAt)
    }

    @Test
    fun whenBothRenamedTheDeviceThatReadLastDecides() {
        val base = DocumentState(title = "Titre", lastOpenedAt = 1_000)
        val local = base.copy(title = "Ici", lastOpenedAt = 2_000)
        val remote = base.copy(title = "Là-bas", lastOpenedAt = 9_000)
        assertEquals("Là-bas", Merge.states(base, local, remote).title)
        assertEquals("Ici", Merge.states(base, local.copy(lastOpenedAt = 10_000), remote).title)
    }

    @Test
    fun markingADocumentUnfinishedOnOneDeviceUnmarksItOnTheOther() {
        val base = DocumentState(title = "T", finishedAt = 4_000)
        val local = base.copy(finishedAt = null)
        assertEquals(null, Merge.states(base, local, base).finishedAt)
        assertEquals(null, Merge.states(base, base, local).finishedAt)
    }

    @Test
    fun mergingIsTheSameWhicheverDeviceDoesIt() {
        val base = DocumentState(title = "Titre", language = "fr", lastOpenedAt = 1_000, lastBlock = 1, seen = seen(0, 1))
        val phone = base.copy(title = "Titre corrigé", lastOpenedAt = 6_000, lastBlock = 20, seen = seen(0, 1, 2, 3))
        val tablet = base.copy(language = "en", docTypeOverride = "NARRATIVE", lastOpenedAt = 4_000, lastBlock = 8, seen = seen(0, 1, 9))
        assertEquals(Merge.states(base, phone, tablet), Merge.states(base, tablet, phone))
    }

    @Test
    fun whenNeitherDeviceReadLaterBothStillChooseTheSame() {
        // Two devices rename a book that was never opened: nothing says which was last. Each must not keep its own for ever.
        val base = DocumentState(title = "Titre")
        val phone = base.copy(title = "Titre du téléphone")
        val tablet = base.copy(title = "Titre de la tablette", language = "en")
        val onPhone = Merge.states(base, phone, tablet)
        val onTablet = Merge.states(base, tablet, phone)
        assertEquals(onPhone, onTablet)
        // What only one of them changed is kept whatever the tie decides.
        assertEquals("en", onPhone.language)

        // The same with a position moved in the same millisecond on both.
        val a = base.copy(title = "A", lastOpenedAt = 5_000, lastBlock = 3)
        val b = base.copy(title = "B", lastOpenedAt = 5_000, lastBlock = 9)
        assertEquals(Merge.states(base, a, b), Merge.states(base, b, a))
        assertEquals(Merge.states(null, a, b), Merge.states(null, b, a))
    }

    @Test
    fun aSetOfSeenBlocksThatCannotBeReadCountsAsEmpty() {
        assertEquals(setOf(3), blocksOf(DocumentState.unionOfSeen("pas du base64 !", seen(3))))
        assertEquals("", DocumentState.unionOfSeen("", ""))
    }
}
