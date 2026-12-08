package io.github.benidrissa.lectio.app

import io.github.benidrissa.lectio.feature.feed.FluxFeederReasons
import io.github.benidrissa.lectio.quiz.QuestionFailureTexts
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The feeder of « Créer des défis » (feature/feed) recognises a document that can never give questions by the exact text of
 * the failure that the question service (core/quiz) reports. Neither module sees the other, so this is where they meet.
 */
class QuestionFailureTextsTest {
    @Test
    fun theFeederMatchesTheTextOfADocumentWithNoText() = assertEquals(QuestionFailureTexts.NO_TEXT, FluxFeederReasons.NO_TEXT)

    @Test
    fun theFeederMatchesTheTextOfAMissingDocument() = assertEquals(QuestionFailureTexts.MISSING_DOCUMENT, FluxFeederReasons.MISSING_DOCUMENT)
}
