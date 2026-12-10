package io.github.benidrissa.lectio.feature.player

import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.testing.FakeDocuments
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerLogicTest {
    // ---- speed -------------------------------------------------------------------------------------------------------------

    @Test fun speedSnapsToTenths() {
        assertEquals(1.8f, snapSpeed(1.7999999f), 0f)
        assertEquals(1.2f, snapSpeed(1.2000001f), 0f)
        assertEquals(1.5f, snapSpeed(1.54f), 0f)
        assertEquals(1.6f, snapSpeed(1.56f), 0f)
    }

    @Test fun speedStaysInsideTheRangeOfTheVoice() {
        assertEquals(0.8f, snapSpeed(0.2f), 0f)
        assertEquals(2f, snapSpeed(3.5f), 0f)
    }

    @Test fun speedIsWrittenTheFrenchWay() {
        assertEquals("1×", formatSpeed(1f))
        assertEquals("0,8×", formatSpeed(0.8f))
        assertEquals("1,5×", formatSpeed(1.5f))
        assertEquals("1,8×", formatSpeed(1.8f))
        assertEquals("2×", formatSpeed(2f))
        assertEquals("1,25×", formatSpeed(1.25f))
        assertEquals("1,05×", formatSpeed(1.05f))
        assertEquals("1,5", formatSpeedNumber(1.5f))
    }

    @Test fun theReminderComesOnlyAboveOneAndAHalf() {
        assertFalse(isAboveWarningSpeed(0.8f))
        assertFalse(isAboveWarningSpeed(1f))
        assertFalse(isAboveWarningSpeed(1.5f))
        // A slider value that is 1.5 up to rounding must not raise it.
        assertFalse(isAboveWarningSpeed(1.5000001f))
        assertTrue(isAboveWarningSpeed(1.6f))
        assertTrue(isAboveWarningSpeed(1.55f))
        assertTrue(isAboveWarningSpeed(2f))
    }

    @Test fun theSliderHasOnePositionPerTenth() {
        // From 0.8 to 2.0 in tenths there are 13 positions, so 11 steps between the two ends.
        assertEquals(13, Math.round((MAX_SPEED - MIN_SPEED) * 10) + 1)
        assertEquals(Math.round((MAX_SPEED - MIN_SPEED) * 10) - 1, SPEED_SLIDER_STEPS)
        QUICK_SPEEDS.forEach { assertEquals(it, snapSpeed(it), 0f) }
    }

    // ---- sleep timer -------------------------------------------------------------------------------------------------------

    @Test fun sleepTimeLeftIsRoundedUpToWholeMinutes() {
        val now = 1_000_000L
        assertEquals(15, sleepMinutesLeft(now + 15 * 60_000L, now))
        assertEquals(15, sleepMinutesLeft(now + 14 * 60_000L + 1L, now))
        assertEquals(2, sleepMinutesLeft(now + 61_000L, now))
    }

    @Test fun lessThanAMinuteLeftIsZero() {
        val now = 1_000_000L
        assertEquals(0, sleepMinutesLeft(now + 60_000L, now))
        assertEquals(0, sleepMinutesLeft(now + 1_000L, now))
        assertEquals(0, sleepMinutesLeft(now - 5_000L, now))
    }

    @Test fun aRunningTimerIsMatchedToTheClosestOptionNotShorterThanIt() {
        assertEquals(5, nearestSleepOption(3))
        assertEquals(15, nearestSleepOption(6))
        assertEquals(30, nearestSleepOption(30))
        assertEquals(60, nearestSleepOption(31))
        assertEquals(60, nearestSleepOption(240))
    }

    @Test fun theTimerOffersOffFiveFifteenThirtyAndSixty() {
        assertEquals(listOf(0, 5, 15, 30, 60), SLEEP_OPTIONS)
    }

    // ---- preparation -------------------------------------------------------------------------------------------------------

    @Test fun preparationProgressIsAShare() {
        assertEquals(0f, preparedFraction(5, 0), 0f)
        assertEquals(0.25f, preparedFraction(5, 20), 0f)
        assertEquals(1f, preparedFraction(30, 20), 0f)
        assertEquals(0f, preparedFraction(-1, 20), 0f)
    }

    @Test fun everythingIsPreparedWhenAllItemsAreReady() {
        assertTrue(AudioState(total = 20, preparedItems = 20).isFullyPrepared())
        assertFalse(AudioState(total = 20, preparedItems = 19).isFullyPrepared())
        assertFalse(AudioState(total = 0, preparedItems = 0).isFullyPrepared())
    }

    @Test fun preparingIsSuggestedOnlyForAVoiceSlowerThanRealTime() {
        assertTrue(shouldSuggestPreparing(1.4f))
        assertFalse(shouldSuggestPreparing(1f))
        assertFalse(shouldSuggestPreparing(0.4f))
        assertFalse(shouldSuggestPreparing(null))
    }

    // ---- state -------------------------------------------------------------------------------------------------------------

    @Test fun theBarShowsFromPreparationToTheEndAndOnError() {
        val shown = listOf(AudioStatus.PREPARING, AudioStatus.PLAYING, AudioStatus.PAUSED, AudioStatus.BUFFERING, AudioStatus.ERROR)
        shown.forEach { assertTrue(it.name, AudioState(status = it).showsMiniBar()) }
        assertFalse(AudioState(status = AudioStatus.IDLE).showsMiniBar())
        assertFalse(AudioState(status = AudioStatus.ENDED).showsMiniBar())
    }

    @Test fun theButtonOffersAPauseWhileSoundIsWanted() {
        assertTrue(AudioState(status = AudioStatus.PLAYING).wantsToPlay())
        assertTrue(AudioState(status = AudioStatus.BUFFERING).wantsToPlay())
        assertTrue(AudioState(status = AudioStatus.PREPARING).wantsToPlay())
        assertFalse(AudioState(status = AudioStatus.PAUSED).wantsToPlay())
        assertFalse(AudioState(status = AudioStatus.ERROR).wantsToPlay())
        assertFalse(AudioState(status = AudioStatus.ENDED).wantsToPlay())
    }

    @Test fun anErrorStatusAlwaysHasAnErrorToTellAbout() {
        assertEquals(AudioError.OTHER, AudioState(status = AudioStatus.ERROR).shownError())
        assertEquals(AudioError.NO_VOICE, AudioState(status = AudioStatus.ERROR, error = AudioError.NO_VOICE).shownError())
        assertEquals(AudioError.STORAGE_FULL, AudioState(status = AudioStatus.PLAYING, error = AudioError.STORAGE_FULL).shownError())
        assertNull(AudioState(status = AudioStatus.PLAYING).shownError())
    }

    @Test fun onlyAVoiceFailureCanBeRetriedAndNoVoiceNeedsAnotherVoice() {
        assertTrue(AudioState(status = AudioStatus.ERROR, error = AudioError.VOICE_FAILED).canRetry())
        assertTrue(AudioState(status = AudioStatus.ERROR, error = AudioError.OTHER).canRetry())
        assertFalse(AudioState(status = AudioStatus.ERROR, error = AudioError.NO_VOICE).canRetry())
        assertTrue(AudioState(status = AudioStatus.ERROR, error = AudioError.TRANSLATION_STOPPED).canRetry())
        assertFalse(AudioError.TRANSLATION_STOPPED.isAboutVoice())
        assertFalse(AudioState(status = AudioStatus.PLAYING, error = AudioError.STORAGE_FULL).canRetry())
        assertTrue(AudioError.NO_VOICE.isAboutVoice())
        assertTrue(AudioError.VOICE_FAILED.isAboutVoice())
        assertFalse(AudioError.STORAGE_FULL.isAboutVoice())
    }

    @Test fun positionCountsTheItemBeingSpoken() {
        assertEquals(0.25f, AudioState(index = 5, total = 24).positionFraction(), 0.01f)
        assertEquals(1f, AudioState(index = 23, total = 24).positionFraction(), 0f)
        assertEquals(0f, AudioState(index = 0, total = 0).positionFraction(), 0f)
        assertEquals(6, AudioState(index = 5, total = 24).shownPosition())
        assertEquals(24, AudioState(index = 90, total = 24).shownPosition())
        assertEquals(0, AudioState(index = 0, total = 0).shownPosition())
    }

    // ---- the sentence ------------------------------------------------------------------------------------------------------

    private val article: DocumentContent = Samples.articleContent()

    @Test fun theSentenceIsTakenFromItsBlock() {
        assertEquals("La lecture accélérée mot par mot promet des vitesses spectaculaires.", spokenText(article, 4, 1))
        assertEquals("Lire coûte du temps, et les lecteurs pressés cherchent des raccourcis.", spokenText(article, 4, 0))
    }

    @Test fun aHeadingOrACaptionIsShownWhole() {
        assertEquals("Résumé", spokenText(article, 1, null))
        val caption = article.blocks.first { it.text.startsWith("Figure 1") }
        assertEquals(caption.text, spokenText(article, caption.index, null))
        // A sentence number of -1 (an item that is not one sentence of its block) is the same as none.
        assertEquals("Résumé", spokenText(article, 1, -1))
    }

    @Test fun oddSentenceOffsetsDoNotCrash() {
        val odd = article.blocks[4].copy(sentenceStarts = listOf(0, 9_999))
        val content = article.copy(blocks = article.blocks.toMutableList().also { it[4] = odd })
        assertEquals(odd.text.trim().take(700).trimEnd().let { if (odd.text.trim().length > 700) "$it…" else it }, spokenText(content, 4, 1))
    }

    @Test fun nothingIsShownWithoutABlockOrAText() {
        assertNull(spokenText(article, null, null))
        assertNull(spokenText(null, 4, 1))
        assertNull(spokenText(article, 999, 0))
        // The image block has no text.
        val image = article.blocks.first { it.image != null }
        assertNull(spokenText(article, image.index, null))
    }

    @Test fun aTranslationIsShownFromTheStateAndNeverFromTheDocument() {
        val translated = AudioState(status = AudioStatus.PLAYING, block = 4, sentence = 1, translated = true, text = "  La lecture rapide promet beaucoup.  ")
        assertEquals("La lecture rapide promet beaucoup.", shownSpokenText(translated, article))
        // Between two items the text is null: nothing is shown, not the source sentence, so that the sheet keeps the last one.
        assertNull(shownSpokenText(translated.copy(text = null), article))
        assertNull(shownSpokenText(translated.copy(text = "  "), article))
        val long = shownSpokenText(translated.copy(text = "mot ".repeat(400)), article)
        assertTrue(long!!.length <= 701 && long.endsWith("…"))
    }

    @Test fun whatThePlayerIsGivenIsShownBeforeTheSentenceOfTheDocument() {
        // The skim, where an AI chose two sentences of the paragraph: both are said, and both are shown.
        val chosen = AudioState(status = AudioStatus.PLAYING, block = 4, sentence = 1, preparable = false, text = "Une phrase choisie. Une autre.")
        assertEquals("Une phrase choisie. Une autre.", shownSpokenText(chosen, article))
        // An item said as the document writes it comes with no text: the sentence is looked up as it always was.
        assertEquals(spokenText(article, 4, 1), shownSpokenText(chosen.copy(text = null), article))
    }

    @Test fun withoutATranslationTheSentenceComesFromTheDocument() {
        val plain = AudioState(status = AudioStatus.PLAYING, block = 4, sentence = 1)
        assertEquals(spokenText(article, 4, 1), shownSpokenText(plain, article))
        assertNull(shownSpokenText(plain, null))
    }

    @Test fun aVeryLongBlockIsCut() {
        val long = article.blocks[4].copy(text = "mot ".repeat(400), sentenceStarts = listOf(0))
        val content = article.copy(blocks = article.blocks.toMutableList().also { it[4] = long })
        val shown = spokenText(content, 4, null)
        assertNotNull(shown)
        assertTrue(shown!!.length <= 701)
        assertTrue(shown.endsWith("…"))
    }

    // ---- the cache ---------------------------------------------------------------------------------------------------------

    private class CountingDocuments(private val inner: FakeDocuments, private val failFirst: Int = 0) : DocumentRepository by inner {
        var reads = 0

        override suspend fun content(id: String): DocumentContent {
            reads++
            if (reads <= failFirst) throw NoSuchElementException(id)
            return inner.content(id)
        }
    }

    private fun documents() = FakeDocuments(listOf(Samples.article(), Samples.novel()))

    @Test fun theTextIsReadOnceForADocument() =
        runBlocking {
            val counting = CountingDocuments(documents())
            val cache = ContentCache(counting)
            val first = cache.get(Samples.ARTICLE_ID)
            val second = cache.get(Samples.ARTICLE_ID)
            assertNotNull(first)
            assertSame(first, second)
            assertEquals(1, counting.reads)
        }

    @Test fun anotherDocumentIsReadAgain() =
        runBlocking {
            val counting = CountingDocuments(documents())
            val cache = ContentCache(counting)
            cache.get(Samples.ARTICLE_ID)
            val novel = cache.get(Samples.NOVEL_ID)
            assertEquals(Samples.novelContent().blocks.size, novel?.blocks?.size)
            assertEquals(2, counting.reads)
        }

    @Test fun noDocumentMeansNoText() =
        runBlocking {
            val counting = CountingDocuments(documents())
            assertNull(ContentCache(counting).get(null))
            assertEquals(0, counting.reads)
        }

    @Test fun aMissingDocumentGivesNullAndIsTriedAgainNextTime() =
        runBlocking {
            val counting = CountingDocuments(documents(), failFirst = 1)
            val cache = ContentCache(counting)
            assertNull(cache.get(Samples.ARTICLE_ID))
            assertNotNull(cache.get(Samples.ARTICLE_ID))
            assertEquals(2, counting.reads)
        }

    @Test fun aDocumentThatIsNotInTheLibraryGivesNull() =
        runBlocking {
            assertNull(ContentCache(documents()).get("inconnu"))
        }

    @Test fun cancellationIsNotSwallowed() {
        val cancelling =
            object : DocumentRepository by documents() {
                override suspend fun content(id: String): DocumentContent = throw CancellationException("annulé")
            }
        var cancelled = false
        runBlocking {
            try {
                ContentCache(cancelling).get(Samples.ARTICLE_ID)
            } catch (e: CancellationException) {
                cancelled = true
            }
        }
        assertTrue(cancelled)
    }
}
