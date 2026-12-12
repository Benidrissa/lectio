package io.github.benidrissa.lectio.data

import io.github.benidrissa.lectio.model.DocumentKeySentences
import io.github.benidrissa.lectio.model.KeyPick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Two devices' choices of an AI for the same document, made one: nothing paid for is lost, and both end with the same. */
class KeySentenceMergeTest {
    private fun pick(vararg sentences: Int, text: Int = 1, model: String = "claude-haiku-5-5") = KeyPick(sentences.toList(), text, model)

    @Test
    fun whatEachDeviceAskedAboutIsKeptByBoth() {
        val phone = DocumentKeySentences(picks = mapOf(1 to pick(0), 2 to pick(1, 3)), spentUsd = 0.04, acceptedUsd = 0.02, requests = 3)
        val tablet = DocumentKeySentences(picks = mapOf(2 to pick(1, 3), 7 to pick(2)), spentUsd = 0.01, requests = 1)

        val onPhone = merged(phone, tablet)
        val onTablet = merged(tablet, phone)

        assertEquals(onPhone, onTablet)
        assertEquals(setOf(1, 2, 7), onPhone.picks.keys)
        // The larger of the two figures: what both devices paid at the very same time is counted once, as an estimate.
        assertEquals(0.04, onPhone.spentUsd, 1e-9)
        assertEquals(0.02, onPhone.acceptedUsd, 1e-9)
        assertEquals(3, onPhone.requests)
        // Each had something the other lacked.
        assertTrue(phone.isAheadOf(tablet))
        assertTrue(tablet.isAheadOf(phone))
        // Once made one, neither has anything more to say: nothing is sent again.
        assertFalse(onPhone.isAheadOf(onTablet))
        assertEquals(onPhone, merged(onPhone, onTablet))
    }

    @Test
    fun twoAnswersForTheSameParagraphBecomeTheSameOneOnBothDevices() {
        val phone = DocumentKeySentences(picks = mapOf(4 to pick(0, 2, model = "claude-opus-5-5")))
        val tablet = DocumentKeySentences(picks = mapOf(4 to pick(1, model = "claude-haiku-5-5")))

        assertEquals(merged(phone, tablet), merged(tablet, phone))
        assertEquals(1, merged(phone, tablet).picks.size)
    }

    @Test
    fun anAnswerIsKeptRatherThanTheTraceOfARequestThatGaveNone() {
        val asked = DocumentKeySentences(picks = mapOf(4 to KeyPick(emptyList(), 1, "claude-haiku-5-5")))
        val answered = DocumentKeySentences(picks = mapOf(4 to pick(2)))

        assertEquals(pick(2), merged(asked, answered).picks[4])
        assertEquals(pick(2), merged(answered, asked).picks[4])
    }

    @Test
    fun choicesErasedOnOneDeviceDoNotComeBackFromTheOther() {
        // The phone erased everything, then asked about one paragraph again.
        val phone = DocumentKeySentences(picks = mapOf(9 to pick(0)), spentUsd = 0.05, requests = 4, erased = 1)
        val tablet = DocumentKeySentences(picks = mapOf(1 to pick(0), 2 to pick(1)), spentUsd = 0.04, requests = 3)

        val onTablet = merged(tablet, phone)

        assertEquals(mapOf(9 to pick(0)), onTablet.picks)
        assertEquals(1, onTablet.erased)
        assertEquals(onTablet, merged(phone, tablet))
        // What they cost is not forgotten with them.
        assertEquals(0.05, onTablet.spentUsd, 1e-9)
        assertTrue(phone.isAheadOf(tablet))
        assertFalse(merged(phone, tablet).isAheadOf(phone))
    }

    @Test
    fun bothErasedAndBothAskedAgain() {
        val phone = DocumentKeySentences(picks = mapOf(1 to pick(0)), erased = 2)
        val tablet = DocumentKeySentences(picks = mapOf(2 to pick(1)), erased = 2)

        assertEquals(setOf(1, 2), merged(phone, tablet).picks.keys)
        assertEquals(2, merged(phone, tablet).erased)
    }

    @Test
    fun nothingAgainstNothingIsNothing() {
        val nothing = DocumentKeySentences()
        assertEquals(nothing, merged(nothing, nothing))
        assertFalse(nothing.isAheadOf(nothing))
        val some = DocumentKeySentences(picks = mapOf(1 to pick(0)))
        assertEquals(some, merged(nothing, some))
        assertFalse(merged(nothing, some).isAheadOf(some))
    }

    @Test
    fun whatAFolderClaimsIsBroughtBackToWhatMakesSense() {
        val claimed = DocumentKeySentences(picks = mapOf(-3 to pick(0), 2 to pick(1)), spentUsd = Double.NaN, acceptedUsd = -4.0, requests = -1, erased = -5)

        val believed = claimed.sensible()

        assertEquals(setOf(2), believed.picks.keys)
        assertEquals(0.0, believed.spentUsd, 0.0)
        assertEquals(0.0, believed.acceptedUsd, 0.0)
        assertEquals(0, believed.requests)
        assertEquals(0, believed.erased)
    }
}
